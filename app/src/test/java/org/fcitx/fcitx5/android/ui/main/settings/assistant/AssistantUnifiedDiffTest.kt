/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class AssistantUnifiedDiffTest {
    private fun text(lines: List<String>) = lines.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n")
    private fun changedLines(diff: String) = diff.lines().filter {
        (it.startsWith('-') && !it.startsWith("--- ")) || (it.startsWith('+') && !it.startsWith("+++ "))
    }

    @Test fun sparseChangesHaveSeparateHunksAndExactlyThreeContextLines() {
        val before = text((1..40).map { "line-" + it })
        val after = before.replace("line-9\n", "changed-9\n").replace("line-31\n", "changed-31\n")
        val diff = AssistantUnifiedDiff.diff(before, after)
        assertEquals("""
            --- before.json
            +++ after.json
            @@ -6,7 +6,7 @@
             line-6
             line-7
             line-8
            -line-9
            +changed-9
             line-10
             line-11
             line-12
            @@ -28,7 +28,7 @@
             line-28
             line-29
             line-30
            -line-31
            +changed-31
             line-32
             line-33
             line-34
        """.trimIndent() + "\n", diff)
        assertEquals(after, UnifiedDiffTestSupport.apply(before, diff))
    }

    @Test fun adjacentContextsMergeIntoOneHunk() {
        val before = text((1..16).map { "line-" + it })
        val after = before.replace("line-5\n", "changed-5\n").replace("line-12\n", "changed-12\n")
        val diff = AssistantUnifiedDiff.diff(before, after)
        assertEquals(1, diff.lines().count { it.startsWith("@@ ") })
        assertTrue(diff.contains("@@ -2,14 +2,14 @@\n"))
        assertEquals(after, UnifiedDiffTestSupport.apply(before, diff))
    }

    @Test fun emptyInputAndPureInsertDeleteUseStandardZeroLengthRanges() {
        assertEquals("", AssistantUnifiedDiff.diff("", ""))
        assertEquals("", AssistantUnifiedDiff.diff("unchanged", "unchanged"))
        val insert = AssistantUnifiedDiff.diff("", "one\n")
        assertEquals("--- before.json\n+++ after.json\n@@ -0,0 +1,1 @@\n+one\n", insert)
        assertEquals("one\n", UnifiedDiffTestSupport.apply("", insert))
        val delete = AssistantUnifiedDiff.diff("one\n", "")
        assertEquals("--- before.json\n+++ after.json\n@@ -1,1 +0,0 @@\n-one\n", delete)
        assertEquals("", UnifiedDiffTestSupport.apply("one\n", delete))
    }

    @Test fun insertionsAndDeletionsKeepAccurateOffsetsInLaterHunks() {
        val old = (1..50).map { "line-" + it }
        val next = old.toMutableList().apply {
            addAll(5, listOf("insert-a", "insert-b"))
            remove("line-35")
            remove("line-36")
        }
        val diff = AssistantUnifiedDiff.diff(text(old), text(next))
        assertEquals(2, diff.lines().count { it.startsWith("@@ ") })
        assertEquals(listOf("+insert-a", "+insert-b", "-line-35", "-line-36"), changedLines(diff))
        assertEquals(text(next), UnifiedDiffTestSupport.apply(text(old), diff))
    }

    @Test fun finalNewlineAndCrLfChangesRemainVisibleAndReconstructable() {
        val diff = AssistantUnifiedDiff.diff("one", "one\n")
        assertEquals("--- before.json\n+++ after.json\n@@ -1,1 +1,1 @@\n-one\n\\ No newline at end of file\n+one\n", diff)
        assertEquals("one\n", UnifiedDiffTestSupport.apply("one", diff))
        listOf("one\n" to "one", "one\r\n" to "one\n", "" to "no newline").forEach { (before, after) ->
            assertEquals(after, UnifiedDiffTestSupport.apply(before, AssistantUnifiedDiff.diff(before, after)))
        }
    }

    @Test fun stableJsonSortsObjectsRecursivelyWithoutChangingArraysOrEscapedValues() {
        val first = Json.parseToJsonElement("""{"z":{"b":2,"a":1},"array":[{"z":2,"a":1},0],"a":true}""")
        val reordered = Json.parseToJsonElement("""{"a":true,"array":[{"a":1,"z":2},0],"z":{"a":1,"b":2}}""")
        val before = AssistantUnifiedDiff.stableJson(first)
        assertEquals(before, AssistantUnifiedDiff.stableJson(reordered))
        assertEquals(first, Json.parseToJsonElement(before))
        val escaped = "quote \" slash \\ newline\n tab\t 中😀"
        val value = buildJsonObject { put("label", escaped); put("array", buildJsonArray { add(2); add(1) }) }
        val serialized = AssistantUnifiedDiff.stableJson(value)
        assertEquals(value, Json.parseToJsonElement(serialized))
        assertTrue(serialized.contains("\\\""))
        assertTrue(serialized.contains("\\\\"))
        assertTrue(serialized.contains("\\n"))
        assertTrue(serialized.indexOf("2") < serialized.indexOf("1"))
    }

    @Test fun repeatedLinesAndRandomInsertDeleteReplaceEditsRoundTrip() {
        val random = Random(33)
        val vocabulary = listOf("{", "}", "", "same", "body-a", "body-b")
        repeat(300) {
            val old = MutableList(random.nextInt(65)) { vocabulary[random.nextInt(vocabulary.size)] }
            val next = old.toMutableList()
            repeat(random.nextInt(1, 25)) {
                when (random.nextInt(3)) {
                    0 -> next.add(random.nextInt(next.size + 1), vocabulary[random.nextInt(vocabulary.size)])
                    1 -> if (next.isNotEmpty()) next.removeAt(random.nextInt(next.size))
                    else -> if (next.isNotEmpty()) next[random.nextInt(next.size)] = vocabulary[random.nextInt(vocabulary.size)]
                }
            }
            val before = text(old).let { if (random.nextBoolean()) it.removeSuffix("\n") else it }
            val after = text(next).let { if (random.nextBoolean()) it.removeSuffix("\n") else it }
            assertEquals("Round " + it, after, UnifiedDiffTestSupport.apply(before, AssistantUnifiedDiff.diff(before, after)))
        }
    }

    @Test fun manyDistantHunksKeepLineNumbersAndUnchangedLinesNeutral() {
        val old = (0 until 4096).map { "line-" + it }
        val next = old.mapIndexed { index, line -> if (index % 64 == 32) "changed-" + index else line }
        val diff = AssistantUnifiedDiff.diff(text(old), text(next))
        assertEquals(64, diff.lines().count { it.startsWith("@@ ") })
        assertEquals(128, changedLines(diff).size)
        assertEquals(text(next), UnifiedDiffTestSupport.apply(text(old), diff))
    }

    @Test(timeout = 15_000) fun boundedSearchFallbackKeepsSharedAnchorsAndEveryRealChange() {
        val old = (0 until 18_000).map { if (it % 113 == 0) "unchanged-" + it else "old-" + it }
        val next = old.mapIndexed { index, line -> if (index % 113 == 0) line else "new-" + index }
        val before = text(old)
        val after = text(next)
        assertTrue(before.toByteArray().size <= 256 * 1024)
        assertTrue(after.toByteArray().size <= 256 * 1024)
        val diff = AssistantUnifiedDiff.diff(before, after)
        val changed = changedLines(diff)
        assertFalse(changed.any { it.contains("unchanged-") })
        assertEquals(old.count { !it.startsWith("unchanged-") } * 2, changed.size)
        assertEquals(after, UnifiedDiffTestSupport.apply(before, diff))
    }

    @Test(timeout = 15_000) fun full256KiBReplacementIsCompleteWithRepetitiveInput() {
        val before = "a\n".repeat(128 * 1024)
        val after = "b\n".repeat(128 * 1024)
        assertEquals(256 * 1024, before.toByteArray().size)
        val diff = AssistantUnifiedDiff.diff(before, after)
        assertTrue(diff.contains("@@ -1,131072 +1,131072 @@\n"))
        assertEquals(after, UnifiedDiffTestSupport.apply(before, diff))
    }
}

