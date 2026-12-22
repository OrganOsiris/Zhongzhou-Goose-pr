/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.clipboardsync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gate logic for the JS-only clipboard sync runtime.
 *
 * These cases pin the combinations that let the built-in service live without a cloud profile.
 * Before the JS wiring every one of them was a hard "nothing to do": an explicitly selected
 * plugin provider had no way to keep the service (and its foreground notification) running.
 * Pure JVM logic only - no Service instance, no Android runtime, no Robolectric.
 */
class MainServiceJsSyncGateTest {

    @Test
    fun cloudProfileStillNeedsQuickSyncToAutostart() {
        assertTrue(MainServiceJsSyncGate.shouldAutoStart(
            quickSync = true,
            hasConfiguredCurrent = true,
            jsSelected = false,
        ))
        // Quick sync on but no server address: unchanged, still refuses to start.
        assertFalse(MainServiceJsSyncGate.shouldAutoStart(
            quickSync = true,
            hasConfiguredCurrent = false,
            jsSelected = false,
        ))
    }

    @Test
    fun jsSelectionAutostartsWithoutQuickSyncOrProfile() {
        assertTrue(MainServiceJsSyncGate.shouldAutoStart(
            quickSync = false,
            hasConfiguredCurrent = false,
            jsSelected = true,
        ))
        assertFalse(MainServiceJsSyncGate.shouldAutoStart(
            quickSync = false,
            hasConfiguredCurrent = false,
            jsSelected = false,
        ))
    }

    @Test
    fun startServiceNeedsBothARequestAndARuntime() {
        // JS selection alone is enough to start the service.
        assertTrue(MainServiceJsSyncGate.canStartService(true, false, true))
        assertTrue(MainServiceJsSyncGate.hasRunnableTarget(false, true))
        // Quick sync on without a profile: the old "please set a server" path stays reachable.
        assertTrue(MainServiceJsSyncGate.canStartService(false, true, false))
        assertFalse(MainServiceJsSyncGate.hasRunnableTarget(false, false))
        // Nothing asks for the service, so it is never started even with a profile.
        assertFalse(MainServiceJsSyncGate.canStartService(false, false, false))
    }

    @Test
    fun forcedEnableWithoutAnythingKeepsTheToastBranch() {
        // forceEnableSync passes the first gate but the second one still reports no runtime,
        // which is exactly where startSyncService shows "please set server address".
        assertTrue(MainServiceJsSyncGate.canStartService(true, false, false))
        assertFalse(MainServiceJsSyncGate.hasRunnableTarget(false, false))
    }

    @Test
    fun startCommandOnlyStopsWhenNothingCanRun() {
        assertTrue(MainServiceJsSyncGate.shouldStopOnStartCommand(
            hasConfiguredCurrent = false,
            jsSelected = false,
        ))
        assertFalse(MainServiceJsSyncGate.shouldStopOnStartCommand(
            hasConfiguredCurrent = true,
            jsSelected = false,
        ))
        assertFalse(MainServiceJsSyncGate.shouldStopOnStartCommand(
            hasConfiguredCurrent = false,
            jsSelected = true,
        ))
    }

    @Test
    fun queuedRefreshCannotReviveTheService() {
        assertTrue(MainServiceJsSyncGate.mustStopForDisabledRuntime(
            refreshAction = true,
            forceEnableSync = false,
            quickSync = false,
            jsSelected = false,
        ))
        assertFalse(MainServiceJsSyncGate.mustStopForDisabledRuntime(
            refreshAction = true,
            forceEnableSync = false,
            quickSync = false,
            jsSelected = true,
        ))
        assertFalse(MainServiceJsSyncGate.mustStopForDisabledRuntime(
            refreshAction = true,
            forceEnableSync = true,
            quickSync = false,
            jsSelected = false,
        ))
        // A non-refresh action (capture, suppress) is unaffected.
        assertFalse(MainServiceJsSyncGate.mustStopForDisabledRuntime(
            refreshAction = false,
            forceEnableSync = false,
            quickSync = false,
            jsSelected = false,
        ))
    }

    @Test
    fun jsRuntimeAlsoNeedsTheScreen() {
        assertTrue(MainServiceJsSyncGate.shouldRunJsSync(true, true))
        assertFalse(MainServiceJsSyncGate.shouldRunJsSync(true, false))
        assertFalse(MainServiceJsSyncGate.shouldRunJsSync(false, true))
    }

    @Test
    fun foregroundNotificationFollowsEitherRuntime() {
        assertTrue(MainServiceJsSyncGate.shouldRunInForeground(true, false, true))
        assertTrue(MainServiceJsSyncGate.shouldRunInForeground(false, true, true))
        // Screen off releases the dataSync foreground state for both runtimes.
        assertFalse(MainServiceJsSyncGate.shouldRunInForeground(true, true, false))
        assertFalse(MainServiceJsSyncGate.shouldRunInForeground(false, false, true))
    }

    @Test
    fun tickIsIndependentOfCloudTransportAndStartsOnlyOnce() {
        assertTrue(MainServiceJsSyncGate.shouldStartJsTick(shouldRunJsSync = true, tickAlreadyActive = false))
        assertFalse(MainServiceJsSyncGate.shouldStartJsTick(shouldRunJsSync = false, tickAlreadyActive = false))
        assertFalse(MainServiceJsSyncGate.shouldStartJsTick(shouldRunJsSync = true, tickAlreadyActive = true))
    }

    @Test
    fun healthMonitorSurvivesOnEitherRuntime() {
        assertTrue(MainServiceJsSyncGate.shouldRunHealthMonitor(true, false))
        assertTrue(MainServiceJsSyncGate.shouldRunHealthMonitor(false, true))
        assertFalse(MainServiceJsSyncGate.shouldRunHealthMonitor(false, false))
    }

    @Test
    fun jsOnlyNotificationFollowsAnEnabledCloudProfile() {
        assertTrue(MainServiceJsSyncGate.usesJsOnlyNotification(cloudSyncEnabled = false))
        assertFalse(MainServiceJsSyncGate.usesJsOnlyNotification(cloudSyncEnabled = true))
    }
}
