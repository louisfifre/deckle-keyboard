package local.apps.dictation

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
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
import java.util.concurrent.ConcurrentHashMap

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
        // The dictation's channel is seen at a glance but never rings: in the section that shows
        // a notification whole, with no sound and no vibration. ("recording", its first form,
        // was low and folded away with the silent ones.)
        private const val CHANNEL = "dictation"
        private const val READY_CHANNEL = "ready"
        private const val READY = 2
        // The notification shows the end of the text: what fits on a few lines.
        private const val LAST_WORDS = 160
        // What Android holds for the app between two reads: at least one second up to 96 kHz.
        // getMinBufferSize cannot tell, as it needs a rate and the rate is the microphone's.
        private const val BUFFER_BYTES = 192_000
        // The encoder on the processor: the big cores of a phone, not the small ones.
        private const val THREADS = 4
        private const val NO_VOICE_MS = 5_000L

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

        /** What the transcription has to tell the user, for the screen; null when it has nothing. */
        @Volatile
        var notice: String? = null
            private set

        @Volatile
        var micTaken = false
            private set

        @Volatile
        var noVoice = false
            private set

        /** The voice level the microphone hears now, from 0 to 1; 0 when nothing records. */
        @Volatile
        var level = 0f
            private set

        /**
         * When the work the user waits on began (loading the model, making the text of an
         * utterance), on the clock of [SystemClock.elapsedRealtime]; 0 when none runs.
         */
        @Volatile
        var workingSince = 0L
            private set

        /** "npu" or "processor" once the model has loaded in this run of the app; null before. */
        @Volatile
        var engine: String? = null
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
    /** The end of the text of the dictation being recorded, for the notification. */
    @Volatile
    private var lastWords = ""
    private val recorded = ConcurrentHashMap.newKeySet<File>()
    @Volatile
    private var madeText = false
    @Volatile
    private var recovered = false
    /** Whether the text was put on the clipboard, and whether Android refused it. */
    @Volatile
    private var copied = false
    @Volatile
    private var copyRefused = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_TRANSCRIBE -> {
                startForeground(1, notification(recording = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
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
        startForeground(1, notification(recording = true), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        keepAwake()
        lastWords = ""
        getSystemService(NotificationManager::class.java).cancel(READY)
        val dir = dictations(this)
        // The frame empties at the tap, before the first words: only whole texts leave.
        if (Settings.clearOnStart.on(this)) Core.clear(dir.path)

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
        recorded += file
        running = true
        recorder = Thread({ record(sound, handle) }, "recording").apply { start() }
        Log.i(TAG, "recording started: ${file.name} at ${sound.rate} Hz")
        startTranscribing()
        onChange?.invoke()
        DictationTile.refresh(this)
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
        getSystemService(NotificationManager::class.java).notify(1, notification(recording = false))
        onChange?.invoke()
        DictationTile.refresh(this)
        if (transcriber == null) end()
    }

    override fun onDestroy() {
        running = false
        recorder?.join()
        wakeLock?.release()
        current = null
        onChange?.invoke()
        DictationTile.refresh(this)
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
        val audio = getSystemService(AudioManager::class.java)
        val taken = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val silenced = configs.any { it.clientAudioSessionId == record.audioSessionId && it.isClientSilenced }
                if (silenced != micTaken) {
                    micTaken = silenced
                    Log.i(TAG, "microphone taken: $silenced")
                    refresh()
                }
            }
        }
        return object : Sound {
            override val rate = record.sampleRate
            override fun start() {
                audio.registerAudioRecordingCallback(taken, main)
                record.startRecording()
            }
            override fun read(buffer: ByteArray) = record.read(buffer, 0, buffer.size)
            override fun release() {
                audio.unregisterAudioRecordingCallback(taken)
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
            val started = SystemClock.elapsedRealtime()
            var heard = false
            val buffer = ByteArray(sound.rate * 2 / 10) // 0.1 s of 16-bit samples
            while (running) {
                val n = sound.read(buffer)
                if (n < 0) {
                    Log.e(TAG, "microphone read failed: $n")
                    failed = true
                    break
                }
                Core.append(handle, buffer, n)
                level = Core.level(handle)
                if (!heard) {
                    heard = Core.heardVoice(handle)
                    val quiet = !heard && SystemClock.elapsedRealtime() - started >= NO_VOICE_MS
                    if (quiet != noVoice) {
                        noVoice = quiet
                        refresh()
                    }
                }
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
        micTaken = false
        noVoice = false
        level = 0f
        // Only now is the file whole: the transcription may end its text.
        current = null
        if (failed) fail()
    }

    private fun fail() {
        main.post {
            Toast.makeText(this, R.string.mic_failed, Toast.LENGTH_LONG).show()
            running = false
            if (transcriber == null) end()
        }
    }

    private fun refresh() {
        main.post {
            if (running) getSystemService(NotificationManager::class.java).notify(1, notification(recording = true))
            onChange?.invoke()
        }
    }

    private fun end() {
        tell()
        stopSelf()
    }

    // ── The text ────────────────────────────────────────────────────────────────────────────

    /** Starts the thread that makes the texts, unless it runs. Main thread only. */
    private fun startTranscribing() {
        if (transcriber != null) return
        transcribing = true
        transcriber = Thread({
            val ended = try {
                transcribe()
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
                    if (!running) end()
                }
            }
        }, "transcription").apply { start() }
    }

    /**
     * Makes the text of every dictation whose text is not whole, oldest first, the one being
     * recorded last, until none is left and nothing records. The model stays loaded meanwhile.
     */
    private fun transcribe(): Boolean {
        val dir = dictations(this).path
        val modelDir = model(this)
        if (!ModelDownload.ready(this)) {
            Log.i(TAG, "transcription waits for its model")
            note(getString(R.string.model_missing_note))
            return false
        }
        note(getString(R.string.model_loading))
        // Qualcomm's runtime finds the AI chip's own libraries in the folders this names.
        val libraries = applicationInfo.nativeLibraryDir
        Os.setenv("ADSP_LIBRARY_PATH", "$libraries;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
        val loadStarted = SystemClock.elapsedRealtime()
        workingSince = loadStarted
        val model = try {
            // The AI chip is not asked for: on a OnePlus 12 it loads the encoder, then every
            // utterance comes out without text (seen on 9 December 2026, the same sound gives its
            // text on the processor). It comes back once its output is checked against the processor's.
            Core.loadModel("$libraries/libonnxruntime.so", modelDir.path, false, File(noBackupFilesDir, "npu").path, THREADS)
        } finally {
            workingSince = 0
        }
        try {
            val engine = Core.engine(model)
            RecordingService.engine = engine
            val refusal = Core.npuRefusal(model)
            Log.i(TAG, "model loaded in ${SystemClock.elapsedRealtime() - loadStarted} ms on $engine${if (refusal.isEmpty()) "" else ", AI chip refused: $refusal"}")
            // Which engine answered and how fast are in the log, for who builds the app, not on the screen.
            note(null)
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
        return true
    }

    /** Copies a dictation's sound and journal to "kept" in the app's folder of the shared storage. */
    private fun keep(sound: File) {
        val kept = File(getExternalFilesDir(null), "kept")
        try {
            kept.mkdirs()
            for (file in listOf(sound, File(sound.path.removeSuffix(".wav") + ".txt"))) file.copyTo(File(kept, file.name), overwrite = true)
        } catch (e: IOException) {
            Log.e(TAG, "sound not kept: ${sound.name}", e)
        }
    }

    /** Makes the text of one dictation, step by step, until it is whole or the app stops. */
    private fun transcribeOne(sound: File, model: Long) {
        val handle = Core.openTranscriber(sound.path)
        // A dictation taken up after the app died may hold text from before: it counts as said.
        var said = sound !in recorded
        try {
            while (true) {
                val ended = current != sound
                // A step is long only when it ends an utterance and makes its text.
                workingSince = SystemClock.elapsedRealtime()
                val added = try {
                    Core.step(handle, model, ended)
                } finally {
                    workingSince = 0
                }
                if (added.isNotEmpty()) {
                    Log.i(TAG, "text: ${added.length} characters, ${"%.1f".format(Core.speed(model))} times real time")
                    said = true
                    if (sound in recorded) madeText = true else recovered = true
                    if (!ended) {
                        lastWords = "$lastWords ${added.replace("\n\n", " ")}".trim().takeLast(LAST_WORDS * 2)
                        main.post { if (running) getSystemService(NotificationManager::class.java).notify(1, notification(recording = true)) }
                    }
                    main.post { onChange?.invoke() }
                }
                if (Core.isWhole(handle)) {
                    Log.i(TAG, "text whole: ${sound.name}")
                    if (Settings.keepSound.on(this)) keep(sound)
                    if (said && Settings.copyOnStop.on(this)) copy()
                    main.post { onChange?.invoke() }
                    return
                }
                if (added.isEmpty() && !ended) SystemClock.sleep(300)
            }
        } finally {
            Core.freeTranscriber(handle)
        }
    }

    /**
     * Puts the frame's text on the clipboard, as Deckle does at every stop, then lets go of the
     * sounds whose text is whole. The text is read at once, before a new start can clear it.
     * Android lets an app write the clipboard from the background; should it refuse, the sound
     * stays and the ready notification says to copy from the app.
     */
    private fun copy() {
        val dir = dictations(this).path
        val text = Core.text(dir)
        if (text.isEmpty()) return
        try {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
            Core.giveBack(dir)
            copied = true
            Log.i(TAG, "text copied: ${text.length} characters")
        } catch (e: RuntimeException) {
            Log.e(TAG, "text not copied", e)
            copyRefused = true
        }
    }

    private fun note(text: String?) {
        notice = text
        main.post { onChange?.invoke() }
    }

    /**
     * The dictation's notification. While it records: the end of its text, the newest words
     * always in view, and the stop button; on a locked screen, Android shows the words only when
     * its own setting shows the content of notifications, and otherwise only that it records.
     * Once it has stopped: that the text is being finished.
     */
    private fun notification(recording: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel("recording")
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val title = getString(if (recording) R.string.notification_title else R.string.notification_title_transcribing)
        val notice = if (!recording) null else if (micTaken) getString(R.string.mic_taken) else if (noVoice) getString(R.string.no_voice) else null
        val plain = notice ?: getString(if (recording) R.string.notification_text else R.string.notification_transcribing)
        val words = lastWords
        // The words fill the lines from the end: the oldest leave on the left, cut at a word.
        val shown = if (words.length <= LAST_WORDS) words else "… " + words.takeLast(LAST_WORDS).substringAfter(' ')
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(if (recording && notice == null && shown.isNotEmpty()) shown else plain)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(title)
                    .setContentText(plain)
                    .build()
            )
        if (recording && shown.isNotEmpty()) builder.setStyle(Notification.BigTextStyle().bigText(if (notice == null) shown else "$notice\n$shown"))
        if (recording) builder.addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
        return builder.build()
    }

    /**
     * The work has ended: a quiet notification says whether the text is ready, what came back
     * from a dictation that was stopped, and whether a part is still missing; nothing when
     * nothing was said.
     */
    private fun tell() {
        val missing = Core.untranscribed(dictations(this).path, null).isNotEmpty()
        val made = madeText || recovered
        if (!made && !missing) return
        val title = getString(when {
            !made -> R.string.not_ready_title
            missing -> R.string.ready_part_title
            copied && !copyRefused -> R.string.copied_title
            else -> R.string.ready_title
        })
        val text = listOfNotNull(
            if (recovered) getString(R.string.ready_recovered) else null,
            when {
                !made -> getString(R.string.not_ready_text)
                missing -> getString(R.string.ready_part_text)
                copyRefused -> getString(R.string.copy_refused)
                !copied -> getString(R.string.ready_text)
                else -> null
            },
        ).joinToString(" ")
        madeText = false; recovered = false; copied = false; copyRefused = false
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(READY_CHANNEL, getString(R.string.ready_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            READY,
            Notification.Builder(this, READY_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(title)
                .apply { if (text.isNotEmpty()) setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)) }
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}