/** Independent patch reader: validates coordinates, context, deletions and both hunk counts. */
internal object UnifiedDiffTestSupport {
    private val header = Regex("""@@ -(\d+),(\d+) \+(\d+),(\d+) @@""")
    fun apply(before: String, diff: String): String {
        if (diff.isEmpty()) return before
        val finalNewline = before.endsWith('\n')
        val raw = before.splitToSequence('\n').toMutableList().apply {
            if (finalNewline || before.isEmpty()) removeAt(lastIndex)
        }
        val source = raw.mapIndexed { index, line -> line + if (index == raw.lastIndex && !finalNewline) "" else "\n" }
        val patch = diff.removeSuffix("\n").split('\n')
        assertTrue(patch[0].startsWith("--- "))
        assertTrue(patch[1].startsWith("+++ "))
        val output = mutableListOf<String>()
        var cursor = 0
        var index = 2
        while (index < patch.size) {
            val match = checkNotNull(header.matchEntire(patch[index++])) { "Invalid hunk header" }
            val (oldStart, oldCount, newStart, newCount) = match.groupValues.drop(1).map(String::toInt)
            val from = oldStart - if (oldCount == 0) 0 else 1
            assertTrue("Overlapping or invalid hunk", from in cursor..source.size)
            while (cursor < from) output += source[cursor++]
            assertEquals(newStart - if (newCount == 0) 0 else 1, output.size)
            var oldSeen = 0
            var newSeen = 0
            while (index < patch.size && !patch[index].startsWith("@@ ")) {
                val line = patch[index++]
                assertTrue("Missing line tag", line.isNotEmpty())
                val terminated = index >= patch.size || patch[index] != "\\ No newline at end of file"
                if (!terminated) index++
                val value = line.substring(1) + if (terminated) "\n" else ""
                when (line[0]) {
                    ' ' -> { assertEquals(source[cursor++], value); output += value; oldSeen++; newSeen++ }
                    '-' -> { assertEquals(source[cursor++], value); oldSeen++ }
                    '+' -> { output += value; newSeen++ }
                    else -> error("Invalid line tag: " + line)
                }
            }
            assertEquals(oldCount, oldSeen)
            assertEquals(newCount, newSeen)
        }
        while (cursor < source.size) output += source[cursor++]
        return output.joinToString("")
    }
}
