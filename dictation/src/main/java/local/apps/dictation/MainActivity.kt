package local.apps.dictation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The frame of the dictations' text, with a button that copies it all in its corner, and under
 * it the round button that starts and stops a dictation. Nothing else is written on the screen:
 * when the app has something to tell, a symbol shows in the frame's other corner, and a touch
 * says it in words. While the speech model is missing, a button fetches it, and the download
 * shows its progress.
 */
class MainActivity : ComponentActivity() {

    // Bumped on each resume and each recording start or stop: the screen reloads when it changes.
    private var version by mutableIntStateOf(0)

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

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Screen() {
        var refused by remember { mutableStateOf(false) }
        val service = Intent(this, RecordingService::class.java)
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refused = it[Manifest.permission.RECORD_AUDIO] != true
            if (!refused) startForegroundService(service)
        }
        // Reading version makes the screen reload when it changes.
        val recording = RecordingService.current.also { version } != null
        val micTaken = RecordingService.micTaken.also { version }
        val noVoice = RecordingService.noVoice.also { version }
        val dir = RecordingService.dictations(this).path
        val text = Core.text(dir).also { version }
        // What the app has to tell, the most pressing first; null most of the time.
        val notice = if (refused) getString(R.string.mic_refused) else if (micTaken) getString(R.string.mic_taken)
            else if (noVoice) getString(R.string.no_voice) else RecordingService.notice.also { version }
        var noticeOpen by remember { mutableStateOf(false) }
        val modelReady = ModelDownload.ready(this).also { version }
        // The download is polled while the screen shows it: the download manager tells nothing by itself.
        var downloaded by remember { mutableStateOf<ModelDownload.Progress?>(null) }
        var perSecond by remember { mutableStateOf<Long?>(null) }
        var stillSeconds by remember { mutableStateOf(0) }
        LaunchedEffect(modelReady) {
            val seen = ArrayDeque<Long>()
            while (!modelReady) {
                val now = ModelDownload.progress(this@MainActivity)
                if (downloaded != null && now == null) version++ // the download ended: the model may be whole
                if (now == null) seen.clear() else {
                    stillSeconds = if (now.waiting == null && seen.isNotEmpty() && now.bytes == seen.last()) stillSeconds + 1 else 0
                    seen.addLast(now.bytes)
                    if (seen.size > 6) seen.removeFirst()
                }
                perSecond = if (seen.size > 1) (seen.last() - seen.first()) / (seen.size - 1) else null
                downloaded = now
                delay(1000)
            }
        }

        // Material 3 color roles: surface containers make "hierarchy and nested containers". The page
        // takes the default container tone, the text frame the lowest one: whiter in light, blacker in dark.
        Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainer) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The frame takes the space the button leaves. Its text scrolls inside it: it is a plain
                // surface, not a card, because a card must not scroll inside on a phone.
                Surface(
                    Modifier.weight(1f).fillMaxWidth().padding(top = 16.dp),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                ) { Column {
                    Row(Modifier.padding(horizontal = 4.dp).padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        // A symbol only while there is something to tell. A touch opens a dialog, not a
                        // tooltip: Material 3 keeps tooltips for what can be missed.
                        if (notice != null) {
                            IconButton(onClick = { noticeOpen = true }) {
                                Icon(painterResource(R.drawable.info), contentDescription = stringResource(R.string.notice))
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        // Android 13 and later confirm a copy themselves: the app adds no message of its own.
                        TextButton(onClick = { copy(text); Core.giveBack(dir) }, enabled = text.isNotEmpty()) { Text(stringResource(R.string.copy_all)) }
                    }
                    // The newest words stay in view: each time the text grows, the frame follows its end.
                    val scroll = rememberScrollState()
                    LaunchedEffect(text) { scroll.animateScrollTo(scroll.maxValue) }
                    Text(
                        text,
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                } }
                if (noticeOpen && notice != null) {
                    AlertDialog(
                        onDismissRequest = { noticeOpen = false },
                        confirmButton = { TextButton(onClick = { noticeOpen = false }) { Text(stringResource(R.string.notice_close)) } },
                        text = { Text(notice) },
                    )
                }
                Spacer(Modifier.height(16.dp))
                if (!modelReady) ModelRow(downloaded, perSecond, stillSeconds)
                // Large filled icon button (96 dp), low on the screen to be in reach of the thumb.
                // Round with the microphone when it would start; square with the stop sign while it records,
                // as a selected toggle icon button turns square.
                FilledIconButton(
                    onClick = {
                        refused = false
                        if (recording) {
                            startService(Intent(service).setAction(RecordingService.ACTION_STOP))
                        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            startForegroundService(service)
                        } else {
                            permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                        }
                    },
                    shapes = IconButtonDefaults.shapes(
                        shape = if (recording) IconButtonDefaults.largeSquareShape else IconButtonDefaults.largeRoundShape,
                        pressedShape = IconButtonDefaults.largePressedShape,
                    ),
                    modifier = Modifier.padding(bottom = 24.dp).size(IconButtonDefaults.largeContainerSize()),
                ) {
                    Icon(
                        painterResource(if (recording) R.drawable.stop else R.drawable.mic),
                        // The label says the action the button takes now.
                        contentDescription = stringResource(if (recording) R.string.stop else R.string.start),
                        modifier = Modifier.size(IconButtonDefaults.largeIconSize),
                    )
                }
            }
        }
    }

    /**
     * The model is missing: a tonal button fetches it (the microphone keeps the screen's one
     * high-emphasis place); while it downloads, a determinate linear indicator and the percent
     * in words, so that the progress reaches the user with colours and animations off.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun ModelRow(downloaded: ModelDownload.Progress?, perSecond: Long?, stillSeconds: Int) {
        val total = ModelDownload.total()
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (downloaded == null) {
                Text(
                    stringResource(R.string.model_missing),
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                FilledTonalButton(onClick = { ModelDownload.start(this@MainActivity); version++ }) {
                    Text(stringResource(R.string.model_download, gigabytes(total)))
                }
            } else {
                val share = downloaded.bytes.toFloat() / total
                LinearWavyProgressIndicator(progress = { share }, Modifier.fillMaxWidth())
                val how = when {
                    downloaded.waiting != null -> stringResource(downloaded.waiting)
                    stillSeconds >= 120 -> stringResource(R.string.model_still_minutes, stillSeconds / 60)
                    stillSeconds >= 10 -> stringResource(R.string.model_still_seconds, stillSeconds)
                    perSecond != null -> stringResource(R.string.model_moving, "%.1f".format(perSecond / 1e6))
                    else -> null
                }
                Text(
                    stringResource(R.string.model_downloading, (share * 100).toInt(), gigabytes(total)) + (how?.let { "\n$it" } ?: ""),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    private fun gigabytes(bytes: Long) = "%.1f".format(bytes / 1e9)

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
    }

    override fun onResume() {
        super.onResume()
        // A file the app stopped writing without closing it (the app was killed) is closed here,
        // so that its sound is whole when the transcription reads it.
        val dir = RecordingService.dictations(this).path
        Core.repair(dir, RecordingService.current?.path)
        // What was said and not transcribed yet (the app was killed, or the model came after) is
        // transcribed now. The service is of type microphone, which needs the permission.
        val waiting = Core.untranscribed(dir, RecordingService.current?.path).isNotEmpty()
        if (waiting && !RecordingService.transcribing && ModelDownload.ready(this)
            && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            startForegroundService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_TRANSCRIBE))
        }
        RecordingService.onChange = { version++ }
        version++
    }

    override fun onPause() {
        RecordingService.onChange = null
        super.onPause()
    }
}
