package local.apps.dictation

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class DictationTile : TileService() {

    companion object {
        fun refresh(context: Context) =
            requestListeningState(context, ComponentName(context, DictationTile::class.java))
    }

    override fun onStartListening() {
        val tile = qsTile ?: return
        val recording = RecordingService.current != null
        tile.state = if (recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val suspended = RecordingService.state == RecordingService.State.SUSPENDED
        tile.subtitle = getString(if (suspended) R.string.tile_suspended else if (recording) R.string.tile_recording else R.string.tile_idle)
        tile.updateTile()
        EventLog.info("tile", "listening, shown ${if (suspended) "suspended" else if (recording) "recording" else "idle"}")
    }

    override fun onClick() {
        if (RecordingService.current != null) {
            EventLog.info("tile", "clicked: stop, the quick settings stay open")
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
            qsTile?.apply {
                state = Tile.STATE_INACTIVE
                subtitle = getString(R.string.tile_idle)
                updateTile()
            }
            return
        }
        // Android lets the microphone start only from an app the user sees: started from here,
        // it is refused once the app has left the screen for a while.
        EventLog.info("tile", "clicked: start through StartActivity")
        val intent = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
    }
}
