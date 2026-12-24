/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.clipboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * 地址栏网址建议的判定与显示规则。
 *
 * 复制一条含网址的普通文字后，如果用户紧接着聚焦浏览器地址栏，工具栏上的剪贴板提示
 * 改成直接显示那个网址，点一下即上屏，省掉「打开剪贴板 → 翻条目 → 粘贴」的整条路径。
 * 只有 [ClipboardKeywords.URL_TIMEOUT_MILLIS] 内的新鲜复制才算数：地址栏是长期存在的
 * 输入框，过期内容很容易在用户早已忘记时被误上屏。
 *
 * 判定拆成纯函数，便于在 JVM 测试里覆盖；包名是否为浏览器由调用方注入，
 * 避免这里持有 Context。
 */
object ClipboardUrlSuggestion {
    /** 工具栏提示只显示这么多字符，超出截断（与普通剪贴板提示一致）。 */
    const val PREVIEW_CHAR_LIMIT = 42

    /** 网址建议的有效期，与 [ClipboardKeywords.recentUrl] 的窗口一致。 */
    const val URL_WINDOW_MILLIS = ClipboardKeywords.URL_TIMEOUT_MILLIS

    /** 标准网址输入框：`TYPE_TEXT_VARIATION_URI`。 */
    fun isUriEditor(inputType: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_URI
    }

    /**
     * 部分浏览器（Via、某些 WebView 壳）把地址栏暴露成普通文本 + `IME_ACTION_GO`，
     * 而不是 `TYPE_TEXT_VARIATION_URI`。
     *
     * 这个形状也会出现在搜索框、网页表单和聊天输入框上，所以调用方还须用
     * [isAddressField] 确认输入框确实属于浏览器。
     */
    fun looksLikeOmnibox(inputType: Int, imeOptions: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        if (inputType and InputType.TYPE_MASK_VARIATION != InputType.TYPE_TEXT_VARIATION_NORMAL) {
            return false
        }
        if (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return false
        return imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_GO
    }

    /**
     * 编辑器是否为地址栏。
     *
     * [isBrowserPackage] 只在「像地址栏但没标 URI 类型」时才被调用，普通文本框不会
     * 触发 PackageManager 查询。
     */
    fun isAddressField(info: EditorInfo, isBrowserPackage: (String) -> Boolean): Boolean =
        isAddressField(
            inputType = info.inputType,
            imeOptions = info.imeOptions,
            packageName = info.packageName,
            isBrowserPackage = isBrowserPackage
        )

    /** [isAddressField] 的无 Context 版本，便于在纯 JVM 测试里覆盖判定顺序。 */
    fun isAddressField(
        inputType: Int,
        imeOptions: Int,
        packageName: String?,
        isBrowserPackage: (String) -> Boolean
    ): Boolean {
        if (isUriEditor(inputType)) return true
        if (!looksLikeOmnibox(inputType, imeOptions)) return false
        val name = packageName?.takeIf { it.isNotEmpty() } ?: return false
        return isBrowserPackage(name)
    }

    /** 复制后剩余的显示时长；已超出有效窗口返回 null。 */
    fun remainingWindowMillis(copiedAt: Long, now: Long): Long? {
        val elapsed = now - copiedAt
        if (elapsed < 0L || elapsed >= URL_WINDOW_MILLIS) return null
        return URL_WINDOW_MILLIS - elapsed
    }

    /** 工具栏里显示的网址文本。 */
    fun previewText(url: String): String = url.take(PREVIEW_CHAR_LIMIT)
}
