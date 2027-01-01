package io.furryr.addon.apk

import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.file.addon.api.FactoryBinding
import io.furryr.file.addon.api.FileIconBinding
import io.furryr.file.addon.api.FileIconOverlayBinding
import io.furryr.file.addon.api.FileIconTint
import io.furryr.file.addon.api.FilePreviewBinding
import io.furryr.addon.apk.api.ApkText
import io.furryr.addon.apk.api.ApkIcons
import io.furryr.file.addon.api.PageIcon

/**
 * APK inspection as a addon.
 *
 * The opener is an ordinary open-with factory: it reads the manifest through
 * the archive view, shows the shared details dialog and never copies the APK.
 */
class ApkAddon : Addon {
    override fun register(app: App) {
        ApkText.install(app.resources, app.addonId, app.context.resources, app.context.packageName)
        app.factory(
            FactoryBinding(
                mime = "application/vnd.android.package-archive",
                bind = { ApkOpener(app.text("apk_info")) },
            ),
        )
        app.fileIcon(
            FileIconBinding(
                mime = "application/vnd.android.package-archive",
                icon = ApkIcons.Android,
                tint = FileIconTint.Secondary,
            ),
        )
        app.filePreview(
            FilePreviewBinding(
                mime = "application/vnd.android.package-archive",
                provider = ApkPreviewProvider(),
            ),
        )
        app.fileIconOverlay(
            FileIconOverlayBinding(
                provider = PackageFolderIconProvider(
                    app.context.applicationContext ?: app.context,
                ),
            ),
        )
        app.actions("drawer.tools", object : io.furryr.file.addon.Action,
            io.furryr.file.addon.DescribedAction {
            override val id = "apk.installed"
            override val label: String get() = app.text("installed_apps")
            override val icon = PageIcon.Vector(ApkIcons.Android)
            override val description: String get() = app.text("installed_apps_desc")
            override fun state(context: io.furryr.file.addon.ActionContext) =
                io.furryr.file.addon.ActionState()

            override suspend fun invoke(context: io.furryr.file.addon.ActionContext): Result<Unit> =
                app.startActivity(context.context, InstalledAppsActivity::class.java)
        })
    }
}
