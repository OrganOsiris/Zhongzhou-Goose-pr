/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import java.util.Locale

/** Presentation-only lexer. Offsets always refer to the untouched source, never parsed values. */
internal object AssistantSyntaxHighlighter {
    const val MAX_CHARS = 64 * 1024
    const val MAX_LINES = 4096
    const val MAX_SPANS = 4096

    enum class Kind {
        KEY, STRING, NUMBER, LITERAL, COMMENT, PUNCTUATION, META,
        FILE_HEADER, HUNK_HEADER, ADDED_LINE, REMOVED_LINE, ADDED_MARKER, REMOVED_MARKER
    }
    enum class Tone { PLAIN, ADDED, REMOVED }
    data class Token(val start: Int, val end: Int, val kind: Kind, val tone: Tone = Tone.PLAIN)
    data class Plan(val tokens: List<Token>, val budgetExceeded: Boolean = false)

    fun scan(source: String, language: String, diff: Boolean = false): Plan {
        val syntax = when (language.take(32).trim().lowercase(Locale.ROOT)) {
            "yaml", "yml" -> Syntax.YAML
            "json" -> Syntax.JSON
            else -> Syntax.PLAIN
        }
        if (!diff && syntax == Syntax.PLAIN) return Plan(emptyList())
        if (source.length > MAX_CHARS) return Plan(emptyList(), true)
        return Scanner(source, syntax, diff).scan()
    }

    private enum class Syntax { PLAIN, JSON, YAML }
    private class YamlState(var quote: Char? = null, var blockIndent: Int? = null)
    private class Hunk(var old: Int = -1, var new: Int = -1) {
        val finished get() = old == 0 && new == 0
    }

    private class Scanner(private val source: String, private val syntax: Syntax, private val diff: Boolean) {
        private val tokens = ArrayList<Token>()
        private var spanCount = 0
        private var exhausted = false
        private var oldYaml = YamlState()
        private var newYaml = YamlState()
        private var hunk: Hunk? = null

        fun scan(): Plan {
            var start = 0
            var lines = 0
            while (start < source.length && !exhausted) {
                if (++lines > MAX_LINES) { exhausted = true; break }
                val newline = source.indexOf('\n', start).let { if (it < 0) source.length else it }
                val end = if (newline > start && source[newline - 1] == '\r') newline - 1 else newline
                if (diff) diffLine(start, end) else lex(start, end, Tone.PLAIN, newYaml)
                start = newline + 1
            }
            // Do not leave a partly colored prefix suggesting that the tail was also inspected.
            return if (exhausted) Plan(emptyList(), true) else Plan(tokens)
        }

        private fun emit(start: Int, end: Int, kind: Kind, tone: Tone, visible: Boolean = true) {
            if (!visible || start >= end || exhausted) return
            val cost = if (kind == Kind.ADDED_LINE || kind == Kind.REMOVED_LINE) 2 else 1
            if (spanCount + cost > MAX_SPANS) { exhausted = true; return }
            spanCount += cost
            tokens.add(Token(start, end, kind, tone))
        }

        private fun at(start: Int, end: Int, value: String) =
            end - start >= value.length && source.regionMatches(start, value, 0, value.length)

        private fun diffLine(start: Int, end: Int) {
            if (start == end) return
            if (hunk?.finished == true) hunk = null
            if (at(start, end, "@@")) {
                emit(start, end, Kind.HUNK_HEADER, Tone.PLAIN)
                hunk = readHunk(start, end)
                oldYaml = YamlState(); newYaml = YamlState()
                return
            }
            val fileHeader = FILE_HEADERS.any { at(start, end, it) } ||
                (hunk == null && (at(start, end, "--- ") || at(start, end, "+++ ")))
            if (fileHeader) {
                emit(start, end, Kind.FILE_HEADER, Tone.PLAIN)
                if (!at(start, end, "\\ No newline")) {
                    hunk = null
                    oldYaml = YamlState(); newYaml = YamlState()
                }
                return
            }
            when (source[start]) {
                '+' -> {
                    emit(start, end, Kind.ADDED_LINE, Tone.ADDED)
                    emit(start, start + 1, Kind.ADDED_MARKER, Tone.ADDED)
                    lex(start + 1, end, Tone.ADDED, newYaml)
                    hunk?.let { if (it.new > 0) it.new-- }
                }
                '-' -> {
                    emit(start, end, Kind.REMOVED_LINE, Tone.REMOVED)
                    emit(start, start + 1, Kind.REMOVED_MARKER, Tone.REMOVED)
                    lex(start + 1, end, Tone.REMOVED, oldYaml)
                    hunk?.let { if (it.old > 0) it.old-- }
                }
                ' ' -> {
                    lex(start + 1, end, Tone.PLAIN, oldYaml, false)
                    lex(start + 1, end, Tone.PLAIN, newYaml)
                    hunk?.let { if (it.old > 0) it.old--; if (it.new > 0) it.new-- }
                }
            }
        }

