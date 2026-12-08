package io.furryr.file.addon.runtime

import io.furryr.file.apkformat.AndroidManifest
import io.furryr.file.apkformat.ManifestComponent
import io.furryr.file.apkformat.parseManifest
import java.io.File
import java.util.zip.ZipFile

private val PLUGIN_ID = Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")
private const val FORMAT_VERSION = 1
private const val SDK_VERSION = 1
private const val META_PREFIX = "io.furryr.file.addon."
private val NATIVE_PREFIXES = listOf("assets/lib/", "lib/")

data class AddonDependency(val id: String, val optional: Boolean)

data class AddonManifestMetadata(
    val formatVersion: Int,
    val sdkVersion: Int,
    val entryClass: String?,
    val dependencies: List<AddonDependency>,
    /**
     * Cross-addon API types this addon needs. A required import is resolved
     * before `register` runs; an optional one only gates integrations.
     */
    val apiImports: List<ApiImport>,
    /** Contract interfaces this addon exports from `register`. */
    val apiExports: List<String>,
    /** Services this addon runs; the host provides their component identity. */
    val services: List<String>,
    val licenses: List<String>,
    /** Opt-in: registration is declarative and every runtime resource has a managed stop. */
    val hotReload: Boolean = false,
)

/** `io.furryr.file.addon.api` meta-data: `<class>` or `optional:<class>`. */
data class ApiImport(val className: String, val optional: Boolean)

data class AddonDescriptor(
    val id: String,
    val versionCode: Long,
    val versionName: String,
    val packageName: String,
    val label: String?,
    val manifest: AndroidManifest,
    val metadata: AddonManifestMetadata,
    val apkPath: File,
    /**
     * Where the package comes from, persisted in the catalog. Either
     * `builtin:<id>` (host asset, never written to storage) or an absolute path
     * to the one imported APK under `filesDir/addons`. [apkPath] is the
     * process-local path of that package.
     */
    val packageRef: String = apkPath.absolutePath,
    /**
     * What `DexClassLoader` opens. A builtin package is an anonymous descriptor,
     * so its `classes*.dex` entries are extracted into
     * `cacheDir/addons/<id>/` and listed here with `:`; an imported package
     * is its own APK. The dex location is therefore a real path on every
     * launch, which is what an oat file has to match.
     */
    val dexPath: String = apkPath.absolutePath,
    /**
     * Names of the `assets/lib/` and `lib/` entries, captured while the
     * manifest's ZIP was open. Scanning them again would reopen the APK for
     * every addon on every launch, and most addons ship no native payload.
     */
    val nativeEntries: List<String> = emptyList(),
) {
    /**
     * Declared launch mode of one of this addon's activities. The host picks the
     * stub with the same mode, because system_server reads the mode from the
     * component's static entry and decides the task from it.
     */
    fun launchModeOf(className: String): String =
        manifest.components
            .firstOrNull { it.kind == ManifestComponent.Kind.ACTIVITY && it.className == className }
            ?.launchModeName()
            ?: "standard"

    /** Client-side attributes applied after the addon activity is created. */
    fun attributesOf(className: String): ComponentAttributes? =
        manifest.components
            .firstOrNull { it.kind == ManifestComponent.Kind.ACTIVITY && it.className == className }
            ?.let { ComponentAttributes(it.screenOrientation, it.softInputMode, it.uiOptions) }
}

class AddonDescriptorException(message: String) : IllegalArgumentException(message)

/** The manifest's numeric launch mode as the name the stub selection uses. */
private fun ManifestComponent.launchModeName(): String = when (launchMode) {
    1 -> "singleTop"
    2 -> "singleTask"
    3 -> "singleInstance"
    else -> "standard"
}

/**
 * One file: the standard AndroidManifest. Addon-specific values are meta-data,
 * so nothing is declared twice and an APK without our meta-data is not a addon.
 */
object AddonDescriptorParser {
    /**
     * Parses and verifies the package behind [ref].
     *
     * An installed package is verified once and its size/mtime cached in a
     * marker. A builtin package lives inside the signed host APK, so the host
     * signature already covers it and no per-addon pass is needed.
     */
    fun parse(context: android.content.Context, ref: String): AddonDescriptor {
        val resolved = AddonPackages.resolve(context, ref)
        val packageFile = resolved.apk
        if (!isBuiltinAddonRef(ref)) {
            // No marker file: the accepted size/mtime live in the catalog row,
            // so a verification pass costs no cache and survives a cache clear.
            val catalog = AddonCatalogDatabase.shared(context)
            val id = packageFile.nameWithoutExtension
            if (!catalog.isVerified(id, packageFile)) {
                AddonSignatureVerifier.verify(packageFile)
                catalog.markVerified(id, packageFile)
            }
        }
        return read(packageFile, ref, resolved.dexPath)
    }

