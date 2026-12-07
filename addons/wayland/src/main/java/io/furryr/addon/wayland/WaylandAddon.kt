package io.furryr.addon.wayland

import android.content.Context
import io.furryr.file.addon.App
import io.furryr.file.addon.Addon
import io.furryr.addon.wayland.api.WaylandApi
import io.furryr.file.addon.api.FolderIcons
import io.furryr.file.addon.api.PageIcon

/**
 * The nested Wayland host.
 *
 * The addon owns the compositor service, its native payload, the xkb data and
 * the viewer activity; containers only see [WaylandApi]. The viewer is launched
 * through the host's addon-activity stubs.
 */
class WaylandAddon : Addon {
    override fun register(app: App) {
        app.onClose { WaylandManager.close(app.context) }
        WaylandManager.serviceIntent = { app.serviceIntent(WaylandService::class.java) }
        app.export(WaylandApi::class.java, object : WaylandApi {
            override fun ensureHost(context: Context) = WaylandManager.ensureHost(context)

            override fun environment(context: Context): Map<String, String> =
                WaylandManager.environment(context)

            override fun bindMounts(context: Context): List<Pair<String, String>> =
                WaylandManager.bindMounts(context)
        })
        app.actions("drawer.tools", object : io.furryr.file.addon.Action,
            io.furryr.file.addon.DescribedAction {
            override val id = "wayland.viewer"
            override val label: String get() = app.text("wayland_viewer")
            override val icon = PageIcon.Vector(FolderIcons.DesktopWindows)
            override val description: String get() = app.text("wayland_viewer_desc")
            override fun state(context: io.furryr.file.addon.ActionContext) =
                io.furryr.file.addon.ActionState()

            override suspend fun invoke(context: io.furryr.file.addon.ActionContext): Result<Unit> =
                app.startActivity(context.context, WaylandActivity::class.java)
        })
    }
}
