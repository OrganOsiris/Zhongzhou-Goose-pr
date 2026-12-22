/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Cookies are opt-in, bounded and scoped to one active App session. */
internal class JsAppSessionCookies : CookieJar {
    private val stored = LinkedHashMap<Triple<String, String, String>, Cookie>()
    private var closed = false

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (closed) return
        val now = System.currentTimeMillis()
        stored.entries.removeAll { it.value.expiresAt <= now }
        for (cookie in cookies) {
            val key = Triple(cookie.name, cookie.domain, cookie.path)
            stored.remove(key)
            if (cookie.expiresAt > now && cookie.toString().length <= 4096) stored[key] = cookie
        }
        while (stored.size > 64) stored.remove(stored.keys.first())
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (closed) return emptyList()
        val now = System.currentTimeMillis()
        stored.entries.removeAll { it.value.expiresAt <= now }
        return stored.values.filter { it.matches(url) }.sortedByDescending { it.path.length }
    }

    @Synchronized
    fun close() {
        closed = true
        stored.clear()
    }
}

/** One bounded request, with native credential injection and no redirects. */
internal class JsAppHttp(
    private val checkUrl: (String) -> HttpUrl,
    private val secret: (String) -> String?,
    client: OkHttpClient = CLIENT,
    private val sessionCookies: JsAppSessionCookies? = null,
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val sessionClient = sessionCookies?.let { this.client.newBuilder().cookieJar(it).build() }
    suspend fun request(options: JsonObject): String {
        val url = options.text("url")
        require(url.startsWith("https://", ignoreCase = true)) { "HTTPS is required" }
        val destination = checkUrl(url)
        val timeout = options["timeoutMs"]?.let { (it as? JsonPrimitive)?.longOrNull
            ?: error("Invalid HTTP timeout") } ?: 60_000L
        require(timeout in 1..60_000L) { "Invalid HTTP timeout" }
        val aiEventStream = (options["aiEventStream"] as? JsonPrimitive)?.booleanOrNull == true
        val method = options.text("method").ifBlank { "GET" }.uppercase()
        require(method in setOf("GET", "POST", "PUT", "PATCH", "DELETE")) { "Unsupported HTTP method" }
        val useSessionCookies = options["sessionCookies"]?.let {
            (it as? JsonPrimitive)?.booleanOrNull ?: error("Invalid session cookie option")
        } ?: false
        val requestClient = if (useSessionCookies) requireNotNull(sessionClient) {
            "Session cookies are unavailable"
        } else client
        val body = options.text("body")
        val bodyBase64 = options.text("bodyBase64")
        require(body.isEmpty() || bodyBase64.isEmpty()) { "Only one HTTP body format is allowed" }
        val bodyBytes = if (bodyBase64.isEmpty()) {
            body.toByteArray(Charsets.UTF_8).also {
                require(it.size <= MAX_REQUEST_BYTES) { "Request body is too large" }
            }
        } else decodeBase64(bodyBase64)

        val extra = options["headers"] as? JsonObject ?: JsonObject(emptyMap())
        val contentType = extra.entries.firstOrNull { it.key.equals("Content-Type", true) }
            ?.value?.jsonPrimitive?.content ?: "application/json"
        val credential = options.text("credential")
        val headers = JsVoiceHeaders.build(credential,
            if (credential.isBlank()) null else secret(credential),
            options.text("authHeader"), options.text("authPrefix"),
            JsonObject(extra.filterKeys { !it.equals("Content-Type", true) }).toString(), options.text("authUsername"))
        val request = Request.Builder().url(destination)
            .method(method, if (method == "GET") null else bodyBytes.toRequestBody(contentType.toMediaType()))
            .apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return suspendCancellableCoroutine { continuation ->
            // Credentials may involve storage/keystore work; grants can change during it.
            check(checkUrl(url) == destination) { "Endpoint changed before sending" }
            val call = requestClient.newCall(request)
            call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            val source = it.body?.source()
                            val mediaType = it.header("Content-Type")?.substringBefore(';')?.trim()
                            val responseBase64 = options["responseBase64"]?.let { value ->
                                (value as? JsonPrimitive)?.booleanOrNull ?: error("Invalid responseBase64 option")
                            } ?: false
                            val responseLimit = if (responseBase64) MAX_MEDIA_BYTES else JsVoiceRuntime.RESPONSE_BYTES
                            val responseText = if (source == null) ""
                            else if (responseBase64) {
                                source.request(responseLimit.toLong() + 1)
                                require(source.buffer.size <= responseLimit) { "Response is too large" }
                                Base64.getEncoder().encodeToString(source.readByteArray())
                            } else if (aiEventStream && it.isSuccessful && mediaType.equals("text/event-stream", true)) {
                                readAiEvents(source)
                            } else {
                                source.request(JsVoiceRuntime.RESPONSE_BYTES.toLong() + 1)
                                require(source.buffer.size <= JsVoiceRuntime.RESPONSE_BYTES) { "Response is too large" }
                                source.readUtf8()
                            }
                            buildJsonObject {
                                put("status", it.code)
                                put("ok", it.isSuccessful)
                                put("headers", buildJsonObject {
                                    it.headers.names().forEach { name ->
                                        // Never expose a credential echoed in a response header.
                                        if (!name.equals("Set-Cookie", true) && name.lowercase() !in headers.keys.map(String::lowercase))
                                            put(name, it.header(name).orEmpty())
                                    }
                                })
                                put("body", responseText)
                            }.toString()
                        }
                    }
                    if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
    }
    private fun decodeBase64(value: String): ByteArray {
        val maxChars = ((MAX_MEDIA_BYTES.toLong() + 2) / 3) * 4
        require(value.length.toLong() <= maxChars && value.all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=" }) {
            "Invalid or oversized base64 request body"
        }
        val bytes = try { Base64.getDecoder().decode(value) } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 request body", error)
        }
        require(bytes.size <= MAX_MEDIA_BYTES) { "Request body is too large" }
        return bytes
    }

    // Keep the original SSE bytes, including comments and delimiters.
    private fun readAiEvents(source: okio.BufferedSource): String {
        val body = okio.Buffer()
        val reader = JsAppStreams.SseLineReader(source, body)
        var event = ""
        val data = StringBuilder()
        while (true) {
            val line = reader.readLine() ?: break
            when (line.substringBefore(':')) {
                "event" -> event = line.substringAfter(':', "").trim()
                "data" -> data.appendLine(line.substringAfter(':', "").removePrefix(" "))
                "" -> if (line.isEmpty()) {
                    val payload = data.toString().trim()
                    if (event == "response.completed" || payload == "[DONE]") break
                    if (payload.startsWith('{') && payload.contains("response.completed")) {
                        val obj = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                        if ((obj?.get("type") as? JsonPrimitive)?.contentOrNull == "response.completed") break
                    }
                    event = ""
                    data.clear()
                }
            }
        }
        return body.readUtf8()
    }

    companion object {
        private const val MAX_REQUEST_BYTES = 1024 * 1024
        private const val MAX_MEDIA_BYTES = 20 * 1024 * 1024
        internal val CLIENT = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(60, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()
    }
}

internal fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
