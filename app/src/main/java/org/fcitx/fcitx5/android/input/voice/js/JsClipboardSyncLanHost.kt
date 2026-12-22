/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * Bounded implementation of the Foxy "foxy.lan" namespace. Every call is gated by the permission
 * check performed in JsClipboardSyncBindings; this type only enforces transport limits and refuses
 * any address that is not on the local segment.
 */
internal interface JsClipboardSyncLanAdapter {
    fun setEventListener(listener: (JsonObject) -> Unit)
    suspend fun identity(): JsonObject
    suspend fun udpOpen(port: Int): JsonObject
    suspend fun udpSend(id: String, host: String, port: Int, text: String)
    suspend fun listen(firstPort: Int, lastPort: Int): JsonObject
    suspend fun connect(host: String, port: Int): String
    suspend fun startTls(id: String, client: Boolean, expectedFingerprint: String): JsonObject
    suspend fun readLine(id: String): String
    fun watchLines(id: String)
    suspend fun sendLine(id: String, text: String)
    suspend fun readBytes(id: String, length: Int): ByteArray
    suspend fun serveBytes(firstPort: Int, lastPort: Int, bytes: ByteArray, peerFingerprint: String): JsonObject
    fun close(id: String)
    fun closeAll()
}

internal class JsClipboardSyncLanHost(
    private val context: Context = org.fcitx.fcitx5.android.FcitxApplication.getInstance(),
    private val pluginId: String,
    private val now: () -> Long = { System.currentTimeMillis() },
) : JsClipboardSyncLanAdapter {
    private val handles = ConcurrentHashMap<String, Handle>()
    private val ids = AtomicInteger()

    @Volatile
    private var listener: ((JsonObject) -> Unit)? = null

    @Volatile
    private var loadedIdentity: JsClipboardSyncLanTls.Identity? = null

    @Volatile
    private var closed = false

    override fun setEventListener(listener: (JsonObject) -> Unit) {
        this.listener = listener
    }

    override suspend fun identity(): JsonObject = withContext(Dispatchers.IO) {
        val loaded = resolveIdentity()
        buildJsonObject {
            put("id", JsClipboardSyncLanTls.publicKeyId(loaded.certificate))
            put("certificate", JsClipboardSyncLanTls.base64(loaded.certificate.encoded))
            put("publicKey", JsClipboardSyncLanTls.base64(loaded.certificate.publicKey.encoded))
            put("subject", loaded.certificate.subjectX500Principal.name)
            put("fingerprint", JsClipboardSyncLanTls.fingerprint(loaded.certificate))
        }
    }

    override suspend fun udpOpen(port: Int): JsonObject = withContext(Dispatchers.IO) {
        requirePort(port)
        val socket = DatagramSocket(null)
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
        } catch (error: Throwable) {
            socket.close()
            throw error
        }
        val handle = Handle(newId("udp"), Kind.DATAGRAM)
        handle.datagram = socket
        track(handle)
        startUdpReader(handle, socket)
        buildJsonObject { put("id", handle.id) }
    }

    override suspend fun udpSend(id: String, host: String, port: Int, text: String) {
        withContext(Dispatchers.IO) {
            requirePort(port)
            require(text.length <= UDP_BYTES && text.toByteArray(Charsets.UTF_8).size <= UDP_BYTES) {
                "UDP payload exceeds its limit"
            }
            val handle = requireHandle(id, Kind.DATAGRAM)
            val socket = handle.datagram ?: error("LAN handle is closed")
            val payload = text.toByteArray(Charsets.UTF_8)
            if (host.trim().equals(BROADCAST, ignoreCase = true)) {
                socket.broadcast = true
                socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName(BROADCAST_ADDRESS), port))
            } else {
                val target = JsClipboardSyncLanAddress.resolveLan(host)
                socket.send(DatagramPacket(payload, payload.size, target.address, port))
            }
            emit(buildJsonObject {
                put("type", "sent")
                put("id", handle.id)
                put("timestamp", now())
            })
        }
    }

    override suspend fun listen(firstPort: Int, lastPort: Int): JsonObject = withContext(Dispatchers.IO) {
        val bounds = requirePortRange(firstPort, lastPort)
        val server = bindAny(bounds)
        val handle = Handle(newId("tcp"), Kind.SERVER)
        handle.server = server
        track(handle)
        startAcceptLoop(handle, server, serve = null)
        buildJsonObject {
            put("id", handle.id)
            put("port", server.localPort)
        }
    }

    override suspend fun connect(host: String, port: Int): String = withContext(Dispatchers.IO) {
        requirePort(port)
        val target = JsClipboardSyncLanAddress.resolveLan(host)
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(target.address, port), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            registerStream(socket)
        } catch (error: Throwable) {
            runCatching { socket.close() }
            throw error
        }
    }

    override suspend fun startTls(id: String, client: Boolean, expectedFingerprint: String): JsonObject =
        withContext(Dispatchers.IO) {
            val handle = requireHandle(id, Kind.SOCKET)
            val expected = JsClipboardSyncLanTls.normalizeFingerprint(expectedFingerprint)
            require(expectedFingerprint.isBlank() || expected.isNotEmpty()) { "Invalid LAN peer fingerprint" }
            synchronized(handle.lock) {
                check(handle.watcher == null && !handle.upgraded) { "LAN handle is already in use" }
                synchronized(handle.writeLock) {
                    try {
                        val plain = requireNotNull(handle.socket)
                        val ssl = upgrade(plain, client, expected)
                        handle.socket = ssl
                        handle.input = BufferedInputStream(ssl.inputStream)
                        handle.output = ssl.outputStream
                        handle.upgraded = true
                        val peer = ssl.session.peerCertificates.first() as X509Certificate
                        buildJsonObject {
                            put("id", handle.id)
                            put("fingerprint", JsClipboardSyncLanTls.fingerprint(peer))
                            put("certificate", JsClipboardSyncLanTls.base64(peer.encoded))
                            put("publicKey", JsClipboardSyncLanTls.base64(peer.publicKey.encoded))
                            put("subject", peer.subjectX500Principal.name)
                        }
                    } catch (error: Throwable) {
                        close(id)
                        throw error
                    }
                }
            }
        }

    private fun upgrade(socket: Socket, client: Boolean, expected: String): SSLSocket {
        val identity = resolveIdentity()
        val factory = if (client) JsClipboardSyncLanTls.clientSocketFactory(identity)
            else JsClipboardSyncLanTls.serverSocketFactory(identity)
        val ssl = factory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket
        try {
            ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
            ssl.startHandshake()
            val peer = ssl.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: error("LAN peer presented no certificate")
            check(expected.isEmpty() || expected == JsClipboardSyncLanTls.fingerprint(peer)) {
                "LAN peer certificate changed"
            }
            ssl.soTimeout = 0
            return ssl
        } catch (error: Throwable) {
            runCatching { ssl.close() }
            throw error
        }
    }

    override suspend fun readLine(id: String): String = withContext(Dispatchers.IO) {
        val handle = requireHandle(id, Kind.SOCKET)
        synchronized(handle.lock) {
            check(handle.watcher == null) { "LAN handle is already watched" }
            readLineLocked(handle)
        }
    }

    override fun watchLines(id: String) {
        val handle = requireHandle(id, Kind.SOCKET)
        synchronized(handle.lock) {
            check(handle.watcher == null) { "LAN handle is already watched" }
            val thread = Thread({ watchLoop(handle) }, "foxy-lan-lines-" + handle.id)
            thread.isDaemon = true
            handle.watcher = thread
            thread.start()
        }
    }

    override suspend fun sendLine(id: String, text: String) {
        withContext(Dispatchers.IO) {
            require(text.length <= LINE_BYTES && text.toByteArray(Charsets.UTF_8).size <= LINE_BYTES) {
                "LAN line exceeds its limit"
            }
            require(text.none { it == '\n' || it == '\r' }) { "LAN line must not contain a newline" }
            val handle = requireHandle(id, Kind.SOCKET)
            synchronized(handle.writeLock) {
                val output = handle.output ?: error("LAN handle is unavailable")
                output.write((text + "\n").toByteArray(Charsets.UTF_8))
                output.flush()
            }
        }
    }

    override suspend fun readBytes(id: String, length: Int): ByteArray = withContext(Dispatchers.IO) {
        require(length in 0..BYTES_LIMIT) { "LAN payload exceeds its limit" }
        val handle = requireHandle(id, Kind.SOCKET)
        synchronized(handle.lock) {
            check(handle.watcher == null) { "LAN handle is already watched" }
            val input = handle.input ?: error("LAN handle is unavailable")
            val result = ByteArrayOutputStream(minOf(length, 64 * 1024))
            val buffer = ByteArray(16 * 1024)
            var remaining = length
            handle.socket?.soTimeout = READ_TIMEOUT_MS
            try {
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read < 0) break
                    result.write(buffer, 0, read)
                    remaining -= read
                }
            } catch (timeout: SocketTimeoutException) {
                throw IllegalStateException("LAN payload timed out", timeout)
            } finally {
                runCatching { handle.socket?.soTimeout = 0 }
            }
            check(remaining == 0) { "LAN peer closed before the payload completed" }
            result.toByteArray()
        }
    }

    override suspend fun serveBytes(
        firstPort: Int, lastPort: Int, bytes: ByteArray, peerFingerprint: String,
    ): JsonObject = withContext(Dispatchers.IO) {
        require(bytes.size <= BYTES_LIMIT) { "LAN payload exceeds its limit" }
        val bounds = requirePortRange(firstPort, lastPort)
        val expected = JsClipboardSyncLanTls.normalizeFingerprint(peerFingerprint)
        require(expected.isNotEmpty()) { "Invalid LAN peer fingerprint" }
        val server = bindAny(bounds)
        server.soTimeout = READ_TIMEOUT_MS
        val handle = Handle(newId("serve"), Kind.SERVER)
        handle.server = server
        track(handle)
        startAcceptLoop(handle, server, serve = Serve(bytes, expected))
        buildJsonObject {
            put("id", handle.id)
            put("port", server.localPort)
        }
    }

    override fun close(id: String) {
        val handle = handles.remove(id) ?: return
        releaseHandle(handle)
        emit(buildJsonObject {
            put("type", "closed")
            put("id", id)
            put("timestamp", now())
        })
    }

    override fun closeAll() {
        val remaining = synchronized(handles) {
            closed = true
            listener = null
            handles.values.toList().also { handles.clear() }
        }
        remaining.forEach(::releaseHandle)
    }

    private fun resolveIdentity(): JsClipboardSyncLanTls.Identity {
        loadedIdentity?.let { return it }
        synchronized(identityLock) {
            loadedIdentity?.let { return it }
            val file = identityFile()
            val loaded = runCatching {
                check(file.isFile && file.length() in 1..MAX_IDENTITY_BYTES) { "missing identity" }
                JsClipboardSyncLanTls.loadIdentity(file.readBytes())
            }.getOrNull() ?: run {
                val generated = JsClipboardSyncLanTls.generateIdentity("foxy-lan-" + now().toString(16))
                file.parentFile?.mkdirs()
                val buffer = ByteArrayOutputStream()
                JsClipboardSyncLanTls.saveIdentity(generated, buffer)
                file.writeBytes(buffer.toByteArray())
                generated
            }
            loadedIdentity = loaded
            return loaded
        }
    }

    private fun identityFile(): File {
        val key = JsClipboardSyncCrypto.sha256Hex(pluginId)
        return File(File(context.filesDir, IDENTITY_DIRECTORY), "lan-$key.p12")
    }

    private fun newId(prefix: String): String = prefix + "-" + ids.incrementAndGet().toString(36) + "-" + now().toString(36)

    internal fun registerStream(socket: Socket): String {
        JsClipboardSyncLanAddress.requireAddress(socket.inetAddress)
        val handle = Handle(newId("tcp"), Kind.SOCKET)
        handle.socket = socket
        handle.input = BufferedInputStream(socket.getInputStream())
        handle.output = socket.getOutputStream()
        track(handle)
        return handle.id
    }

    /** Bounds live handles so a script cannot exhaust sockets by opening without closing. */
    private fun track(handle: Handle) {
        synchronized(handles) {
            if (closed || handles.size >= MAX_HANDLES) {
                releaseHandle(handle)
                error("LAN session is closed or full")
            }
            handles[handle.id] = handle
        }
    }

    private fun requireHandle(id: String, kind: Kind? = null): Handle {
        val handle = handles[id] ?: error("LAN handle is unavailable")
        if (kind != null) check(handle.kind == kind) { "LAN handle is unavailable" }
        check(!handle.closed) { "LAN handle is closed" }
        return handle
    }

    private fun bindAny(bounds: IntRange): ServerSocket {
        for (port in bounds) {
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(port))
                return server
            } catch (_: java.io.IOException) {
                server.close()
            }
        }
        throw IllegalStateException("No LAN port is available")
    }

    private fun requirePort(port: Int) {
        require(port in 1..65535) { "Invalid LAN port" }
    }

    private fun requirePortRange(firstPort: Int, lastPort: Int): IntRange {
        requirePort(firstPort)
        requirePort(lastPort)
        require(firstPort <= lastPort) { "Invalid LAN port range" }
        require(lastPort - firstPort + 1 <= MAX_PORTS) { "LAN port range is too wide" }
        return firstPort..lastPort
    }

    private fun startAcceptLoop(handle: Handle, server: ServerSocket, serve: Serve?) {
        val thread = Thread({
            try {
                while (!handle.closed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    if (handle.closed || (serve != null && !allowedPeer(socket.inetAddress))) {
                        socket.close()
                        continue
                    }
                    if (serve != null) {
                        handle.socket = socket
                        server.close()
                        socket.use {
                            if (handle.closed) return@use
                            upgrade(it, client = false, expected = serve.expectedFingerprint).use { ssl ->
                                ssl.outputStream.write(serve.bytes)
                                ssl.outputStream.flush()
                            }
                        }
                        break
                    }
                    runCatching {
                        socket.tcpNoDelay = true
                        val accepted = registerStream(socket)
                        if (handle.closed) close(accepted) else emit(buildJsonObject {
                            put("type", "accept")
                            put("listener", handle.id)
                            put("id", accepted)
                            put("host", socket.inetAddress.hostAddress.orEmpty())
                            put("port", socket.port)
                            put("timestamp", now())
                        })
                    }.onFailure { runCatching { socket.close() } }
                }
            } catch (_: Exception) {
                // The peer disconnected or failed its one-shot TLS handshake.
            } finally {
                close(handle.id)
            }
        }, "foxy-lan-accept-" + handle.id)
        thread.isDaemon = true
        handle.acceptor = thread
        thread.start()
    }

    private fun startUdpReader(handle: Handle, socket: DatagramSocket) {
        val thread = Thread({
            val buffer = ByteArray(UDP_BYTES + 1)
            while (!handle.closed) {
                val packet = DatagramPacket(buffer, buffer.size)
                val received = runCatching { socket.receive(packet) }.isSuccess
                if (!received) break
                if (!acceptsDatagram(packet.address, packet.length)) continue
                val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                emit(buildJsonObject {
                    put("type", "datagram")
                    put("id", handle.id)
                    put("host", packet.address.hostAddress.orEmpty())
                    put("port", packet.port)
                    put("text", text)
                    put("timestamp", now())
                })
            }
            close(handle.id)
        }, "foxy-lan-udp-" + handle.id)
        thread.isDaemon = true
        handle.acceptor = thread
        thread.start()
    }

    private fun watchLoop(handle: Handle) {
        try {
            while (!handle.closed) {
                val line = runCatching { readLineLocked(handle, watching = true) }.getOrNull() ?: break
                emit(buildJsonObject {
                    put("type", "line")
                    put("id", handle.id)
                    put("text", line)
                    put("timestamp", now())
                })
            }
        } finally {
            close(handle.id)
        }
    }

    private fun readLineLocked(handle: Handle, watching: Boolean = false): String {
        val input = handle.input ?: error("LAN handle is unavailable")
        val buffer = ByteArrayOutputStream()
        if (!watching) handle.socket?.soTimeout = READ_TIMEOUT_MS
        try {
            while (true) {
                val value = input.read()
                if (value < 0) break
                if (value == '\n'.code) return String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
                buffer.write(value)
                check(buffer.size() <= LINE_BYTES) { "LAN line exceeds its limit" }
            }
        } catch (timeout: SocketTimeoutException) {
            throw IllegalStateException("LAN line timed out", timeout)
        } finally {
            runCatching { handle.socket?.soTimeout = 0 }
        }
        val text = String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
        check(text.isNotEmpty()) { "LAN peer closed the connection" }
        return text
    }

    private fun releaseHandle(handle: Handle) {
        handle.closed = true
        runCatching { handle.server?.close() }
        runCatching { handle.datagram?.close() }
        runCatching { handle.socket?.close() }
        runCatching { handle.acceptor?.interrupt() }
        runCatching { handle.watcher?.interrupt() }
    }

    private fun emit(event: JsonObject) {
        val sink = listener ?: return
        if (closed) return
        runCatching { sink(event) }
    }

    private enum class Kind { SOCKET, SERVER, DATAGRAM }

    private class Serve(val bytes: ByteArray, val expectedFingerprint: String)

    private class Handle(val id: String, val kind: Kind) {
        val lock = Any()
        val writeLock = Any()

        @Volatile
        var closed = false
        @Volatile
        var socket: Socket? = null
        var input: InputStream? = null
        var output: OutputStream? = null
        var datagram: DatagramSocket? = null
        var server: ServerSocket? = null
        var acceptor: Thread? = null
        var watcher: Thread? = null
        var upgraded = false
    }

    companion object {
        const val LINE_BYTES = 64 * 1024
        const val UDP_BYTES = 8 * 1024
        const val BYTES_LIMIT = 20 * 1024 * 1024
        const val MAX_PORTS = 129
        const val MAX_HANDLES = 16
        const val CONNECT_TIMEOUT_MS = 10_000
        const val HANDSHAKE_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 60_000
        private const val BROADCAST = "broadcast"
        private const val BROADCAST_ADDRESS = "255.255.255.255"
        private const val IDENTITY_DIRECTORY = "js_clipboard_sync"
        private val identityLock = Any()
        private fun allowedPeer(address: InetAddress): Boolean =
            JsClipboardSyncLanAddress.classify(address) == JsClipboardSyncLanAddress.Kind.LAN

        internal fun acceptsDatagram(address: InetAddress, size: Int): Boolean =
            size in 0..UDP_BYTES && allowedPeer(address)
        private const val MAX_IDENTITY_BYTES = 64 * 1024
    }
}
