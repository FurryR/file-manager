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

/**
 * New API settles `tokens * model_ratio * group_ratio` quota units, and
 * `/api/status` publishes how many quota units one dollar is. The stock value
 * makes a model ratio of 1 cost $2 per million tokens.
 */
internal const val NEW_API_QUOTA_PER_UNIT = 500_000.0

/** New API's `DefaultCacheRatio` when a model has no cache-read ratio of its own. */
private const val NEW_API_CACHE_READ_RATIO = 1.0

/** New API's `DefaultCreateCacheRatio` when a model has no cache-write ratio of its own. */
private const val NEW_API_CACHE_WRITE_RATIO = 1.25

/** A token coefficient inside a billing expression: `p * 2.5` or `2.5 * p`. */
private val EXPR_TERM = Regex(
    """\b([A-Za-z_][A-Za-z0-9_]*)\s*\*\s*(\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)|(\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)\s*\*\s*([A-Za-z_][A-Za-z0-9_]*)\b""",
)

/** A factor applied to a whole tier: `tier("base", p * 2) * 1.5`. */
private val EXPR_TIER_SCALE = Regex("""^\s*\*\s*(\d+(?:\.\d+)?)""")

/** A tier whose body is a flat per-request price: `tier("image", fixed(0.04))`. */
private val EXPR_FIXED_TIER = Regex("""^\s*fixed\(\s*(\d+(?:\.\d+)?)\s*\)\s*$""")

/**
 * Read one `/api/pricing` entry as USD rates.
 *
 * New API (and its forks) price a model either by ratio or by a billing
 * expression, never both: a model with `billing_mode: "tiered_expr"` is
 * settled from `billing_expr`, whose coefficients are already dollars per
 * million tokens, so the entry's `model_ratio`/`completion_ratio` are stale
 * leftovers. A group multiplier applies once to either form, including flat
 * per-request prices.
 */
internal fun newApiRates(
    entry: JSONObject,
    groups: JSONObject?,
    selected: String,
    quotaPerUnit: Double = NEW_API_QUOTA_PER_UNIT,
): AgentRates {
    if (entry.optBoolean("price_unavailable")) return AgentRates()
    val multiplier = newApiGroupRatio(entry, groups, selected) ?: return AgentRates()
    val quota = quotaPerUnit.takeIf { it > 0.0 && it.isFinite() } ?: NEW_API_QUOTA_PER_UNIT
    // The gateway settles a tiered expression before it looks at model_price.
    val expression = if (entry.isNull("billing_expr")) "" else entry.optString("billing_expr").trim()
    if (expression.isNotEmpty() || entry.optString("billing_mode") == "tiered_expr") {
        val parsed = newApiExpressionRates(expression) ?: return AgentRates()
        return if (parsed.request != null) {
            AgentRates(request = parsed.request * multiplier)
        } else {
            AgentRates(
                input = parsed.input?.times(multiplier),
                output = parsed.output?.times(multiplier),
                cacheRead = parsed.cacheRead?.times(multiplier),
                cacheWrite = parsed.cacheWrite?.times(multiplier),
            )
        }
    }
    if (entry.optInt("quota_type") == 1) {
        val price = entry.rate("model_price") ?: return AgentRates()
        return AgentRates(request = price * multiplier)
    }
    if (entry.optInt("quota_type") != 0) return AgentRates()
    val input = (entry.rate("model_ratio") ?: return AgentRates()) * 1_000_000.0 / quota * multiplier
    return AgentRates(
        input = input,
        output = input * (entry.rate("completion_ratio") ?: 1.0),
        cacheRead = input * (entry.rate("cache_ratio") ?: NEW_API_CACHE_READ_RATIO),
        cacheWrite = input * (entry.rate("create_cache_ratio") ?: NEW_API_CACHE_WRITE_RATIO),
    )
}

/**
 * The group multiplier of one entry. A configured group must be enabled for
 * the model and priced by `group_ratio`; otherwise the default group is used,
 * then the cheapest group the model is enabled in — the headline price New
 * API's own model square shows. `auto` routing, and private groups missing
 * from an unauthenticated response, land in that fallback.
 */
private fun newApiGroupRatio(entry: JSONObject, groups: JSONObject?, selected: String): Double? {
    val enabled = entry.optJSONArray("enable_groups")
    val names = (0 until (enabled?.length() ?: 0))
        .map { enabled?.optString(it).orEmpty() }
        .filter { it.isNotBlank() }
        .toSet()
    fun applies(group: String) = names.isEmpty() || "all" in names || group in names
    if (selected.isNotBlank() && applies(selected)) {
        groups?.rate(selected)?.let { return it }
    }
    if (applies("default")) groups?.rate("default")?.let { return it }
    if (groups == null || groups.length() == 0) return 1.0
    return groups.keys().asSequence()
        .filter(::applies)
        .mapNotNull { groups.rate(it) }
        .minOrNull()
}

