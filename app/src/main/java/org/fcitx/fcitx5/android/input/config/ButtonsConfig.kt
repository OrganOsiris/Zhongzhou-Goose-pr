/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.utils.FileUtil
import java.io.File

/**
 * Represents a configurable button on Kawaii Bar or Status Area.
 */
@Serializable
data class ConfigurableButton(
    /**
     * Unique identifier for the button action.
     * Examples: "undo", "redo", "cursor_move", "floating_toggle", "clipboard", "voice_input", "theme_toggle",
     *           "language_switch", "theme", "input_method_options", "reload_config", "virtual_keyboard", "one_handed_keyboard"
     */
    @SerialName("id")
    val id: String,
    
    /**
     * Optional: Icon resource name (without extension) to use for this button.
     * Prefix with "file:" to load from file path.
     * If null, uses default icon for the action.
     * Examples: "ic_baseline_undo_24", "ic_clipboard", "file:my_icon.png"
     */
    @SerialName("icon")
    val icon: String? = null,

    /**
     * Optional: Icon for the second state of a stateful button.
     * Only the language switch button uses it today: [icon] is the Chinese-scheme icon and
     * this one is shown in ASCII mode. When null, ASCII mode falls back to [icon] so a single
     * configured icon keeps working in both states.
     * Same format as [icon]: resource name, or "file:" prefixed path.
     */
    @SerialName("iconAscii")
    val iconAscii: String? = null,
    
    /**
     * Optional: Custom label for accessibility/content description.
     * If null, uses default label for the action.
     */
    @SerialName("label")
    val label: String? = null,

    /**
     * Optional: Custom text/emoji to display on the button instead of icon.
     * When non-null, takes priority over icon drawable.
     * Examples: "✂️", "Aa", "剪"
     */
    @SerialName("text")
    val text: String? = null,
    
    /**
     * Optional: Long press action, if different from short press.
     * For buttons that support different long-press behavior.
     * Examples: "floating_menu" (for floating_toggle long press)
     */
    @SerialName("longPressAction")
    val longPressAction: String? = null,

    /**
     * Optional: Macro steps for user-defined buttons.
     * When non-null and non-empty, executes these steps instead of looking up [ButtonAction.fromId].
     */
    @SerialName("macroSteps")
    val macroSteps: List<MacroStep>? = null,

    /** A folder has one level of ordered actions. Its first action supplies the cover. */
    val members: List<ConfigurableButton> = emptyList(),
    val tapFirst: Boolean = false
) {
    val cover: ConfigurableButton get() = members.firstOrNull() ?: this
    val isFolder: Boolean get() = members.isNotEmpty()
}

internal fun List<ConfigurableButton>.includingMembers() = flatMap { listOf(it) + it.members }

private val fixedButtonIds = setOf("toolbar_toggle", "hide_keyboard", "more", "input_method_options")

/** Keep old flat layouts intact. Never expose a nested folder or a fixed control as an action. */
internal fun List<ConfigurableButton>.visibleButtons(password: Boolean = false): List<ConfigurableButton> {
    val seen = mutableSetOf<String>()
    fun allowed(id: String) = id !in fixedButtonIds && !(password && id == "voice_input")
    return mapNotNull { button ->
        if (!allowed(button.id) || !seen.add(button.id)) return@mapNotNull null
        if (!button.isFolder) return@mapNotNull button
        val members = button.members.filter { !it.isFolder && it.id != button.id && allowed(it.id) }
            .distinctBy { it.id }
            .filter { seen.add(it.id) }
        if (members.isEmpty()) return@mapNotNull null
        // Hiding the first action must never silently redirect a tap to another action.
        button.copy(members = members, tapFirst = button.tapFirst && members.first() == button.cover)
    }
}

/**
 * Unified configuration for both Kawaii Bar and Status Area buttons layout.
 * Stored in a single JSON file for easier management.
 */
