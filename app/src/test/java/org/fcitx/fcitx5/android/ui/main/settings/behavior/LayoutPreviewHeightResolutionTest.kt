/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import org.fcitx.fcitx5.android.input.keyboard.LayoutVariant
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LayoutPreviewHeightResolutionTest {
    private val owner = LayoutJsonUtils.entryKeyOf("rime", "__layer__:number", LayoutVariant.Docked)
    private val split = LayoutJsonUtils.entryKeyOf("rime", "__layer__:number", LayoutVariant.Split)

    @Test fun ordinaryAndSplitEntriesUseTheirOwnMetadataOwnerForBothOrientations() {
        val heights = mapOf("rime" to 25, owner to 50, split to 65)
        val landscapeHeights = mapOf("rime" to 30, owner to 35, split to 60)

        for (entry in listOf(owner, split)) {
            assertEquals(50, resolveLayoutPreviewHeightPercent(entry, false, heights, landscapeHeights))
            assertEquals(35, resolveLayoutPreviewHeightPercent(entry, true, heights, landscapeHeights))
        }
    }

    @Test fun landscapeAndPortraitKeepTheirOwnerAndBaseFallbackOrder() {
        val heights = mapOf("rime" to 25, owner to 50)

        assertEquals(30, resolveLayoutPreviewHeightPercent(split, true, heights, mapOf("rime" to 30)))
        assertEquals(50, resolveLayoutPreviewHeightPercent(split, true, heights, emptyMap()))
        assertEquals(25, resolveLayoutPreviewHeightPercent(split, false, mapOf("rime" to 25), emptyMap()))
        assertEquals(25, resolveLayoutPreviewHeightPercent(split, true, mapOf("rime" to 25), emptyMap()))
        assertNull(resolveLayoutPreviewHeightPercent(split, false, emptyMap(), emptyMap()))
        assertNull(resolveLayoutPreviewHeightPercent(split, true, emptyMap(), emptyMap()))
    }

    @Test fun baseLayoutAndItsSplitEntryAlsoShareTheSavedBaseMetadata() {
        val baseSplit = LayoutJsonUtils.entryKeyOf("rime", null, LayoutVariant.Split)
        val heights = mapOf("rime" to 45, baseSplit to 65)
        val landscapeHeights = mapOf("rime" to 30, baseSplit to 60)

        for (entry in listOf("rime", baseSplit)) {
            assertEquals(45, resolveLayoutPreviewHeightPercent(entry, false, heights, landscapeHeights))
            assertEquals(30, resolveLayoutPreviewHeightPercent(entry, true, heights, landscapeHeights))
        }
    }
}
