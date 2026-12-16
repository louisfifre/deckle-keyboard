package local.apps.dictation

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Starts or stops a dictation for the tile: shown for an instant, over the locked screen too, so that
 * Android lets the service open the microphone, then gone. Without the microphone permission or
 * the speech model, it opens the app, which asks for the one and offers the other.
 */
class StartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
    }

    override fun onResume() {
        super.onResume()
        if (intent.action == RecordingService.ACTION_STOP) {
            EventLog.info("activity", "StartActivity stops the dictation")
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && ModelDownload.ready(this)) {
            EventLog.info("activity", "StartActivity starts the dictation")
            startForegroundService(Intent(this, RecordingService::class.java))
        } else {
            EventLog.info("activity", "StartActivity opens the app: microphone permission or model missing")
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
