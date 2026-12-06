package io.furryr.addon.ftp

import io.furryr.file.core.VFile
import io.furryr.file.core.VFolder
import io.furryr.file.core.VNode
import io.furryr.file.core.Vfs
import io.furryr.file.core.exception.NodeNotFoundException
import io.furryr.file.core.source.OpenMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A small, anonymous, read-write FTP server over any [Vfs] location.
 *
 * The server speaks just enough of RFC 959 for desktop and phone clients:
 * `USER`/`PASS` (anonymous), `PWD`/`CWD`/`CDUP`, `PASV` (the only data mode),
 * `LIST`/`NLST`, `SIZE`/`MDTM`, `RETR`/`STOR`/`APPE`/`DELE`, `MKD`/`RMD`,
 * `RNFR`/`RNTO`, `TYPE`, `NOOP`, `QUIT`. Everything is resolved through nodes,
 * so the served folder may be local, SAF, container or a remote connection.
 *
 * Lifetime is owned by the caller: [start] binds and begins accepting, [stop]
 * closes every socket. It is meant for a LAN on a trusted network and is
 * deliberately anonymous; it never pretends to be a secure service.
 */
class FtpServer(
    private val vfs: Vfs,
    private val root: VFolder,
    private val requestedPort: Int = 0,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val sessions = java.util.concurrent.ConcurrentHashMap.newKeySet<FtpSession>()

    /** Bound port after [start], or null before. */
    @Volatile var port: Int = 0
        private set

    /** Local IPv4 address a client should dial, or null when unknown. */
    @Volatile var address: String? = null
        private set

    fun start(): Int {
        check(running.compareAndSet(false, true)) { "FTP server is already running" }
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(requestedPort), 8)
        serverSocket = socket
        port = socket.localPort
        address = localAddress()
        acceptJob = scope.launch {
            acceptLoop(socket)
        }
        return port
    }

    fun stop() {
        running.set(false)
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        sessions.forEach { it.close() }
        sessions.clear()
    }

    private suspend fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                if (!running.get()) break
                continue
            }
            val session = FtpSession(client, vfs, root)
            sessions += session
            scope.launch {
                try {
                    session.serve()
                } finally {
                    sessions -= session
                }
            }
        }
    }

    private fun localAddress(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            if (!network.isUp || network.isLoopback) continue
            val addresses = network.inetAddresses
            while (addresses.hasMoreElements()) {
                val candidate = addresses.nextElement()
                if (candidate is Inet4Address && !candidate.isLoopbackAddress) {
                    return@runCatching candidate.hostAddress
                }
            }
        }
        null
    }.getOrNull()
}

