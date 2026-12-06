package io.furryr.file.apkformat

import java.util.ArrayDeque
import java.util.Collections

/** Resource lookup needs no Android Resources, VFS, archive addon or bitmap decoder. */
class ResourceTable internal constructor(
    packageIds: Set<Int>,
    private val values: Map<Int, List<ResourceValue>>,
) {
    val packageIds: Set<Int> = Collections.unmodifiableSet(packageIds)

    /** First string in table order, following resource aliases; absent/framework-only IDs return null. */
    fun resolveString(id: Int): String? = resolve(id).firstNotNullOfOrNull { it.value.string }

    /** Density-ranked paths, including XML candidates; the caller chooses which formats it can decode. */
    fun iconCandidatePaths(id: Int): List<String> = immutableList(
        resolve(id).filter { it.value.type == 0x03 }
            .sortedByDescending { densityRank(it.density) }
            .mapNotNull { it.value.string }.distinct(),
    )

    private fun resolve(id: Int): List<ResourceValue> {
        class Frame(val id: Int, val entries: Iterator<ResourceValue>)
        val result = ArrayList<ResourceValue>()
        val active = HashSet<Int>()
        val complete = HashSet<Int>()
        val stack = ArrayDeque<Frame>()
        active += id
        stack.addLast(Frame(id, values[id].orEmpty().iterator()))
        while (stack.isNotEmpty()) {
            val frame = stack.peekLast()
            if (!frame.entries.hasNext()) {
                stack.removeLast()
                active.remove(frame.id)
                complete += frame.id
                continue
            }
            val entry = frame.entries.next()
            val reference = entry.value.referenceId
            if (reference == null) {
                result += entry
            } else {
                if (reference in active) malformed(entry.offset, "Cyclic resource reference to 0x${reference.toUInt().toString(16)}")
                if (reference in complete) continue
                active += reference
                stack.addLast(Frame(reference, values[reference].orEmpty().iterator()))
            }
        }
        return result
    }
}

internal data class ResourceValue(val value: BinaryValue, val density: Int, val offset: Int)

private fun densityRank(density: Int): Int = when (density) {
    0 -> 160
    0xfffe -> 100_000
    0xffff -> -1
    else -> density
}

/** Parses one complete resources.arsc entry, including sparse, offset16 and compact resource entries. */
fun parseResourceTable(bytes: ByteArray): ResourceTable {
    val root = rootChunk(bytes, 0x0002, "an Android resource table")
    root.requireHeader(12)
    val expectedPackages = u32(bytes, 8)
    val packages = LinkedHashSet<Int>()
    val values = HashMap<Int, MutableList<ResourceValue>>()
    var strings: StringPool? = null
    var packageCount = 0L
    var offset = root.body
    while (offset < root.end) {
        val child = chunk(bytes, offset, root.end)
        when (child.type) {
            0x0001 -> {
                if (strings != null || packageCount != 0L) malformed(offset, "Duplicate or misplaced global resource string pool")
                strings = StringPool(bytes, child)
            }
            0x0200 -> {
                val pool = strings ?: malformed(offset, "Resource package precedes global string pool")
                val packageId = parsePackage(bytes, child, pool, values)
                if (!packages.add(packageId)) malformed(offset + 8, "Duplicate resource package ID $packageId")
                packageCount++
            }
            else -> malformed(offset, "Unsupported resource-table chunk 0x${child.type.toString(16)}")
        }
        offset = child.end
    }
    if (packageCount != expectedPackages) malformed(8, "Resource table declares $expectedPackages packages but contains $packageCount")
    if (strings == null) malformed(root.end, "Resource table string pool is missing")
    return ResourceTable(packages, values)
}

