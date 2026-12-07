package io.furryr.file

import android.app.Application
import io.furryr.file.crash.CrashReporter
import io.furryr.file.picker.PickerTokens
import io.furryr.file.store.migrations.AppDataMigrations
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Installs the crash reporter before the first activity exists, so failures
 * during startup still produce a report instead of a silent process death.
 *
 * The picker's document-id key is persisted here: a granted URI must keep
 * working after the picker activity and after a process restart.
 */
class FileManagerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        // The report viewer and its file provider must work even when migration fails.
        if (CrashReporter.isRecoveryProcess(this)) return
        // Failure aborts application startup before ordinary stores can open.
        runBlocking { AppDataMigrations.runIfNeeded(this@FileManagerApplication) }
        runCatching { PickerTokens.install(File(filesDir, "picker-token.bin")) }
    }
}
