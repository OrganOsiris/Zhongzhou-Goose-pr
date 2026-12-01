/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.candidates.expanded

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import androidx.constraintlayout.widget.ConstraintLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.keyboard.BackspaceKey
import org.fcitx.fcitx5.android.input.keyboard.BaseKeyboard
import org.fcitx.fcitx5.android.input.keyboard.ImageKeyView
import org.fcitx.fcitx5.android.input.keyboard.ImageLayoutSwitchKey
import org.fcitx.fcitx5.android.input.keyboard.KeyDef
import org.fcitx.fcitx5.android.input.keyboard.ReturnKey
import org.fcitx.fcitx5.android.input.keyboard.TextKeyView
import org.fcitx.fcitx5.android.utils.setVerticalScrollbarThumbColor
import org.fcitx.fcitx5.android.utils.singleSideBorderDrawable
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.leftToRightOf
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.rightToLeftOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.imageResource

@SuppressLint("ViewConstructor")
class ExpandedCandidateLayout(context: Context, private val theme: Theme) : ConstraintLayout(context) {

    class Keyboard(context: Context, theme: Theme) : BaseKeyboard(context, theme, { Layout }, { null }) {
        override fun currentLayoutSignature(): String = "ExpandedCandidate"

        companion object {
            const val UpBtnLabel = "U"
            const val DownBtnLabel = "D"

            const val UpBtnId = 0xff55
            const val DownBtnId = 0xff56

            val Layout: List<List<KeyDef>> = listOf(
                listOf(
                    ImageLayoutSwitchKey(
                        R.drawable.ic_baseline_arrow_upward_24,
                        to = UpBtnLabel,
                        percentWidth = 1f,
                        variant = KeyDef.Appearance.Variant.Alternative,
                        viewId = UpBtnId,
                        iconSlot = "keys.pageup"
                    )
                ),
                listOf(
                    ImageLayoutSwitchKey(
                        R.drawable.ic_baseline_arrow_downward_24,
                        to = DownBtnLabel,
                        percentWidth = 1f,
                        variant = KeyDef.Appearance.Variant.Alternative,
                        viewId = DownBtnId,
                        iconSlot = "keys.pagedown"
                    )
                ),
                listOf(BackspaceKey(percentWidth = 1f, KeyDef.Appearance.Variant.Alternative)),
                listOf(ReturnKey(percentWidth = 1f))
            )
        }

