package io.furryr.file.apkformat

/** An attribute retains its namespace, framework resource ID, raw spelling and typed value. */
data class BinaryXmlAttribute(
    val namespaceUri: String?,
    val name: String,
    val nameResourceId: Int?,
    val rawValue: String?,
    val value: BinaryValue,
) {
    val text: String? get() = value.string ?: rawValue
}

sealed interface BinaryXmlEvent {
    val lineNumber: Long
    val comment: String?

    data class StartNamespace(
        val prefix: String?, val uri: String,
        override val lineNumber: Long, override val comment: String?,
    ) : BinaryXmlEvent

    data class EndNamespace(
        val prefix: String?, val uri: String,
        override val lineNumber: Long, override val comment: String?,
    ) : BinaryXmlEvent

    class StartElement internal constructor(
        val namespaceUri: String?, val name: String,
        attributes: List<BinaryXmlAttribute>,
        val idAttributeIndex: Int?, val classAttributeIndex: Int?, val styleAttributeIndex: Int?,
        override val lineNumber: Long, override val comment: String?,
    ) : BinaryXmlEvent {
        val attributes: List<BinaryXmlAttribute> = immutableList(attributes)
    }

    data class EndElement(
        val namespaceUri: String?, val name: String,
        override val lineNumber: Long, override val comment: String?,
    ) : BinaryXmlEvent

    data class Text(
        val text: String, val value: BinaryValue,
        override val lineNumber: Long, override val comment: String?,
    ) : BinaryXmlEvent, BinaryXmlNode
}

sealed interface BinaryXmlNode

/** Children and attributes are immutable; [start]/[end] retain both element records. */
class BinaryXmlElement internal constructor(
    val start: BinaryXmlEvent.StartElement,
    val end: BinaryXmlEvent.EndElement,
    children: List<BinaryXmlNode>,
) : BinaryXmlNode {
    val namespaceUri: String? get() = start.namespaceUri
    val name: String get() = start.name
    val attributes: List<BinaryXmlAttribute> get() = start.attributes
    val children: List<BinaryXmlNode> = immutableList(children)
    val elements: List<BinaryXmlElement> = immutableList(children.filterIsInstance<BinaryXmlElement>())

    fun attribute(name: String, namespaceUri: String? = null): BinaryXmlAttribute? =
        attributes.firstOrNull { it.name == name && it.namespaceUri == namespaceUri }

    fun androidAttribute(name: String): BinaryXmlAttribute? = attribute(name, ANDROID_NAMESPACE)
}

class BinaryXmlDocument internal constructor(val root: BinaryXmlElement, events: List<BinaryXmlEvent>) {
    /** Original namespace/start/end/text order, including namespace scope exits after the root. */
    val events: List<BinaryXmlEvent> = immutableList(events)
}

const val ANDROID_NAMESPACE: String = "http://schemas.android.com/apk/res/android"

