package io.furryr.file.settings

import io.furryr.file.AddonHost
import io.furryr.file.addon.BackupBlock
import io.furryr.file.addon.AddonRegistry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Addon-owned backup blocks.
 *
 * The shell owns the envelope and the order: every addon reads and writes its
 * own slice, so a feature never needs export code and the schema stays with the
 * component that owns it. A block for a addon that is not installed stays in
 * [AddonRestoreResult.pending] and travels back out unchanged.
 */
object AddonBackup {
    const val FORMAT = "file-addon-backup"
    const val FORMAT_VERSION = 1

    /** Exports every registered addon slice, in registration order. */
    suspend fun export(): JSONObject {
        val registry = registry() ?: return envelope(JSONArray())
        val blocks = JSONArray()
        registry.backups().forEach { (addonId, backup) ->
            val block = runCatching { backup.export() }.getOrNull() ?: return@forEach
            blocks.put(
                JSONObject()
                    .put("addon", addonId)
                    .put("schema", block.schemaVersion)
                    .put("payload", String(block.payload, Charsets.UTF_8)),
            )
        }
        return envelope(blocks)
    }

    /**
     * Applies the blocks a addon recognizes. Unknown ids are returned so the
     * caller can keep them for a later install; a failed block names itself.
     */
    suspend fun restore(root: JSONObject): Result<AddonRestoreResult> = runCatching {
        require(root.getString("format") == FORMAT) { "Not a addon backup" }
        val version = root.getInt("formatVersion")
        require(version <= FORMAT_VERSION) { "Unsupported addon backup version $version" }
        val registry = registry() ?: error("Addon runtime is not active")
        val byId = registry.backups().toMap()
        val restored = mutableListOf<String>()
        val pending = mutableListOf<BackupBlock>()
        val failures = mutableListOf<String>()
        val blocks = root.optJSONArray("addons") ?: JSONArray()
        for (index in 0 until blocks.length()) {
            val row = blocks.optJSONObject(index) ?: continue
            val id = row.optString("addon")
            val block = BackupBlock(id, row.optInt("schema"), row.optString("payload").toByteArray(Charsets.UTF_8))
            val backup = byId[id]
            if (backup == null) {
                pending += block
                continue
            }
            val validation = backup.validate(block)
            if (validation.isFailure) {
                failures += "$id: ${validation.exceptionOrNull()?.message}"
                continue
            }
            backup.restore(block)
                .onSuccess { restored += id }
                .onFailure { failures += "$id: ${it.message}" }
        }
        AddonRestoreResult(restored, pending, failures)
    }

    private fun envelope(blocks: JSONArray): JSONObject = JSONObject()
        .put("format", FORMAT)
        .put("formatVersion", FORMAT_VERSION)
        .put("addons", blocks)

    private fun registry(): AddonRegistry? =
        if (AddonHost.isInstalled) AddonHost.runtime.registry else null
}

data class AddonRestoreResult(
    val restored: List<String>,
    val pending: List<BackupBlock>,
    val failures: List<String>,
)
