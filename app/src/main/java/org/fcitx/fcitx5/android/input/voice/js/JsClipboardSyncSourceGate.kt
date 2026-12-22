/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Owns the current source generation and its work for each plugin registration. */
internal class JsClipboardSyncSourceGate {
    class Ticket internal constructor(
        val identity: JsClipboardSyncPermissions.Identity,
        internal val generation: Long,
    )

    /** Closing an old handle cannot unregister a newer generation or another resource. */
    inner class Lease internal constructor(
        private val key: RegistrationKey,
        private val generation: Long,
        private val id: Long,
        private val session: Boolean,
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)
        override fun close() {
            if (closed.compareAndSet(false, true)) release(key, generation, id, session)
        }
    }

    internal data class RegistrationKey(val pluginId: String, val registrationId: String)
    private class ActiveSource(
        val identity: JsClipboardSyncPermissions.Identity,
        val generation: Long,
        val jobs: MutableMap<Long, Job> = mutableMapOf(),
        val sessions: MutableMap<Long, SessionActions> = mutableMapOf(),
    )
    private data class SessionActions(val retire: () -> Unit, val close: suspend () -> Unit)
    private data class RetiredWork(val jobs: List<Job>, val sessions: List<SessionActions>)

    /**
     * A generation's suspend cleanup is kept separate from its synchronous retirement.
     *
     * Callers that hold a Store or Selection lock must invoke [close] after releasing it.
     */
    internal class Retirement internal constructor(
        internal val count: Int,
        private val closeActions: List<suspend () -> Unit>,
    ) {
        private val closed = AtomicBoolean(false)

        internal suspend fun close() {
            if (!closed.compareAndSet(false, true)) return
            withContext(NonCancellable) {
                closeActions.forEach { action -> runCatching { action() } }
            }
        }
    }

    private val lock = Any()
    private val active = mutableMapOf<RegistrationKey, ActiveSource>()
    private var nextGeneration = 0L
    private var nextLeaseId = 0L

    /** Replace a registration source and retire every resource from its previous generation. */
    suspend fun replace(identity: JsClipboardSyncPermissions.Identity): Ticket {
        val (ticket, retired) = synchronized(lock) {
            val key = key(identity)
            val old = active[key]?.let(::snapshot)
            val generation = nextGenerationLocked()
            val ticket = Ticket(identity, generation)
            active[key] = ActiveSource(identity, generation)
            ticket to old
        }
        retired?.let { drain(retireSynchronously(it)) }
        return ticket
    }

    /** Atomically marks one current generation stale before cancelling or closing anything. */
    suspend fun invalidate(ticket: Ticket): Boolean {
        val retirement = invalidateSynchronously(ticket) ?: return false
        drain(retirement)
        return true
    }

    /**
     * Marks one generation stale and synchronously retires its non-JS work. The returned
     * retirement only contains suspendable session closes; drain it after releasing owner locks.
     */
    internal fun invalidateSynchronously(ticket: Ticket): Retirement? {
        val retired = synchronized(lock) {
            val key = key(ticket.identity)
            val current = active[key] ?: return null
            if (current.generation != ticket.generation || current.identity != ticket.identity) return null
            active.remove(key)
            snapshot(current)
        }
        return retireSynchronously(retired)
    }

    /** Invalidate every registration of one plugin without affecting similar IDs. */
    suspend fun invalidatePlugin(pluginId: String): Int {
        val retirement = invalidatePluginSynchronously(pluginId)
        drain(retirement)
        return retirement.count
    }

    /**
     * Synchronously invalidates all current generations for [pluginId], retiring only callbacks
     * that do not suspend. Call [drain] after releasing Store or Selection locks.
     */
    internal fun invalidatePluginSynchronously(pluginId: String): Retirement {
        // 配置助手等非插件来源也走同一个设置存储；不是插件 id 时没有可退休的注册。
        if (!pluginId.startsWith(JsVoicePluginMeta.PROVIDER_ID_PREFIX)) return Retirement(0, emptyList())
        if (!JsVoicePluginMeta.isValidId(pluginId.removePrefix(JsVoicePluginMeta.PROVIDER_ID_PREFIX))) {
            return Retirement(0, emptyList())
        }
        val retired = synchronized(lock) {
            val keys = active.keys.filter { it.pluginId == pluginId }
            keys.mapNotNull { key -> active.remove(key)?.let(::snapshot) }
        }
        return retireSynchronously(retired)
    }

    fun isCurrent(ticket: Ticket): Boolean = synchronized(lock) {
        val current = active[key(ticket.identity)]
        current?.generation == ticket.generation && current.identity == ticket.identity
    }

    fun ensureCurrent(ticket: Ticket) {
        check(isCurrent(ticket)) { "Clipboard sync source generation is stale" }
    }

    /** Track a cancellable owner job; completion automatically releases its registration. */
    fun trackJob(ticket: Ticket, job: Job): Lease? {
        val lease = synchronized(lock) {
            val current = active[key(ticket.identity)]
            if (current?.generation != ticket.generation || current.identity != ticket.identity) return@synchronized null
            val id = nextLeaseLocked()
            current.jobs[id] = job
            Lease(key(ticket.identity), ticket.generation, id, session = false)
        }
        if (lease == null) {
            job.cancel(CancellationException("Clipboard sync source generation is stale"))
            return null
        }
        job.invokeOnCompletion { lease.close() }
        return lease
    }

    /**
     * Register a session using callbacks supplied by its owner. A stale session is retired and
     * closed immediately. No session callback runs while the registry lock is held.
     */
    suspend fun trackSession(
        ticket: Ticket,
        retire: () -> Unit,
        close: suspend () -> Unit,
    ): Lease? {
        val lease = synchronized(lock) {
            val current = active[key(ticket.identity)]
            if (current?.generation != ticket.generation || current.identity != ticket.identity) return@synchronized null
            val id = nextLeaseLocked()
            current.sessions[id] = SessionActions(retire, close)
            Lease(key(ticket.identity), ticket.generation, id, session = true)
        }
        if (lease != null) return lease
        runCatching(retire)
        withContext(NonCancellable) { runCatching { close() } }
        return null
    }

    private fun release(key: RegistrationKey, generation: Long, id: Long, session: Boolean) {
        synchronized(lock) {
            val current = active[key] ?: return
            if (current.generation != generation) return
            if (session) current.sessions.remove(id) else current.jobs.remove(id)
        }
    }

    /** Await session close callbacks for a prior synchronous retirement outside owner locks. */
    internal suspend fun drain(retirement: Retirement) {
        retirement.close()
    }

    private fun retireSynchronously(retired: List<RetiredWork>): Retirement {
        val closeActions: List<suspend () -> Unit> = retired.map { work ->
            // Mark session owners retired before cancelling jobs so their cleanup cannot run onStop.
            work.sessions.forEach { runCatching(it.retire) }
            work.jobs.forEach { it.cancel(CancellationException("Clipboard sync source replaced")) }
            suspend {
                work.sessions.forEach { actions -> runCatching { actions.close() } }
            }
        }
        return Retirement(retired.size, closeActions)
    }

    private fun retireSynchronously(retired: RetiredWork): Retirement =
        retireSynchronously(listOf(retired))

    private fun snapshot(source: ActiveSource) = RetiredWork(source.jobs.values.toList(), source.sessions.values.toList())
    private fun key(identity: JsClipboardSyncPermissions.Identity) = RegistrationKey(identity.pluginId, identity.registrationId)

    private fun nextGenerationLocked(): Long {
        check(nextGeneration < Long.MAX_VALUE) { "Clipboard sync generation exhausted" }
        nextGeneration += 1
        return nextGeneration
    }

    private fun nextLeaseLocked(): Long {
        check(nextLeaseId < Long.MAX_VALUE) { "Clipboard sync lease IDs exhausted" }
        nextLeaseId += 1
        return nextLeaseId
    }
}