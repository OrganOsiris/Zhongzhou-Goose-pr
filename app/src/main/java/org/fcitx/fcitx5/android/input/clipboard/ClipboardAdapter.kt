/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.graphics.Bitmap
import android.graphics.PointF
import android.content.Context
import android.net.Uri
import android.util.LruCache
import android.util.Patterns
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewConfiguration
import androidx.core.net.toUri
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardKeywordType
import org.fcitx.fcitx5.android.data.clipboard.ClipboardKeywords
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.popup.ThemedPopupMenu
import org.fcitx.fcitx5.android.utils.loadThumbnailBitmap
import org.fcitx.fcitx5.android.utils.queryFileName
import kotlin.math.abs
import kotlin.math.min

abstract class ClipboardAdapter(
    private val theme: Theme,
    private val entryRadius: Float,
    private val maskSensitive: Boolean,
    private val colors: ClipboardColors = ClipboardColors.keyboard(theme),
    private val onStartPinnedDrag: ((ViewHolder) -> Boolean)? = null,
    private val menuColors: ThemedPopupMenu.Colors = ThemedPopupMenu.Colors(
        background = theme.backgroundColor,
        text = theme.keyTextColor,
        highlight = theme.keyPressHighlightColor,
    ),
) : PagingDataAdapter<ClipboardEntry, ClipboardAdapter.ViewHolder>(diffCallback) {

    companion object {
        private val thumbnailCache = object : LruCache<String, Bitmap>(24) {}
        private val cnMainlandMobilePattern = Regex("^1[3-9]\\d{9}$")

        private val diffCallback = object : DiffUtil.ItemCallback<ClipboardEntry>() {
            override fun areItemsTheSame(
                oldItem: ClipboardEntry,
                newItem: ClipboardEntry
            ): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(
                oldItem: ClipboardEntry,
                newItem: ClipboardEntry
            ): Boolean {
                return oldItem == newItem
            }
        }

        /**
         * excerpt text to show on ClipboardEntryUi, to reduce render time of very long text
         * @param str text to excerpt
         * @param mask mask text content with "•"
         * @param lines max output lines
         * @param chars max chars per output line
         */
        fun excerptText(
            str: String,
            mask: Boolean = false,
            lines: Int = 4,
            chars: Int = 128
        ): String = buildString {
            val length = str.length
            var lineBreak = -1
            for (i in 1..lines) {
                val start = lineBreak + 1   // skip previous '\n'
                val excerptEnd = min(start + chars, length)
                lineBreak = str.indexOf('\n', start)
                if (lineBreak < 0) {
                    // no line breaks remaining, substring to end of text
                    if (mask) {
                        append(ClipboardEntry.BULLET.repeat(excerptEnd - start))
                    } else {
                        append(str.substring(start, excerptEnd))
                    }
                    break
                } else {
                    val end = min(excerptEnd, lineBreak)
                    // append one line exactly
                    if (mask) {
                        append(ClipboardEntry.BULLET.repeat(end - start))
                    } else {
                        appendLine(str.substring(start, end))
                    }
                }
            }
        }

        /**
         * Label for a URI entry in the clipboard list.
         *
         * Entries may point at another app's URI (staging failed and the original URI was kept,
         * or clipboard sync imported it). Its provider can be unexported, have a revoked grant,
         * or be dead; querying it throws `SecurityException` instead of returning null. This runs
         * on the main thread in [onBindViewHolder], so degrade to the URI's last path segment.
         */
        internal fun compactUriLabel(context: Context, entry: ClipboardEntry): String {
            if (entry.type.startsWith("image/")) return ""
            val uri = runCatching { Uri.parse(entry.text) }.getOrNull()
            val fileName = uri?.let { resolveUriFileName(context, it) }
            return if (fileName.isNullOrBlank()) {
                context.getString(R.string.clipboard_entry_file)
            } else {
                context.getString(R.string.clipboard_entry_file_named, fileName)
            }
        }

        internal fun resolveUriFileName(context: Context, uri: Uri): String? {
            return when (uri.scheme) {
                "content" -> safeQueryFileName(context, uri) ?: uri.lastPathSegment ?: uri.path
                "file" -> uri.lastPathSegment ?: uri.path
                else -> uri.lastPathSegment ?: uri.path
            }?.let { Uri.decode(it).substringAfterLast('/').substringAfterLast(':') }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        private fun safeQueryFileName(context: Context, uri: Uri): String? =
            try {
                context.contentResolver.queryFileName(uri)
            } catch (e: Exception) {
                // Provider not exported / grant revoked / process dead: never let this escape
                // the RecyclerView binding path.
                null
            }
    }

    private var popupMenu: ThemedPopupMenu? = null
    private var extractPopup: ClipboardExtractPopup? = null

    internal data class PinnedMove(val id: Int, val adjacentId: Int, val after: Boolean)

    private class Drag(val id: Int, val originalPosition: Int, val order: MutableList<Int>) {
        var move: PinnedMove? = null
        var released = false
    }

    private var drag: Drag? = null

    init {
        addOnPagesUpdatedListener { clearDragPreview() }
    }

    class ViewHolder(val entryUi: ClipboardEntryUi) : RecyclerView.ViewHolder(entryUi.root) {
        var thumbnailJob: Job? = null
        var boundThumbnailKey: String? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ClipboardEntryUi(parent.context, theme, entryRadius, colors))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(pagingPosition(position)) ?: return
        with(holder.entryUi) {
            root.tag = entry.id
            val displayText = if (entry.isUriEntry()) {
                ClipboardAdapter.compactUriLabel(ctx, entry)
            } else {
                excerptText(entry.text, entry.sensitive && maskSensitive)
            }
            val linkUri = entry.openableLinkUri()
            val searchQuery = entry.searchableQuery()
            val dialNumber = entry.dialableCnMobileNumber()
            val splittableText = entry.splittableText()
            val thumbnailKey = entry.imagePreviewKey()
            val cachedThumbnail = thumbnailKey?.let { thumbnailCache.get(it) }
            holder.thumbnailJob?.cancel()
            holder.boundThumbnailKey = thumbnailKey
            setEntry(displayText, entry.pinned, cachedThumbnail)
            if (thumbnailKey != null && cachedThumbnail == null) {
                holder.thumbnailJob = scope.launch {
                    val bitmap = entry.loadThumbnailBitmap(ctx)
                    if (bitmap != null) {
                        thumbnailCache.put(thumbnailKey, bitmap)
                    }
                    if (holder.boundThumbnailKey == thumbnailKey) {
                        holder.entryUi.setEntry(displayText, entry.pinned, bitmap)
                    }
                }
            }
            fun showMenu() {
                showEntryMenu(
                    anchor = root,
                    entry = entry,
                    linkUri = linkUri,
                    searchQuery = searchQuery,
                    dialNumber = dialNumber,
                    splittableText = splittableText
                )
            }
            root.setOnClickListener {
                if (entry.isUriEntry()) showMenu() else onPaste(entry)
            }
            val startDrag = onStartPinnedDrag
            if (entry.pinned && startDrag != null) {
                bindPinnedDrag(holder, startDrag, ::showMenu)
            } else {
                root.setOnTouchListener(null)
                root.setOnLongClickListener { showMenu(); true }
            }
        }
    }

    private fun bindPinnedDrag(holder: ViewHolder, startDrag: (ViewHolder) -> Boolean, showMenu: () -> Unit) {
        val root = holder.entryUi.root
        val touchSlop = ViewConfiguration.get(root.context).scaledTouchSlop
        var down: PointF? = null
        var held = false
        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = PointF(event.x, event.y)
                    held = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val origin = down
                    if (held && origin != null &&
                        (abs(event.x - origin.x) > touchSlop || abs(event.y - origin.y) > touchSlop)
                    ) {
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        if (startDrag(holder)) {
                            held = false
                            down = null
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (held && event.actionMasked == MotionEvent.ACTION_UP &&
                        event.flags and MotionEvent.FLAG_CANCELED == 0
                    ) showMenu()
                    held = false
                    down = null
                }
            }
            false
        }
        root.setOnLongClickListener {
            if (down == null) {
                showMenu()
            } else {
                // A stationary long press opens the existing menu on release.
                // A moving finger hands the same touch sequence to ItemTouchHelper.
                held = true
                root.parent?.requestDisallowInterceptTouchEvent(true)
            }
            true
        }
    }

    private fun showEntryMenu(
        anchor: android.view.View,
        entry: ClipboardEntry,
        linkUri: Uri?,
        searchQuery: String?,
        dialNumber: String?,
        splittableText: String?,
    ) {
        val context = anchor.context
        val isUriEntry = entry.isUriEntry()
        val imageUri = entry.viewableImageUri()
        val items = buildList {
            if (!isUriEntry) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(android.R.string.paste),
                    onClick = { onPaste(entry) },
                    iconRes = R.drawable.ic_baseline_content_paste_24
                ))
            }
            if (entry.pinned) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.remove_from_favorites),
                    onClick = { onUnpin(entry.id) },
                    iconRes = R.drawable.ic_outline_push_pin_24
                ))
            } else {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.add_to_favorites),
                    onClick = { onPin(entry.id) },
                    iconRes = R.drawable.ic_baseline_push_pin_24
                ))
            }
            if (!isUriEntry) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.edit),
                    onClick = { onEdit(entry.id) },
                    iconRes = R.drawable.ic_baseline_edit_24
                ))
            } else if (imageUri == null) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.open_link),
                    onClick = { onOpenFile(entry) },
                    iconRes = R.drawable.ic_baseline_language_24
                ))
            }
            add(ThemedPopupMenu.Item.Action(
                label = context.getString(R.string.share),
                onClick = { onShare(entry) },
                iconRes = R.drawable.ic_baseline_share_24
            ))
            if (shouldShowUpload(entry)) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.upload),
                    onClick = { onUpload(entry) },
                    iconRes = R.drawable.ic_baseline_send_24
                ))
            }
            if (splittableText != null) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.split_words),
                    onClick = { onSplitText(splittableText) },
                    iconRes = R.drawable.ic_baseline_spellcheck_24
                ))
            }
            if (!isUriEntry && mayContainClipboardKeyword(entry.text)) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.clipboard_extract),
                    onClick = { extractAndShowPopup(anchor, entry) },
                    iconRes = R.drawable.ic_baseline_filter_list_24
                ))
            }
            imageUri?.let { uri ->
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.view_image),
                    onClick = { onViewImage(uri) },
                    iconRes = R.drawable.ic_baseline_image_24
                ))
            }
            if (linkUri != null) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.open_link),
                    onClick = { onOpenLink(linkUri) },
                    iconRes = R.drawable.ic_baseline_language_24
                ))
            }
            if (searchQuery != null) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.search),
                    onClick = { onSearch(searchQuery) },
                    iconRes = R.drawable.ic_baseline_search_24
                ))
            }
            if (dialNumber != null) {
                add(ThemedPopupMenu.Item.Action(
                    label = context.getString(R.string.dial),
                    onClick = { onDial(dialNumber) },
                    iconRes = R.drawable.ic_baseline_call_24
                ))
            }
            add(ThemedPopupMenu.Item.Action(
                label = context.getString(R.string.delete),
                onClick = { onDelete(entry.id) },
                iconRes = R.drawable.ic_baseline_delete_24
            ))
        }
        lateinit var popup: ThemedPopupMenu
        popup = ThemedPopupMenu(
            context = context,
            theme = theme,
            preserveEditorFocus = true,
            onDismiss = { if (popupMenu === popup) popupMenu = null },
            colors = menuColors,
        )
        popupMenu?.dismiss()
        popupMenu = popup
        popup.show(anchor, items)
    }

    private fun extractAndShowPopup(anchor: android.view.View, entry: ClipboardEntry) {
        scope.launch(Dispatchers.Default) {
            val keywords = ClipboardKeywords.extract(entry.text)
            launch(Dispatchers.Main.immediate) {
                if (!anchor.isAttachedToWindow || anchor.tag != entry.id || keywords.isEmpty()) return@launch
                showExtractPopup(anchor, entry, keywords)
            }
        }
    }

    private fun mayContainClipboardKeyword(text: String): Boolean =
        text.any { it.isDigit() || it == '@' || it == '.' || it == ':' || it == '+' || it == '-' }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.thumbnailJob?.cancel()
        holder.thumbnailJob = null
        holder.boundThumbnailKey = null
        super.onViewRecycled(holder)
    }

    private fun pagingPosition(position: Int) = drag?.order?.getOrNull(position) ?: position

    fun getEntryAt(position: Int): ClipboardEntry? =
        pagingPosition(position).takeIf { it in 0 until itemCount }?.let(::peek)

    internal fun beginPinnedDrag(position: Int): Boolean {
        if (drag != null) return false
        val entry = getEntryAt(position)?.takeIf { it.pinned } ?: return false
        popupMenu?.dismiss()
        drag = Drag(entry.id, position, MutableList(itemCount) { it })
        return true
    }

    internal fun movePinnedDrag(from: Int, to: Int): Boolean {
        val current = drag?.takeUnless { it.released } ?: return false
        if (from == to || getEntryAt(from)?.id != current.id) return false
        val adjacent = getEntryAt(to)?.takeIf { it.pinned } ?: return false
        current.order.add(to, current.order.removeAt(from))
        current.move = if (to == current.originalPosition) null else PinnedMove(current.id, adjacent.id, from < to)
        notifyItemMoved(from, to)
        return true
    }

    internal fun finishPinnedDrag(commit: Boolean): PinnedMove? {
        val current = drag?.takeUnless { it.released } ?: return null
        val move = current.move.takeIf { commit }
        if (move == null) clearDragPreview() else current.released = true
        return move
    }

    internal fun clearDragPreview(expectedMove: PinnedMove? = null) {
        val current = drag ?: return
        if (expectedMove != null && current.move !== expectedMove) return
        drag = null
        if (current.move != null) {
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }
    }

    fun onDetached() {
        clearDragPreview()
        scope.cancel()
        popupMenu?.dismiss()
        popupMenu = null
        extractPopup?.dismiss()
        extractPopup = null
    }

    /** 打开“提取”面板；面板里点一项直接上屏，另一个按钮复制全部结果。 */
    private fun showExtractPopup(
        anchor: android.view.View,
        entry: ClipboardEntry,
        keywords: Map<ClipboardKeywordType, List<String>>
    ) {
        popupMenu?.dismiss()
        extractPopup?.dismiss()
        lateinit var popup: ClipboardExtractPopup
        popup = ClipboardExtractPopup(
            anchor = anchor,
            keywords = keywords,
            maskValues = entry.sensitive && maskSensitive,
            colors = colors,
            onPick = { value -> onPaste(entry.copy(text = value)) },
            onCopyAll = {
                val copyOrder = listOf(
                    ClipboardKeywordType.Url,
                    ClipboardKeywordType.Email,
                    ClipboardKeywordType.Ip,
                    ClipboardKeywordType.Phone,
                    ClipboardKeywordType.Number,
                )
                onCopyText(
                    copyOrder.flatMap { keywords[it].orEmpty() }.joinToString("\n"),
                    entry.sensitive,
                )
            },
            onDismiss = { if (extractPopup === popup) extractPopup = null },
        )
        extractPopup = popup
        if (!popup.show()) extractPopup = null
    }

    abstract fun onPaste(entry: ClipboardEntry)

    abstract fun onPin(id: Int)

    abstract fun onUnpin(id: Int)

    abstract fun onEdit(id: Int)

    abstract fun onOpenFile(entry: ClipboardEntry)

    abstract fun onShare(entry: ClipboardEntry)

    open fun shouldShowUpload(entry: ClipboardEntry): Boolean = false

    open fun onUpload(entry: ClipboardEntry) = Unit

    abstract fun onSplitText(text: String)

    abstract fun onSearch(query: String)

    abstract fun onDial(number: String)

    abstract fun onOpenLink(uri: Uri)

    abstract fun onViewImage(uri: Uri)

    abstract fun onDelete(id: Int)

    /** 把“提取”面板里的结果写回系统剪贴板。 */
    open fun onCopyText(text: String, sensitive: Boolean) = Unit

    private fun ClipboardEntry.openableLinkUri(): Uri? {
        if (isUriEntry()) return null
        val raw = text.trim()
        if (raw.isEmpty()) return null
        val direct = runCatching { raw.toUri() }.getOrNull()
        if (direct != null &&
            direct.scheme?.lowercase() in setOf("http", "https") &&
            !direct.host.isNullOrBlank()
        ) {
            return direct
        }
        return if (!raw.contains('\n') && Patterns.WEB_URL.matcher(raw).matches()) {
            "https://$raw".toUri()
        } else {
            null
        }
    }

    private fun ClipboardEntry.searchableQuery(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        return raw.takeIf { it.isNotEmpty() }
    }

    private fun ClipboardEntry.splittableText(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        // Upper bound as well as lower: the tokenizer truncates at MAX_TOKENIZE_LENGTH, so
        // offering "split" on a much longer entry would silently only split its beginning.
        return raw.takeIf {
            it.length > 10 && it.length <= ClipboardTextTokenizer.MAX_TOKENIZE_LENGTH
        }
    }

    private fun ClipboardEntry.dialableCnMobileNumber(): String? {
        if (isUriEntry()) return null
        val raw = text.trim()
        if (raw.isEmpty() || raw.contains('\n')) return null
        val compact = raw
            .replace(" ", "")
            .replace("-", "")
            .replace("(", "")
            .replace(")", "")
            .replace("（", "")
            .replace("）", "")
        val normalized = when {
            compact.startsWith("+86") -> compact.removePrefix("+86")
            compact.startsWith("86") && compact.length > 11 -> compact.removePrefix("86")
            else -> compact
        }
        if (!normalized.all { it.isDigit() }) return null
        return normalized.takeIf { cnMainlandMobilePattern.matches(it) }
    }

    private fun ClipboardEntry.imagePreviewKey(): String? {
        return if (isUriEntry() && type.startsWith("image/")) text else null
    }

    private fun ClipboardEntry.viewableImageUri(): Uri? {
        if (!isUriEntry() || !type.startsWith("image/")) return null
        return runCatching { Uri.parse(text) }.getOrNull()
    }

}
