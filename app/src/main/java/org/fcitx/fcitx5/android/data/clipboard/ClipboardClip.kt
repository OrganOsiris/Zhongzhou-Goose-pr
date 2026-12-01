/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.clipboard

import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry

/**
 * 构造写回系统剪贴板的纯文本 ClipData。
 *
 * 原本敏感的条目（验证码等）必须继续带 `IS_SENSITIVE` 标记：否则复制一次就把内容暴露给
 * 所有剪贴板监听应用，系统也不会再隐藏预览。API 24 之前没有 extras 通道，只能降级。
 */
internal fun plainTextClip(text: String, sensitive: Boolean): ClipData {
    val clip = ClipData.newPlainText("", text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipboardEntry.IS_SENSITIVE, true)
        }
    }
    return clip
}
