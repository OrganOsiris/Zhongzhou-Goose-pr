/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import org.fcitx.fcitx5.android.FcitxApplication

/**
 * Metadata-only clipboard-sync directory. It neither reads script bodies nor creates a JS runtime.
 *
 * Resolve the saved [Entry.id] again before starting work: entries describe the current source,
 * not a grant to keep using an old source. There is deliberately no second cache to invalidate;
 * [JsVoiceProviders.reload] already replaces the authoritative Spec snapshot after source changes.
 */
internal object JsClipboardSyncProviders {
    internal data class Entry(
        val spec: JsVoiceProviders.Spec,
        val registration: JsClipboardSyncMeta,
    ) {
        /** Stable across label/version/source changes, but never across plugin identities. */
        val id: String get() = JsClipboardSyncProviders.idOf(spec.id, registration.id)
        val pluginId: String get() = spec.id
        val registrationId: String get() = registration.id
        val declaredSettings: Set<String> get() = spec.clipboardSyncSettings
    }

    fun all(): List<Entry> = all(JsVoiceProviders::all, isDirectBootMode())

    /** No implicit default: disabled, missing, malformed and ambiguous selections fail closed. */
    fun resolve(providerId: String, enabled: Boolean = true): Entry? {
        if (!enabled || !isValidProviderId(providerId)) return null
        return resolve(providerId, enabled = true, directBoot = isDirectBootMode(), specs = JsVoiceProviders::all)
    }

    /** Both components are validated IDs and cannot contain a slash (same encoding as JS Apps). */
    fun idOf(pluginId: String, registrationId: String): String {
        require(isValidPluginId(pluginId)) { "Invalid clipboard sync plugin ID" }
        require(JsVoicePluginMeta.isValidId(registrationId)) { "Invalid clipboard sync registration ID" }
        return "$pluginId/$registrationId"
    }

    /** The supplier makes the pre-storage Direct Boot boundary explicit and testable. */
    internal fun all(
        specs: () -> List<JsVoiceProviders.Spec>,
        directBoot: Boolean,
    ): List<Entry> {
        if (directBoot) return emptyList()
        return specs().groupBy(JsVoiceProviders.Spec::id).values.flatMap { sources ->
            // Never choose an arbitrary source when a plugin identity appears more than once.
            val spec = sources.singleOrNull() ?: return@flatMap emptyList()
            if (!isValidPluginId(spec.id)) return@flatMap emptyList()
            spec.clipboardSync.groupBy(JsClipboardSyncMeta::id).values.mapNotNull { registrations ->
                val registration = registrations.singleOrNull() ?: return@mapNotNull null
                if (!JsVoicePluginMeta.isValidId(registration.id)) return@mapNotNull null
                Entry(spec, registration)
            }
        }
    }

    internal fun resolve(
        providerId: String,
        enabled: Boolean,
        directBoot: Boolean,
        specs: () -> List<JsVoiceProviders.Spec>,
    ): Entry? {
        if (!enabled || directBoot || !isValidProviderId(providerId)) return null
        return all(specs, directBoot = false).singleOrNull { it.id == providerId }
    }

    private fun isValidPluginId(pluginId: String): Boolean =
        pluginId.startsWith(JsVoicePluginMeta.PROVIDER_ID_PREFIX) &&
            JsVoicePluginMeta.isValidId(pluginId.removePrefix(JsVoicePluginMeta.PROVIDER_ID_PREFIX))

    private fun isValidProviderId(providerId: String): Boolean {
        val parts = providerId.split('/')
        return parts.size == 2 && isValidPluginId(parts[0]) && JsVoicePluginMeta.isValidId(parts[1])
    }

    // Unknown application state is not permission to access credential-protected plugin metadata.
    private fun isDirectBootMode(): Boolean =
        runCatching { FcitxApplication.getInstance().isDirectBootMode }.getOrDefault(true)
}
