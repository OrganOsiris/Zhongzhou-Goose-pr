/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import org.junit.Assert.assertEquals
import org.junit.Test

class TokenizedClipboardAdapterTest {

    @Test
    fun draggingBackwardsRestoresTokensOutsideCurrentRange() {
        val selected = mutableSetOf<Int>()
        val original = mutableMapOf<Int, Boolean>()

        applyDragSelection(selected, original, true, null, 2..2)
        applyDragSelection(selected, original, true, 2..2, 2..5)
        applyDragSelection(selected, original, true, 2..5, 2..3)

        assertEquals(setOf(2, 3), selected)
    }

    @Test
    fun draggingBackwardsRestoresPreviousSelectionState() {
        val selected = mutableSetOf(0, 1, 2, 5)
        val original = mutableMapOf<Int, Boolean>()

        applyDragSelection(selected, original, false, null, 2..2)
        applyDragSelection(selected, original, false, 2..2, 2..5)
        applyDragSelection(selected, original, false, 2..5, 2..3)

        assertEquals(setOf(0, 1, 5), selected)
    }

    @Test
    fun draggingPastTheStartKeepsUnvisitedTokensUntouched() {
        val selected = mutableSetOf(0, 4)
        val original = mutableMapOf<Int, Boolean>()

        applyDragSelection(selected, original, true, null, 4..4)
        applyDragSelection(selected, original, true, 4..4, 1..4)

        assertEquals(setOf(0, 1, 2, 3, 4), selected)
    }

    @Test
    fun changedIndicesOnlyCoverTouchedTokens() {
        val selected = mutableSetOf<Int>()
        val original = mutableMapOf<Int, Boolean>()

        assertEquals(setOf(1), applyDragSelection(selected, original, true, null, 1..1))
        assertEquals(setOf(2, 3), applyDragSelection(selected, original, true, 1..1, 1..3))
        assertEquals(emptySet<Int>(), applyDragSelection(selected, original, true, 1..3, 1..3))
    }
}