private class ExprRates(
    val input: Double?,
    val output: Double?,
    val cacheRead: Double?,
    val cacheWrite: Double?,
    val request: Double?,
)

/**
 * Token prices (USD per million) from a New API billing expression.
 *
 * Only the static shapes New API's editor emits are read: `tier(...)` bodies
 * of `var * number` terms, optionally scaled by a trailing number, and tiers
 * chosen by context length, thinking mode or time of day. Request rules after
 * `|||` are not prices. Task models (`u("seconds")`, `image_count`) bill
 * measured usage rather than tokens, so they stay unpriced. Null means the
 * expression cannot be priced; the entry must not fall back to its ratios.
 */
private fun newApiExpressionRates(expression: String): ExprRates? {
    val body = expression.substringBefore("|||").trim()
    if (body.isEmpty()) return null
    val tiers = expressionTiers(body)
    val branches = if (tiers.isEmpty()) listOf(body to 1.0) else tiers
    val fixed = branches.mapNotNull { (text, scale) ->
        EXPR_FIXED_TIER.find(text)?.groupValues?.get(1)?.toDoubleOrNull()?.times(scale)
    }
    if (fixed.size == branches.size) return ExprRates(null, null, null, null, fixed.minOrNull())
    // Mixed per-request and per-token branches, or measured task usage.
    if (fixed.isNotEmpty() || branches.any { it.first.contains("u(") }) return null
    return branches.map { (text, scale) -> tokenRates(text, scale) }
        .filter { it.input != null || it.output != null }
        .minWithOrNull(
            compareBy({ it.input ?: Double.MAX_VALUE }, { it.output ?: Double.MAX_VALUE }),
        )
}

/** Every `tier("name", body)` with the numeric factor that follows it. */
private fun expressionTiers(expression: String): List<Pair<String, Double>> {
    val tiers = ArrayList<Pair<String, Double>>()
    var from = 0
    while (true) {
        val start = expression.indexOf("tier(", from).takeIf { it >= 0 } ?: break
        var index = start + "tier(".length
        while (index < expression.length && expression[index].isWhitespace()) index++
        if (index < expression.length && expression[index] == '"') {
            val end = expression.indexOf('"', index + 1).takeIf { it >= 0 } ?: break
            index = end + 1
        }
        val comma = expression.indexOf(',', index).takeIf { it >= 0 } ?: break
        var depth = 1
        var position = comma + 1
        var quoted = false
        while (position < expression.length && depth > 0) {
            when (expression[position]) {
                '"' -> quoted = !quoted
                '(' -> if (!quoted) depth++
                ')' -> if (!quoted) depth--
            }
            position++
        }
        if (depth != 0) break
        val body = expression.substring(comma + 1, position - 1)
        val tail = EXPR_TIER_SCALE.find(expression.substring(position))
        val scale = tail?.groupValues?.get(1)?.toDoubleOrNull() ?: 1.0
        tiers.add(body to scale)
        from = position + (tail?.value?.length ?: 0)
    }
    return tiers
}

private fun tokenRates(body: String, scale: Double): ExprRates {
    val prices = HashMap<String, Double>()
    for (match in EXPR_TERM.findAll(body)) {
        val name = match.groupValues[1].ifEmpty { match.groupValues[4] }
        val value = match.groupValues[2].ifEmpty { match.groupValues[3] }.toDoubleOrNull() ?: continue
        prices[name] = (prices[name] ?: 0.0) + value
    }
    fun price(vararg keys: String) = keys.firstNotNullOfOrNull { prices[it] }?.times(scale)
    return ExprRates(
        input = price("p"),
        output = price("c"),
        cacheRead = price("cr"),
        cacheWrite = price("cc", "cc1h", "cc12h"),
        request = null,
    )
}

/**
 * Streaming usage frames are cumulative snapshots. Merge partial frames and charge once at completion.
 *
 * [trustCost] is false for gateways: New API relays whatever `usage.cost` its
 * upstream reported (OpenRouter, OpenCode Go and friends), which is not what
 * the gateway itself charges, and many upstreams send a literal 0.
 */
internal class RequestUsage(private val rates: AgentRates, private val trustCost: Boolean = true) {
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
        written = maxOf(written, usage.optLong("cache_creation_input_tokens"), usage.optLong("cache_write_tokens"),
            usage.optLong("claude_cache_creation_5_m_tokens"), usage.optLong("claude_cache_creation_1_h_tokens"))
        for (name in listOf("input_tokens_details", "prompt_tokens_details")) {
            val details = usage.optJSONObject(name) ?: continue
            cached = maxOf(cached, details.optLong("cached_tokens"))
            written = maxOf(written, details.optLong("cache_write_tokens"), details.optLong("cache_creation_tokens"),
                details.optLong("cache_creation_input_tokens"))
        }
        if (trustCost) usage.rate("cost")?.let { reported = maxOf(reported ?: 0.0, it) }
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
