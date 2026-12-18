/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant.layout

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.includingMembers
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.input.popup.FOLDER_PREFIX
import org.fcitx.fcitx5.android.input.popup.PopupProfiles
import org.fcitx.fcitx5.android.input.popup.toolbarButtons

/** Read only the requested section. Toolbar macros, credentials and plugin settings stay private. */
internal class LayoutMenuCapabilities(
    val popups: PopupProfiles = PopupProfiles.load(),
    buttons: List<ConfigurableButton> = toolbarButtons()
) {
    private val folders = buttons.filter { it.isFolder }.groupBy { it.id }
        .mapNotNull { (id, matches) -> matches.singleOrNull()?.let { id to it } }.toMap()
    private val hasVoiceInputButton = buttons.includingMembers().any { it.id == "voice_input" }
    val targets = LayoutMenuTargets(popups.names.toSet(), folders.keys.mapTo(mutableSetOf()) { FOLDER_PREFIX + it })
    private val definitions get() = popups.definitions

    fun isCurrent(): Boolean {
        val current = LayoutMenuCapabilities()
        return popups.document == current.popups.document && folders == current.folders
    }

    fun read(type: String, name: String?): JsonObject {
        val names = when (type) {
            "popupProfiles" -> popups.profiles.keys
            "popupKeys" -> targets.popupKeys
            "popupDefinitions" -> definitions.keys
            "toolbarProfiles" -> setOf("default")
            "toolbarContainers" -> folders.keys
            "keyboardSettings" -> setOf("gestures", "theme", "keyboardSize", "fonts", "voice")
            else -> error("Unknown menu capability")
        }
        if (name == null) return buildJsonObject {
            put("type", type)
            put("names", strings(names))
        }
        require(name in names) { "Unknown menu capability identifier" }
        val item = when (type) {
            "popupProfiles" -> buildJsonObject {
                put("selected", name == popups.selected)
                put("keys", strings(PopupProfiles(popups.profiles.getValue(name).jsonObject).names))
            }
            "popupKeys" -> buildJsonObject {
                put("profile", popups.selected)
                put("schemas", buildJsonObject {
                    popups.schemas.forEach { (schema, keys) -> keys.jsonObject[name]?.let { put(schema, it) } }
                })
                put("normal", popups.resolve(name, "default", false) ?: JsonNull)
                val upper = if (name.length == 1 && name[0].isLetter()) name.uppercase() else name
                put("shifted", popups.resolve(name, "default", true, upper) ?: JsonNull)
            }
            "popupDefinitions" -> definitions.getValue(name)
            "toolbarProfiles" -> buildJsonObject {
                put("selected", true)
                put("containers", strings(folders.keys))
            }
            "toolbarContainers" -> buildJsonObject {
                val folder = folders.getValue(name)
                put("id", name)
                put("actionId", FOLDER_PREFIX + name)
                put("label", folder.label)
                put("members", JsonArray(folder.members.map { JsonPrimitive(it.id) }))
                put("tapFirst", folder.tapFirst)
            }
            else -> settings(name)
        }
        return buildJsonObject {
            put("type", type)
            put("name", name)
            put("item", item)
        }
    }

    private fun settings(name: String) = buildJsonObject {
        val keyboard = AppPrefs.getInstance().keyboard
        when (name) {
            "gestures" -> {
                put("swipeSymbolDirection", keyboard.swipeSymbolDirection.getValue().name)
                put("popupOnKeyPress", keyboard.popupOnKeyPress.getValue())
            }
            "theme" -> {
                put("name", ThemeManager.activeTheme.name)
                put("dark", ThemeManager.activeTheme.isDark)
            }
            "keyboardSize" -> {
                put("portraitPercent", keyboard.keyboardHeightPercent.getValue())
                put("landscapePercent", keyboard.keyboardHeightPercentLandscape.getValue())
            }
            "fonts" -> {
                put("customSizes", FontProviders.hasCustomFontSizes())
                put("popupKeySp", FontProviders.getFontSize("popup_key_font", 23f))
            }
            "voice" -> put("voiceInputButtonConfigured", hasVoiceInputButton)
        }
    }

    private fun strings(names: Collection<String>) = JsonArray(names.sorted().map(::JsonPrimitive))

    companion object {
        val types = setOf("popupProfiles", "popupKeys", "popupDefinitions", "toolbarProfiles", "toolbarContainers", "keyboardSettings")
    }
}

internal data class LayoutMenuTargets(val popupKeys: Set<String> = emptySet(), val folderIds: Set<String> = emptySet())
