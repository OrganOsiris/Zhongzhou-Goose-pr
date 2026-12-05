/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.ArrayDeque

/** Line diff for review text, with bounded search and no truncated changes. */
internal object AssistantUnifiedDiff {
    private const val CONTEXT_LINES = 3
    private const val MAX_EDIT_DISTANCE = 512
    private const val MAX_SEARCH_STEPS = 2_000_000
    private val prettyJson = Json { prettyPrint = true }

    // Comparable keys also keep HashMap collision buckets bounded for crafted input.
    private data class Line(val text: String, val terminated: Boolean) : Comparable<Line> {
        override fun compareTo(other: Line): Int {
            val order = text.compareTo(other.text)
            return if (order != 0) order else terminated.compareTo(other.terminated)
        }
    }
    private enum class Kind { Equal, Delete, Insert }
    private data class Edit(val kind: Kind, val line: Line)

    /** Object order cannot turn unchanged fields into apparent edits; array order is significant. */
    fun stableJson(value: JsonElement): String {
        fun canonical(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.toSortedMap().mapValues { canonical(it.value) })
            is JsonArray -> JsonArray(element.map(::canonical))
            else -> element
        }
        return prettyJson.encodeToString(JsonElement.serializer(), canonical(value)) + "\n"
    }

    /** Standard unified diff, including zero-length ranges and missing-final-newline markers. */
    fun diff(
        before: String,
        after: String,
        oldLabel: String = "before.json",
        newLabel: String = "after.json",
    ): String {
        if (before == after) return ""
        require(oldLabel.none { it == '\n' || it == '\r' } && newLabel.none { it == '\n' || it == '\r' }) {
            "Diff labels must be single lines"
        }
        val old = lines(before)
        val new = lines(after)
        // Intern whole lines once: the search budget counts integer comparisons,
        // rather than repeatedly comparing potentially very long JSON strings.
        val ids = HashMap<Line, Int>()
        fun lineIds(source: List<Line>) = IntArray(source.size) { index ->
            ids.getOrPut(source[index]) { ids.size }
        }
        val oldIds = lineIds(old)
        val newIds = lineIds(new)
        var prefix = 0
        while (prefix < old.size && prefix < new.size && oldIds[prefix] == newIds[prefix]) prefix++
        var oldEnd = old.size
        var newEnd = new.size
        while (oldEnd > prefix && newEnd > prefix && oldIds[oldEnd - 1] == newIds[newEnd - 1]) {
            oldEnd--
            newEnd--
        }
        val middle = myers(old, new, oldIds, newIds, prefix, oldEnd, newEnd)
            ?: anchoredFallback(old, new, oldIds, newIds, prefix, oldEnd, newEnd)
        val edits = ArrayList<Edit>(prefix + middle.size + old.size - oldEnd)
        for (index in 0 until prefix) edits += Edit(Kind.Equal, old[index])
        edits += middle
        for (index in oldEnd until old.size) edits += Edit(Kind.Equal, old[index])
        return format(edits, oldLabel, newLabel)
    }

    private fun lines(text: String): List<Line> = buildList {
        var start = 0
        while (start < text.length) {
            val end = text.indexOf('\n', start)
            if (end < 0) {
                add(Line(text.substring(start), false))
                break
            }
            add(Line(text.substring(start, end), true))
            start = end + 1
        }
    }

    /**
     * At most 513 diagonal rows (131841 stored ints) and 2M search steps.
     * Neither time nor trace storage can grow to an unbounded line-count product.
     */
    private fun myers(
        old: List<Line>, new: List<Line>, oldIds: IntArray, newIds: IntArray,
        start: Int, oldEnd: Int, newEnd: Int,
    ): List<Edit>? {
        val n = oldEnd - start
        val m = newEnd - start
        val limit = minOf(n + m, MAX_EDIT_DISTANCE)
        val offset = limit + 1
        val frontier = IntArray(2 * limit + 3)
        val trace = ArrayList<IntArray>(limit + 1)
        var steps = 0
        for (distance in 0..limit) {
            val row = IntArray(distance + 1)
            for (diagonal in -distance..distance step 2) {
                if (++steps > MAX_SEARCH_STEPS) return null
                val index = offset + diagonal
                var x = if (diagonal == -distance || (diagonal != distance && frontier[index - 1] < frontier[index + 1])) {
                    frontier[index + 1]
                } else frontier[index - 1] + 1
                var y = x - diagonal
                while (x < n && y < m) {
                    if (++steps > MAX_SEARCH_STEPS) return null
                    if (oldIds[start + x] != newIds[start + y]) break
                    x++
                    y++
                }
                frontier[index] = x
                row[(diagonal + distance) / 2] = x
                if (x >= n && y >= m) {
                    trace += row
                    return backtrack(trace, old, new, start, n, m)
                }
            }
            trace += row
        }
        return null
    }

    private fun backtrack(
        trace: List<IntArray>, old: List<Line>, new: List<Line>, start: Int, n: Int, m: Int,
    ): List<Edit> {
        var x = n
        var y = m
        val reversed = ArrayList<Edit>(n + m)
        for (distance in trace.lastIndex downTo 1) {
            val diagonal = x - y
            val previous = trace[distance - 1]
            fun previousX(k: Int) = previous[(k + distance - 1) / 2]
            val previousDiagonal = if (diagonal == -distance || (diagonal != distance && previousX(diagonal - 1) < previousX(diagonal + 1))) {
                diagonal + 1
            } else diagonal - 1
            val px = previousX(previousDiagonal)
            val py = px - previousDiagonal
            while (x > px && y > py) {
                reversed += Edit(Kind.Equal, old[start + --x])
                y--
            }
            if (x == px) reversed += Edit(Kind.Insert, new[start + --y])
            else reversed += Edit(Kind.Delete, old[start + --x])
        }
        while (x > 0 && y > 0) {
            reversed += Edit(Kind.Equal, old[start + --x])
            y--
        }
        while (x > 0) reversed += Edit(Kind.Delete, old[start + --x])
        while (y > 0) reversed += Edit(Kind.Insert, new[start + --y])
        return reversed.asReversed()
    }

    /**
     * Pair equal line occurrences, then find an increasing subsequence of their
     * new positions. This needs O(n+m) storage and O((n+m) log(n+m)) work even for
     * repetitive input. It can be less minimal than Myers, but keeps common
     * anchors neutral and emits every remaining old/new line, never an ellipsis.
     */
    private fun anchoredFallback(
        old: List<Line>, new: List<Line>, oldIds: IntArray, newIds: IntArray,
        start: Int, oldEnd: Int, newEnd: Int,
    ): List<Edit> {
        val positions = HashMap<Int, ArrayDeque<Int>>()
        for (index in start until newEnd) positions.getOrPut(newIds[index]) { ArrayDeque() }.addLast(index)
        val matches = IntArray(oldEnd - start) { -1 }
        for (index in start until oldEnd) {
            val candidates = positions[oldIds[index]]
            if (candidates != null && candidates.isNotEmpty()) matches[index - start] = candidates.removeFirst()
        }
        val tails = IntArray(matches.size)
        val previous = IntArray(matches.size) { -1 }
        var length = 0
        for (index in matches.indices) {
            val match = matches[index]
            if (match < 0) continue
            var low = 0
            var high = length
            while (low < high) {
                val middle = (low + high) ushr 1
                if (matches[tails[middle]] < match) low = middle + 1 else high = middle
            }
            if (low > 0) previous[index] = tails[low - 1]
            tails[low] = index
            if (low == length) length++
        }
        val anchors = IntArray(length)
        var anchor = if (length == 0) -1 else tails[length - 1]
        for (index in anchors.lastIndex downTo 0) {
            anchors[index] = anchor
            anchor = previous[anchor]
        }
        return buildList {
            var oldIndex = start
            var newIndex = start
            for (matchedOld in anchors) {
                val matchedNew = matches[matchedOld]
                val absoluteOld = start + matchedOld
                while (oldIndex < absoluteOld) add(Edit(Kind.Delete, old[oldIndex++]))
                while (newIndex < matchedNew) add(Edit(Kind.Insert, new[newIndex++]))
                add(Edit(Kind.Equal, old[oldIndex++]))
                newIndex++
            }
            while (oldIndex < oldEnd) add(Edit(Kind.Delete, old[oldIndex++]))
            while (newIndex < newEnd) add(Edit(Kind.Insert, new[newIndex++]))
        }
    }

    private fun format(edits: List<Edit>, oldLabel: String, newLabel: String): String {
        val oldCounts = IntArray(edits.size + 1)
        val newCounts = IntArray(edits.size + 1)
        val hunks = mutableListOf<IntRange>()
        var firstChange = -1
        var lastChange = -1
        for (index in edits.indices) {
            val kind = edits[index].kind
            oldCounts[index + 1] = oldCounts[index] + if (kind == Kind.Insert) 0 else 1
            newCounts[index + 1] = newCounts[index] + if (kind == Kind.Delete) 0 else 1
            if (kind == Kind.Equal) continue
            if (firstChange >= 0 && index - lastChange > CONTEXT_LINES * 2 + 1) {
                hunks += maxOf(0, firstChange - CONTEXT_LINES)..minOf(edits.lastIndex, lastChange + CONTEXT_LINES)
                firstChange = -1
            }
            if (firstChange < 0) firstChange = index
            lastChange = index
        }
        if (firstChange < 0) return ""
        hunks += maxOf(0, firstChange - CONTEXT_LINES)..minOf(edits.lastIndex, lastChange + CONTEXT_LINES)
        // Prefix counts make formatting linear even with many distant hunks.
        return buildString {
            append("--- ").append(oldLabel).append('\n')
            append("+++ ").append(newLabel).append('\n')
            for (hunk in hunks) {
                val oldBefore = oldCounts[hunk.first]
                val newBefore = newCounts[hunk.first]
                val oldCount = oldCounts[hunk.last + 1] - oldBefore
                val newCount = newCounts[hunk.last + 1] - newBefore
                append("@@ -").append(oldBefore + if (oldCount == 0) 0 else 1).append(',').append(oldCount)
                append(" +").append(newBefore + if (newCount == 0) 0 else 1).append(',').append(newCount).append(" @@\n")
                for (index in hunk) {
                    val edit = edits[index]
                    append(when (edit.kind) { Kind.Equal -> ' '; Kind.Delete -> '-'; Kind.Insert -> '+' })
                    append(edit.line.text).append('\n')
                    if (!edit.line.terminated) append("\\ No newline at end of file\n")
                }
            }
        }
    }
}
