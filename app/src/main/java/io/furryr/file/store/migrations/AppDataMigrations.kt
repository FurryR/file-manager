package io.furryr.file.store.migrations

import android.content.Context
import io.furryr.file.addon.DataMigration
import io.furryr.file.addon.runtime.DataMigrations

/** Host data migrations run before any ordinary store opens persisted state. */
object AppDataMigrations {
    private val steps = emptyList<DataMigration>()

    suspend fun runIfNeeded(context: Context) {
        if (steps.isEmpty()) return
        DataMigrations.run(context, owner = "host", steps = steps)
    }
}
