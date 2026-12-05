/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.fcitx.fcitx5.android.input.voice.js.JsAppHttp
import org.fcitx.fcitx5.android.input.voice.js.JsAppStreams
import org.fcitx.fcitx5.android.input.voice.js.StreamEvent

internal data class AssistantMessage(val role: String, val text: String)

/** A closed or superseded request can never publish a proposal or apply it later. */
internal class AssistantRequestGate {
    private val serial = java.util.concurrent.atomic.AtomicLong()
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    fun begin(): Long { check(!closed.get()); return serial.incrementAndGet() }
    fun current(ticket: Long) = !closed.get() && serial.get() == ticket
    fun invalidate() { serial.incrementAndGet() }
    fun close() { closed.set(true); invalidate() }
}
internal class AssistantFailure(
    val reason: String,
    val status: Int? = null,
    /** Completed, unstructured assistant text only; never a response or proposal to apply. */
    val displayText: String? = null,
) : Exception(reason)

/** Protocol-only adapter; no mutation and no inherited JS capability or host grant. */
internal class AssistantClient(
    private val client: OkHttpClient = JsAppHttp.CLIENT,
    private val secret: () -> String? = AssistantConfigStore::secret,
    private val authorized: (AssistantConnection) -> Boolean = AssistantConfigStore::authorized,
) {
    suspend fun complete(connection: AssistantConnection, system: String,
        messages: List<AssistantMessage>, onDelta: suspend (String) -> Unit): JsonObject = try {
        withTimeout(180_000) {
            coroutineScope {
                val destination = AssistantProtocol.endpoint(connection)
                val result = CompletableDeferred<JsonObject>()
                val decoder = AssistantStreamDecoder(connection.protocol)
                val streams = JsAppStreams(
                    scope = this,
                    checkUrl = { raw ->
                        val url = raw.toHttpUrl()
                        check(url == destination && authorized(connection)) { "Connection not authorized" }
                        url
                    },
                    secret = { secret()?.takeIf(String::isNotBlank) ?: throw AssistantFailure("key") },
                    approve = { authorized(connection) },
                    authorizeSend = { check(it == destination && authorized(connection)) { "Connection not authorized" } },
                    client = client,
                    maxStreams = 1,
                    dispatch = { event, active ->
                        try {
                            currentCoroutineContext().ensureActive()
                            if (active() && !result.isCompleted) when (event) {
                                is StreamEvent.Chunk -> {
                                    if (!authorized(connection)) throw AssistantFailure("connection_changed")
                                    decoder.accept(event.event, event.data)
                                    onDelta(AssistantProtocol.messagePreview(decoder.text))
                                    if (!authorized(connection)) throw AssistantFailure("connection_changed")
                                    if (decoder.completed) result.complete(AssistantProtocol.reply(decoder.text))
                                }
                                is StreamEvent.End -> {
                                    if (!authorized(connection)) throw AssistantFailure("connection_changed")
                                    result.complete(AssistantProtocol.reply(decoder.finish()))
                                }
                                is StreamEvent.Failed -> {
                                    val code = Regex("^HTTP ([0-9]{3})$").matchEntire(event.message)
                                        ?.groupValues?.get(1)?.toIntOrNull()
                                    result.completeExceptionally(AssistantFailure(if (code != null) "http" else "network", code))
                                }
                            }
                        } catch (cancel: CancellationException) {
                            result.cancel(cancel)
                            throw cancel
                        } catch (error: Throwable) {
                            result.completeExceptionally(if (error is AssistantFailure) error else AssistantFailure("response"))
                        }
                    },
                )
                try {
                    streams.start(buildJsonObject {
                        put("url", destination.toString()); put("method", "POST"); put("credential", "apiKey")
                        put("authHeader", if (connection.protocol == "anthropic") "x-api-key" else "Authorization")
                        put("authPrefix", if (connection.protocol == "anthropic") "" else "Bearer ")
                        put("headers", buildJsonObject {
                            put("Accept", "text/event-stream"); put("Content-Type", "application/json")
                            if (connection.protocol == "anthropic") put("anthropic-version", "2023-06-01")
                        })
                        put("body", AssistantProtocol.request(connection, system, messages).toString())
                    })
                    result.await()
                } finally { streams.closeAll() }
            }
        }
    } catch (timeout: TimeoutCancellationException) { throw AssistantFailure("timeout") }
}

