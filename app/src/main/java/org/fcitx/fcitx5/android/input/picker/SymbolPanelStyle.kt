/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

/** 符号、表情和颜文字共用目录、最近记录与上屏路径。风格决定分组与操作的位置。 */
enum class SymbolPanelStyle(override val stringRes: Int) : ManagedPreferenceEnum {
    Sidebar(R.string.symbol_panel_style_sidebar),
    BottomBar(R.string.symbol_panel_style_bottom_bar),
    Swan(R.string.symbol_panel_style_swan);
}
