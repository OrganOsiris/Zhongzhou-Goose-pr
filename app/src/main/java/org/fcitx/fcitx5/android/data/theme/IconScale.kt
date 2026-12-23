/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.theme

/** A local display preference, independent of the scale fields in an exported icon theme. */
internal object IconScale {
    const val MIN = 70
    const val MAX = 160
    const val STEP = 5
    const val DEFAULT = 100

    fun normalize(percent: Int): Int = (percent.coerceIn(MIN, MAX) + STEP / 2) / STEP * STEP

    val percent: Int get() = normalize(ThemeManager.prefs.iconScalePercent.getValue())
    val factor: Float get() = percent / 100f
}