    /** Parses [apk] after a full signature pass with no marker caching. */
    fun parse(apk: File): AddonDescriptor {
        AddonSignatureVerifier.verify(apk)
        return read(apk, apk.absolutePath, apk.absolutePath)
    }

    private fun read(apk: File, ref: String, dexPath: String): AddonDescriptor {
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw AddonDescriptorException("Missing AndroidManifest.xml")
            val manifest = parseManifest(zip.getInputStream(entry).use { it.readBytes() })
            val id = manifest.packageName
            if (!PLUGIN_ID.matches(id)) throw AddonDescriptorException("invalid addon package $id")
            // The task a component joins is chosen by system_server from this
            // static value; a stub cannot stand in for it, so refuse instead of
            // silently running the addon in the host's own task.
            manifest.components.firstOrNull { it.taskAffinity != null }?.let {
                throw AddonDescriptorException(
                    "taskAffinity is not supported (${it.className} declares ${it.taskAffinity})",
                )
            }
            // singleInstancePerTask arrived in API 31; the host cannot declare a
            // stub for it on the API levels it still supports, so refuse instead
            // of silently running the addon as standard.
            manifest.components.firstOrNull {
                it.kind == ManifestComponent.Kind.ACTIVITY && it.launchMode == 4
            }?.let {
                throw AddonDescriptorException(
                    "singleInstancePerTask is not supported (${it.className})",
                )
            }
            return AddonDescriptor(
                id = id,
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                packageName = id,
                label = manifest.label ?: manifest.application?.androidAttribute("label")?.text,
                manifest = manifest,
                metadata = parseMetadata(manifest),
                apkPath = apk,
                packageRef = ref,
                dexPath = dexPath,
                nativeEntries = zip.entries().asSequence()
                    .filter { !it.isDirectory && NATIVE_PREFIXES.any(it.name::startsWith) }
                    .mapTo(mutableListOf()) { it.name },
            )
        }
    }

    private fun parseMetadata(manifest: AndroidManifest): AddonManifestMetadata {
        val formatVersion = manifest.metaData("format")?.toIntOrNull()
            ?: throw AddonDescriptorException("Missing ${META_PREFIX}format")
        if (formatVersion != FORMAT_VERSION) throw AddonDescriptorException("unsupported formatVersion $formatVersion")
        val sdkVersion = manifest.metaData("sdk")?.toIntOrNull()
            ?: throw AddonDescriptorException("Missing ${META_PREFIX}sdk")
        if (sdkVersion != SDK_VERSION) throw AddonDescriptorException("unsupported sdkVersion $sdkVersion")
        return AddonManifestMetadata(
            formatVersion = formatVersion,
            sdkVersion = sdkVersion,
            entryClass = manifest.metaData("entry"),
            dependencies = manifest.metaDataValues("dependency")
                .flatMap { it.splitMetaValues() }
                .map { value -> AddonDependency(value.removePrefix("optional:"), value.startsWith("optional:")) },
            services = manifest.metaDataValues("service").map {
                io.furryr.file.apkformat.normalizeClassName(manifest.packageName, it)
            },
            apiImports = manifest.metaDataValues("api")
                .flatMap { it.splitMetaValues() }
                .map { value ->
                    val optional = value.startsWith("optional:")
                    ApiImport(
                        optional = optional,
                        className = value.removePrefix("optional:"),
                    )
                },
            apiExports = manifest.metaDataValues("apiExport").flatMap { it.splitMetaValues() },
            licenses = manifest.metaDataValues("license"),
            hotReload = manifest.metaData("hotReload")?.let { value ->
                when (value) {
                    "true", "-1", "1" -> true
                    "false", "0" -> false
                    else -> throw AddonDescriptorException("invalid hotReload value $value")
                }
            } ?: false,
        )
    }

    private fun AndroidManifest.metaElements(name: String) = application?.elements.orEmpty().filter {
        it.name == "meta-data" && it.androidAttribute("name")?.text == META_PREFIX + name
    }

    private fun AndroidManifest.metaData(name: String): String? =
        metaElements(name).firstOrNull()?.androidAttribute("value")
            ?.let { it.text ?: it.value.integer?.toString() }

    private fun AndroidManifest.metaDataValues(name: String): List<String> =
        metaElements(name).mapNotNull { it.androidAttribute("value")?.text }

    /**
     * Manifest merger treats a repeated `<meta-data android:name=...>` as a
     * duplicate element, so one row carries a comma-separated list.
     */
    private fun String.splitMetaValues(): List<String> =
        split(',', ';', ' ', '\n').filter { it.isNotBlank() }
}