internal object AssistantProtocol {
    const val MAX_RESPONSE = 512 * 1024
    const val MAX_MESSAGE = 32 * 1024
    val protocols = listOf("chat", "responses", "anthropic")
    private val routes = mapOf("chat" to "/chat/completions", "responses" to "/responses", "anthropic" to "/messages")

    fun endpoint(connection: AssistantConnection): HttpUrl {
        require(connection.endpoint.length <= 4096 && connection.protocol in protocols)
        val url = connection.endpoint.trim().toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
        val path = url.encodedPath.trimEnd('/')
        val base = (routes.values + "/models").firstOrNull { path.endsWith(it) }?.let { path.removeSuffix(it) } ?: path
        return url.newBuilder().encodedPath(base + routes.getValue(connection.protocol)).build()
    }

    fun request(connection: AssistantConnection, system: String, messages: List<AssistantMessage>): JsonObject {
        require(connection.model.isNotBlank() && connection.model.length <= 256)
        require(messages.size <= 64 && messages.all { it.role in setOf("user", "assistant") })
        return buildJsonObject {
            put("model", connection.model); put("stream", true)
            when (connection.protocol) {
                "chat" -> put("messages", buildJsonArray {
                    add(buildJsonObject { put("role", "system"); put("content", system) })
                    messages.forEach { item -> add(buildJsonObject { put("role", item.role); put("content", item.text) }) }
                })
                "responses" -> {
                    put("store", false); put("max_output_tokens", 8192); put("instructions", system)
                    put("input", buildJsonArray {
                        messages.forEach { item -> add(buildJsonObject { put("role", item.role); put("content", item.text) }) }
                    })
                }
                "anthropic" -> {
                    put("max_tokens", 8192); put("system", system)
                    put("messages", buildJsonArray {
                        messages.forEach { item -> add(buildJsonObject { put("role", item.role); put("content", item.text) }) }
                    })
                }
                else -> throw AssistantFailure("configuration")
            }
        }
    }

    /** Called only after the provider has reported successful completion. */
    fun reply(raw: String): JsonObject {
        if (raw.length > MAX_RESPONSE) throw AssistantFailure("response_limit")
        try {
            val reply = Json.parseToJsonElement(unfenced(raw)).jsonObject
            require(reply.keys.all { it in setOf("message", "read", "operations") })
            val message = reply["message"] as? JsonPrimitive
            require(message != null && message.isString)
            if (message.content.length > MAX_MESSAGE) throw AssistantFailure("response_limit")
            for (field in listOf("read", "operations")) {
                val value = reply[field]
                require(value == null || value is JsonArray)
                if (value is JsonArray && value.size > if (field == "read") 16 else 128) {
                    throw AssistantFailure("response_limit")
                }
            }
            require(reply["read"]?.jsonArray.isNullOrEmpty() || reply["operations"]?.jsonArray.isNullOrEmpty())
            return reply
        } catch (error: AssistantFailure) {
            throw error
        } catch (_: Exception) {
            // Preserve a completed prose answer for read-only display, never as an applicable JSON reply.
            val prose = raw.trim().takeIf { text ->
                text.isNotEmpty() && text.first() !in "{[\"" &&
                    !text.startsWith(96.toChar()) && !text.startsWith('\uFEFF') &&
                    !Regex("[\\\"']?(message|read|operations)[\\\"']?\\s*:").containsMatchIn(text) &&
                    text !in setOf("null", "true", "false") && text.toDoubleOrNull() == null
            }
            if (prose != null && prose.length > MAX_MESSAGE) throw AssistantFailure("response_limit")
            throw AssistantFailure("response_format", displayText = prose)
        }
    }

