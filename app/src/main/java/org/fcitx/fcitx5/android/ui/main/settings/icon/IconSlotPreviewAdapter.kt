/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.icon

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.R.attr.colorOnSurface
import com.google.android.material.R.attr.colorOnSurfaceVariant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.IconTheme
import org.fcitx.fcitx5.android.data.theme.IconThemeManager
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** The editable dropdown still filters and inserts the original slot name. */
internal class IconSlotPreviewAdapter(context: Context, slots: List<String>) :
    ArrayAdapter<String>(context, 0, slots) {
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        (convertView as? IconSlotRow ?: IconSlotRow(context)).apply { bind(getItem(position)!!) }

    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) =
        getView(position, convertView, parent)
}

private class IconSlotRow(context: Context) : LinearLayout(context) {
    private val ink = context.settingsColor(colorOnSurface)
    private val secondary = context.settingsColor(colorOnSurfaceVariant)
    private val size = dp(32)
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val glyph = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 16f
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ink)
    }
    private val name = TextView(context).apply {
        textSize = 14f
        setTextColor(ink)
    }
    private val note = TextView(context).apply {
        textSize = 12f
        setTextColor(secondary)
    }
    private val previewScope = CoroutineScope(Dispatchers.Main.immediate)
    private var load: Job? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(16), dp(6), dp(16), dp(6))
        addView(FrameLayout(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(image, FrameLayout.LayoutParams(-1, -1))
            addView(glyph, FrameLayout.LayoutParams(-1, -1))
        }, LayoutParams(size, size))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(name)
            addView(note)
        }, LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    }

    fun bind(slot: String) {
        name.text = slot
        updatePreview()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePreview()
    }

    override fun onDetachedFromWindow() {
        load?.cancel()
        super.onDetachedFromWindow()
    }

    private fun updatePreview() {
        load?.cancel()
        image.setImageDrawable(null)
        glyph.text = ""
        note.visibility = GONE
        val slot = name.text.toString()
        val theme = IconThemeManager.activeTheme
        val enabled = theme.isCategoryEnabled(IconTheme.categoryForSlot(slot))
        val value = theme.resolveEnabledIcon(slot)
        if (value == null) {
            showReference(slot, if (enabled) 0 else R.string.layout_editor_icon_slot_disabled)
        } else if (!SlotRowUi.isGraphicContent(value)) {
            if (IconTheme.supportsTextInput(slot)) {
                glyph.text = SlotRowUi.previewSummary(value)
                showNote(R.string.layout_editor_icon_slot_text)
            } else {
                showReference(slot, R.string.layout_editor_icon_slot_invalid)
            }
        } else if (isAttachedToWindow) {
            // Popup measurement also requests rows. Decode only visible rows and cancel on reuse.
            load = previewScope.launch {
                val info = withContext(Dispatchers.IO) { IconThemeManager.resolveIconDrawableInfo(slot, size, ink) }
                if (theme !== IconThemeManager.activeTheme) {
                    updatePreview()
                } else if (info == null) {
                    showReference(slot, R.string.layout_editor_icon_slot_invalid)
                } else {
                    image.imageTintList = if (info.tintWithTheme) ColorStateList.valueOf(ink) else null
                    image.setImageDrawable(info.drawable)
                }
            }
        }
    }

    private fun showReference(slot: String, reason: Int) {
        val res = getDefaultIconResForSlot(slot)
        val text = defaultIconSlotGlyph(slot)
        if (res != 0) {
            image.imageTintList = ColorStateList.valueOf(secondary)
            image.setImageResource(res)
        } else {
            glyph.text = text ?: "—"
        }
        showNote(when {
            reason != 0 -> reason
            res != 0 || text != null -> R.string.layout_editor_icon_slot_reference
            else -> R.string.layout_editor_icon_slot_missing
        })
    }

    private fun showNote(res: Int) {
        note.setText(res)
        note.visibility = VISIBLE
    }
}
