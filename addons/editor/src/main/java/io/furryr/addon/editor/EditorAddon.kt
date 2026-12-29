package io.furryr.addon.editor

import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.ActionState
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigFileStorage
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.DescribedAction
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FolderIcons
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.file.core.ContentKind
import io.furryr.file.core.ContentTypes
import io.furryr.file.editor.EditorAssets
import io.furryr.file.editor.EditorFactory
import io.furryr.file.editor.EditorPreferences
import io.furryr.file.editor.EditorText
import io.furryr.file.lsp.EditorDaemon

/**
 * Text editing as a addon: the Sora view, TextMate grammars, editor strings
 * and the LSP engine all ship here.
 *
 * The editor is an ordinary open-with factory. Every text/code MIME the core
 * knows routes here; HTML keeps the browser addon.
 */
class EditorAddon : Addon {
    override fun register(app: App) {
        EditorText.install(app)
        EditorAssets.install(app.assets)
        app.backup(EditorBackup)
        app.clearData { io.furryr.file.lsp.LspDatabase.reset() }
        EditorDaemon.api = app.api(DaemonApi::class.java)
        for (mime in ContentTypes.mimes) {
            if (ContentTypes.isHtmlMime(mime)) continue
            val kind = ContentTypes.kindOf(mime, "")
            if (kind != ContentKind.TEXT && kind != ContentKind.CODE) continue
            app.fileIcon(
                FileIconBinding(
                    mime = mime,
                    icon = if (kind == ContentKind.CODE) FolderIcons.Code else FolderIcons.TextSnippet,
                    tint = if (kind == ContentKind.CODE) {
                        FileIconTint.Secondary
                    } else {
                        FileIconTint.OnSurfaceVariant
                    },
                ),
            )
            app.factory(
                FactoryBinding(
                    mime = mime,
                    bind = { world -> EditorFactory(world, EditorText.get("open_with_editor")) },
                ),
            )
        }
        // Same rows as the pre-addon settings page: font picker, font size,
        // completion toggle and the language-server page. Font and size are
        // host-rendered config rows, so they do not open an extra activity.
        app.category("editor", { EditorText.get("settings_editor") }, priority = 100)
        app.config(
            "editor",
            ConfigField(
                "editor_font",
                ConfigType.FILE,
                { EditorText.get("settings_editor_font") },
                { EditorText.get("settings_editor_font_desc") },
                EditorPreferences.fontPath(app.context),
                mimeTypes = listOf("font/ttf", "font/otf", "font/collection"),
                fileStorage = ConfigFileStorage("fonts/editor") { android.graphics.Typeface.createFromFile(it) },
                priority = 400,
            ),
        )
        app.config(
            "editor",
            ConfigField(
                "editor_font_size",
                ConfigType.INTEGER,
                { EditorText.get("settings_editor_font_size") },
                { EditorText.get("settings_editor_font_size_desc") },
                EditorPreferences.fontSize(app.context).toString(),
                min = EditorPreferences.MIN_FONT_SIZE.toLong(),
                max = EditorPreferences.MAX_FONT_SIZE.toLong(),
                priority = 300,
            ),
            onChange = { owner, value ->
                val size = value?.toIntOrNull() ?: EditorPreferences.DEFAULT_FONT_SIZE
                EditorPreferences.setFontSize(owner.context, size)
            },
        )
        app.config(
            "editor",
            ConfigField(
                "editor_completion",
                ConfigType.TOGGLE,
                { EditorText.get("editor_complete") },
                { EditorText.get("editor_completion_desc") },
                EditorPreferences.completionEnabled(app.context).toString(),
                priority = 200,
            ),
            onChange = { owner, value ->
                EditorPreferences.setCompletionEnabled(owner.context, value != "false")
            },
        )
        app.settingsAction(
            "editor",
            settingsAction(
                app,
                "editor.lsp",
                "editor_lsp_settings",
                LspSettingsActivity::class.java,
            ) {
                EditorText.get("editor_lsp_settings_desc")
            },
            priority = 100,
        )
    }

    private fun settingsAction(
        app: App,
        id: String,
        labelKey: String,
        activity: Class<*>,
        summary: () -> String,
    ) = object : Action, DescribedAction {
        override val id: String = id
        override val label: String get() = EditorText.get(labelKey)
        override val description: String get() = summary()
        override fun state(context: ActionContext) = ActionState()
        override suspend fun invoke(context: ActionContext): Result<Unit> = runCatching {
            app.startActivity(context.context, activity).getOrThrow()
        }
    }
}
