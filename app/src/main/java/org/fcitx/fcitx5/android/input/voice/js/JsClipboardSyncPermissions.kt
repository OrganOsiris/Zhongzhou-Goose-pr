/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.content.Context
import android.content.SharedPreferences
import java.util.Collections
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.utils.appContext

/** Clipboard-sync consent is separate from App, service and voice-host consent. */
internal object JsClipboardSyncPermissions {
    private const val PREFS = "js_clipboard_sync_permissions"
    private const val SCHEMA = 1
    private const val MAX_HOSTS = 128
    private const val MAX_RECORD_LENGTH = 64 * 1024
    private const val MAX_PENDING_APPROVALS = 32
    private val SHA256 = Regex("^[a-f0-9]{64}$")
    private val DNS_LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val CAPABILITIES = setOf(
        "clipboard.read", "clipboard.write", "network.request", "network.lan",
        "media.read", "background.task",
    )
    private val RECORD_KEYS = setOf(
        "schema", "pluginId", "registrationId", "sourceSha256",
        "declaredPermissions", "permissions", "hosts",
    )

    // Constructing the store does not open CE preferences, including during Direct Boot.
    val current = Store(
        preferences = { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) },
        isDirectBootMode = { FcitxApplication.getInstance().isDirectBootMode },
    )

    /** sourceSha256 is the owner's verified source-bytes digest, never a script-supplied claim. */
    data class Identity(val pluginId: String, val registrationId: String, val sourceSha256: String) {
        init {
            require(validPluginId(pluginId)) { "Invalid clipboard sync plugin ID" }
            require(JsVoicePluginMeta.isValidId(registrationId)) { "Invalid clipboard sync registration ID" }
            require(SHA256.matches(sourceSha256)) { "Invalid clipboard sync source SHA-256" }
        }
    }

    /**
     * A current-source snapshot, not consent. eligibleHosts must come only from the current active
     * endpoint policy; static voice hosts and arbitrary settings are not eligible sync hosts.
     * The owner must rebuild this snapshot after settings/source changes.
     */
    class Declaration(identity: Identity, permissions: Set<String>, eligibleHosts: Set<String> = emptySet()) {
        val identity = identity
        val permissions: Set<String> = immutable(permissions)
        val hosts: Set<String> = immutable(requireNotNull(normalizeHosts(eligibleHosts)) { "Invalid sync hosts" })

        init {
            require(this.permissions.all(CAPABILITIES::contains)) { "Unsupported sync permission" }
            require(hosts.isEmpty() || "network.request" in this.permissions) { "Sync hosts require network.request" }
        }
    }

    class Grants internal constructor(permissions: Set<String>, hosts: Set<String>) {
        val permissions: Set<String> = immutable(permissions)
        val hosts: Set<String> = immutable(hosts)
    }

    /** Opaque, single-use UI result token. Constructing one outside Store cannot create a grant. */
    class ApprovalTicket internal constructor(
        val identity: Identity,
        permissions: Set<String>,
        hosts: Set<String>,
    ) {
        val permissions: Set<String> = immutable(permissions)
        val hosts: Set<String> = immutable(hosts)
    }

    /**
     * Process-local transaction gate. Use one Store for each preferences file; production uses
     * [current]. There is deliberately no plugin/provider/source callback inside this lock.
     *
     * The source/session owner must guard beginApproval and approve against source replacement,
     * and call invalidate on source/settings/session invalidation, before releasing its own gate.
     * If an outer source lock is needed, always take it BEFORE entering Store; Store never takes
     * that lock or calls back into the owner. Resolve scripts, endpoints and UI outside Store.
     * The two injected suppliers are storage and a boot-state flag only, not plugin callbacks.
     * A false revoke result is NOT a durable-success acknowledgement: its fail-closed tombstone is
     * process-local, so the owner must report/retry storage failures rather than claim persistence.
     */
    class Store(
        private val preferences: () -> SharedPreferences,
        private val isDirectBootMode: () -> Boolean,
    ) {
        private val lock = Any()
        private val pending = mutableMapOf<ApprovalTicket, Declaration>()
        // commit(false) may already have updated SharedPreferences' in-memory map. Do not trust it.
        private val deniedKeys = mutableSetOf<String>()
        private val deniedPlugins = mutableSetOf<String>()
        private var denyAll = false

        fun approved(declaration: Declaration): Grants = synchronized(lock) {
            if (!unlocked()) return@synchronized emptyGrants()
            val prefs = openPreferences() ?: return@synchronized emptyGrants()
            read(prefs, declaration)
        }

        fun isApproved(declaration: Declaration, permission: String): Boolean =
            permission in CAPABILITIES && permission in approved(declaration).permissions

        /** A host consent alone never grants network.request (nor the separate network.lan). */
        fun isHostApproved(declaration: Declaration, host: String): Boolean {
            val canonical = normalizeHost(host) ?: return false
            val grant = approved(declaration)
            return "network.request" in grant.permissions && canonical in grant.hosts
        }

        /** No preferences are read and no consent is granted while a prompt is being prepared. */
        fun beginApproval(
            declaration: Declaration,
            permissions: Set<String> = emptySet(),
            hosts: Set<String> = emptySet(),
        ): ApprovalTicket? = synchronized(lock) {
            if (!unlocked() || pending.size >= MAX_PENDING_APPROVALS) return@synchronized null
            val requested = permissions.toSet()
            val canonicalHosts = normalizeHosts(hosts) ?: return@synchronized null
            if (requested.isEmpty() && canonicalHosts.isEmpty() ||
                !declaration.permissions.containsAll(requested) ||
                !requested.all(CAPABILITIES::contains) || !declaration.hosts.containsAll(canonicalHosts)
            ) return@synchronized null
            val ticket = ApprovalTicket(declaration.identity, requested, canonicalHosts)
            pending[ticket] = declaration
            ticket
        }

        /**
         * Called only after explicit confirmation of ticket.permissions and ticket.hosts. The owner
         * supplies a freshly resolved declaration under its source/settings gate. Ticket validation,
         * consumption, stored-grant validation and commit are atomic with every revoke/invalidate.
         */
        fun approve(ticket: ApprovalTicket, currentDeclaration: Declaration): Boolean = synchronized(lock) {
            val original = pending.remove(ticket) ?: return@synchronized false
            if (!unlocked() || !sameDeclaration(original, currentDeclaration) ||
                denyAll || ticket.identity.pluginId in deniedPlugins
            ) return@synchronized false
            val prefs = openPreferences() ?: return@synchronized false
            val previous = read(prefs, currentDeclaration)
            write(prefs, currentDeclaration, Grants(
                previous.permissions + ticket.permissions, previous.hosts + ticket.hosts,
            ))
        }

        fun cancelApproval(ticket: ApprovalTicket) = synchronized(lock) { pending.remove(ticket); Unit }

        /**
         * Invalidate outstanding prompts without touching CE storage. This does not revoke durable
         * consent: source identity and the outer owner reject old sessions. Use revoke* for consent.
         */
        fun invalidate(pluginId: String? = null) = synchronized(lock) {
            // 配置助手等非插件来源共用设置存储；不是插件 id 时没有任何同步授权要清。
            if (!pluginId.isNullOrBlank() && !validPluginId(pluginId)) return@synchronized
            pending.entries.removeAll { pluginId == null || it.value.identity.pluginId == pluginId }
            Unit
        }

        /** Revoke every source version of this exact plugin/registration, including old prompts. */
        fun revoke(identity: Identity): Boolean = synchronized(lock) {
            invalidateRegistration(identity)
            val registration = registrationKey(identity)
            deniedKeys += registration
            if (!unlocked()) return@synchronized false
            val prefs = openPreferences() ?: return@synchronized false
            val saved = runCatching {
                val editor = prefs.edit()
                prefs.all.keys.filter { it == registration || it.startsWith("$registration/") }.forEach { editor.remove(it) }
                editor.commit()
            }.getOrDefault(false)
            if (saved) deniedKeys.remove(registration)
            saved
        }

        fun revokeCapability(declaration: Declaration, permission: String): Boolean = synchronized(lock) {
            require(permission in CAPABILITIES)
            revokeItems(declaration, setOf(permission), emptySet())
        }

        fun revokeHost(declaration: Declaration, host: String): Boolean = synchronized(lock) {
            val canonical = requireNotNull(normalizeHost(host)) { "Invalid sync host" }
            revokeItems(declaration, emptySet(), setOf(canonical))
        }

        /** A failed/locked revocation remains denied in memory until a successful retry. */
        fun revokePlugin(pluginId: String): Boolean = synchronized(lock) {
            require(validPluginId(pluginId))
            pending.entries.removeAll { it.value.identity.pluginId == pluginId }
            deniedPlugins += pluginId
            if (!unlocked()) return@synchronized false
            val prefs = openPreferences() ?: return@synchronized false
            val saved = runCatching {
                val editor = prefs.edit()
                prefs.all.keys.filter { it.startsWith("$pluginId/") }.forEach { editor.remove(it) }
                editor.commit()
            }.getOrDefault(false)
            if (saved) {
                deniedPlugins.remove(pluginId)
                deniedKeys.removeAll { it.startsWith("$pluginId/") }
            }
            saved
        }

        fun revokeAll(): Boolean = synchronized(lock) {
            pending.clear()
            denyAll = true
            if (!unlocked()) return@synchronized false
            val prefs = openPreferences() ?: return@synchronized false
            val saved = runCatching { prefs.edit().clear().commit() }.getOrDefault(false)
            if (saved) { denyAll = false; deniedKeys.clear(); deniedPlugins.clear() }
            saved
        }

        private fun revokeItems(declaration: Declaration, permissions: Set<String>, hosts: Set<String>): Boolean {
            invalidateRegistration(declaration.identity)
            if (!unlocked()) { deniedKeys += registrationKey(declaration.identity); return false }
            val prefs = openPreferences() ?: run { deniedKeys += registrationKey(declaration.identity); return false }
            val previous = read(prefs, declaration)
            return write(prefs, declaration, Grants(previous.permissions - permissions, previous.hosts - hosts))
        }

        private fun invalidateRegistration(identity: Identity) {
            pending.entries.removeAll { registrationKey(it.value.identity) == registrationKey(identity) }
        }

        private fun unlocked(): Boolean = runCatching { !isDirectBootMode() }.getOrDefault(false)
        private fun openPreferences(): SharedPreferences? = runCatching(preferences).getOrNull()
        private fun denied(identity: Identity): Boolean =
            key(identity) in deniedKeys || registrationKey(identity) in deniedKeys

        private fun read(prefs: SharedPreferences, declaration: Declaration): Grants {
            val identity = declaration.identity
            if (denyAll || identity.pluginId in deniedPlugins || denied(identity)) return emptyGrants()
            return runCatching {
                val raw = prefs.getString(key(identity), null) ?: return@runCatching emptyGrants()
                require(raw.length <= MAX_RECORD_LENGTH)
                val root = Json.parseToJsonElement(raw) as? JsonObject ?: error("Invalid sync grant")
                require(root.keys == RECORD_KEYS)
                val schema = root["schema"] as? JsonPrimitive ?: error("Missing grant schema")
                require(!schema.isString && schema.intOrNull == SCHEMA)
                require(string(root, "pluginId") == identity.pluginId &&
                    string(root, "registrationId") == identity.registrationId &&
                    string(root, "sourceSha256") == identity.sourceSha256)
                val declared = stringSet(root, "declaredPermissions", CAPABILITIES.size)
                require(declared == declaration.permissions && declared.all(CAPABILITIES::contains))
                val permissions = stringSet(root, "permissions", CAPABILITIES.size)
                require(declared.containsAll(permissions))
                val hosts = stringSet(root, "hosts", MAX_HOSTS)
                require(hosts.all { normalizeHost(it) == it })
                require(hosts.isEmpty() || "network.request" in declared)
                // Only this version's canonical records are trusted; duplicate JSON keys and
                // ambiguous/legacy serializations must not be repaired into valid consent.
                require(raw == encode(declaration, Grants(permissions, hosts)))
                Grants(permissions, hosts.intersect(declaration.hosts))
            }.getOrElse { emptyGrants() }
        }

        private fun write(prefs: SharedPreferences, declaration: Declaration, grant: Grants): Boolean {
            val identity = declaration.identity
            val json = encode(declaration, grant)
            val grantKey = key(identity)
            val registration = registrationKey(identity)
            val saved = runCatching { prefs.edit().putString(grantKey, json).commit() }.getOrDefault(false)
            if (saved) {
                deniedKeys.remove(grantKey)
                deniedKeys.remove(registration)
            } else {
                deniedKeys += registration
                invalidateRegistration(identity)
            }
            return saved
        }

        private fun encode(declaration: Declaration, grant: Grants): String = buildJsonObject {
            put("schema", SCHEMA)
            put("pluginId", declaration.identity.pluginId)
            put("registrationId", declaration.identity.registrationId)
            put("sourceSha256", declaration.identity.sourceSha256)
            put("declaredPermissions", array(declaration.permissions))
            put("permissions", array(grant.permissions))
            put("hosts", array(grant.hosts))
        }.toString()
    }

    /** Exact ASCII bare host canonicalization, including IPv6; never resolves DNS or accepts URLs. */
    fun normalizeHost(raw: String): String? {
        if (raw.isEmpty() || raw.length > 253 || raw.any {
                it.code > 0x7f || it.isWhitespace() || it.isISOControl() || it in "/\\@?#%[]"
            }) return null
        val host = raw.lowercase(Locale.ROOT).trimEnd('.')
        if (host.isEmpty() || ':' !in host && host.split('.').any { !DNS_LABEL.matches(it) }) return null
        return runCatching { HttpUrl.Builder().scheme("https").host(host).build().host }.getOrNull()
    }

    private fun normalizeHosts(hosts: Set<String>): Set<String>? {
        if (hosts.size > MAX_HOSTS) return null
        val normalized = linkedSetOf<String>()
        for (host in hosts) normalized += normalizeHost(host) ?: return null
        return normalized
    }

    private fun validPluginId(id: String): Boolean =
        id.startsWith(JsVoicePluginMeta.PROVIDER_ID_PREFIX) &&
            JsVoicePluginMeta.isValidId(id.removePrefix(JsVoicePluginMeta.PROVIDER_ID_PREFIX))

    private fun registrationKey(identity: Identity): String = "${identity.pluginId}/${identity.registrationId}"
    private fun key(identity: Identity): String = "${registrationKey(identity)}/${identity.sourceSha256}"
    private fun emptyGrants(): Grants = Grants(emptySet(), emptySet())
    private fun immutable(values: Set<String>): Set<String> = Collections.unmodifiableSet(LinkedHashSet(values))
    private fun array(values: Set<String>): JsonArray = JsonArray(values.sorted().map(::JsonPrimitive))
    private fun sameDeclaration(first: Declaration, second: Declaration): Boolean =
        first.identity == second.identity && first.permissions == second.permissions && first.hosts == second.hosts

    private fun string(root: JsonObject, key: String): String =
        (root[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Invalid sync grant field")

    private fun stringSet(root: JsonObject, key: String, limit: Int): Set<String> {
        val array = root[key] as? JsonArray ?: error("Invalid sync grant list")
        require(array.size <= limit)
        val values = array.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
            ?: error("Invalid sync grant value") }
        require(values.distinct().size == values.size)
        return values.toSet()
    }
}
