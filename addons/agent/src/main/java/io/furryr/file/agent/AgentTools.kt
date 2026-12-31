package io.furryr.file.agent

import android.util.Base64
import io.furryr.file.core.FileWorld
import io.furryr.file.core.Path
import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.model.FileEntry
import io.furryr.file.core.source.OpenMode
import io.furryr.addon.daemon.api.DaemonTarget
import io.furryr.file.addon.api.execution.CommandSpec
import io.furryr.file.addon.api.execution.PipeChannel
import io.furryr.file.proto.agent.AgentEvent
import io.furryr.file.proto.agent.AgentToolNotice
import io.furryr.file.proto.agent.AgentToolWrite
import io.furryr.file.proto.hub.CopyFileRequest
import io.furryr.file.proto.hub.GlobRequest
import io.furryr.file.proto.hub.ListDirectoryRequest
import io.furryr.file.proto.hub.ReadFileRequest
import io.furryr.file.proto.hub.WriteFileRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal const val MAX_TOOL_OUTPUT = 128 * 1024
private const val MAX_EXEC_CAPTURE = 1024 * 1024
private const val MAX_ARCHIVE_ENTRIES = 2_000
private const val DEFAULT_ARCHIVE_READ = 64L * 1024
private const val MAX_ARCHIVE_READ = 1024L * 1024
private const val MAX_WRITE_PREVIEW = 256 * 1024
private const val MAX_DIFF_LINES = 1_500
private const val EXEC_TIMEOUT_MS = 600_000L
private const val OUTPUT_DRAIN_MS = 2_000L
private const val MAX_IMAGE_BYTES = 4L * 1024 * 1024

/** Image input attached by a tool call, as data URIs the request builders expand. */
internal data class ToolResult(val ok: Boolean, val content: String, val images: List<String> = emptyList())

internal data class ToolInfo(
    val detail: String,
    val description: String? = null,
    val command: String? = null,
    val arrow: String = "←",
)

internal data class ToolContext(
    val world: FileWorld,
    val target: DaemonTarget,
    val targetName: String,
    val cwd: String,
    val terminalId: String,
    val emit: suspend (AgentEvent) -> Unit,
    val output: suspend (ByteArray) -> Unit,
    /** Track a live exec so cancellation can kill it before waiting for the run. */
    val onExecStart: (PipeChannel) -> Unit = {},
    val onExecEnd: (PipeChannel) -> Unit = {},
    /** The current model accepts image input; `read` attaches pictures. */
    val vision: Boolean = false,
    /** Collects the data URIs of images attached by this tool call. */
    val attachImage: (String) -> Unit = {},
)

internal object AgentTools {
    /** One registered tool: definition, display hint and execution in one place. */
    private class Tool(
        val name: String,
        val definition: JSONObject,
        val info: (JSONObject) -> ToolInfo,
        val run: suspend (JSONObject, ToolContext) -> String,
    )

    private val tools: List<Tool> = listOf(
        Tool("read", readDefinition(), { args -> simpleInfo(args.optString("path", "?"), "→") }, ::read),
        Tool("write", writeDefinition(), { args -> simpleInfo(args.optString("path", "?"), "←") }, ::write),
        Tool("copy", copyDefinition(), { args ->
            simpleInfo("${args.optString("from", "?")} -> ${args.optString("to", "?")}")
        }, ::copy),
        Tool("glob", globDefinition(), { args -> simpleInfo(args.optString("pattern", "?"), "→") }, ::glob),
        Tool("exec", execDefinition(), { args ->
            val command = args.optString("command", "?")
            val container = args.optString("container_id").takeIf { it.isNotBlank() }
            ToolInfo(
                detail = if (container != null) "$command @${displayTarget(container)}" else command,
                description = args.optString("description").trim().takeIf { it.isNotEmpty() },
                command = command,
                arrow = "←",
            )
        }, ::exec),
        Tool("list_targets", listTargetsDefinition(), { ToolInfo("", arrow = "→") }, { _, context ->
            listTargets(context)
        }),
        Tool("archive_list", archiveListDefinition(), { args ->
            simpleInfo("${args.optString("archive", "?")}!/${args.optString("path", "")}")
        }, ::archiveList),
        Tool("archive_read", archiveReadDefinition(), { args ->
            simpleInfo("${args.optString("archive", "?")}!/${args.optString("path", "?")}", "→")
        }, ::archiveRead),
        Tool("archive_copy", archiveCopyDefinition(), { args ->
            simpleInfo("${args.optString("archive", "?")}!/${args.optString("path", "?")} -> ${args.optString("to", "?")}")
        }, ::archiveCopy),
    )

