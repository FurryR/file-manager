package io.furryr.file.addon.runtime

import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkFormatException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/** Verifies the APK itself, not just the presence of a certificate in its ZIP. */
internal object AddonSignatureVerifier {
    fun verify(apk: File, expectedSha256: String = ""): String {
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