private fun parsePackage(
    bytes: ByteArray,
    pkg: Chunk,
    strings: StringPool,
    values: MutableMap<Int, MutableList<ResourceValue>>,
): Int {
    pkg.requireHeader(284)
    val packageId = u32(bytes, pkg.start + 8)
    if (packageId > 0xff) malformed(pkg.start + 8, "Resource package ID $packageId exceeds 8 bits")
    if ((0 until 128).none { u16(bytes, pkg.start + 12 + it * 2) == 0 }) {
        malformed(pkg.start + 12, "Resource package name is not terminated")
    }
    val typeOffset = index32(bytes, pkg.start + 268, "Type string-pool offset")
    val keyOffset = index32(bytes, pkg.start + 276, "Key string-pool offset")
    val typeIdOffset = if (pkg.headerSize >= 288) u32(bytes, pkg.start + 284) else 0L
    if (typeIdOffset > 0xff) malformed(pkg.start + 284, "Resource type ID offset exceeds 8 bits")
    val children = ArrayList<Chunk>()
    val pools = HashMap<Int, StringPool>()
    var offset = pkg.body
    while (offset < pkg.end) {
        val child = chunk(bytes, offset, pkg.end)
        children += child
        if (child.type == 0x0001) pools[offset - pkg.start] = StringPool(bytes, child)
        offset = child.end
    }
    val types = pools[typeOffset] ?: malformed(pkg.start + 268, "Type string-pool offset does not point to a package string pool")
    val keys = pools[keyOffset] ?: malformed(pkg.start + 276, "Key string-pool offset does not point to a package string pool")
    for (child in children) {
        when (child.type) {
            0x0001 -> Unit
            0x0201 -> parseType(bytes, child, packageId.toInt(), typeIdOffset.toInt(), strings, types, keys, values)
            0x0202 -> {
                child.requireHeader(16)
                val id = bytes[child.start + 8].toInt() and 0xff
                if (id == 0 || id > types.size || id.toLong() + typeIdOffset > 0xff) malformed(child.start + 8, "Invalid resource type-spec ID $id")
                val count = u32(bytes, child.start + 12)
                if (count > 0x10000) malformed(child.start + 12, "Resource type-spec entry count exceeds 16-bit IDs")
                bounds(child.body, count * 4, child.end, "Truncated resource type-spec flags")
            }
            // These optional structures do not supply string/icon values. Validate their fixed arrays.
            0x0203 -> {
                child.requireHeader(12)
                bounds(child.body, u32(bytes, child.start + 8) * 260, child.end, "Truncated resource library mapping")
            }
            0x0204 -> {
                child.requireHeader(1032)
                var policyOffset = child.body
                while (policyOffset < child.end) {
                    val policy = chunk(bytes, policyOffset, child.end)
                    if (policy.type != 0x0205) malformed(policyOffset, "Unexpected chunk in resource overlay declaration")
                    policy.requireHeader(16)
                    bounds(policy.body, u32(bytes, policy.start + 12) * 4, policy.end, "Truncated resource overlay policy")
                    policyOffset = policy.end
                }
            }
            0x0205 -> {
                child.requireHeader(16)
                bounds(child.body, u32(bytes, child.start + 12) * 4, child.end, "Truncated resource overlay policy")
            }
            0x0206 -> {
                child.requireHeader(12)
                bounds(child.body, u32(bytes, child.start + 8) * 8, child.end, "Truncated staged resource aliases")
            }
            else -> malformed(child.start, "Unsupported resource-package chunk 0x${child.type.toString(16)}")
        }
    }
    return packageId.toInt()
}

