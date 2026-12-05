/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.widget.Toolbar
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import com.google.android.material.appbar.AppBarLayout
import org.fcitx.fcitx5.android.R

/** A quick-return title above a bounded assistant page, including its fixed composer. */
internal class AssistantPageChrome(context: Context, toolbar: Toolbar, private val content: View) : FrameLayout(context) {
    private val headerBehavior = object : AppBarLayout.Behavior() {
        override fun onStartNestedScroll(parent: CoordinatorLayout, child: AppBarLayout, directTargetChild: View,
            target: View, axes: Int, type: Int): Boolean =
            target.id == R.id.assistant_conversation_scroll && type == ViewCompat.TYPE_TOUCH &&
                axes and ViewCompat.SCROLL_AXIS_VERTICAL != 0 &&
                (target.canScrollVertically(1) || target.canScrollVertically(-1) || topAndBottomOffset < 0) &&
                super.onStartNestedScroll(parent, child, directTargetChild, target, axes, type)
    }.apply {
        setDragCallback(object : AppBarLayout.Behavior.DragCallback() {
            override fun canDrag(appBarLayout: AppBarLayout) = false
        })
    }

    init {
        val appBar = AppBarLayout(context).apply {
            id = R.id.assistant_app_bar
            toolbar.id = R.id.assistant_top_bar
            addView(toolbar, AppBarLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                scrollFlags = AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                    AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
            })
            addOnOffsetChangedListener(AppBarLayout.OnOffsetChangedListener { header, offset ->
                updateVisibleTitleHeight((header.height + offset).coerceIn(0, header.height))
            })
        }
        val coordinator = CoordinatorLayout(context).apply {
            addView(appBar, CoordinatorLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                behavior = headerBehavior
            })
            addView(content, CoordinatorLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                behavior = object : AppBarLayout.ScrollingViewBehavior() {
                    override fun onMeasureChild(parent: CoordinatorLayout, child: View, parentWidthMeasureSpec: Int,
                        widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int): Boolean {
                        updateVisibleTitleHeight((appBar.measuredHeight + headerBehavior.topAndBottomOffset)
                            .coerceIn(0, appBar.measuredHeight))
                        return super.onMeasureChild(parent, child, parentWidthMeasureSpec, widthUsed, parentHeightMeasureSpec, heightUsed)
                    }

                    override fun onRequestChildRectangleOnScreen(parent: CoordinatorLayout, child: View,
                        rectangle: Rect, immediate: Boolean) = false
                }
            })
        }
        addView(coordinator, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun updateVisibleTitleHeight(height: Int) {
        val params = content.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        // ScrollingViewBehavior allocates the whole collapsing range. Reserve its still visible
        // part at the bottom so a fixed footer stays inside the host at every header offset.
        if (params.bottomMargin != height) {
            params.bottomMargin = height
            content.layoutParams = params
        }
    }
}