    /** Tolerate a complete JSON fence, but never extract an object from prose or repair partial JSON. */
    private fun unfenced(raw: String): String {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        val fence = 96.toChar().toString().repeat(3)
        if (!text.startsWith(fence)) return text
        val newline = text.indexOfFirst { it == '\r' || it == '\n' }
        require(newline >= fence.length && text.endsWith(fence))
        val language = text.substring(fence.length, newline).trim()
        require(language.isEmpty() || language.equals("json", ignoreCase = true))
        require(newline < text.length - fence.length)
        return text.substring(newline, text.length - fence.length).trim()
    }

    /** Decode only the message string while its enclosing JSON object is still arriving. */
    fun messagePreview(raw: String): String {
        val start = Regex("\"message\"\\s*:\\s*\"").find(raw)?.range?.last?.plus(1) ?: return ""
        val result = StringBuilder()
        var index = start
        while (index < raw.length && result.length < MAX_MESSAGE) {
            val char = raw[index++]
            if (char == '"') break
            if (char != '\\') { result.append(char); continue }
            if (index >= raw.length) break
            when (val escaped = raw[index++]) {
                '"', '\\', '/' -> result.append(escaped)
                'n' -> result.append('\n')
                'r' -> result.append('\r')
                't' -> result.append('\t')
                'b' -> result.append('\b')
                'f' -> result.append('\u000c')
                'u' -> {
                    if (index + 4 > raw.length) break
                    val code = raw.substring(index, index + 4).toIntOrNull(16) ?: break
                    result.append(code.toChar()); index += 4
                }
                else -> break
            }
        }
        return result.toString()
    }