private fun parseType(
    bytes: ByteArray,
    type: Chunk,
    packageId: Int,
    typeIdOffset: Int,
    strings: StringPool,
    types: StringPool,
    keys: StringPool,
    values: MutableMap<Int, MutableList<ResourceValue>>,
) {
    type.requireHeader(24)
    val typeId = bytes[type.start + 8].toInt() and 0xff
    if (typeId == 0 || typeId > types.size || typeId + typeIdOffset > 0xff) malformed(type.start + 8, "Invalid resource type ID $typeId")
    val flags = bytes[type.start + 9].toInt() and 0xff
    if (flags and 0x03 != flags || flags == 0x03) malformed(type.start + 9, "Unsupported resource offset flags 0x${flags.toString(16)}")
    val entryCount = index32(bytes, type.start + 12, "Resource entry count")
    if (entryCount > 0x10000) malformed(type.start + 12, "Resource entry count exceeds 16-bit IDs")
    val entriesStart = index32(bytes, type.start + 16, "Resource entry data offset")
    val configSize = u32(bytes, type.start + 20)
    if (configSize < 4 || configSize > type.headerSize - 20L) malformed(type.start + 20, "Resource configuration escapes its type header")
    val density = if (configSize >= 16) u16(bytes, type.start + 34) else 0
    val offsetWidth = if (flags and 0x02 != 0) 2 else 4
    val offsetBytes = entryCount.toLong() * offsetWidth
    bounds(type.body, offsetBytes, type.end, "Truncated resource entry offsets")
    if (entriesStart < type.headerSize.toLong() + offsetBytes || entriesStart > type.size) {
        malformed(type.start + 16, "Resource entry data overlaps offsets or escapes its type chunk")
    }
    val dataStart = type.start + entriesStart
    var previousSparseIndex = -1
    repeat(entryCount) { index ->
        val at = type.body + index * offsetWidth
        val entryIndex: Int
        val relative: Long
        when {
            flags and 0x01 != 0 -> {
                entryIndex = u16(bytes, at)
                if (entryIndex <= previousSparseIndex) malformed(at, "Sparse resource indices are not strictly increasing")
                previousSparseIndex = entryIndex
                relative = u16(bytes, at + 2).toLong() * 4
            }
            flags and 0x02 != 0 -> {
                entryIndex = index
                val raw = u16(bytes, at)
                relative = if (raw == 0xffff) -1 else raw.toLong() * 4
            }
            else -> {
                entryIndex = index
                val raw = u32(bytes, at)
                relative = if (raw == 0xffffffffL) -1 else raw
            }
        }
        if (relative < 0) return@repeat
        bounds(dataStart, relative + 8, type.end, "Resource entry $entryIndex escapes its type chunk")
        val entry = dataStart + relative.toInt()
        val entryFlags = u16(bytes, entry + 2)
        val compact = entryFlags and 0x0008 != 0
        val complex = entryFlags and 0x0001 != 0
        if (compact && complex) malformed(entry, "A compact resource entry cannot be complex")
        val key = if (compact) u16(bytes, entry).toLong() else u32(bytes, entry + 4)
        keys.get(key, entry)
        val value: BinaryValue
        if (compact) {
            val valueType = entryFlags ushr 8
            val data = u32(bytes, entry + 4)
            value = BinaryValue(valueType, data, if (valueType == 0x03) strings.get(data, entry + 4) else null)
        } else {
            val entrySize = u16(bytes, entry)
            if (entrySize < if (complex) 16 else 8) malformed(entry, "Resource entry header is too short: $entrySize")
            bounds(entry, entrySize.toLong(), type.end, "Resource entry header escapes its type chunk")
            if (complex) {
                val count = u32(bytes, entry + 12)
                val maps = entry + entrySize
                bounds(maps, count * 12, type.end, "Truncated complex resource values")
                repeat(count.toInt()) { mapIndex ->
                    val map = maps + mapIndex * 12
                    val mapValueSize = u16(bytes, map + 4)
                    if (mapValueSize != 8) malformed(map + 4, "Complex resource value must occupy 8 bytes")
                    readValue(bytes, map + 4, map + 12, strings)
                }
                return@repeat
            }
            value = readValue(bytes, entry + entrySize, type.end, strings)
        }
        val id = (packageId shl 24) or ((typeId + typeIdOffset) shl 16) or entryIndex
        values.getOrPut(id) { ArrayList() } += ResourceValue(value, density, entry)
    }
}