        val pageUpBtn: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(UpBtnId) }
        val pageDnBtn: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(DownBtnId) }
        val backspace: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(R.id.button_backspace) }
        val `return`: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(R.id.button_return) }

        override fun onReturnDrawableUpdate(returnDrawable: Int) {
            `return`?.img?.imageResource = returnDrawable
        }

        override fun onReturnDrawableOverride(drawable: Drawable?) {
            if (drawable != null) {
                `return`?.img?.setImageDrawable(drawable)
            }
        }
    }

    companion object {
        /** 「全/字」键的视图 id/tag，测试和窗口都用它定位。 */
        const val SingleFirstKeyId = 0xff57
    }

    private val keyBorder by ThemeManager.prefs.keyBorder
    private val keyVerticalMargin by ThemeManager.prefs.keyVerticalMargin
    private val keyVerticalMarginLandscape by ThemeManager.prefs.keyVerticalMarginLandscape

    val recyclerView = recyclerView {
        // disable item cross-fade animation
        itemAnimator = null
        isVerticalScrollBarEnabled = false
    }

    val tabsContainer = constraintLayout()

    val scrollableTabs = recyclerView {
        itemAnimator = null
        // always show scrollbar
        isScrollbarFadingEnabled = false
        scrollBarSize = dp(1)
        setVerticalScrollbarThumbColor(theme.candidateTextColor)
    }

    val pinnedTabs = recyclerView {
        itemAnimator = null
        // prevent scrolling in pinned tabs at bottom
        overScrollMode = OVER_SCROLL_NEVER
        isNestedScrollingEnabled = false
        isVerticalScrollBarEnabled = false
    }

    /**
     * 「全/字」按键：固定在音节栏下方，不随音节列表滚动。
     *
     * 直接用与右侧翻页、回车同一个 [TextKeyView]，圆角、描边、边距、按压效果都来自同一套
     * 主题设置。高度 = 窗口高度 ÷ 右侧按键行数；音节栏约束在它上方，所以不会与音节重叠。
     * 「全/字」同时显示，当前状态的字加粗，另一个缩小变淡。
     */
    val singleFirstKey = TextKeyView(
        context,
        theme,
        KeyDef.Appearance.Text(
            displayText = "",
            textSize = 16f,
            percentWidth = 1f,
            variant = KeyDef.Appearance.Variant.Alternative,
            viewId = SingleFirstKeyId
        )
    ).apply {
        tag = SingleFirstKeyId
        mainText.text = singleFirstLabelText(false)
    }

    /** 当前是否「单字优先」。仅界面状态，引擎侧在一次组字结束后会自行清除。 */
    var singleFirst = false
        private set

    fun setSingleFirst(value: Boolean) {
        singleFirst = value
        singleFirstKey.mainText.text = singleFirstLabelText(value)
    }

    /**
     * 「全/字」同时显示：当前状态的字保持原字号并加粗，未选中的缩小为 0.8 倍并降低不透明度。
     * 不放大当前字，放大后字头会超出键面被裁掉。
     */
    private fun singleFirstLabelText(single: Boolean): CharSequence {
        val builder = SpannableStringBuilder("全/字")
        val dim = (theme.altKeyTextColor and 0x00FFFFFF) or (0x80 shl 24)
        fun style(start: Int, on: Boolean) {
            val end = start + 1
            if (on) {
                builder.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(ForegroundColorSpan(theme.altKeyTextColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                builder.setSpan(RelativeSizeSpan(0.8f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                builder.setSpan(ForegroundColorSpan(dim), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        style(0, !single)
        style(2, single)
        // 分隔符「/」始终用淡色小号，不抢当前状态的视觉。
        builder.setSpan(RelativeSizeSpan(0.8f), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        builder.setSpan(ForegroundColorSpan(dim), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return builder
    }

    var pageUpBtn: ImageKeyView? = null
    var pageDnBtn: ImageKeyView? = null

    val embeddedKeyboard = Keyboard(context, theme).also {
        pageUpBtn = it.pageUpBtn
        pageDnBtn = it.pageDnBtn
    }

    init {
        id = R.id.expanded_candidate_view

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val inset = dp(if (landscape) keyVerticalMarginLandscape else keyVerticalMargin)
        tabsContainer.background =
            singleSideBorderDrawable(dp(1), theme.dividerColor, Gravity.RIGHT, inset)
        if (!keyBorder) {
            backgroundColor = theme.barColor
            embeddedKeyboard.background =
                singleSideBorderDrawable(dp(1), theme.dividerColor, Gravity.LEFT, inset)
        }

        add(singleFirstKey, lParams {
            matchConstraintPercentWidth = 0.15f
            leftOfParent()
            bottomOfParent()
        })
        add(tabsContainer, lParams {
            matchConstraintPercentWidth = 0.15f
            topOfParent()
            leftOfParent()
            above(singleFirstKey)
        })
        tabsContainer.apply {
            add(scrollableTabs, lParams(matchParent, 0) {
                topOfParent()
                centerHorizontally()
                above(pinnedTabs)
            })
            add(pinnedTabs, lParams(matchParent, wrapContent) {
                bottomOfParent()
                centerHorizontally()
            })
        }
        add(recyclerView, lParams {
            topOfParent()
            // 不依赖 tabsContainer：音节栏为空时它是 GONE，会坍缩到最左边，
            // 列表就会铺到「全/字」键下面。
            leftToRightOf(singleFirstKey)
            rightToLeftOf(embeddedKeyboard)
            bottomOfParent()
        })
        add(embeddedKeyboard, lParams {
            matchConstraintPercentWidth = 0.15f
            topOfParent()
            leftToRightOf(recyclerView)
            rightOfParent()
            bottomOfParent()
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val keyHeight = if (h > 0) h / Keyboard.Layout.size else 0
        val lp = singleFirstKey.layoutParams
        if (lp != null && lp.height != keyHeight) {
            lp.height = keyHeight
            singleFirstKey.layoutParams = lp
        }
    }

    fun resetPosition() = resetPosition(0)

    /**
     * 回到列表中的 [position]。
     *
     * 滚动目标必须与 adapter 的 `offset`（= 已绑定数据的全局起点）一致，
     * 否则 `idx = position + offset` 会指向别的候选，点击/长按就会选错词。
     */
    fun resetPosition(position: Int) {
        recyclerView.scrollToPosition(position)
    }
}
