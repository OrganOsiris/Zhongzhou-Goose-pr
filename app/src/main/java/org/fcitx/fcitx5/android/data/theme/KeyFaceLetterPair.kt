package org.fcitx.fcitx5.android.data.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import org.fcitx.fcitx5.android.data.theme.IconThemeManager.KeyFaceIconInfo
import java.util.WeakHashMap

private val inkColumns = WeakHashMap<Bitmap, IntRange>()

private fun Bitmap.inkColumns(): IntRange = synchronized(inkColumns) {
    inkColumns.getOrPut(this) {
        var first = width
        var last = -1
        val pixels = IntArray(width)
        for (row in 0 until height) {
            getPixels(pixels, 0, width, 0, row, width, 1)
            for (column in pixels.indices) {
                if (pixels[column] ushr 24 != 0) {
                    first = minOf(first, column)
                    last = maxOf(last, column)
                }
            }
            if (first == 0 && last == width - 1) break
        }
        first..last
    }
}

internal fun keyFaceLetterPair(
    first: KeyFaceIconInfo,
    second: KeyFaceIconInfo,
    size: Int,
    available: Int,
    inkColor: Int
): KeyFaceIconInfo? {
    val left = first.drawable as? BitmapDrawable ?: return null
    val right = second.drawable as? BitmapDrawable ?: return null
    val leftInk = left.bitmap.inkColumns()
    val rightInk = right.bitmap.inkColumns()
    if (leftInk.isEmpty() || rightInk.isEmpty()) return null
    val width = minOf(size * 2, available)
    val leftWidth = leftInk.last - leftInk.first + 1
    val rightWidth = rightInk.last - rightInk.first + 1
    val spare = width - leftWidth - rightWidth
    if (spare < 0) return null
    val leftStart: Int
    val rightStart: Int
    if (width == size * 2) {
        leftStart = 0
        rightStart = size
    } else {
        val gap = minOf(size - 1 - leftInk.last + rightInk.first, spare)
        val leading = (spare - gap) / 2
        leftStart = leading - leftInk.first
        rightStart = leading + leftWidth + gap - rightInk.first
    }
    left.setBounds(leftStart, 0, leftStart + size, size)
    right.setBounds(rightStart, 0, rightStart + size, size)
    if (first.tintWithTheme) left.setTint(inkColor)
    if (second.tintWithTheme) right.setTint(inkColor)
    return KeyFaceIconInfo(LetterPairDrawable(left, right, width, size), false, width, size)
}

private class LetterPairDrawable(
    private val left: Drawable,
    private val right: Drawable,
    private val width: Int,
    private val height: Int
) : Drawable() {
    override fun getIntrinsicWidth() = width

    override fun getIntrinsicHeight() = height

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val saved = canvas.save()
        canvas.clipRect(bounds)
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        left.draw(canvas)
        right.draw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) {
        left.alpha = alpha
        right.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        left.colorFilter = colorFilter
        right.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
