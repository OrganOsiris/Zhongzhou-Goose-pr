/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.input.EditorSessionTracker
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.utils.LogTag
import org.fcitx.fcitx5.android.utils.Logx
import org.fcitx.fcitx5.android.utils.toast
import timber.log.Timber
import kotlin.math.roundToInt

/**
 * Voice input through the system `SpeechRecognizer` protocol (`RecognitionService`).
 *
 * Unlike the AIDL/JS voice providers (owned by [VoiceInputProviderManager], where the input
 * method records audio and feeds PCM to the provider), a `RecognitionService` owns the
 * microphone itself: this controller never opens an [android.media.AudioRecord]. The two
 * pipelines stay independent, selected by the `speech:` prefix of `preferred_voice_input`:
 *
 * - `speech:` — the system default recognition service
 * - `speech:<flattened component>` — an installed third-party RecognitionService
 *
 * Session lifecycle (main thread only):
 * ```
 * IDLE --start--> STARTING --onReadyForSpeech --> LISTENING --stop--> AWAITING --+
 *  ^                                                  |                           |
 *  +-- cancel (field switch / keyboard hidden / tap) -+                           |
 *  <-- results / error (protocol terminators) -----------------------------------+
 * ```
 * The state machine itself lives in [SpeechRecognitionSession] (JVM testable); this class
 * wires it to [FcitxInputMethodService] text primitives, the recognition engine, UI
 * callbacks and the optional keep-alive binding for third-party services.
 */
class SpeechRecognizerVoiceController(private val service: FcitxInputMethodService) {

    private val prefs = AppPrefs.getInstance()
    private val verboseLog = prefs.internal.verboseLog.getValue()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engine by lazy { AndroidSpeechRecognizerEngine(service) }
    private val preferredVoiceInput = prefs.keyboard.preferredVoiceInput

    /** True while the hold-to-talk key is held: an ongoing dictation intent. */
    private var holdActive = false

    /** Editor the session was started in; guards every editor mutation against field switches. */
    private var editorToken: EditorSessionTracker.Token? = null

    /** Third-party service already pre-warmed for the current preference. */
    private var warmedUpComponent: ComponentName? = null

