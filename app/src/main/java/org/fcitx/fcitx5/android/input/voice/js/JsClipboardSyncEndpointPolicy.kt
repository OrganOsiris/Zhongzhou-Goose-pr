/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Inert destination eligibility for one clipboard-sync registration and current ordinary settings.
 * Only declared, active endpoint fields contribute origins; other plugin settings and static hosts
 * do not. This is not consent, a network permission, or a DNS/address/LAN check. A future transport
 * owner must perform those independent checks and rebuild this snapshot whenever settings change.
 */
internal class JsClipboardSyncEndpointPolicy(
    declaration: JsClipboardSyncMeta,
    settings: Map<String, String>,
) {
    data class Origin(val scheme: String, val host: String, val port: Int)

    private val allowedOrigins = configuredOrigins(declaration.endpointSettings, settings)

    /** Defensive snapshots; host eligibility alone must never replace a full URL check. */
    val origins: Set<Origin> get() = allowedOrigins.toSet()
    val hosts: Set<String> get() = allowedOrigins.mapTo(linkedSetOf()) { it.host }

    /** Exact canonical bare host only: no wildcard, suffix, URL, userinfo or port matching. */
    fun allows(host: String): Boolean {
        if (host.any { it.code > 0x7f }) return false
        val canonical = host.lowercase(Locale.ROOT)
        return allowedOrigins.any { it.host == canonical }
    }

    fun allowsUrl(url: String): Boolean {
        val endpoint = parseEndpoint(url) ?: return false
        return endpoint.origin in allowedOrigins
    }

    /** HTTPS only, with the configured scheme/host/effective port preserved. */
    fun checkUrl(url: String): HttpUrl = checkEndpoint(url, "https")

    /** WSS only. Like the existing host helper, the returned OkHttp URL uses HTTPS internally. */
    fun checkWebSocketUrl(url: String): HttpUrl = checkEndpoint(url, "wss")

    /** OkHttp normalizes WSS URLs to HTTPS when it reports a connected socket destination. */
    fun checkWebSocketTransportUrl(url: String): HttpUrl {
        val websocketUrl = if (url.startsWith("https://", ignoreCase = true)) {
            "wss://" + url.substringAfter("://")
        } else {
            url
        }
        return checkWebSocketUrl(websocketUrl)
    }

    private fun checkEndpoint(url: String, scheme: String): HttpUrl {
        val endpoint = requireNotNull(parseEndpoint(url)) { "Invalid secure clipboard sync endpoint" }
        require(endpoint.origin.scheme == scheme) { "Unexpected clipboard sync endpoint scheme" }
        require(endpoint.origin in allowedOrigins) { "Clipboard sync endpoint is not active" }
        return endpoint.url
    }

    private data class Endpoint(val origin: Origin, val url: HttpUrl)

    companion object {
        // Keep these structural limits aligned with JsClipboardSyncMeta. Revalidate DTOs that may
        // have been constructed directly rather than trusting a prior parse or a UI visibility rule.
        private const val MAX_ENDPOINT_SETTINGS = 128
        private const val MAX_CONDITION_DEPTH = 8
        private const val MAX_CONDITION_NODES = 128
        private const val MAX_CONDITION_CHILDREN = 64
        private const val MAX_CONDITION_VALUE_LENGTH = 512
        private const val MAX_URL_LENGTH = 8192
        private val KEY_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

        private fun configuredOrigins(
            endpoints: List<JsClipboardSyncEndpointSetting>,
            settings: Map<String, String>,
        ): Set<Origin> {
            if (endpoints.size > MAX_ENDPOINT_SETTINGS ||
                endpoints.any { !KEY_PATTERN.matches(it.key) } ||
                endpoints.map { it.key }.distinct().size != endpoints.size
            ) return emptySet()
            val result = linkedSetOf<Origin>()
            for (endpoint in endpoints) {
                val condition = endpoint.activeWhen
                val active = if (condition == null) true else matches(condition, settings) ?: return emptySet()
                if (!active) continue
                // Do not enumerate settings.values: unrelated or inactive fields cannot add hosts.
                val configured = settings[endpoint.key]?.let(::parseEndpoint) ?: continue
                result += configured.origin
            }
            return result
        }

        /** null is structurally invalid; a missing current value is a nonmatching leaf, not true. */
        private fun matches(root: JsonObject, settings: Map<String, String>): Boolean? {
            var nodes = 0
            fun visit(condition: JsonObject, depth: Int): Boolean? {
                nodes++
                if (depth > MAX_CONDITION_DEPTH || nodes > MAX_CONDITION_NODES) return null
                val keyElement = condition["key"]
                if (keyElement != null) {
                    if (condition.keys != setOf("key", "value")) return null
                    val key = (keyElement as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)
                        ?.contentOrNull ?: return null
                    val expected = (condition["value"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)
                        ?.contentOrNull ?: return null
                    if (expected.length > MAX_CONDITION_VALUE_LENGTH) return null
                    return settings[key] == expected
                }
                if (condition.isEmpty() || condition.keys.any { it != "all" && it != "any" }) return null
                var matches = true
                for (operator in listOf("all", "any")) {
                    val raw = condition[operator] ?: continue
                    val children = raw as? JsonArray ?: return null
                    if (children.size !in 1..MAX_CONDITION_CHILDREN) return null
                    var groupMatches = operator == "all"
                    for (child in children) {
                        val objectChild = child as? JsonObject ?: return null
                        val childMatches = visit(objectChild, depth + 1) ?: return null
                        // Always visit every branch, even after a decisive true/false result, so
                        // malformed branches and over-budget trees cannot hide in short circuits.
                        groupMatches = if (operator == "all") groupMatches && childMatches
                            else groupMatches || childMatches
                    }
                    // When both operators are present, both groups must match.
                    matches = matches && groupMatches
                }
                return matches
            }
            return visit(root, 0)
        }

        private fun parseEndpoint(url: String): Endpoint? {
            if (url.isEmpty() || url.length > MAX_URL_LENGTH ||
                url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }
            ) return null
            val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT)
            if (scheme != "https" && scheme != "wss") return null
            // URI supplies strict syntax checking (including malformed percent escapes), not DNS.
            // Reject forms that OkHttp would otherwise repair or interpret as a different authority.
            val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
            val authority = uri.rawAuthority ?: return null
            if (uri.isOpaque || uri.rawUserInfo != null || uri.rawFragment != null ||
                uri.host.isNullOrEmpty() || authority.isEmpty() ||
                '@' in authority || '%' in authority || authority.endsWith(':') ||
                uri.port < -1 || uri.port == 0 || uri.port > 65535
            ) return null
            // URI.host intentionally requires an unambiguous ASCII server authority. International
            // hostnames can use explicit A-label/punycode form; IPv6 literals retain OkHttp's form.
            val parsed = ("https://" + url.substringAfter("://")).toHttpUrlOrNull() ?: return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
                parsed.port != (uri.port.takeIf { it != -1 } ?: 443)
            ) return null
            return Endpoint(Origin(scheme, parsed.host, parsed.port), parsed)
        }
    }
}
