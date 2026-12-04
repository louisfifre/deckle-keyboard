package local.apps.dictation

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.LocalDateTime

/**
 * Records the sound of one dictation in a foreground service of type microphone: Android keeps
 * it running with the screen locked, as long as it was started while the app was in front of
 * the user. The sound goes to a file as it comes. Beside the recording, a second thread makes
 * the text of every dictation whose text is not whole, utterance by utterance, from the sound on
 * disk; the service ends once the recording has stopped and every text is made.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_STOP = "local.apps.dictation.STOP"
        /** Starts the service only to make the texts still missing, without recording. */
        const val ACTION_TRANSCRIBE = "local.apps.dictation.TRANSCRIBE"
        const val TAG = "Dictation"
        private const val CHANNEL = "recording"
        // What Android holds for the app between two reads: at least one second up to 96 kHz.
        // getMinBufferSize cannot tell, as it needs a rate and the rate is the microphone's.
        private const val BUFFER_BYTES = 192_000
        // The encoder on the processor: the big cores of a phone, not the small ones.
        private const val THREADS = 4

        fun dictations(context: Context) = File(context.filesDir, "dictations")
        fun model(context: Context) = File(context.getExternalFilesDir(null), "model")

        /** The file of the dictation being recorded, or null when nothing records. */
        @Volatile
        var current: File? = null
            private set

        /** Whether a thread is making texts. */
        @Volatile
        var transcribing = false
            private set

        /** What the transcription says of itself, for the screen; null before it says anything. */
        @Volatile
        var transcriptionNote: String? = null
            private set

        /** Called on the main thread each time recording starts or stops, or text is added. */
        var onChange: (() -> Unit)? = null
    }

    @Volatile
    private var running = false
    private var recorder: Thread? = null
    private var transcriber: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_TRANSCRIBE -> {
                startForeground(1, notification(R.string.notification_transcribing), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                keepAwake()
                startTranscribing()
            }
            else -> startRecording()
        }
        // Not restarted by Android if killed: the microphone may only start while the app is in
        // front, and what was not transcribed is taken up at the next start of the app.
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (running) return
        startForeground(1, notification(R.string.notification_text), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        keepAwake()
        val dir = dictations(this)
        Core.clearGivenBack(dir.path)

        val sound = microphone() ?: run { fail(); return }
        val now = LocalDateTime.now()
        val handle = try {
            Core.start(dir.path, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second, sound.rate)
        } catch (e: IOException) {
            Log.e(TAG, "file not created", e)
            sound.release()
            fail()
            return
        }
        val file = File(Core.path(handle))
        current = file
        running = true
        recorder = Thread({ record(sound, handle) }, "recording").apply { start() }
        Log.i(TAG, "recording started: ${file.name} at ${sound.rate} Hz")
        startTranscribing()
        onChange?.invoke()
    }

    /** Stops the microphone; the service stays until the text of what was said is made. */
    private fun stopRecording() {
        if (!running) {
            if (!transcribing) stopSelf()
            return
        }
        running = false
        recorder?.join()
        recorder = null
        Log.i(TAG, "recording stopped")
        getSystemService(NotificationManager::class.java).notify(1, notification(R.string.notification_transcribing))
        onChange?.invoke()
        if (transcriber == null) stopSelf()
    }

    override fun onDestroy() {
        running = false
        recorder?.join()
        wakeLock?.release()
        current = null
        onChange?.invoke()
        super.onDestroy()
    }

    /** Keeps the processor awake while the screen is off, so that no sound is missed and the text goes on. */
    private fun keepAwake() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:recording")
            .apply { acquire() }
    }

    // ── The sound ───────────────────────────────────────────────────────────────────────────

    /** Where the sound comes from: the microphone, or for the emulator checks a file played at its own pace. */
    private interface Sound {
        val rate: Int
        fun start()
        /** Fills [buffer] with sound; returns the bytes read, or a negative code when it fails. */
        fun read(buffer: ByteArray): Int
        fun release()
    }

    /**
     * The microphone at its own rate: no rate is asked, so Android gives the one of the device
     * it selects for capture, and nothing is resampled. The raw sound when the device declares
     * it; otherwise the speech source, which Android's compatibility rules keep free of noise
     * reduction and gain control by default. Null when the microphone cannot be opened.
     *
     * A debuggable build that finds `test-microphone.wav` in its private folder plays that file
     * instead, at real-time pace: the emulator has no voice, and only adb can put the file there.
     */
    @SuppressLint("MissingPermission") // The screen starts the service only once the permission is granted.
    private fun microphone(): Sound? {
        val test = File(filesDir, "test-microphone.wav")
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 && test.exists()) {
            Log.i(TAG, "microphone source: ${test.name}")
            return TestSound(test)
        }
        val raw = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
        Log.i(TAG, "microphone source: ${if (raw) "UNPROCESSED" else "VOICE_RECOGNITION"}")
        val record = try {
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
            return null
        }
        return object : Sound {
            override val rate = record.sampleRate
            override fun start() = record.startRecording()
            override fun read(buffer: ByteArray) = record.read(buffer, 0, buffer.size)
            override fun release() {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                record.release()
            }
        }
    }

    /** A 16-bit mono WAV played as a microphone would give it: in real time, then silence. */
    private class TestSound(file: File) : Sound {
        private val input = RandomAccessFile(file, "r")
        override val rate: Int = input.run { seek(24); Integer.reverseBytes(readInt()) }
        private var started = 0L
        private var given = 0L
        init { input.seek(44) }
        override fun start() { started = SystemClock.elapsedRealtime() }
        override fun read(buffer: ByteArray): Int {
            val due = started + (given + buffer.size) * 1000 / (rate * 2L)
            SystemClock.sleep((due - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            val n = input.read(buffer).coerceAtLeast(0)
            buffer.fill(0, n, buffer.size)
            given += buffer.size
            return buffer.size
        }
        override fun release() = input.close()
    }

    private fun record(sound: Sound, handle: Long) {
        var failed = false
        try {
            // Each read goes straight to the file: if the app dies, all sound read so far is on the phone.
            sound.start()
            val buffer = ByteArray(sound.rate * 2 / 10) // 0.1 s of 16-bit samples
            while (running) {
                val n = sound.read(buffer)
                if (n < 0) {
                    Log.e(TAG, "microphone read failed: $n")
                    failed = true
                    break
                }
                Core.append(handle, buffer, n)
            }
        } catch (e: IOException) {
            Log.e(TAG, "sound not written", e)
            failed = true
        } finally {
            sound.release()
        }
        try {
            Core.finish(handle)
        } catch (e: IOException) {
            Log.e(TAG, "file not closed", e)
            failed = true
        }
        // Only now is the file whole: the transcription may end its text.
        current = null
        if (failed) fail()
    }

    private fun fail() {
        main.post {
            Toast.makeText(this, R.string.mic_failed, Toast.LENGTH_LONG).show()
            running = false
            if (transcriber == null) stopSelf()
        }
    }

    // ── The text ────────────────────────────────────────────────────────────────────────────

    /** Starts the thread that makes the texts, unless it runs. Main thread only. */
    private fun startTranscribing() {
        if (transcriber != null) return
        transcribing = true
        transcriber = Thread({
            val ended = try {
                transcribe()
                true
            } catch (e: Throwable) {
                Log.e(TAG, "transcription stopped", e)
                note(getString(R.string.transcription_failed, e.message ?: e.javaClass.simpleName))
                false
            }
            main.post {
                transcriber = null
                // A dictation started while the thread was ending gets a new one. After a failure
                // (the model would not load), the next start of the app tries again: the sound is kept.
                if (running && ended) startTranscribing() else {
                    transcribing = false
                    stopSelf()
                }
            }
        }, "transcription").apply { start() }
    }

    /**
     * Makes the text of every dictation whose text is not whole, oldest first, the one being
     * recorded last, until none is left and nothing records. The model stays loaded meanwhile.
     */
    private fun transcribe() {
        val dir = dictations(this).path
        val modelDir = model(this)
        if (!ModelDownload.ready(this)) {
            Log.i(TAG, "transcription waits for its model")
            note(getString(R.string.model_missing_note))
            return
        }
        note(getString(R.string.model_loading))
        // Qualcomm's runtime finds the AI chip's own libraries in the folders this names.
        val libraries = applicationInfo.nativeLibraryDir
        Os.setenv("ADSP_LIBRARY_PATH", "$libraries;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
        val loadStarted = SystemClock.elapsedRealtime()
        val model = Core.loadModel("$libraries/libonnxruntime.so", modelDir.path, true, File(noBackupFilesDir, "npu").path, THREADS)
        try {
            val engine = Core.engine(model)
            val refusal = Core.npuRefusal(model)
            Log.i(TAG, "model loaded in ${SystemClock.elapsedRealtime() - loadStarted} ms on $engine${if (refusal.isEmpty()) "" else ", AI chip refused: $refusal"}")
            noteEngine(model)
            // A dictation whose text cannot be made (its file is damaged) is left for this run,
            // its sound kept, so that it never holds back the others.
            val failed = HashSet<File>()
            while (true) {
                val recording = current
                val waiting = Core.untranscribed(dir, recording?.path).lines().filter { it.isNotEmpty() }.map(::File) - failed
                val next = waiting.firstOrNull() ?: recording
                if (next == null) {
                    if (!running) break
                    SystemClock.sleep(300)
                    continue
                }
                try {
                    transcribeOne(next, model)
                } catch (e: IOException) {
                    Log.e(TAG, "no text for ${next.name}", e)
                    if (next == current) SystemClock.sleep(2000) else failed += next
                }
            }
        } finally {
            Core.freeModel(model)
        }
    }

    /** Makes the text of one dictation, step by step, until it is whole or the app stops. */
    private fun transcribeOne(sound: File, model: Long) {
        val handle = Core.openTranscriber(sound.path)
        try {
            while (true) {
                val ended = current != sound
                val added = Core.step(handle, model, ended)
                if (added.isNotEmpty()) {
                    Log.i(TAG, "text: ${added.length} characters, ${"%.1f".format(Core.speed(model))} times real time")
                    noteEngine(model)
                    main.post { onChange?.invoke() }
                }
                if (Core.isWhole(handle)) {
                    Log.i(TAG, "text whole: ${sound.name}")
                    main.post { onChange?.invoke() }
                    return
                }
                if (added.isEmpty() && !ended) SystemClock.sleep(300)
            }
        } finally {
            Core.freeTranscriber(handle)
        }
    }

    private fun noteEngine(model: Long) {
        val speed = Core.speed(model)
        val where = getString(if (Core.engine(model) == "npu") R.string.engine_npu else R.string.engine_processor)
        val refusal = Core.npuRefusal(model)
        note(
            (if (speed > 0) getString(R.string.engine_speed, where, "%.0f".format(speed)) else where) +
                (if (refusal.isEmpty()) "" else "\n" + getString(R.string.npu_refused, refusal))
        )
    }

    private fun note(text: String) {
        transcriptionNote = text
        main.post { onChange?.invoke() }
    }

    private fun notification(text: Int): Notification {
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
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(if (running) R.string.notification_title else R.string.notification_title_transcribing))
            .setContentText(getString(text))
            .setContentIntent(open)
            .setOngoing(true)
        if (text == R.string.notification_text) builder.addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
        return builder.build()
    }
}