        /** Counts keep source lines beginning with ---/+++ inside a hunk out of header handling. */
        private fun readHunk(start: Int, end: Int): Hunk {
            var cursor = start + 2
            fun spaces() { while (cursor < end && source[cursor] == ' ') cursor++ }
            fun number(): Int? {
                val first = cursor
                var value = 0
                while (cursor < end && source[cursor] in '0'..'9') {
                    if (value > MAX_CHARS) return null
                    value = value * 10 + (source[cursor++] - '0')
                }
                return value.takeIf { cursor > first && value <= MAX_CHARS }
            }
            fun range(sign: Char): Int? {
                if (cursor >= end || source[cursor++] != sign || number() == null) return null
                return if (cursor < end && source[cursor] == ',') { cursor++; number() } else 1
            }
            spaces()
            val old = range('-') ?: return Hunk()
            spaces()
            val new = range('+') ?: return Hunk()
            spaces()
            return if (at(cursor, end, "@@")) Hunk(old, new) else Hunk()
        }

        private fun lex(start: Int, end: Int, tone: Tone, state: YamlState, visible: Boolean = true) {
            when (syntax) {
                Syntax.JSON -> json(start, end, tone, visible)
                Syntax.YAML -> yaml(start, end, tone, state, visible)
                Syntax.PLAIN -> Unit
            }
        }

        private fun quotedEnd(start: Int, end: Int, quote: Char, opening: Boolean): Int {
            var cursor = start + if (opening) 1 else 0
            while (cursor < end) {
                when {
                    quote == '"' && source[cursor] == '\\' -> cursor = minOf(cursor + 2, end)
                    source[cursor] == quote -> {
                        cursor++
                        if (quote == '\'' && cursor < end && source[cursor] == quote) cursor++
                        else return cursor
                    }
                    else -> cursor++
                }
            }
            return -1
        }

        private fun afterSpaces(start: Int, end: Int): Int {
            var cursor = start
            while (cursor < end && source[cursor].isWhitespace()) cursor++
            return cursor
        }

        private fun json(start: Int, end: Int, tone: Tone, visible: Boolean) {
            var cursor = start
            while (cursor < end && !exhausted) {
                val first = cursor
                when (source[cursor]) {
                    ' ', '\t', '\r' -> cursor++
                    '"' -> {
                        val close = quotedEnd(cursor, end, '"', true)
                        cursor = if (close < 0) end else close
                        val next = afterSpaces(cursor, end)
                        val kind = if (close >= 0 && next < end && source[next] == ':') Kind.KEY else Kind.STRING
                        emit(first, cursor, kind, tone, visible)
                    }
                    '{', '}', '[', ']', ':', ',' -> {
                        emit(first, ++cursor, Kind.PUNCTUATION, tone, visible)
                    }
                    else -> {
                        while (cursor < end && !source[cursor].isWhitespace() && source[cursor] !in ",]}:{[\"") cursor++
                        if (cursor == first) { cursor++; continue }
                        val kind = when {
                            word(first, cursor, "true") || word(first, cursor, "false") || word(first, cursor, "null") -> Kind.LITERAL
                            number(first, cursor, false) -> Kind.NUMBER
                            else -> null
                        }
                        if (kind != null) emit(first, cursor, kind, tone, visible)
                    }
                }
            }
        }

