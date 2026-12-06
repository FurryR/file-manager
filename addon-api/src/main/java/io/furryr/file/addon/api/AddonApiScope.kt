package io.furryr.file.addon.api

import java.util.concurrent.ConcurrentHashMap

/** One addon's immutable access to itself and its active dependency closure. */
class AddonApiScope(
    val addonId: String,
    dependencies: Set<String>,
    exports: Collection<String>,
) {
    private val visible = dependencies.toSet()
    private val exportedTypes = exports.toSet()

    fun allows(owner: String): Boolean = owner == addonId || owner in visible

    internal fun checkExport(type: Class<*>) {
        require(type.name in exportedTypes) {
            "Addon $addonId did not declare API export ${type.name}"
        }
    }
}

/** Registry-owned storage. Only an AddonContext can read addon exports. */
internal class AddonApis {
    private class Export(val owner: String?, val value: Any)
    private val exports = ConcurrentHashMap<Class<*>, Export>()

    fun <T : Any> put(scope: AddonApiScope?, type: Class<T>, impl: T) {
        scope?.checkExport(type)
        require(type.isInstance(impl)) { "Invalid implementation of ${type.name}" }
        check(exports.putIfAbsent(type, Export(scope?.addonId, impl)) == null) {
            "Duplicate API export ${type.name}"
        }
    }

    fun <T : Any> get(scope: AddonApiScope, type: Class<T>): T? {
        val exported = exports[type] ?: return null
        check(exported.owner == null || scope.allows(exported.owner)) {
            "Addon ${scope.addonId} cannot access API ${type.name} from ${exported.owner}"
        }
        return type.cast(exported.value)
    }
}
