/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.config

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import org.fcitx.fcitx5.android.utils.FileUtil
import java.io.File
import java.io.IOException

/** Mirrors the active keyboard layout and popup preset snapshots. All calls run on the sync worker, never in a getter. */
internal class DirectBootLayoutStore(
    private val destination: File,
    private val validator: (JsonObject) -> Boolean = { true }
) {
    private var validatedContent: String? = null

    fun syncFrom(source: File?) {
        // An unavailable external volume is different from an explicitly deleted file.
        if (source == null) return
        if (!source.isFile) {
            clear()
            return
        }
        val content = source.readText()
        if (content != validatedContent) {
            val valid = try {
                val parsed = UserJsonConfigStore.parser.parseToJsonElement(
                    UserJsonConfigStore.stripLineComments(content)
                )
                parsed is JsonObject && validator(parsed)
            } catch (_: SerializationException) {
                false
            }
            if (!valid) {
                clear()
                return
            }
            validatedContent = content
        }
        // Imports/restores can retain an older (or identical) timestamp. Compare contents,
        // and publish with the same fsync + atomic replacement used by the layout editor.
        if (destination.isFile && destination.readText() == content) return
        FileUtil.writeAtomically(destination, content)
    }

    fun clear() {
        validatedContent = null
        if (destination.exists() && !destination.delete()) {
            throw IOException("Cannot remove Direct Boot snapshot: ${destination.name}")
        }
    }
}
