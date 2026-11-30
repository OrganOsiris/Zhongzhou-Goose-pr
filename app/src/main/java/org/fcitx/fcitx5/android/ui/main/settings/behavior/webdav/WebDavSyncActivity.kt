/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.webdav

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import com.google.android.material.appbar.MaterialToolbar as Toolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.webdav.WebDavClient
import org.fcitx.fcitx5.android.data.webdav.WebDavConfig
import org.fcitx.fcitx5.android.data.webdav.WebDavRimeSync
import org.fcitx.fcitx5.android.data.webdav.WebDavSyncPreferences
import org.fcitx.fcitx5.android.data.webdav.WebDavSyncScheduler
import org.fcitx.fcitx5.android.data.webdav.WebDavSyncWorker
import org.fcitx.fcitx5.android.ui.common.OperationStatusView
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.common.WrappingActionRow
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorUi
import org.fcitx.fcitx5.android.utils.settingsColor

/**
 * Settings page for mirroring the Rime `sync` directory with a WebDAV collection
 * (Nutstore, Nextcloud, Synology, ...). Scheduling lives on [WebDavScheduleActivity]; both the
 * manual and the scheduled sync run in [WebDavSyncWorker].
 */
class WebDavSyncActivity : SettingsUiActivity() {
    private lateinit var baseUrlField: TextInputEditText
    private lateinit var remoteDirField: TextInputEditText
    private lateinit var usernameField: TextInputEditText
    private lateinit var passwordField: TextInputEditText
    private lateinit var testButton: MaterialButton
    private lateinit var syncButton: MaterialButton
    private lateinit var scheduleSummary: TextView
    private lateinit var scheduleButton: MaterialButton
    private lateinit var directoryPath: TextView
    private lateinit var localInfo: TextView
    private lateinit var status: OperationStatusView

    private val preferences by lazy { WebDavSyncPreferences(this) }
    private var busy = false
    private var manualRequested = false
    private var manualRunning = false
    private var pendingManualStart = false

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (pendingManualStart) {
                pendingManualStart = false
                enqueueManualSync()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        preferences.load()?.let(::render)
        observeManualSync()
    }

