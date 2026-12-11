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
