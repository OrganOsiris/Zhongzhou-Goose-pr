/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process lifetime owner for synchronously retired sync sources and their suspend cleanup. */
internal object JsClipboardSyncSourceLifetime {
    /** Shared gate used by the future production provider owner and every invalidation hook. */
    val gate = JsClipboardSyncSourceGate()

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Immediately makes a plugin source stale; session close runs after the caller releases locks. */
    fun invalidatePlugin(pluginId: String) {
        val retirement = gate.invalidatePluginSynchronously(pluginId)
        cleanupScope.launch { gate.drain(retirement) }
    }

    /** Immediately makes one exact source generation stale and schedules its suspend cleanup. */
    fun invalidate(ticket: JsClipboardSyncSourceGate.Ticket) {
        val retirement = gate.invalidateSynchronously(ticket) ?: return
        cleanupScope.launch { gate.drain(retirement) }
    }
}