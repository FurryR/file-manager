package io.furryr.addon.fixture.producer

import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.App
import io.furryr.file.addon.ConfigField
import io.furryr.file.addon.ConfigType
import io.furryr.file.addon.Addon

class ProducerEntry : Addon {
    override fun register(app: App) {
        app.onClose { app.stopService(ProducerService::class.java) }
        app.category("fixture", { "Fixture" })
        app.config(
            "fixture",
            ConfigField(
                key = "producer_counter",
                type = ConfigType.INTEGER,
                label = { "Producer counter" },
                default = "0",
                min = 0,
            ),
        )
        // Gate check: the host owns the component identity, so this never names a
        // stub, and two producers get separate slots and separate instances.
        app.actions("fixture.tools", object : Action {
            override val id: String = "fixture.start_service"
            override val label: String = "Start service"
            override fun state(context: ActionContext) = io.furryr.file.addon.ActionState()
            override suspend fun invoke(context: ActionContext): Result<Unit> =
                app.startService(ProducerService::class.java)
        })
        app.actions("fixture.tools", object : Action {
            override val id: String = "fixture.stop_service"
            override val label: String = "Stop service"
            override fun state(context: ActionContext) = io.furryr.file.addon.ActionState()
            override suspend fun invoke(context: ActionContext): Result<Unit> =
                app.stopService(ProducerService::class.java)
        })
    }
}
