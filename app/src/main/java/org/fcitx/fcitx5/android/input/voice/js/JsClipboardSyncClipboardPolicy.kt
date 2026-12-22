/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import android.content.ClipData
import android.os.Build
import org.fcitx.fcitx5.android.common.ClipboardMetadata
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry

internal object JsClipboardSyncClipboardPolicy {
    fun allowsSyncRead(clip: ClipData): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
        val extras = clip.description.extras ?: return true
        if (extras.getBoolean(ClipboardEntry.IS_SENSITIVE)) return false
        return extras.getString(ClipboardMetadata.EXTRA_SOURCE) != ClipboardMetadata.SOURCE_REMOTE
    }
}