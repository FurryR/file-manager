package io.furryr.file.apkformat

/** Complete declarations remain in [document]; these projections do not discard unknown attributes. */
class AndroidManifest internal constructor(val document: BinaryXmlDocument) {
    val root: BinaryXmlElement get() = document.root
    val packageName: String = root.attribute("package")?.text.orEmpty()
    val versionCodeMinor: Long = root.androidAttribute("versionCode").unsignedWord()
    val versionCodeMajor: Long = root.androidAttribute("versionCodeMajor").unsignedWord()
    /** Android's long version code, not a sign-extended 32-bit versionCode. */
    val versionCode: Long = (versionCodeMajor shl 32) or versionCodeMinor
    val versionName: String = root.androidAttribute("versionName")?.text.orEmpty()
    val usesSdk: BinaryXmlElement? = root.elements.firstOrNull { it.isManifestElement("uses-sdk") }
    val minSdk: Int = usesSdk?.androidAttribute("minSdkVersion").sdkNumber()
    val targetSdk: Int = usesSdk?.androidAttribute("targetSdkVersion").sdkNumber()
    val application: BinaryXmlElement? = root.elements.firstOrNull { it.isManifestElement("application") }
    val label: String? = application?.androidAttribute("label")?.let {
        if (it.value.referenceId == null) it.text else null
    }
    val labelRes: Int? = application?.androidAttribute("label")?.value?.referenceId
    // Prefer the ordinary icon; a round icon is often adaptive XML, not a bitmap.
    val iconRes: Int? = application?.androidAttribute("icon")?.value?.referenceId
        ?: application?.androidAttribute("roundIcon")?.value?.referenceId
    val components: List<ManifestComponent> = immutableList(application?.elements.orEmpty().mapNotNull { element ->
        val kind = ManifestComponent.Kind.entries.firstOrNull { element.isManifestElement(it.elementName) }
        kind?.let { ManifestComponent(it, element, packageName) }
    })
}

class ManifestComponent internal constructor(
    val kind: Kind,
    /** Includes all component attributes, meta-data, intent-filter attributes and data children. */
    val element: BinaryXmlElement,
    packageName: String,
) {
    enum class Kind(val elementName: String) {
        ACTIVITY("activity"), ACTIVITY_ALIAS("activity-alias"), SERVICE("service"),
        RECEIVER("receiver"), PROVIDER("provider"),
    }

    val className: String? = element.androidAttribute("name")?.text?.let { normalizeClassName(packageName, it) }
    val intentFilters: List<BinaryXmlElement> = immutableList(element.elements.filter { it.isManifestElement("intent-filter") })

    /** `android:launchMode` in the platform's encoding: 0 standard … 4 singleInstancePerTask. */
    val launchMode: Int = element.androidAttribute("launchMode")?.let { attribute ->
        attribute.value.integer ?: LAUNCH_MODES[attribute.text?.lowercase()]
    } ?: 0

    /**
     * A declared `android:taskAffinity`. The task a component lands in is decided
     * by system_server from this static value, so the host cannot substitute one.
     */
    val taskAffinity: String? = element.androidAttribute("taskAffinity")?.text

    /**
     * Attributes the client applies after attach, so the stub does not have to
     * carry them: the framework reads these in-process, not in system_server.
     */
    val screenOrientation: Int = element.androidAttribute("screenOrientation")?.let { it.value.integer ?: ORIENTATIONS[it.text?.lowercase()] } ?: -1
    val softInputMode: Int = element.androidAttribute("windowSoftInputMode")?.value?.integer ?: 0
    val uiOptions: Int = element.androidAttribute("uiOptions")?.value?.integer ?: 0

    /** Enforced by the package manager; a addon component cannot carry it. */
    val permission: String? = element.androidAttribute("permission")?.text
}

private val ORIENTATIONS = mapOf(
    "portrait" to 1, "landscape" to 0, "user" to 2, "behind" to 3, "sensor" to 4,
    "nosensor" to 5, "unspecified" to -1, "sensor_landscape" to 6, "sensor_portrait" to 7,
    "reverse_landscape" to 8, "reverse_portrait" to 9, "full_sensor" to 10,
    "user_landscape" to 11, "user_portrait" to 12, "full_user" to 13, "locked" to 14,
)

private val LAUNCH_MODES = mapOf(
    "standard" to 0, "singletop" to 1, "singletask" to 2, "singleinstance" to 3,
    "singleinstancepertask" to 4,
)

/** Android's relative-name rule; no ClassLoader, Android framework or archive dependency. */
fun normalizeClassName(packageName: String, className: String): String = when {
    className.startsWith('.') -> packageName + className
    '.' !in className -> "$packageName.$className"
    else -> className
}

fun parseManifest(bytes: ByteArray): AndroidManifest {
    val document = parseBinaryXml(bytes)
    if (!document.root.isManifestElement("manifest")) malformed(0, "Android manifest root must be an unqualified manifest element")
    val manifest = AndroidManifest(document)
    if (manifest.packageName.isBlank()) malformed(0, "The APK manifest has no package name")
    return manifest
}

private fun BinaryXmlElement.isManifestElement(name: String): Boolean = this.name == name && namespaceUri == null

private fun BinaryXmlAttribute?.sdkNumber(): Int = this?.value?.integer ?: this?.text?.toIntOrNull() ?: 0

private fun BinaryXmlAttribute?.unsignedWord(): Long {
    if (this == null) return 0
    val result = if (value.type == 0x10 || value.type == 0x11) value.data else {
        val text = text ?: malformed(0, "Manifest attribute $name is not an integer")
        if (text.startsWith("0x", ignoreCase = true)) text.substring(2).toLongOrNull(16) else text.toLongOrNull()
    }
    if (result == null || result !in 0..0xffffffffL) malformed(0, "Manifest attribute $name is not an unsigned 32-bit integer")
    return result
}
