@file:Suppress("DEPRECATION") // FingerprintManager is the only enrollment probe on API 28.

package io.furryr.file.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import io.furryr.file.R

/**
 * Optional biometric confirmation before a sensitive action.
 *
 * The gate never blocks the user by itself: when the device has no usable
 * biometric hardware (or the API level predates any platform support) the
 * action runs directly. A cancelled prompt simply does nothing.
 */
object BiometricGate {
    /** True when the platform reports enrolled biometric hardware. */
    fun isAvailable(context: Context): Boolean {
        // BiometricManager is a normal system service; there is no static
        // factory, so the old reflective Class.forName("...from") probe always
        // failed and let every gated action through.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context.getSystemService(BiometricManager::class.java) ?: return false
            return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
                BiometricManager.BIOMETRIC_SUCCESS
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            val manager = context.getSystemService(BiometricManager::class.java) ?: return false
            return manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
            val manager = context.getSystemService(FingerprintManager::class.java) ?: return false
            return manager.isHardwareDetected && manager.hasEnrolledFingerprints()
        }
        return false
    }

    /**
     * Run [onSuccess] after a biometric confirmation, or immediately when no
     * confirmation is possible. A cancel or a failed authentication leaves the
     * action unrun.
     */
    fun require(
        context: Context,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
    ) {
        val activity = findActivity(context)
        if (activity == null || !isAvailable(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onSuccess()
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = runCatching {
            BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton(activity.getString(R.string.cancel), executor) { _, _ -> }
                .build()
        }.getOrNull()
        if (prompt == null) {
            onSuccess()
            return
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }
        }
        runCatching {
            prompt.authenticate(CancellationSignal(), executor, callback)
        }.onFailure {
            onSuccess()
        }
    }

    private fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
