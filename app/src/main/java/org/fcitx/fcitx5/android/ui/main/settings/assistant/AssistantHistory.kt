/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.content.Context
import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.daemon.FcitxDaemon

/** This transcript persists only conversational text; a separate validated store owns pending proposals. */
internal class AssistantHistory(context: Context, kind: String) {
    private val key = AssistantHistoryCodec.key(kind)
    private val preferences by lazy {
        FcitxDaemon.requireUserDataAvailable()
        context.applicationContext.getSharedPreferences("configuration_assistant_history", Context.MODE_PRIVATE)
    }

    fun read(): List<AssistantMessage> {
        FcitxDaemon.requireUserDataAvailable()
        return AssistantHistoryCodec.decode(preferences.getString(key, null))
    }

    fun append(user: String, assistant: String) = appendMessages(
        listOf(AssistantMessage("user", user), AssistantMessage("assistant", assistant)))

    /** Accept the user turn before capture/network work, so cancellation cannot lose it. */
    fun appendUser(text: String) = appendMessages(listOf(AssistantMessage("user", text)))

    fun appendAssistant(text: String) = appendMessages(listOf(AssistantMessage("assistant", text)))

    private fun appendMessages(additions: List<AssistantMessage>) = synchronized(AssistantHistory::class.java) {
        FcitxDaemon.requireUserDataAvailable()
        preferences.edit().putString(key, AssistantHistoryCodec.encode(read() + additions)).apply()
    }

    fun clear() {
        FcitxDaemon.requireUserDataAvailable()
        preferences.edit().remove(key).apply()
    }
}

internal object AssistantHistoryCodec {
    const val MAX_MESSAGES = 24
    const val MAX_CHARS = 64 * 1024
    private const val MAX_ITEM = 16 * 1024

    fun key(kind: String): String {
        require(Regex("[a-z][a-z0-9_-]{0,31}").matches(kind))
        return "history:" + kind
    }

    fun bounded(messages: List<AssistantMessage>): List<AssistantMessage> {
        val result = messages.filter { it.role in setOf("user", "assistant") }
            .takeLast(MAX_MESSAGES).map { it.copy(text = it.text.take(MAX_ITEM)) }.toMutableList()
        var chars = result.sumOf { it.text.length }
        while (chars > MAX_CHARS && result.isNotEmpty()) chars -= result.removeAt(0).text.length
        return result
    }

    fun encode(messages: List<AssistantMessage>): String = buildJsonArray {
        bounded(messages).forEach { item -> add(buildJsonObject {
            put("role", item.role); put("text", item.text)
        }) }
    }.toString()

    fun decode(value: String?): List<AssistantMessage> {
        if (value == null || value.length > MAX_CHARS * 8) return emptyList()
        return runCatching {
            val array = Json.parseToJsonElement(value).jsonArray
            require(array.size <= MAX_MESSAGES)
            bounded(array.map { element ->
                val item = element.jsonObject
                require(item.keys == setOf("role", "text"))
                val role = item.getValue("role").jsonPrimitive
                val text = item.getValue("text").jsonPrimitive
                require(role.isString && text.isString && role.content in setOf("user", "assistant"))
                AssistantMessage(role.content, text.content)
            })
        }.getOrDefault(emptyList())
    }
}
