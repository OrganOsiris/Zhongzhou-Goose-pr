package org.fcitx.fcitx5.android.clipboardsync.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.clipboardsync.MainService

@SuppressLint("NewApi")
class QuickSyncTileService : TileService() {

    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_QUICK_SYNC) {
            refreshTile()
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        refreshTile()
    }

    override fun onStopListening() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onStopListening()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    /** The tile pauses both active targets and restores the previous cloud choice. */
    override fun onClick() {
        super.onClick()
        MainService.toggleQuickSync(this)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = MainService.shouldAutoStart(this)
        tile.label = getString(R.string.quick_sync_tile_label)
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    companion object {
        private const val PREF_QUICK_SYNC = "quick_sync"

        fun requestTileRefresh(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
            requestListeningState(
                context,
                ComponentName(context, QuickSyncTileService::class.java)
            )
        }
    }
}
