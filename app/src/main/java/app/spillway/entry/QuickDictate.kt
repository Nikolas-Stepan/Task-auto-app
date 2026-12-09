package app.spillway.entry

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.spillway.ui.MainActivity
import app.spillway.widgets.WidgetCaptureService
import app.spillway.widgets.WidgetCaptureState
import app.spillway.widgets.WidgetUpdater

/**
 * One-tap dictation from outside the app: the Quick Settings tile, the "Spillway Dictate" launcher entry
 * (which Samsung's side-key double-press can open) and the app shortcut all land here. It starts or stops
 * the same background capture the widget uses – words are filed and shown on the widget/notification, with
 * Undo. Works over the lock screen; the transcript is never shown there until the phone is unlocked.
 */
class QuickDictateActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (WidgetCaptureService.canRunFromWidget(this)) {
            WidgetCaptureService.intent(this, WidgetCaptureService.ACTION_TOGGLE).send()
        } else {
            // No microphone permission or speech engine yet: open the normal capture screen instead.
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(WidgetUpdater.EXTRA_START_CAPTURE, true),
            )
        }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}

class DictateTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val recording = WidgetCaptureState.sanitize(this, WidgetCaptureService.running).phase == WidgetCaptureState.Phase.RECORDING
        qsTile?.apply {
            state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "Dictate"
            subtitle = if (recording) "Listening – tap to file" else "Spillway"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val open = Intent(this, QuickDictateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Opening an activity (not starting the service directly) is what lets the microphone start from here.
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(open)
        }
    }
}
