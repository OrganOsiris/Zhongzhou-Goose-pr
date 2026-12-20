/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.popup

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ListPopupWindow
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

class ThemedPopupMenu(
    private val context: Context,
    private val theme: Theme,
    private val preserveEditorFocus: Boolean = false,
    private val colors: Colors = Colors(
        background = theme.backgroundColor,
        text = theme.keyTextColor,
        highlight = theme.keyPressHighlightColor,
    ),
    private val onDismiss: () -> Unit = {},
) {

    data class Colors(
        val background: Int,
        val text: Int,
        val highlight: Int,
    )

    sealed interface Item {
        data class Action(
            val label: CharSequence,
            val onClick: () -> Unit,
            val enabled: Boolean = true,
            val bold: Boolean = false,
            val iconRes: Int? = null,
            val color: Int? = null,
        ) : Item

        data object Divider : Item
    }

    private var popup: ListPopupWindow? = null

    fun show(anchor: View, items: List<Item>) {
        dismiss()
        if (items.isEmpty()) return

        val listPopup = ListPopupWindow(context).apply {
            setAdapter(Adapter(context, colors, items))
            anchorView = anchor
            // Candidate actions belong to the current IME editor; taking focus away can
            // finish/rebind that editor while its asynchronous action is still pending.
            isModal = !preserveEditorFocus
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            width = context.dp(196).coerceAtMost(
                context.resources.displayMetrics.widthPixels - context.dp(24)
            )
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = context.dp(4f)
                setColor(this@ThemedPopupMenu.colors.background)
            })
            setOnItemClickListener { _, _, position, _ ->
                val item = items[position] as? Item.Action ?: return@setOnItemClickListener
                if (!item.enabled) return@setOnItemClickListener
                item.onClick()
                dismiss()
            }
            setOnDismissListener {
                if (popup === this) {
                    popup = null
                    onDismiss()
                }
            }
        }
        popup = listPopup
        listPopup.show()
    }

    fun dismiss() {
        popup?.dismiss()
    }

    private class Adapter(
        private val context: Context,
        private val colors: Colors,
        private val items: List<Item>,
    ) : BaseAdapter() {
        private val rowHeight = context.dp(48)
        private val horizontalPadding = context.dp(20)
        private val iconPadding = context.dp(12)
        private val dividerColor = ColorUtils.setAlphaComponent(
            colors.text,
            (Color.alpha(colors.text) * 0.24f).toInt().coerceIn(0, 255)
        )
        private val disabledTextColor = ColorUtils.setAlphaComponent(
            colors.text,
            (Color.alpha(colors.text) * 0.55f).toInt().coerceIn(0, 255)
        )

        override fun getCount() = items.size

        override fun getItem(position: Int) = items[position]

        override fun getItemId(position: Int) = position.toLong()

        override fun isEnabled(position: Int) = items[position] is Item.Action &&
            (items[position] as Item.Action).enabled

        override fun areAllItemsEnabled() = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            return when (val item = items[position]) {
                Item.Divider -> View(context).apply {
                    background = ColorDrawable(dividerColor)
                    layoutParams = AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        context.dp(1)
                    )
                }

                is Item.Action -> TextView(context).apply {
                    text = item.label
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(horizontalPadding, 0, horizontalPadding, 0)
                    minHeight = rowHeight
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setTextColor(item.color ?: if (item.enabled) colors.text else disabledTextColor)
                    setTypeface(null, if (item.bold) Typeface.BOLD else Typeface.NORMAL)
                    item.iconRes?.let { iconRes ->
                        setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
                        compoundDrawablePadding = iconPadding
                        setCompoundDrawableTintList(ColorStateList.valueOf(colors.text))
                    }
                    background = if (item.enabled) {
                        StateListDrawable().apply {
                            addState(
                                intArrayOf(android.R.attr.state_pressed),
                                ColorDrawable(colors.highlight)
                            )
                            addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
                        }
                    } else {
                        ColorDrawable(Color.TRANSPARENT)
                    }
                    layoutParams = AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
            }
        }
    }
}
