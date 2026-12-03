/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.google.android.material.appbar.MaterialToolbar as Toolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.DEFAULT_GAP
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.DEFAULT_THRESHOLD
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.GAP_MAX
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.GAP_MIN
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.THRESHOLD_MAX
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.Companion.THRESHOLD_MIN
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.ui.common.SettingsSlider as SeekBar
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.preview.PreviewKeyBlurMaskView
import org.fcitx.fcitx5.android.ui.main.settings.preview.PreviewInputMethodEntry
import org.fcitx.fcitx5.android.utils.DeviceInfoCollector
import org.fcitx.fcitx5.android.utils.DeviceType
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp
import splitties.views.backgroundColor

/**
 * Split keyboard calibration activity.
 *
 * Features:
 * 1. Real TextKeyboard preview for split effect
 * 2. Real-time threshold and gap adjustment
 * 3. Automatic recommended values
 * 4. Support for foldable devices with multiple DPI
 */
class SplitKeyboardCalibrationActivity : SettingsUiActivity() {
    // 校准页预览要照搬用户真实键盘的外观：布局名跟随真实输入法，避免回退到内置 QWERTY 丢逐键配色
    private val previewIme = PreviewInputMethodEntry.createRealLayoutPreview(TextKeyboard.ime)

    private lateinit var toolbar: Toolbar
    private lateinit var previewKeyboardContainer: FrameLayout
    private var previewKeyboard: TextKeyboard? = null
    private val previewBlurMask by lazy { PreviewKeyBlurMaskView(this) }

    private lateinit var thresholdSeekBar: SeekBar
    private lateinit var gapSeekBar: SeekBar
    private lateinit var thresholdValueText: TextView
    private lateinit var gapValueText: TextView
    private lateinit var deviceInfoText: TextView
    private lateinit var orientationSelector: MaterialButtonToggleGroup
    private lateinit var previewOrientationHint: TextView
    private val portraitButtonId = View.generateViewId()
    private val landscapeButtonId = View.generateViewId()

    private val splitKeyboardManager by lazy { SplitKeyboardStateManager.getInstance() }
    private val prefs by lazy { AppPrefs.getInstance() }
    private val keyboardPrefs by lazy { prefs.keyboard }