        private fun yaml(start: Int, end: Int, tone: Tone, state: YamlState, visible: Boolean) {
            var cursor = afterSpaces(start, end)
            val indent = cursor - start
            state.blockIndent?.let { parent ->
                if (cursor == end || indent > parent) {
                    emit(start, end, Kind.STRING, tone, visible)
                    return
                }
                state.blockIndent = null
            }
            if (cursor == end) return
            if (state.quote == null && source[cursor] == '%') {
                emit(cursor, end, Kind.META, tone, visible)
                return
            }
            var key = true
            // Compact sequence mappings start at the key column, after any leading '- ' entries.
            var blockIndent = indent
            while (cursor < end && !exhausted) {
                val first = cursor
                val continuation = state.quote
                if (continuation != null) {
                    val close = quotedEnd(cursor, end, continuation, false)
                    cursor = if (close < 0) end else close
                    emit(first, cursor, Kind.STRING, tone, visible)
                    if (close >= 0) state.quote = null
                    key = false
                    continue
                }
                when {
                    source[cursor].isWhitespace() -> cursor++
                    source[cursor] == '#' -> {
                        emit(cursor, end, Kind.COMMENT, tone, visible)
                        return
                    }
                    source[cursor] == '"' || source[cursor] == '\'' -> {
                        val quote = source[cursor]
                        val close = quotedEnd(cursor, end, quote, true)
                        cursor = if (close < 0) end else close
                        val next = afterSpaces(cursor, end)
                        val kind = if (key && close >= 0 && colon(next, end)) Kind.KEY else Kind.STRING
                        if (kind == Kind.KEY) blockIndent = first - start
                        emit(first, cursor, kind, tone, visible)
                        if (close < 0) state.quote = quote
                    }
                    source[cursor] in "[]{}," || colon(cursor, end) ||
                        (source[cursor] == '-' && (cursor + 1 == end || source[cursor + 1].isWhitespace())) -> {
                        val char = source[cursor++]
                        emit(first, cursor, Kind.PUNCTUATION, tone, visible)
                        if (char == ':') key = false
                        else if (char == '{' || char == ',' || char == '-') key = true
                    }
                    source[cursor] in "&*!" -> {
                        cursor++
                        while (cursor < end && !source[cursor].isWhitespace() && source[cursor] !in "[]{},") cursor++
                        emit(first, cursor, Kind.META, tone, visible)
                    }
                    else -> {
                        while (cursor < end && source[cursor] !in "[]{}," && !colon(cursor, end) &&
                            !(source[cursor] == '#' && cursor > first && source[cursor - 1].isWhitespace())) cursor++
                        var last = cursor
                        while (last > first && source[last - 1].isWhitespace()) last--
                        val kind = when {
                            key && colon(cursor, end) -> { blockIndent = first - start; Kind.KEY }
                            blockHeader(first, last) -> { state.blockIndent = blockIndent; Kind.META }
                            word(first, last, "---") || word(first, last, "...") -> Kind.META
                            YAML_LITERALS.any { word(first, last, it, true) } -> Kind.LITERAL
                            number(first, last, true) -> Kind.NUMBER
                            else -> Kind.STRING
                        }
                        emit(first, last, kind, tone, visible)
                    }
                }
            }
        }

        private fun colon(at: Int, end: Int) = at < end && source[at] == ':' &&
            (at + 1 == end || source[at + 1].isWhitespace() || source[at + 1] in "[]{},")

        private fun word(start: Int, end: Int, value: String, ignoreCase: Boolean = false) =
            end - start == value.length && source.regionMatches(start, value, 0, value.length, ignoreCase)

        private fun blockHeader(start: Int, end: Int): Boolean {
            if (end <= start || end - start > 3 || source[start] !in "|>") return false
            return (start + 1 until end).all { source[it] in "+-123456789" }
        }

        private fun number(start: Int, end: Int, yaml: Boolean): Boolean {
            var cursor = start
            if (cursor < end && (source[cursor] == '-' || (yaml && source[cursor] == '+'))) cursor++
            if (yaml && (word(cursor, end, ".inf", true) || word(cursor, end, ".nan", true))) return true
            fun digits(radix: Int): Boolean {
                var found = false
                var underscore = false
                while (cursor < end) {
                    val char = source[cursor]
                    if (yaml && char == '_' && found && !underscore) { underscore = true; cursor++; continue }
                    if (char.digitToIntOrNull(radix) == null || char.code > 127) break
                    found = true; underscore = false; cursor++
                }
                return found && !underscore
            }
            if (yaml && cursor + 1 < end && source[cursor] == '0') {
                val radix = when (source[cursor + 1].lowercaseChar()) { 'x' -> 16; 'o' -> 8; 'b' -> 2; else -> null }
                if (radix != null) { cursor += 2; return digits(radix) && cursor == end }
            }
            val integerStart = cursor
            val integer = digits(10)
            if (!yaml && integer && cursor - integerStart > 1 && source[integerStart] == '0') return false
            var fraction = false
            if (cursor < end && source[cursor] == '.') {
                cursor++
                fraction = digits(10)
                if (!yaml && !fraction) return false
            }
            if (!integer && !(yaml && fraction)) return false
            if (cursor < end && source[cursor].lowercaseChar() == 'e') {
                cursor++
                if (cursor < end && source[cursor] in "+-") cursor++
                if (!digits(10)) return false
            }
            return cursor == end
        }
    }

    private val YAML_LITERALS = arrayOf("true", "false", "yes", "no", "on", "off", "null", "~")
    private val FILE_HEADERS = arrayOf("diff ", "index ", "Index: ", "new file mode ", "deleted file mode ",
        "old mode ", "new mode ", "similarity index ", "rename from ", "rename to ", "copy from ", "copy to ",
        "\\ No newline")
}
