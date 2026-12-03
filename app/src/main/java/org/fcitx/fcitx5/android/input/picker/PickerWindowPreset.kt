/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

/**
 * 三个面板的组装点。
 *
 * 符号和表情默认使用六列，颜文字默认使用单列。天鹅风格按可用宽度调整表情和颜文字，
 * 并在底栏提供三个面板的切换入口。布局按键或宏也可通过 [PickerWindow.Key.layerTargetNames] 直达。
 */
fun symbolPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Symbol,
    catalogType = SymbolCatalogType.Symbols,
    columns = 6,
    textSize = 18f
)

fun emojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Emoji,
    catalogType = SymbolCatalogType.Emoji,
    columns = 6,
    textSize = 22f,
    policy = EmojiPickerPolicy()
)

fun kaomojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Kaomoji,
    catalogType = SymbolCatalogType.Kaomoji,
    columns = 1,
    textSize = 15f
)
