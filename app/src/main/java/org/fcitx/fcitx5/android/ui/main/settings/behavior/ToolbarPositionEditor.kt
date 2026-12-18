/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.Slider
import com.google.android.material.slider.TickVisibilityMode
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.barBackgroundDrawable
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.bar.ui.idle.ButtonsBarUi
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.displayedKawaiiBarButtons
import org.fcitx.fcitx5.android.ui.main.settings.theme.applySystemButtonPreview
import splitties.dimensions.dp

internal class ToolbarPositionEditor(
    context: Context,
    theme: Theme,
    initialPosition: Int?,
    onPosition: (Int?) -> Unit
) : LinearLayout(context) {
    private val menuButton = ToolButton(context, 0, theme, barStyle = true)
    private val hideButton = ToolButton(context, 0, theme, barStyle = true)
    private val buttons = ButtonsBarUi(context, theme, emptyList())
    private var previous: ButtonsLayoutConfig? = null

    init {
        orientation = VERTICAL
        val height = KawaiiBarComponent.resolveHeightPx(context)
        addView(LinearLayout(context).apply {
            background = theme.barBackgroundDrawable(context, ThemeManager.prefs.keyBorder.getValue())
            addView(menuButton, height, height)
            addView(buttons.root, LayoutParams(0, height, 1f))
            addView(hideButton, height, height)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, MATCH_PARENT, height)
        menuButton.isEnabled = false
        hideButton.isEnabled = false
        val presets = listOf(null, 0, 50, 100)
        val labels = listOf(R.string.toolbar_position_even, R.string.toolbar_position_left,
            R.string.toolbar_position_center, R.string.toolbar_position_right, R.string.toolbar_position_custom)
        val ids = labels.map { View.generateViewId() }
        val custom = initialPosition !in presets
        val percent = TextView(context).apply { gravity = android.view.Gravity.CENTER }
        val adjustment = LinearLayout(context).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            visibility = if (custom) VISIBLE else GONE
        }
        val slider = Slider(context).apply {
            contentDescription = context.getString(R.string.toolbar_position)
            valueTo = 100f
            stepSize = 1f
            tickVisibilityMode = TickVisibilityMode.TICK_VISIBILITY_HIDDEN
            value = (initialPosition ?: 50).toFloat()
            setLabelFormatter { context.getString(R.string.toolbar_position_percent, it.toInt()) }
            addOnChangeListener { _, position, fromUser ->
                percent.text = context.getString(R.string.toolbar_position_percent, position.toInt())
                if (fromUser) onPosition(position.toInt())
            }
        }
        percent.text = context.getString(R.string.toolbar_position_percent, slider.value.toInt())
        adjustment.addView(slider, LayoutParams(0, WRAP_CONTENT, 1f))
        adjustment.addView(percent, dp(56), WRAP_CONTENT)
        val alignment = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
            contentDescription = context.getString(R.string.toolbar_position)
            labels.forEachIndexed { index, label ->
                addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = ids[index]
                    setText(label)
                    minWidth = 0
                    setPadding(dp(2), 0, dp(2), 0)
                    minHeight = dp(48)
                    textSize = 14f
                }, LayoutParams(0, WRAP_CONTENT, 1f))
            }
            check(if (custom) ids.last() else ids[presets.indexOf(initialPosition)])
            addOnButtonCheckedListener { _, id, checked ->
                if (!checked) return@addOnButtonCheckedListener
                val adjust = id == ids.last()
                adjustment.visibility = if (adjust) VISIBLE else GONE
                onPosition(if (adjust) slider.value.toInt() else presets[ids.indexOf(id)])
            }
        }
        addView(alignment, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(dp(16), dp(8), dp(16), 0)
        })
        addView(adjustment, MATCH_PARENT, WRAP_CONTENT)
    }

    fun preview(config: ButtonsLayoutConfig) {
        buttons.root.buttonPosition = config.kawaiiBarPosition
        if (previous?.toolbarToggleButton != config.toolbarToggleButton) {
            applySystemButtonPreview(context, menuButton, config.toolbarToggleButton,
                R.drawable.ic_baseline_more_horiz_24, "system.toolbar_toggle")
        }
        if (previous?.hideKeyboardButton != config.hideKeyboardButton) {
            applySystemButtonPreview(context, hideButton, config.hideKeyboardButton,
                R.drawable.ic_baseline_arrow_drop_down_24, "system.hide_keyboard")
        }
        buttons.updateConfig(config.displayedKawaiiBarButtons())
        for (index in 0 until buttons.root.childCount) buttons.root.getChildAt(index).isEnabled = false
        previous = config
    }
}