    override fun onResume() {
        super.onResume()
        updateScheduleSummary()
        updateLocalInfo()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onPause() {
        super.onPause()
        if (::baseUrlField.isInitialized) {
            preferences.save(currentConfig())
            applySchedule()
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = Toolbar(this).apply {
            id = R.id.toolbar
            setTitle(R.string.webdav_sync_title)
            setNavigationIcon(R.drawable.ic_baseline_arrow_back_24)
            setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
        }
        root.addView(toolbar)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        root.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))

        val serverCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        serverCard.addView(sectionTitle(R.string.webdav_sync_section_server))
        serverCard.addView(
            TextView(this).apply {
                setText(R.string.webdav_sync_description)
                textSize = 14f
                setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )
        baseUrlField = addField(
            serverCard,
            R.string.webdav_sync_server_label,
            R.string.webdav_sync_server_hint,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        remoteDirField = addField(
            serverCard,
            R.string.webdav_sync_remote_dir_label,
            R.string.webdav_sync_remote_dir_hint,
            InputType.TYPE_CLASS_TEXT
        )
        usernameField = addField(
            serverCard,
            R.string.webdav_sync_username_label,
            R.string.webdav_sync_username_hint,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        )
        passwordField = addField(
            serverCard,
            R.string.webdav_sync_password_label,
            R.string.webdav_sync_password_hint,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )

        val actions = WrappingActionRow(this)
        testButton = MaterialButton(this).apply {
            setText(R.string.webdav_sync_test)
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setOnClickListener { testConnection() }
        }
        syncButton = MaterialButton(this).apply {
            setText(R.string.webdav_sync_start)
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setOnClickListener { startManualSync() }
        }
        actions.addView(testButton, ViewGroup.MarginLayoutParams(-2, -2))
        actions.addView(syncButton, ViewGroup.MarginLayoutParams(-2, -2))
        serverCard.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })

        page.addView(EditorUi.card(this, serverCard), LinearLayout.LayoutParams(-1, -2))

        val scheduleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        scheduleCard.addView(sectionTitle(R.string.webdav_sync_schedule_title))
        scheduleSummary = TextView(this).apply {
            textSize = 16f
            setTextColor(settingsColor(androidx.appcompat.R.attr.colorPrimary))
        }
        scheduleCard.addView(
            scheduleSummary,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )
        scheduleButton = MaterialButton(this).apply {
            setText(R.string.webdav_sync_schedule_open)
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setOnClickListener {
                startActivity(Intent(this@WebDavSyncActivity, WebDavScheduleActivity::class.java))
            }
        }
        scheduleCard.addView(
            scheduleButton,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        page.addView(
            EditorUi.card(this, scheduleCard),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        )

        val directoryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        directoryCard.addView(sectionTitle(R.string.webdav_sync_directory_title))
        directoryPath = TextView(this).apply {
            textSize = 14f
            setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurface))
            setTextIsSelectable(true)
            setText(R.string.webdav_sync_directory_loading)
        }
        directoryCard.addView(directoryPath, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        directoryCard.addView(
            TextView(this).apply {
                setText(R.string.webdav_sync_directory_description)
                textSize = 14f
                setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )
        localInfo = TextView(this).apply {
            textSize = 13f
            setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        directoryCard.addView(localInfo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        page.addView(
            EditorUi.card(this, directoryCard),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        )

        status = OperationStatusView(this)
        page.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        setContentView(root)
        setSupportActionBar(toolbar)
    }

    private fun addField(
        parent: LinearLayout,
        labelRes: Int,
        hintRes: Int,
        inputType: Int
    ): TextInputEditText {
        val layout = TextInputLayout(this).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            hint = getString(labelRes)
            helperText = getString(hintRes)
        }
        val field = TextInputEditText(this).apply { this.inputType = inputType }
        layout.addView(field, LinearLayout.LayoutParams(-1, -2))
        parent.addView(layout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        return field
    }

    private fun sectionTitle(res: Int): TextView = TextView(this).apply {
        setText(res)
        textSize = 16f
        setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurface))
    }

    private fun render(config: WebDavConfig) {
        baseUrlField.setText(config.baseUrl)
        remoteDirField.setText(config.remoteDir)
        usernameField.setText(config.username)
        passwordField.setText(config.password)
    }

    private fun currentConfig(): WebDavConfig = WebDavConfig(
        baseUrl = baseUrlField.text?.toString().orEmpty().trim(),
        remoteDir = remoteDirField.text?.toString().orEmpty().trim(),
        username = usernameField.text?.toString().orEmpty().trim(),
        password = passwordField.text?.toString().orEmpty()
    )

    private fun collectConfig(): WebDavConfig? {
        val config = currentConfig()
        if (!config.isValid()) {
            status.show(getString(R.string.webdav_sync_invalid_url), "", OperationStatusView.State.ERROR)
            return null
        }
        if (config.normalizedRemoteDir.isEmpty()) {
            status.show(getString(R.string.webdav_sync_missing_remote_dir), "", OperationStatusView.State.ERROR)
            return null
        }
        return config
    }

    private fun updateScheduleSummary() {
        if (!::scheduleSummary.isInitialized) return
        scheduleSummary.text = WebDavScheduleText.nextSync(
            this,
            preferences.loadSchedule(),
            preferences.nextSyncAt
        )
    }

    private fun testConnection() {
        if (busy) return
        val config = collectConfig() ?: return
        preferences.save(config)
        applySchedule()
        setBusy(true)
        status.show(getString(R.string.webdav_sync_testing), "", OperationStatusView.State.WORKING, 0)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { WebDavClient(config).checkConnection() }
                status.show(
                    getString(R.string.webdav_sync_test_ok),
                    config.normalizedBaseUrl,
                    OperationStatusView.State.SUCCESS
                )
            } catch (e: Exception) {
                status.show(getString(R.string.webdav_sync_test_failed, describe(e)), "", OperationStatusView.State.ERROR)
            } finally {
                setBusy(false)
            }
        }
    }

    private fun startManualSync() {
        if (busy) return
        val config = collectConfig() ?: return
        preferences.save(config)
        applySchedule()
        manualRequested = true
        if (needsNotificationPermission()) {
            pendingManualStart = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            enqueueManualSync()
        }
    }

    private fun enqueueManualSync() {
        manualRequested = true
        manualRunning = true
        setBusy(true)
        status.show(getString(R.string.webdav_sync_syncing), "", OperationStatusView.State.WORKING, 0)
        WebDavSyncScheduler.enqueueManual(this)
    }

    private fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED

    private fun observeManualSync() {
        lifecycleScope.launch {
            WebDavSyncScheduler.manualWorkFlow(this@WebDavSyncActivity).collect { infos ->
                val info = infos.lastOrNull() ?: return@collect
                if (!manualRequested && !manualRunning && info.state != WorkInfo.State.RUNNING) {
                    return@collect
                }
                when (info.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                        manualRunning = true
                        setBusy(true)
                        status.show(
                            getString(R.string.webdav_sync_syncing),
                            getString(R.string.webdav_sync_manual_queued),
                            OperationStatusView.State.WORKING,
                            0
                        )
                    }

                    WorkInfo.State.RUNNING -> {
                        manualRunning = true
                        setBusy(true)
                        val phase = info.progress.getString(WebDavSyncWorker.PROGRESS_PHASE).orEmpty()
                        val done = info.progress.getInt(WebDavSyncWorker.PROGRESS_DONE, 0)
                        val total = info.progress.getInt(WebDavSyncWorker.PROGRESS_TOTAL, 0)
                        val item = info.progress.getString(WebDavSyncWorker.PROGRESS_ITEM).orEmpty()
                        val percent = if (total > 0) done * 100 / total else 0
                        status.show(
                            getString(R.string.webdav_sync_syncing),
                            when {
                                phase == WebDavSyncWorker.PHASE_RIME ->
                                    getString(R.string.webdav_sync_rime_sync)
                                item.isBlank() -> ""
                                else -> getString(R.string.webdav_sync_progress, done, total, item)
                            },
                            OperationStatusView.State.WORKING,
                            if (total > 0) percent else null
                        )
                    }

                    WorkInfo.State.SUCCEEDED -> {
                        manualRequested = false
                        manualRunning = false
                        setBusy(false)
                        val uploaded = info.outputData.getInt(WebDavSyncWorker.OUT_UPLOADED, 0)
                        val downloaded = info.outputData.getInt(WebDavSyncWorker.OUT_DOWNLOADED, 0)
                        val conflicts = info.outputData.getInt(WebDavSyncWorker.OUT_CONFLICTS, 0)
                        val empty = info.outputData.getBoolean(WebDavSyncWorker.OUT_EMPTY, false)
                        val details = if (conflicts > 0) {
                            getString(R.string.webdav_sync_conflicts, conflicts)
                        } else {
                            ""
                        }
                        val unchanged = info.outputData.getInt(WebDavSyncWorker.OUT_UNCHANGED, 0)
                        status.show(
                            when {
                                empty && unchanged > 0 ->
                                    getString(R.string.webdav_sync_nothing_unchanged, unchanged)
                                empty -> getString(R.string.webdav_sync_nothing)
                                else -> getString(R.string.webdav_sync_done, uploaded, downloaded)
                            },
                            details,
                            OperationStatusView.State.SUCCESS
                        )
                        updateLocalInfo()
                    }

                    WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                        manualRequested = false
                        manualRunning = false
                        setBusy(false)
                        val error = info.outputData.getString(WebDavSyncWorker.OUT_ERROR).orEmpty()
                        status.show(
                            if (error.isBlank()) getString(R.string.webdav_sync_failed_unknown)
                            else getString(R.string.webdav_sync_failed, error),
                            "",
                            OperationStatusView.State.ERROR
                        )
                        updateLocalInfo()
                    }
                }
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        testButton.isEnabled = !value
        syncButton.isEnabled = !value
        scheduleButton.isEnabled = !value
        baseUrlField.isEnabled = !value
        remoteDirField.isEnabled = !value
        usernameField.isEnabled = !value
        passwordField.isEnabled = !value
    }

    private fun updateLocalInfo() {
        val lastSync = preferences.lastSyncAt
        val lastText = if (lastSync > 0) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastSync))
        } else {
            getString(R.string.webdav_sync_never)
        }
        lifecycleScope.launch {
            val (directory, count) = withContext(Dispatchers.IO) {
                val dir = WebDavRimeSync.currentSyncDirectory()
                val files = dir?.takeIf { it.isDirectory }?.walkTopDown()?.count { it.isFile } ?: 0
                dir to files
            }
            directoryPath.text = directory?.absolutePath ?: getString(R.string.webdav_sync_directory_unavailable)
            localInfo.text = getString(
                R.string.webdav_sync_local_info,
                count,
                lastText
            )
        }
    }

    private fun describe(e: Exception): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    /**
     * A schedule without a usable server URL stays stored but is not enqueued; the server
     * settings are edited on this page, so the schedule has to be re-evaluated after saving.
     */
    private fun applySchedule() {
        val schedule = preferences.loadSchedule()
        val config = preferences.load()
        val active = schedule.enabled && config != null && config.isValid()
        val effective = if (active) schedule else schedule.copy(enabled = false)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { WebDavSyncScheduler.apply(applicationContext, effective) }
            updateScheduleSummary()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
