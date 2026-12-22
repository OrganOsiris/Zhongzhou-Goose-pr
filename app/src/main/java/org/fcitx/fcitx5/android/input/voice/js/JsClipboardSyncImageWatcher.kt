/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.fcitx.fcitx5.android.FcitxApplication
import java.util.Locale

/**
 * Accept/reject rules for the image events a clipboard-sync script may see.
 *
 * Only the newest MediaStore screenshot rows qualify, and only while their timestamp falls inside
 * the subscription window `[startedAt, now + FUTURE_TOLERANCE_MS]`. Kept apart from
 * [JsClipboardSyncImageWatcher] so the whole policy is testable without MediaStore.
 */
internal object JsClipboardSyncImageEvents {
    /** Tolerance for a row stamped slightly ahead of the wall clock (attachment semantics). */
    const val FUTURE_TOLERANCE_MS = 30_000L

    /** Dedupe cap; the oldest key is forgotten first, so memory cannot grow with the gallery. */
    const val MAX_HANDLED = 256

    private const val MAX_NAME_LENGTH = 255
    private const val MAX_MIME_LENGTH = 128
    private const val MAX_URI_LENGTH = 4096

    private val MARKERS = listOf(
        "screenshots",
        "screenshot",
        "screen_shot",
        "screen-shot",
        "截屏",
        "截图",
    )

    /** Case-insensitive screenshot marker match over the display name and its folder. */
    fun looksLikeScreenshot(displayName: String, relativePath: String = ""): Boolean {
        if (displayName.isBlank() && relativePath.isBlank()) return false
        val haystack = (displayName + "/" + relativePath).lowercase(Locale.ROOT)
        return MARKERS.any { marker -> marker in haystack }
    }

    /**
     * Whether one row may become an event: an image MIME type, a screenshot-looking name, and a
     * timestamp inside `[startedAtMs, nowMs + FUTURE_TOLERANCE_MS]`. Anything captured before the
     * subscription is never replayed.
     */
    fun shouldEmit(
        displayName: String,
        mimeType: String,
        addedAtMs: Long,
        startedAtMs: Long,
        nowMs: Long,
        relativePath: String = "",
    ): Boolean {
        if (addedAtMs <= 0L) return false
        if (!mimeType.startsWith("image/", ignoreCase = true)) return false
        if (addedAtMs < startedAtMs) return false
        if (addedAtMs > nowMs + FUTURE_TOLERANCE_MS) return false
        return looksLikeScreenshot(displayName, relativePath)
    }

    /** The script-facing event, or null when the row must not be advertised. */
    fun toEvent(
        uri: String,
        displayName: String,
        mimeType: String,
        timestampMs: Long,
        startedAtMs: Long,
        nowMs: Long,
        relativePath: String = "",
    ): JsonObject? {
        if (!uri.startsWith("content://", ignoreCase = true)) return null
        if (uri.length > MAX_URI_LENGTH) return null
        if (!shouldEmit(displayName, mimeType, timestampMs, startedAtMs, nowMs, relativePath)) return null
        return buildJsonObject {
            put("type", "image")
            put("uri", uri)
            put("displayName", leafName(displayName))
            put("mimeType", mimeType.take(MAX_MIME_LENGTH))
            put("timestamp", timestampMs)
        }
    }

    fun key(uri: String, timestampMs: Long): String = uri + "|" + timestampMs

    /** Bounded insertion-order dedupe; call with the caller monitor held. */
    fun remember(handled: LinkedHashSet<String>, key: String, limit: Int = MAX_HANDLED): Boolean {
        if (!handled.add(key)) return false
        while (handled.size > limit) {
            val oldest = handled.firstOrNull() ?: break
            handled.remove(oldest)
        }
        return true
    }

    /** Keeps the leaf name only, so no directory can leak into an event. */
    private fun leafName(raw: String): String = raw.substringAfterLast("/").take(MAX_NAME_LENGTH)
}

/**
 * Watches MediaStore for newly captured screenshots and reports them to one clipboard-sync
 * session as inert descriptions (content URI, display name, MIME type, timestamp).
 *
 * The watcher never opens the image and never reads [MediaStore.Images.Media.DATA], so neither
 * pixels nor a filesystem path can reach a script. Queries run on an IO dispatcher only: the
 * change observer posts a coalesced follow-up to the main thread and the periodic poll uses a
 * coroutine delay. [stop] unregisters the observer, cancels the poll and the in-flight query, and
 * bumps [generation] so a batch that was already queued is dropped instead of delivered.
 */
