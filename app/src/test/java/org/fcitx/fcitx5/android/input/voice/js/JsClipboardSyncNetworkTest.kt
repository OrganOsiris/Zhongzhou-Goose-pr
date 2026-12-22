/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import okhttp3.Dns
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

class JsClipboardSyncNetworkTest {
    private var active = true
    private var lan = false
    private val public = InetAddress.getByName("8.8.8.8")
    private val privateIp = InetAddress.getByName("192.168.1.2")
    private var answers = listOf(public)
    private val net = JsClipboardSyncNetwork({ check(active) }, { lan }, object : Dns {
        override fun lookup(hostname: String) = answers
    })

    @Test fun mixedAnswersRequireSeparateLanConsentAndRecheckItAtConnect() {
        assertEquals(answers, net.lookup("sync.example"))
        answers = listOf(public, privateIp)
        assertThrows(IOException::class.java) { net.lookup("sync.example") }
        lan = true
        assertEquals(answers, net.lookup("sync.example"))
        net.checkAddress(InetAddress.getByName("fd01::1"))
        lan = false
        net.createSocket().use { socket ->
            assertThrows(IOException::class.java) { socket.connect(InetSocketAddress(privateIp, 443), 1) }
            assertFalse(socket.isConnected)
        }
        active = false
        assertThrows(IOException::class.java) { net.checkAddress(public) }
    }

    @Test fun localSpecialAndUnresolvedAddressesNeverReachASocket() {
        lan = true
        listOf("0.0.0.0", "127.0.0.1", "169.254.169.254", "100.64.0.1", "224.0.0.1",
            "255.255.255.255", "::", "::1", "fe80::1", "::ffff:127.0.0.1", "ff02::1",
            "2002:7f00:1::1", "64:ff9b::7f00:1").forEach { literal ->
            assertThrows(IOException::class.java) { net.checkAddress(InetAddress.getByName(literal)) }
        }
        net.createSocket().use { socket ->
            assertThrows(IOException::class.java) { socket.connect(InetSocketAddress.createUnresolved("localhost", 443)) }
        }
    }

    @Test fun routesAreDirectIsolatedAndCannotRedirect() {
        val base = OkHttpClient()
        val client = net.client(base)
        assertSame(net, client.socketFactory)
        assertSame(net, client.dns)
        assertEquals(Proxy.NO_PROXY, client.proxy)
        assertNotSame(base.connectionPool, client.connectionPool)
        assertFalse(client.followRedirects || client.followSslRedirects)
    }
}
