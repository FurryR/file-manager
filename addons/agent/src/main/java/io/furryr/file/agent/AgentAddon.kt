package io.furryr.file.agent

import io.furryr.file.core.FileWorld
import io.furryr.file.addon.Action
import io.furryr.file.addon.ActionContext
import io.furryr.file.addon.ActionState
import io.furryr.file.addon.Addon
import io.furryr.file.addon.App
import io.furryr.file.addon.DescribedAction
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.file.proto.hub.RemoteMcpCall
import io.furryr.file.proto.hub.RemoteMcpCallEvent
import io.furryr.addon.agent.R

/**
 * The agent brain as a addon.
 *
 * The loop, tools, prompt, provider transport, MCP proxy and file access live
 * here; the app and hub only see the `:agent-api` facades and the
 * [AgentBackend] this addon publishes.
 */
class AgentAddon : Addon {
    override fun register(app: App) {
        AgentServices.daemon = app.require(DaemonApi::class.java)
        app.lifecycle(
            start = {
                AgentSettings.install(app.context, app.resources)
                AgentRuntime.backend = Backend
            },
            stop = { AgentRuntime.backend = null },
        )
        val addonResources = app.resources
        app.backup(AgentBackup)
        app.clearData {
            app.context.getSharedPreferences(AgentSettings.PREFS, android.content.Context.MODE_PRIVATE)
                .edit().clear().commit()
            java.io.File(app.context.filesDir, "agent").deleteRecursively()
        }
        app.settingsAction(
            "terminal",
            SettingsAction(
                app,
                "agent.providers",
                "agent_providers",
                AgentProvidersActivity::class.java,
            ) {
                addonResources.getString(
                    R.string.agent_providers_count,
                    AgentSettings.providers(app.context).size,
                )
            },
            priority = 600,
        )
        app.settingsAction(
            "terminal",
            SettingsAction(
                app,
                "agent.mcp",
                "agent_mcp",
                AgentMcpActivity::class.java,
            ) {
                val count = AgentSettings.mcpServers(app.context).size
                if (count > 0) addonResources.getString(R.string.agent_mcp_desc) + " ($count)"
                else addonResources.getString(R.string.agent_mcp_empty)
            },
            priority = 500,
        )
        app.settingsAction(
            "terminal",
            SettingsAction(
                app,
                "agent.sessions",
                "agent_sessions",
                AgentSessionsActivity::class.java,
            ) {
                val count = AgentSettings.sessions(app.context).size
                if (count > 0) addonResources.getString(R.string.agent_sessions_desc) + " ($count)"
                else addonResources.getString(R.string.agent_sessions_empty)
            },
            priority = 400,
        )
    }

    private class SettingsAction(
        private val app: App,
        override val id: String,
        private val labelKey: String,
        private val activity: Class<*>,
        private val summary: () -> String,
    ) : Action, DescribedAction {
        override val label: String get() = app.text(labelKey)
        override val description: String get() = summary()

        override fun state(context: ActionContext): ActionState = ActionState()

        override suspend fun invoke(context: ActionContext): Result<Unit> =
            app.startActivity(context.context, activity)
    }

    private object Backend : AgentBackend {
        override fun openSession(spec: AgentSessionSpec): AgentSessionHandle = AgentSession(
            sessionId = spec.sessionId,
            terminalId = spec.terminalId,
            target = spec.target,
            targetName = spec.targetName,
            cwd = spec.cwd,
            model = spec.model,
            effort = spec.effort,
            world = spec.world,
            emit = spec.emit,
        )

        override suspend fun catalogJson(): String = AiService.catalog()

        override suspend fun mcpServers(
            target: DaemonTarget,
            cwd: String,
            world: FileWorld,
        ): List<AgentMcpServer> = McpConfig.servers(target, cwd, world)

        override suspend fun mcpRequest(
            request: RemoteMcpCall,
            target: DaemonTarget,
            world: FileWorld,
            emit: suspend (RemoteMcpCallEvent) -> Unit,
        ) = McpProxy.request(request, target, world, emit)
    }
}

internal object AgentServices {
    lateinit var daemon: DaemonApi
}
