package io.furryr.file.agent

import io.furryr.file.proto.hub.TokenUsage
import org.json.JSONObject

internal fun JSONObject.rate(key: String): Double? = optDouble(key, Double.NaN)
    .takeIf { it.isFinite() && it >= 0.0 }

internal fun JSONObject.rates() = AgentRates(
    rate("input_per_million"), rate("output_per_million"),
    rate("cache_read_per_million"), rate("cache_write_per_million"), rate("request_price"),
)

internal fun JSONObject.putRates(rates: AgentRates): JSONObject =
    put("input_per_million", rates.input).put("output_per_million", rates.output)
        .put("cache_read_per_million", rates.cacheRead).put("cache_write_per_million", rates.cacheWrite)
        .put("request_price", rates.request)

/** New API's model ratio is relative to $2/M. A group's multiplier applies once, including flat fees. */
internal fun newApiRates(entry: JSONObject, groups: JSONObject?, selected: String): AgentRates {
    val enabled = entry.optJSONArray("enable_groups")
    val names = (0 until (enabled?.length() ?: 0)).map { enabled!!.optString(it) }.toSet()
    fun applies(group: String) = names.isEmpty() || "all" in names || group in names
    val multiplier = when {
        selected.isNotBlank() -> if (applies(selected)) groups?.rate(selected) else null
        groups == null || groups.length() == 0 -> 1.0
        applies("default") && groups.rate("default") != null -> groups.rate("default")
        else -> groups.keys().asSequence().filter(::applies).mapNotNull { groups.rate(it) }.distinct().singleOrNull()
    } ?: return AgentRates()
    if (entry.optInt("quota_type") == 1) return AgentRates(request = entry.rate("model_price")?.times(multiplier))
    if (entry.optInt("quota_type") != 0 || (!entry.isNull("billing_expr") && entry.optString("billing_expr").isNotBlank())) return AgentRates()
    val input = (entry.rate("model_ratio") ?: return AgentRates()) * 2.0 * multiplier
    return AgentRates(
        input = input,
        output = input * (entry.rate("completion_ratio") ?: 1.0),
        cacheRead = entry.rate("cache_ratio")?.times(input),
        cacheWrite = entry.rate("create_cache_ratio")?.times(input),
    )
}

/** Streaming usage frames are cumulative snapshots. Merge partial frames and charge once at completion. */
internal class RequestUsage(private val rates: AgentRates) {
    private var prompt = 0L
    private var completion = 0L
    private var total = 0L
    private var reasoning = 0L
    private var cached = 0L
    private var written = 0L
    private var reported: Double? = null

    fun observe(usage: JSONObject) {
        prompt = maxOf(prompt, usage.optLong("prompt_tokens"), usage.optLong("input_tokens"))
        completion = maxOf(completion, usage.optLong("completion_tokens"), usage.optLong("output_tokens"))
        total = maxOf(total, usage.optLong("total_tokens"))
        reasoning = maxOf(reasoning, usage.optLong("reasoning_tokens"),
            usage.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens") ?: 0,
            usage.optJSONObject("output_tokens_details")?.optLong("reasoning_tokens") ?: 0)
        cached = maxOf(cached, usage.optLong("prompt_cache_hit_tokens"), usage.optLong("cache_read_input_tokens"), usage.optLong("cached_tokens"))
        written = maxOf(written, usage.optLong("cache_creation_input_tokens"), usage.optLong("cache_write_tokens"))
        for (name in listOf("input_tokens_details", "prompt_tokens_details")) {
            val details = usage.optJSONObject(name) ?: continue
            cached = maxOf(cached, details.optLong("cached_tokens"))
            written = maxOf(written, details.optLong("cache_write_tokens"), details.optLong("cache_creation_tokens"))
        }
        usage.rate("cost")?.let { reported = maxOf(reported ?: 0.0, it) }
    }

    fun finish(): TokenUsage {
        // Reasoning is normally a subset of output, and cache hits are a subset of input.
        val input = if (prompt == 0L && completion > 0) (total - completion).coerceAtLeast(0) else prompt
        val output = maxOf(completion, reasoning, if (input > 0L) total - input else 0L)
        val read = cached.coerceAtMost(input)
        val write = written.coerceAtMost(input - read)
        val cost = reported ?: rates.request ?: estimate(input - read - write, read, write, output)
        return TokenUsage.newBuilder().setPromptTokens(input).setCompletionTokens(output).apply {
            if (cost != null && cost.isFinite()) setCostUsd(cost)
        }.build()
    }

    private fun estimate(ordinary: Long, read: Long, write: Long, output: Long): Double? {
        if (ordinary == 0L && read == 0L && write == 0L && output == 0L) return null
        fun amount(count: Long, price: Double?) = if (count == 0L) 0.0 else price?.times(count)
        val inputCost = amount(ordinary, rates.input) ?: return null
        val readCost = amount(read, rates.cacheRead ?: rates.input) ?: return null
        val writeCost = amount(write, rates.cacheWrite ?: rates.input) ?: return null
        val outputCost = amount(output, rates.output) ?: return null
        return (inputCost + readCost + writeCost + outputCost) / 1_000_000.0
    }
}
