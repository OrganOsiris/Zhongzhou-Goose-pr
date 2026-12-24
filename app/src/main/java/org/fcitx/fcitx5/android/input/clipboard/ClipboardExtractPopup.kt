/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.annotation.SuppressLint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardKeywordType
import splitties.dimensions.dp

/**
 * 条目菜单的“提取”面板：按类别列出文字条目里的数字、电话、IP、网址和电邮。
 *
 * 与分词面板一样按当前皮肤取色；点某一项直接上屏，另一个按钮把全部结果复制到系统剪贴板。
 */
internal class ClipboardExtractPopup(
    private val anchor: View,
    private val keywords: Map<ClipboardKeywordType, List<String>>,
    private val maskValues: Boolean,
    private val colors: ClipboardColors,
    private val onPick: (String) -> Unit,
    private val onCopyAll: () -> Unit,
    onDismiss: () -> Unit = {},
) {
    private val context = anchor.context

    companion object {
        /** 面板内固定展示顺序：常用度从高到低。 */
        private val ORDER = listOf(
            ClipboardKeywordType.Url,
            ClipboardKeywordType.Email,
            ClipboardKeywordType.Ip,
            ClipboardKeywordType.Phone,
            ClipboardKeywordType.Number,
        )
    }

    private val sections = ORDER.mapNotNull { type -> keywords[type]?.let { type to it } }

    private fun headingRes(type: ClipboardKeywordType): Int = when (type) {
        ClipboardKeywordType.Url -> R.string.clipboard_keyword_url
        ClipboardKeywordType.Email -> R.string.clipboard_keyword_email
        ClipboardKeywordType.Ip -> R.string.clipboard_keyword_ip
        ClipboardKeywordType.Phone -> R.string.clipboard_keyword_phone
        ClipboardKeywordType.Number -> R.string.clipboard_keyword_number
    }

    private fun valueBackground() = RippleDrawable(
        ColorStateList.valueOf(colors.ripple),
        ColorDrawable(android.graphics.Color.TRANSPARENT),
        null,
    )

    private val listView = ScrollView(context).apply {
        isFillViewport = true
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            sections.forEachIndexed { index, (type, values) ->
                addView(TextView(context).apply {
                    setText(headingRes(type))
                    setTypeface(typeface, Typeface.BOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(colors.muted)
                    setPadding(context.dp(12), if (index == 0) 0 else context.dp(8), context.dp(12), 0)
                    ViewCompat.setAccessibilityHeading(this, true)
                })
                values.forEach { value ->
                    addView(TextView(context).apply {
                        text = if (maskValues) "•".repeat(minOf(42, value.length)) else value
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = context.dp(48)
                        setTextColor(colors.text)
                        background = valueBackground()
                        setPadding(context.dp(12), context.dp(4), context.dp(12), context.dp(4))
                        setOnClickListener {
                            dismiss()
                            onPick(value)
                        }
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ))
                }
            }
        })
    }

    private fun actionButton(labelRes: Int, color: Int, onClick: () -> Unit) = TextView(context).apply {
        setText(labelRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER
        minHeight = context.dp(48)
        setTextColor(color)
        background = valueBackground()
        setOnClickListener { onClick() }
    }

    private val contentView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(12), context.dp(16), context.dp(12), context.dp(8))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(28).toFloat()
            setColor(this@ClipboardExtractPopup.colors.card)
        }
        elevation = context.dp(8).toFloat()

        addView(TextView(context).apply {
            setText(R.string.clipboard_extract)
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(colors.text)
            setPadding(context.dp(12), 0, context.dp(12), context.dp(8))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        addView(listView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                actionButton(R.string.clipboard_copy_all, colors.primary) {
                    dismiss()
                    onCopyAll()
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                actionButton(R.string.cancel, colors.muted, ::dismiss),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private val window = PopupWindow(
        contentView,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        false
    ).apply {
        isTouchable = true
        isOutsideTouchable = true
        isClippingEnabled = true
        animationStyle = 0
        setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        setOnDismissListener(onDismiss)
    }

    /** 面板占位框为空（anchor 已脱离窗口）时返回 false，调用方应丢弃引用。 */
    @SuppressLint("RtlHardcoded")
    fun show(): Boolean {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return false
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame)
        if (frame.isEmpty) return false

        val margin = context.dp(8)
        val width = (frame.width() - 2 * margin).coerceAtLeast(1)
        val minY = frame.top + margin
        val maxY = frame.bottom - margin
        val availableHeight = (maxY - minY).coerceAtLeast(1)
        val heightLimit = maxOf(availableHeight * 2 / 3, context.dp(144)).coerceAtMost(availableHeight)
        contentView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST)
        )
        window.width = width
        window.height = contentView.measuredHeight

        val (anchorX, anchorY) = IntArray(2).also(anchor::getLocationOnScreen)
        val anchorBottom = anchorY + anchor.height
        val lastTop = (maxY - window.height).coerceAtLeast(minY)
        val above = anchorY - margin - window.height
        val below = anchorBottom + margin
        val top = when {
            above in minY..lastTop -> above
            below in minY..lastTop -> below
            else -> above.coerceIn(minY, lastTop)
        }
        window.showAsDropDown(anchor, frame.left + margin - anchorX, top - anchorBottom, Gravity.TOP or Gravity.LEFT)
        return window.isShowing
    }

    fun dismiss() {
        window.dismiss()
    }
}
