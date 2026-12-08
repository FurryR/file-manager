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
 * The catalog row records the accepted size/mtime (`AddonCatalogDatabase`), so
 * an unchanged imported package is verified once and no marker file is written
 * beside it. A changed file falls back to a full pass, so replacing content in
 * app-private storage still requires write access to that storage.
 */
internal object AddonSignatureVerifier {
    /** Full signature pass; returns the SHA-256 of the file. */
    fun verify(apk: File): String {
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
            return digest.digest().joinToString("") { "%02x".format(it) }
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
