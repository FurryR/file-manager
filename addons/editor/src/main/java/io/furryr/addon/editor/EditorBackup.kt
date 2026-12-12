package io.furryr.addon.editor

import io.furryr.file.addon.App
import io.furryr.file.addon.Backup
import io.furryr.file.addon.BackupBlock
import io.furryr.file.lsp.LspConfigStore
import org.json.JSONObject

/** Editor-owned backup: the language-server preferences. */
internal object EditorBackup : Backup {
    // Bumped to 2 for the migration-era payload, then reverted to 1 because only
    // test devices hold an older export. See todo.md.
    private const val SCHEMA = 1

    override suspend fun export(app: App): BackupBlock {
        val body = JSONObject().put("config", LspConfigStore.export(app.context).orEmpty())
        return BackupBlock(app.addonId, SCHEMA, body.toString().toByteArray(Charsets.UTF_8))
    }

    override suspend fun validate(block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported editor backup schema" }
        JSONObject(String(block.payload, Charsets.UTF_8))
    }

    override suspend fun restore(app: App, block: BackupBlock): Result<Unit> = runCatching {
        require(block.schemaVersion == SCHEMA) { "Unsupported editor backup schema" }
        val root = JSONObject(String(block.payload, Charsets.UTF_8))
        LspConfigStore.import(app.context, root.optString("config").takeIf { it.isNotBlank() })
    }
}
