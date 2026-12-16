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
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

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
        /** Suspends the listening of the dictation, which stays one recording. */
        const val ACTION_SUSPEND = "local.apps.dictation.SUSPEND"
        /** Starts a dictation from the keyboard: should Android refuse it, the tile's way is taken. */
        const val ACTION_START_FROM_KEYBOARD = "local.apps.dictation.START_FROM_KEYBOARD"
        /** Takes up the listening of a suspended dictation. */
        const val ACTION_RESUME = "local.apps.dictation.RESUME"
        /** Starts the service only to make the texts still missing, without recording. */
        const val ACTION_TRANSCRIBE = "local.apps.dictation.TRANSCRIBE"
        const val TAG = "Dictation"
        // The dictation's channel is seen at a glance but never rings: in the section that shows
        // a notification whole, with no sound and no vibration. ("recording", its first form,
        // was low and folded away with the silent ones.)
        private const val CHANNEL = "dictation"
        // The notification shows the end of the text: what fits on a few lines.
        private const val LAST_WORDS = 160
        // How long the notification says that the text is copied, when it says nothing else.
        private const val COPIED_TOLD_MS = 3_000L
        // What Android holds for the app between two reads: at least one second up to 96 kHz.
        // getMinBufferSize cannot tell, as it needs a rate and the rate is the microphone's.
        private const val BUFFER_BYTES = 192_000
        // The encoder on the processor: the big cores of a phone, not the small ones.
        private const val THREADS = 4
        private const val NO_VOICE_MS = 5_000L
        // Written into the sound at a suspension: longer than the longest paragraph pause (8 s), so
        // that the words after it always open a paragraph and never join the words before it.
        private const val SUSPENSION_SILENCE_MS = 9_000

        fun dictations(context: Context) = File(context.filesDir, "dictations")
        fun model(context: Context) = File(context.getExternalFilesDir(null), "model")

        /**
         * The file of the dictation being recorded, suspended or not, or null when nothing
         * records: the file is whole only once it is null.
         */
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
         * When the making of an utterance's text began, on the clock of
         * [SystemClock.elapsedRealtime]; 0 when none is made. Loading the model is not told
         * here: no words are on their way then, and the notice says it.
         */
        @Volatile
        var workingSince = 0L
            private set

        /** Whether words were heard in the dictation being recorded that have no text yet. */
        @Volatile
        var holdsVoice = false
            private set

        /** "npu" or "processor" once the model has loaded in this run of the app; null before. */
        @Volatile
        var engine: String? = null
            private set

        /** Where the dictation stands, the one state every surface reads: app, notification, tile, keyboard. */
        @Volatile
        var state = State.IDLE
            private set

        /** The end of the text of the dictation being recorded, newest words last; empty when none. */
        @Volatile
        var lastWords = ""
            private set

        private val watchers = CopyOnWriteArraySet<() -> Unit>()

        /**
         * Calls [watcher] on the main thread each time the state changes, text is added or a
         * notice changes, until [unwatch]. Any number of surfaces watch at once.
         */
        fun watch(watcher: () -> Unit) { watchers += watcher }

        fun unwatch(watcher: () -> Unit) { watchers -= watcher }
    }

    enum class State {
        /** No dictation: nothing records and no text is being finished. */
        IDLE,
        /** The microphone is open and what is said goes into the dictation. */
        LISTENING,
        /** The dictation is suspended: the microphone is given back, the recording stays open. */
        SUSPENDED,
        /** The listening has stopped; the text of what was said is being finished. */
        FINISHING,
    }

    @Volatile
    private var running = false
    /** Whether the listening is suspended; guarded by [suspension] for the recording thread's wait. */
    @Volatile
    private var suspended = false
    private val suspension = Object()
    private var recorder: Thread? = null
    private var transcriber: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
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
    /** Whether the end of this run of the service was told. */
    private var endTold = false

    private var startedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        EventLog.info("service", "created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EventLog.info("service", "start command: ${intent?.action ?: "start"}")
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            ACTION_SUSPEND -> suspendListening(true)
            ACTION_RESUME -> suspendListening(false)
            ACTION_TRANSCRIBE -> {
                endTold = false
                foreground(recording = false)
                keepAwake()
                startTranscribing()
                setState()
            }
            ACTION_START_FROM_KEYBOARD -> startRecording(fromKeyboard = true)
            else -> startRecording()
        }
        // Not restarted by Android if killed: the microphone may only start while the app is in
        // front, and what was not transcribed is taken up at the next start of the app.
        return START_NOT_STICKY
    }

    private fun startRecording(fromKeyboard: Boolean = false) {
        if (running) return
        endTold = false
        try {
            foreground(recording = true)
        } catch (e: RuntimeException) {
            // Android lets the microphone start only from what the user sees; a keyboard it does
            // not count as such goes the tile's way, which it does.
            if (fromKeyboard) DictationKeyboard.startThroughActivity(this)
            if (transcriber == null) stopSelf()
            return
        }
        keepAwake()
        startedAt = SystemClock.elapsedRealtime()
        lastWords = ""
        val dir = dictations(this)
        // The frame empties at the tap, before the first words: only whole texts leave.
        if (Settings.clearOnStart.on(this)) Core.clear(dir.path)

        val sound = microphone() ?: run { fail(); return }
        val now = LocalDateTime.now()
        val handle = try {
            Core.start(dir.path, now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second, sound.rate)
        } catch (e: IOException) {
            EventLog.error("service", "file not created", e)
            sound.release()
            fail()
            return
        }
        val file = File(Core.path(handle))
        current = file
        recorded += file
        running = true
        suspended = false
        recorder = Thread({ record(sound, handle) }, "recording").apply { start() }
        EventLog.info("service", "dictation started from ${if (fromKeyboard) "keyboard" else "app or tile"}: ${file.name} at ${sound.rate} Hz")
        startTranscribing()
        setState()
    }

    /**
     * Suspends the listening, or takes it up again: the microphone is given back to Android
     * meanwhile, and the dictation stays one recording. Main thread only.
     */
    private fun suspendListening(suspend: Boolean) {
        if (!running || suspended == suspend) return
        synchronized(suspension) {
            suspended = suspend
            suspension.notifyAll()
        }
        EventLog.info("service", if (suspend) "listening suspended" else "listening resumed")
        setState()
    }

    /** Reads the state again from what runs, and tells every surface. Main thread only. */
    private fun setState() {
        state = when {
            running && suspended -> State.SUSPENDED
            running -> State.LISTENING
            transcriber != null -> State.FINISHING
            else -> State.IDLE
        }
        if (running) post(recording = true)
        changed()
    }

    private fun foreground(recording: Boolean) {
        try {
            startForeground(1, notification(recording), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: RuntimeException) {
            EventLog.warn("service", "foreground refused, ${kind(recording)}", e)
            throw e
        }
        EventLog.info("service", "foreground started, ${kind(recording)}, notifications enabled ${notificationsEnabled()}")
    }

    private fun post(recording: Boolean) {
        getSystemService(NotificationManager::class.java).notify(1, notification(recording))
        EventLog.info("notification", "${kind(recording)} posted, notifications enabled ${notificationsEnabled()}")
    }

    private fun kind(recording: Boolean) = if (!recording) "transcribing" else if (suspended) "suspended" else "recording"

    private fun notificationsEnabled() = getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /** Stops the microphone; the service stays until the text of what was said is made. */
    private fun stopRecording() {
        if (!running) {
            if (!transcribing) stopSelf()
            return
        }
        synchronized(suspension) {
            running = false
            suspension.notifyAll()
        }
        recorder?.join()
        recorder = null
        suspended = false
        EventLog.info("service", "dictation stopped after ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s")
        post(recording = false)
        setState()
        if (transcriber == null) end()
    }

    override fun onDestroy() {
        synchronized(suspension) {
            running = false
            suspension.notifyAll()
        }
        recorder?.join()
        wakeLock?.let {
            it.release()
            EventLog.info("service", "wake lock released")
        }
        current = null
        lastWords = ""
        state = State.IDLE
        changed()
        EventLog.info("service", "destroyed")
        super.onDestroy()
    }

    /** Tells every surface that something changed. Any thread. */
    private fun changed() {
        main.post {
            watchers.forEach { it() }
            DictationTile.refresh(this)
        }
    }

    /** Keeps the processor awake while the screen is off, so that no sound is missed and the text goes on. */
    private fun keepAwake() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:recording")
            .apply { acquire() }
        EventLog.info("service", "wake lock acquired")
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
            EventLog.info("mic", "microphone source: ${test.name}")
            return TestSound(test)
        }
        val raw = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
        EventLog.info("mic", "microphone source: ${if (raw) "UNPROCESSED" else "VOICE_RECOGNITION"}")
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
            EventLog.error("mic", "microphone not opened", e)
            return null
        }
        EventLog.info(
            "mic",
            "AudioRecord ${EventLog.constant(AudioRecord::class.java, "STATE_", record.state)}, rate asked none, given ${record.sampleRate} Hz, buffer ${record.bufferSizeInFrames} frames",
        )
        val audio = getSystemService(AudioManager::class.java)
        val taken = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val silenced = configs.any { it.clientAudioSessionId == record.audioSessionId && it.isClientSilenced }
                if (silenced != micTaken) {
                    micTaken = silenced
                    EventLog.info("mic", "microphone taken: $silenced")
                    refresh()
                }
            }
        }
        return object : Sound {
            override val rate = record.sampleRate
            override fun start() {
                audio.registerAudioRecordingCallback(taken, main)
                record.startRecording()
                EventLog.info("mic", "microphone opened: ${EventLog.constant(AudioRecord::class.java, "RECORDSTATE_", record.recordingState)}")
            }
            override fun read(buffer: ByteArray) = record.read(buffer, 0, buffer.size)
            override fun release() {
                audio.unregisterAudioRecordingCallback(taken)
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                record.release()
                EventLog.info("mic", "microphone released")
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

    /**
     * Writes the sound of one dictation until it stops. At each suspension the microphone is
     * released and a stretch of silence is written; at the resumption it is opened again, which
     * Android allows the running foreground service even with the screen locked.
     */
    private fun record(first: Sound, handle: Long) {
        var failed = false
        var sound: Sound? = first
        val rate = first.rate
        try {
            while (running) {
                val open = sound ?: break
                failed = !listen(open, handle)
                open.release()
                sound = null
                if (failed || !running) break
                // Suspended: the words said before are ended, and nothing more is heard.
                val silence = ByteArray(rate * 2 * SUSPENSION_SILENCE_MS / 1000)
                Core.append(handle, silence, silence.size)
                micTaken = false
                noVoice = false
                level = 0f
                refresh()
                synchronized(suspension) {
                    while (running && suspended) suspension.wait()
                }
                if (!running) break
                sound = microphone()
                if (sound == null) {
                    failed = true
                    break
                }
                if (sound.rate != rate) {
                    // The file holds one rate: a microphone that comes back at another cannot write into it.
                    EventLog.error("mic", "microphone came back at ${sound.rate} Hz instead of $rate Hz")
                    failed = true
                    break
                }
            }
        } catch (e: IOException) {
            EventLog.error("service", "sound not written", e)
            failed = true
        } finally {
            sound?.release()
        }
        try {
            Core.finish(handle)
        } catch (e: IOException) {
            EventLog.error("service", "file not closed", e)
            failed = true
        }
        micTaken = false
        noVoice = false
        level = 0f
        // Only now is the file whole: the transcription may end its text.
        current = null
        if (failed) fail()
    }

    /**
     * Writes what [sound] gives until the dictation stops or is suspended. Returns false when the
     * microphone fails. Each read goes straight to the file: if the app dies, all sound read so
     * far is on the phone.
     */
    private fun listen(sound: Sound, handle: Long): Boolean {
        sound.start()
        val started = SystemClock.elapsedRealtime()
        var heard = Core.heardVoice(handle)
        val buffer = ByteArray(sound.rate * 2 / 10) // 0.1 s of 16-bit samples
        while (running && !suspended) {
            val n = sound.read(buffer)
            if (n < 0) {
                EventLog.error("mic", "microphone read failed: $n")
                return false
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
        return true
    }

    private fun fail() {
        EventLog.error("service", "dictation failed after ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s, toast shown")
        main.post {
            Toast.makeText(this, R.string.mic_failed, Toast.LENGTH_LONG).show()
            running = false
            suspended = false
            setState()
            if (transcriber == null) end()
        }
    }

    private fun refresh() {
        main.post {
            if (running) post(recording = true)
            changed()
        }
    }

    /**
     * The work has ended: the dictation's own notification becomes what it has to say at the
     * end, under the same number and on the same quiet channel, so that nothing rings and no
     * second notification appears; it goes when it has nothing to say.
     */
    private fun end() {
        tellEnd()
        stopSelf()
    }

    /** The notification says how the work ended, once; a second call finds nothing new to say. Main thread only. */
    private fun tellEnd() {
        if (endTold) return
        endTold = true
        val ending = told()
        if (ending == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            EventLog.info("notification", "removed, nothing to tell")
        } else {
            // The end is put in the notification while it is still the service's own, then the
            // service lets it go: Android reposts the service's notification as it lets it go,
            // which would cover an end posted before.
            getSystemService(NotificationManager::class.java).notify(1, ending)
            stopForeground(STOP_FOREGROUND_DETACH)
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
            } catch (e: Throwable) {
                EventLog.error("transcription", "transcription stopped", e)
                note(getString(R.string.transcription_failed, e.message ?: e.javaClass.simpleName))
                false
            }
            main.post {
                transcriber = null
                // A dictation started while the thread was ending gets a new one. After a failure
                // (the model would not load), the next start of the app tries again: the sound is kept.
                if (running && ended) startTranscribing() else {
                    transcribing = false
                    setState()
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
            EventLog.info("model", "transcription waits for its model")
            note(getString(R.string.model_missing_note))
            return false
        }
        note(getString(R.string.model_loading))
        // Qualcomm's runtime finds the AI chip's own libraries in the folders this names.
        val libraries = applicationInfo.nativeLibraryDir
        Os.setenv("ADSP_LIBRARY_PATH", "$libraries;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
        val loadStarted = SystemClock.elapsedRealtime()
        // The AI chip is asked for: the core uses it only when its output agrees with the
        // processor's on a known sound, and falls back on the processor otherwise.
        EventLog.info("model", "load asked: npu true, threads $THREADS")
        val model = Core.loadModel("$libraries/libonnxruntime.so", modelDir.path, true, File(noBackupFilesDir, "npu").path, THREADS)
        try {
            val engine = Core.engine(model)
            RecordingService.engine = engine
            val refusal = Core.npuRefusal(model)
            EventLog.info("model", "model loaded in ${SystemClock.elapsedRealtime() - loadStarted} ms on $engine${if (refusal.isEmpty()) "" else ", AI chip refused: $refusal"}")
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
                    if (!running) {
                        // Every text is made: the user is told now, not once the model is freed, which takes a while.
                        main.post { if (!running) tellEnd() }
                        break
                    }
                    SystemClock.sleep(300)
                    continue
                }
                try {
                    transcribeOne(next, model)
                } catch (e: IOException) {
                    EventLog.error("transcription", "no text for ${next.name}", e)
                    if (next == current) SystemClock.sleep(2000) else failed += next
                }
            }
        } finally {
            val freeing = SystemClock.elapsedRealtime()
            Core.freeModel(model)
            EventLog.info("model", "model freed in ${SystemClock.elapsedRealtime() - freeing} ms")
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
            EventLog.error("service", "sound not kept: ${sound.name}", e)
        }
    }

    /** Makes the text of one dictation, step by step, until it is whole or the app stops. */
    private fun transcribeOne(sound: File, model: Long) {
        val handle = Core.openTranscriber(sound.path, Settings.cut.value(this), Settings.paragraph.value(this))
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
                holdsVoice = !ended && Core.holdsVoice(handle)
                if (added.isNotEmpty()) {
                    EventLog.info("transcription", "text: ${added.length} characters, ${"%.1f".format(Core.speed(model))} times real time")
                    said = true
                    if (sound in recorded) madeText = true else recovered = true
                    if (!ended) {
                        lastWords = "$lastWords ${added.replace("\n\n", " ")}".trim().takeLast(LAST_WORDS * 2)
                        main.post { if (running) post(recording = true) }
                    }
                    changed()
                }
                if (Core.isWhole(handle)) {
                    EventLog.info("transcription", "text whole: ${sound.name}")
                    if (Settings.keepSound.on(this)) keep(sound)
                    if (said && Settings.copyOnStop.on(this)) copy()
                    changed()
                    return
                }
                if (added.isEmpty() && !ended) SystemClock.sleep(300)
            }
        } finally {
            holdsVoice = false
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
            EventLog.info("clipboard", "text copied: ${text.length} characters")
        } catch (e: RuntimeException) {
            EventLog.error("clipboard", "text not copied: ${text.length} characters", e)
            copyRefused = true
        }
    }

    private fun note(text: String?) {
        notice = text
        changed()
    }

    /**
     * The dictation's notification. While it records: the end of its text, the newest words
     * always in view, the button that suspends or resumes, and the stop button, with no
     * duration; on a locked screen, Android shows the words only when
     * its own setting shows the content of notifications, and otherwise only that it records.
     * Once it has stopped: that the text is being finished.
     */
    private fun notification(recording: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        // Earlier channels: "recording", its first form, and "ready", where the end was once told apart.
        manager.deleteNotificationChannel("recording")
        manager.deleteNotificationChannel("ready")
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
        val title = getString(if (!recording) R.string.notification_title_transcribing else if (suspended) R.string.notification_title_suspended else R.string.notification_title)
        val notice = if (!recording || suspended) null else if (micTaken) getString(R.string.mic_taken) else if (noVoice) getString(R.string.no_voice) else null
        val plain = notice ?: getString(if (!recording) R.string.notification_transcribing else if (suspended) R.string.notification_suspended else R.string.notification_text)
        val words = lastWords
        // The words fill the lines from the end: the oldest leave on the left, cut at a word.
        val shown = if (words.length <= LAST_WORDS) words else "… " + words.takeLast(LAST_WORDS).substringAfter(' ')
        // The buttons say nothing of what was said: the version shown on a screen locked by a
        // code carries them too, so that the dictation is resumed or stopped without unlocking.
        val actions = if (!recording) emptyList() else listOf(
            Notification.Action.Builder(
                null, getString(if (suspended) R.string.resume else R.string.pause),
                PendingIntent.getService(
                    this, 2, Intent(this, RecordingService::class.java).setAction(if (suspended) ACTION_RESUME else ACTION_SUSPEND),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            ).build(),
            Notification.Action.Builder(null, getString(R.string.stop), stop).build(),
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(if (recording && notice == null && shown.isNotEmpty()) shown else plain)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Only the phone shows it: a watch is not made to ring for a dictation.
            .setLocalOnly(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(title)
                    .setContentText(plain)
                    .setActions(*actions.toTypedArray())
                    .build()
            )
        if (recording && shown.isNotEmpty()) builder.setStyle(Notification.BigTextStyle().bigText(if (notice == null) shown else "$notice\n$shown"))
        builder.setActions(*actions.toTypedArray())
        return builder.build()
    }

    /**
     * What the dictation's notification says once the work has ended: one line, whether the text
     * is copied or ready, what came back from a dictation that was stopped, and whether a part is
     * still missing; null when nothing was said. When it only says that the text is copied, it
     * goes by itself after a few seconds: it confirms, and asks for nothing.
     */
    private fun told(): Notification? {
        val missing = Core.untranscribed(dictations(this).path, null).isNotEmpty()
        val made = madeText || recovered
        if (!made && !missing) return null
        val (kind, titleId) = when {
            !made -> "not ready" to R.string.not_ready_title
            missing -> "ready except a part" to R.string.ready_part_title
            copied && !copyRefused -> "copied" to R.string.copied_title
            else -> "ready" to R.string.ready_title
        }
        val title = getString(titleId)
        EventLog.info("notification", "$kind posted, recovered $recovered, copy refused $copyRefused, notifications enabled ${notificationsEnabled()}")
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
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .apply { if (text.isNotEmpty()) setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)) else setTimeoutAfter(COPIED_TOLD_MS) }
            .setContentIntent(open)
            .setAutoCancel(true)
            // It stays an ongoing notification, as while the dictation ran. An app that passes
            // notifications to a watch (Garmin Connect on the maintainer's phone) leaves ongoing
            // ones alone and passes every other one, local or not: without this the watch rang
            // at each end. Android still lets the user swipe it away.
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setShowWhen(false)
            .build()
    }
}