internal class JsClipboardSyncImageWatcher(
    private val context: Context = FcitxApplication.getInstance(),
    private val now: () -> Long = { System.currentTimeMillis() },
) : JsClipboardSyncMediaWatcherAdapter {
    /** One MediaStore row reduced to the fields this watcher is allowed to look at. */
    internal data class ImageRow(
        /** `content://media/...` URI; never a filesystem path. */
        val uri: String,
        val displayName: String,
        val mimeType: String,
        /** Row timestamp in milliseconds since the epoch. */
        val timestampMs: Long,
        /** Folder relative path (API 29+); consulted only for the screenshot marker. */
        val relativePath: String = "",
    )

    /** Newest candidate rows. Production queries MediaStore; unit tests substitute. */
    internal interface RowSource {
        fun recent(startedAtMs: Long, nowMs: Long): List<ImageRow>
    }

    internal companion object {
        /** Newest rows inspected per query; the gallery is never walked in full. */
        const val QUERY_LIMIT = 5

        /** Coalescing delay between an observer callback and its follow-up query. */
        const val DEBOUNCE_MS = 500L

        /** Periodic fallback poll; a screenshot does not always produce an observer callback. */
        const val POLL_INTERVAL_MS = 5_000L

        /** The manifest permission that allows reading images at this API level. */
        fun requiredImagePermission(sdkInt: Int): String =
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val handled = LinkedHashSet<String>()

    /** Replaceable in unit tests; the production value queries MediaStore. */
    internal var rowSource: RowSource = MediaStoreRowSource(context)

    /** Replaceable in unit tests; the production value checks the runtime permission. */
    internal var permissionProbe: () -> Boolean = { hasImageReadPermission(context) }

    /** Replaceable in unit tests so a query can run on the calling thread. */
    internal var queryDispatcher: CoroutineDispatcher = Dispatchers.IO

    // Written on the main thread, read by the query coroutines on the IO dispatcher.
    @Volatile
    private var running = false

    /** Bumped by [start] and [stop]; a batch from an older generation is never delivered. */
    @Volatile
    private var generation = 0L

    @Volatile
    private var startedAtMs = 0L

    @Volatile
    private var listener: ((List<JsonObject>) -> Unit)? = null

    private var pendingQuery = false
    private var pollJob: Job? = null
    private var scope: CoroutineScope? = null

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            onMediaStoreChanged()
        }

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            onMediaStoreChanged()
        }
    }

    /**
     * Starts watching and keeps [onEvents] as the only callback.
     *
     * Returns false, retaining no callback and registering nothing, when the image read permission
     * is missing or when the content observer cannot be registered. A second call while running
     * is a no-op that keeps the current subscription.
     */
    override fun start(onEvents: (List<JsonObject>) -> Unit): Boolean {
        if (running) return true
        val permitted = runCatching { permissionProbe() }.getOrDefault(false)
        if (!permitted) return false
        val registeredNow = runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                observer,
            )
            true
        }.getOrDefault(false)
        if (!registeredNow) return false
        // MediaStore stamps rows with whole seconds, so the baseline is aligned down to its own
        // second; otherwise a screenshot taken right after start() would be filtered as "old".
        startedAtMs = now().let { value -> value / 1000L * 1000L }
        synchronized(lock) { handled.clear() }
        listener = onEvents
        generation += 1
        val token = generation
        scope = CoroutineScope(SupervisorJob() + queryDispatcher)
        running = true
        schedulePeriodicQuery(token)
        onMediaStoreChanged()
        return true
    }

    /**
     * Idempotent stop: unregisters the observer, drops queued main-thread work, cancels the poll
     * and the in-flight query, and forgets every dedupe key. No event is delivered afterwards.
     */
    override fun stop() {
        val wasRunning = running
        running = false
        generation += 1
        listener = null
        pendingQuery = false
        handler.removeCallbacksAndMessages(null)
        if (wasRunning) {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
        pollJob?.cancel()
        pollJob = null
        scope?.coroutineContext?.cancelChildren()
        scope?.cancel()
        scope = null
        synchronized(lock) { handled.clear() }
    }

    internal fun isActive(): Boolean = running

    /**
     * Entry point of the change observer and the deterministic seam used by unit tests.
     *
     * Only posts to the main thread; the MediaStore query itself always runs off it.
     */
    internal fun onMediaStoreChanged() {
        if (!running) return
        if (pendingQuery) return
        pendingQuery = true
        val token = generation
        handler.postDelayed({
            pendingQuery = false
            if (!running || token != generation) return@postDelayed
            launchQuery(token)
        }, DEBOUNCE_MS)
    }

    private fun schedulePeriodicQuery(token: Long) {
        val current = scope ?: return
        pollJob?.cancel()
        pollJob = current.launch {
            while (true) {
                delay(POLL_INTERVAL_MS)
                if (!running || token != generation) break
                launchQuery(token)
            }
        }
    }

    /** Runs one MediaStore query off the main thread and posts the filtered batch back to it. */
    private fun launchQuery(token: Long) {
        val current = scope ?: return
        current.launch {
            if (!running || token != generation) return@launch
            val start = startedAtMs
            val at = now()
            val rows = runCatching { rowSource.recent(start, at) }.getOrDefault(emptyList())
            if (!running || token != generation) return@launch
            val events = eventsFor(rows, start, at)
            if (events.isEmpty()) return@launch
            handler.post { deliver(token, events) }
        }
    }

    /**
     * Filters candidate rows into events and claims their dedupe keys. Pure apart from that
     * bookkeeping, so the versioned accept/reject policy is testable without MediaStore.
     */
    internal fun eventsFor(rows: List<ImageRow>, startedAtMs: Long, nowMs: Long): List<JsonObject> {
        val events = mutableListOf<JsonObject>()
        synchronized(lock) {
            for (row in rows.take(QUERY_LIMIT)) {
                val event = JsClipboardSyncImageEvents.toEvent(
                    uri = row.uri,
                    displayName = row.displayName,
                    mimeType = row.mimeType,
                    timestampMs = row.timestampMs,
                    startedAtMs = startedAtMs,
                    nowMs = nowMs,
                    relativePath = row.relativePath,
                ) ?: continue
                val key = JsClipboardSyncImageEvents.key(row.uri, row.timestampMs)
                if (!JsClipboardSyncImageEvents.remember(handled, key)) continue
                events += event
            }
        }
        return events
    }

    /** Last gate before the host callback: a stopped watcher delivers nothing. */
    private fun deliver(token: Long, events: List<JsonObject>) {
        if (!running || token != generation) return
        val callback = listener ?: return
        runCatching { callback(events) }
    }

    /** Thin MediaStore wrapper: it only maps rows, every accept rule lives above. */
    private class MediaStoreRowSource(private val context: Context) : RowSource {
        override fun recent(startedAtMs: Long, nowMs: Long): List<ImageRow> {
            if (!hasImageReadPermission(context)) return emptyList()
            val projection = mutableListOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED,
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Images.Media.RELATIVE_PATH)
                    add(MediaStore.Images.Media.IS_PENDING)
                }
            }.toTypedArray()
            val mapped = mutableListOf<ImageRow>()
            runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    MediaStore.Images.Media.DATE_ADDED + " DESC",
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                    val nameIndex = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                    val mimeIndex = cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                    val addedIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                    val modifiedIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)
                    val pathIndex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                    } else {
                        -1
                    }
                    val pendingIndex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                    } else {
                        -1
                    }
                    if (idIndex < 0 || addedIndex < 0) return@use
                    var inspected = 0
                    while (inspected < QUERY_LIMIT && cursor.moveToNext()) {
                        inspected += 1
                        if (pendingIndex >= 0 && cursor.getInt(pendingIndex) != 0) continue
                        val addedSeconds = cursor.getLong(addedIndex)
                        val modifiedSeconds =
                            if (modifiedIndex >= 0) cursor.getLong(modifiedIndex) else 0L
                        val seconds = maxOf(addedSeconds, modifiedSeconds)
                        if (seconds <= 0L) continue
                        val id = cursor.getLong(idIndex)
                        val uri = ContentUris
                            .withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                            .toString()
                        mapped += ImageRow(
                            uri = uri,
                            displayName = if (nameIndex >= 0) {
                                cursor.getString(nameIndex).orEmpty()
                            } else {
                                ""
                            },
                            mimeType = if (mimeIndex >= 0) {
                                cursor.getString(mimeIndex).orEmpty()
                            } else {
                                ""
                            },
                            timestampMs = seconds * 1000L,
                            relativePath = if (pathIndex >= 0) {
                                cursor.getString(pathIndex).orEmpty()
                            } else {
                                ""
                            },
                        )
                    }
                }
            }
            return mapped
        }
    }
}

/** Reads only the image permission for the running API level; nothing is logged. */
private fun hasImageReadPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val permission = JsClipboardSyncImageWatcher.requiredImagePermission(Build.VERSION.SDK_INT)
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
