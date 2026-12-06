package io.furryr.file.addon.api.location

/** Host hook: rows a provider changed on its own (create, delete, start, stop). */
object LocationEvents {
    /**
     * Drawer refresh listener. A provider that mutates its own rows without
     * going through the shell calls [notifyListeners], so the drawer reloads
     * instead of showing a stale list.
     */
    @Volatile
    var notifyChanged: () -> Unit = {}

    fun notifyListeners() = notifyChanged()
}
