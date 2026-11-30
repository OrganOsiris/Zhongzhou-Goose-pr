/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.AuxBarAction
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.InputMethodSubMode
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class VerticalAuxBarPinnedKeyTest {
    private fun withKeyboard(
        position: AuxBarPosition = AuxBarPosition.Left,
        keys: () -> List<KeyDef>,
        block: (BaseKeyboard) -> Unit
    ) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val splitEnabled = AppPrefs.getInstance().keyboard.splitKeyboardEnabled
        val previousSplitEnabled = splitEnabled.getValue()
        val previousManager = ReflectionHelpers.getStaticField<SplitKeyboardStateManager?>(
            SplitKeyboardStateManager::class.java, "instance"
        )
        try {
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", null)
            SplitKeyboardStateManager.init(RuntimeEnvironment.getApplication())
            splitEnabled.setValue(false)
            val mainKey = AlphabetKey("q", "!")
            val rows = List(4) { listOf(mainKey) }
            val keyboard = object : BaseKeyboard(activity.get(), ThemePreset.PixelLight,
                { rows }, { AuxBarConfig(position, 15f, 6.5f, true) }, keys) {
                override fun currentLayoutSignature() = "vertical-aux-pinned-regression"
            }
            activity.get().setContentView(keyboard)
            keyboard.setViewTreeLifecycleOwner(activity.get())
            try {
                block(keyboard)
            } finally {
                keyboard.onDetach()
            }
        } finally {
            splitEnabled.setValue(previousSplitEnabled)
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", previousManager)
            activity.get().finish()
            activity.pause().stop().destroy()
        }
    }

    private fun layout(view: View, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 500, height)
    }

    private fun showTabs(keyboard: BaseKeyboard, height: Int, count: Int = 8) {
        layout(keyboard, height)
        keyboard.updateAuxBarActions((1..count).map { AuxBarAction(it, "tab$it") })
        repeat(3) { layout(keyboard, height) }
    }

    private fun holder(keyboard: BaseKeyboard): LinearLayout =
        ReflectionHelpers.getField(keyboard, "auxBarLastKeyHolder")

    private fun recycler(keyboard: BaseKeyboard): RecyclerView =
        ReflectionHelpers.getField(keyboard, "auxBarScrollableRv")

    @Test fun pinnedKeyKeepsTheNormalHeightButCannotConsumeTheSyllableArea() {
        for (position in listOf(AuxBarPosition.Left, AuxBarPosition.Right)) {
            val oneKey = AlphabetKey("x", "!")
            withKeyboard(position, { listOf(oneKey) }) { keyboard ->
                showTabs(keyboard, 400)
                assertEquals(200, holder(keyboard).height)
                assertEquals(200, recycler(keyboard).height)
                assertTrue(recycler(keyboard).adapter!!.itemCount > 0)
            }
            val fourKeys = List(4) { AlphabetKey("x", "!") }
            withKeyboard(position, { fourKeys }) { keyboard ->
                showTabs(keyboard, 400)
                assertEquals(100, holder(keyboard).height)
                assertEquals(300, recycler(keyboard).height)
            }
        }
    }

    @Test fun scrollingASmallViewportDoesNotCrash() {
        val first = AlphabetKey("x", "!")
        val last = AlphabetKey("y", "!").apply { rowHeightPercent = 90f }
        withKeyboard(keys = { listOf(first, last) }) { keyboard ->
            showTabs(keyboard, 40)
            val rv = recycler(keyboard)
            assertEquals(20, rv.height)
            assertTrue(rv.computeVerticalScrollRange() > rv.computeVerticalScrollExtent())
            rv.scrollBy(0, 3)
            assertTrue(rv.computeVerticalScrollOffset() > 0)
            rv.draw(Canvas(Bitmap.createBitmap(500, 40, Bitmap.Config.ARGB_8888)))
        }
    }

    @Test fun updatingTabsDoesNotInterruptAPressedPinnedKey() {
        for (position in listOf(AuxBarPosition.Left, AuxBarPosition.Right)) {
            val state = TextKeyboardLayoutState().apply {
                auxBarKeys = listOf(mapOf("type" to "AlphabetKey", "main" to "x", "alt" to "!"))
            }
            withKeyboard(position, state::getAuxBarKeyDefs) { keyboard ->
                val actions = mutableListOf<KeyAction>()
                keyboard.keyActionListener = KeyActionListener { action, _ -> actions += action }
                showTabs(keyboard, 400)
                val originalItem = holder(keyboard).getChildAt(0)
                val originalKey = originalItem.tag as KeyView
                val hit = Rect(0, 0, originalKey.width, originalKey.height)
                keyboard.offsetDescendantRectToMyCoords(originalKey, hit)
                assertFalse(hit.isEmpty)
                val downTime = SystemClock.uptimeMillis()
                fun dispatch(action: Int, time: Long) {
                    val event = MotionEvent.obtain(downTime, time, action, hit.exactCenterX(), hit.exactCenterY(), 0)
                    try { assertTrue(keyboard.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN, downTime)
                assertTrue(originalKey.isPressed)
                keyboard.updateAuxBarActions(listOf(AuxBarAction(99, "changed")))
                assertSame(originalItem, holder(keyboard).getChildAt(0))
                assertTrue(originalKey.isPressed)
                dispatch(MotionEvent.ACTION_UP, downTime + 30)
                assertTrue(actions.any { it is KeyAction.FcitxKeyAction && it.act == "x" })

                // Replacing the layout's raw definition must still update the key.
                state.auxBarKeys = listOf(mapOf("type" to "AlphabetKey", "main" to "y", "alt" to "!"))
                keyboard.updateAuxBarActions(listOf(AuxBarAction(100, "next")))
                assertNotSame(originalItem, holder(keyboard).getChildAt(0))
            }
        }
    }

    @Test fun cachedAuxiliaryDefinitionsFollowTheCurrentSubMode() {
        val state = TextKeyboardLayoutState(InputMethodEntry("preview").copy(
            subMode = InputMethodSubMode("one", "one", "")
        ))
        state.auxBarKeys = listOf(mapOf(
            "type" to "AlphabetKey", "main" to "x", "alt" to "!",
            "displayText" to mapOf("one" to "first", "two" to "second")
        ))
        assertEquals("first", (state.getAuxBarKeyDefs().single() as AlphabetKey).displayText)
        state.ime = state.ime!!.copy(subMode = InputMethodSubMode("two", "two", ""))
        assertEquals("second", (state.getAuxBarKeyDefs().single() as AlphabetKey).displayText)
    }

    @Test fun pinnedKeyTracksComposeOverridesAndCleansUpItsRegistration() {
        val key = AlphabetKey("x", "!").apply { composeOverride = SymbolKey("?") }
        withKeyboard(keys = { listOf(key) }) { keyboard ->
            showTabs(keyboard, 400)
            val container = holder(keyboard).getChildAt(0)
            val original = container.tag as KeyView
            original.isPressed = true
            keyboard.onCompositionStateChanged(true)
            assertSame(original, container.tag)
            original.isPressed = false
            ReflectionHelpers.callInstanceMethod<Unit>(keyboard, "flushDeferredComposeRecreations")
            val composed = container.tag as KeyView
            assertNotSame(original, composed)
            assertEquals("?", (composed.def as KeyDef.Appearance.Text).displayText)
            keyboard.onCompositionStateChanged(false)
            assertNotSame(composed, container.tag)
            keyboard.updateAuxBarActions(emptyList())
            assertTrue(ReflectionHelpers.getField<List<*>>(keyboard, "composeAwareKeys").isEmpty())
        }
    }

    @Test fun replacingAuxiliarySpaceViewsDoesNotLeaveThemRegistered() {
        val state = TextKeyboardLayoutState().apply { auxBarKeys = listOf(mapOf("type" to "SpaceKey")) }
        withKeyboard(keys = state::getAuxBarKeyDefs) { keyboard ->
            fun registeredSpaces() = ReflectionHelpers.getField<List<*>>(keyboard, "spaceKeys").size
            repeat(3) { index ->
                keyboard.updateAuxBarActions(listOf(AuxBarAction(index + 1, "a")))
                assertEquals(1, registeredSpaces())
                keyboard.updateAuxBarActions(emptyList())
                assertEquals(1, registeredSpaces())
            }
        }
    }
}
