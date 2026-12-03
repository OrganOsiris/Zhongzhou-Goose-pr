/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.util.Log
import androidx.core.content.edit
import org.fcitx.fcitx5.android.utils.DeviceInfoCollector
import org.fcitx.fcitx5.android.utils.DeviceType

/**
 * Split keyboard state manager.
 *
 * Centralizes split keyboard state management to avoid duplicated logic and ensure consistency.
 */
class SplitKeyboardStateManager private constructor(private val context: Context) {

    private val prefs = AppPrefs.getInstance()
    private val keyboardPrefs = prefs.keyboard

    private var cachedDeviceInfo: DeviceInfoCollector.DeviceInfo? = null
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var lastSmallestWidthDp: Int = 0

    /**
     * Get current device info (cached).
     * 
     * Cache is refreshed when:
     * 1. Cache is null (first access)
     * 2. Screen orientation changed (portrait ↔ landscape)
     * 3. Smallest width changed (foldable inner/outer screen switch)
     */
    fun getDeviceInfo(refresh: Boolean = false): DeviceInfoCollector.DeviceInfo {
        if (refresh || shouldRefreshCache()) {
            cachedDeviceInfo = DeviceInfoCollector.collect(context)
            lastOrientation = context.resources.configuration.orientation
            lastSmallestWidthDp = context.resources.configuration.smallestScreenWidthDp
            Log.d(TAG, "Device info refreshed: orientation=$lastOrientation, smallestWidth=$lastSmallestWidthDp")
        }
        return cachedDeviceInfo!!
    }

    /**
     * Check if cache should be refreshed.
     * 
     * Cache refresh is triggered when:
     * 1. Orientation changed (portrait ↔ landscape)
     * 2. Smallest width changed (foldable inner/outer screen switch)
     */
    private fun shouldRefreshCache(): Boolean {
        val currentOrientation = context.resources.configuration.orientation
        val currentSmallestWidth = context.resources.configuration.smallestScreenWidthDp
        
        val orientationChanged = currentOrientation != lastOrientation
        val screenConfigChanged = currentSmallestWidth != lastSmallestWidthDp
        
        if (orientationChanged) {
            Log.d(TAG, "Orientation changed: $lastOrientation → $currentOrientation")
        }
        if (screenConfigChanged) {
            Log.d(TAG, "Smallest width changed: $lastSmallestWidthDp → $currentSmallestWidth")
        }
        
        return orientationChanged || screenConfigChanged
    }

    /**
     * Manually refresh device info cache.
     * 
     * Call this when you detect a foldable screen state change (inner/outer screen switch).
     */
    fun refreshDeviceInfo() {
        Log.d(TAG, "Manual device info refresh requested")
        getDeviceInfo(refresh = true)
    }

    /** Use the keyboard view's configuration and density, including in multi-window mode. */
    fun shouldUseSplitKeyboard(resources: Resources, viewWidthPx: Int): Boolean {
        val widthDp = (viewWidthPx / resources.displayMetrics.density).toInt()
        return shouldUseSplitKeyboardForWidthDp(resources.configuration.orientation, widthDp)
    }

    fun shouldUseSplitKeyboardForWidthDp(orientation: Int, keyboardWidthDp: Int): Boolean =
        keyboardPrefs.splitKeyboardEnabled.getValue() &&
            keyboardWidthDp >= getSplitKeyboardThreshold(orientation)

    private fun thresholdPreference(orientation: Int) =
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) keyboardPrefs.splitKeyboardThresholdLandscape
        else keyboardPrefs.splitKeyboardThresholdPortrait

    private fun gapPreference(orientation: Int) =
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) keyboardPrefs.splitKeyboardGapPercentLandscape
        else keyboardPrefs.splitKeyboardGapPercentPortrait

    fun getSplitKeyboardThreshold(orientation: Int): Int =
        thresholdPreference(orientation).getValue().takeIf { it != 0 }
            ?: keyboardPrefs.splitKeyboardThreshold.getValue()

    fun setSplitKeyboardThreshold(orientation: Int, thresholdDp: Int) {
        thresholdPreference(orientation).setValue(thresholdDp.coerceIn(THRESHOLD_MIN, THRESHOLD_MAX))
    }

    fun getSplitGapPercent(orientation: Int): Int {
        val gapPercent = gapPreference(orientation).getValue().takeIf { it != 0 }
            ?: keyboardPrefs.splitKeyboardGapPercent.getValue()
        return gapPercent.coerceIn(GAP_MIN, GAP_MAX)
    }

    fun setSplitGapPercent(orientation: Int, gapPercent: Int) {
        gapPreference(orientation).setValue(gapPercent.coerceIn(GAP_MIN, GAP_MAX))
    }

    fun setCalibration(orientation: Int, thresholdDp: Int, gapPercent: Int) {
        val threshold = thresholdPreference(orientation)
        val gap = gapPreference(orientation)
        threshold.sharedPreferences.edit {
            putInt(threshold.key, thresholdDp.coerceIn(THRESHOLD_MIN, THRESHOLD_MAX))
            putInt(gap.key, gapPercent.coerceIn(GAP_MIN, GAP_MAX))
        }
    }

    /**
     * Get recommended threshold based on device type.
     */
    fun getRecommendedThreshold(): Pair<Int, String> {
        val deviceType = getDeviceInfo().deviceType
        return when (deviceType) {
            DeviceType.TABLET -> 420 to "split_keyboard_recommend_reason_tablet"
            DeviceType.FOLDABLE -> {
                val info = getDeviceInfo()
                if (info.hasMultipleScreens) {
                    val minSmallestWidth = info.screenConfigs.minOfOrNull { it.smallestWidthDp } ?: 440
                    440 to "split_keyboard_recommend_reason_foldable_multi"
                } else {
                    440 to "split_keyboard_recommend_reason_foldable"
                }
            }
            DeviceType.LARGE_PHONE -> 520 to "split_keyboard_recommend_reason_large_phone"
            DeviceType.SMALL_PHONE -> 500 to "split_keyboard_recommend_reason_small_phone"
            DeviceType.PHONE -> 470 to "split_keyboard_recommend_reason_phone"
        }
    }

    /**
     * Get recommended gap based on device type.
     */
    fun getRecommendedGap(): Int {
        return when (getDeviceInfo().deviceType) {
            DeviceType.TABLET -> 25
            DeviceType.FOLDABLE -> 20
            else -> 18
        }
    }

    /**
     * Companion object for singleton access.
     */
    companion object {
        private const val TAG = "SplitKeyboardState"
        const val DEFAULT_THRESHOLD = 470
        const val DEFAULT_GAP = 20
        const val THRESHOLD_MIN = 300
        const val THRESHOLD_MAX = 1500
        const val GAP_MIN = 5
        const val GAP_MAX = 60

        @Volatile
        private var instance: SplitKeyboardStateManager? = null

        /**
         * Initialize the manager (must be called before use).
         */
        fun init(context: Context) {
            if (instance == null) {
                synchronized(SplitKeyboardStateManager::class) {
                    if (instance == null) {
                        instance = SplitKeyboardStateManager(context.applicationContext)
                    }
                }
            }
        }

        /**
         * Get the singleton instance.
         */
        fun getInstance(): SplitKeyboardStateManager {
            return instance ?: throw IllegalStateException(
                "SplitKeyboardStateManager not initialized. Call init() first."
            )
        }

        /**
         * Check if manager is initialized.
         */
        fun isInitialized(): Boolean = instance != null
    }
}
