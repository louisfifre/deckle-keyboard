package local.apps.dictation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** One button to start and stop, the state, and the list of takes: a touch plays one back. */
class MainActivity : ComponentActivity() {

    private val dir by lazy { File(filesDir, "takes") }
    // Bumped on each resume and each recording start or stop: the screen reloads when it changes.
    private var version by mutableIntStateOf(0)
    private var player: MediaPlayer? = null
    private var playing: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            MaterialExpressiveTheme(
                colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            ) { Screen() }
        }
    }

    @Composable
    private fun Screen() {
        var refused by remember { mutableStateOf(false) }
        val service = Intent(this, RecordingService::class.java)
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refused = it[Manifest.permission.RECORD_AUDIO] != true
            if (!refused) startForegroundService(service)
        }
        // Reading version makes the screen reload when it changes.
        val recording = RecordingService.current.also { version }
        // A take the app stopped writing without closing it (the app was killed) is closed here.
        val takes = remember(version) { Core.repair(dir.path, recording?.path); Core.takes(dir) }
        val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

        Scaffold { padding ->
            Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                Button(
                    onClick = {
                        refused = false
                        if (recording != null) {
                            startService(Intent(service).setAction(RecordingService.ACTION_STOP))
                        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            startForegroundService(service)
                        } else {
                            permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (recording != null) R.string.stop else R.string.start)) }
                Text(
                    stringResource(if (refused) R.string.mic_refused else if (recording != null) R.string.state_recording else R.string.state_idle),
                    Modifier.padding(vertical = 12.dp),
                )
                if (takes.isEmpty()) Text(stringResource(R.string.no_takes))
                LazyColumn {
                    items(takes) { take ->
                        val s = take.seconds
                        val length = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
                        ListItem(Modifier.clickable { play(take.file) }) {
                            Text(stringResource(R.string.take_line, take.start.format(format), length))
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        RecordingService.onChange = { version++ }
        version++
    }

    override fun onPause() {
        RecordingService.onChange = null
        super.onPause()
    }

    override fun onStop() {
        stopPlaying()
        super.onStop()
    }

    /** Plays a take; a touch on the take that plays stops it. */
    private fun play(take: File) {
        val same = take == playing
        stopPlaying()
        // The take being written has no length in its header yet: it plays once it is closed.
        if (same || take == RecordingService.current) return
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