    private var deviceInfo: DeviceInfoCollector.DeviceInfo? = null
    private var shouldEnforceLowercaseAfterRotation: Boolean = false
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var calibrationOrientation: Int = Configuration.ORIENTATION_PORTRAIT
    private val screenOrientation: Int
        get() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            Configuration.ORIENTATION_LANDSCAPE
        } else {
            Configuration.ORIENTATION_PORTRAIT
        }

    private val refreshPreview = Runnable {
        updatePreview()
        updateDeviceInfo()
    }

    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        // Refresh preview when keyboard size settings change
        if (key == keyboardPrefs.keyboardHeightPercent.key ||
            key == keyboardPrefs.keyboardHeightPercentLandscape.key ||
            key == keyboardPrefs.keyboardSidePadding.key ||
            key == keyboardPrefs.keyboardSidePaddingLandscape.key ||
            key == keyboardPrefs.splitKeyboardEnabled.key ||
            keyboardPrefs.splitKeyboardCalibrationPrefs.any { it.key == key }) {
            updateCalibrationControls()
            previewKeyboardContainer.removeCallbacks(refreshPreview)
            previewKeyboardContainer.post(refreshPreview)
        }
    }

    companion object {
        private const val CALIBRATION_ORIENTATION = "calibrationOrientation"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastOrientation = screenOrientation
        calibrationOrientation = savedInstanceState?.getInt(CALIBRATION_ORIENTATION, lastOrientation)
            ?: lastOrientation
        setContentView(createContent())
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.split_keyboard_calibration_title)
        deviceInfo = DeviceInfoCollector.collect(this)
        updateCalibrationControls()
        refreshPreview.run()
        keyboardPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(CALIBRATION_ORIENTATION, calibrationOrientation)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            finish()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onDestroy() {
        super.onDestroy()
        previewKeyboardContainer.removeCallbacks(refreshPreview)
        previewKeyboard?.onDetach()
        previewKeyboard = null
        previewBlurMask.bindKeyboard(null)
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val orientation = screenOrientation
        if (orientation != lastOrientation) {
            shouldEnforceLowercaseAfterRotation = true
            lastOrientation = orientation
            calibrationOrientation = orientation
        }
        deviceInfo = DeviceInfoCollector.collect(this)
        updateCalibrationControls()
        previewKeyboardContainer.removeCallbacks(refreshPreview)
        refreshPreview.run()
    }

    private fun createContent(): View {
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            backgroundColor = settingsColor(android.R.attr.colorBackground)
        }

        toolbar = Toolbar(this).apply {
            setBackgroundColor(settingsColor(com.google.android.material.R.attr.colorSurfaceContainer))
        }
        mainLayout.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
        }
        val contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(contentLayout, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        contentLayout.addView(deviceInfoPanel(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(16), dp(8), dp(16), dp(8))
        })

        contentLayout.addView(previewSection(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        contentLayout.addView(controlPanel(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(16), dp(8), dp(16), dp(16))
        })

        mainLayout.addView(scrollView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0
        ).apply {
            weight = 1f
        })

        return mainLayout
    }

    private fun deviceInfoPanel(): View {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            backgroundColor = settingsColor(android.R.attr.colorButtonNormal)
        }

        layout.addView(TextView(this).apply {
            text = getString(R.string.split_keyboard_device_info)
            textSize = 15f
            setTextColor(settingsColor(android.R.attr.textColorPrimary))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(12), dp(10), dp(12), dp(4))
        })

        deviceInfoText = TextView(this).apply {
            textSize = 13f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
        }
        layout.addView(deviceInfoText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(12), 0, dp(12), dp(10))
        })

        return layout
    }

    private fun previewSection(): View {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        previewKeyboardContainer = FrameLayout(this).apply {
            backgroundColor = settingsColor(android.R.attr.colorButtonNormal)
            minimumHeight = dp(200)
        }
        layout.addView(previewKeyboardContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(16), dp(8), dp(16), dp(8))
        })

        return layout
    }

    private fun controlPanel(): View {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        layout.addView(TextView(this).apply {
            setText(R.string.split_keyboard_calibration_orientation)
            textSize = 14f
            setTextColor(settingsColor(android.R.attr.textColorPrimary))
        }, controlRowParams())

        orientationSelector = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            listOf(portraitButtonId to R.string.portrait, landscapeButtonId to R.string.landscape)
                .forEach { (buttonId, title) ->
                    addView(MaterialButton(
                        this@SplitKeyboardCalibrationActivity, null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle
                    ).apply {
                        id = buttonId
                        setText(title)
                        isAllCaps = false
                        minHeight = dp(48)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
            addOnButtonCheckedListener { _, buttonId, checked ->
                val orientation = if (buttonId == landscapeButtonId) Configuration.ORIENTATION_LANDSCAPE
                    else Configuration.ORIENTATION_PORTRAIT
                if (checked && calibrationOrientation != orientation) {
                    calibrationOrientation = orientation
                    updateCalibrationControls()
                }
            }
        }
        layout.addView(orientationSelector, controlRowParams())

        previewOrientationHint = TextView(this).apply {
            setText(R.string.split_keyboard_calibration_preview_orientation)
            textSize = 12f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
        }
        layout.addView(previewOrientationHint, controlRowParams())

        val thresholdRow = createSeekBarRow(
            title = getString(R.string.split_keyboard_threshold_label),
            minValue = THRESHOLD_MIN,
            maxValue = THRESHOLD_MAX,
            initialValue = splitKeyboardManager.getSplitKeyboardThreshold(calibrationOrientation),
            onValueChanged = { splitKeyboardManager.setSplitKeyboardThreshold(calibrationOrientation, it) },
            valueTextProvider = { "$it dp" }
        )
        layout.addView(thresholdRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        thresholdSeekBar = thresholdRow.findViewById<SeekBar>(R.id.seekbar)
        thresholdValueText = thresholdRow.findViewById<TextView>(R.id.value_text)

        val gapRow = createSeekBarRow(
            title = getString(R.string.split_keyboard_gap_label),
            minValue = GAP_MIN,
            maxValue = GAP_MAX,
            initialValue = splitKeyboardManager.getSplitGapPercent(calibrationOrientation),
            onValueChanged = { splitKeyboardManager.setSplitGapPercent(calibrationOrientation, it) },
            valueTextProvider = { "$it %" }
        )
        layout.addView(gapRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        gapSeekBar = gapRow.findViewById<SeekBar>(R.id.seekbar)
        gapValueText = gapRow.findViewById<TextView>(R.id.value_text)

        val buttonLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        buttonLayout.addView(MaterialButton(this).apply {
            text = getString(R.string.split_keyboard_auto_calibrate)
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { autoCalibrate() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
            setMargins(dp(16), dp(8), dp(8), dp(8))
        })

        buttonLayout.addView(MaterialButton(this).apply {
            text = getString(R.string.split_keyboard_reset)
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { resetToDefaults() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
            setMargins(dp(8), dp(8), dp(16), dp(8))
        })

        layout.addView(buttonLayout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        return layout
    }

    private fun controlRowParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        setMargins(dp(16), 0, dp(16), dp(4))
    }

    private fun updateCalibrationControls() {
        orientationSelector.check(
            if (calibrationOrientation == Configuration.ORIENTATION_LANDSCAPE) landscapeButtonId else portraitButtonId
        )
        previewOrientationHint.isVisible = calibrationOrientation != screenOrientation
        val threshold = splitKeyboardManager.getSplitKeyboardThreshold(calibrationOrientation)
        val gap = splitKeyboardManager.getSplitGapPercent(calibrationOrientation)
        thresholdSeekBar.progress = threshold - THRESHOLD_MIN
        gapSeekBar.progress = gap - GAP_MIN
        thresholdValueText.text = "$threshold dp"
        gapValueText.text = "$gap %"
    }

    private fun createSeekBarRow(
        title: String,
        minValue: Int,
        maxValue: Int,
        initialValue: Int,
        onValueChanged: (Int) -> Unit,
        valueTextProvider: (Int) -> String = { "$it" }
    ): View {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        headerLayout.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(settingsColor(android.R.attr.textColorPrimary))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            weight = 1f
        })

        val valueTextView = TextView(this).apply {
            id = R.id.value_text
            text = valueTextProvider(initialValue)
            textSize = 14f
            setTextColor(settingsColor(android.R.attr.colorAccent))
            minWidth = dp(60)
            gravity = Gravity.END
        }
        headerLayout.addView(valueTextView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        layout.addView(headerLayout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        layout.addView(SeekBar(this).apply {
            id = R.id.seekbar
            isSaveEnabled = false
            max = maxValue - minValue
            progress = initialValue - minValue

            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val value = progress + minValue
                        valueTextView.text = valueTextProvider(value)
                        onValueChanged(value)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {}
            })
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, dp(4), 0, dp(4))
        })

        return layout
    }

    private fun updatePreview() {
        previewKeyboardContainer.removeAllViews()
        previewKeyboard?.onDetach()
        previewKeyboard = null
        previewBlurMask.bindKeyboard(null)
        TextKeyboard.cachedLayoutJsonMap = null

        try {
            val theme = ThemeManager.activeTheme
            val keyBorder = ThemeManager.prefs.keyBorder.getValue()
            // Match InputView behavior, including custom background images.
            previewKeyboardContainer.background = theme.backgroundDrawable(keyBorder)
            previewKeyboardContainer.addView(
                previewBlurMask,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            val displayMetrics = resources.displayMetrics
            val screenHeight = displayMetrics.heightPixels

            val heightPercent = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE ->
                    keyboardPrefs.keyboardHeightPercentLandscape.getValue()
                else -> keyboardPrefs.keyboardHeightPercent.getValue()
            }
            val keyboardHeight = screenHeight * heightPercent / 100

            val sidePaddingDp = when (resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE ->
                    keyboardPrefs.keyboardSidePaddingLandscape.getValue()
                else -> keyboardPrefs.keyboardSidePadding.getValue()
            }
            val sidePaddingPx = (sidePaddingDp * displayMetrics.density).toInt()

            previewKeyboard = TextKeyboard(this, theme, previewIme, isPreview = true).apply {
                val layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    keyboardHeight
                )
                layoutParams.setMargins(sidePaddingPx, 0, sidePaddingPx, 0)

                previewKeyboardContainer.addView(this, layoutParams)
                addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                    if (right - left != oldRight - oldLeft) updateDeviceInfo()
                }
                onAttach()
                setTextScale(1.0f)
                setHorizontalGapScale(splitKeyboardManager.getSplitGapPercent(screenOrientation) / 100f)
                onInputMethodUpdate(previewIme)
                updateSplitState()
                previewBlurMask.applyTheme(theme, keyBorder)
                previewBlurMask.bindKeyboard(this)
                post { previewBlurMask.refreshMask(hierarchyChanged = true) }

                if (shouldEnforceLowercaseAfterRotation) {
                    enforcePreviewLowercase()
                    shouldEnforceLowercaseAfterRotation = false
                }
            }

            // Update container height to match keyboard height, avoiding wasted vertical space
            previewKeyboardContainer.updateLayoutParams {
                height = keyboardHeight
            }
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.split_keyboard_preview_load_failed, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateSplitState() {
        // Use the same measured width as the real preview keyboard, without simulated padding.
        previewKeyboardContainer.setPadding(0, 0, 0, 0)
        previewBlurMask.refreshMask()
    }

    private fun enforcePreviewLowercase() {
        previewKeyboard?.let { keyboard ->
            keyboard.post {
                if (previewKeyboard === keyboard) {
                    keyboard.onAttach()
                    keyboard.onInputMethodUpdate(previewIme)
                }
            }
        }
    }

    private fun previewKeyboardWidthDp(): Int {
        val keyboardPrefs = prefs.keyboard
        val density = resources.displayMetrics.density
        val sidePadding = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            keyboardPrefs.keyboardSidePaddingLandscape.getValue()
        } else keyboardPrefs.keyboardSidePadding.getValue()
        val margins = previewKeyboardContainer.layoutParams as? ViewGroup.MarginLayoutParams
        val containerWidth = previewKeyboardContainer.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels - (margins?.leftMargin ?: 0) - (margins?.rightMargin ?: 0))
        val previewWidth = previewKeyboard?.width?.takeIf { it > 0 }
            ?: (containerWidth - (2 * sidePadding * density).toInt())
        return (previewWidth.coerceAtLeast(0) / density).toInt()
    }

    private fun updateDeviceInfo() {
        val info = deviceInfo ?: return
        val keyboardWidth = previewKeyboardWidthDp()
        val orientation = when (screenOrientation) {
            Configuration.ORIENTATION_LANDSCAPE -> getString(R.string.split_keyboard_orientation_landscape)
            else -> getString(R.string.split_keyboard_orientation_portrait)
        }
        val threshold = splitKeyboardManager.getSplitKeyboardThreshold(screenOrientation)
        val gap = splitKeyboardManager.getSplitGapPercent(screenOrientation)
        val willSplit = splitKeyboardManager.shouldUseSplitKeyboardForWidthDp(screenOrientation, keyboardWidth)
        val (recommendedThreshold, reason) = calculateRecommendedThreshold(info)

        val infoText = buildString {
            appendLine("${getString(R.string.split_keyboard_info_type)}: ${info.deviceType.getLocalizedName()}  ${getString(R.string.split_keyboard_info_orientation)}: $orientation  ${getString(R.string.split_keyboard_info_min_width)}: ${info.smallestWidthDp}dp")
            appendLine("${getString(R.string.split_keyboard_info_keyboard_width)}: ${keyboardWidth}dp  ${getString(R.string.split_keyboard_info_split)}: ${if (willSplit) getString(R.string.split_keyboard_split_yes) else getString(R.string.split_keyboard_split_no)}")
            appendLine("${getString(R.string.split_keyboard_info_threshold)}: ${threshold}dp  ${getString(R.string.split_keyboard_info_gap)}: ${gap}%")
            append("${getString(R.string.split_keyboard_info_recommended)}: ${recommendedThreshold}dp ($reason)")
            if (info.hasMultipleScreens) {
                append("  ${getString(R.string.split_keyboard_info_multi_screen)}: ${info.screenConfigs.size}")
            }
        }

        deviceInfoText.text = infoText
    }

    private fun calculateRecommendedThreshold(info: DeviceInfoCollector.DeviceInfo): Pair<Int, String> {
        return when (info.deviceType) {
            DeviceType.TABLET -> 420 to getString(R.string.split_keyboard_recommend_reason_tablet)
            DeviceType.FOLDABLE -> {
                if (info.hasMultipleScreens) {
                    val minSmallestWidth = info.screenConfigs.minOfOrNull { it.smallestWidthDp } ?: 440
                    440 to getString(R.string.split_keyboard_recommend_reason_foldable_multi, minSmallestWidth)
                } else {
                    440 to getString(R.string.split_keyboard_recommend_reason_foldable)
                }
            }
            DeviceType.LARGE_PHONE -> 520 to getString(R.string.split_keyboard_recommend_reason_large_phone)
            DeviceType.SMALL_PHONE -> 500 to getString(R.string.split_keyboard_recommend_reason_small_phone)
            DeviceType.PHONE -> 470 to getString(R.string.split_keyboard_recommend_reason_phone)
        }
    }

    private fun DeviceType.getLocalizedName(): String {
        return when (this) {
            DeviceType.TABLET -> getString(R.string.split_keyboard_device_type_tablet)
            DeviceType.FOLDABLE -> getString(R.string.split_keyboard_device_type_foldable)
            DeviceType.LARGE_PHONE -> getString(R.string.split_keyboard_device_type_large_phone)
            DeviceType.SMALL_PHONE -> getString(R.string.split_keyboard_device_type_small_phone)
            DeviceType.PHONE -> getString(R.string.split_keyboard_device_type_phone)
        }
    }

    private fun autoCalibrate() {
        val info = deviceInfo ?: return

        val (recommended, reason) = calculateRecommendedThreshold(info)

        val recommendedGap = when (info.deviceType) {
            DeviceType.TABLET -> 25
            DeviceType.FOLDABLE -> 20
            else -> 18
        }
        splitKeyboardManager.setCalibration(calibrationOrientation, recommended, recommendedGap)

        Toast.makeText(this, getString(R.string.split_keyboard_auto_calibrate_toast, recommended, recommendedGap, reason), Toast.LENGTH_SHORT).show()
    }

    private fun resetToDefaults() {
        splitKeyboardManager.setCalibration(calibrationOrientation, DEFAULT_THRESHOLD, DEFAULT_GAP)

        Toast.makeText(this, R.string.split_keyboard_reset_toast, Toast.LENGTH_SHORT).show()
    }
}
