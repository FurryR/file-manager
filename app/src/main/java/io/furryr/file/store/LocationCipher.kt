package io.furryr.file.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES/GCM envelope for a provider-owned location payload.
 *
 * The payload holds connection fields (hosts, tokens, paths), so the app-owned
 * table stores it encrypted at rest. The Android Keystore key never leaves the
 * device and Android backup cannot read it, which also keeps a restored
 * database from being useful on another device.
 *
 * Format: `v1:` + base64(iv) + `:` + base64(ciphertext); anything else is a
 * corrupt row rather than a pre-encryption payload.
 */
internal object LocationCipher {
    private const val ALIAS = "io.furryr.file.locations"
    private const val PREFIX = "v1:"

    @Volatile
    private var cached: SecretKey? = null

    fun encrypt(context: Context, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(plain)
        return buildString {
            append(PREFIX)
            append(Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            append(':')
            append(Base64.encodeToString(data, Base64.NO_WRAP))
        }.toByteArray(Charsets.UTF_8)
    }

    fun decrypt(context: Context, stored: ByteArray): ByteArray {
        val text = String(stored, Charsets.UTF_8)
        require(text.startsWith(PREFIX)) { "Unencrypted location payload" }
        val parts = text.removePrefix(PREFIX).split(':', limit = 2)
        require(parts.size == 2) { "Invalid location payload" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            key(),
            GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)),
        )
        return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
    }

    private fun key(): SecretKey {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(ALIAS, null) as? SecretKey
            val created = existing ?: KeyGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .run {
                    init(
                        KeyGenParameterSpec.Builder(
                            ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build(),
                    )
                    generateKey()
                }
            cached = created
            return created
        }
    }
}
