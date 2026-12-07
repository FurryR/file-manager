package io.furryr.file.addon.runtime

import io.furryr.file.addon.api.AddonApiScope

data class AddonUnavailable(val addonId: String, val reason: String)
data class AddonGeneration(
    val generation: Long,
    val active: List<AddonDescriptor>,
    val unavailable: List<AddonUnavailable>,
    val apiOwners: Map<String, String>,
    val apiPackages: Map<String, String>,
) {
    val byId: Map<String, AddonDescriptor> = active.associateBy { it.id }

    private val scopes: Map<String, AddonApiScope> = active.associate { descriptor ->
        val visible = LinkedHashSet<String>()
        val pending = ArrayDeque<String>()
        pending.add(descriptor.id)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!visible.add(id)) continue
            val dependency = byId.getValue(id)
            dependency.metadata.dependencies.forEach { edge ->
                if (edge.id in byId) pending.add(edge.id)
            }
            dependency.metadata.apiImports.forEach { imported ->
                apiOwners[imported.className]?.takeIf { it in byId }?.let(pending::add)
            }
        }
        descriptor.id to AddonApiScope(descriptor.id, visible, descriptor.metadata.apiExports)
    }

    fun apiScope(addonId: String): AddonApiScope = scopes.getValue(addonId)
}

/**
 * Resolves one generation.
 *
 * Only required edges form the load order: an optional dependency that is
 * missing or unavailable removes just that integration, and letting optional
 * edges into the sort would make two addons that extend each other look like a
 * cycle. A addon that cannot load takes its required reverse closure with it
 * (anything that needs it), and everything unrelated keeps working.
 */
