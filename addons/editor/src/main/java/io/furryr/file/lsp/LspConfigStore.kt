package io.furryr.file.lsp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One user-defined language override. Empty fields inherit the built-in entry. */
internal data class LspLanguageRule(
    val id: String,
    val label: String = "",
    val extensions: Set<String> = emptySet(),
    val exactNames: Set<String> = emptySet(),
    val markers: Set<String> = emptySet(),
    val command: List<String> = emptyList(),
    val args: List<String> = emptyList(),
    val workspace: String = "exec",
    val rootMode: String = "nearest",
    val enabled: Boolean = true,
    val lspLanguageIds: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
    val initializationOptions: JSONObject? = null,
    val settings: JSONObject? = null,
)

/** One user-defined VFS-prefix override. Empty fields inherit the language/server. */
internal data class LspOverrideRule(
    val prefix: String,
    val language: String = "",
    val markers: Set<String> = emptySet(),
    val command: List<String> = emptyList(),
    val args: List<String> = emptyList(),
    val workspace: String = "",
    val rootMode: String = "",
    val enabled: Boolean = true,
    val env: Map<String, String> = emptyMap(),
    val initializationOptions: JSONObject? = null,
    val settings: JSONObject? = null,
)

internal data class LspUserConfig(
    val languages: List<LspLanguageRule> = emptyList(),
    val overrides: List<LspOverrideRule> = emptyList(),
)

/**
 * LSP user configuration in the editor addon's database. The stored
 * representation is internal; the user edits it through
 * [io.furryr.addon.editor.LspSettingsActivity].
 */
internal object LspConfigStore {
    private const val ROW = "config"

