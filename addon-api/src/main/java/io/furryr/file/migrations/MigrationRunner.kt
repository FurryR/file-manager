package io.furryr.file.migrations

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runs an owner's strictly increasing, append-only migration plan before stores
 * are opened. Missing progress means baseline 0, not an empty installation.
 *
 * A durable pending marker precedes every step. Failure (including cancellation)
 * leaves it for retry and prevents older code from reading partially changed
 * data. A successful step is checkpointed independently. This is not a
 * transaction over the owner's data: a step must provide its own atomic writes
 * or tolerate retries. Plans must not invoke this runner recursively.
 */
class MigrationRunner(private val directory: File) {
    companion object {
        // JVM file locks reject overlapping holders instead of suspending them.
        // Serialize instances here; the OS lock also covers other processes.
        private val mutex = Mutex()
        private val ownerPattern = Regex("[a-z][a-z0-9_.-]*")
    }

    suspend fun <C> run(
        owner: String,
        context: C,
        steps: List<Migration<C>>,
        allowChanges: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        require(ownerPattern.matches(owner)) { "Invalid migration owner $owner" }
        var previous = 0L
        for (step in steps) {
            require(step.version > previous) { "Migrations for $owner must have strictly increasing positive versions" }
            previous = step.version
        }
        val target = previous
        mutex.withLock {
            check(directory.mkdirs() || directory.isDirectory) { "Cannot create migration directory $directory" }
            RandomAccessFile(File(directory, "$owner.lock"), "rw").use { lockFile ->
                lockFile.channel.lock().use {
                    val checkpoint = File(directory, "$owner.state")
                    val state = read(checkpoint)
                    check(state.applied <= target && state.pending <= target) {
                        "Data for $owner requires migration version ${maxOf(state.applied, state.pending)}, but this code only supports $target"
                    }
                    check(state.pending == 0L || steps.any { it.version == state.pending }) {
                        "Migration plan for $owner is missing unfinished step ${state.pending}"
                    }
                    if (!allowChanges) {
                        steps.firstOrNull { it.version > state.applied }?.let {
                            throw MigrationRequiredException(owner, it.version)
                        }
                        return@withContext
                    }
                    for (step in steps) {
                        if (step.version <= state.applied) continue
                        write(checkpoint, State(state.applied, step.version))
                        step.migrate(context)
                        write(checkpoint, State(step.version, 0L))
                        state.applied = step.version
                    }
                }
            }
        }
    }

    private data class State(var applied: Long, val pending: Long)

    private fun read(file: File): State {
        if (!file.exists()) return State(0L, 0L)
        val rows = file.readLines()
        check(rows.size == 2) { "Invalid migration checkpoint $file" }
        val state = State(rows[0].toLong(), rows[1].toLong())
        check(state.applied >= 0 && (state.pending == 0L || state.pending > state.applied)) {
            "Invalid migration checkpoint $file"
        }
        return state
    }

    private fun write(file: File, state: State) {
        val temporary = File(directory, "${file.name}.tmp")
        FileOutputStream(temporary).use { output ->
            output.write("${state.applied}\n${state.pending}\n".toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        FileChannel.open(directory.toPath(), READ).use { it.force(true) }
    }
}
