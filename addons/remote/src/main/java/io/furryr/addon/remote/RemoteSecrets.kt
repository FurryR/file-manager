package io.furryr.addon.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.furryr.addon.remote.api.AlistLocation
import io.furryr.addon.remote.api.SshLocation
import io.furryr.file.addon.api.location.LocationStore
import io.furryr.file.provider.model.FtpServer
import io.furryr.file.provider.model.SftpServer
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted remote credentials: identities and trusted SSH host keys.
 *
 * A connection payload stores only an identity id; the secret itself and the
 * host key live here. The envelope is AES/GCM encrypted with an Android Keystore
 * key and stored in this addon's database, never in Android backup.
 */
internal object RemoteSecrets {
    data class Identity(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val password: String = "",
        val privateKey: String = "",
        val passphrase: String = "",
    ) {
        val usesPrivateKey: Boolean get() = privateKey.isNotBlank()
    }

    data class TrustedHost(val host: String, val port: Int, val key: String) {
        val fingerprint: String get() = "SHA256:" + Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(Base64.decode(key, Base64.NO_WRAP)),
            Base64.NO_WRAP or Base64.NO_PADDING,
        )
    }

    private const val ALIAS = "io.furryr.file.addon.remote.secrets"
    private lateinit var context: Context
    private var store: LocationStore? = null
    private var loaded = false
    private var savedIdentities = emptyList<Identity>()
    private var savedHosts = emptyList<TrustedHost>()

    @Synchronized
    fun configure(context: Context, locations: LocationStore) {
        this.context = context.applicationContext
        RemoteDatabase.reset()
        store = locations
        loaded = false
        savedIdentities = emptyList()
        savedHosts = emptyList()
    }

    // ── identities ─────────────────────────────────────────────────────────

    @Synchronized
    fun identities(): List<Identity> {
        load()
        return savedIdentities.toList()
    }

    @Synchronized
    fun identity(id: String): Identity? {
        if (id.isBlank()) return null
        load()
        return savedIdentities.firstOrNull { it.id == id }
    }

    @Synchronized
    fun putIdentity(identity: Identity) {
        load()
        require(identity.name.isNotBlank()) { RemoteStrings.text("remote_identity_name_required") }
        require(identity.password.isNotBlank() || identity.privateKey.isNotBlank()) {
            RemoteStrings.text("remote_identity_secret_required")
        }
        if (identity.usesPrivateKey) {
            require(references(identity.id).none { it.provider != "ssh" }) {
                RemoteStrings.text("remote_identity_password_only")
            }
        }
        val previous = savedIdentities
        savedIdentities = savedIdentities.filterNot { it.id == identity.id } +
            identity.copy(name = identity.name.trim())
        try {
            write()
        } catch (failure: Throwable) {
            savedIdentities = previous
            throw failure
        }
        forget(references(identity.id))
    }

    @Synchronized
    fun deleteIdentity(id: String) {
        load()
        require(references(id).isEmpty()) { RemoteStrings.text("remote_identity_in_use") }
        val previous = savedIdentities
        savedIdentities = savedIdentities.filterNot { it.id == id }
        try {
            write()
        } catch (failure: Throwable) {
            savedIdentities = previous
            throw failure
        }
    }

    // ── trusted host keys ──────────────────────────────────────────────────

    @Synchronized
    fun trustedHosts(): List<TrustedHost> {
        load()
        return savedHosts.sortedBy { it.host }
    }

    @Synchronized
    fun trustedHost(host: String, port: Int): TrustedHost? {
        load()
        return savedHosts.firstOrNull { it.host.equals(host, ignoreCase = true) && it.port == port }
    }

    @Synchronized
    fun trustHost(host: TrustedHost) {
        load()
        require(host.host.isNotBlank() && host.port in 1..65535 && decode(host.key).isNotEmpty()) {
            RemoteStrings.text("remote_host_invalid")
        }
        val previous = savedHosts
        savedHosts = savedHosts.filterNot {
            it.host.equals(host.host, ignoreCase = true) && it.port == host.port
        } + TrustedHost(host.host.lowercase(Locale.ROOT), host.port, host.key)
        try {
            write()
        } catch (failure: Throwable) {
            savedHosts = previous
            throw failure
        }
        forget(referencesHost(host.host, host.port))
    }

    @Synchronized
    fun removeHost(host: String, port: Int) {
        load()
        val previous = savedHosts
        savedHosts = savedHosts.filterNot {
            it.host.equals(host, ignoreCase = true) && it.port == port
        }
        try {
            write()
        } catch (failure: Throwable) {
            savedHosts = previous
            throw failure
        }
        forget(referencesHost(host, port))
    }

    // ── resolution ─────────────────────────────────────────────────────────

    fun resolveFtp(server: FtpServer): FtpServer =
        server.copy(password = identity(server.identityId)?.password.orEmpty())

    fun resolveSftp(server: SftpServer): SftpServer =
        server.copy(password = identity(server.identityId)?.password.orEmpty())

    fun resolveAlist(location: AlistLocation): AlistLocation =
        location.copy(password = identity(location.identityId)?.password.orEmpty())

    fun resolveSsh(location: SshLocation): SshLocation {
        val identity = identity(location.identityId)
        return location.copy(
            password = identity?.password.orEmpty(),
            privateKey = identity?.privateKey.orEmpty(),
            passphrase = identity?.passphrase.orEmpty(),
            hostKey = trustedHost(location.host, location.port)?.key.orEmpty(),
        )
    }

    // ── references ─────────────────────────────────────────────────────────

    private class Reference(val provider: String, val id: String)

    private fun references(identityId: String): List<Reference> {
        if (identityId.isBlank()) return emptyList()
        return store?.allRecords().orEmpty().mapNotNull { record ->
            runCatching { JSONObject(String(record.payload)) }.getOrNull()
                ?.takeIf { it.optString("identityId") == identityId }
                ?.let { Reference(record.provider, record.id) }
        }
    }

    private fun referencesHost(host: String, port: Int): List<Reference> =
        store?.allRecords().orEmpty().mapNotNull { record ->
            val value = runCatching { JSONObject(String(record.payload)) }.getOrNull()
                ?: return@mapNotNull null
            if (record.provider != "ssh" && record.provider != "sftp") return@mapNotNull null
            val matches = value.optString("host").equals(host, ignoreCase = true) &&
                value.optInt("port", 22) == port
            if (matches) Reference(record.provider, record.id) else null
        }

    private fun forget(references: List<Reference>) {
        references.forEach { RemoteProviders.forget(it.id) }
    }

    // ── storage ────────────────────────────────────────────────────────────

    private fun load() {
        if (loaded) return
        val envelope = RemoteDatabase.envelope(context)
        if (envelope == null) {
            loaded = true
            return
        }
        val root = JSONObject(decrypt(envelope))
        val identities = root.optJSONArray("identities")?.let { rows ->
            (0 until rows.length()).map { index ->
                rows.getJSONObject(index).let { row ->
                    Identity(
                        id = row.getString("id"),
                        name = row.getString("name"),
                        password = row.optString("password"),
                        privateKey = row.optString("privateKey"),
                        passphrase = row.optString("passphrase"),
                    )
                }
            }
        }.orEmpty()
        savedHosts = root.optJSONArray("hosts")?.let { rows ->
            (0 until rows.length()).map { index ->
                rows.getJSONObject(index).let { row ->
                    TrustedHost(row.getString("host"), row.getInt("port"), row.getString("key"))
                }
            }
        }.orEmpty()
        // A failed read must never let the next write overwrite the store with empty lists.
        savedIdentities = identities
        loaded = true
    }

    private fun decrypt(envelope: ByteArray): String {
        val root = JSONObject(envelope.toString(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, decode(root.getString("iv"))))
        return String(cipher.doFinal(decode(root.getString("data"))), Charsets.UTF_8)
    }

    private fun write() {
        val payload = JSONObject()
            .put("identities", JSONArray().apply {
                savedIdentities.forEach { identity ->
                    put(
                        JSONObject()
                            .put("id", identity.id)
                            .put("name", identity.name)
                            .put("password", identity.password)
                            .put("privateKey", identity.privateKey)
                            .put("passphrase", identity.passphrase),
                    )
                }
            })
            .put("hosts", JSONArray().apply {
                savedHosts.forEach { host ->
                    put(
                        JSONObject()
                            .put("host", host.host)
                            .put("port", host.port)
                            .put("key", host.key),
                    )
                }
            })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val envelope = JSONObject()
            .put("iv", encode(cipher.iv))
            .put("data", encode(cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))))
        RemoteDatabase.writeEnvelope(
            context,
            envelope.toString().toByteArray(Charsets.UTF_8),
        )
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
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
    }

    private fun encode(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String) = Base64.decode(value, Base64.NO_WRAP)
}
