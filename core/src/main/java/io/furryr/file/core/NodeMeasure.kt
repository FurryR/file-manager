package io.furryr.file.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Aggregate facts used to show one overall progress bar for a batch operation. */
data class NodeTotals(val bytes: Long, val items: Long)

/** Sum a node tree recursively. Unknown or unreadable sizes count as zero. */
suspend fun measureNode(node: VNode): NodeTotals {
    var bytes = 0L
    var items = 0L
    suspend fun visit(current: VNode) {
        currentCoroutineContext().ensureActive()
        items++
        when (current) {
            is VFolder -> for (child in current.listNodes().getOrThrow()) visit(child)
            is VFile -> {
                val size = runCatchingCancellable { current.stat().getOrThrow().size }.getOrDefault(0L)
                bytes += size.coerceAtLeast(0L)
            }
            else -> Unit
        }
    }
    visit(node)
    return NodeTotals(bytes, items)
}

suspend fun measureNodes(nodes: List<VNode>): NodeTotals {
    var bytes = 0L
    var items = 0L
    for (node in nodes) {
        val total = measureNode(node)
        bytes += total.bytes
        items += total.items
    }
    return NodeTotals(bytes, items)
}
