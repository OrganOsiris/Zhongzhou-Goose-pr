/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.Keep
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.candidates.candidateSurface
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.withSettingsPage
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

class ThemeFragment : Fragment() {

    private val viewModel: MainViewModel by activityViewModels()

    private var previewUi: KeyboardPreviewUi? = null
    private var floatingSample: LinearLayout? = null
    private var viewPager: ViewPager2? = null

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        viewLifecycleOwner.lifecycleScope.launch {
            showTheme(it)
        }
    }

    private fun decorateFloatingSample(theme: Theme) {
        val container = floatingSample ?: return
        bindFloatingCandidatePreview(container, theme)
    }

    private fun showTheme(theme: Theme) {
        decorateFloatingSample(theme)
        previewUi?.setTheme(theme)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = withSettingsPage(with(requireContext()) {
        val previewUi = KeyboardPreviewUi(this, ThemeManager.activeTheme).also {
            this@ThemeFragment.previewUi = it
        }
        val floating = LinearLayout(this).apply {
            id = View.generateViewId()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }.also { floatingSample = it }
        decorateFloatingSample(ThemeManager.activeTheme)
        val preview = previewUi.root.apply {
            id = View.generateViewId()
            scaleX = 0.5f
            scaleY = 0.5f
            outlineProvider = ViewOutlineProvider.BOUNDS
            elevation = 0f
            tag = "theme_preview_capture"
        }

        val tabLayout = TabLayout(this)

        val viewPager = ViewPager2(this).apply {
            adapter = object : FragmentStateAdapter(this@ThemeFragment) {
                override fun getItemCount() = 2
                override fun createFragment(position: Int): Fragment = when (position) {
                    0 -> ThemeListFragment()
                    else -> ThemeSettingsFragment()
                }
            }
        }.also { this@ThemeFragment.viewPager = it }

        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = getString(
                when (position) {
                    0 -> R.string.theme_library
                    else -> R.string.keyboard_style
                }
            )
        }.attach()

        val previewWrapper = constraintLayout {
            add(preview, lParams(wrapContent, wrapContent) {
                below(floating, dp(-56))
                startOfParent()
                endOfParent()
            })
            add(floating, lParams(wrapContent, wrapContent) {
                topOfParent(dp(6))
                centerHorizontally()
            })
            add(tabLayout, lParams(matchParent, wrapContent) {
                centerHorizontally()
                bottomOfParent()
            })
            backgroundColor = settingsColor(com.google.android.material.R.attr.colorSurfaceContainer)
            elevation = 0f
        }

        constraintLayout {
            add(previewWrapper, lParams(height = wrapContent) {
                topOfParent()
                startOfParent()
                endOfParent()
            })
            add(viewPager, lParams {
                below(previewWrapper)
                startOfParent()
                endOfParent()
                bottomOfParent()
            })
        }
    })

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ThemeManager.addOnChangedListener(onThemeChangeListener)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ThemeManager.syncToDeviceEncryptedStorage()
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        showTheme(ThemeManager.activeTheme)
        maybeOpenConfigTab()
    }

    /**
     * 搜索跳转过来的目标项若属于「配置」tab，先把 ViewPager 切过去。
     *
     * 必要性：两个 tab 由 [FragmentStateAdapter] 惰性创建，默认只建 tab 0。
     * 若不切换，`ThemeSettingsFragment` 根本不会被创建，也就没人去消费
     * [MainViewModel] 里的滚动键——用户会停在主题列表页，看不到跳转效果。
     *
     * 判断依据是「该键是否登记在 ThemePrefs」而不是硬编码键名，
     * 这样以后往 ThemePrefs 加项不必同步改这里。
     */
    private fun maybeOpenConfigTab() {
        val key = viewModel.peekPendingPreferenceScrollKey() ?: return
        if (ThemeManager.prefs.managedPreferences.containsKey(key)) {
            viewPager?.setCurrentItem(CONFIG_TAB_INDEX, false)
        }
    }

    override fun onDestroyView() {
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        previewUi?.dispose()
        previewUi = null
        floatingSample = null
        viewPager?.adapter = null
        viewPager = null
        super.onDestroyView()
    }

    private companion object {
        const val CONFIG_TAB_INDEX = 1
    }

}

internal fun bindFloatingCandidatePreview(container: LinearLayout, theme: Theme) {
    val ctx = container.context
    val prefs = AppPrefs.getInstance().candidates
    val winPadding = ctx.dp(prefs.windowPadding.getValue())
    val winRadius = ctx.dp(prefs.windowRadius.getValue()).toFloat()
    val hiRadius = ctx.dp(prefs.candidateHighlightRadius.getValue()).toFloat()
    val itemH = ctx.dp(prefs.itemPaddingHorizontal.getValue())
    val itemV = ctx.dp(prefs.itemPaddingVertical.getValue())
    val useNinePatch = (theme as? Theme.Custom)?.floatingCandidatesUseNinePatch != false
    val candTypeface = FontProviders.resolveTypeface("cand_font")

    container.removeAllViews()
    org.fcitx.fcitx5.android.input.candidates.applyFloatingCandidateWindowStyle(
        container,
        theme,
        winPadding,
        winRadius,
    )

    val items = listOf(
        ctx.getString(R.string.text_keyboard_layout_preview),
        ctx.getString(R.string.custom_theme_preview_candidate)
    )
    items.forEachIndexed { index, word ->
        val active = index == 0
        val labelFg = if (active) theme.genericActiveForegroundColor else theme.candidateLabelColor
        val wordFg = if (active) theme.genericActiveForegroundColor else theme.candidateTextColor
        val tv = TextView(ctx).apply {
            textSize = 16f
            typeface = candTypeface
            isSingleLine = true
            setPadding(itemH, itemV, itemH, itemV)
            text = buildSpannedString {
                color(labelFg) { append("${index + 1}. ") }
                color(wordFg) { append(word) }
            }
            val surface = theme.candidateSurface(hiRadius, useNinePatch)
            if (surface != null) {
                background = surface
                isSelected = active
            } else {
                background = GradientDrawable().apply {
                    setColor(if (active) theme.genericActiveBackgroundColor else android.graphics.Color.TRANSPARENT)
                    cornerRadius = hiRadius
                }
            }
        }
        container.addView(
            tv,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }
}
