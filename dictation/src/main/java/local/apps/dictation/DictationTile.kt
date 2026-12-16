package local.apps.dictation

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * The one gesture that starts and stops a dictation from anywhere, locked screen included: a
 * tile of the quick settings, which the user pulls down from the top of any screen. On while a
 * dictation records, off otherwise.
 *
 * Android lets the microphone start only from an app the user sees, so the tile starts the
 * dictation through [StartActivity], a window without content that opens over the locked
 * screen, starts the service and closes at once: the user stays where they were.
 */
class DictationTile : TileService() {

    companion object {
        /** Asks Android to read the tile's state again, after a dictation starts or stops. */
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

    /**
     * Starts or stops through [StartActivity], which Android lets the tile open while it folds
     * the quick settings away: the user is back where they were, and at a stop they see the
     * notification say the text is copied as the panel closes.
     */
    override fun onClick() {
        val stop = RecordingService.current != null
        val intent = Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (stop) intent.action = RecordingService.ACTION_STOP
        EventLog.info("tile", "clicked: ${if (stop) "stop" else "start"} through StartActivity")
        // One request code per action, so that the two never stand for each other.
        startActivityAndCollapse(PendingIntent.getActivity(this, if (stop) 1 else 0, intent, PendingIntent.FLAG_IMMUTABLE))
        if (stop) qsTile?.apply {
            state = Tile.STATE_INACTIVE
            subtitle = getString(R.string.tile_idle)
            updateTile()
        }
    }
}
