package local.apps.dictation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

/**
 * Records one take in a foreground service of type microphone: Android keeps it
 * running with the screen locked, as long as it was started while the app was
 * in front of the user.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_STOP = "local.apps.dictation.STOP"
        const val TAG = "Dictation"
        private const val CHANNEL = "recording"
        // The microphone gives the form the core writes: takes::SAMPLE_RATE, 16-bit, mono.
        private const val SAMPLE_RATE = 16_000

        /** The take being written, or null when nothing records. */
        @Volatile
        var current: File? = null
            private set

        /** Called on the main thread each time recording starts or stops. */
        var onChange: (() -> Unit)? = null
    }

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        // Keeps the processor awake while the screen is off, so that no sound is missed.
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:recording")
            .apply { acquire() }

        val now = LocalDateTime.now()
        val handle = try {
            Core.start(File(filesDir, "takes").path, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        } catch (e: IOException) {
            Log.e(TAG, "take not created", e)
            fail()
            return START_NOT_STICKY
        }
        val take = File(Core.path(handle))
        current = take
        running = true
        thread = Thread({ record(handle) }, "recording").apply { start() }
        Log.i(TAG, "recording started: ${take.name}")
        onChange?.invoke()
        // Not restarted by Android if killed: the microphone may only start while the app is in front.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        thread?.join()
        wakeLock?.release()
        current = null
        Log.i(TAG, "recording stopped")
        onChange?.invoke()
        super.onDestroy()
    }

    private fun record(handle: Long) {
        var failed = false
        // The raw sound when the device declares it; otherwise the speech source, which Android's
        // compatibility rules keep free of noise reduction and gain control by default.
        val raw = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
        Log.i(TAG, "microphone source: ${if (raw) "UNPROCESSED" else "VOICE_RECOGNITION"}")
        try {
            val recorder = AudioRecord(
                if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4,
            )
            try {
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    // Each read goes straight to the file: if the app dies, all sound read so far is on the phone.
                    recorder.startRecording()
                    val buffer = ByteArray(SAMPLE_RATE * 2 / 10) // 0.1 s of 16-bit samples
                    while (running) {
                        val n = recorder.read(buffer, 0, buffer.size)
                        if (n < 0) {
                            Log.e(TAG, "microphone read failed: $n")
                            failed = true
                            break
                        }
                        Core.append(handle, buffer, n)
                    }
                    recorder.stop()
                } else {
                    failed = true
                }
            } finally {
                recorder.release()
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "microphone refused", e)
            failed = true
        } catch (e: IOException) {
            Log.e(TAG, "take not written", e)
            failed = true
        }
        try {
            Core.finish(handle)
        } catch (e: IOException) {
            Log.e(TAG, "take not closed", e)
            failed = true
        }
        if (failed) fail()
    }

    private fun fail() {
        main.post {
            Toast.makeText(this, R.string.mic_failed, Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }
}
