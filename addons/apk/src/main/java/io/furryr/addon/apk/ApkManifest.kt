package io.furryr.addon.apk

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.furryr.file.apkformat.BinaryXmlElement
import io.furryr.file.apkformat.ResourceTable
import io.furryr.file.apkformat.parseBinaryXml
import io.furryr.file.apkformat.parseManifest
import io.furryr.file.apkformat.parseResourceTable
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.source.OpenMode
import java.io.ByteArrayOutputStream

internal data class ApkManifestInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val label: String?,
    val icon: ImageBitmap?,
)

/**
 * Reads APK facts through the registered archive view.
 *
 * Only `AndroidManifest.xml`, `resources.arsc` and the best icon entry are
 * read. The archive proxy owns the zip index, so a seekable remote APK is
 * never copied whole.
 */
internal object ApkManifest {
    suspend fun read(folder: VFolder): ApkManifestInfo {
        val raw = parseManifest(readEntry(folder, "AndroidManifest.xml")
            ?: error("The APK has no AndroidManifest.xml"))
        val table = runCatching {
            parseResourceTable(readEntry(folder, "resources.arsc")
                ?: error("The APK has no resources.arsc"))
        }.getOrNull()
        val label = raw.label ?: raw.labelRes?.let { table?.resolveString(it) }
        val iconIds = listOfNotNull(
            raw.application?.androidAttribute("icon")?.value?.referenceId,
            raw.application?.androidAttribute("roundIcon")?.value?.referenceId,
        ).distinct()
        val icon = table?.let { resources ->
            iconIds.firstNotNullOfOrNull { resources.resolveIcon(it, folder) }
        }
        return ApkManifestInfo(
            packageName = raw.packageName,
            versionName = raw.versionName,
            versionCode = raw.versionCode,
            minSdk = raw.minSdk,
            targetSdk = if (raw.targetSdk > 0) raw.targetSdk else raw.minSdk,
            label = label,
            icon = icon,
        )
    }

    private suspend fun ResourceTable.resolveIcon(
        id: Int,
        folder: VFolder,
        depth: Int = 0,
    ): ImageBitmap? {
        if (depth > 8) return null
        for (path in iconCandidatePaths(id)) {
            val bytes = readEntry(folder, path) ?: continue
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap != null) return bitmap.asImageBitmap()
            for (reference in iconReferences(bytes)) {
                resolveIcon(reference, folder, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** Adaptive icon / inset / layer-list wrappers point at another drawable resource. */
    private fun iconReferences(bytes: ByteArray): List<Int> {
        val root = runCatching { parseBinaryXml(bytes).root }.getOrNull() ?: return emptyList()
        fun drawableRef(element: BinaryXmlElement, name: String): Int? =
            (element.androidAttribute(name) ?: element.attribute(name))?.value?.referenceId
        return when (root.name) {
            "adaptive-icon" -> listOfNotNull(
                drawableRef(root, "foreground"),
                drawableRef(root, "monochrome"),
            )
            "inset" -> listOfNotNull(drawableRef(root, "drawable"))
            "bitmap" -> listOfNotNull(drawableRef(root, "src"))
            "layer-list" -> root.elements.mapNotNull { drawableRef(it, "drawable") }.reversed()
            else -> emptyList()
        }
    }

    private suspend fun readEntry(folder: VFolder, path: String): ByteArray? {
        var current = folder
        val segments = path.trim('/').split('/')
        for ((index, segment) in segments.withIndex()) {
            if (index == segments.lastIndex) {
                val file = current.child(segment).getOrNull() as? VFile ?: return null
                val source = file.open(OpenMode.READ).getOrNull() ?: return null
                return source.use { readAll(it) }
            }
            current = current.child(segment).getOrNull() as? VFolder ?: return null
        }
        return null
    }

    private fun readAll(source: io.furryr.file.core.source.FileSource): ByteArray {
        val output = ByteArrayOutputStream()
        var offset = 0L
        while (true) {
            val chunk = source.readChunk(offset, 64 * 1024)
            if (chunk.isEmpty()) break
            output.write(chunk)
            offset += chunk.size
        }
        return output.toByteArray()
    }

}
