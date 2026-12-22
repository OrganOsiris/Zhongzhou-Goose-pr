/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import com.dokar.quickjs.QuickJs
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One QuickJS engine per registration. The host installs real adapters after validating the source. */
internal class JsClipboardSyncSession private constructor(
    private val js: QuickJs,
    private val declaration: JsClipboardSyncMeta,
    private val ensureCurrent: () -> Unit,
    private val callbackTimeoutMs: Long,
    private val startArguments: JsonArray,
) {
    enum class Callback { ON_LOCAL_ENTRY, ON_TICK, ON_REMOTE_DELETED }

    private val lock = Mutex()
    // Lifecycle callbacks are ordered. While one waits on a Promise, an event can run a JS turn.
    private val evaluationLock = Mutex()
    private var eventJob: Job? = null
    private val closeLock = Mutex()
    private val lifecycleLock = Any()
    private var explicitlyRetired = false
    private var stopStarted = false
    private val slots = Semaphore(MAX_OUTSTANDING_CALLBACKS)
    private val lifetime = Job()
    private val retired = AtomicBoolean(false)

    val isClosed: Boolean get() = retired.get() || js.isClosed

    /** Fails immediately on queue overflow; callers must not buffer unbounded clipboard data. */
    suspend fun dispatch(callback: Callback, arguments: JsonArray = JsonArray(emptyList())): JsonElement {
        check(!isClosed) { "Clipboard sync session is closed" }
        requireArguments(arguments)
        check(slots.tryAcquire()) { "Clipboard sync callback queue is full" }
        try {
            return coroutineScope {
                val operation = async(start = CoroutineStart.LAZY) {
                    lock.withLock {
                        check(!isClosed) { "Clipboard sync session is closed" }
                        try {
                            invokeLocked(callback.wireName(), arguments).also {
                                check(!isClosed) { "Clipboard sync session is closed" }
                            }
                        } catch (error: Throwable) {
                            // A cancelled pending Promise must never resume in a later callback.
                            retire()
                            withContext(NonCancellable) { dispose() }
                            throw error
                        }
                    }
                }
                val cancellation = lifetime.invokeOnCompletion {
                    operation.cancel(CancellationException("Clipboard sync session was retired"))
                }
                try { operation.await() } finally { cancellation.dispose() }
            }
        } finally {
            slots.release()
        }
    }

    /** Immediate revocation gate. The owner must also await [close] to release the engine. */
    fun retire() {
        synchronized(lifecycleLock) {
            explicitlyRetired = true
            retired.set(true)
        }
        lifetime.cancel()
    }

    /** A single closer owns onStop and disposal; retirement while waiting suppresses onStop. */
    suspend fun close() = withContext(NonCancellable) {
        closeLock.withLock {
            val cleanStop = retired.compareAndSet(false, true)
            lifetime.cancel()
            eventJob?.join()
            lock.withLock {
                val shouldStop = synchronized(lifecycleLock) {
                    if (cleanStop && !explicitlyRetired && !stopStarted && !js.isClosed) {
                        stopStarted = true
                        true
                    } else false
                }
                try {
                    if (shouldStop) runCatching { invokeLocked("onStop", startArguments, STOP_TIMEOUT_MS) }
                } finally {
                    if (!js.isClosed) runCatching { js.close() }
                }
            }
        }
    }

    private fun checkCurrent() {
        synchronized(lifecycleLock) {
            check(!explicitlyRetired) { "Clipboard sync session was retired" }
        }
        // Never invoke the host source/grant guard while holding a lifecycle monitor.
        ensureCurrent()
        synchronized(lifecycleLock) {
            check(!explicitlyRetired) { "Clipboard sync session was retired" }
        }
    }

    private suspend fun dispose() {
        eventJob?.join()
        if (!js.isClosed) runCatching { js.close() }
    }

    private suspend fun evaluate(code: String): String = evaluationLock.withLock {
        checkCurrent()
        JsVoiceRuntime.withAppExecution(js) { js.evaluate<String>(code) }.also { checkCurrent() }
    }

    private suspend fun startEvents(signals: ReceiveChannel<Unit>) {
        eventJob = CoroutineScope(currentCoroutineContext() + lifetime).launch {
            try {
                for (signal in signals) {
                    withTimeout(callbackTimeoutMs) { evaluate(DISPATCH_EVENTS) }
                }
            } catch (error: Throwable) {
                if (!isClosed) retire()
                if (error is CancellationException) throw error
            }
        }
    }

    private suspend fun invokeLocked(
        callback: String, arguments: JsonArray, timeoutMs: Long = callbackTimeoutMs,
    ): JsonElement {
        checkCurrent()
        val argumentJson = buildJsonObject {
            put("providerId", declaration.id)
            put("callback", callback)
            put("args", arguments)
        }.toString()
        val outcome = JsVoiceInvoker.call(
            evaluate = ::evaluate,
            name = "clipboardSync",
            argJson = argumentJson,
            timeoutMs = timeoutMs,
            // Failed callbacks retire the engine. Never execute cleanup JS after revocation.
            cleanupEvaluate = null,
        )
        checkCurrent()
        check(outcome.error == null) { "Clipboard sync callback failed: " + outcome.error?.take(512) }
        check(outcome.actions.isEmpty()) { "Voice actions are not allowed in a clipboard sync session" }
        return outcome.result ?: JsonNull
    }

    private fun Callback.wireName(): String = when (this) {
        Callback.ON_LOCAL_ENTRY -> "onLocalEntry"
        Callback.ON_TICK -> "onTick"
        Callback.ON_REMOTE_DELETED -> "onRemoteDeleted"
    }

    companion object {
        const val MAX_OUTSTANDING_CALLBACKS = 17 // one active plus sixteen waiting
        const val MAX_ARGUMENT_BYTES = 64 * 1024
        const val CALLBACK_TIMEOUT_MS = 30_000L
        private const val STOP_TIMEOUT_MS = 1_000L
        private const val DISPATCH_EVENTS = """
            foxy.websocket.dispatchPending();
            foxy.media.dispatchPending();
            foxy.lan.dispatchPending();
            'ok';
        """

        suspend fun open(
            source: String, declaration: JsClipboardSyncMeta, declaredSettings: Set<String>,
            locale: String, startArguments: JsonArray = JsonArray(emptyList()), pluginId: String = "",
            settings: Map<String, String> = emptyMap(), configuredSecretFields: Set<String> = emptySet(),
            ensureCurrent: () -> Unit,
            callbackTimeoutMs: Long = CALLBACK_TIMEOUT_MS,
            eventSignals: ReceiveChannel<Unit>? = null,
            // Trusted host bindings are installed only after inert source/declaration validation.
            // Each effectful binding must independently check source, grant and resource ownership.
            installBindings: suspend (QuickJs, List<JsVoiceField>) -> Unit = { _, _ -> },
        ): JsClipboardSyncSession {
            require(callbackTimeoutMs in 1..CALLBACK_TIMEOUT_MS)
            require(source.toByteArray(Charsets.UTF_8).size <= JsVoicePluginMeta.MAX_SCRIPT_BYTES)
            requireArguments(startArguments)
            ensureCurrent()
            val js = JsVoiceRuntime.create()
            try {
                // Initialization has no external capabilities, even for a previously approved source.
                JsVoiceStubNatives.install(js, locale, JsHostSession.CLIPBOARD_SYNC)
                JsVoiceRuntime.initialize(js, JsVoicePrelude.SOURCE + 10.toChar() + source)
                ensureCurrent()
                val fields = JsVoiceFields.parse(js.evaluate<String>("__describe(" + JsonPrimitive(locale) + ")"))
                require(fields.map { it.key }.toSet() == declaredSettings && fields.size == declaredSettings.size) {
                    "Clipboard sync settings declaration changed"
                }
                val registrations = JsClipboardSyncMeta.parseList(
                    js.evaluate<String>("__clipboardSyncJson()"), declaredSettings,
                ) ?: error("Invalid clipboard sync declaration")
                require(registrations.singleOrNull { it.id == declaration.id } == declaration) {
                    "Clipboard sync declaration changed"
                }
                val invocationArguments = if (startArguments.isNotEmpty()) startArguments else JsonArray(listOf(buildJsonObject {
                    put("pluginId", pluginId)
                    put("providerId", declaration.id)
                    put("settings", buildJsonObject {
                        JsVoiceFields.currentValues(fields, settings).forEach { (key, value) -> put(key, value) }
                    })
                    put("configuredSecrets", JsonArray(fields.filter { it.isSecret && it.key in configuredSecretFields }
                        .map { JsonPrimitive(it.key) }))
                }))
                requireArguments(invocationArguments)
                ensureCurrent()
                JsVoiceRuntime.prepareAppCallbacks(js)
                installBindings(js, fields)
                ensureCurrent()
                val session = JsClipboardSyncSession(
                    js, declaration, ensureCurrent, callbackTimeoutMs, invocationArguments,
                )
                try {
                    if (eventSignals != null) session.startEvents(eventSignals)
                    session.invokeLocked("onStart", invocationArguments)
                } catch (error: Throwable) {
                    session.retire()
                    withContext(NonCancellable) { session.eventJob?.join() }
                    throw error
                }
                return session
            } catch (error: Throwable) {
                runCatching { js.close() }
                throw error
            }
        }

        private fun requireArguments(arguments: JsonArray) {
            require(arguments.toString().toByteArray(Charsets.UTF_8).size <= MAX_ARGUMENT_BYTES) {
                "Clipboard sync callback payload is too large"
            }
        }
    }
}
