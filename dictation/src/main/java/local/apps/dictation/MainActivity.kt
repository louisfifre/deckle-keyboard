package local.apps.dictation

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** One button to start and stop, the state, and the list of takes: a touch plays one back. */
class MainActivity : Activity() {

    private lateinit var dir: File
    private lateinit var button: Button
    private lateinit var state: TextView
    private lateinit var list: ListView
    private var shown: List<File> = emptyList()
    private var player: MediaPlayer? = null
    private var playing: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dir = File(filesDir, "takes")

        button = Button(this).apply { setOnClickListener { toggle() } }
        state = TextView(this).apply { setPadding(0, 24, 0, 24) }
        list = ListView(this).apply {
            setOnItemClickListener { _, _, position, _ -> play(shown.getOrNull(position)) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Keeps the views clear of the status bar and the gesture bar.
            fitsSystemWindows = true
            addView(button)
            addView(state)
            addView(list)
        })
    }

    override fun onResume() {
        super.onResume()
        RecordingService.onChange = ::refresh
        refresh()
    }

    override fun onPause() {
        RecordingService.onChange = null
        super.onPause()
    }

    override fun onStop() {
        stopPlaying()
        super.onStop()
    }

    private fun toggle() {
        if (RecordingService.current != null) {
            startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, RecordingService::class.java))
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, RecordingService::class.java))
        } else {
            state.setText(R.string.mic_refused)
        }
    }

    private fun refresh() {
        val recording = RecordingService.current
        // A take the app stopped writing without closing it (the app was killed) is closed here.
        Core.repair(dir.path, recording?.path)
        button.setText(if (recording != null) R.string.stop else R.string.start)
        state.setText(if (recording != null) R.string.state_recording else R.string.state_idle)

        val found = Core.takes(dir)
        shown = found.map { it.file }
        val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        val lines = found.map { take ->
            val s = take.seconds
            val length = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
            getString(R.string.take_line, take.start.format(format), length)
        }.ifEmpty { listOf(getString(R.string.no_takes)) }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, lines)
    }

    /** Plays a take; a touch on the take that plays stops it. */
    private fun play(take: File?) {
        val same = take == playing
        stopPlaying()
        // The take being written has no length in its header yet: it plays once it is closed.
        if (take == null || same || take == RecordingService.current) return
        player = MediaPlayer().apply {
            setDataSource(take.path)
            setOnCompletionListener { stopPlaying() }
            prepare()
            start()
        }
        playing = take
    }

    private fun stopPlaying() {
        player?.release()
        player = null
        playing = null
    }
}
