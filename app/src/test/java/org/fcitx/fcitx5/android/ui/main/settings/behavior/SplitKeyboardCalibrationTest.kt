/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Configuration.ORIENTATION_LANDSCAPE
import android.content.res.Configuration.ORIENTATION_PORTRAIT
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.edit
import androidx.core.view.allViews
import com.google.android.material.button.MaterialButton
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.keyboard.AlphabetKey
import org.fcitx.fcitx5.android.input.keyboard.BaseKeyboard
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.ui.common.SettingsSlider
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "w1000dp-h1200dp-port-mdpi",
    application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class]
)
class SplitKeyboardCalibrationTest {
    private lateinit var manager: SplitKeyboardStateManager

    @Before fun setUp() {
        SplitKeyboardStateManager.init(RuntimeEnvironment.getApplication())
        manager = SplitKeyboardStateManager.getInstance()
        val prefs = AppPrefs.getInstance().keyboard
        prefs.splitKeyboardEnabled.sharedPreferences.edit {
            prefs.splitKeyboardCalibrationPrefs.forEach { remove(it.key) }
            putBoolean(prefs.splitKeyboardEnabled.key, true)
            putInt(prefs.splitKeyboardThreshold.key, 680)
            putInt(prefs.splitKeyboardGapPercent.key, 29)
        }
    }

    @Test fun calibrationEditsTheSelectedOrientationAndRestoresItsControls() {
        val controller = Robolectric.buildActivity(SplitKeyboardCalibrationActivity::class.java).setup()
        try {
            var activity = controller.get()
            fun sliders() = activity.window.decorView.allViews.filterIsInstance<SettingsSlider>().toList()
            fun clickButton(textId: Int) {
                val button = activity.window.decorView.allViews.filterIsInstance<MaterialButton>()
                    .first { it.text.toString() == activity.getString(textId) }
                button.performClick()
            }

            assertEquals(listOf(380, 24), sliders().map { it.progress })
            assertEquals(680, manager.getSplitKeyboardThreshold(ORIENTATION_LANDSCAPE))
            assertEquals(29, manager.getSplitGapPercent(ORIENTATION_LANDSCAPE))

            val (thresholdSlider, gapSlider) = sliders()
            setSliderProgress(thresholdSlider, 1200)
            setSliderProgress(gapSlider, 35)
            assertEquals(1500, manager.getSplitKeyboardThreshold(ORIENTATION_PORTRAIT))
            assertEquals(40, manager.getSplitGapPercent(ORIENTATION_PORTRAIT))
            assertFalse(manager.shouldUseSplitKeyboardForWidthDp(ORIENTATION_PORTRAIT, 1499))
            assertTrue(manager.shouldUseSplitKeyboardForWidthDp(ORIENTATION_PORTRAIT, 1500))

            clickButton(R.string.landscape)
            assertEquals(listOf(380, 24), sliders().map { it.progress })
            clickButton(R.string.split_keyboard_reset)
            assertEquals(listOf(170, 15), sliders().map { it.progress })
            assertEquals(470, manager.getSplitKeyboardThreshold(ORIENTATION_LANDSCAPE))
            assertEquals(20, manager.getSplitGapPercent(ORIENTATION_LANDSCAPE))
            assertEquals(1500, manager.getSplitKeyboardThreshold(ORIENTATION_PORTRAIT))
            assertEquals(40, manager.getSplitGapPercent(ORIENTATION_PORTRAIT))

            controller.recreate()
            activity = controller.get()
            assertEquals(listOf(170, 15), sliders().map { it.progress })
            clickButton(R.string.portrait)
            assertEquals(listOf(1200, 35), sliders().map { it.progress })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun attachedKeyboardUpdatesSplitLayoutAndGapWhenRotatedAtTheSameWidth() {
        manager.setCalibration(ORIENTATION_PORTRAIT, 1500, 20)
        manager.setCalibration(ORIENTATION_LANDSCAPE, 800, 40)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val host = controller.get()
        val keyboard = TestKeyboard(host)
        val initialConfig = Configuration(keyboard.resources.configuration)
        try {
            host.setContentView(keyboard)
            controller.visible()
            keyboard.measure(
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
            )
            keyboard.layout(0, 0, 1000, 200)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(keyboard.isSplit)

            keyboard.rotateTo(ORIENTATION_LANDSCAPE)
            assertTrue(keyboard.isSplit)
            assertEquals(0.30f, keyboard.firstKeyWidthFraction, 0.001f)

            keyboard.rotateTo(ORIENTATION_PORTRAIT)
            assertFalse(keyboard.isSplit)
            manager.setSplitKeyboardThreshold(ORIENTATION_PORTRAIT, 900)
            keyboard.refreshStyle()
            assertTrue(keyboard.isSplit)
            assertEquals(0.40f, keyboard.firstKeyWidthFraction, 0.001f)

            keyboard.rotateTo(ORIENTATION_LANDSCAPE)
            assertTrue(keyboard.isSplit)
            assertEquals(0.30f, keyboard.firstKeyWidthFraction, 0.001f)

            AppPrefs.getInstance().keyboard.splitKeyboardEnabled.setValue(false)
            keyboard.refreshStyle()
            assertFalse(keyboard.isSplit)
        } finally {
            keyboard.rotateTo(initialConfig.orientation)
            controller.pause().stop().destroy()
        }
    }

    private fun setSliderProgress(slider: SettingsSlider, progress: Int) {
        assertTrue(slider.accessibilityNodeProvider.performAction(
            0,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, progress.toFloat()) }
        ))
    }

    private class TestKeyboard(context: Context) : BaseKeyboard(
        context, ThemePreset.PixelLight, { listOf(listOf(AlphabetKey("a", "1"), AlphabetKey("b", "2"))) }
    ) {
        override fun currentLayoutSignature() = "split-calibration-test"

        val isSplit get() = isSplitLayout

        val firstKeyWidthFraction: Float
            get() = (allViews.filterIsInstance<KeyView>().first().layoutParams as ConstraintLayout.LayoutParams)
                .matchConstraintPercentWidth

        @Suppress("DEPRECATION")
        fun rotateTo(orientation: Int) {
            val configuration = Configuration(resources.configuration).apply { this.orientation = orientation }
            resources.updateConfiguration(configuration, null)
            dispatchConfigurationChanged(configuration)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
