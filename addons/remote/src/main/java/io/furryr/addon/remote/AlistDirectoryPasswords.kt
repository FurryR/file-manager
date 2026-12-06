package io.furryr.addon.remote

import io.furryr.addon.remote.api.*

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Directory passwords entered during a session, never persisted.
 *
 * AList protects a directory with a password stored on its own meta record;
 * the wrong or missing password makes `/api/fs/list` and `/api/fs/get` answer
 * 403. The app must not save such a password in the connection record, so the
 * value the user types is remembered here for the rest of the process and
 * forgotten on restart. It is keyed by connection and directory, because the
 * same server may protect different directories with different passwords.
 */
object AlistDirectoryPasswords {
    private val cache = ConcurrentHashMap<Pair<String, String>, String>()

    fun put(locationId: String, directory: String, password: String) {
        cache[locationId to normalizeRemotePath(directory)] = password
    }

    fun get(locationId: String, directory: String): String? =
        cache[locationId to normalizeRemotePath(directory)]

    fun forget(locationId: String) {
        cache.keys.filter { it.first == locationId }.forEach(cache::remove)
    }

    fun clear() = cache.clear()
}
