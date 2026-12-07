package io.furryr.file.addon.api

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

/** Local declarations with a dynamic parent lookup; exports are never copied into a parent. */
internal class AddonApis(private val inherited: (Class<*>) -> Export?) {
    internal class Export(val owner: String?, val value: Any)
    private val exports = java.util.concurrent.ConcurrentHashMap<Class<*>, Export>()

    fun types(): Set<Class<*>> = exports.keys

    fun local(type: Class<*>): Export? = exports[type]

    fun <T : Any> put(scope: AddonApiScope?, type: Class<T>, impl: T) {
        scope?.checkExport(type)
        require(type.isInstance(impl)) { "Invalid implementation of ${type.name}" }
        check(exports.keys.none { it.name == type.name }) { "Duplicate API export ${type.name}" }
        check(exports.putIfAbsent(type, Export(scope?.addonId, impl)) == null) {
            "Duplicate API export ${type.name}"
        }
    }

    fun <T : Any> get(scope: AddonApiScope, type: Class<T>): T? {
        val exported = exports[type] ?: inherited(type) ?: return null
        check(exported.owner == null || scope.allows(exported.owner)) {
            "Addon ${scope.addonId} cannot access API ${type.name} from ${exported.owner}"
        }
        return type.cast(exported.value)
    }
}
