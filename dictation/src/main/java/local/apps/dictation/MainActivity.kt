package local.apps.dictation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LoadingIndicator
import androidx.compose.runtime.withFrameNanos
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.Brush
import java.text.NumberFormat
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * One screen, made for several dictations in a row: the frame of the text, and at the bottom a
 * docked toolbar with Settings, Copy and the button that starts and stops a dictation. While it records, a wavy line above the toolbar shows whether the microphone hears
 * a voice. Nothing else is written on the screen: when the app has something to tell, a symbol
 * shows in the frame's corner, and a touch says it in words. While the speech model is missing,
 * one button fetches it, and the download shows its progress.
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
        var settingsOpen by remember { mutableStateOf(false) }
        val clearOnStart = Settings.clearOnStart.on(this).also { version }
        val modelReady = ModelDownload.ready(this).also { version }
        val transcribing = RecordingService.transcribing.also { version }
        val live = remember { Live() }
        if (recording || transcribing) {
            LaunchedEffect(Unit) {
                try { follow(live) } finally { live.level = 0f; live.rise = 0f; live.top = 0f; live.working = false }
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            bottomBar = {
                if (!modelReady) {
                    ModelDownloadControl(Modifier.navigationBarsPadding().padding(16.dp))
                } else {
                    Toolbar(
                        recording = recording,
                        canCopy = text.isNotEmpty(),
                        canClear = !clearOnStart && text.isNotEmpty(),
                        onSettings = { settingsOpen = true },
                        onCopy = { copy(text); Core.giveBack(dir) },
                        onClear = { Core.clear(dir); version++ },
                        onDictate = {
                            refused = false
                            if (recording) {
                                startService(Intent(service).setAction(RecordingService.ACTION_STOP))
                            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                startForegroundService(service)
                            } else {
                                permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                            }
                        },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                // The frame takes the whole screen above the toolbar. Its text scrolls inside it: it is
                // a plain surface, not a card, because a card must not scroll inside on a phone.
                // Its edge tells that a sentence is on its way: once the voice stops, it fills from the
                // bottom up while the silence that ends a sentence runs, reaches the top when the
                // sentence goes to the model, and breathes until its text is written. It is read at
                // drawing time only, so that the screen does not recompose at each of its frames.
                val shape = MaterialTheme.shapes.large
                val edgeColor = MaterialTheme.colorScheme.primary
                Surface(
                    Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = LEVEL_ROOM)
                        .drawWithContent {
                            drawContent()
                            val rise = live.rise
                            if (rise > 0.01f) {
                                val above = edgeColor.copy(alpha = live.top)
                                val brush = Brush.verticalGradient(0f to above, (1f - rise) to above, 1f to edgeColor)
                                drawOutline(shape.createOutline(size, layoutDirection, this), brush, style = Stroke(EDGE_WIDTH.toPx()))
                            }
                        },
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                ) {
                    Column {
                        // A symbol only while there is something to tell. A touch opens a dialog, not a
                        // tooltip: Material 3 keeps tooltips for what can be missed.
                        if (notice != null) {
                            IconButton(onClick = { noticeOpen = true }, Modifier.padding(start = 4.dp, top = 4.dp)) {
                                Icon(painterResource(R.drawable.info), contentDescription = stringResource(R.string.notice))
                            }
                        }
                        // The newest words stay in view: each time the text grows, the frame follows its end.
                        val scroll = rememberScrollState()
                        LaunchedEffect(text) { scroll.animateScrollTo(scroll.maxValue) }
                        Text(
                            text,
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                                .padding(start = 16.dp, end = 16.dp, top = if (notice == null) 16.dp else 0.dp, bottom = 16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                if (noticeOpen && notice != null) {
                    AlertDialog(
                        onDismissRequest = { noticeOpen = false },
                        confirmButton = { TextButton(onClick = { noticeOpen = false }) { Text(stringResource(R.string.notice_close)) } },
                        text = { Text(notice) },
                    )
                }

                // In the gap between the frame and the toolbar, only while a dictation records or its text is made.
                if (recording || transcribing) {
                    Feedback(recording, live, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(LEVEL_ROOM).padding(horizontal = LEVEL_INSET))
                }
            }
        }
        if (settingsOpen) SettingsSheet(modelReady, onClose = { settingsOpen = false })
    }

    /**
     * The docked toolbar across the bottom of the screen: each control shows its icon above one
     * word, since an icon alone was misread. Material 3 pairs a floating toolbar with a FAB, never
     * with an extended FAB, and four labelled buttons side by side do not fit a phone's width;
     * the docked toolbar spaces its items evenly instead. The dictation button is the one filled
     * button, and its word says the action it takes now. Clear joins only when the frame no
     * longer clears itself.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Toolbar(
        recording: Boolean,
        canCopy: Boolean,
        canClear: Boolean,
        onSettings: () -> Unit,
        onCopy: () -> Unit,
        onClear: () -> Unit,
        onDictate: () -> Unit,
    ) {
        FlexibleBottomAppBar(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            expandedHeight = TOOLBAR_HEIGHT,
        ) {
            // Each control takes an equal share of the width, so three or four stand evenly.
            val share = Modifier.weight(1f)
            Action(R.drawable.settings, R.string.settings, share, onClick = onSettings)
            // Android 13 and later confirm a copy themselves: the app adds no message of its own.
            Action(R.drawable.copy, R.string.copy, share, enabled = canCopy, onClick = onCopy)
            if (canClear) Action(R.drawable.clear, R.string.clear, share, onClick = onClear)
            Action(if (recording) R.drawable.stop else R.drawable.mic, if (recording) R.string.stop else R.string.start, share, filled = true, onClick = onDictate)
        }
    }

    /** One control of the toolbar: its icon above its word, both inside the button's own shape. */
    @Composable
    private fun Action(icon: Int, word: Int, modifier: Modifier, enabled: Boolean = true, filled: Boolean = false, onClick: () -> Unit) {
        val content: @Composable RowScope.() -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(icon), contentDescription = null)
                Text(stringResource(word), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        val padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        val shape = MaterialTheme.shapes.large
        if (filled) Button(onClick, modifier, enabled, shape = shape, contentPadding = padding, content = content)
        else TextButton(onClick, modifier, enabled, shape = shape, contentPadding = padding, content = content)
    }

    /**
     * What the app does with the voice, on one row. While a dictation records, a line across the
     * frame's width shows whether the microphone hears a voice: flat in silence, its waves as high
     * as the voice is loud, highest in the middle and still at both ends. Material 3's wavy line
     * cannot do that: it keeps one height along its length and eases every change of it, so the
     * line is drawn here. While the text of an utterance is being made, or the speech model loads,
     * Material 3's loading indicator comes in at the end of the row and the line gives it room.
     * The height carries the level, so it reads without colour; with animations off the waves
     * stand still and change height in steps.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Feedback(recording: Boolean, live: Live, modifier: Modifier) {
        val level = live.level
        val phase = live.phase
        val working = live.working
        Row(modifier, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (recording) {
                val heard = stringResource(R.string.voice_heard)
                val silent = stringResource(R.string.voice_silent)
                val label = stringResource(R.string.voice_level)
                val color = MaterialTheme.colorScheme.primary
                Canvas(
                    Modifier.weight(1f).fillMaxHeight().clearAndSetSemantics {
                        contentDescription = label
                        stateDescription = if (level >= HEARD) heard else silent
                    }
                ) {
                    val thickness = 4.dp.toPx()
                    // The highest wave stays clear of the frame above and of the toolbar below.
                    val highest = (size.height - thickness) / 2 - LEVEL_CLEAR.toPx()
                    val points = (size.width / 2.dp.toPx()).toInt()
                    val path = Path()
                    for (i in 0..points) {
                        val along = i / points.toFloat()
                        val x = thickness / 2 + along * (size.width - thickness)
                        val swell = sin(PI.toFloat() * along).let { it * it }
                        val y = size.height / 2 + level * highest * swell * sin(2 * PI.toFloat() * x / WAVE_LENGTH.toPx() - phase)
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color, style = Stroke(thickness, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            } else {
                // The indicator keeps its place at the end of the row once the line has gone.
                Spacer(Modifier.weight(1f))
            }
            val transcribing = stringResource(R.string.transcribing)
            AnimatedVisibility(working, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                LoadingIndicator(Modifier.padding(start = if (recording) 8.dp else 0.dp).size(24.dp).semantics { contentDescription = transcribing })
            }
        }
    }

    /** What the screen follows at each of its frames while a dictation records or its text is made. */
    private class Live {
        var level by mutableFloatStateOf(0f)
        var phase by mutableFloatStateOf(0f)
        var working by mutableStateOf(false)
        /** How far up the frame's edge is filled, from 0 (not at all) to 1 (to the top). */
        var rise by mutableFloatStateOf(0f)
        /** The opacity of the edge above its fill: breathing once it is full, 0 before. */
        var top by mutableFloatStateOf(0f)
    }

    /**
     * Follows the service at each frame of the screen, until cancelled. With animations off, the
     * values jump to their place and the edge stands still instead of breathing.
     */
    private suspend fun follow(live: Live) {
        val still = android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val waitMs = Settings.sentenceEnd.value(this).toFloat()
        val first = withFrameNanos { it }
        var last = first
        // When the voice stopped after words that have no text yet; 0 while it speaks or nothing waits.
        var quietSince = 0L
        while (true) {
            withFrameNanos { now ->
                val heard = RecordingService.level
                live.level = if (still) heard else live.level + (heard - live.level) * FOLLOW
                if (!still) live.phase += (now - last) / 1e9f * WAVES_PER_SECOND * 2 * PI.toFloat()
                last = now
                val since = RecordingService.workingSince
                val working = since != 0L && SystemClock.elapsedRealtime() - since >= WORKING_AFTER_MS
                live.working = working
                val breath = if (still) EDGE_HELD else EDGE_HELD + EDGE_BREATH * sin(2 * PI.toFloat() * (now - first) / 1e9f / BREATH_SECONDS)
                quietSince = if (RecordingService.holdsVoice && live.level < HEARD) quietSince.takeIf { it != 0L } ?: now else 0L
                val rise = when {
                    working -> 1f
                    quietSince != 0L -> ((now - quietSince) / 1e6f / waitMs).coerceAtMost(1f)
                    else -> 0f
                }
                // It fills at the pace of the silence and empties smoothly once the text is written.
                live.rise = if (still || rise >= live.rise) rise else live.rise + (rise - live.rise) * FOLLOW
                live.top = if (rise >= 1f) breath else 0f
            }
        }
    }

    /**
     * The model is missing: one button fetches it. While it downloads, a determinate wavy line and
     * the percent in words, so that the progress reaches the user with colours and animations off,
     * and in a few words what holds it when something does.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun ModelDownloadControl(modifier: Modifier) {
        // The download is polled while the screen shows it: the download manager tells nothing by itself.
        var downloaded by remember { mutableStateOf<ModelDownload.Progress?>(null) }
        var perSecond by remember { mutableStateOf<Long?>(null) }
        var stillSeconds by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            val seen = ArrayDeque<Long>()
            while (true) {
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
        val total = ModelDownload.total()
        val progress = downloaded
        Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (progress == null) {
                Button(onClick = { ModelDownload.start(this@MainActivity); version++ }) {
                    Text(stringResource(R.string.model_download, gigabytes(total)))
                }
            } else {
                val share = progress.bytes.toFloat() / total
                LinearWavyProgressIndicator(progress = { share }, Modifier.fillMaxWidth())
                val how = when {
                    progress.waiting != null -> stringResource(progress.waiting)
                    stillSeconds >= 120 -> stringResource(R.string.model_still_minutes, stillSeconds / 60)
                    stillSeconds >= 10 -> stringResource(R.string.model_still_seconds, stillSeconds)
                    perSecond != null -> stringResource(R.string.model_moving, "%.1f".format(perSecond!! / 1e6))
                    else -> null
                }
                Text(
                    stringResource(R.string.model_downloading, (share * 100).toInt(), gigabytes(total)) + (how?.let { "\n$it" } ?: ""),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    /**
     * The settings, in a modal bottom sheet over the screen: its switches, then what the app knows
     * of itself, to read, not to act on.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsSheet(modelReady: Boolean, onClose: () -> Unit) {
        ModalBottomSheet(onDismissRequest = onClose) {
            val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
                for ((label, setting) in listOf(R.string.settings_copy to Settings.copyOnStop, R.string.settings_clear to Settings.clearOnStart, R.string.settings_keep to Settings.keepSound)) {
                    val on = setting.on(this@MainActivity).also { version }
                    ListItem(
                        headlineContent = { Text(stringResource(label)) },
                        trailingContent = { Switch(checked = on, onCheckedChange = null) },
                        colors = colors,
                        modifier = Modifier.toggleable(on, role = Role.Switch) { setting.set(this@MainActivity, it); version++ },
                    )
                }
                SentenceEnd(colors)
                Spacer(Modifier.height(8.dp))
                Info(
                    R.string.settings_model,
                    if (modelReady) stringResource(R.string.settings_model_ready, gigabytes(ModelDownload.total()))
                    else stringResource(R.string.settings_model_missing),
                )
                RecordingService.engine.also { version }?.let {
                    Info(R.string.settings_engine, stringResource(when (it) { "npu" -> R.string.engine_npu; "gpu" -> R.string.engine_gpu; else -> R.string.engine_processor }))
                }
                Info(R.string.settings_version, packageManager.getPackageInfo(packageName, 0).versionName ?: "")
            }
        }
    }

    /** The silence that ends a sentence, one of a few values side by side. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SentenceEnd(colors: androidx.compose.material3.ListItemColors) {
        val setting = Settings.sentenceEnd
        val chosen = setting.value(this).also { version }
        ListItem(
            headlineContent = { Text(stringResource(R.string.settings_sentence_end)) },
            supportingContent = { Text(stringResource(R.string.settings_sentence_end_help)) },
            colors = colors,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            setting.values.forEachIndexed { i, ms ->
                SegmentedButton(
                    selected = ms == chosen,
                    onClick = { setting.set(this@MainActivity, ms); version++ },
                    shape = SegmentedButtonDefaults.itemShape(i, setting.values.size),
                ) { Text(stringResource(R.string.settings_sentence_end_seconds, NumberFormat.getInstance().format(ms / 1000.0))) }
            }
        }
    }

    @Composable
    private fun Info(label: Int, value: String) {
        ListItem(
            headlineContent = { Text(stringResource(label)) },
            supportingContent = { Text(value) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }

    private fun gigabytes(bytes: Long) = "%.1f".format(bytes / 1e9)

    /** Android carries a copied text in one transfer, which fails past about a million characters: then it says so. */
    private fun copy(text: String) {
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
            // Read back the way an app that pastes reads it: whether the clipboard holds it whole.
            Log.i(RecordingService.TAG, "text copied: ${text.length} characters, the clipboard gives back ${clipboard.primaryClip?.getItemAt(0)?.text?.length}")
        } catch (e: RuntimeException) {
            Log.e(RecordingService.TAG, "text not copied: ${text.length} characters", e)
            Toast.makeText(this, R.string.copy_failed, Toast.LENGTH_LONG).show()
        }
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
        RecordingService.watch(watcher)
        version++
    }

    override fun onPause() {
        RecordingService.unwatch(watcher)
        super.onPause()
    }

    private val watcher: () -> Unit = { version++ }

    private companion object {
        /** The gap between the frame and the toolbar, where the voice level shows. */
        val LEVEL_ROOM = 64.dp
        val LEVEL_CLEAR = 12.dp
        /** The line stops well inside the frame's sides. */
        val LEVEL_INSET = 56.dp
        /** Room for an icon above a word, and the space around them. */
        val TOOLBAR_HEIGHT = 80.dp
        val WAVE_LENGTH = 40.dp
        const val WAVES_PER_SECOND = 1f
        /** The share of the way to the level heard the line takes at each frame of the screen. */
        const val FOLLOW = 0.35f
        /** Material 3 shows no indicator for a wait under 200 ms. */
        const val WORKING_AFTER_MS = 200L
        /** From this level on, the line says to a screen reader that a voice is heard. */
        const val HEARD = 0.1f
        /** The frame's edge, while a sentence is on its way. */
        val EDGE_WIDTH = 3.dp
        /** The opacity of the full edge's upper part while the text is made, and how far it breathes around that. */
        const val EDGE_HELD = 0.45f
        const val EDGE_BREATH = 0.2f
        const val BREATH_SECONDS = 1.2f
    }
}
