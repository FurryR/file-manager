package io.furryr.addon.browser

import android.content.Context
import io.furryr.file.addon.api.SearchProvider
import io.furryr.file.addon.api.SearchResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL

internal class BrowserSearchProvider(private val context: Context) : SearchProvider {
    override fun normalize(query: String): String? = BrowseAddress.normalize(query)

    override fun resolve(query: String): SearchResult {
        val engine = SearchEngines.current(context)
        return SearchResult(query, engine.searchUrl(query), engine.label)
    }

    override suspend fun suggest(query: String): List<SearchResult> {
        // An address the browser owns is not a search query, so it gets no
        // engine completions.
        if (normalize(query) != null) return emptyList()
        if (!SearchSettings.suggestionsEnabled(context)) return emptyList()
        val engine = SearchEngines.current(context)
        val url = engine.suggestionUrl(query) ?: return emptyList()
        currentCoroutineContext().ensureActive()
        val body = fetch(url)
        currentCoroutineContext().ensureActive()
        if (body == null) return emptyList()
        return parse(body).asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != query }
            .distinct()
            .take(8)
            .map { SearchResult(it, engine.searchUrl(it), engine.label) }
            .toList()
    }

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 1500
            connection.readTimeout = 1500
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json, text/javascript, */*")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) FileManager")
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** OpenSearch, DuckDuckGo, Baidu and plain string-array completion responses. */
    private fun parse(body: String): List<String> = runCatching {
        when (val root = JSONTokener(body).nextValue()) {
            is JSONObject -> objectSuggestions(root)
            is JSONArray -> arraySuggestions(root)
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    private fun objectSuggestions(value: JSONObject): List<String> =
        value.optJSONArray("g")?.let(::rowSuggestions)
            ?: value.optJSONArray("suggestions")?.let(::rowSuggestions)
            ?: emptyList()

    private fun arraySuggestions(value: JSONArray): List<String> {
        value.optJSONArray(1)?.let { return rowSuggestions(it) }
        return (0 until value.length()).mapNotNull { index ->
            suggestionText(value.opt(index))
        }
    }

    private fun rowSuggestions(rows: JSONArray): List<String> =
        (0 until rows.length()).mapNotNull { index -> suggestionText(rows.opt(index)) }

    private fun suggestionText(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.isNotEmpty() }
        is JSONObject -> value.optString("phrase").takeIf { it.isNotEmpty() }
            ?: value.optString("q").takeIf { it.isNotEmpty() }
        is JSONArray -> value.optString(0).takeIf { it.isNotEmpty() }
        else -> null
    }
}