/** Parses an entire Android binary XML entry. Unknown node chunks fail, rather than lose declarations. */
fun parseBinaryXml(bytes: ByteArray): BinaryXmlDocument {
    val root = rootChunk(bytes, 0x0003, "an Android binary XML document")
    var strings: StringPool? = null
    var resourceMap: IntArray? = null
    val events = ArrayList<BinaryXmlEvent>()
    class OpenElement(val start: BinaryXmlEvent.StartElement) {
        val children = ArrayList<BinaryXmlNode>()
    }
    data class Namespace(val prefix: String?, val uri: String, val depth: Int)
    val elements = ArrayList<OpenElement>()
    val namespaces = ArrayList<Namespace>()
    var documentElement: BinaryXmlElement? = null
    var offset = root.body
    while (offset < root.end) {
        val node = chunk(bytes, offset, root.end)
        when (node.type) {
            0x0001 -> {
                if (strings != null || events.isNotEmpty()) malformed(offset, "Duplicate or misplaced XML string pool")
                strings = StringPool(bytes, node)
            }
            0x0180 -> {
                val pool = strings ?: malformed(offset, "XML resource map precedes its string pool")
                if (resourceMap != null || events.isNotEmpty()) malformed(offset, "Duplicate or misplaced XML resource map")
                val length = node.end - node.body
                if (length % 4 != 0 || length / 4 > pool.size) malformed(offset, "XML resource map does not fit its string pool")
                resourceMap = IntArray(length / 4) { u32(bytes, node.body + it * 4).toInt() }
            }
            in 0x0100..0x0104 -> {
                val pool = strings ?: malformed(offset, "XML node precedes its string pool")
                node.requireHeader(16)
                val line = u32(bytes, offset + 8)
                val comment = pool.optional(u32(bytes, offset + 12), offset + 12)
                val ext = node.body
                fun string(at: Int): String = pool.get(u32(bytes, at), at)
                fun optional(at: Int): String? = pool.optional(u32(bytes, at), at)
                when (node.type) {
                    0x0100, 0x0101 -> {
                        bounds(ext, 8, node.end, "Truncated XML namespace record")
                        val prefix = optional(ext)
                        val uri = string(ext + 4)
                        if (node.type == 0x0100) {
                            if (documentElement != null && elements.isEmpty()) malformed(offset, "Namespace starts after document element")
                            if (namespaces.any { it.prefix == prefix && it.depth == elements.size }) {
                                malformed(offset, "Duplicate namespace prefix ${prefix.orEmpty()} in the same scope")
                            }
                            namespaces += Namespace(prefix, uri, elements.size)
                            events += BinaryXmlEvent.StartNamespace(prefix, uri, line, comment)
                        } else {
                            val index = namespaces.indexOfLast { it.prefix == prefix && it.uri == uri }
                            if (index < 0 || namespaces[index].depth != elements.size) malformed(offset, "Unmatched XML namespace end for ${prefix.orEmpty()}: $uri")
                            namespaces.removeAt(index)
                            events += BinaryXmlEvent.EndNamespace(prefix, uri, line, comment)
                        }
                    }
                    0x0102 -> {
                        bounds(ext, 20, node.end, "Truncated XML start element")
                        if (elements.isEmpty() && documentElement != null) malformed(offset, "Multiple document elements")
                        val namespaceUri = optional(ext)
                        val name = string(ext + 4)
                        val attributeStart = u16(bytes, ext + 8)
                        val attributeSize = u16(bytes, ext + 10)
                        val count = u16(bytes, ext + 12)
                        if (attributeStart < 20 || attributeSize < 20) malformed(ext + 8, "Invalid XML attribute start $attributeStart/size $attributeSize")
                        bounds(ext, attributeStart.toLong() + count.toLong() * attributeSize, node.end, "XML attributes escape their element chunk")
                        fun special(at: Int): Int? {
                            val index = u16(bytes, at)
                            if (index > count) malformed(at, "Special attribute index $index exceeds attribute count $count")
                            return if (index == 0) null else index - 1
                        }
                        val attributes = ArrayList<BinaryXmlAttribute>(count)
                        val names = HashSet<Pair<String?, String>>()
                        repeat(count) { index ->
                            val at = ext + attributeStart + index * attributeSize
                            val ns = optional(at)
                            val attributeNameIndex = u32(bytes, at + 4)
                            val attributeName = pool.get(attributeNameIndex, at + 4)
                            if (!names.add(ns to attributeName)) malformed(at, "Duplicate XML attribute $attributeName in namespace $ns")
                            val resourceId = resourceMap?.getOrNull(attributeNameIndex.toInt())?.takeIf { it != 0 }
                            attributes += BinaryXmlAttribute(
                                ns, attributeName, resourceId, optional(at + 8),
                                readValue(bytes, at + 12, at + attributeSize, pool),
                            )
                        }
                        val start = BinaryXmlEvent.StartElement(
                            namespaceUri, name, attributes,
                            special(ext + 14), special(ext + 16), special(ext + 18), line, comment,
                        )
                        elements += OpenElement(start)
                        events += start
                    }
                    0x0103 -> {
                        bounds(ext, 8, node.end, "Truncated XML end element")
                        val namespaceUri = optional(ext)
                        val name = string(ext + 4)
                        val opened = elements.lastOrNull() ?: malformed(offset, "XML end element $name has no start")
                        if (opened.start.name != name || opened.start.namespaceUri != namespaceUri) {
                            malformed(offset, "XML end element {$namespaceUri}$name does not match {${opened.start.namespaceUri}}${opened.start.name}")
                        }
                        if (namespaces.any { it.depth >= elements.size }) malformed(offset, "Unclosed namespace scope inside element $name")
                        elements.removeAt(elements.lastIndex)
                        val end = BinaryXmlEvent.EndElement(namespaceUri, name, line, comment)
                        val element = BinaryXmlElement(opened.start, end, opened.children)
                        if (elements.isEmpty()) documentElement = element else elements.last().children += element
                        events += end
                    }
                    0x0104 -> {
                        bounds(ext, 12, node.end, "Truncated XML text record")
                        val parent = elements.lastOrNull() ?: malformed(offset, "XML text outside document element")
                        val text = BinaryXmlEvent.Text(string(ext), readValue(bytes, ext + 4, node.end, pool), line, comment)
                        parent.children += text
                        events += text
                    }
                }
            }
            else -> malformed(offset, "Unsupported binary XML chunk 0x${node.type.toString(16)}")
        }
        offset = node.end
    }
    if (elements.isNotEmpty()) malformed(root.end, "Unclosed XML element ${elements.last().start.name}")
    if (namespaces.isNotEmpty()) malformed(root.end, "Unclosed XML namespace ${namespaces.last().uri}")
    return BinaryXmlDocument(documentElement ?: malformed(root.end, "XML document has no root element"), events)
}
