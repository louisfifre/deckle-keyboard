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
        tile.subtitle = getString(if (recording) R.string.tile_recording else R.string.tile_idle)
        tile.updateTile()
    }

    override fun onClick() {
        if (RecordingService.current != null) {
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
            return
        }
        val start = PendingIntent.getActivity(
            this, 0, Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        startActivityAndCollapse(start)
    }
}
