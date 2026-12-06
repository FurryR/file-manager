import com.android.apksig.ApkVerifier
import org.gradle.api.GradleException
import java.io.File

/** Check APK integrity without requiring the host's signing certificate. */
fun requireVerifiedAddonApk(apk: File) {
    if (!apk.isFile) throw GradleException("Missing addon APK: $apk")
    val result = ApkVerifier.Builder(apk)
        .setMinCheckedPlatformVersion(26)
        .build()
        .verify()
    if (!result.isVerified || result.signerCertificates.isEmpty() ||
        (!result.isVerifiedUsingV2Scheme && !result.isVerifiedUsingV3Scheme)
    ) {
        throw GradleException("Addon APK requires a valid v2/v3 integrity signature: $apk")
    }
}
