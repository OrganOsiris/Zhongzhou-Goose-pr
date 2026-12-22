/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsClipboardSyncSourceGateTest {
    @Test
    fun replaceInvalidatesAndRetiresPreviousGenerationOutsideRegistryState() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val first = gate.replace(identity())
        val events = mutableListOf<String>()
        gate.trackSession(
            first,
            retire = { events += "retire:${gate.isCurrent(first)}" },
            close = { events += "close:${gate.isCurrent(first)}" },
        )

        val second = gate.replace(identity(source = "b"))

        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        assertEquals(listOf("retire:false", "close:false"), events)
        assertFalse(gate.invalidate(first))
    }

    @Test
    fun invalidateMarksTicketStaleThenRetiresCancelsAndCloses() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val ticket = gate.replace(identity())
        val job = Job()
        val events = mutableListOf<String>()
        assertNotNull(gate.trackJob(ticket, job))
        assertNotNull(
            gate.trackSession(
                ticket,
                retire = { events += "retire:${gate.isCurrent(ticket)}" },
                close = { events += "close:${gate.isCurrent(ticket)}" },
            ),
        )

        assertTrue(gate.invalidate(ticket))
        assertTrue(job.isCancelled)
        assertEquals(listOf("retire:false", "close:false"), events)
        assertFalse(gate.isCurrent(ticket))
        assertFalse(gate.invalidate(ticket))
    }

    @Test
    fun synchronousInvalidationRetiresImmediatelyAndDefersSessionClose() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val ticket = gate.replace(identity())
        val job = Job()
        val events = mutableListOf<String>()
        assertNotNull(gate.trackJob(ticket, job))
        assertNotNull(
            gate.trackSession(
                ticket,
                retire = { events += "retire" },
                close = { events += "close" },
            ),
        )

        val retirement = gate.invalidateSynchronously(ticket)!!
        assertEquals(1, retirement.count)
        assertFalse(gate.isCurrent(ticket))
        assertTrue(job.isCancelled)
        assertEquals(listOf("retire"), events)

        val rejectedJob = Job()
        assertNull(gate.trackJob(ticket, rejectedJob))
        assertTrue(rejectedJob.isCancelled)
        val rejectedEvents = mutableListOf<String>()
        assertNull(
            gate.trackSession(
                ticket,
                retire = { rejectedEvents += "retire" },
                close = { rejectedEvents += "close" },
            ),
        )
        assertEquals(listOf("retire", "close"), rejectedEvents)
        assertEquals(listOf("retire"), events)

        gate.drain(retirement)
        assertEquals(listOf("retire", "close"), events)
        gate.drain(retirement)
        assertEquals(listOf("retire", "close"), events)
    }

    @Test
    fun drainAwaitsSessionCloseWithoutHoldingRegistryLock() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val ticket = gate.replace(identity())
        val closeStarted = CompletableDeferred<Boolean>()
        val releaseClose = CompletableDeferred<Unit>()
        val closed = mutableListOf<String>()
        assertNotNull(
            gate.trackSession(
                ticket,
                retire = {},
                close = {
                    closeStarted.complete(gate.isCurrent(ticket))
                    releaseClose.await()
                    closed += "close"
                },
            ),
        )

        val retirement = gate.invalidateSynchronously(ticket)!!
        val drainJob = launch { gate.drain(retirement) }
        assertFalse(closeStarted.await())
        assertTrue(drainJob.isActive)

        val replacement = gate.replace(identity(source = "b"))
        assertTrue(gate.isCurrent(replacement))
        assertTrue(closed.isEmpty())

        releaseClose.complete(Unit)
        drainJob.join()
        assertEquals(listOf("close"), closed)
    }

    @Test
    fun pluginInvalidationDoesNotTouchAnotherPlugin() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val first = gate.replace(identity(registration = "first"))
        val second = gate.replace(identity(registration = "second"))
        val other = gate.replace(identity(plugin = "js:source-gate-child", registration = "first"))
        val closed = mutableListOf<String>()
        gate.trackSession(first, retire = {}, close = { closed += "first" })
        gate.trackSession(second, retire = {}, close = { closed += "second" })
        gate.trackSession(other, retire = {}, close = { closed += "other" })

        val retirement = gate.invalidatePluginSynchronously("js:source-gate")
        assertEquals(2, retirement.count)
        assertFalse(gate.isCurrent(first))
        assertFalse(gate.isCurrent(second))
        assertTrue(gate.isCurrent(other))
        assertEquals(emptyList<String>(), closed)

        gate.drain(retirement)
        assertEquals(listOf("first", "second"), closed)
        assertEquals(0, gate.invalidatePluginSynchronously("js:source-gate").count)
    }

    @Test
    fun staleTicketRejectsAndCleansUpNewRegistrationsImmediately() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val stale = gate.replace(identity())
        gate.replace(identity(source = "b"))
        val job = Job()
        val events = mutableListOf<String>()

        assertNull(gate.trackJob(stale, job))
        assertTrue(job.isCancelled)
        assertNull(
            gate.trackSession(
                stale,
                retire = { events += "retire" },
                close = { events += "close" },
            ),
        )
        assertEquals(listOf("retire", "close"), events)
    }

    @Test
    fun staleLeaseCannotUnregisterNewGenerationResources() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val first = gate.replace(identity())
        val oldJob = Job()
        val oldJobLease = gate.trackJob(first, oldJob)!!
        val oldSessionLease = gate.trackSession(first, retire = {}, close = {})!!
        val second = gate.replace(identity(source = "b"))
        val newJob = Job()
        val newJobLease = gate.trackJob(second, newJob)!!
        val closed = mutableListOf<String>()
        val newSessionLease = gate.trackSession(second, retire = {}, close = { closed += "new" })!!

        oldJobLease.close()
        oldSessionLease.close()
        assertTrue(gate.isCurrent(second))
        assertTrue(gate.invalidate(second))
        assertTrue(newJob.isCancelled)
        assertEquals(listOf("new"), closed)
        newJobLease.close()
        newSessionLease.close()
    }

    @Test
    fun ensureCurrentFailsAfterSameIdentityGetsANewGeneration() = runBlocking {
        val gate = JsClipboardSyncSourceGate()
        val identity = identity()
        val stale = gate.replace(identity)
        val current = gate.replace(identity)

        assertFalse(gate.isCurrent(stale))
        assertTrue(gate.isCurrent(current))
        var rejected = false
        try {
            gate.ensureCurrent(stale)
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    private fun identity(
        plugin: String = "js:source-gate",
        registration: String = "alpha",
        source: String = "a",
    ) = JsClipboardSyncPermissions.Identity(plugin, registration, source.repeat(64))
}