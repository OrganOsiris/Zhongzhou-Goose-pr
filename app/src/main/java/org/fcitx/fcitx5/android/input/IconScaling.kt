/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.view.View
import android.widget.ImageView
import org.fcitx.fcitx5.android.data.theme.IconScale
import org.fcitx.fcitx5.android.input.keyboard.KeyView

/**
 * Scale only the drawing, after icon-theme sizing. The IME rebuilds its views on theme
 * preference changes. Leave measurement, hit targets and cached drawables untouched.
 */
internal fun ImageView.bindIconScale(horizontalInset: Int, verticalInset: Int) {
    bindIconScale { iconScaleLimit(horizontalInset, verticalInset) }
}

internal fun ImageView.bindIconScale(key: KeyView) {
    bindIconScale { iconScaleLimit(key.keyFaceHorizontalInset, key.keyFaceVerticalInset) }
}

private inline fun ImageView.bindIconScale(crossinline limit: () -> Float) {
    val requested = IconScale.factor
    if (requested == 1f) return
    if (requested < 1f) {
        scaleX = requested
        scaleY = requested
        return
    }
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val scale = minOf(requested, limit())
        scaleX = scale
        scaleY = scale
    }
}

// Toolbar padding is available for enlargement. For offset icons, the nearer edge
// limits both sides of the centred transformation. Never shrink an existing theme at 100%.
internal fun ImageView.iconScaleLimit(horizontalInset: Int, verticalInset: Int): Float {
    val container = parent as? View ?: return 1f
    val w = width - paddingLeft - paddingRight
    val h = height - paddingTop - paddingBottom
    if (w <= 0 || h <= 0) return 1f
    val roomX = width + 2 * (minOf(left, container.width - right) - horizontalInset)
    val roomY = height + 2 * (minOf(top, container.height - bottom) - verticalInset)
    return minOf(roomX.toFloat() / w, roomY.toFloat() / h)
        .coerceAtLeast(1f)
}
