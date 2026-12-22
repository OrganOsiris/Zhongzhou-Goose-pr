/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import okhttp3.HttpUrl

/** LAN checks are deliberately separate from endpoint declaration and URL parsing. */
internal object JsClipboardSyncLan {
    const val MAX_HOST_LENGTH = 253

    /** Validates an exact host for an owner supplied LAN adapter; it never resolves DNS. */
    fun requireHost(host: String): String {
        val normalized = host.trim().lowercase().trimEnd('.')
        require(normalized.isNotEmpty() && normalized.length <= MAX_HOST_LENGTH) { "Invalid LAN host" }
        require(normalized.none { it.isWhitespace() || it.isISOControl() }) { "Invalid LAN host" }
        require(!normalized.any { it in "/\\@?#%[]" }) { "Invalid LAN host" }
        require(HOST.matches(normalized) || IPV6.matches(normalized)) { "Invalid LAN host" }
        return normalized
    }

    /** Calls an explicit owner supplied LAN decision; endpoint policy is not a LAN check. */
    fun requireAllowed(host: String, isLanHost: (String) -> Boolean): String {
        val normalized = requireHost(host)
        check(isLanHost(normalized)) { "LAN access denied" }
        return normalized
    }

    fun requireAllowed(url: HttpUrl, isLanHost: (String) -> Boolean): HttpUrl {
        requireAllowed(url.host, isLanHost)
        return url
    }

    private val HOST = Regex("^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?))*$")
    private val IPV6 = Regex("^[0-9a-f:]+$", RegexOption.IGNORE_CASE)
}