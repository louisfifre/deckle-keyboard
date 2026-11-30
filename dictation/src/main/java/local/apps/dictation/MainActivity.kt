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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File

/** One button that starts and stops a dictation, its state, and the panel of its text with a button that copies it all. */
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
        // No transcription exists yet: nothing writes the text, so the panel stays empty.
        val text = ""

        Scaffold { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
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
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (recording) R.string.stop else R.string.start)) }
                Text(stringResource(if (refused) R.string.mic_refused else if (recording) R.string.state_recording else R.string.state_idle))
                // Material 3: content inside a card does not scroll on a phone. The card grows with
                // its text and the space under the button scrolls, so the button stays in reach.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { OutlinedCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.text_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        // Android 13 and later confirm a copy themselves: the app adds no message of its own.
                        TextButton(onClick = { copy(text) }, enabled = text.isNotEmpty()) { Text(stringResource(R.string.copy_all)) }
                    }
                    Text(
                        text.ifEmpty { stringResource(R.string.no_text) },
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        color = if (text.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                } }
            }
        }
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.text_title), text))
    }

    override fun onResume() {
        super.onResume()
        // A file the app stopped writing without closing it (the app was killed) is closed here,
        // so that its sound is whole when the transcription reads it.
        Core.repair(File(filesDir, "dictations").path, RecordingService.current?.path)
        RecordingService.onChange = { version++ }
        version++
    }

    override fun onPause() {
        RecordingService.onChange = null
        super.onPause()
    }
}
