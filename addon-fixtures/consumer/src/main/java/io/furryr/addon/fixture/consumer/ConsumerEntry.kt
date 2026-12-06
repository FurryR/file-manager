package io.furryr.addon.fixture.consumer

import io.furryr.file.addon.App
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.Addon

class ConsumerEntry : Addon {
    override fun register(app: App) {
        // Same category id as the producer: the shell merges both addons' rows.
        app.category("fixture", { "Fixture" })
        app.config(
            "fixture",
            ConfigField(
                key = "consumer_enabled",
                type = ConfigType.TOGGLE,
                label = { "Consumer enabled" },
                default = "true",
            ),
        )
    }
}
