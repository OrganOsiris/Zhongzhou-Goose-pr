/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class JsClipboardSyncOwnerTest {
    private val script = "clipboard-sync-test-source"
    private val identity = JsClipboardSyncPermissions.Identity(
        pluginId = "js:test",
        registrationId = "sync",
        sourceSha256 = sha256(script),
    )
    private val declaration = JsClipboardSyncPermissions.Declaration(
        identity = identity,
        permissions = emptySet(),
    )
    private val candidate = JsClipboardSyncSelection.Candidate(
        identity = identity,
        label = "Test sync",
        declaration = declaration,
    )
    private val registration = JsClipboardSyncMeta(
        id = "sync",
        label = "Test sync",
        permissions = emptySet(),
        endpointSettings = emptyList(),
        callbacks = setOf("onStart", "onLocalEntry", "onTick", "onRemoteDeleted", "onStop"),
    )
    private val spec = JsVoiceProviders.Spec(
        id = "js:test",
        label = "Test",
        version = "1",
        hosts = emptySet(),
        sampleRate = 16_000,
        source = JsVoiceProviders.Source.Imported(File("test.js")),
        builtIn = false,
        originName = "test.js",
        clipboardSync = listOf(registration),
    )
    private val entry = JsClipboardSyncProviders.Entry(spec, registration)

    @Test
    fun directBootIsRejectedBeforeSelection() {
        val owner = owner(directBoot = true)
        val result = owner.resolveSelected() as JsClipboardSyncOwner.SelectionResult.Rejected
        assertEquals(JsClipboardSyncOwner.RejectReason.DIRECT_BOOT, result.reason)
    }

    @Test
    fun disabledOwnerIsRejectedBeforeProviderLookup() {
        val owner = owner(enabled = false)
        val result = owner.resolveSelected() as JsClipboardSyncOwner.SelectionResult.Rejected
        assertEquals(JsClipboardSyncOwner.RejectReason.DISABLED, result.reason)
    }

    @Test
    fun missingAndAmbiguousProvidersAreRejected() {
        val missing = owner(matchCount = 0).resolveSelected() as JsClipboardSyncOwner.SelectionResult.Rejected
        val ambiguous = owner(matchCount = 2).resolveSelected() as JsClipboardSyncOwner.SelectionResult.Rejected
        assertEquals(JsClipboardSyncOwner.RejectReason.PROVIDER_MISSING_OR_AMBIGUOUS, missing.reason)
        assertEquals(JsClipboardSyncOwner.RejectReason.PROVIDER_MISSING_OR_AMBIGUOUS, ambiguous.reason)
    }

    @Test
    fun sourceDigestMustMatchPersistedIdentity() {
        val owner = owner(readScript = { "changed-source" })
        val result = owner.resolveSelected() as JsClipboardSyncOwner.SelectionResult.Rejected
        assertEquals(JsClipboardSyncOwner.RejectReason.SOURCE_DIGEST_MISMATCH, result.reason)
    }

    @Test
    fun acceptedSelectionCarriesExactSourceAndDeclaration() {
        val owner = owner()
        val result = owner.resolveSelected() as JsClipboardSyncOwner.SelectionResult.Accepted
        assertEquals(identity, result.binding.identity)
        assertEquals(entry.id, result.binding.providerId)
        assertEquals(script, result.binding.source)
        assertEquals(registration, result.binding.provider.registration)
        assertTrue(result.binding.candidate.declaration === declaration)
    }

    private fun owner(
        enabled: Boolean = true,
        directBoot: Boolean = false,
        matchCount: Int = 1,
        readScript: (JsVoiceProviders.Spec) -> String = { script },
    ): JsClipboardSyncOwner {
        val selection = object : JsClipboardSyncOwner.SelectionSource {
            override fun selected(enabled: Boolean) = candidate
            override fun snapshot(identity: JsClipboardSyncPermissions.Identity) =
                candidate.takeIf { it.identity == identity }
        }
        val providers = object : JsClipboardSyncOwner.ProviderSource {
            override fun resolve(providerId: String, enabled: Boolean) = entry.takeIf { it.id == providerId && matchCount == 1 }
            override fun matchCount(providerId: String) = matchCount
        }
        return JsClipboardSyncOwner(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            enabled = { enabled },
            directBoot = { directBoot },
            selection = selection,
            providers = providers,
            readScript = readScript,
        )
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}