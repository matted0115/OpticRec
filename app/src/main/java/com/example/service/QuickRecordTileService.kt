package com.example.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.R
import com.example.model.RecordingState

/**
 * Samsung One UI 7 / Android 15 Quick Settings Tile for instant one-tap screen recording.
 */
class QuickRecordTileService : TileService() {

    companion object {
        const val EXTRA_QUICK_START = "extra_quick_start_recording"

        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context,
                    ComponentName(context, QuickRecordTileService::class.java)
                )
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        if (RecordingSessionController.isRecordingOrPaused) {
            ScreenRecordService.sendControlAction(this, ScreenRecordService.ACTION_STOP)
            syncTileUi()
        } else {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_QUICK_START, true)
            }
            val pi = PendingIntent.getActivity(
                this,
                9001,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        }
    }

    private fun syncTileUi() {
        val tile = qsTile ?: return
        val state = RecordingSessionController.state.value
        when (state) {
            is RecordingState.Recording -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(
                    if (state.isPaused) R.string.tile_state_paused else R.string.tile_state_recording
                )
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.tile_state_ready)
            }
        }
        tile.label = getString(R.string.tile_record_label)
        tile.updateTile()
    }
}
