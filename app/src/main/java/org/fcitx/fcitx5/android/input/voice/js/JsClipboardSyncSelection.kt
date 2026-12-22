/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.utils.appContext

/** Explicit source-bound selection. Catalog enumeration never evaluates a plugin. */
internal object JsClipboardSyncSelection {
    private const val PREFS = "js_clipboard_sync_selection"
    private const val KEY = "selection"
    private const val PAUSED = "paused"
    private val KEYS = setOf("pluginId", "registrationId", "sourceSha256")

    class Candidate(
        val identity: JsClipboardSyncPermissions.Identity,
        val label: String,
        val declaration: JsClipboardSyncPermissions.Declaration,
    ) {
        init { require(identity == declaration.identity) }
        val id: String get() = JsClipboardSyncProviders.idOf(identity.pluginId, identity.registrationId)
    }

    /** The callback stays inside the source owner gate until a selection/grant commit completes. */
    interface Catalog {
        fun <T> withCurrent(action: (List<Candidate>) -> T): T
    }

    val current = Store(
        preferences = { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) },
        isDirectBootMode = ::directBoot,
        catalog = object : Catalog {
            override fun <T> withCurrent(action: (List<Candidate>) -> T): T {
                if (directBoot()) return action(emptyList())
                // Providers takes its own lock before the import-store lock. Never invert that order.
                val entries = JsClipboardSyncProviders.all()
                return synchronized(JsVoicePluginStore) {
                    action(if (directBoot()) emptyList() else entries.mapNotNull(::candidate))
                }
            }
        },
        permissions = JsClipboardSyncPermissions.current,
    )

    class Store(
        private val preferences: () -> SharedPreferences,
        private val isDirectBootMode: () -> Boolean,
        private val catalog: Catalog,
        private val permissions: JsClipboardSyncPermissions.Store,
    ) {
        private val lock = Any()
        private var clearOnUnlock = false
        private var denied = false

        fun available(): List<Candidate> = transaction(emptyList()) { candidates, _ -> candidates.toList() }

        /** Cheap gate for frequent callbacks. The owner still resolves and verifies the full source. */
        fun activeIdentity(): JsClipboardSyncPermissions.Identity? = synchronized(lock) {
            if (!unlocked() || denied || clearOnUnlock) return@synchronized null
            runCatching {
                val prefs = preferences()
                if (prefs.getBoolean(PAUSED, false)) null else prefs.getString(KEY, null)?.let(::decode)
            }.getOrNull()
        }

        fun setPaused(paused: Boolean): Boolean = synchronized(lock) {
            if (!unlocked() || denied || clearOnUnlock) return@synchronized false
            runCatching {
                val prefs = preferences()
                val identity = prefs.getString(KEY, null)?.let(::decode) ?: return@synchronized false
                if (paused) JsClipboardSyncSourceLifetime.invalidatePlugin(identity.pluginId)
                prefs.edit().putBoolean(PAUSED, paused).commit()
            }.getOrDefault(false)
        }

        /** Missing, disabled, duplicate, removed and replaced selections never fall back. */
        fun selected(enabled: Boolean = true): Candidate? = transaction(null) { candidates, prefs ->
            if (!enabled || denied) { clear(prefs); return@transaction null }
            val raw = runCatching { prefs.getString(KEY, null) }.getOrNull() ?: return@transaction null
            val identity = decode(raw)
            val selected = candidates.singleOrNull { it.identity == identity }
            if (selected == null) clear(prefs)
            selected
        }

        /** A UI click supplies the entire identity observed in the picker, not just a display ID. */
        fun select(identity: JsClipboardSyncPermissions.Identity?): Boolean = transaction(false) { candidates, prefs ->
            val previous = runCatching { prefs.getString(KEY, null)?.let(::decode) }.getOrNull()
            permissions.invalidate()
            if (identity == null) return@transaction clear(prefs)
            if (candidates.singleOrNull { it.identity == identity } == null) return@transaction false
            if (previous != null && previous != identity) {
                JsClipboardSyncSourceLifetime.invalidatePlugin(previous.pluginId)
            }
            val saved = runCatching {
                prefs.edit().putString(KEY, encode(identity)).remove(PAUSED).commit()
            }.getOrDefault(false)
            denied = !saved
            saved
        }

        fun snapshot(identity: JsClipboardSyncPermissions.Identity): Candidate? = transaction(null) { candidates, _ ->
            candidates.singleOrNull { it.identity == identity }
        }

        fun grants(identity: JsClipboardSyncPermissions.Identity): JsClipboardSyncPermissions.Grants? =
            transaction(null) { candidates, _ ->
                candidates.singleOrNull { it.identity == identity }?.let { permissions.approved(it.declaration) }
            }

        fun beginApproval(
            identity: JsClipboardSyncPermissions.Identity,
            requestedPermissions: Set<String> = emptySet(),
            hosts: Set<String> = emptySet(),
        ): JsClipboardSyncPermissions.ApprovalTicket? = transaction(null) { candidates, _ ->
            val fresh = candidates.singleOrNull { it.identity == identity } ?: return@transaction null
            permissions.beginApproval(fresh.declaration, requestedPermissions, hosts)
        }

        /** Resolve verified metadata, declaration and active endpoints again under the source gate. */
        fun approve(ticket: JsClipboardSyncPermissions.ApprovalTicket): Boolean {
            val accepted = transaction(false) { candidates, _ ->
                val fresh = candidates.singleOrNull { it.identity == ticket.identity } ?: return@transaction false
                permissions.approve(ticket, fresh.declaration)
            }
            permissions.cancelApproval(ticket)
            return accepted
        }

        fun cancelApproval(ticket: JsClipboardSyncPermissions.ApprovalTicket) = permissions.cancelApproval(ticket)

        fun revokeCapability(identity: JsClipboardSyncPermissions.Identity, permission: String): Boolean {
            val revoked = transaction(false) { candidates, _ ->
                val fresh = candidates.singleOrNull { it.identity == identity } ?: return@transaction false
                if (permission !in fresh.declaration.permissions) return@transaction false
                permissions.revokeCapability(fresh.declaration, permission)
            }
            if (revoked) JsClipboardSyncSourceLifetime.invalidatePlugin(identity.pluginId)
            return revoked
        }

        fun revokeHost(identity: JsClipboardSyncPermissions.Identity, host: String): Boolean {
            val revoked = transaction(false) { candidates, _ ->
                val fresh = candidates.singleOrNull { it.identity == identity } ?: return@transaction false
                if (host !in fresh.declaration.hosts) return@transaction false
                permissions.revokeHost(fresh.declaration, host)
            }
            if (revoked) JsClipboardSyncSourceLifetime.invalidatePlugin(identity.pluginId)
            return revoked
        }

        /** Source/settings owners call before publishing a replacement or retiring authorization. */
        fun invalidate(pluginId: String? = null): Boolean = synchronized(lock) {
            permissions.invalidate(pluginId)
            if (!unlocked()) {
                clearOnUnlock = true
                return@synchronized false
            }
            val prefs = runCatching(preferences).getOrNull() ?: run {
                denied = true
                return@synchronized false
            }
            val identity = runCatching { prefs.getString(KEY, null)?.let(::decode) }.getOrNull()
            if (pluginId == null || identity?.pluginId == pluginId) clear(prefs) else true
        }

        private fun <T> transaction(fallback: T, action: (List<Candidate>, SharedPreferences) -> T): T {
            if (!unlocked()) {
                synchronized(lock) { clearOnUnlock = true }
                permissions.invalidate()
                return fallback
            }
            return runCatching {
                catalog.withCurrent { raw ->
                    synchronized(lock) {
                        if (!unlocked()) { clearOnUnlock = true; return@synchronized fallback }
                        val prefs = runCatching(preferences).getOrNull() ?: return@synchronized fallback
                        if (clearOnUnlock) {
                            if (!clear(prefs)) return@synchronized fallback
                            clearOnUnlock = false
                        }
                        // Do not let a catalog regression turn ambiguity into an arbitrary choice.
                        val unique = raw.groupBy(Candidate::id).values.mapNotNull { it.singleOrNull() }
                        action(unique, prefs)
                    }
                }
            }.getOrElse { fallback }
        }

        private fun clear(prefs: SharedPreferences): Boolean {
            val identity = runCatching { prefs.getString(KEY, null)?.let(::decode) }.getOrNull()
            if (identity != null) JsClipboardSyncSourceLifetime.invalidatePlugin(identity.pluginId)
            permissions.invalidate()
            val saved = runCatching { prefs.edit().remove(KEY).remove(PAUSED).commit() }.getOrDefault(false)
            denied = !saved
            return saved
        }

        private fun unlocked() = runCatching { !isDirectBootMode() }.getOrDefault(false)
    }

    /** Called under the import-store lock; no provider lookup or JavaScript execution here. */
    private fun candidate(entry: JsClipboardSyncProviders.Entry): Candidate? = runCatching {
        if (directBoot()) return null
        val spec = entry.spec
        val record = when (val source = spec.source) {
            is JsVoiceProviders.Source.Imported -> {
                val rawId = spec.id.removePrefix(JsVoicePluginMeta.PROVIDER_ID_PREFIX)
                val record = JsVoicePluginStore.recordOf(rawId)
                if (record == null || record.meta.providerId != spec.id ||
                    record.meta.clipboardSync.singleOrNull { it.id == entry.registrationId } != entry.registration ||
                    record.meta.clipboardSyncSettings != entry.declaredSettings ||
                    JsVoicePluginStore.scriptFile(rawId).canonicalFile != source.file.canonicalFile ||
                    !source.file.isFile || source.file.length() > JsVoicePluginMeta.MAX_SCRIPT_BYTES
                ) return null
                // save() computes this digest from bytes before publishing the content-addressed file.
                // Legacy imports without a verified digest must be reimported, never guessed here.
                record
            }
            is JsVoiceProviders.Source.Asset -> {
                // Bundled scripts currently have no import-time sync declaration or host-owned digest.
                // Do not invent an asset sidecar convention or read script source from this catalog.
                return null
            }
        }
        val identity = JsClipboardSyncPermissions.Identity(spec.id, entry.registrationId, record.scriptDigest ?: return null)
        val stored = JsVoiceSettingsStore.values(spec.id).filterKeys { it in entry.declaredSettings }
        val settings = record.meta.clipboardSyncDefaults?.let {
            JsVoiceFields.currentValues(JsVoiceFields.parseArray(it), stored)
        } ?: stored
        val hosts = if ("network.request" in entry.registration.permissions) {
            JsClipboardSyncEndpointPolicy(entry.registration, settings).hosts
        } else emptySet()
        Candidate(identity, "${spec.label} — ${entry.registration.label}",
            JsClipboardSyncPermissions.Declaration(identity, entry.registration.permissions, hosts))
    }.getOrNull()

    private fun encode(identity: JsClipboardSyncPermissions.Identity): String = buildJsonObject {
        put("pluginId", identity.pluginId)
        put("registrationId", identity.registrationId)
        put("sourceSha256", identity.sourceSha256)
    }.toString()

    private fun decode(raw: String): JsClipboardSyncPermissions.Identity? = runCatching {
        if (raw.length > 1024) return null
        val obj = Json.parseToJsonElement(raw) as? JsonObject ?: return null
        if (obj.keys != KEYS) return null
        fun text(key: String) = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val identity = JsClipboardSyncPermissions.Identity(
            text("pluginId") ?: return null, text("registrationId") ?: return null,
            text("sourceSha256") ?: return null,
        )
        identity.takeIf { encode(it) == raw }
    }.getOrNull()

    private fun directBoot() = runCatching { FcitxApplication.getInstance().isDirectBootMode }.getOrDefault(true)
}
