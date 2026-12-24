/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.clipboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 地址栏网址建议的纯逻辑门禁。
 *
 * 这里只覆盖判定与显示规则：[org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent]
 * 侧的状态机需要完整键盘视图，另行由设备回归覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardUrlSuggestionTest {

    private fun editor(
        inputType: Int,
        imeOptions: Int = EditorInfo.IME_ACTION_NONE,
        packageName: String? = "com.example.browser"
    ) = EditorInfo().apply {
        this.inputType = inputType
        this.imeOptions = imeOptions
        this.packageName = packageName
    }

    @Test
    fun uriEditorsAreAddressFieldsWithoutAskingThePackageManager() {
        var queried = false
        val field = ClipboardUrlSuggestion.isAddressField(
            editor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        ) {
            queried = true
            false
        }
        assertTrue(field)
        assertFalse("URI 判定不该查询包名", queried)
    }

    @Test
    fun plainTextWithGoIsOnlyAnAddressFieldInBrowsers() {
        val omnibox = editor(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
            EditorInfo.IME_ACTION_GO
        )
        assertTrue(ClipboardUrlSuggestion.looksLikeOmnibox(omnibox.inputType, omnibox.imeOptions))
        assertTrue(ClipboardUrlSuggestion.isAddressField(omnibox) { it == "com.example.browser" })
        assertFalse("非浏览器包名的普通文本框", ClipboardUrlSuggestion.isAddressField(omnibox) { false })
        // 网页表单同样带 GO，但会落在普通文本 + 多行/无 action 的形状上
        assertFalse(
            ClipboardUrlSuggestion.looksLikeOmnibox(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                EditorInfo.IME_ACTION_GO
            )
        )
        assertFalse(
            ClipboardUrlSuggestion.looksLikeOmnibox(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL,
                EditorInfo.IME_ACTION_SEARCH
            )
        )
    }

    @Test
    fun missingPackageNameNeverBecomesAnAddressField() {
        val omnibox = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
            imeOptions = EditorInfo.IME_ACTION_GO
        }
        assertFalse(ClipboardUrlSuggestion.isAddressField(omnibox) { true })
    }

    @Test
    fun windowClosesFifteenSecondsAfterTheCopy() {
        val copiedAt = 1_000L
        assertEquals(
            ClipboardUrlSuggestion.URL_WINDOW_MILLIS,
            ClipboardUrlSuggestion.remainingWindowMillis(copiedAt, copiedAt)
        )
        assertEquals(1L, ClipboardUrlSuggestion.remainingWindowMillis(copiedAt, copiedAt + 14_999L))
        assertNull(ClipboardUrlSuggestion.remainingWindowMillis(copiedAt, copiedAt + 15_000L))
        assertNull("时间倒退也不算有效期", ClipboardUrlSuggestion.remainingWindowMillis(copiedAt, copiedAt - 1L))
        assertEquals(ClipboardKeywords.URL_TIMEOUT_MILLIS, ClipboardUrlSuggestion.URL_WINDOW_MILLIS)
    }

    @Test
    fun onlyFreshCopiesCarryAUrl() {
        val text = "看这个 https://example.com/a?b=1 挺好"
        val copiedAt = 5_000L
        assertEquals(
            "https://example.com/a?b=1",
            ClipboardKeywords.recentUrl(text, copiedAt, copiedAt + 1_000L)
        )
        assertNull(ClipboardKeywords.recentUrl(text, copiedAt, copiedAt + 15_001L))
        assertNull("没有任何网址的文字", ClipboardKeywords.recentUrl("纯中文一段话", copiedAt, copiedAt))
    }

    @Test
    fun previewTextKeepsTheWholeUrlWhenItFits() {
        val short = "https://a.cn/x"
        assertEquals(short, ClipboardUrlSuggestion.previewText(short))
        val long = "https://example.com/" + "a".repeat(80)
        assertEquals(
            ClipboardUrlSuggestion.PREVIEW_CHAR_LIMIT,
            ClipboardUrlSuggestion.previewText(long).length
        )
        assertTrue(long.startsWith(ClipboardUrlSuggestion.previewText(long)))
    }
}
