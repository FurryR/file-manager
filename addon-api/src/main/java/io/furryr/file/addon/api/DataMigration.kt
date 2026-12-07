package io.furryr.file.addon

import android.content.Context
import io.furryr.file.migrations.Migration

/** A plugin-owned data change, run before register() and before opening stores. */
typealias DataMigration = Migration<Context>