    fun load(context: Context): LspUserConfig {
        val raw = row(context)?.first ?: return LspUserConfig()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return LspUserConfig()
        val languages = mutableListOf<LspLanguageRule>()
        root.optJSONObject("languages")?.let { objectValue ->
            for (id in objectValue.keys()) {
                val value = objectValue.optJSONObject(id) ?: continue
                languages += languageRule(id, value)
            }
        }
        val overrides = mutableListOf<LspOverrideRule>()
        root.optJSONArray("overrides")?.let { array ->
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                val prefix = value.optString("prefix")
                if (prefix.isNotBlank()) overrides += overrideRule(prefix, value)
            }
        }
        return LspUserConfig(languages, overrides)
    }

    fun save(context: Context, config: LspUserConfig) {
        write(context, toJson(config).toString(), generation(context) + 1)
    }

    fun generation(context: Context): Int = row(context)?.second ?: 0

    /** Raw stored JSON, used by backup export. */
    fun export(context: Context): String? = row(context)?.first

    /** Replace the stored configuration, e.g. from a restored backup. */
    fun import(context: Context, raw: String?) {
        if (raw.isNullOrBlank()) return
        write(context, raw, generation(context) + 1)
    }

    /** JSON view used by the resolver; null when the user has no overrides. */
    fun json(context: Context): JSONObject? {
        val config = load(context)
        if (config.languages.isEmpty() && config.overrides.isEmpty()) return null
        return toJson(config)
    }

    private fun languageRule(id: String, value: JSONObject): LspLanguageRule {
        val ids = linkedMapOf<String, String>()
        value.optJSONObject("lspLanguageIds")?.let { objectValue ->
            for (key in objectValue.keys()) ids[key] = objectValue.optString(key)
        }
        return LspLanguageRule(
            id = id,
            label = value.optString("label"),
            extensions = strings(value.optJSONArray("extensions")).toSet(),
            exactNames = strings(value.optJSONArray("exactNames")).toSet(),
            markers = strings(value.optJSONArray("markers")).toSet(),
            command = strings(value.optJSONArray("command")),
            args = strings(value.optJSONArray("args")),
            workspace = value.optString("workspace", "exec"),
            rootMode = value.optString("rootMode", "nearest"),
            enabled = value.optBoolean("enabled", true),
            lspLanguageIds = ids,
            env = stringMap(value.optJSONObject("env")),
            initializationOptions = value.optJSONObject("initializationOptions"),
            settings = value.optJSONObject("settings"),
        )
    }

    private fun overrideRule(prefix: String, value: JSONObject): LspOverrideRule = LspOverrideRule(
        prefix = prefix,
        language = value.optString("language"),
        markers = strings(value.optJSONArray("markers")).toSet(),
        command = strings(value.optJSONArray("command")),
        args = strings(value.optJSONArray("args")),
        workspace = value.optString("workspace"),
        rootMode = value.optString("rootMode"),
        enabled = value.optBoolean("enabled", true),
        env = stringMap(value.optJSONObject("env")),
        initializationOptions = value.optJSONObject("initializationOptions"),
        settings = value.optJSONObject("settings"),
    )

    private fun toJson(config: LspUserConfig): JSONObject = JSONObject().apply {
        put("version", 1)
        put("languages", JSONObject().apply {
            for (language in config.languages) {
                if (language.id.isBlank()) continue
                put(language.id, JSONObject().apply {
                    if (language.label.isNotBlank()) put("label", language.label)
                    if (language.extensions.isNotEmpty()) put("extensions", JSONArray(language.extensions))
                    if (language.exactNames.isNotEmpty()) put("exactNames", JSONArray(language.exactNames))
                    if (language.markers.isNotEmpty()) put("markers", JSONArray(language.markers))
                    if (language.command.isNotEmpty()) put("command", JSONArray(language.command))
                    if (language.args.isNotEmpty()) put("args", JSONArray(language.args))
                    if (language.workspace.isNotBlank()) put("workspace", language.workspace)
                    if (language.rootMode.isNotBlank()) put("rootMode", language.rootMode)
                    if (!language.enabled) put("enabled", false)
                    if (language.lspLanguageIds.isNotEmpty()) put("lspLanguageIds", JSONObject().apply {
                        for ((extension, id) in language.lspLanguageIds) put(extension, id)
                    })
                    if (language.env.isNotEmpty()) put("env", JSONObject().apply {
                        for ((key, value) in language.env) put(key, value)
                    })
                    language.initializationOptions?.let { put("initializationOptions", it) }
                    language.settings?.let { put("settings", it) }
                })
            }
        })
        put("overrides", JSONArray().apply {
            for (override in config.overrides) {
                if (override.prefix.isBlank()) continue
                put(JSONObject().apply {
                    put("prefix", override.prefix)
                    if (override.language.isNotBlank()) put("language", override.language)
                    if (override.markers.isNotEmpty()) put("markers", JSONArray(override.markers))
                    if (override.command.isNotEmpty()) put("command", JSONArray(override.command))
                    if (override.args.isNotEmpty()) put("args", JSONArray(override.args))
                    if (override.workspace.isNotBlank()) put("workspace", override.workspace)
                    if (override.rootMode.isNotBlank()) put("rootMode", override.rootMode)
                    if (!override.enabled) put("enabled", false)
                    if (override.env.isNotEmpty()) put("env", JSONObject().apply {
                        for ((key, value) in override.env) put(key, value)
                    })
                    override.initializationOptions?.let { put("initializationOptions", it) }
                    override.settings?.let { put("settings", it) }
                })
            }
        })
    }

    private fun stringMap(value: JSONObject?): Map<String, String> {
        if (value == null) return emptyMap()
        return buildMap {
            for (key in value.keys()) put(key, value.optString(key))
        }
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optString(it).takeIf(String::isNotBlank)
        }
    }

    private fun row(context: Context): Pair<String, Int>? =
        LspDatabase.open(context).rawQuery(
            "SELECT json, generation FROM config WHERE id=?",
            arrayOf(ROW),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) to cursor.getInt(1) else null
        }

    private fun write(context: Context, raw: String, generation: Int) {
        LspDatabase.open(context).execSQL(
            "INSERT OR REPLACE INTO config (id, json, generation) VALUES (?, ?, ?)",
            arrayOf<Any?>(ROW, raw, generation),
        )
    }
}
