/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.appcompat.R as AppCompatR
import com.google.android.material.R as MaterialR
import com.google.android.material.textview.MaterialTextView
import org.fcitx.fcitx5.android.ui.main.settings.assistant.AssistantSyntaxHighlighter.Kind
import org.fcitx.fcitx5.android.ui.main.settings.assistant.AssistantSyntaxHighlighter.Tone
import org.fcitx.fcitx5.android.utils.settingsColor
import java.net.URI

/** Read-only Markdown for the already themed assistant context; never interprets HTML or fetches media. */
internal class AssistantMarkdownView(context: Context) : LinearLayout(context) {
    private val bodyTextColor = context.settingsColor(MaterialR.attr.colorOnSurface)
    private val codeSurface = context.settingsColor(MaterialR.attr.colorSurfaceContainerHigh)
    private val secondary = context.settingsColor(MaterialR.attr.colorSecondaryContainer)
    private val onSecondary = context.settingsColor(MaterialR.attr.colorOnSecondaryContainer)
    private val outline = context.settingsColor(MaterialR.attr.colorOutlineVariant)
    private val linkColor = context.settingsColor(AppCompatR.attr.colorPrimary)
    private val syntaxPalette by lazy { SyntaxPalette(codeSurface, bodyTextColor) }
    private var textViews = 0
    private var inlineTokens = 0

    init {
        orientation = VERTICAL
    }

