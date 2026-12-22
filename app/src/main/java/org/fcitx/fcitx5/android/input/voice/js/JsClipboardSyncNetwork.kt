/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

/** A host grant is not a LAN grant. Never let an unchecked proxy or a pooled route choose the peer. */
internal class JsClipboardSyncNetwork(
    private val ensureNetwork: () -> Unit,
    private val allowLan: () -> Boolean,
    private val resolver: Dns = Dns.SYSTEM,
) : Dns, SocketFactory() {
    fun client(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .dns(this)
        .socketFactory(this)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            checkGrant()
            chain.proceed(chain.request())
        }
        .build()

    override fun lookup(hostname: String): List<InetAddress> {
        checkGrant()
        val answers = resolver.lookup(hostname).toList()
        if (answers.isEmpty()) throw UnknownHostException("No sync endpoint address")
        // Reject mixed public/private answers instead of letting retries change the trust boundary.
        answers.forEach(::checkAddress)
        return answers
    }

    private fun checkGrant(privateAddress: Boolean = false) {
        try {
            ensureNetwork()
            if (privateAddress && !allowLan()) throw IOException("LAN access has not been granted")
        } catch (e: RuntimeException) {
            // OkHttp asynchronous workers expect IOExceptions, not stale-ticket assertions.
            throw IOException("Sync network access is no longer authorized", e)
        }
    }

    internal fun checkAddress(address: InetAddress) {
        val bytes = address.address
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        val c = bytes[2].toInt() and 255
        val lan = when (bytes.size) {
            4 -> when {
                a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 -> true
                a == 0 || a == 127 || a >= 224 || a == 169 && b == 254 ||
                    a == 100 && b in 64..127 || a == 192 && (b == 0 && c in setOf(0, 2) || b == 88 && c == 99) ||
                    a == 198 && (b in 18..19 || b == 51 && c == 100) || a == 203 && b == 0 && c == 113 -> denied()
                else -> false
            }
            16 -> when {
                a == 0xfc || a == 0xfd -> true
                // Only native global unicast. Excludes mapped, local, multicast and transition ranges.
                a !in 0x20..0x3f || a == 0x20 && (b == 2 || b == 1 &&
                    (c <= 1 || c == 0x0d && bytes[3].toInt() and 255 == 0xb8)) -> denied()
                else -> false
            }
            else -> denied()
        }
        checkGrant(lan)
    }

    // OkHttp also bypasses DNS for numeric hosts. Validate the exact already-resolved connect target.
    override fun createSocket(): Socket = object : Socket(Proxy.NO_PROXY) {
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val address = (endpoint as? InetSocketAddress)?.address ?: denied()
            checkAddress(address)
            super.connect(endpoint, timeout)
        }
    }

    // OkHttp layers TLS over the socket created by this class, whose connect() already validated
    // the exact peer address, so only that handshake overload is delegated.
    internal fun tlsFactory(base: SSLSocketFactory): SSLSocketFactory = object : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            base.createSocket(socket, host, port, autoClose)
        override fun createSocket(): Socket = base.createSocket()
        override fun createSocket(host: String, port: Int): Socket = denied()
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = denied()
        override fun createSocket(host: InetAddress, port: Int): Socket = denied()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = denied()
    }
    // OkHttp uses only the no-argument overload. Do not allow a second implicit DNS resolution.
    override fun createSocket(host: String, port: Int): Socket = denied()
    override fun createSocket(host: InetAddress, port: Int): Socket = denied()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = denied()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = denied()
    private fun denied(): Nothing = throw IOException("Disallowed sync destination")
}