class AddonGenerationResolver {
    /** Plans state changes using the same required edges as activation. */
    fun enabledChanges(
        selected: Collection<AddonDescriptor>,
        enabledIds: Set<String>,
        id: String,
        enabled: Boolean,
    ): Set<String> {
        val nodes = selected.associateBy { it.id }
        val affected = linkedSetOf(id)
        if (enabled) {
            val owners = selected.flatMap { node -> node.metadata.apiExports.map { it to node.id } }
                .groupBy({ it.first }, { it.second })
            val pending = ArrayDeque<String>()
            pending.add(id)
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                val node = nodes[next] ?: error("missing dependency $next")
                val required = node.metadata.dependencies.filter { !it.optional }.mapTo(mutableListOf()) { it.id }
                for (imported in node.metadata.apiImports.filter { !it.optional }) {
                    val candidates = owners[imported.className].orEmpty()
                    val active = candidates.filter { it in enabledIds || it in affected }
                    val owner = if (active.size == 1) active.single() else candidates.singleOrNull()
                    require(owner != null) { "missing or ambiguous API ${imported.className}" }
                    if (owner != node.id) required += owner
                }
                required.forEach { if (affected.add(it)) pending.add(it) }
            }
            val proposed = selected.filter { it.id in enabledIds || it.id in affected }
            val resolved = resolve(proposed, 0)
            require(id in resolved.byId) {
                resolved.unavailable.firstOrNull { it.addonId == id }?.reason ?: "Addon $id is unavailable"
            }
        } else {
            val active = selected.filter { it.id in enabledIds || it.id == id }
            val providers = active.flatMap { node -> node.metadata.apiExports.map { it to node.id } }.toMap()
            var changed: Boolean
            do {
                changed = false
                active.forEach { node ->
                    if (node.id !in affected && requiredOf(node, providers).any { it in affected }) {
                        affected.add(node.id)
                        changed = true
                    }
                }
            } while (changed)
        }
        return affected.filterTo(sortedSetOf()) { (it in enabledIds) != enabled }
    }

    fun resolve(selected: Collection<AddonDescriptor>, generation: Long): AddonGeneration {
        val nodes = selected.associateBy { it.id }
        val unavailable = LinkedHashMap<String, String>()

        val exports = nodes.values.flatMap { node -> node.metadata.apiExports.map { it to node.id } }
        val providers = exports.toMap()
        exports.groupBy { it.first.substringBeforeLast('.', "") }.forEach { (pkg, entries) ->
            val owners = entries.map { it.second }.distinct()
            if (owners.size > 1) {
                owners.forEach { unavailable[it] = "API package $pkg has multiple owners: ${owners.joinToString()}" }
            }
        }
        val apiPackages = exports.associate { (name, owner) -> name.substringBeforeLast('.', "") to owner }
            .toMutableMap()
        nodes.values.forEach { node ->
            node.metadata.apiImports.forEach { imported ->
                // Reserve missing contracts too: a consumer must never define
                // a second copy when its optional provider is absent.
                apiPackages.putIfAbsent(imported.className.substringBeforeLast('.', ""), "")
            }
        }

        nodes.values.forEach { node ->
            node.metadata.apiImports.firstOrNull { !it.optional && it.className !in providers }?.let {
                unavailable[node.id] = "missing API ${it.className}"
            }
            requiredOf(node, providers).firstOrNull { it !in nodes }?.let { missing ->
                unavailable[node.id] = "missing dependency $missing"
            }
        }

        // A required cycle is illegal: every member, and everything that needs a
        // member, is unavailable. Members are reported so the reason names them.
        cycles(nodes.keys.filter { it !in unavailable }, nodes, providers).forEach { cycle ->
            cycle.forEach { id -> unavailable[id] = "required cycle: ${cycle.sorted().joinToString(" -> ")}" }
        }

        propagate(nodes, unavailable, providers)
        val order = topoSort(nodes.keys.filter { it !in unavailable }, nodes, providers)
        return AddonGeneration(
            generation,
            order.map { nodes.getValue(it) },
            unavailable.map { AddonUnavailable(it.key, it.value) },
            providers,
            apiPackages,
        )
    }

    /**
     * Required dependencies only; optional ones never constrain the order.
     *
     * A required API import adds an edge to the addon that declares the export,
     * so the provider registers before its consumer even when the addon did not
     * spell out a `dependency` row.
     */
    private fun requiredOf(
        node: AddonDescriptor,
        providers: Map<String, String> = emptyMap(),
    ): List<String> {
        val declared = node.metadata.dependencies.filter { !it.optional }.map { it.id }
        val apiOwners = node.metadata.apiImports
            .filter { !it.optional }
            .mapNotNull { providers[it.className] }
            .filter { it != node.id }
        return (declared + apiOwners).distinct()
    }

    /** Marks every addon whose required closure contains an unavailable id. */
    private fun propagate(
        nodes: Map<String, AddonDescriptor>,
        unavailable: MutableMap<String, String>,
        providers: Map<String, String>,
    ) {
        var changed: Boolean
        do {
            changed = false
            nodes.values.forEach { node ->
                if (node.id in unavailable) return@forEach
                requiredOf(node, providers).firstOrNull { it in unavailable }?.let { failed ->
                    unavailable[node.id] = "required dependency $failed is unavailable"
                    changed = true
                }
            }
        } while (changed)
    }

    /** Strongly connected components of the required graph that are not singletons. */
    private fun cycles(
        ids: List<String>,
        nodes: Map<String, AddonDescriptor>,
        providers: Map<String, String>,
    ): List<List<String>> {
        val allowed = ids.toSet()
        val index = HashMap<String, Int>()
        val low = HashMap<String, Int>()
        val onStack = HashSet<String>()
        val stack = ArrayDeque<String>()
        val result = mutableListOf<List<String>>()
        var counter = 0

        fun strongConnect(id: String) {
            index[id] = counter
            low[id] = counter
            counter++
            stack.addLast(id)
            onStack += id
            requiredOf(nodes.getValue(id), providers).filter { it in allowed }.forEach { next ->
                if (next !in index) {
                    strongConnect(next)
                    low[id] = minOf(low.getValue(id), low.getValue(next))
                } else if (next in onStack) {
                    low[id] = minOf(low.getValue(id), index.getValue(next))
                }
            }
            if (low[id] == index[id]) {
                val component = mutableListOf<String>()
                while (true) {
                    val member = stack.removeLast()
                    onStack -= member
                    component += member
                    if (member == id) break
                }
                // A single node is only a cycle when it requires itself.
                val selfCycle = component.size == 1 && id in requiredOf(nodes.getValue(id), providers)
                if (component.size > 1 || selfCycle) result += component
            }
        }

        ids.sorted().forEach { if (it !in index) strongConnect(it) }
        return result
    }

    private fun topoSort(
        ids: List<String>,
        nodes: Map<String, AddonDescriptor>,
        providers: Map<String, String>,
    ): List<String> {
        val allowed = ids.toSet()
        val result = ArrayList<String>(ids.size)
        val visited = HashSet<String>()
        fun visit(id: String) {
            if (!visited.add(id)) return
            // Dependencies first, so a provider registers before its consumers.
            requiredOf(nodes.getValue(id), providers).filter { it in allowed }.sorted().forEach(::visit)
            result += id
        }
        ids.sorted().forEach(::visit)
        return result
    }
}
