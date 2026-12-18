/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import androidx.core.content.edit
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.input.config.migrateLegacyVoiceInputButton
import org.fcitx.fcitx5.android.input.keyboard.StrokeGestureSensitivity
import org.fcitx.fcitx5.android.input.keyboard.StrokeGestureSensitivityLevel
import org.fcitx.fcitx5.android.utils.DeviceUtil
import timber.log.Timber
import java.io.File

object AppPrefsMigration {

    private const val MIGRATION_VERSION_KEY = "app_prefs_migration_version"
    private const val KEYPRESS_WORKAROUND_MIGRATION_VERSION = 2
    private const val STROKE_SENSITIVITY_MIGRATION_VERSION = 3
    private const val RETIRED_SWITCHES_MIGRATION_VERSION = 4
    private const val STROKE_SENSITIVITY_KEY = "stroke_gesture_sensitivity"
    private const val LEGACY_SHOW_VOICE_BUTTON_KEY = "show_voice_input_button"
    private const val LEGACY_SHOW_LANG_SWITCH_KEY = "show_lang_switch_key"

    fun apply(sharedPreferences: SharedPreferences, buttonsLayoutFile: File? = null) {
        val version = sharedPreferences.getInt(MIGRATION_VERSION_KEY, 0)
        val sensitivity = sensitivityToRepair(sharedPreferences)
        val hasRetiredSwitches = sharedPreferences.contains(LEGACY_SHOW_VOICE_BUTTON_KEY) ||
            sharedPreferences.contains(LEGACY_SHOW_LANG_SWITCH_KEY)
        if (version >= RETIRED_SWITCHES_MIGRATION_VERSION && sensitivity == null && !hasRetiredSwitches) return

        val voiceButtonMigrated = migrateLegacyVoiceButton(sharedPreferences, buttonsLayoutFile)
        val targetVersion = if (voiceButtonMigrated) RETIRED_SWITCHES_MIGRATION_VERSION
        else STROKE_SENSITIVITY_MIGRATION_VERSION
        sharedPreferences.edit(commit = true) {
            if (version < KEYPRESS_WORKAROUND_MIGRATION_VERSION) {
                val enabled = DeviceUtil.isVivoOriginOS || DeviceUtil.isMIUI
                putBoolean("vivo_keypress_workaround", enabled)
            }
            if (sensitivity != null) putString(STROKE_SENSITIVITY_KEY, sensitivity.name)
            if (voiceButtonMigrated) {
                remove(LEGACY_SHOW_VOICE_BUTTON_KEY)
                remove(LEGACY_SHOW_LANG_SWITCH_KEY)
            }
            if (version < targetVersion) putInt(MIGRATION_VERSION_KEY, targetVersion)
        }
        if (sensitivity != null) Timber.i("Migrated stroke gesture sensitivity to ${sensitivity.name}")
    }

    private fun migrateLegacyVoiceButton(
        sharedPreferences: SharedPreferences,
        buttonsLayoutFile: File?
    ): Boolean {
        val legacyEnabled = try {
            sharedPreferences.getBoolean(LEGACY_SHOW_VOICE_BUTTON_KEY, false)
        } catch (_: ClassCastException) {
            sharedPreferences.all[LEGACY_SHOW_VOICE_BUTTON_KEY] == true
        }
        if (!legacyEnabled) return true
        val file = buttonsLayoutFile ?: runCatching { UserConfigFiles.buttonsLayoutConfig() }.getOrNull()
            ?: return false
        return migrateLegacyVoiceInputButton(file)
    }

    // A slider build or a restored backup can write the old type after migration has run.
    private fun sensitivityToRepair(prefs: SharedPreferences): StrokeGestureSensitivityLevel? {
        val name = try {
            prefs.getString(STROKE_SENSITIVITY_KEY, null) ?: return null
        } catch (_: ClassCastException) {
            val value = prefs.all[STROKE_SENSITIVITY_KEY]
            return if (value is Int) StrokeGestureSensitivity.fromLegacyValue(value)
            else StrokeGestureSensitivity.DEFAULT_VALUE
        }
        return if (StrokeGestureSensitivityLevel.entries.any { it.name == name }) null
        else StrokeGestureSensitivity.DEFAULT_VALUE
    }
}
