package io.furryr.file.store.migrations

import android.content.Context
import io.furryr.file.addon.runtime.DataMigrations
import io.furryr.file.migrations.Migration

/** Host data migrations run before any ordinary store opens persisted state. */
object AppDataMigrations {
    private val steps: List<Migration<Context>> = emptyList()

    suspend fun runIfNeeded(context: Context) {
        if (steps.isEmpty()) return
        DataMigrations.run(context, owner = "host", steps = steps)
    }
}
