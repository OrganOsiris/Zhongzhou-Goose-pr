/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class KeyEffectViewTest {
    @Test fun supplementaryHanStaysOneGlyphAndLongPastesAreBounded() {
        val view = effectView().apply {
            landedAllowAlpha = false
            landedAllowSymbol = false
        }
        view.onCommitText("a!𠮷")
        val batches = ReflectionHelpers.getField<ArrayDeque<Any>>(view, "landedBatches")
        val glyph = ReflectionHelpers.getField<List<Any>>(batches.single(), "particles").single()
        assertEquals("𠮷", ReflectionHelpers.getField<String>(glyph, "glyph"))

        repeat(10) { view.onCommitText("汉".repeat(3000)) }
        assertEquals(4, batches.size)
        assertEquals(64, batches.sumOf { ReflectionHelpers.getField<List<Any>>(it, "particles").size })
        view.clear()
        view.onCommitText(" ".repeat(600) + "汉")
        assertTrue(batches.isEmpty())
    }

    @Test fun continuousTrailKeepsOnlyBoundedAndAlignedSegments() {
        val view = effectView().apply { style = KeyEffectStyle.DRAGON }
        repeat(500) { index ->
            view.onKeyHit(20f + 50f * (index % 5), 50f, 48f, 48f)
        }
        val batches = ReflectionHelpers.getField<ArrayDeque<Any>>(view, "batches")
        val batch = batches.single()
        val chain = ReflectionHelpers.getField<Any>(batch, "chain")
        val segments = ReflectionHelpers.getField<List<Any>>(chain, "segments")
        assertEquals(32, segments.size)
        assertEquals(segments.size, ReflectionHelpers.getField<List<Any>>(batch, "segPlanStart").size)
        assertEquals(segments.size, ReflectionHelpers.getField<List<Any>>(batch, "segPlanDur").size)
        view.clear()
        assertTrue(batches.isEmpty())
    }

    private fun effectView() = KeyEffectView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 300, 160)
    }
}
