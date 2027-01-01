package io.furryr.addon.hub

import io.furryr.addon.hub.HubServer.ConnectionState
import io.furryr.addon.hub.HubServer.OwnedExec
import io.furryr.addon.hub.HubServer.OwnedPty
import io.furryr.addon.hub.HubServer.Reply

import io.furryr.file.agent.AgentEnvironment
import io.furryr.addon.daemon.api.DaemonApi
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.addon.daemon.api.HubActions
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.proto.hub.AiConfigResponse
import io.furryr.file.proto.hub.ClipboardGetResponse
import io.furryr.file.proto.hub.CallerRoot
import io.furryr.file.proto.hub.ExecResponse
import io.furryr.file.proto.hub.HubRequest
import io.furryr.file.proto.hub.HubResponse
import io.furryr.file.addon.api.TerminalUtilityHost
import io.furryr.file.uds.Transport

/** Handshake, exec/PTY and AI-selection requests. Returns null for another category. */
internal suspend fun HubServer.dispatchExecOps(
    request: HubRequest,
    state: ConnectionState,
    client: Transport,
): Reply? {
    val id = request.id
    return when (request.opCase) {
        HubRequest.OpCase.HELLO -> {
            require(request.hello.key.isNotBlank()) { "missing daemon key" }
            val target = requireNotNull(Hub.daemon.targetForKey(request.hello.key)) {
                "unknown daemon key"
            }
            val containerId = Hub.daemon.hubId(target)
            val root = requireNotNull(HubActions.resolveRoot) {
                "filesystem resolution is unavailable"
            }.invoke(containerId)
            state.authenticated = true
            state.root = root
            state.target = target
            state.terminalId = request.hello.terminalId
            Reply(
                HubResponse.newBuilder().setId(id).setOk(true).setCallerRoot(
                    CallerRoot.newBuilder().setContainerId(containerId),
                ).build(),
            )
        }

        HubRequest.OpCase.LIST_TARGETS -> Reply(
            HubResponse.newBuilder().setId(id).setOk(true)
                .setTargets(HubTargets.list()).build(),
        )

        HubRequest.OpCase.GET_AI_CONFIG -> {
            val config = requireNotNull(AgentEnvironment.aiConfigProvider) {
                "AI configuration is unavailable"
            }.invoke()
            Reply(
                HubResponse.newBuilder().setId(id).setOk(true)
                    .setAiConfig(
                        AiConfigResponse.newBuilder().setBaseUrl(config.baseUrl)
                            .setApiKey("").setModel(config.model)
                            .setEffort(config.effort).setProvider(config.provider),
                    ).build(),
            )
        }

        HubRequest.OpCase.SET_AI_SELECTION -> {
            val selection = request.setAiSelection
            requireNotNull(AgentEnvironment.aiSelectionSaver) {
                "AI selection persistence is unavailable"
            }.invoke(selection.model, selection.effort)
            Reply(HubResponse.newBuilder().setId(id).setOk(true).build())
        }

        HubRequest.OpCase.EXEC -> {
            val exec = request.exec
            val targetId = exec.containerId.ifBlank { DaemonApi.HOST_ID }
            val target = Hub.daemon.targetForId(targetId)
            val root = requireNotNull(state.root) { "hello is required" }
            val cwd = exec.cwd.ifBlank { null }?.let {
                requireNotNull(HubActions.resolveCwd) { "filesystem resolution is unavailable" }
                    .invoke(root, targetId, it)
            }
            val defaults = if (target is DaemonTarget.Named) {
                mapOf("BROWSER" to "termux-open")
            } else {
                emptyMap()
            }
            val env = defaults + exec.envMap + Hub.environment(target) +
                mapOf("HUB_TERMINAL" to state.terminalId)
            val service = Hub.daemon.execFor(target)
            if (exec.pipes) {
                val stream = service.spawnPipes(
                    CommandSpec(
                        command = exec.command,
                        args = exec.argsList,
                        env = env,
                        cwd = cwd,
                    ),
                ).getOrThrow()
                val handle = state.nextHandle++
                state.execs[handle] = OwnedExec(stream)
                Reply(
                    HubResponse.newBuilder().setId(id).setOk(true)
                        .setExec(ExecResponse.newBuilder().setExecId(handle).setPid(stream.pid).build())
                        .build(),
                    listOf(stream.stdoutFd, stream.stderrFd),
                )
            } else {
                val pty = service.spawn(
                    CommandSpec(
                        command = exec.command,
                        args = exec.argsList,
                        env = env,
                        cwd = cwd,
                        termType = exec.term,
                        rows = exec.rows,
                        cols = exec.cols,
                        user = if (exec.hasUser()) exec.user else null,
                        nice = if (exec.hasNice()) exec.nice else null,
                    ),
                ).getOrThrow()
                val handle = state.nextHandle++
                state.ptys[handle] = OwnedPty(
                    pty,
                    HubActions.onTerminalTarget?.invoke(state.terminalId, targetId),
                )
                Reply(
                    HubResponse.newBuilder().setId(id).setOk(true)
                        .setExec(ExecResponse.newBuilder().setPtyId(handle).setPid(pty.pid).build())
                        .build(),
                    listOfNotNull(pty.fileDescriptor),
                )
            }
        }

        HubRequest.OpCase.RESIZE -> {
            val r = request.resize
            val pty = state.pty(r.ptyId)
            pty.channel.resize(r.rows, r.cols).getOrThrow()
            Reply(ok(id))
        }

        HubRequest.OpCase.HERE -> {
            val path = request.here.path
            require(path.startsWith('/')) { "here requires an absolute path" }
            val reveal = HubActions.onHere ?: error("file navigation is unavailable")
            reveal(path, requireNotNull(state.root) { "hello is required" })
            Reply(ok(id))
        }

        HubRequest.OpCase.CLIPBOARD_GET -> {
            val getter = TerminalUtilityHost.clipboardGet ?: error("clipboard utilities are unavailable")
            val text = getter().orEmpty()
            Reply(
                HubResponse.newBuilder().setId(id).setOk(true)
                    .setClipboardGet(ClipboardGetResponse.newBuilder().setText(text))
                    .build(),
            )
        }

        HubRequest.OpCase.CLIPBOARD_SET -> {
            val setter = TerminalUtilityHost.clipboardSet ?: error("clipboard utilities are unavailable")
            setter(request.clipboardSet.text)
            Reply(ok(id))
        }

        HubRequest.OpCase.OPEN_TARGET -> {
            val open = request.openTarget
            val target = open.target
            if (target.startsWith("http://", ignoreCase = true) ||
                target.startsWith("https://", ignoreCase = true)
            ) {
                val opener = TerminalUtilityHost.openUrl ?: error("browser navigation is unavailable")
                opener(target, true).getOrThrow()
            } else {
                require(target.startsWith('/')) { "open requires an absolute path" }
                val root = requireNotNull(state.root) { "hello is required" }
                val address = if (root.containerName == null) {
                    target
                } else {
                    requireNotNull(HubActions.resolveOpenPath) { "path resolution is unavailable" }
                        .invoke(target, root)
                }
                val opener = TerminalUtilityHost.openPath ?: error("file navigation is unavailable")
                opener(address, open.directory).getOrThrow()
            }
            Reply(ok(id))
        }

        HubRequest.OpCase.SIGNAL -> {
            val s = request.signal
            val pty = state.pty(s.ptyId)
            pty.channel.signal(s.signal).getOrThrow()
            Reply(ok(id))
        }

        HubRequest.OpCase.CLOSE -> {
            val handle = request.close.ptyId
            val pty = state.pty(handle)
            pty.channel.close()
            state.ptys.remove(handle, pty)
            pty.terminalTarget?.close()
            Reply(ok(id))
        }

        HubRequest.OpCase.CLOSE_EXEC -> {
            val handle = request.closeExec.execId
            val exec = state.execs.remove(handle) ?: error("exec not owned by client")
            exec.channel.closeProcess()
            exec.channel.close()
            Reply(ok(id))
        }

        else -> null
    }
}