    // UI callbacks use the same owner-guarded pattern as VoiceInputProviderManager so an
    // InputView recreation cannot leak the old view tree or silence the new one.
    private var uiCallbackOwner: Any? = null
    private var statusCallback: ((String) -> Unit)? = null
    private var levelCallback: ((Int) -> Unit)? = null
    private var readyCallback: (() -> Unit)? = null
    private var finishedCallback: (() -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var sessionStartedCallback: (() -> Unit)? = null
    private var sessionEndedCallback: (() -> Unit)? = null

    fun setUiCallbacks(
        owner: Any,
        status: ((String) -> Unit)? = null,
        level: ((Int) -> Unit)? = null,
        ready: (() -> Unit)? = null,
        finished: (() -> Unit)? = null,
        error: ((String) -> Unit)? = null,
        sessionStarted: (() -> Unit)? = null,
        sessionEnded: (() -> Unit)? = null
    ) {
        uiCallbackOwner = owner
        status?.let { statusCallback = it }
        level?.let { levelCallback = it }
        ready?.let { readyCallback = it }
        finished?.let { finishedCallback = it }
        error?.let { errorCallback = it }
        sessionStarted?.let { sessionStartedCallback = it }
        sessionEnded?.let { sessionEndedCallback = it }
    }

    fun releaseUiCallbacks(owner: Any) {
        if (uiCallbackOwner !== owner) return
        clearUiCallbacks()
    }

    private fun clearUiCallbacks() {
        uiCallbackOwner = null
        statusCallback = null
        levelCallback = null
        readyCallback = null
        finishedCallback = null
        errorCallback = null
        sessionStartedCallback = null
        sessionEndedCallback = null
    }

    /**
     * Keep a strong reference: ManagedPreference listeners are stored in a WeakHashSet.
     * Switching the recognition service must not leave the keep-alive binding pointing at
     * the old service, nor keep dictating with the old one.
     */
    private val preferredVoiceInputListener = ManagedPreference.OnChangeListener<String> { _, _ ->
        warmedUpComponent = null
        releaseServiceBinding()
        cancel()
    }

    init {
        preferredVoiceInput.registerOnChangeListener(preferredVoiceInputListener)
    }

    fun isActive(): Boolean = session.state != SpeechSessionState.IDLE

    /** Toggle semantics for a tap on the toolbar microphone button / space tap key. */
    fun toggle(): Boolean {
        if (session.state == SpeechSessionState.IDLE) {
            return start(hold = false)
        }
        holdActive = false
        session.toggle()
        return false
    }

    /** Start a session. Returns true if a new session was actually started. */
    fun start(hold: Boolean = false): Boolean {
        if (session.state != SpeechSessionState.IDLE) return false
        if (!ensureCanStartSession()) return false
        if (!ensureMicrophonePermission()) return false
        holdActive = hold
        session.start()
        return session.state != SpeechSessionState.IDLE
    }

    /** Stop the running session and wait for the final result (hold-to-talk release). */
    fun stop() {
        holdActive = false
        session.stop()
    }

    /** Abort the running session and drop any partial result. */
    fun cancel() {
        holdActive = false
        session.cancel()
    }

    /** The keyboard accepted the preview (typing, space, enter): advance the committed prefix. */
    fun onPreviewAccepted() {
        session.onPreviewAcceptedExternally()
    }

    /** Called when the keyboard is about to hide: the microphone must not outlive the view. */
    fun onFinishInputView() {
        holdActive = false
        session.destroy()
        scheduleServiceRelease()
    }

    /** Release every resource held by this controller (IME service destroyed). */
    fun onDestroy() {
        holdActive = false
        preferredVoiceInput.unregisterOnChangeListener(preferredVoiceInputListener)
        clearUiCallbacks()
        session.destroy()
        mainHandler.removeCallbacksAndMessages(null)
        releaseServiceBinding()
    }

    /**
     * Warm up a selected third-party RecognitionService without starting a session: bind it
     * with the foreground input method's capabilities and ask for its support so it can
     * prepare its engine. Idempotent; the system default service is not pre-bound.
     */
    fun warmUp() {
        if (!isSpeechId(preferredVoiceInput.getValue())) return
        val component = selectedComponent() ?: return
        // onStartInputView fires on every focus change; pre-warm each service once per
        // preference instead of creating and destroying a SpeechRecognizer each time.
        if (warmedUpComponent == component) return
        if (RecognitionServiceRegistry.probe(service, component) != null) return
        Logx.d(LogTag.Voice) { "speech warm-up component=${component.flattenToShortString()}" }
        warmedUpComponent = component
        acquireServiceBinding()
        engine.checkRecognitionSupport(component, engine.buildIntent(currentLanguageCode()))
        // keep the binding only while the keyboard is warm; a session re-acquires it
        scheduleServiceRelease()
    }

    private fun ensureMicrophonePermission(): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            service, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) requestMicrophonePermission()
        return granted
    }

    private fun requestMicrophonePermission() {
        // an input method cannot host the system permission dialog itself; the
        // transparent activity finishes as soon as the user answers
        try {
            service.startActivity(
                Intent(service, VoicePermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (e: Exception) {
            Timber.w(e, "failed to start VoicePermissionActivity")
            service.toast(R.string.voice_state_permission_required)
        }
    }

    private fun ensureCanStartSession(): Boolean {
        if (runCatching { FcitxApplication.getInstance().isDirectBootMode }.getOrDefault(false)) {
            notifyError(service.getString(R.string.voice_error_direct_boot))
            return false
        }
        if (service.textProcessing.isActive) {
            notifyError(service.getString(R.string.voice_error_text_processing))
            return false
        }
        if (service.editorSession.capture() == null || service.currentInputConnection == null) {
            notifyError(service.getString(R.string.voice_error_not_available))
            return false
        }
        val component = componentFor(preferredVoiceInput.getValue())
        if (component != null) {
            // A picked component can be uninstalled, disabled or protected by a permission we
            // do not hold. Check what the framework checks at startListening so the error
            // names the reason instead of surfacing later as a silent ERROR_CLIENT.
            val reason = RecognitionServiceRegistry.probe(service, component)
            if (reason != null) {
                notifyError(unavailableMessage(component, reason))
                return false
            }
        } else {
            // The system default is not "any installed engine": it is the component in
            // Settings.Secure.voice_recognition_service, which can be empty or point at a
            // package declaring an unrelated permission.
            if (!SpeechRecognizer.isRecognitionAvailable(service)) {
                notifyError(service.getString(R.string.voice_error_not_available))
                return false
            }
            val reason = RecognitionServiceRegistry.probeDefault(service)
            if (reason != null) {
                notifyError(service.getString(reasonMessageRes(reason)))
                return false
            }
        }
        return true
    }

    /** Name the engine and the reason it cannot be used, so the message is actionable. */
    private fun unavailableMessage(
        component: ComponentName,
        reason: RecognitionServiceUnavailable
    ): String {
        val label = runCatching {
            service.packageManager.getServiceInfo(component, 0)
                .loadLabel(service.packageManager).toString()
        }.getOrNull()
        val base = if (label.isNullOrBlank()) {
            component.packageName
        } else {
            service.getString(R.string.voice_engine_speech_default_format, label)
        }
        return "$base · ${service.getString(reasonMessageRes(reason))}"
    }

    @StringRes
    private fun reasonMessageRes(reason: RecognitionServiceUnavailable): Int = when (reason) {
        RecognitionServiceUnavailable.NOT_INSTALLED -> R.string.voice_speech_unavailable_not_installed
        RecognitionServiceUnavailable.NOT_EXPORTED -> R.string.voice_speech_unavailable_not_exported
        RecognitionServiceUnavailable.MISSING_PERMISSION -> R.string.voice_speech_unavailable_permission
        RecognitionServiceUnavailable.NOT_CONFIGURED -> R.string.voice_speech_unavailable_not_configured
        RecognitionServiceUnavailable.NOT_A_RECOGNITION_SERVICE -> R.string.voice_speech_unavailable_not_service
    }

    private fun notifyError(message: String) {
        val callback = errorCallback
        if (callback != null) callback(message) else service.toast(message)
    }

    private fun selectedComponent(): ComponentName? = componentFor(preferredVoiceInput.getValue())

    private fun currentLanguageCode(): String = runCatching {
        service.fcitx.runImmediately { inputMethodEntryCached }.languageCode.replace('_', '-')
    }.getOrDefault("")

    private fun hasValidEditorTarget(): Boolean =
        editorToken?.isCurrent() == true && service.currentInputConnection != null &&
            service.jsAppInputConnection == null

    /**
     * Direct binding to the selected third-party RecognitionService.
     *
     * The system binds services for all clients, but without BIND_INCLUDE_CAPABILITIES the
     * service process stays in a background state that aggressive OEM freezers (e.g. ColorOS
     * Hans) can freeze mid-session, which stalls the audio pipe. Binding it here with the
     * foreground input method's capabilities keeps the process alive.
     */
    private var serviceBinding: ServiceConnection? = null
    private var pendingRelease: Runnable? = null

    private fun acquireServiceBinding() {
        val component = selectedComponent() ?: return
        cancelPendingRelease()
        if (serviceBinding != null) return
        val intent = Intent(RecognitionService.SERVICE_INTERFACE).setComponent(component)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {}

            /**
             * The service process died. The connection is a dead handle now: it no longer
             * carries BIND_INCLUDE_CAPABILITIES into a restarted service process, and as long
             * as it is kept, acquireServiceBinding() refuses to re-bind. Drop it so the next
             * warm-up or session establishes a fresh, fully-capable binding.
             */
            override fun onServiceDisconnected(name: ComponentName) {
                dropStaleBinding(this)
            }

            override fun onBindingDied(name: ComponentName) {
                dropStaleBinding(this)
            }

            /** The service returned null from onBind(): as unusable as a dead one. */
            override fun onNullBinding(name: ComponentName) {
                dropStaleBinding(this)
            }
        }
        val flags = android.content.Context.BIND_AUTO_CREATE or
            android.content.Context.BIND_INCLUDE_CAPABILITIES
        try {
            if (service.bindService(intent, connection, flags)) {
                serviceBinding = connection
            } else {
                Timber.w("bindService to %s failed", component)
            }
        } catch (e: Exception) {
            Timber.w(e, "bindService to %s failed", component)
        }
    }

    /**
     * Called from the death callbacks of the direct binding (main thread, like all binding
     * state): release the dead connection immediately instead of keeping it for the release
     * grace period, and terminate any running session — its state lives in the dead process,
     * so no callback can ever arrive. The framework never surfaces service death to the
     * RecognitionListener, so this is the moment to respond to the failure.
     */
    private fun dropStaleBinding(connection: ServiceConnection) {
        if (serviceBinding !== connection) return
        Logx.w(LogTag.Voice, "speech service connection died; dropping stale binding")
        try {
            service.unbindService(connection)
        } catch (e: Exception) {
            Timber.w(e, "unbindService failed")
        }
        serviceBinding = null
        if (session.state != SpeechSessionState.IDLE) {
            session.onError(SpeechRecognitionError.CLIENT)
        }
    }

    private fun scheduleServiceRelease() {
        cancelPendingRelease()
        pendingRelease = Runnable { releaseServiceBinding() }
            .also { mainHandler.postDelayed(it, RELEASE_GRACE_MS) }
    }

    private fun cancelPendingRelease() {
        pendingRelease?.let { mainHandler.removeCallbacks(it) }
        pendingRelease = null
    }

    private fun releaseServiceBinding() {
        cancelPendingRelease()
        serviceBinding?.let {
            try {
                service.unbindService(it)
            } catch (e: Exception) {
                Timber.w(e, "unbindService failed")
            }
        }
        serviceBinding = null
    }

    private fun stopAudioLevel() {
        delegate.onAudioLevel(false, 0f)
    }

    private fun startEngine() {
        engine.startListening(
            selectedComponent(),
            engine.buildIntent(currentLanguageCode()),
            recognitionListener
        )
    }

    private val delegate: SpeechRecognitionDelegate = object : SpeechRecognitionDelegate, SpeechComposingAnchor {
        override fun startRecognition() {
            previousPartialResult = ""
            editorToken = service.editorSession.capture()
            if (editorToken == null) throw IllegalStateException("no active editor session")
            acquireServiceBinding()
            startEngine()
            Logx.i(
                LogTag.Voice,
                "speech start service=${selectedComponent()?.flattenToShortString() ?: "system"}"
            )
        }

        override fun stopRecognition() {
            // the service owns the microphone and finalizes on stopListening
            stopAudioLevel()
            engine.stopListening()
        }

        override fun cancelRecognition() {
            stopAudioLevel()
            // sessions are one-shot: destroy (shutdown-cancel) instead of plain cancel so the
            // system-side client entry is removed immediately instead of lingering
            engine.destroy()
        }

        override fun destroyRecognition() {
            stopAudioLevel()
            engine.destroy()
        }

        override fun setComposingText(text: String) {
            if (!hasValidEditorTarget()) return
            Logx.d(LogTag.Voice) { "speech composing len=${text.length}" }
            service.setSpeechComposingText(text)
        }

        override fun confirmComposingText() {
            if (!hasValidEditorTarget()) return
            service.finishSpeechComposing()
        }

        override fun discardComposingText() {
            service.discardSpeechComposing()
        }

        override fun commitText(text: String) {
            if (!hasValidEditorTarget()) return
            Logx.i(LogTag.Voice, "speech commit len=${text.length}")
            service.commitSpeechText(text)
        }

        override fun composingStartOffset(): Int = service.speechComposingStart()

        override fun forgetComposingAnchor(committedLength: Int) {
            Logx.i(LogTag.Voice, "speech preview abandoned; committed=$committedLength")
        }

        override fun requestMicrophonePermission() {
            this@SpeechRecognizerVoiceController.requestMicrophonePermission()
        }

        override fun onAudioLevel(active: Boolean, level: Float) {
            if (!active) {
                mainHandler.post { levelCallback?.invoke(0) }
                return
            }
            // IdleUi.updateVoiceLevel(rms) renders sqrt(rms / 3500f); invert it here so the
            // normalized 0..1 level maps to the documented 0..32767 rms scale without
            // saturating the bars.
            val rms = (level * level * VOICE_LEVEL_RMS_FULL_SCALE).roundToInt().coerceIn(0, 32767)
            mainHandler.post { levelCallback?.invoke(rms) }
        }

        override fun notifyError(error: SpeechRecognitionError) {
            holdActive = false
            Logx.w(LogTag.Voice, "speech error=$error")
            notifyError(service.getString(errorMessageRes(error)))
        }

        override fun onStateChanged(state: SpeechSessionState) {
            val wasIdle = lastNotifiedState == SpeechSessionState.IDLE
            lastNotifiedState = state
            Logx.i(LogTag.Voice, "speech session state=$state")
            // freeze detectors: binder death is already handled reactively when the
            // connection drops, so these only cover a service process that is FROZEN while
            // its binder stays alive (OEM freezers can do this even to bound services).
            // STARTING must reach readyForSpeech within 3 seconds; AWAITING_RESULTS must
            // deliver results within 5.
            mainHandler.removeCallbacks(startupTimeout)
            mainHandler.removeCallbacks(finalizationTimeout)
            when (state) {
                SpeechSessionState.IDLE -> {
                    if (!wasIdle) sessionEndedCallback?.invoke()
                    stopAudioLevel()
                    scheduleServiceRelease()
                    // Sessions are one-shot: destroy the recognizer so the system unbinds the
                    // RecognitionService; the next session starts from clean state on both sides.
                    engine.destroy()
                    finishedCallback?.invoke()
                }
                SpeechSessionState.STARTING -> {
                    if (wasIdle) sessionStartedCallback?.invoke()
                    statusCallback?.invoke(service.getString(R.string.voice_status_opening))
                    mainHandler.postDelayed(startupTimeout, STARTUP_TIMEOUT_MS)
                }
                SpeechSessionState.LISTENING -> {
                    readyCallback?.invoke()
                }
                SpeechSessionState.AWAITING_RESULTS -> {
                    statusCallback?.invoke(service.getString(R.string.voice_status_recognizing))
                    mainHandler.postDelayed(finalizationTimeout, FINALIZATION_TIMEOUT_MS)
                }
            }
        }
    }

    private var lastNotifiedState = SpeechSessionState.IDLE

    private val startupTimeout = Runnable {
        if (session.state == SpeechSessionState.STARTING) {
            Logx.w(LogTag.Voice, "speech service unresponsive after ${STARTUP_TIMEOUT_MS}ms; aborting")
            session.onError(SpeechRecognitionError.CLIENT)
        }
    }

    private val finalizationTimeout = Runnable {
        if (session.state == SpeechSessionState.AWAITING_RESULTS) {
            Logx.w(LogTag.Voice, "speech service never finalized after ${FINALIZATION_TIMEOUT_MS}ms; aborting")
            session.onError(SpeechRecognitionError.CLIENT)
        }
    }

    /** The previous partialResult text, used to detect phrase boundaries. */
    private var previousPartialResult = ""

    private val session = SpeechRecognitionSession(delegate, verboseLog = verboseLog)

    /**
     * Session chaining for hold-to-talk: one-shot services (e.g. Sayboard) deliver final
     * results at their own phrase boundaries and stop — while the user is still holding the
     * key. The held finger is an explicit ongoing intent, so a SUCCESSFUL termination chains
     * into a fresh session. Only productive sessions (non-blank final result) chain: chaining
     * on empty results forms a tight restart loop that kills the service process; errors
     * never chain. The user's release always ends the chain.
     */
    private fun chainHeldSession() {
        if (!holdActive || session.state != SpeechSessionState.IDLE) return
        mainHandler.post {
            if (holdActive && session.state == SpeechSessionState.IDLE) {
                Logx.i(LogTag.Voice, "speech service ended the session mid-hold; restarting")
                session.start()
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            session.onReadyForSpeech()
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            // The service measures the audio level; conventions vary (our service sends dBFS,
            // Google sends roughly [-2,+10]) so the normalizer handles both.
            session.onRmsChanged(rmsdB)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            session.onEndOfSpeech()
        }

        override fun onError(error: Int) {
            Logx.w(LogTag.Voice, "speech onError code=$error")
            session.onError(AndroidSpeechRecognizerEngine.mapError(error))
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = AndroidSpeechRecognizerEngine.resultsText(partialResults) ?: return
            if (text.isBlank()) return
            // phrase boundary: new partial extends the previous one -> the previous
            // non-blank suffix is confirmed; only the new part stays composing
            session.onPartialResultWithHistory(text, previousPartialResult)
            previousPartialResult = text
        }

        override fun onResults(results: Bundle?) {
            val text = AndroidSpeechRecognizerEngine.resultsText(results)
            Logx.i(LogTag.Voice, "speech onResults len=${text?.length ?: 0}")
            session.onResult(text)
            // a one-shot service ended the session; if the user is still holding AND this
            // session actually produced text, keep dictating with a fresh session
            if (!text.isNullOrBlank()) chainHeldSession()
        }

        // segmented-session callbacks are interface-required but never used: this client
        // never requests EXTRA_SEGMENTED_SESSION
        override fun onSegmentResults(segmentResults: Bundle) {}
        override fun onEndOfSegmentedSession() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    @StringRes
    private fun errorMessageRes(error: SpeechRecognitionError): Int = when (error) {
        SpeechRecognitionError.NETWORK_TIMEOUT, SpeechRecognitionError.NETWORK ->
            R.string.speech_error_network
        SpeechRecognitionError.AUDIO -> R.string.speech_error_audio
        SpeechRecognitionError.SERVER -> R.string.speech_error_server
        SpeechRecognitionError.NO_SPEECH -> R.string.speech_error_no_speech
        SpeechRecognitionError.NO_MATCH -> R.string.speech_error_no_match
        SpeechRecognitionError.RECOGNIZER_BUSY -> R.string.speech_error_busy
        SpeechRecognitionError.INSUFFICIENT_PERMISSIONS -> R.string.voice_state_permission_required
        SpeechRecognitionError.LANGUAGE -> R.string.speech_error_language
        SpeechRecognitionError.CLIENT -> R.string.speech_error_unresponsive
        SpeechRecognitionError.UNKNOWN -> R.string.speech_error_generic
    }

    companion object {
        /** Preference prefix identifying SpeechRecognizer-based voice input. */
        const val ID_PREFIX = "speech:"

        /** `speech:` with an empty component selects the system default service. */
        const val SYSTEM_DEFAULT_ID = ID_PREFIX

        private const val STARTUP_TIMEOUT_MS = 3_000L
        private const val FINALIZATION_TIMEOUT_MS = 5_000L
        private const val RELEASE_GRACE_MS = 60_000L

        /** `IdleUi.updateVoiceLevel` applies sqrt(rms / 3500f). */
        private const val VOICE_LEVEL_RMS_FULL_SCALE = 3500f

        fun isSpeechId(id: String): Boolean = id.startsWith(ID_PREFIX)

        /** `speech:` (or empty/unparseable suffix) resolves to null = system default service. */
        fun componentFor(id: String): ComponentName? {
            if (!isSpeechId(id)) return null
            return RecognitionServiceRegistry.parseComponent(id.removePrefix(ID_PREFIX))
        }
    }
}