@Serializable
data class ButtonsLayoutConfig(
    /**
     * List of buttons to display on Kawaii Bar, in order.
     * Maximum 6 buttons recommended for visual balance.
     * The Status Area is opened by the fixed left-side button and should not be added here.
     */
    @SerialName("kawaiiBarButtons")
    val kawaiiBarButtons: List<ConfigurableButton>,

    /**
     * List of buttons to display in Status Area, in order.
     * Displayed in a 4-column grid layout.
     * Note: 'input_method_options' button is always added automatically at the end and should not be in this list.
     */
    @SerialName("statusAreaButtons")
    val statusAreaButtons: List<ConfigurableButton>,

    /**
     * Configuration for the Status Area button.
     * Always present on the left side of the idle bar and opens additional settings.
     * Supports custom icon, text, and label.
     */
    @SerialName("toolbarToggleButton")
    val toolbarToggleButton: ConfigurableButton = ConfigurableButton("toolbar_toggle"),

    /**
     * Configuration for the hide keyboard button.
     * Always present on the right side of the idle bar.
     * Supports custom icon, text, and label.
     */
    @SerialName("hideKeyboardButton")
    val hideKeyboardButton: ConfigurableButton = ConfigurableButton("hide_keyboard"),

    /** Null distributes buttons evenly. Otherwise 0..100 positions the compact row in free space. */
    val kawaiiBarPosition: Int? = null
) {
    companion object {
        /**
         * Default unified button configuration.
         */
        fun default(): ButtonsLayoutConfig = ButtonsLayoutConfig(
            kawaiiBarButtons = listOf(
                ConfigurableButton("undo"),
                ConfigurableButton("redo"),
                ConfigurableButton("cursor_move"),
                ConfigurableButton("floating_toggle"),
                ConfigurableButton("clipboard"),
                ConfigurableButton("theme_toggle")
            ),
            // Note: input_method_options is always added automatically at the end of Status Area
            statusAreaButtons = listOf(
                ConfigurableButton("theme"),
                ConfigurableButton("icon_theme"),
                ConfigurableButton("reload_config"),
                ConfigurableButton("virtual_keyboard"),
                ConfigurableButton("one_handed_keyboard")
            )
        )
    }
}

/**
 * The status area has a fixed opener, so obsolete "more" buttons are not displayed.
 * Respect the saved list: removing a default button must not add it back on the next load.
 */
fun ButtonsLayoutConfig.displayedKawaiiBarButtons(
    password: Boolean = false
): List<ConfigurableButton> = kawaiiBarButtons.visibleButtons(password)

/** Whether either the toolbar or status area already exposes the voice input action. */
fun ButtonsLayoutConfig.hasVoiceInputButton(): Boolean =
    (kawaiiBarButtons + statusAreaButtons).includingMembers().any { it.id == "voice_input" }

private val migrationJson = Json { prettyPrint = true }

/**
 * One-time migration for the retired `show_voice_input_button` preference.
 *
 * The old switch appended a voice button to the toolbar at runtime. Now that the toolbar is
 * fully configurable, persist that button once so existing users keep seeing it in the same
 * position and can edit or remove it in the button customizer.
 */
internal fun migrateLegacyVoiceInputButton(file: File): Boolean {
    val config = if (file.exists()) {
        runCatching { UserJsonConfigStore.parser.decodeFromString<ButtonsLayoutConfig>(file.readText()) }
            .getOrNull() ?: return false
    } else {
        ButtonsLayoutConfig.default()
    }
    if (config.hasVoiceInputButton()) return true
    val migrated = config.copy(
        kawaiiBarButtons = config.kawaiiBarButtons + ConfigurableButton("voice_input")
    )
    return runCatching {
        FileUtil.writeAtomically(file, migrationJson.encodeToString(migrated) + "\n")
        true
    }.getOrDefault(false)
}

/**
 * Configuration for Kawaii Bar buttons layout.
 * @deprecated Use [ButtonsLayoutConfig] instead
 */
@Deprecated("Use ButtonsLayoutConfig instead", ReplaceWith("ButtonsLayoutConfig"))
@Serializable
data class KawaiiBarButtonsConfig(
    /**
     * List of buttons to display on Kawaii Bar, in order.
     * Maximum 6 buttons recommended for visual balance.
     */
    @SerialName("buttons")
    val buttons: List<ConfigurableButton>
) {
    companion object {
        /**
         * Default Kawaii Bar button configuration.
         * The Status Area is opened by the fixed left-side button and is not part of this default config.
         */
        @Deprecated("Use ButtonsLayoutConfig.default() instead")
        @Suppress("DEPRECATION")
        fun default(): KawaiiBarButtonsConfig = KawaiiBarButtonsConfig(
            buttons = listOf(
                ConfigurableButton("undo"),
                ConfigurableButton("redo"),
                ConfigurableButton("cursor_move"),
                ConfigurableButton("floating_toggle"),
                ConfigurableButton("clipboard")
            )
        )
    }
}

/**
 * Configuration for Status Area buttons layout.
 * @deprecated Use [ButtonsLayoutConfig] instead
 */
@Deprecated("Use ButtonsLayoutConfig instead", ReplaceWith("ButtonsLayoutConfig"))
@Serializable
data class StatusAreaButtonsConfig(
    /**
     * List of buttons to display in Status Area, in order.
     * Displayed in a 4-column grid layout.
     */
    @SerialName("buttons")
    val buttons: List<ConfigurableButton>
) {
    companion object {
        /**
         * Default Status Area button configuration.
         */
        @Deprecated("Use ButtonsLayoutConfig.default() instead")
        @Suppress("DEPRECATION")
        fun default(): StatusAreaButtonsConfig = StatusAreaButtonsConfig(
            // Note: input_method_options is always added automatically at the end of Status Area
            buttons = listOf(
                ConfigurableButton("theme"),
                ConfigurableButton("reload_config"),
                ConfigurableButton("virtual_keyboard"),
                ConfigurableButton("one_handed_keyboard")
            )
        )
    }
}