    fun fullText(protocol: String, reply: JsonObject): String = when (protocol) {
        "chat" -> messageText(reply["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject)
        "responses" -> reply["output"]?.jsonArray.orEmpty().joinToString("") { output ->
            val item = output.jsonObject
            if (item["type"]?.jsonPrimitive?.contentOrNull in setOf(null, "message")) contentText(item["content"]) else ""
        }
        "anthropic" -> contentText(reply["content"])
        else -> ""
    }

    fun messageText(message: JsonObject?): String {
        val refusal = message?.get("refusal")
        if (refusal != null && refusal != JsonNull && refusal != JsonPrimitive("")) throw AssistantFailure("response_provider")
        val tools = message?.get("tool_calls")
        if ((tools != null && tools != JsonNull && tools.jsonArray.isNotEmpty()) ||
            message?.get("function_call").let { it != null && it != JsonNull }) throw AssistantFailure("response_incomplete")
        return contentText(message?.get("content"))
    }

    fun contentText(content: JsonElement?): String = when (content) {
        is JsonPrimitive -> if (content.isString) content.content else ""
        is JsonArray -> content.joinToString("") { block ->
            val item = block.jsonObject
            when (item["type"]?.jsonPrimitive?.contentOrNull) {
                "refusal" -> throw AssistantFailure("response_provider")
                null, "text", "output_text" -> (item["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                else -> ""
            }
        }
        else -> ""
    }
}

/** Shared SSE framing comes from JsAppStreams; this class only decodes provider events. */
internal class AssistantStreamDecoder(private val protocol: String) {
    private val output = StringBuilder()
    private val body = StringBuilder()
    private var streaming = false
    private var anthropicStop: String? = null
    var completed = false
        private set
    val text get() = output.toString()

    fun accept(event: String, data: String): Unit = checked {
        if (completed) return@checked
        if (event == "line") {
            if (data.length >= AssistantProtocol.MAX_RESPONSE - body.length) throw AssistantFailure("response_limit")
            body.append(data).append('\n'); return@checked
        }
        streaming = true
        if (event == "error") throw AssistantFailure("response_provider")
        if (data == "[DONE]") { require(protocol == "chat"); completed = true; return@checked }
        val reply = Json.parseToJsonElement(data).jsonObject
        checkError(reply)
        val type = reply["type"]?.jsonPrimitive?.contentOrNull ?: event
        if (type == "error") throw AssistantFailure("response_provider")
        var delta = ""
        var finalText: String? = null
        when (protocol) {
            "chat" -> reply["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.let { choice ->
                val finish = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
                stopReason(finish, setOf("stop"))
                delta = AssistantProtocol.messageText(choice["delta"]?.jsonObject)
                if (finish == "stop") {
                    // Some compatible gateways send the final message instead of delta.content.
                    choice["message"]?.jsonObject?.let { finalText = AssistantProtocol.messageText(it) }
                    completed = true
                }
            }
            "responses" -> when (type) {
                "response.output_text.delta" -> delta = reply["delta"]?.jsonPrimitive?.content.orEmpty()
                "response.completed" -> {
                    val response = reply.getValue("response").jsonObject
                    responseStatus(response)
                    // The completed response is authoritative, even if some deltas were omitted.
                    if (response["output"] != null) finalText = AssistantProtocol.fullText(protocol, response)
                    completed = true
                }
                "response.incomplete" -> throw AssistantFailure("response_incomplete")
                "response.failed", "response.refusal.delta", "response.refusal.done" -> throw AssistantFailure("response_provider")
            }
            "anthropic" -> when (type) {
                "content_block_start" -> {
                    val block = reply.getValue("content_block").jsonObject
                    if (block["type"]?.jsonPrimitive?.contentOrNull == "text") delta = block["text"]?.jsonPrimitive?.content.orEmpty()
                }
                "content_block_delta" -> {
                    val block = reply.getValue("delta").jsonObject
                    if (block["type"]?.jsonPrimitive?.content == "text_delta") delta = block["text"]?.jsonPrimitive?.content.orEmpty()
                }
                "message_delta" -> {
                    val reason = reply["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull
                    stopReason(reason, setOf("end_turn", "stop_sequence"))
                    if (reason != null) anthropicStop = reason
                }
                "message_stop" -> {
                    stopReason(anthropicStop, setOf("end_turn", "stop_sequence"), required = true)
                    completed = true
                }
            }
        }
        val canonical = finalText
        if (canonical != null) {
            if (canonical.length > AssistantProtocol.MAX_RESPONSE) throw AssistantFailure("response_limit")
            output.clear(); output.append(canonical)
        } else {
            if (delta.length > AssistantProtocol.MAX_RESPONSE - output.length) throw AssistantFailure("response_limit")
            output.append(delta)
        }
    }

    fun finish(): String = checked {
        if (streaming) {
            if (!completed) throw AssistantFailure("response_incomplete")
            return@checked text
        }
        if (body.isBlank()) throw AssistantFailure("response_incomplete")
        val reply = Json.parseToJsonElement(body.toString()).jsonObject
        checkError(reply)
        when (protocol) {
            "chat" -> stopReason(reply["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason")?.jsonPrimitive?.contentOrNull,
                setOf("stop"), required = true)
            "anthropic" -> stopReason(reply["stop_reason"]?.jsonPrimitive?.contentOrNull, setOf("end_turn", "stop_sequence"), required = true)
            "responses" -> responseStatus(reply)
        }
        AssistantProtocol.fullText(protocol, reply)
    }

    private fun responseStatus(reply: JsonObject) {
        checkError(reply)
        when (reply["status"]?.jsonPrimitive?.contentOrNull) {
            "completed" -> Unit
            "failed", "cancelled" -> throw AssistantFailure("response_provider")
            else -> throw AssistantFailure("response_incomplete")
        }
    }

    private fun stopReason(reason: String?, success: Set<String>, required: Boolean = false) {
        if (reason in success || (reason == null && !required)) return
        throw AssistantFailure(if (reason in setOf("content_filter", "refusal")) "response_provider" else "response_incomplete")
    }

    private fun checkError(reply: JsonObject) {
        if (reply["error"].let { it != null && it != JsonNull }) throw AssistantFailure("response_provider")
    }

    private inline fun <T> checked(block: () -> T): T = try { block() }
    catch (error: AssistantFailure) { throw error }
    catch (_: Exception) { throw AssistantFailure("response_format") }
}