    private val readOnly = setOf("read", "glob", "list_targets", "archive_list", "archive_read")

    fun allowsChild(name: String) = name in readOnly
    fun isBuiltin(name: String) = tools.any { it.name == name }

    fun definitions(child: Boolean = false) = JSONArray().apply {
        tools.filter { !child || allowsChild(it.name) }.forEach { put(it.definition) }
        if (!child) {
            put(function(
                "subagent",
                "Start an independent read-only background investigation. Returns a task ID immediately. " +
                    "The session receives a report on completion, even after this turn ends.",
                JSONObject().put("description", stringProp("Short task title"))
                    .put("prompt", stringProp("Self-contained assignment with paths and expected findings")),
                listOf("description", "prompt"),
            ))
            put(function(
                "background_list", "List recent shell and subagent tasks in this session with IDs and states.",
                JSONObject(), emptyList(),
            ))
            for ((name, help) in listOf(
                "background_output" to "Read current output or the final report for one task without waiting.",
                "background_cancel" to "Stop a running background task by its ID.",
            )) {
                put(function(name, help, JSONObject().put("task_id", stringProp("Task ID returned at launch")), listOf("task_id")))
            }
        }
    }

    fun info(name: String, arguments: String): ToolInfo {
        val args = runCatching { JSONObject(arguments.ifBlank { "{}" }) }.getOrNull()
            ?: return simpleInfo(arguments)
        if (name == "subagent") return simpleInfo(args.optString("description", "Background task"))
        if (name.startsWith("background_")) return ToolInfo(args.optString("task_id"))
        return tools.firstOrNull { it.name == name }?.info?.invoke(args) ?: simpleInfo(arguments)
    }

    suspend fun execute(
        name: String,
        arguments: String,
        context: ToolContext,
    ): ToolResult {
        val args = runCatching {
            JSONObject(arguments.ifBlank { "{}" })
        }.getOrElse { return ToolResult(false, "invalid tool arguments: ${it.message}") }
        val tool = tools.firstOrNull { it.name == name }
            ?: return ToolResult(false, "unknown tool '$name'")
        return try {
            ToolResult(true, bound(tool.run(args, context)))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ToolResult(false, error.message ?: "tool failed")
        }
    }

    private fun simpleInfo(value: String, arrow: String = "←"): ToolInfo =
        ToolInfo(value.replace('\n', ' ').take(120), arrow = arrow)

    private suspend fun read(args: JSONObject, context: ToolContext): String {
        val path = stringArg(args, "path")
        val offset = args.optLong("offset", 0L).coerceAtLeast(0L)
        val length = args.optInt("length", 0).coerceAtLeast(0).toLong()
        val directory = runCatching {
            listDirectory(
                ListDirectoryRequest.newBuilder().setPath(path).build(),
                context.target,
                context.world,
            )
        }.getOrNull()
        if (directory != null) return renderDirectory(path, directory)
        // An image is one picture, not a byte range: fetch the whole file so
        // the provider can decode it, and hand it over as image input.
        val whole = imageMimeByName(path) != null && offset == 0L && length == 0L
        val response = if (whole) {
            readBinaryFile(path, context.target, context.world, MAX_IMAGE_BYTES)
        } else {
            readFile(
                ReadFileRequest.newBuilder()
                    .setPath(path).setOffset(offset).setLength(length.toInt()).build(),
                context.target,
                context.world,
            )
        }
        if (offset == 0L) {
            imageMime(response.data.substring(0, minOf(response.data.size(), 12)).toByteArray())
                ?.let { mime ->
                    val size = response.size
                    if (size > MAX_IMAGE_BYTES) return imageTooLarge(path, mime, size)
                    if (!context.vision) {
                        return "$path is an image ($mime, $size bytes). Image input is disabled for this model."
                    }
                    val full = if (response.eof) response
                    else readBinaryFile(path, context.target, context.world, MAX_IMAGE_BYTES)
                    if (!full.eof) return imageTooLarge(path, mime, size)
                    val encoded = Base64.encodeToString(full.data.toByteArray(), Base64.NO_WRAP)
                    context.attachImage("data:$mime;base64,$encoded")
                    return "Image $path ($mime, $size bytes) attached to this conversation as image input."
                }
        }
        if (response.data.isEmpty()) {
            return "(empty at offset $offset; file size ${response.size} bytes)"
        }
        var text = response.data.toStringUtf8()
        if (!response.eof) {
            text += "\n\n[truncated at byte ${offset + response.data.size()} of ${response.size}]"
        }
        return text
    }

