/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionService
import timber.log.Timber

/**
 * A RecognitionService implementation installed on the device that can be bound with
 * `SpeechRecognizer.createSpeechRecognizer(context, component)`.
 *
 * [unavailableReason] is non-null when the service does not match the RecognitionService
 * interface or cannot be bound through this Android version's framework path, so the picker
 * can show *why* an engine will not work instead of failing on start.
 */
data class RecognitionServiceCandidate(
    val component: ComponentName,
    val label: String,
    val unavailableReason: RecognitionServiceUnavailable? = null
) {
    val available: Boolean get() = unavailableReason == null
}

/** Why a RecognitionService cannot serve this app. */
enum class RecognitionServiceUnavailable {
    /** Not installed or disabled. */
    NOT_INSTALLED,

    /** The service is not exported on an Android version where the app binds it directly. */
    NOT_EXPORTED,

    /** The service requires a permission the app does not hold when it binds directly. */
    MISSING_PERMISSION,

    /** `Settings.Secure.voice_recognition_service` is empty: no default engine is configured. */
    NOT_CONFIGURED,

    /** The component does not advertise the RecognitionService interface. */
    NOT_A_RECOGNITION_SERVICE
}

/**
 * Enumerates installed [RecognitionService] implementations. This requires the
 * `android.speech.RecognitionService` intent to be declared in the manifest `<queries>`.
 */
object RecognitionServiceRegistry {

    /** `Settings.Secure` key holding the framework's default recognition service. */
    private const val DEFAULT_SERVICE_SETTING = "voice_recognition_service"

    fun query(context: Context): List<RecognitionServiceCandidate> {
        val pm = context.packageManager
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        return try {
            pm.queryIntentServices(intent, 0).orEmpty()
                .mapNotNull { info ->
                    val si = info.serviceInfo ?: return@mapNotNull null
                    val component = ComponentName(si.packageName, si.name)
                    RecognitionServiceCandidate(
                        component = component,
                        label = si.loadLabel(pm).toString(),
                        unavailableReason = probeService(context, si),
                    )
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        } catch (e: Exception) {
            Timber.w(e, "failed to query recognition services")
            emptyList()
        }
    }

    fun isAvailable(context: Context, component: ComponentName): Boolean =
        probe(context, component) == null

    /**
     * Verify that the framework can use [component] for this app, without starting a session.
     *
     * Android 12 and newer use the system speech manager, which checks that the component
     * advertises the RecognitionService interface and binds on the app's behalf. Older
     * versions bind directly from this app and also require an exported service and any
     * declared bind permission.
     *
     * @return null when the component can be bound, otherwise the reason it cannot.
     */
    fun probe(context: Context, component: ComponentName): RecognitionServiceUnavailable? {
        val si = serviceInfo(context, component) ?: return RecognitionServiceUnavailable.NOT_INSTALLED
        return probeService(context, si)
    }

    /**
     * The service the framework would use when no component is passed to
     * `SpeechRecognizer.createSpeechRecognizer(context)`, or null when the device has none
     * configured. This is *not* the same as "whatever package handles the intent": a default
     * has to be selected in the system voice-input settings.
     */
    fun defaultComponent(context: Context): ComponentName? = try {
        Settings.Secure.getString(context.contentResolver, DEFAULT_SERVICE_SETTING)
            ?.takeIf { it.isNotBlank() }
            ?.let { ComponentName.unflattenFromString(it) }
    } catch (e: Exception) {
        Timber.w(e, "failed to read the default recognition service")
        null
    }

    /**
     * Label of the configured default service, or null when it is missing or unreadable.
     * Used by the picker so the system-default entry names the engine it will actually use.
     */
    fun defaultServiceLabel(context: Context): String? {
        val component = defaultComponent(context) ?: return null
        val si = serviceInfo(context, component) ?: return null
        return try {
            si.loadLabel(context.packageManager).toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Availability of the system default engine, checked through the same framework path as
     * an explicitly selected component.
     */
    fun probeDefault(context: Context): RecognitionServiceUnavailable? {
        val component = defaultComponent(context) ?: return RecognitionServiceUnavailable.NOT_CONFIGURED
        val si = serviceInfo(context, component) ?: return RecognitionServiceUnavailable.NOT_INSTALLED
        return probeService(context, si)
    }

    private fun probeService(context: Context, si: ServiceInfo): RecognitionServiceUnavailable? {
        if (!advertisesRecognitionService(context, si)) {
            return RecognitionServiceUnavailable.NOT_A_RECOGNITION_SERVICE
        }
        // Android 12+ routes sessions through SpeechRecognitionManagerService. It verifies the
        // service interface and binds from system_server, so the app's exported and permission
        // checks do not describe whether the framework can connect.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return null
        if (!si.exported) return RecognitionServiceUnavailable.NOT_EXPORTED
        val permission = si.permission ?: return null
        return if (holdsPermission(context, permission)) {
            null
        } else {
            RecognitionServiceUnavailable.MISSING_PERMISSION
        }
    }

    private fun advertisesRecognitionService(context: Context, si: ServiceInfo): Boolean = try {
        val component = ComponentName(si.packageName, si.name)
        context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .orEmpty()
            .any { resolveInfo ->
                val resolved = resolveInfo.serviceInfo
                resolved != null && ComponentName(resolved.packageName, resolved.name) == component
            }
    } catch (e: Exception) {
        Timber.w(e, "failed to verify recognition service %s", si.name)
        false
    }

    @Suppress("DEPRECATION")
    private fun holdsPermission(context: Context, permission: String): Boolean = try {
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    private fun serviceInfo(context: Context, component: ComponentName): ServiceInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getServiceInfo(component, PackageManager.ComponentInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getServiceInfo(component, 0)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        Timber.w(e, "failed to resolve %s", component.flattenToShortString())
        null
    }

    /**
     * Parse a stored flattened component name (`package/class`); empty or unparseable
     * values mean "use the system default service".
     */
    fun parseComponent(raw: String?): ComponentName? {
        if (raw.isNullOrBlank()) return null
        return try {
            ComponentName.unflattenFromString(raw)
        } catch (e: Exception) {
            null
        }
    }
}
