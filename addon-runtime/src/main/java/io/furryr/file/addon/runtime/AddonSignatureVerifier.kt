package io.furryr.file.addon.runtime

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkFormatException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/**
 * Verifies the APK itself, not just the presence of a certificate in its ZIP.
 *
 * A package published under its immutable digest is not re-read on every
 * launch: verification leaves a marker beside it with the digest, byte count
 * and mtime, and a matching marker stands in for the full pass. A changed
 * file (size or mtime) falls back to verification, so replacing content in
 * app-private storage still requires read-only access to that storage.
 */
internal object AddonSignatureVerifier {
    private const val MARKER = ".verified"

    fun verify(apk: File, expectedSha256: String = ""): String {
        if (expectedSha256.isNotEmpty() && matchesMarker(apk, expectedSha256)) return expectedSha256
        val digest = verifyFully(apk, expectedSha256)
        if (expectedSha256.isNotEmpty() && apk.parentFile?.name == expectedSha256) writeMarker(apk, digest)
        return digest
    }

    private fun matchesMarker(apk: File, expectedSha256: String): Boolean {
        val rows = runCatching { File(apk.parentFile, MARKER).readLines() }.getOrNull() ?: return false
        if (rows.size < 3) return false
        return rows[0] == expectedSha256 &&
            rows[1].toLongOrNull() == apk.length() &&
            rows[2].toLongOrNull() == apk.lastModified()
    }

    private fun writeMarker(apk: File, digest: String) {
        val parent = apk.parentFile ?: return
        val temporary = File.createTempFile(MARKER, ".tmp", parent)
        try {
            temporary.writeText("${digest}\n${apk.length()}\n${apk.lastModified()}\n")
            temporary.renameTo(File(parent, MARKER))
        } finally {
            temporary.delete()
        }
    }

    private fun verifyFully(apk: File, expectedSha256: String): String {
        try {
            val result = ApkVerifier.Builder(apk)
                .setMinCheckedPlatformVersion(26)
                .build()
                .verify()
            if (!result.isVerified || result.signerCertificates.isEmpty() ||
                (!result.isVerifiedUsingV2Scheme && !result.isVerifiedUsingV3Scheme)
            ) {
                throw AddonDescriptorException("Addon APK has no valid v2/v3 signature")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha256.isNotEmpty() && sha256 != expectedSha256) {
                throw AddonDescriptorException("Addon APK digest does not match the selected package")
            }
            return sha256
        } catch (e: IOException) {
            throw AddonDescriptorException("Cannot verify addon APK: ${e.message}").also { it.initCause(e) }
        } catch (e: ApkFormatException) {
            throw AddonDescriptorException("Malformed addon APK: ${e.message}").also { it.initCause(e) }
        } catch (e: NoSuchAlgorithmException) {
            throw AddonDescriptorException("Unsupported addon signature algorithm: ${e.message}")
                .also { it.initCause(e) }
        }
    }
}
