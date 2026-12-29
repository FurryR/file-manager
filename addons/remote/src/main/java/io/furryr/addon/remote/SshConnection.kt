package io.furryr.addon.remote

import io.furryr.addon.remote.api.*

import com.jcraft.jsch.Channel
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.security.MessageDigest
import java.util.Base64

/**
 * One SSH session of a remote location's pooled connection set.
 *
 * Sessions are never used directly: [SshConnections] hands them out as
 * [SshLease]s, so callers always release them again. A dead session is replaced
 * once per open before the caller observes the failure.
 */
internal class SshConnection(private val location: SshLocation) {
    private var session: Session? = null
    private var retired = false

    private val pinnedHostKey: String = location.hostKey

    fun acquire(): Session = synchronized(this) {
        if (retired) throw SshException(SshError.UNAVAILABLE)
        session?.takeIf { it.isConnected }?.let { return it }
        closeLocked()
        return connect(location).also { session = it }
    }

    fun invalidate(expected: Session) {
        synchronized(this) {
            if (session === expected) closeLocked()
        }
    }

    fun <T : Channel> open(type: String, configure: (T) -> Unit): T {
        var failure: JSchException? = null
        repeat(2) { attempt ->
            val current = acquire()
            var channel: T? = null
            try {
                @Suppress("UNCHECKED_CAST")
                channel = current.openChannel(type) as T
                configure(channel)
                return channel
            } catch (error: JSchException) {
                channel?.disconnect()
                failure = error
                if (attempt == 0) invalidate(current)
            } catch (error: Exception) {
                channel?.disconnect()
                throw error
            }
        }
        throw SshException(SshError.CHANNEL, cause = failure)
    }

    fun close() {
        synchronized(this) {
            retired = true
            closeLocked()
        }
    }

    private fun closeLocked() {
        session?.let { runCatching { it.disconnect() } }
        session = null
    }

    private fun connect(location: SshLocation): Session {
        val jsch = JSch()
        val repository = PinnedHostKey(pinnedHostKey)
        jsch.setHostKeyRepository(repository)
        if (location.privateKey.isNotBlank()) {
            try {
                jsch.addIdentity(
                    "remote-${location.id}",
                    location.privateKey.toByteArray(Charsets.UTF_8),
                    null,
                    location.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8),
                )
            } catch (failure: Exception) {
                throw SshException(SshError.KEY_UNLOCK, cause = failure)
            }
        }
        val session = jsch.getSession(location.username, location.host, location.port)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig(
            "PreferredAuthentications",
            if (location.privateKey.isNotBlank()) "publickey,password" else "password",
        )
        session.setPassword(location.password.toByteArray())
        session.timeout = 30_000
        session.serverAliveInterval = 15_000
        try {
            session.connect(30_000)
            return session
        } catch (failure: Exception) {
            session.disconnect()
            val observed = repository.observed
            if (observed != null) {
                val encoded = Base64.getEncoder().encodeToString(observed)
                if (pinnedHostKey.isEmpty()) {
                    throw SshHostKeyApprovalRequired(
                        location.host,
                        location.port,
                        fingerprint(observed),
                        encoded,
                    )
                }
                if (!MessageDigest.isEqual(observed, Base64.getDecoder().decode(pinnedHostKey))) {
                    throw SshHostKeyChangedException(fingerprint(observed))
                }
            }
            throw SshException(SshError.CONNECT, cause = failure)
        }
    }

    private class PinnedHostKey(private val saved: String) : HostKeyRepository {
        var observed: ByteArray? = null
        override fun check(host: String?, key: ByteArray): Int {
            observed = key.clone()
            return if (saved.isEmpty()) {
                HostKeyRepository.NOT_INCLUDED
            } else if (MessageDigest.isEqual(Base64.getDecoder().decode(saved), key)) {
                HostKeyRepository.OK
            } else {
                HostKeyRepository.CHANGED
            }
        }
        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "file-manager pinned host keys"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private companion object {
        fun fingerprint(key: ByteArray) = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(key),
        )
    }
}

/** Identity of a connection: editing host, user or credentials retires the pool. */
private fun connectionSignature(location: SshLocation): String = listOf(
    location.host, location.port.toString(), location.username,
    location.password, location.privateKey, location.passphrase, location.hostKey,
).joinToString("\u0000")

/**
 * A pooled session reserved for one operation.
 *
 * Closing recycles the session, or disconnects it when the lease was transient
 * (terminals). Leases always close through `use` or `try/finally`.
 */
internal class SshLease internal constructor(
    val connection: SshConnection,
    private val recycle: () -> Unit,
) : java.io.Closeable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        recycle()
    }
}

/**
 * One connection pool per remote location, shared by metadata, transfers and
 * terminals.
 *
 * A JSch [Session] funnels every channel through one socket reader: while a
 * channel hands data to a consumer that is not draining (a paused preview, a
 * stalled copy) that reader blocks and the whole session stalls with it. So a
 * lease marks its session busy, and a new session is dialed whenever every
 * pooled session is busy. Sessions stay pooled for reuse after release;
 * terminal sessions are destroyed when the terminal closes.
 */
internal object SshConnections {
    private class Slot(val connection: SshConnection, var transient: Boolean) {
        var busy = 0
    }

    private class Entry(val signature: String) {
        val slots = ArrayList<Slot>()
    }

    private val entries = HashMap<String, Entry>()

    /** Lease for a file operation; the session stays pooled after [SshLease.close]. */
    @Synchronized fun open(location: SshLocation): SshLease {
        val entry = entry(location)
        val slot = synchronized(entry) {
            val chosen = entry.slots.firstOrNull { !it.transient && it.busy == 0 }
                ?: Slot(SshConnection(location), transient = false).also { entry.slots.add(it) }
            chosen.busy++
            chosen
        }
        return SshLease(slot.connection) { release(entry, slot) }
    }

    /**
     * Lease whose session is destroyed on close; terminals own it until they
     * exit. An already-warm idle session is reused so a terminal opens without
     * a fresh handshake, and it is dropped instead of recycled afterwards.
     */
    @Synchronized fun terminal(location: SshLocation): SshLease {
        val entry = entry(location)
        val slot = synchronized(entry) {
            (entry.slots.firstOrNull { it.busy == 0 }
                ?: Slot(SshConnection(location), transient = true).also { entry.slots.add(it) })
                .also {
                    it.transient = true
                    it.busy++
                }
        }
        return SshLease(slot.connection) { release(entry, slot) }
    }

    @Synchronized fun disconnect(id: String) {
        entries.remove(id)?.let { closeEntry(it) }
    }

    @Synchronized fun disconnectAll() {
        entries.values.forEach { closeEntry(it) }
        entries.clear()
    }

    @Synchronized private fun entry(location: SshLocation): Entry {
        val signature = connectionSignature(location)
        entries[location.id]?.takeIf { it.signature == signature }?.let { return it }
        entries.remove(location.id)?.let { closeEntry(it) }
        return Entry(signature).also { entries[location.id] = it }
    }

    private fun release(entry: Entry, slot: Slot) {
        if (slot.transient) {
            synchronized(entry) { entry.slots.remove(slot) }
            slot.connection.close()
            return
        }
        synchronized(entry) { if (slot.busy > 0) slot.busy-- }
    }

    private fun closeEntry(entry: Entry) {
        val slots = synchronized(entry) { entry.slots.toList().also { entry.slots.clear() } }
        slots.forEach { it.connection.close() }
    }
}