/** One control connection; its data connection is created per `PASV` transfer. */
private class FtpSession(
    private val client: Socket,
    private val vfs: Vfs,
    private val root: VFolder,
) {
    private var cwd: VFolder = root
    private var restartOffset = 0L
    private var renameFrom: VFolder? = null
    private var renameName: String? = null
    @Volatile private var closed = false
    private var dataServer: ServerSocket? = null

    fun close() {
        closed = true
        runCatching { dataServer?.close() }
        runCatching { client.close() }
    }

    fun serve() {
        client.tcpNoDelay = true
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        reply(output, "220 File FTP ready")
        try {
            while (!closed) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) continue
                if (!handle(line, output)) break
            }
        } catch (_: Exception) {
            // A dropped client is an ordinary outcome.
        } finally {
            close()
        }
    }

    /** @return false to end the session. */
    private fun handle(line: String, out: OutputStream): Boolean {
        val space = line.indexOf(' ')
        val command = (if (space < 0) line else line.substring(0, space)).uppercase()
        val argument = if (space < 0) "" else line.substring(space + 1)
        return runBlocking {
            when (command) {
                "USER", "ACCT" -> { reply(out, "331 Any password is accepted"); true }
                "PASS" -> { reply(out, "230 Anonymous login ok"); true }
                "SYST" -> { reply(out, "215 UNIX Type: L8"); true }
                "FEAT" -> {
                    reply(out, "211-Features:")
                    reply(out, " SIZE")
                    reply(out, " MDTM")
                    reply(out, " UTF8")
                    reply(out, "211 End")
                    true
                }
                "OPTS" -> { reply(out, if (argument.equals("UTF8 ON", true)) "200 UTF8 on" else "501 Unsupported option"); true }
                "TYPE" -> { reply(out, "200 Type set"); true }
                "MODE" -> { reply(out, "200 Mode S"); true }
                "STRU" -> { reply(out, "200 Structure F"); true }
                "PWD", "XPWD" -> { reply(out, "257 \"${pathOf(cwd)}\" is the current directory"); true }
                "CWD", "XCWD" -> changeDirectory(argument, out)
                "CDUP", "XCUP" -> changeDirectory("..", out)
                "PASV", "EPSV" -> passive(out)
                "NOOP" -> { reply(out, "200 OK"); true }
                "QUIT" -> { reply(out, "221 Bye"); false }
                "LIST", "NLST" -> list(argument, namesOnly = command == "NLST", out)
                "SIZE" -> size(argument, out)
                "MDTM" -> modified(argument, out)
                "RETR" -> retrieve(argument, restartOffset, out)
                "STOR" -> store(argument, append = false, restart = restartOffset, out)
                "APPE" -> store(argument, append = true, restart = 0, out)
                "REST" -> {
                    restartOffset = argument.trim().toLongOrNull() ?: 0L
                    reply(out, "350 Restarting at $restartOffset")
                    true
                }
                "DELE" -> deleteFile(argument, out)
                "MKD", "XMKD" -> makeDirectory(argument, out)
                "RMD", "XRMD" -> removeDirectory(argument, out)
                "RNFR" -> renameFile(argument, out)
                "RNTO" -> renameTo(argument, out)
                "ABOR" -> { reply(out, "226 Abort ok"); true }
                else -> { reply(out, "502 Command not implemented"); true }
            }
        }
    }

    // ── Navigation ─────────────────────────────────────────────────────────

    private suspend fun changeDirectory(argument: String, out: OutputStream): Boolean {
        val folder = resolveFolder(argument)
        return if (folder == null) {
            reply(out, "550 No such directory")
            true
        } else {
            cwd = folder
            reply(out, "250 Directory changed")
            true
        }
    }

    /** The client-visible path: the served root is `/`, never a VFS address. */
    private fun pathOf(folder: VFolder): String {
        val rootPath = root.path.toString()
        val cwdPath = folder.path.toString()
        val relative = when {
            cwdPath == rootPath -> ""
            cwdPath.startsWith("$rootPath/") -> cwdPath.removePrefix("$rootPath/")
            else -> cwdPath.trimStart('/')
        }
        return "/" + relative
    }

    /**
     * Resolve a client path against the served root; null when it escapes.
     * `..` stops at the root instead of climbing into a parent the client was
     * never offered, so a served subfolder cannot leak its siblings.
     */
    private suspend fun resolveNode(argument: String): VNode? {
        val clean = argument.trim()
        if (clean.isEmpty()) return cwd
        // An absolute path starts at the served root; a relative one at the
        // client's current directory.
        var node: VNode = if (clean.startsWith('/')) root else cwd
        for (segment in clean.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    if (node.path != root.path) node = node.parent ?: return null
                }
                else -> {
                    val folder = node as? VFolder ?: return null
                    node = folder.child(segment).getOrElse { error ->
                        if (error is NodeNotFoundException) return null
                        return null
                    }
                }
            }
        }
        return if (isUnderRoot(node)) node else null
    }

    private fun isUnderRoot(node: VNode): Boolean {
        val rootPath = root.path.toString()
        val nodePath = node.path.toString()
        return nodePath == rootPath || nodePath.startsWith("$rootPath/")
    }

    private suspend fun resolveFolder(argument: String): VFolder? = resolveNode(argument) as? VFolder

    private suspend fun resolveFile(argument: String): VFile? = resolveNode(argument) as? VFile

    // ── Passive data channel ───────────────────────────────────────────────

    private fun passive(out: OutputStream): Boolean {
        runCatching { dataServer?.close() }
        val socket = ServerSocket(0)
        dataServer = socket
        // Advertise the address the control connection actually reached, so a
        // client on a second interface or through a tether is told a routable
        // address instead of the LAN default.
        val host = client.localAddress?.hostAddress?.replace('.', ',') ?: "127,0,0,1"
        val port = socket.localPort
        reply(out, "227 Entering Passive Mode ($host,$port)")
        return true
    }

    private fun openData(): Socket {
        val server = dataServer ?: throw IllegalStateException("Use PASV before a transfer")
        dataServer = null
        try {
            server.soTimeout = 15_000
            return server.accept()
        } finally {
            runCatching { server.close() }
        }
    }

    // ── Listings ───────────────────────────────────────────────────────────

    private suspend fun list(argument: String, namesOnly: Boolean, out: OutputStream): Boolean {
        val target = resolveNode(argument.ifBlank { "." })
        if (target == null) {
            reply(out, "550 No such file or directory")
            return true
        }
        reply(out, "150 Opening data connection")
        try {
            val data = openData()
            data.use { socket ->
                socket.getOutputStream().buffered().use { sink ->
                    when (target) {
                        is VFolder -> listing(target, namesOnly, sink)
                        is VFile -> sink.write(listLine(target.name, size = 1, modifiedAt = 0, directory = false).toByteArray())
                    }
                }
            }
            reply(out, "226 Transfer complete")
        } catch (_: Exception) {
            reply(out, "425 Cannot open data connection")
        }
        return true
    }

    private suspend fun listing(folder: VFolder, namesOnly: Boolean, sink: OutputStream) {
        val nodes = folder.listNodes().getOrElse {
            if (namesOnly) return
            sink.write("550 Cannot list directory\r\n".toByteArray())
            return
        }
        for (node in nodes) {
            if (namesOnly) {
                sink.write("${node.name}\r\n".toByteArray())
                continue
            }
            val folderNode = node is VFolder
            val size = (node as? VFile)?.stat()?.getOrNull()?.size ?: 0L
            val modified = (node as? VFile)?.stat()?.getOrNull()?.modifiedAt ?: 0L
            sink.write(listLine(node.name, size, modified, folderNode).toByteArray())
        }
    }

    private fun listLine(name: String, size: Long, modifiedAt: Long, directory: Boolean): String {
        val kind = if (directory) 'd' else '-'
        val stamp = formatStamp(modifiedAt)
        return "$kind rw-r--r-- 1 owner group ${size.toString().padStart(12)} $stamp $name\r\n"
    }

    private fun formatStamp(modifiedAt: Long): String {
        if (modifiedAt <= 0) return "Jan 01 00:00"
        val calendar = java.util.Calendar.getInstance()
        calendar.timeInMillis = modifiedAt
        val months = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        return "%s %02d %04d".format(
            months[calendar.get(java.util.Calendar.MONTH)],
            calendar.get(java.util.Calendar.DAY_OF_MONTH),
            calendar.get(java.util.Calendar.YEAR),
        )
    }

    // ── Metadata ───────────────────────────────────────────────────────────

    private suspend fun size(argument: String, out: OutputStream): Boolean {
        val file = resolveFile(argument)
        val stat = file?.stat()?.getOrNull()
        if (file == null || stat == null) reply(out, "550 No such file")
        else reply(out, "213 ${stat.size}")
        return true
    }

    private suspend fun modified(argument: String, out: OutputStream): Boolean {
        val file = resolveFile(argument)
        val stat = file?.stat()?.getOrNull()
        if (file == null || stat == null) {
            reply(out, "550 No such file")
        } else {
            val calendar = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
            calendar.timeInMillis = stat.modifiedAt
            reply(out, "213 " + "%04d%02d%02d%02d%02d%02d".format(
                calendar.get(java.util.Calendar.YEAR),
                calendar.get(java.util.Calendar.MONTH) + 1,
                calendar.get(java.util.Calendar.DAY_OF_MONTH),
                calendar.get(java.util.Calendar.HOUR_OF_DAY),
                calendar.get(java.util.Calendar.MINUTE),
                calendar.get(java.util.Calendar.SECOND),
            ))
        }
        return true
    }

    // ── Transfers ──────────────────────────────────────────────────────────

    private suspend fun retrieve(argument: String, offset: Long, out: OutputStream): Boolean {
        val file = resolveFile(argument)
        if (file == null) {
            reply(out, "550 No such file")
            return true
        }
        reply(out, "150 Opening data connection")
        try {
            val source = file.open(OpenMode.READ).getOrThrow()
            val data = openData()
            data.use { socket ->
                socket.getOutputStream().buffered().use { sink ->
                    var position = offset
                    while (true) {
                        val chunk = source.readChunk(position, 128 * 1024)
                        if (chunk.isEmpty()) break
                        sink.write(chunk)
                        position += chunk.size
                    }
                }
            }
            source.close()
            reply(out, "226 Transfer complete")
        } catch (_: Exception) {
            reply(out, "425 Transfer failed")
        }
        return true
    }

    private suspend fun store(argument: String, append: Boolean, restart: Long, out: OutputStream): Boolean {
        val folder = cwd
        val name = argument.trim().substringAfterLast('/')
        if (name.isEmpty()) {
            reply(out, "550 Invalid name")
            return true
        }
        reply(out, "150 Ready for data")
        try {
            val file = if (append) {
                folder.child(name).getOrNull() as? VFile
                    ?: folder.create(name).getOrThrow()
            } else {
                folder.destination(name).getOrThrow()
            }
            val data = openData()
            val start = when {
                append -> file.stat().getOrNull()?.size ?: 0L
                restart > 0 -> restart
                else -> 0L
            }
            val target = file.open(OpenMode.WRITE).getOrThrow()
            data.use { socket ->
                var position = start
                val input: InputStream = socket.getInputStream().buffered()
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    target.writeAt(position, buffer.copyOf(count))
                    position += count
                }
                if (target.seekable) target.truncate(position)
            }
            target.close()
            reply(out, "226 Transfer complete")
        } catch (_: Exception) {
            reply(out, "425 Transfer failed")
        }
        return true
    }

    // ── Mutation ───────────────────────────────────────────────────────────

    private suspend fun deleteFile(argument: String, out: OutputStream): Boolean {
        val file = resolveFile(argument)
        val result = file?.delete()
        reply(out, if (result?.isSuccess == true) "250 File deleted" else "550 Cannot delete")
        return true
    }

    private suspend fun makeDirectory(argument: String, out: OutputStream): Boolean {
        // An absolute path creates inside its parent; a bare name in the cwd.
        val clean = argument.trim().trimEnd('/')
        val name = clean.substringAfterLast('/')
        val parentPath = clean.substringBeforeLast('/', missingDelimiterValue = "")
        val parent = when {
            parentPath.isEmpty() && clean.startsWith('/') -> root
            parentPath.isEmpty() -> cwd
            else -> resolveFolder(parentPath)
        }
        val result = if (name.isEmpty() || parent == null) null else parent.mkdir(name)
        reply(out, if (result?.isSuccess == true) "257 Directory created" else "550 Cannot create directory")
        return true
    }

    private suspend fun removeDirectory(argument: String, out: OutputStream): Boolean {
        val folder = resolveFolder(argument)
        // Never remove the folder the server was started on.
        if (folder == null || folder.path == root.path) {
            reply(out, "550 Cannot remove directory")
            return true
        }
        val result = folder.delete()
        reply(out, if (result.isSuccess) "250 Directory removed" else "550 Cannot remove directory")
        return true
    }

    private suspend fun renameFile(argument: String, out: OutputStream): Boolean {
        val node = resolveNode(argument)
        return if (node == null) {
            reply(out, "550 No such file")
            true
        } else {
            renameFrom = node.parent
            renameName = node.name
            reply(out, "350 Ready for destination name")
            true
        }
    }

    private suspend fun renameTo(argument: String, out: OutputStream): Boolean {
        val from = renameFrom
        val name = renameName
        val newName = argument.trim().substringAfterLast('/')
        renameFrom = null
        renameName = null
        if (from == null || name == null || newName.isEmpty()) {
            reply(out, "503 Rename not started")
            return true
        }
        val node = from.child(name).getOrNull()
        val result = node?.rename(newName)
        reply(out, if (result?.isSuccess == true) "250 Renamed" else "550 Cannot rename")
        return true
    }

    // ── Wire helpers ───────────────────────────────────────────────────────

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0) return if (builder.isEmpty()) null else builder.toString()
            if (byte == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(byte.toChar())
            if (builder.length > 4096) return null
        }
    }

    private fun reply(out: OutputStream, text: String) {
        out.write((text + "\r\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }
}
