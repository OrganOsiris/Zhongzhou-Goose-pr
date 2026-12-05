/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import okhttp3.HttpUrl
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.input.voice.js.JsVoiceSettingsStore
import java.util.UUID

/** Contains no credential. Both assistants share this connection, never a JS App grant. */
internal data class AssistantConnection(
    val endpoint: String,
    val model: String,
    val protocol: String = "chat",
    val revision: String = "",
)

internal object AssistantConfigStore {
    private const val OWNER = "configuration-assistants"
    private const val KEY = "apiKey"

    fun load(): AssistantConnection {
        FcitxDaemon.requireUserDataAvailable()
        return AssistantConnection(value("endpoint"), value("model"), value("protocol").ifBlank { "chat" }, value("revision"))
    }

    private fun value(name: String) = JsVoiceSettingsStore.value(OWNER, name).orEmpty()

    /** A blank replacement keeps the existing encrypted secret; clearing is a separate action. */
    fun save(connection: AssistantConnection, replacement: String?): Boolean {
        FcitxDaemon.requireUserDataAvailable()
        AssistantProtocol.endpoint(connection)
        require(connection.model.isNotBlank() && connection.model.length <= 256)
        require(replacement == null || replacement.length <= 4096)
        // Revoke the previous connection before a replacement key can become visible to another request.
        JsVoiceSettingsStore.setValue(OWNER, "revision", UUID.randomUUID().toString())
        JsVoiceSettingsStore.setValue(OWNER, "approved", null)
        if (!replacement.isNullOrBlank() && !JsVoiceSettingsStore.setSecret(OWNER, KEY, replacement)) return false
        JsVoiceSettingsStore.setValue(OWNER, "endpoint", connection.endpoint.trim())
        JsVoiceSettingsStore.setValue(OWNER, "model", connection.model.trim())
        JsVoiceSettingsStore.setValue(OWNER, "protocol", connection.protocol)
        return true
    }

    fun clearKey() {
        FcitxDaemon.requireUserDataAvailable()
        JsVoiceSettingsStore.setValue(OWNER, "revision", UUID.randomUUID().toString())
        JsVoiceSettingsStore.setValue(OWNER, "approved", null)
        check(JsVoiceSettingsStore.setSecret(OWNER, KEY, null))
    }

    fun hasKey(): Boolean {
        FcitxDaemon.requireUserDataAvailable()
        return JsVoiceSettingsStore.hasSecret(OWNER, KEY)
    }

    fun secret(): String? {
        FcitxDaemon.requireUserDataAvailable()
        return JsVoiceSettingsStore.secret(OWNER, KEY)
    }

    private fun approval(connection: AssistantConnection): String =
        connection.revision + "|" + origin(AssistantProtocol.endpoint(connection))

    fun origin(url: HttpUrl) = "https://" + (if (':' in url.host) "[" + url.host + "]" else url.host) +
        (if (url.port == 443) "" else ":" + url.port)

    fun approve(connection: AssistantConnection) {
        check(load() == connection) { "Connection changed" }
        JsVoiceSettingsStore.setValue(OWNER, "approved", approval(connection))
    }

    fun authorized(connection: AssistantConnection): Boolean =
        load() == connection && value("approved") == approval(connection)
}
