package local.apps.dictation

import android.annotation.SuppressLint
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
 * Records the sound of one dictation in a foreground service of type microphone: Android keeps
 * it running with the screen locked, as long as it was started while the app was in front of
 * the user. The sound goes to a file as it comes, and the file stays until a text exists.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_STOP = "local.apps.dictation.STOP"
        const val TAG = "Dictation"
        private const val CHANNEL = "recording"
        // What Android holds for the app between two reads: at least one second up to 96 kHz.
        // getMinBufferSize cannot tell, as it needs a rate and the rate is the microphone's.
        private const val BUFFER_BYTES = 192_000

        /** The file of the dictation being recorded, or null when nothing records. */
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

        val recorder = microphone() ?: run { fail(); return START_NOT_STICKY }
        val rate = recorder.sampleRate
        val now = LocalDateTime.now()
        val handle = try {
            Core.start(File(filesDir, "dictations").path, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second, rate)
        } catch (e: IOException) {
            Log.e(TAG, "file not created", e)
            recorder.release()
            fail()
            return START_NOT_STICKY
        }
        val file = File(Core.path(handle))
        current = file
        running = true
        thread = Thread({ record(recorder, handle) }, "recording").apply { start() }
        Log.i(TAG, "recording started: ${file.name} at $rate Hz")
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

    /**
     * The microphone at its own rate: no rate is asked, so Android gives the one of the device
     * it selects for capture, and nothing is resampled. The raw sound when the device declares
     * it; otherwise the speech source, which Android's compatibility rules keep free of noise
     * reduction and gain control by default. Null when the microphone cannot be opened.
     */
    @SuppressLint("MissingPermission") // The screen starts the service only once the permission is granted.
    private fun microphone(): AudioRecord? {
        val raw = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
        Log.i(TAG, "microphone source: ${if (raw) "UNPROCESSED" else "VOICE_RECOGNITION"}")
        return try {
            AudioRecord.Builder()
                .setAudioSource(if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(BUFFER_BYTES)
                .build()
        } catch (e: Exception) {
            // SecurityException without the permission, UnsupportedOperationException without a microphone.
            Log.e(TAG, "microphone not opened", e)
            null
        }
    }

    private fun record(recorder: AudioRecord, handle: Long) {
        var failed = false
        try {
            // Each read goes straight to the file: if the app dies, all sound read so far is on the phone.
            recorder.startRecording()
            val buffer = ByteArray(recorder.sampleRate * 2 / 10) // 0.1 s of 16-bit samples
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
        } catch (e: IOException) {
            Log.e(TAG, "sound not written", e)
            failed = true
        } finally {
            recorder.release()
        }
        try {
            Core.finish(handle)
        } catch (e: IOException) {
            Log.e(TAG, "file not closed", e)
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
