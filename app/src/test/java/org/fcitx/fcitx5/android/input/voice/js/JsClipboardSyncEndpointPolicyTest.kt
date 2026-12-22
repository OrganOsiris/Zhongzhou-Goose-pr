/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsClipboardSyncEndpointPolicyTest {
    @Test
    fun onlyDeclaredActiveEndpointsContributeHosts() {
        val declaration = meta(
            endpoint("first", all(leaf(), leaf("backend", "first"))),
            endpoint("second", all(leaf(), leaf("backend", "second"))),
        )
        val policy = JsClipboardSyncEndpointPolicy(declaration, mapOf(
            "enabled" to "true", "backend" to "first",
            "first" to "https://first.example/root", "second" to "https://second.example/root",
            "unrelated" to "https://unrelated.example/root",
        ))
        assertEquals(setOf("first.example"), policy.hosts)
        assertEquals("first.example", policy.checkUrl("https://first.example/child").host)
        assertDenied(policy, "https://second.example/root")
        assertDenied(policy, "https://unrelated.example/root")
    }

    @Test
    fun emptyDeclarationCannotUseAnySettingAsAnEndpoint() {
        val policy = JsClipboardSyncEndpointPolicy(meta(), mapOf("endpoint" to URL))
        assertTrue(policy.hosts.isEmpty())
        assertDenied(policy, URL)
    }

    @Test
    fun conditionsUseExactStringsWithoutTrimmingOrBooleanCoercion() {
        for (value in listOf("TRUE", " true", "true ", "1", "false", "")) {
            assertTrue(value, policy(extra = mapOf("enabled" to value)).origins.isEmpty())
        }
        assertTrue(policy().allowsUrl(URL))
    }

    @Test
    fun allRequiresEveryLeafAndAnyRequiresAtLeastOneLeaf() {
        val extra = mapOf("backend" to "first")
        assertTrue(policy(active = all(leaf(), leaf("backend", "first")), extra = extra).allowsUrl(URL))
        assertFalse(policy(active = all(leaf(), leaf("backend", "second")), extra = extra).allowsUrl(URL))
        assertTrue(policy(active = any(leaf("backend", "second"), leaf()), extra = extra).allowsUrl(URL))
        assertFalse(policy(active = any(leaf("backend", "second"), leaf("enabled", "false")), extra = extra).allowsUrl(URL))
    }

    @Test
    fun nestedGroupsMatchTheMetadataParserShape() {
        val active = all(leaf(), any(leaf("backend", "first"), leaf("backend", "second")))
        val values = mapOf("enabled" to "true", "backend" to "second", "endpoint" to URL)
        val declaration = meta(endpoint(active = active))
        val parsed = JsClipboardSyncMeta.parse(declaration.toJsonObject().toString(), values.keys)
        assertNotNull(parsed)
        assertTrue(JsClipboardSyncEndpointPolicy(parsed!!, values).allowsUrl(URL))
    }

    @Test
    fun simultaneousAllAndAnyGroupsAreConjoined() {
        val active = JsonObject(mapOf(
            "all" to JsonArray(listOf(leaf())),
            "any" to JsonArray(listOf(leaf("backend", "first"), leaf("backend", "second"))),
        ))
        assertTrue(policy(active = active, extra = mapOf("backend" to "first")).allowsUrl(URL))
        assertFalse(policy(active = active, extra = mapOf("backend" to "third")).allowsUrl(URL))
        assertFalse(policy(active = active, extra = mapOf("backend" to "first", "enabled" to "false")).allowsUrl(URL))
    }

    @Test
    fun missingConditionValuesNeverDefaultToVisibleOrEmpty() {
        val values = mapOf("endpoint" to URL)
        assertTrue(JsClipboardSyncEndpointPolicy(meta(endpoint()), values).origins.isEmpty())
        assertTrue(JsClipboardSyncEndpointPolicy(meta(endpoint(active = leaf(value = ""))), values).origins.isEmpty())
        assertTrue(policy(active = leaf(value = ""), extra = mapOf("enabled" to "")).allowsUrl(URL))
    }

    @Test
    fun aMissingAnyBranchDoesNotMaskAnotherMatchingLeaf() {
        assertTrue(policy(active = any(leaf("missing"), leaf())).allowsUrl(URL))
        assertFalse(policy(active = all(leaf("missing"), leaf())).allowsUrl(URL))
    }

    @Test
    fun onlyReferencedCurrentSettingsAreReadAndInactiveEndpointValuesAreNotRead() {
        val reads = mutableListOf<String>()
        val backing = mapOf("enabled" to "true", "endpoint" to URL)
        val guarded = object : Map<String, String> by backing {
            override val values: Collection<String> get() = error("Do not enumerate settings values")
            override val entries: Set<Map.Entry<String, String>> get() = error("Do not enumerate settings entries")
            override fun get(key: String): String? {
                reads += key
                check(key != "inactive") { "Do not read inactive endpoint values" }
                return backing[key]
            }
        }
        val declaration = meta(endpoint(), endpoint("inactive", leaf(value = "false")))
        assertEquals(setOf("sync.example"), JsClipboardSyncEndpointPolicy(declaration, guarded).hosts)
        assertEquals(setOf("enabled", "endpoint"), reads.toSet())
    }

    @Test
    fun missingBlankOrInvalidActiveEndpointsCannotContributeAnOrigin() {
        for (value in listOf("", " ", "not a URL", "http://sync.example/root")) {
            assertTrue(value, policy(value).origins.isEmpty())
        }
        val missing = JsClipboardSyncEndpointPolicy(meta(endpoint()), mapOf("enabled" to "true"))
        assertTrue(missing.origins.isEmpty())
    }

    @Test
    fun anUnsafeEndpointDoesNotWidenOrRemoveAnotherValidOrigin() {
        val policy = JsClipboardSyncEndpointPolicy(meta(endpoint(), endpoint("unsafe")), mapOf(
            "enabled" to "true", "endpoint" to URL, "unsafe" to "https://user@other.example/root",
        ))
        assertEquals(setOf("sync.example"), policy.hosts)
        assertDenied(policy, "https://other.example/root")
    }

    @Test
    fun scopeTracksSchemeCanonicalHostAndEffectivePort() {
        val policy = policy("HTTPS://SYNC.EXAMPLE:8443/root")
        assertEquals(setOf(JsClipboardSyncEndpointPolicy.Origin("https", "sync.example", 8443)), policy.origins)
        assertEquals(8443, policy.checkUrl("https://sync.example:8443/child").port)
        assertDenied(policy, "https://sync.example/child")
        assertDenied(policy, "https://sync.example:8444/child")
        assertDenied(policy, "wss://sync.example:8443/child")
    }

    @Test
    fun explicitAndImplicitDefaultPortsHaveTheSameOrigin() {
        val implicit = policy()
        assertTrue(implicit.allowsUrl("https://sync.example:443/other"))
        assertTrue(implicit.allowsUrl("https://sync.example:00443/other"))
        val explicit = policy("https://sync.example:443/root")
        assertTrue(explicit.allowsUrl("https://sync.example/other"))
    }

    @Test
    fun aWebSocketDeclarationDoesNotEnableHttpsOrOtherPorts() {
        val policy = policy("WSS://SOCKET.EXAMPLE:9443/root")
        val parsed = policy.checkWebSocketUrl("wss://socket.example:9443/live?channel=1")
        assertEquals(parsed, policy.checkWebSocketTransportUrl(parsed.toString()))
        assertTrue(runCatching { policy.checkWebSocketUrl(parsed.toString()) }.isFailure)
        assertTrue(runCatching { policy.checkWebSocketTransportUrl("https://other.example:9443/") }.isFailure)
        assertEquals("socket.example", parsed.host)
        assertEquals("https", parsed.scheme)
        assertEquals(9443, parsed.port)
        assertEquals(setOf(JsClipboardSyncEndpointPolicy.Origin("wss", "socket.example", 9443)), policy.origins)
        assertDenied(policy, "https://socket.example:9443/root")
        assertDenied(policy, "wss://socket.example/root")
        assertTrue(runCatching { policy.checkUrl("wss://socket.example:9443/root") }.isFailure)
    }

    @Test
    fun defaultWebSocketPortIs443AndHttpApiStillRejectsWss() {
        val socketPolicy = policy("wss://sync.example/root")
        assertEquals(443, socketPolicy.checkWebSocketUrl("wss://sync.example:443/live").port)
        assertTrue(runCatching { socketPolicy.checkUrl("wss://sync.example/root") }.isFailure)
        assertTrue(runCatching { policy().checkWebSocketUrl(URL) }.isFailure)
    }

    @Test
    fun bothSchemesMustBeExplicitlyConfiguredEvenForTheSameHost() {
        val policy = JsClipboardSyncEndpointPolicy(meta(endpoint(), endpoint("socket")), mapOf(
            "enabled" to "true", "endpoint" to URL, "socket" to "wss://sync.example/socket",
        ))
        assertEquals(2, policy.origins.size)
        assertEquals(setOf("sync.example"), policy.hosts)
        assertNotNull(policy.checkUrl(URL))
        assertNotNull(policy.checkWebSocketUrl("wss://sync.example/live"))
    }

    @Test
    fun pathsAndQueriesDoNotExpandOrNarrowTheOrigin() {
        val policy = policy()
        val parsed = policy.checkUrl("https://sync.example/other@route?q=%40value&next=https://other.example")
        assertEquals("sync.example", parsed.host)
        assertEquals("/other@route", parsed.encodedPath)
        assertEquals("q=%40value&next=https://other.example", parsed.encodedQuery)
        assertDenied(policy, "https://other.example/base")
    }

    @Test
    fun hostEligibilityIsExactAndIsNotUrlOrPortAuthorization() {
        val policy = policy()
        assertTrue(policy.allows("SYNC.EXAMPLE"))
        for (host in listOf("sub.sync.example", "sync.example.evil.test", "*.sync.example",
            "sync.example:443", "https://sync.example", " sync.example", "sync.example ", "sync.example.")) {
            assertFalse(host, policy.allows(host))
        }
        assertDenied(policy, "https://sub.sync.example/root")
        assertDenied(policy, "https://sync.example.evil.test/root")
    }

    @Test
    fun bareHostComparisonDoesNotApplyUnicodeCaseFolding() {
        assertFalse(policy().allows("ſync.example"))
        val ascii = policy("https://sink.example/root")
        assertFalse(ascii.allows("sınk.example"))
        assertTrue(ascii.allows("SINK.EXAMPLE"))
        assertFalse(policy("https://key.example/root").allows("Key.example"))
    }

    @Test
    fun aTrailingDotIsNotSilentlyFoldedIntoAnotherConfiguredOrigin() {
        val dotted = policy("https://sync.example./root")
        assertEquals(setOf("sync.example."), dotted.hosts)
        assertTrue(dotted.allowsUrl("https://sync.example./other"))
        assertDenied(dotted, URL)
        assertDenied(policy(), "https://sync.example./root")
    }

    @Test
    fun userinfoCannotContributeOrMatchAnOrigin() {
        assertInvalidEndpoints(listOf(
            "https://user@sync.example/root", "https://user:password@sync.example/root",
            "https://@sync.example/root", "https://sync.example@evil.example/root",
            "https://user@evil.example@sync.example/root", "wss://user@sync.example/root",
        ))
    }

    @Test
    fun encodedAuthorityAndBackslashRepairAreRejected() {
        assertInvalidEndpoints(listOf(
            "https://%73ync.example/root", "https://sync.example%2eevil.example/root",
            "https://sync.example%40evil.example/root", "https://sync.example%3A443/root",
            "https://sync.example\\@evil.example/root", "https://sync.example/route\\other",
            "https:\\sync.example/root", "https://[fe80::1%25scope]/root",
        ))
    }

    @Test
    fun whitespaceAndControlCharactersAreNeverRepaired() {
        assertInvalidEndpoints(listOf(
            " " + URL, URL + " ", "https://sync.example/root\n",
            "https://sync.example/ro\tut", "https://sync.example/ro\rut",
            "https://sync.example/" + 0.toChar(), "https://sync.example/" + 127.toChar(),
            "https://sync.example/" + 160.toChar(),
        ))
    }

    @Test
    fun malformedAndNonAbsoluteUrlsAreRejected() {
        assertInvalidEndpoints(listOf(
            "https:///sync.example/root", "https:////sync.example/root", "https:sync.example/root",
            "//sync.example/root", "/root", "sync.example/root", "https://",
            "https://sync.example/%", "https://sync.example/%GG", "https://sync.example/?q=%",
            "https://[2001:db8::1/root", "https://2001:db8::1/root",
            "https://sync.example[root", "https://sync_example/root",
        ))
    }

    @Test
    fun invalidOrEmptyPortsAreRejected() {
        assertInvalidEndpoints(listOf("", "0", "65536", "-1", "+443", "abc", "443:8443")
            .map { "https://sync.example:" + it + "/root" })
    }

    @Test
    fun fragmentsAreNotAcceptedAsPartOfAConfiguredOrCandidateEndpoint() {
        assertInvalidEndpoints(listOf(URL + "#fragment", URL + "#", URL + "#@other.example"))
    }

    @Test
    fun onlyHttpsAndWssAreSecureEndpointSchemes() {
        assertInvalidEndpoints(listOf("http", "ws", "ftp", "file", "javascript", "https+unix")
            .map { it + "://sync.example/root" })
    }

    @Test
    fun asciiIdnLabelsAreExplicitAndUnicodePathsAreAllowed() {
        val punycodePolicy = policy("https://xn--bcher-kva.example/root")
        assertTrue(punycodePolicy.allowsUrl("https://xn--bcher-kva.example/路径"))
        assertDenied(punycodePolicy, "https://bücher.example/root")
        assertTrue(policy("https://bücher.example/root").origins.isEmpty())
    }

    @Test
    fun literalAddressSyntaxUsesCanonicalOriginsWithoutAddressClassification() {
        val ipv4 = policy("https://192.0.2.1:8443/root")
        assertTrue(ipv4.allowsUrl("https://192.0.2.1:8443/other"))
        assertDenied(ipv4, "https://192.0.2.2:8443/other")
        val ipv6 = policy("https://[2001:db8::1]:8443/root")
        assertEquals(setOf("2001:db8::1"), ipv6.hosts)
        assertTrue(ipv6.allowsUrl("https://[2001:0db8:0:0:0:0:0:1]:8443/other"))
        assertTrue(ipv6.allows("2001:db8::1"))
        assertFalse(ipv6.allows("[2001:db8::1]"))
        assertDenied(ipv6, "https://[2001:db8::2]:8443/root")
    }

    @Test
    fun duplicateOriginsAreDeduplicatedWithoutSharingPorts() {
        val policy = JsClipboardSyncEndpointPolicy(meta(endpoint(), endpoint("second")), mapOf(
            "enabled" to "true", "endpoint" to URL, "second" to "https://SYNC.EXAMPLE:443/other",
        ))
        assertEquals(1, policy.origins.size)
        assertDenied(policy, "https://sync.example:8443/root")
    }

    @Test
    fun oversizedUrlsAreRejectedBeforeParsing() {
        val prefix = "https://sync.example/"
        val maximum = prefix + "x".repeat(8192 - prefix.length)
        assertTrue(policy(maximum).allowsUrl(maximum))
        assertInvalidEndpoints(listOf(maximum + "x"))
    }

    @Test
    fun malformedConditionShapesDenyTheWholeDeclaration() {
        val malformed = listOf(
            JsonObject(emptyMap()), JsonObject(mapOf("key" to JsonPrimitive("enabled"))),
            JsonObject(mapOf("key" to JsonPrimitive(true), "value" to JsonPrimitive("true"))),
            JsonObject(mapOf("key" to JsonPrimitive("enabled"), "value" to JsonPrimitive(true))),
            JsonObject(mapOf("key" to JsonPrimitive("enabled"), "value" to JsonNull)),
            JsonObject(leaf() + ("extra" to JsonPrimitive("ignored"))),
            JsonObject(leaf() + ("all" to JsonArray(listOf(leaf())))),
            JsonObject(mapOf("all" to JsonArray(emptyList()))),
            JsonObject(mapOf("any" to JsonArray(emptyList()))),
            JsonObject(mapOf("all" to JsonPrimitive(true))),
            JsonObject(mapOf("any" to JsonArray(listOf(JsonPrimitive(true))))),
            JsonObject(mapOf("any" to JsonArray(listOf(JsonNull)))),
            JsonObject(mapOf("not" to leaf())),
        )
        for (active in malformed) {
            val declaration = meta(endpoint(), endpoint("other", active))
            val values = mapOf("enabled" to "true", "endpoint" to URL, "other" to "https://other.example/root")
            assertTrue(active.toString(), JsClipboardSyncEndpointPolicy(declaration, values).origins.isEmpty())
        }
    }

    @Test
    fun invalidBranchesCannotHideBehindSuccessfulAnyOrFailedAll() {
        val malformed = JsonObject(emptyMap())
        for (active in listOf(any(leaf(), malformed), all(leaf(value = "false"), malformed))) {
            val declaration = meta(endpoint(), endpoint("other", active))
            val values = mapOf("enabled" to "true", "endpoint" to URL)
            assertTrue(JsClipboardSyncEndpointPolicy(declaration, values).origins.isEmpty())
        }
    }

    @Test
    fun conditionDepthEightIsAcceptedAndNineIsRejected() {
        var active = leaf()
        repeat(8) { active = all(active) }
        assertTrue(policy(active = active).allowsUrl(URL))
        assertTrue(policy(active = all(active)).origins.isEmpty())
    }

    @Test
    fun manuallyConstructedVeryDeepTreesFailBeforeRecursingTooFar() {
        var active = leaf()
        repeat(10_000) { active = all(active) }
        assertTrue(policy(active = active).origins.isEmpty())
    }

    @Test
    fun conditionNodeLimitCountsBothGroupsEvenAfterAnAnyMatch() {
        fun groups(anyCount: Int) = JsonObject(mapOf(
            "all" to JsonArray(List(64) { leaf() }),
            "any" to JsonArray(List(anyCount) { leaf() }),
        ))
        assertTrue(policy(active = groups(63)).allowsUrl(URL)) // root + 64 + 63 = 128
        assertTrue(policy(active = groups(64)).origins.isEmpty())
    }

    @Test
    fun eachConditionGroupIsLimitedTo64Children() {
        assertTrue(policy(active = JsonObject(mapOf("all" to JsonArray(List(64) { leaf() })))).allowsUrl(URL))
        assertTrue(policy(active = JsonObject(mapOf("all" to JsonArray(List(65) { leaf() })))).origins.isEmpty())
        assertTrue(policy(active = JsonObject(mapOf("any" to JsonArray(List(65) { leaf() })))).origins.isEmpty())
    }

    @Test
    fun conditionStringValueLimitMatchesMetadata() {
        val maximum = "v".repeat(512)
        assertTrue(policy(active = leaf(value = maximum), extra = mapOf("enabled" to maximum)).allowsUrl(URL))
        val oversized = maximum + "v"
        assertTrue(policy(active = leaf(value = oversized), extra = mapOf("enabled" to oversized)).origins.isEmpty())
    }

    @Test
    fun endpointCountIsBoundedAt128() {
        val endpoints = (0..128).map { endpoint("endpoint" + it) }
        val values = endpoints.associate { it.key to URL } + ("enabled" to "true")
        assertTrue(JsClipboardSyncEndpointPolicy(meta(*endpoints.take(128).toTypedArray()), values).allowsUrl(URL))
        assertTrue(JsClipboardSyncEndpointPolicy(meta(*endpoints.toTypedArray()), values).origins.isEmpty())
    }

    @Test
    fun duplicateOrInvalidEndpointKeysDenyTheWholeDeclaration() {
        val duplicate = meta(endpoint(), endpoint())
        assertTrue(JsClipboardSyncEndpointPolicy(duplicate, mapOf("enabled" to "true", "endpoint" to URL)).origins.isEmpty())
        for (key in listOf("", " invalid", "endpoint/path", "_endpoint", "x".repeat(65))) {
            val declaration = meta(endpoint(), endpoint(key))
            val values = mapOf("enabled" to "true", "endpoint" to URL, key to URL)
            assertTrue(key, JsClipboardSyncEndpointPolicy(declaration, values).origins.isEmpty())
        }
    }

    @Test
    fun snapshotsDoNotRetainMutableSettingsAndNewSnapshotsDropOldEndpoints() {
        val values = mutableMapOf("enabled" to "true", "endpoint" to URL)
        val declaration = meta(endpoint())
        val old = JsClipboardSyncEndpointPolicy(declaration, values)
        values["endpoint"] = "https://new.example/root"
        val updated = JsClipboardSyncEndpointPolicy(declaration, values)
        assertTrue(old.allowsUrl(URL))
        assertDenied(updated, URL)
        assertTrue(updated.allowsUrl("https://new.example/root"))
        values["enabled"] = "false"
        assertTrue(JsClipboardSyncEndpointPolicy(declaration, values).origins.isEmpty())
    }

    @Test
    fun callersCannotWidenInternalEligibilityByEditingReturnedSets() {
        val policy = JsClipboardSyncEndpointPolicy(meta(endpoint(), endpoint("second")), mapOf(
            "enabled" to "true", "endpoint" to URL, "second" to "https://second.example/root",
        ))
        runCatching {
            (policy.origins as MutableSet<JsClipboardSyncEndpointPolicy.Origin>)
                .add(JsClipboardSyncEndpointPolicy.Origin("https", "evil.example", 443))
        }
        runCatching { (policy.hosts as MutableSet<String>).add("evil.example") }
        assertFalse(policy.allows("evil.example"))
        assertDenied(policy, "https://evil.example/root")
    }

    private fun policy(
        url: String = URL, active: JsonObject = leaf(), extra: Map<String, String> = emptyMap(),
    ): JsClipboardSyncEndpointPolicy = JsClipboardSyncEndpointPolicy(
        meta(endpoint(active = active)), mapOf("enabled" to "true", "endpoint" to url) + extra,
    )

    private fun meta(vararg endpoints: JsClipboardSyncEndpointSetting) = JsClipboardSyncMeta(
        "default", "Sync", setOf("network.request"), endpoints.toList(), setOf("onStart", "onStop"),
    )

    private fun endpoint(key: String = "endpoint", active: JsonObject = leaf()) =
        JsClipboardSyncEndpointSetting(key, active)

    private fun leaf(key: String = "enabled", value: String = "true") = buildJsonObject {
        put("key", key)
        put("value", value)
    }

    private fun all(vararg children: JsonObject) = JsonObject(mapOf("all" to JsonArray(children.toList())))
    private fun any(vararg children: JsonObject) = JsonObject(mapOf("any" to JsonArray(children.toList())))

    private fun assertInvalidEndpoints(urls: List<String>) {
        for (url in urls) {
            assertDenied(policy(), url)
            val configured = policy(url)
            assertTrue(url, configured.origins.isEmpty())
            assertDenied(configured, URL)
        }
    }

    private fun assertDenied(policy: JsClipboardSyncEndpointPolicy, url: String) {
        assertFalse(url, policy.allowsUrl(url))
        assertTrue(url, runCatching { policy.checkUrl(url) }.isFailure)
        assertTrue(url, runCatching { policy.checkWebSocketUrl(url) }.isFailure)
    }

    companion object {
        private const val URL = "https://sync.example/base"
    }
}
