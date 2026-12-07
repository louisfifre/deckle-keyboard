package local.apps.dictation

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle

/**
 * Starts a dictation for the tile: shown for an instant, over the locked screen too, so that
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
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && ModelDownload.ready(this)) {
            startForegroundService(Intent(this, RecordingService::class.java))
        } else {
            startActivity(Intent(this, MainActivity::class.java))
        }
        finish()
    }
}
