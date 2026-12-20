/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice

import android.content.Context
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.voice.js.JsVoiceProviders
import org.fcitx.fcitx5.android.utils.InputMethodUtil

/** The settings list and toolbar picker must offer the same provider IDs. */
internal object VoiceInputChoices {
    /**
     * @param available false when the entry is installed but known not to work right now.
     *   The picker still lists it — the user may want to fix the permission instead of
     *   losing the entry — but says so instead of failing on start.
     */
    data class Entry(
        val id: String,
        val label: String,
        val source: String,
        val available: Boolean = true,
    )

    fun list(context: Context): List<Entry> {
        val system = InputMethodUtil.listVoiceInputMethods().map { (info, _) ->
            Entry(info.id, info.loadLabel(context.packageManager).toString(), context.getString(R.string.voice_engine_system))
        }
        val speech = listOf(entryForSystemDefault(context)) +
            RecognitionServiceRegistry.query(context).map { candidate ->
                Entry(
                    SpeechRecognizerVoiceController.ID_PREFIX + candidate.component.flattenToString(),
                    candidate.label,
                    candidate.unavailableReason?.let { reason ->
                        "${context.getString(R.string.voice_engine_speech)} · ${reasonText(context, reason)}"
                    } ?: context.getString(R.string.voice_engine_speech),
                    available = candidate.available,
                )
            }
        val plugins = VoiceInputProviderManager.listProviders(context).map {
            Entry(it.id, it.label.toString(), context.getString(
                if (JsVoiceProviders.specOf(it.id) != null) R.string.voice_engine_javascript else R.string.voice_engine_plugin,
            ))
        }
        return listOf(Entry("", context.getString(R.string.system_default), context.getString(R.string.voice_engine_system))) +
            system + speech + plugins
    }

    /**
     * The system-default entry.
     *
     * `SpeechRecognizer.createSpeechRecognizer(context)` does not fall back to "any installed
     * engine": it uses the component selected in `Settings.Secure.voice_recognition_service`.
     * Naming that component turns an opaque "system default" into the engine that will
     * actually run, and surfaces a missing/invalid default before the user starts dictating.
     */
    private fun entryForSystemDefault(context: Context): Entry {
        val label = RecognitionServiceRegistry.defaultServiceLabel(context)
        val reason = RecognitionServiceRegistry.probeDefault(context)
        val source = when {
            reason != null -> "${context.getString(R.string.voice_engine_speech)} · ${reasonText(context, reason)}"
            label != null -> context.getString(R.string.voice_engine_speech_default_format, label)
            else -> context.getString(R.string.voice_engine_speech)
        }
        return Entry(
            id = SpeechRecognizerVoiceController.SYSTEM_DEFAULT_ID,
            label = context.getString(R.string.voice_engine_speech_default),
            source = source,
            available = reason == null,
        )
    }

    private fun reasonText(context: Context, reason: RecognitionServiceUnavailable): String =
        context.getString(
            when (reason) {
                RecognitionServiceUnavailable.NOT_INSTALLED -> R.string.voice_speech_unavailable_not_installed
                RecognitionServiceUnavailable.NOT_EXPORTED -> R.string.voice_speech_unavailable_not_exported
                RecognitionServiceUnavailable.MISSING_PERMISSION -> R.string.voice_speech_unavailable_permission
                RecognitionServiceUnavailable.NOT_CONFIGURED -> R.string.voice_speech_unavailable_not_configured
                RecognitionServiceUnavailable.NOT_A_RECOGNITION_SERVICE -> R.string.voice_speech_unavailable_not_service
            }
        )
}