    private fun imageTooLarge(path: String, mime: String, size: Long): String =
        "$path is an image ($mime, $size bytes), larger than the ${MAX_IMAGE_BYTES / (1024 * 1024)} MiB image limit."

    /** Provider-accepted image types, recognized from the file header. */
    private fun imageMime(header: ByteArray): String? {
        fun at(index: Int) = if (index < header.size) header[index].toInt() and 0xff else -1
        fun text(offset: Int, length: Int) =
            if (offset + length <= header.size) String(header, offset, length, Charsets.US_ASCII) else ""
        return when {
            header.size >= 8 && at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4e && at(3) == 0x47 -> "image/png"
            header.size >= 3 && at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> "image/jpeg"
            header.size >= 6 && text(0, 6).let { it == "GIF87a" || it == "GIF89a" } -> "image/gif"
            header.size >= 12 && text(0, 4) == "RIFF" && text(8, 4) == "WEBP" -> "image/webp"
            else -> null
        }
    }

    /** Extension hint so an image is fetched whole on the first read. */
    private fun imageMimeByName(path: String): String? =
        when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            else -> null
        }

    private fun renderDirectory(
        path: String,
        directory: io.furryr.file.proto.hub.ListDirectoryResponse,
    ): String = buildString {
        append(path).append('\n')
        if (directory.entriesCount == 0) {
            append("(empty directory)\n")
        } else {
            for (entry in directory.entriesList) {
                val kind = if (entry.directory) "dir " else "file"
                append("  ").append(kind).append(' ').append(entry.name)
                    .append("  (").append(entry.size).append(" bytes)\n")
            }
        }
        if (directory.truncated) append("[listing truncated]\n")
    }

    private suspend fun write(args: JSONObject, context: ToolContext): String {
        val path = stringArg(args, "path")
        val content = args.opt("content")?.toString()
            ?: error("missing 'content'")
        val old = runCatching {
            readFile(
                ReadFileRequest.newBuilder().setPath(path).setLength(MAX_WRITE_PREVIEW).build(),
                context.target,
                context.world,
            )
        }.getOrNull()?.takeIf { it.eof }?.data?.toStringUtf8()
        val diff = old?.let { renderDiff(it, content) }
        runCatching {
            context.emit(
                AgentEvent.newBuilder().setToolWrite(
                    AgentToolWrite.newBuilder()
                        .setPath(path).setContent(content).setDiff(diff.orEmpty()).build(),
                ).build(),
            )
        }
        val written = writeFile(
            WriteFileRequest.newBuilder().setPath(path).setData(
                com.google.protobuf.ByteString.copyFromUtf8(content),
            ).build(),
            context.target,
            context.world,
        )
        return "Wrote ${written.bytesWritten} bytes to $path"
    }

    private suspend fun copy(args: JSONObject, context: ToolContext): String {
        val from = stringArg(args, "from")
        val to = stringArg(args, "to")
        val response = copyFile(
            CopyFileRequest.newBuilder().setFrom(from).setTo(to).build(),
            context.target,
            context.world,
        )
        return "Copied ${response.bytesCopied} bytes from $from to $to"
    }

    private suspend fun glob(args: JSONObject, context: ToolContext): String {
        val pattern = stringArg(args, "pattern")
        require(!pattern.startsWith('/') && !pattern.contains("://")) {
            "glob pattern is relative; pass the base directory in 'path'"
        }
        // The workspace is the default domain. Any other domain (another
        // container, a network location) must be named explicitly in `path`;
        // a wildcard pattern alone never fans out across providers.
        val path = args.optString("path").takeIf { it.isNotBlank() } ?: context.cwd
        require(path.startsWith('/') || path.contains("://")) {
            "glob path must be absolute or a VFS URI"
        }
        val maxResults = args.optInt("max_results", 200).coerceAtLeast(1)
        val response = globFiles(
            GlobRequest.newBuilder()
                .setPattern(pattern).setPath(path).setMaxResults(maxResults).build(),
            context.target,
            context.world,
        )
        if (response.pathsCount == 0) {
            return "(no matches for $pattern under $path)"
        }
        return buildString {
            append(response.pathsList.joinToString("\n"))
            if (response.truncated) append("\n[results truncated]")
        }
    }

    private suspend fun exec(args: JSONObject, context: ToolContext): String {
        val command = stringArg(args, "command")
        val requested = args.optString("container_id").takeIf { it.isNotBlank() }
        val target = requested?.let(::daemonTarget) ?: context.target
        val cwd = args.optString("cwd").takeIf { it.isNotBlank() }
            ?: context.cwd.takeIf { requested == null || requested == context.targetName }
        currentCoroutineContext().ensureActive()
        // A cancellation that lands after the daemon spawned the child must not
        // discard the handle: spawn to completion, register it, then unwind so
        // the finally block can kill the process group.
        val channel = withContext(NonCancellable) {
            AgentServices.daemon.execFor(target).spawnPipes(
                CommandSpec(
                    command = "sh",
                    args = listOf("-c", command),
                    cwd = cwd,
                    env = executionEnvironment(target, context.terminalId),
                ),
            ).getOrThrow()
        }
        context.onExecStart(channel)
        val scope = CoroutineScope(Dispatchers.IO + Job())
        var stdout = ByteArrayOutputStream()
        var stderr = ByteArrayOutputStream()
        val outJob = scope.launch {
            stdout = drain(channel.stdout, context.output)
        }
        val errJob = scope.launch {
            stderr = drain(channel.stderr, context.output)
        }
        try {
            currentCoroutineContext().ensureActive()
            val waited = withTimeoutOrNull(EXEC_TIMEOUT_MS) { channel.waitFor() }
            if (waited == null) {
                runCatching { channel.closeProcess() }
                runCatching { channel.close() }
                scope.coroutineContext[Job]?.cancelAndJoin()
                error("exec timed out after ${EXEC_TIMEOUT_MS / 1000}s; the process group was terminated")
            }
            val exitCode = waited.getOrThrow()
            var truncated = false
            if (withTimeoutOrNull(OUTPUT_DRAIN_MS) { outJob.join() } == null) {
                truncated = true
                outJob.cancel()
            }
            if (withTimeoutOrNull(OUTPUT_DRAIN_MS) { errJob.join() } == null) {
                truncated = true
                errJob.cancel()
            }
            val out = stdout.toString(Charsets.UTF_8)
            val err = stderr.toString(Charsets.UTF_8)
            return buildString {
            append("exit_code: ").append(exitCode).append('\n')
            if (out.isNotEmpty()) {
                append("stdout:\n")
                pushBounded(this, out)
            }
            if (err.isNotEmpty()) {
                append("stderr:\n")
                pushBounded(this, err)
            }
            if (out.isEmpty() && err.isEmpty()) {
                append(
                    if (truncated) "(output discarded: background processes still hold the exec pipes)\n"
                    else "(no output)\n",
                )
            } else if (truncated) {
                append("[output truncated: background processes still hold the exec pipes]\n")
            }
            }
        } finally {
            context.onExecEnd(channel)
            // The run coroutine is already cancelled here, so the close request
            // must not inherit that cancellation or the process group survives.
            runCatching { channel.close() }
            withContext(NonCancellable) {
                runCatching { channel.closeProcess() }
            }
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private suspend fun drain(
        input: InputStream,
        emit: suspend (ByteArray) -> Unit,
    ): ByteArrayOutputStream = withContext(Dispatchers.IO) {
        val collected = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = try {
                input.read(buffer)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: java.io.IOException) {
                break
            }
            if (read <= 0) break
            if (collected.size() < MAX_EXEC_CAPTURE) {
                collected.write(buffer, 0, minOf(read, MAX_EXEC_CAPTURE - collected.size()))
            }
            emit(buffer.copyOf(read))
        }
        collected
    }

    /** Tool input is text; the address after it is a `Path` with view levels. */
    private fun archiveRef(args: JSONObject, context: ToolContext): Path {
        val archive = callerPath(context.target, stringArg(args, "archive"), "archive")
        val inner = args.optString("path").trim('/')
        val segments = if (inner.isEmpty()) {
            emptyList()
        } else {
            inner.split('/').filter { it.isNotEmpty() }
        }
        require(segments.none { it == "." || it == ".." }) { "invalid archive path" }
        return Path.parse(archive).enterView(segments)
    }

    private suspend fun archiveList(args: JSONObject, context: ToolContext): String {
        val ref = archiveRef(args, context)
        val folder = context.world.vfs.node(ref).getOrThrow() as? VFolder
            ?: error("not a folder in archive: ${args.optString("path")}")
        val all = folder.listNodes().getOrThrow()
        val nodes = all.take(MAX_ARCHIVE_ENTRIES)
        val total = all.size
        return buildString {
            append(refLabel(args)).append('\n')
            if (nodes.isEmpty()) {
                append("(empty archive directory)\n")
            } else {
                for (node in nodes) {
                    val kind = if (node is VFolder) "dir " else "file"
                    val size = if (node is VFile) {
                        node.stat().getOrNull()?.size ?: 0L
                    } else {
                        0L
                    }
                    append("  ").append(kind).append(' ').append(node.name)
                    if (node is VFile) append("  (").append(size).append(" bytes)")
                    append('\n')
                }
            }
            if (total > nodes.size) append("[listing truncated]\n")
        }
    }

    private suspend fun archiveRead(args: JSONObject, context: ToolContext): String {
        val ref = archiveRef(args, context)
        val file = context.world.vfs.node(ref).getOrThrow() as? VFile
            ?: error("not a file in archive: ${args.optString("path")}")
        val offset = args.optLong("offset", 0L).coerceAtLeast(0L)
        val requested = args.optInt("length", 0).let {
            if (it <= 0) DEFAULT_ARCHIVE_READ else it.toLong()
        }.coerceAtMost(MAX_ARCHIVE_READ)
        return file.open(OpenMode.READ).getOrThrow().use { source ->
            val output = ByteArrayOutputStream()
            var position = 0L
            while (position < offset) {
                val skip = (offset - position).coerceAtMost(64L * 1024).toInt()
                val chunk = source.readAt(position, skip)
                if (chunk.isEmpty()) break
                position += chunk.size
            }
            while (output.size() < requested) {
                val remaining = (requested - output.size()).coerceAtMost(64L * 1024).toInt()
                val chunk = source.readAt(position, remaining)
                if (chunk.isEmpty()) break
                output.write(chunk)
                position += chunk.size
            }
            val text = output.toString(Charsets.UTF_8.name())
            if (position < source.size) {
                "$text\n\n[truncated at byte $position of ${source.size}]"
            } else {
                text
            }
        }
    }

    private suspend fun archiveCopy(args: JSONObject, context: ToolContext): String {
        val ref = archiveRef(args, context)
        val file = context.world.vfs.node(ref).getOrThrow() as? VFile
            ?: error("not a file in archive: ${args.optString("path")}")
        val destination = callerPath(context.target, stringArg(args, "to"), "copy destination")
        // Address text ends here: the copy itself is node → node.
        val target = context.world.nodeOps.destination(destination).getOrThrow()
        var copied = 0L
        context.world.nodeOps.copyTo(file, target).collect { progress ->
            if (progress.finished) copied = progress.copiedBytes
        }
        return "Copied $copied bytes from ${refLabel(args)} to $destination"
    }

    private fun refLabel(args: JSONObject): String {
        val archive = args.optString("archive")
        val path = args.optString("path").trim('/')
        return if (path.isEmpty()) archive else "$archive/$path"
    }

    private suspend fun listTargets(context: ToolContext): String {
        val lines = ArrayList<String>()
        for (target in AgentServices.daemon.targets()) {
            val current = if (target.id == context.targetName) "current, " else ""
            val state = if (target.running) "running" else "stopped"
            val elevated = if (target.elevated) ", elevated" else ""
            val root = if (target.root.isNotEmpty()) " ${target.root}" else ""
            lines.add("${target.label} ($current$state$elevated, exec)$root")
        }
        val locations = runCatching {
            io.furryr.addon.daemon.api.HubActions.locationTargets?.invoke().orEmpty()
        }.getOrDefault(emptyList()).filter { it.root.isNotBlank() }.distinctBy { it.root }
        for (location in locations) {
            lines.add("${location.label} (${location.kind}, files) ${location.root}")
        }
        return if (lines.isEmpty()) "(no targets)" else lines.joinToString("\n")
    }

    private fun executionEnvironment(target: DaemonTarget, terminalId: String): Map<String, String> {
        val name = AgentServices.daemon.hubSocketName ?: return emptyMap()
        val key = runCatching { AgentServices.daemon.hubKey(target) }.getOrNull() ?: return emptyMap()
        return mapOf("HUB_SOCKET" to "$name@$key", "HUB_TERMINAL" to terminalId)
    }

    private fun daemonTarget(name: String): DaemonTarget = AgentServices.daemon.targetForId(name)

    private fun displayTarget(name: String): String = AgentServices.daemon.displayName(name)

    private fun stringArg(args: JSONObject, name: String): String =
        args.optString(name).takeIf { it.isNotEmpty() } ?: error("missing '$name'")

    internal fun bound(text: String): String =
        if (text.length <= MAX_TOOL_OUTPUT) text
        else text.take(MAX_TOOL_OUTPUT) + "\n[tool output truncated]"

    private fun pushBounded(output: StringBuilder, text: String) {
        if (text.length > MAX_TOOL_OUTPUT) {
            output.append(text, 0, MAX_TOOL_OUTPUT)
            output.append("\n[output truncated]")
        } else {
            output.append(text)
        }
        if (!output.endsWith('\n')) output.append('\n')
    }

    /** Compact line diff with three lines of context. */
    internal fun renderDiff(old: String, new: String): String {
        val oldLines = old.lines()
        val newLines = new.lines()
        if (oldLines.size > MAX_DIFF_LINES || newLines.size > MAX_DIFF_LINES) {
            return buildString {
                newLines.forEach { append('+').append(it).append('\n') }
                append("[diff omitted: file is too large]\n")
            }
        }
        if (oldLines == newLines) return ""
        val rows = oldLines.size
        val columns = newLines.size
        val lcs = Array(rows + 1) { IntArray(columns + 1) }
        for (row in rows - 1 downTo 0) {
            for (column in columns - 1 downTo 0) {
                lcs[row][column] = if (oldLines[row] == newLines[column]) {
                    lcs[row + 1][column + 1] + 1
                } else {
                    maxOf(lcs[row + 1][column], lcs[row][column + 1])
                }
            }
        }
        val ops = ArrayList<Pair<Char, String>>(rows + columns)
        var row = 0
        var column = 0
        while (row < rows || column < columns) {
            if (row < rows && column < columns && oldLines[row] == newLines[column]) {
                ops.add(' ' to oldLines[row]); row++; column++
            } else if (column < columns && (row == rows || lcs[row][column + 1] >= lcs[row + 1][column])) {
                ops.add('+' to newLines[column]); column++
            } else {
                ops.add('-' to oldLines[row]); row++
            }
        }
        val keep = BooleanArray(ops.size)
        for ((index, op) in ops.withIndex()) {
            if (op.first == ' ') continue
            val start = (index - 3).coerceAtLeast(0)
            val end = (index + 4).coerceAtMost(ops.size)
            for (i in start until end) keep[i] = true
        }
        return buildString {
            var previous = false
            for ((index, op) in ops.withIndex()) {
                if (!keep[index]) {
                    previous = false
                    continue
                }
                if (!previous && index > 0) append("...\n")
                append(op.first).append(op.second).append('\n')
                previous = true
            }
        }
    }

    private fun readDefinition() = function(
        "read",
        "Read a file. The path resolves inside the current target, or may be a canonical VFS URI for another location. " +
            "Image files (PNG, JPEG, GIF, WebP) are attached as image input when the current model accepts images.",
        JSONObject()
            .put("path", stringProp("Absolute path in the current target, or a VFS URI such as container://name/path or saf://id/path."))
            .put("offset", intProp("Byte offset to start reading from. Defaults to 0."))
            .put("length", intProp("Maximum bytes to read. Defaults to 64 KiB.")),
        listOf("path"),
    )

    private fun writeDefinition() = function(
        "write",
        "Create or overwrite a file. The path resolves inside the current target, or may be a canonical VFS URI for another location.",
        JSONObject()
            .put("path", stringProp("Absolute path in the current target, or a VFS URI such as container://name/path or saf://id/path."))
            .put("content", stringProp("Full file content.")),
        listOf("path", "content"),
    )

    private fun copyDefinition() = function(
        "copy",
        "Copy a file or directory from one location to another. Both paths may be absolute paths in the current target or canonical VFS URIs. The destination is the exact new path; its parent directory must already exist.",
        JSONObject()
            .put("from", stringProp("Source file or directory: an absolute path in the current target, or a VFS URI."))
            .put("to", stringProp("Exact destination path, or a VFS URI. Its parent directory must exist.")),
        listOf("from", "to"),
    )

    private fun globDefinition() = function(
        "glob",
        "Find files and directories matching a glob pattern. Searches downward from the workspace by default. To search another domain, name its directory explicitly in path (an absolute path in the current target or a VFS URI); a wildcard pattern never searches several domains at once.",
        JSONObject()
            .put("pattern", stringProp("Relative glob such as **/*.kt, matched against paths below path. Must not start with '/' or contain '://'. **/ also matches at the base level itself."))
            .put("path", stringProp("Base directory: an absolute path in the current target, or a VFS URI for another location. Defaults to the workspace cwd."))
            .put("max_results", intProp("Maximum number of matches. Defaults to 200.")),
        listOf("pattern"),
    )

    private fun execDefinition() = function(
        "exec",
        "Run a shell command in a container and return its exit code, stdout and stderr.",
        JSONObject()
            .put("command", stringProp("Shell command to run with the target shell."))
            .put("background", JSONObject().put("type", "boolean").put("description",
                "Run as an independent session task. Returns its ID immediately. Default false. 10 minute limit."))
            .put("cwd", stringProp("Absolute working directory. Defaults to the workspace on the current target, or the other target's own cwd."))
            .put("container_id", stringProp("Target name: host, app, or a container name. Defaults to the current container when omitted.")),
        listOf("command"),
    )

    private fun listTargetsDefinition() = function(
        "list_targets",
        "List every execution target (host, app, containers) and every registered file location. Each entry shows its root URI when it has one, ready to use as a copy/read/write/glob path prefix.",
        JSONObject(),
        emptyList(),
    )

    private fun archiveListDefinition() = function(
        "archive_list",
        "List entries inside a zip-compatible archive. archive is a normal VFS path to the archive file; path is relative inside it. Read-only.",
        JSONObject()
            .put("archive", stringProp("Absolute path or VFS URI of the archive file, never an internal pseudo-URI."))
            .put("path", stringProp("Relative directory inside the archive. Defaults to the archive root.")),
        listOf("archive"),
    )

    private fun archiveReadDefinition() = function(
        "archive_read",
        "Read one file inside a zip-compatible archive without extracting it first. Read-only.",
        JSONObject()
            .put("archive", stringProp("Absolute path or VFS URI of the archive file."))
            .put("path", stringProp("Relative file path inside the archive."))
            .put("offset", intProp("Byte offset to start reading from. Defaults to 0."))
            .put("length", intProp("Maximum bytes to read. Defaults to 64 KiB.")),
        listOf("archive", "path"),
    )

    private fun archiveCopyDefinition() = function(
        "archive_copy",
        "Copy one file from a zip-compatible archive to a normal destination path without extracting the whole archive.",
        JSONObject()
            .put("archive", stringProp("Absolute path or VFS URI of the archive file."))
            .put("path", stringProp("Relative file path inside the archive."))
            .put("to", stringProp("Exact destination path or VFS URI. Its parent directory must exist.")),
        listOf("archive", "path", "to"),
    )

    private fun function(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String>,
    ) = JSONObject().apply {
        put("type", "function")
        put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", description)
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", properties)
                        .put("required", JSONArray(required)),
                ),
        )
    }

    private fun stringProp(description: String) =
        JSONObject().put("type", "string").put("description", description)

    private fun intProp(description: String) =
        JSONObject().put("type", "integer").put("description", description)
}