    fun setMarkdown(source: String) {
        reset()
        val lines = Lines(bounded(source))
        while (lines.peek() != null) {
            if (childCount >= MAX_BLOCKS - 1 || textViews >= MAX_TEXT_VIEWS - 2 ||
                lines.position >= MAX_FORMATTED_CHARS || lines.taken >= MAX_PARSED_LINES) {
                addBlock(text(lines.remaining()))
                break
            }
            val line = lines.peek() ?: break
            if (line.isBlank()) {
                lines.take()
                continue
            }
            // A single enormous line must not repeatedly enter inline or block searches.
            if (line.length > MAX_FORMATTED_CHARS) {
                addBlock(text(lines.remaining()))
                break
            }
            val fence = fenceStart.find(line)
            val heading = headingStart.find(line)
            val list = listStart.find(line)
            val tableHeader = tableCells(line)
            val tableSeparator = lines.peek(1)?.let(::tableCells)
            when {
                fence != null -> {
                    lines.take()
                    val marker = fence.groupValues[1]
                    val language = fence.groupValues[2].trim()
                    val code = StringBuilder()
                    var codeLines = 0
                    while (lines.peek() != null) {
                        val candidate = lines.peek() ?: break
                        val trimmed = candidate.trim()
                        if (trimmed.length >= marker.length && trimmed.all { it == marker[0] }) {
                            lines.take()
                            break
                        }
                        if (lines.taken >= MAX_PARSED_LINES || code.length >= MAX_FORMATTED_CHARS) {
                            if (codeLines > 0) code.append('\n')
                            code.append(lines.remaining())
                            lines.finish()
                            break
                        }
                        if (codeLines++ > 0) code.append('\n')
                        code.append(lines.take())
                    }
                    addBlock(codeBlock(code.toString(), language))
                }
                heading != null -> {
                    lines.take()
                    val level = heading.groupValues[1].length
                    val value = heading.groupValues[2].replace(trailingHeading, "")
                    addBlock(text(inline(value)).apply {
                        textSize = floatArrayOf(22f, 20f, 18f, 17f, 16f, 15f)[level - 1]
                        setTypeface(typeface, Typeface.BOLD)
                        accessibilityHeadingCompat()
                    })
                }
                list != null -> {
                    lines.take()
                    val indent = list.groupValues[1].fold(0) { total, char -> total + if (char == '\t') 4 else 1 } / 2
                    val marker = list.groupValues[2].let { if (it.first().isDigit()) it else "•" }
                    val value = inline("$marker " + list.groupValues[3])
                    val margin = dp(indent.coerceAtMost(MAX_NESTING) * 16)
                    value.setSpan(LeadingMarginSpan.Standard(margin, margin + dp(20)),
                        0, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    addBlock(text(value))
                }
                quoteStart.containsMatchIn(line) -> {
                    val quote = StringBuilder()
                    while (lines.peek()?.let(quoteStart::containsMatchIn) == true &&
                        lines.taken < MAX_PARSED_LINES && quote.length < MAX_FORMATTED_CHARS) {
                        if (quote.isNotEmpty()) quote.append('\n')
                        quote.append(requireNotNull(lines.take()).replaceFirst(quoteStart, ""))
                    }
                    addBlock(text(inline(quote.toString())).apply {
                        setTextColor(onSecondary)
                        background = rounded(secondary)
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                    })
                }
                tableHeader != null && tableSeparator != null &&
                    tableHeader.size == tableSeparator.size && textViews + tableHeader.size < MAX_TEXT_VIEWS - 1 &&
                    tableSeparator.all { tableDivider.matches(it) } -> {
                    lines.take(); lines.take()
                    addBlock(table(lines, tableHeader, tableSeparator))
                }
                else -> {
                    val paragraph = StringBuilder(requireNotNull(lines.take()))
                    while (lines.peek()?.let { !it.isBlank() && !startsBlock(it, lines.peek(1)) } == true &&
                        lines.taken < MAX_PARSED_LINES && paragraph.length < MAX_FORMATTED_CHARS) {
                        paragraph.append('\n').append(lines.take())
                    }
                    addBlock(text(inline(paragraph.toString())))
                }
            }
        }
    }

    fun setCode(source: String, language: String = "") {
        reset()
        addBlock(codeBlock(bounded(source), language))
    }

    fun setDiff(source: String, language: String) {
        reset()
        addBlock(codeBlock(bounded(source), language, diff = true))
    }

    private fun reset() {
        removeAllViews()
        textViews = 0
        inlineTokens = 0
    }

    private fun bounded(source: String): String {
        if (source.length <= MAX_SOURCE_CHARS) return source
        val end = if (source[MAX_SOURCE_CHARS - 1].isHighSurrogate()) MAX_SOURCE_CHARS - 1 else MAX_SOURCE_CHARS
        return source.substring(0, end) + "\n…"
    }

    private fun addBlock(view: View) {
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            if (childCount > 0) topMargin = dp(8)
        })
    }

    private fun text(value: CharSequence): TextView = MaterialTextView(context).apply {
        textViews++
        text = value
        textSize = 15f
        setTextColor(bodyTextColor)
        setLinkTextColor(linkColor)
        setTextIsSelectable(true)
        autoLinkMask = 0
        linksClickable = true
        if (value is Spanned && value.getSpans(0, value.length, URLSpan::class.java).isNotEmpty())
            movementMethod = LinkMovementMethod.getInstance()
        setHorizontallyScrolling(false)
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun codeBlock(
        source: String, language: String, diff: Boolean = language.trim().equals("diff", ignoreCase = true)
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        background = rounded(codeSurface)
        clipToOutline = true
        val label = if (diff) "diff" else language.trim().take(32)
        if (label.isNotEmpty()) addView(text(label).apply {
            textSize = 12f
            setPadding(dp(12), dp(8), dp(12), 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(HorizontalScrollView(context).apply {
            isFillViewport = true
            addView(text(highlighted(source, language, diff)).apply {
                typeface = Typeface.MONOSPACE
                textSize = 14f
                textDirection = TEXT_DIRECTION_LTR
                // Keep even a 2 MiB unbroken line within Android's view dimension bounds.
                maxWidth = dp(1600)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun highlighted(source: String, language: String, diff: Boolean): CharSequence {
        val plan = AssistantSyntaxHighlighter.scan(source, language, diff)
        if (plan.tokens.isEmpty()) return source
        return SpannableStringBuilder(source).apply {
            for (token in plan.tokens) {
                if (token.kind == Kind.ADDED_LINE || token.kind == Kind.REMOVED_LINE) {
                    setSpan(DiffLineBackgroundSpan(syntaxPalette.background(token.tone)), token.start,
                        token.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                setSpan(ForegroundColorSpan(syntaxPalette.foreground(token.kind, token.tone)),
                    token.start, token.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** Paragraph drawing fills the row even when its source text is short; no gutter alters copy. */
    internal class DiffLineBackgroundSpan(val color: Int) : LineBackgroundSpan {
        override fun drawBackground(canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int,
            baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, lineNumber: Int) {
            val previous = paint.color
            paint.color = color
            canvas.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), paint)
            paint.color = previous
        }
    }

    /** Small fixed palette, paired with the actual themed surface and each diff row's tint. */
    internal class SyntaxPalette(surface: Int, private val text: Int) {
        private val opaqueSurface = ColorUtils.setAlphaComponent(surface, 255)
        private val dark = ColorUtils.calculateLuminance(opaqueSurface) < 0.5
        private val backgrounds = intArrayOf(opaqueSurface,
            ColorUtils.blendARGB(opaqueSurface, 0xff15803d.toInt(), if (dark) 0.18f else 0.08f),
            ColorUtils.blendARGB(opaqueSurface, 0xffb4232b.toInt(), if (dark) 0.18f else 0.08f))
        private val colors = Array(Tone.entries.size) { tone ->
            IntArray(Kind.entries.size) { kind -> readable(candidate(Kind.entries[kind]), backgrounds[tone]) }
        }

        fun background(tone: Tone): Int = backgrounds[tone.ordinal]
        fun foreground(kind: Kind, tone: Tone): Int = colors[tone.ordinal][kind.ordinal]

        private fun candidate(kind: Kind): Int = when (kind) {
            Kind.KEY, Kind.HUNK_HEADER -> if (dark) 0xff91caff.toInt() else 0xff0059a7.toInt()
            Kind.STRING -> if (dark) 0xffe4c28b.toInt() else 0xff70501f.toInt()
            Kind.NUMBER -> if (dark) 0xffffb68f.toInt() else 0xff8d3a00.toInt()
            Kind.LITERAL -> if (dark) 0xffd5b0ff.toInt() else 0xff7b32a4.toInt()
            Kind.COMMENT -> if (dark) 0xff9faf9e.toInt() else 0xff526b57.toInt()
            Kind.PUNCTUATION -> if (dark) 0xffb8bec8.toInt() else 0xff5b5e66.toInt()
            Kind.META, Kind.FILE_HEADER -> if (dark) 0xffd8c178.toInt() else 0xff855800.toInt()
            Kind.ADDED_MARKER -> if (dark) 0xff86d995.toInt() else 0xff166534.toInt()
            Kind.REMOVED_MARKER -> if (dark) 0xffffa8ad.toInt() else 0xffa52228.toInt()
            Kind.ADDED_LINE, Kind.REMOVED_LINE -> text
        }

        private fun readable(candidate: Int, background: Int): Int {
            val opaque = ColorUtils.setAlphaComponent(candidate, 255)
            if (ColorUtils.calculateContrast(opaque, background) >= MIN_CONTRAST) return opaque
            val target = if (ColorUtils.calculateContrast(Color.BLACK, background) >=
                ColorUtils.calculateContrast(Color.WHITE, background)) Color.BLACK else Color.WHITE
            var low = 0f
            var high = 1f
            repeat(12) {
                val middle = (low + high) / 2
                if (ColorUtils.calculateContrast(ColorUtils.blendARGB(opaque, target, middle), background) >=
                    MIN_CONTRAST) high = middle else low = middle
            }
            return ColorUtils.blendARGB(opaque, target, high)
        }

        private companion object { const val MIN_CONTRAST = 4.5 }
    }

    private fun table(lines: Lines, header: List<String>, separators: List<String>): View {
        val body = context.settingsColor(MaterialR.attr.colorSurfaceContainerLow)
        val alternate = ColorUtils.blendARGB(body, codeSurface, 0.35f)
        val headingSurface = ColorUtils.blendARGB(body, secondary, 0.45f)
        val rule = ColorUtils.blendARGB(body, outline, 0.5f)
        fun divider() = GradientDrawable().apply {
            setColor(rule)
            setSize(dp(1), dp(1))
        }
        val table = TableLayout(context).apply {
            background = rounded(body).apply { setStroke(dp(1), rule) }
            clipToOutline = true
            setPadding(dp(1), dp(1), dp(1), dp(1))
            dividerDrawable = divider()
            showDividers = SHOW_DIVIDER_MIDDLE
        }
        fun row(values: List<String>, heading: Boolean, alternateRow: Boolean = false) {
            val rowSurface = when {
                heading -> headingSurface
                alternateRow -> alternate
                else -> body
            }
            // A continuous row owns the fill, including the space below shorter cells.
            table.addView(TableRow(context).apply {
                setBackgroundColor(rowSurface)
                dividerDrawable = divider()
                showDividers = SHOW_DIVIDER_MIDDLE
                for (column in header.indices) {
                    val content = inline(values[column]).apply {
                        // Keep inline code legible without the heavier block-code patches.
                        getSpans(0, length, BackgroundColorSpan::class.java).forEach { span ->
                            val start = getSpanStart(span)
                            val end = getSpanEnd(span)
                            val flags = getSpanFlags(span)
                            removeSpan(span)
                            setSpan(BackgroundColorSpan(ColorUtils.blendARGB(rowSurface,
                                bodyTextColor, 0.04f)), start, end, flags)
                        }
                    }
                    addView(text(content).apply {
                        minWidth = dp(96)
                        maxWidth = dp(240)
                        gravity = Gravity.TOP or when {
                            separators[column].startsWith(':') && separators[column].endsWith(':') -> Gravity.CENTER_HORIZONTAL
                            separators[column].endsWith(':') -> Gravity.END
                            else -> Gravity.START
                        }
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                        setTextColor(bodyTextColor)
                        if (heading) setTypeface(typeface, Typeface.BOLD)
                    }, TableRow.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
                }
            }, TableLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        row(header, true)
        var rows = 0
        while (rows < MAX_TABLE_ROWS && lines.taken < MAX_PARSED_LINES &&
            lines.position < MAX_FORMATTED_CHARS && textViews + header.size < MAX_TEXT_VIEWS - 1) {
            val values = lines.peek()?.let(::tableCells) ?: break
            if (values.size != header.size) break
            lines.take()
            row(values, false, alternateRow = rows % 2 != 0)
            rows++
        }
        return HorizontalScrollView(context).apply {
            addView(table, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun startsBlock(line: String, next: String?): Boolean =
        fenceStart.containsMatchIn(line) || headingStart.containsMatchIn(line) ||
            listStart.containsMatchIn(line) || quoteStart.containsMatchIn(line) ||
            (tableCells(line)?.let { header -> next?.let(::tableCells)?.let { divider ->
                header.size == divider.size && divider.all { tableDivider.matches(it) }
            } } == true)

    /** Split pipes outside code and escapes, with a fixed column budget. */
    private fun tableCells(line: String): List<String>? {
        if (line.length > MAX_FORMATTED_CHARS || !line.contains('|')) return null
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var ticks = 0
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '\\' && index + 1 < line.length -> {
                    cell.append(char).append(line[index + 1]); index += 2
                }
                char == 96.toChar() -> {
                    val start = index
                    while (index < line.length && line[index] == char) index++
                    val count = index - start
                    if (ticks == 0) ticks = count else if (ticks == count) ticks = 0
                    cell.append(line, start, index)
                }
                char == '|' && ticks == 0 -> {
                    cells.add(cell.toString().trim()); cell.setLength(0); index++
                    if (cells.size > MAX_TABLE_COLUMNS + 1) return null
                }
                else -> { cell.append(char); index++ }
            }
        }
        cells.add(cell.toString().trim())
        if (cells.firstOrNull().isNullOrEmpty() && line.trimStart().startsWith('|')) cells.removeAt(0)
        if (cells.lastOrNull().isNullOrEmpty() && line.trimEnd().endsWith('|')) cells.removeAt(cells.lastIndex)
        return cells.takeIf { it.size in 1..MAX_TABLE_COLUMNS }
    }

    private fun inline(source: String): SpannableStringBuilder = SpannableStringBuilder().apply {
        appendInline(this, source, 0, source.length, 0, true)
    }

    private fun appendInline(out: SpannableStringBuilder, source: String, start: Int, end: Int,
        depth: Int, links: Boolean) {
        if (depth >= MAX_NESTING || end - start > MAX_FORMATTED_CHARS) {
            out.append(source, start, end)
            return
        }
        var index = start
        while (index < end) {
            if (inlineTokens >= MAX_INLINE_TOKENS) { out.append(source, index, end); break }
            val char = source[index]
            if (char == '\\' && index + 1 < end && source[index + 1] in escapable) {
                out.append(source[index + 1]); index += 2; continue
            }
            if (char == '[' || (char == '!' && index + 1 < end && source[index + 1] == '[')) {
                inlineTokens++
                val image = char == '!'
                val labelStart = index + if (image) 2 else 1
                val labelEnd = closing(source, "]", labelStart, end)
                if (labelEnd >= 0 && labelEnd + 1 < end && source[labelEnd + 1] == '(') {
                    val destinationEnd = destinationEnd(source, labelEnd + 2, end)
                    if (destinationEnd >= 0) {
                        val destination = source.substring(labelEnd + 2, destinationEnd).trim()
                            .removeSurrounding("<", ">")
                        if (!image && links && safeHttp(destination)) {
                            val spanStart = out.length
                            appendInline(out, source, labelStart, labelEnd, depth + 1, false)
                            if (out.length > spanStart) out.setSpan(SafeHttpSpan(destination, linkColor),
                                spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        } else out.append(source, index, destinationEnd + 1)
                        index = destinationEnd + 1
                        continue
                    }
                }
            }
            if (char == 96.toChar() || char == '*' || char == '_') {
                inlineTokens++
                var length = 1
                if (char == 96.toChar()) {
                    while (index + length < end && source[index + length] == char && length < 16) length++
                } else if (index + 1 < end && source[index + 1] == char) length = 2
                val delimiter = source.substring(index, index + length)
                val close = closing(source, delimiter, index + length, end)
                val intraword = char == '_' && index > start && source[index - 1].isLetterOrDigit() &&
                    index + length < end && source[index + length].isLetterOrDigit()
                if (close > index + length && !intraword) {
                    val spanStart = out.length
                    if (char == 96.toChar()) out.append(source, index + length, close)
                    else appendInline(out, source, index + length, close, depth + 1, links)
                    if (char == 96.toChar()) {
                        out.setSpan(TypefaceSpan("monospace"), spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(BackgroundColorSpan(codeSurface), spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(ForegroundColorSpan(bodyTextColor), spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else out.setSpan(StyleSpan(if (length == 2) Typeface.BOLD else Typeface.ITALIC),
                        spanStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    index = close + length
                    continue
                }
            }
            out.append(char)
            index++
        }
    }

    private fun closing(source: String, marker: String, start: Int, end: Int): Int {
        val limit = minOf(end, start + MAX_INLINE_WINDOW)
        var cursor = start
        while (cursor + marker.length <= limit) {
            if (!source.regionMatches(cursor, marker, 0, marker.length)) { cursor++; continue }
            val match = cursor
            var backslashes = 0
            var previous = match - 1
            while (previous >= start && source[previous--] == '\\') backslashes++
            if (backslashes % 2 == 0) return match
            cursor = match + marker.length
        }
        return -1
    }

    private fun destinationEnd(source: String, start: Int, end: Int): Int {
        var nesting = 0
        var cursor = start
        val limit = minOf(end, start + MAX_INLINE_WINDOW)
        while (cursor < limit) {
            when (source[cursor]) {
                '\\' -> cursor++
                '(' -> { if (++nesting > MAX_NESTING) return -1 }
                ')' -> if (nesting-- == 0) return cursor
            }
            cursor++
        }
        return -1
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
    }

    private fun TextView.accessibilityHeadingCompat() {
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private class SafeHttpSpan(url: String, private val color: Int) : URLSpan(url) {
        override fun updateDrawState(ds: TextPaint) { ds.color = color; ds.isUnderlineText = true }
        override fun onClick(widget: View) {
            if (!safeHttp(url)) return
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try { widget.context.startActivity(intent) }
            catch (_: ActivityNotFoundException) { /* No browser is installed. */ }
            catch (_: SecurityException) { /* A host policy may forbid opening a browser. */ }
        }
    }

    private class Lines(private val source: String) {
        var position = 0; private set
        var taken = 0; private set
        fun peek(ahead: Int = 0): String? {
            var start = position
            repeat(ahead) {
                val end = source.indexOf('\n', start)
                if (end < 0) return null
                start = end + 1
            }
            if (start >= source.length) return null
            val end = source.indexOf('\n', start).let { if (it < 0) source.length else it }
            return source.substring(start, end).removeSuffix("\r")
        }
        fun take(): String? = peek()?.also {
            val end = source.indexOf('\n', position)
            position = if (end < 0) source.length else end + 1
            taken++
        }
        fun remaining() = source.substring(position)
        fun finish() { position = source.length }
    }

    private companion object {
        // Network replies are separately bounded to 2 MiB. Formatting degrades to selectable raw
        // text after a budget, preserving the whole in-limit source instead of hiding a diff tail.
        const val MAX_SOURCE_CHARS = 2 * 1024 * 1024
        const val MAX_FORMATTED_CHARS = 64 * 1024
        const val MAX_BLOCKS = 96
        const val MAX_TEXT_VIEWS = 256
        const val MAX_PARSED_LINES = 4096
        const val MAX_TABLE_COLUMNS = 8
        const val MAX_TABLE_ROWS = 24
        const val MAX_INLINE_TOKENS = 1024
        const val MAX_INLINE_WINDOW = 4096
        const val MAX_NESTING = 6
        val fenceStart = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")
        val headingStart = Regex("^ {0,3}(#{1,6})[ \t]+(.*)$")
        val trailingHeading = Regex("[ \t]+#+[ \t]*$")
        val listStart = Regex("^([ \t]{0,24})([-+*]|[0-9]{1,9}[.)])[ \t]+(.*)$")
        val quoteStart = Regex("^ {0,3}> ?")
        val tableDivider = Regex(":?-{3,}:?")
        const val escapable = """!"#$%&'()*+,-./:;<=>?@[\]^_`{|}~"""
        fun safeHttp(value: String): Boolean {
            if (value.length > 2048 || value.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
            val uri = try { URI(value) } catch (_: Exception) { return false }
            return (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
                !uri.host.isNullOrBlank() && uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535)
        }
    }
}
