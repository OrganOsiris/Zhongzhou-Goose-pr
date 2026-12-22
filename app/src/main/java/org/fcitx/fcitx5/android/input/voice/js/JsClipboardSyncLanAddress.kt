/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.net.InetAddress

/**
 * The Foxy LAN API is limited to the local segment. This classification never trusts a host name:
 * every resolved address must be private, so a public A record cannot smuggle a remote peer in.
 */
internal object JsClipboardSyncLanAddress {
    enum class Kind { LAN, DENIED }

    fun classify(address: InetAddress): Kind {
        if (address.isAnyLocalAddress || address.isMulticastAddress || address.isLoopbackAddress) return Kind.DENIED
        val bytes = address.address
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        return when (bytes.size) {
            4 -> when {
                a == 10 -> Kind.LAN
                a == 172 && b in 16..31 -> Kind.LAN
                a == 192 && b == 168 -> Kind.LAN
                else -> Kind.DENIED
            }
            16 -> when (a) {
                0xFC, 0xFD -> Kind.LAN
                else -> Kind.DENIED
            }
            else -> Kind.DENIED
        }
    }

    fun requireAddress(address: InetAddress) {
        require(classify(address) == Kind.LAN) { "LAN access denied" }
    }

    fun requireLan(host: String, resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName): String =
        resolveLan(host, resolve).host

    /**
     * Resolve once and hand back the already validated address, so the socket connects to exactly
     * the address that passed the private-range check. Resolving again at connect time would let a
     * second DNS answer route the connection somewhere else.
     */
    fun resolveLan(host: String, resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName): Resolved {
        val normalized = JsClipboardSyncLan.requireHost(host)
        val addresses = try { resolve(normalized) } catch (error: Exception) {
            throw IllegalArgumentException("LAN host does not resolve", error)
        }
        require(addresses.isNotEmpty()) { "LAN host does not resolve" }
        addresses.forEach(::requireAddress)
        return Resolved(normalized, addresses.first())
    }

    class Resolved(val host: String, val address: InetAddress)
}
