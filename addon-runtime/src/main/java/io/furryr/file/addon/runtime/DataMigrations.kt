package io.furryr.file.addon.runtime

import android.content.Context
import io.furryr.file.addon.DataMigration
import io.furryr.file.migrations.MigrationRunner
import java.io.File

/** Host and addon data share one executor, with progress isolated by owner. */
object DataMigrations {
    suspend fun run(
        context: Context,
        owner: String,
        steps: List<DataMigration>,
        allowChanges: Boolean = true,
    ) = MigrationRunner(File(context.filesDir, "databases/migrations"))
        .run(owner, context, steps, allowChanges)
}
