package local.apps.dictation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageInstaller
import android.os.Bundle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.clickable
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Path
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
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * One screen, made for several dictations in a row: the frame of the text, and at the bottom a
 * docked toolbar with Settings, Copy and the button that starts and stops a dictation. While it records, a wavy line above the toolbar shows whether the microphone hears
 * a voice, and widens while the cut silence runs; a waiting line stands in the
 * frame where the next words will come, and they come in with a fade. Nothing else is written on the screen: when the app has something to tell, a symbol
 * shows in the frame's corner, and a touch says it in words; an error is also told once in a snackbar. While the speech model is missing,
 * one button fetches it, and the download shows its progress.
 */
class MainActivity : ComponentActivity() {

    // Bumped on each resume and each recording start or stop: the screen reloads when it changes.
    private var version by mutableIntStateOf(0)

    /** A failure of an action of the screen, told like the other notices until its dialog closes. */
    private var told by mutableStateOf<String?>(null)

    /** The release the app can update to, null when none is offered; and the percent downloaded while it downloads. */
    private var release by mutableStateOf<Update.Release?>(null)
    private var updating by mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Thread {
            val latest = Update.latest()
            if (Update.offered(latest)) runOnUiThread { release = latest }
        }.start()
        if (savedInstanceState == null) installStatus(intent)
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
            EventLog.info("activity", "permissions answered: ${it.entries.joinToString { (name, granted) -> "${name.substringAfterLast('.')} $granted" }}")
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
            else if (noVoice) getString(R.string.no_voice) else told ?: RecordingService.notice.also { version }
        var noticeOpen by remember { mutableStateOf(false) }
        var settingsOpen by remember { mutableStateOf(false) }
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val alert = notice?.takeIf { it != getString(R.string.model_loading) && it != getString(R.string.model_missing_note) }
        LaunchedEffect(alert) { if (alert != null) snackbar.showSnackbar(alert) }
        val state = stringResource(DictationKeyboard.stateWord(RecordingService.state.also { version }))
        val modelReady = ModelDownload.ready(this).also { version }
        val transcribing = RecordingService.transcribing.also { version }
        val live = remember { Live() }
        val busy = recording || transcribing
        // The line comes back to its width fast, then settles: Material 3's emphasized decelerate curve, the maintainer's choice over a spring.
        val back = remember { tween<Float>(300, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)) }
        if (busy) {
            LaunchedEffect(Unit) {
                try { follow(live, back) } finally { live.level = 0f; live.working = false }
            }
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!modelReady) {
                    ModelDownloadControl(Modifier.navigationBarsPadding().padding(16.dp))
                } else {
                    Toolbar(
                        recording = recording,
                        state = state,
                        hasText = text.isNotEmpty(),
                        onSettings = { settingsOpen = true; EventLog.info("activity", "settings opened") },
                        onCopy = {
                            if (!copy(text)) scope.launch { snackbar.showSnackbar(getString(R.string.copy_failed)) }
                            Core.giveBack(dir)
                        },
                        onClear = { Core.clear(dir); version++; EventLog.info("activity", "frame cleared") },
                        onDictate = {
                            refused = false
                            EventLog.info("activity", "dictation button: ${if (recording) "stop" else "start"}")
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
                val frameColor = MaterialTheme.colorScheme.surfaceContainerLowest
                Surface(
                    Modifier.fillMaxSize().padding(start = FRAME_INSET, end = FRAME_INSET, top = 16.dp, bottom = LEVEL_ROOM),
                    shape = MaterialTheme.shapes.large,
                    color = frameColor,
                ) {
                    Column {
                        // A symbol only while there is something to tell. A touch opens a dialog, not a
                        // tooltip: Material 3 keeps tooltips for what can be missed.
                        if (notice != null) {
                            IconButton(onClick = { noticeOpen = true }, Modifier.padding(start = 4.dp, top = 4.dp)) {
                                Icon(painterResource(R.drawable.info), contentDescription = stringResource(R.string.notice))
                            }
                        }
                        val offered = release
                        val percent = updating
                        if (percent != null) {
                            Text(
                                stringResource(R.string.update_downloading, percent),
                                Modifier.padding(start = TEXT_INSET, end = TEXT_INSET, top = 16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (offered != null) {
                            FilledTonalButton(onClick = { update(offered) }, Modifier.padding(start = TEXT_INSET, end = TEXT_INSET, top = 16.dp)) {
                                Text(stringResource(R.string.update_to, offered.version))
                            }
                        }
                        // The newest words stay in view: each time the text grows, the frame follows its end.
                        val scroll = rememberScrollState()
                        LaunchedEffect(text, busy) { scroll.animateScrollTo(scroll.maxValue) }
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                                .padding(start = TEXT_INSET, end = TEXT_INSET, top = if (notice == null || release != null || updating != null) 16.dp else 0.dp, bottom = 16.dp),
                        ) {
                            Words(text, frameColor)
                            // The waiting line keeps its room for the whole dictation, so that the text never moves as it comes and goes.
                            if (busy) Waiting(live)
                        }
                    }
                }
                if (noticeOpen && notice != null) {
                    AlertDialog(
                        onDismissRequest = { noticeOpen = false },
                        confirmButton = { TextButton(onClick = { noticeOpen = false }) { Text(stringResource(R.string.notice_close)) } },
                        text = { Text(notice) },
                    )
                }

                // In the gap between the frame and the toolbar, only while a dictation records.
                if (recording) VoiceLine(live, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(LEVEL_ROOM))
            }
        }
        if (settingsOpen) SettingsSheet(modelReady, onClose = { settingsOpen = false })
    }

    /**
     * The docked toolbar across the bottom of the screen: each control shows its icon above one
     * word, since an icon alone was misread. Material 3 pairs a floating toolbar with a FAB, never
     * with an extended FAB, and four labelled buttons side by side do not fit a phone's width;
     * the docked toolbar spaces its items evenly instead. The dictation button is the one filled
     * button, at its own width in the middle, and its word says the action it takes now; [state]
     * tells a screen reader where the dictation stands.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Toolbar(
        recording: Boolean,
        state: String,
        hasText: Boolean,
        onSettings: () -> Unit,
        onCopy: () -> Unit,
        onClear: () -> Unit,
        onDictate: () -> Unit,
    ) {
        FlexibleBottomAppBar(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            expandedHeight = TOOLBAR_HEIGHT,
        ) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                Action(R.drawable.settings, R.string.settings, Modifier, onClick = onSettings)
                // Android 13 and later confirm a copy themselves: the app adds no message of its own.
                Action(R.drawable.copy, R.string.copy, Modifier, enabled = hasText, onClick = onCopy)
            }
            Action(
                if (recording) R.drawable.stop else R.drawable.mic, if (recording) R.string.stop else R.string.start,
                Modifier.semantics { stateDescription = state }, filled = true, onClick = onDictate,
            )
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
                Action(R.drawable.clear, R.string.clear, Modifier, enabled = hasText, onClick = onClear)
            }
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
     * The voice, on one line under the frame while a dictation records: flat in silence, its
     * waves as high as the voice is loud, highest in the middle and still at both ends. Material
     * 3's wavy line cannot do that: it keeps one height along its length and eases every change
     * of it, so the line is drawn here. At rest the line is narrower than the text. Once the voice
     * stops after words that have no text yet, it widens at an even pace while the cut silence
     * runs, and is as wide as the text when that silence ends; it comes back
     * to its width at once. The height carries the level, so it reads without
     * colour; with animations off the waves stand still and change height in steps. Everything
     * that moves is read at drawing time only, so that nothing recomposes at each frame.
     */
    @Composable
    private fun VoiceLine(live: Live, modifier: Modifier) {
        val heard = stringResource(R.string.voice_heard)
        val silent = stringResource(R.string.voice_silent)
        val label = stringResource(R.string.voice_level)
        val color = MaterialTheme.colorScheme.primary
        val hears by remember { derivedStateOf { live.level >= HEARD } }
        val state = if (hears) heard else silent
        Canvas(modifier.clearAndSetSemantics { contentDescription = label; stateDescription = state }) {
            val thickness = 4.dp.toPx()
            // The highest wave stays clear of the frame above and of the toolbar below.
            val highest = (size.height - thickness) / 2 - LEVEL_CLEAR.toPx()
            val rest = LEVEL_INSET.toPx()
            val start = rest - live.spread.value * (rest - (FRAME_INSET + TEXT_INSET).toPx()) + thickness / 2
            val width = size.width - 2 * start
            val points = (width / 2.dp.toPx()).toInt()
            val level = live.level
            val phase = live.phase
            val path = Path()
            for (i in 0..points) {
                val along = i / points.toFloat()
                val x = start + along * width
                val swell = sin(PI.toFloat() * along).let { it * it }
                val y = size.height / 2 + level * highest * swell * sin(2 * PI.toFloat() * x / WAVE_LENGTH.toPx() - phase)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(thickness, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    /**
     * The frame's text. Words that join the text already shown come in with a fade, on Material
     * 3's effects spring, the one it gives to opacity. The frame's colour is drawn over the new
     * words and lifted, so that the text is laid out once, however long it is.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Words(text: String, behind: Color) {
        // The text shown before this one: what follows it is new. A text that opens the screen or replaces another is shown at once.
        val shown = remember { arrayOf(text) }
        val from = remember(text) {
            val before = shown[0]
            shown[0] = text
            if (text.length > before.length && text.startsWith(before)) before.length else text.length
        }
        val fade = remember(text) { Animatable(if (from < text.length) 0f else 1f) }
        val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        LaunchedEffect(fade) { fade.animateTo(1f, effects) }
        val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
        Text(
            text,
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.drawWithContent {
                drawContent()
                val veil = 1f - fade.value
                val laid = layout[0]
                if (veil > 0f && laid != null && laid.layoutInput.text.length == text.length) {
                    drawPath(laid.getPathForRange(from, text.length), behind.copy(alpha = veil))
                }
            },
            style = MaterialTheme.typography.bodyLarge,
            onTextLayout = { layout[0] = it },
        )
    }

    /**
     * Where the next words will come. While the text of an utterance is being made, a line the size of a line of text stands after the text, and a soft light
     * runs along it. Material 3 has no component for a text on its way: its loading indicator
     * says that something loads, not where it will show. The line comes and goes on the effects
     * spring; with animations off it stands without its light.
     */
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Waiting(live: Live) {
        val working = live.working
        val shown = animateFloatAsState(if (working) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "waiting")
        val line = MaterialTheme.colorScheme.surfaceContainerHighest
        val light = MaterialTheme.colorScheme.surfaceContainerLow
        val transcribing = stringResource(R.string.transcribing)
        Canvas(Modifier.fillMaxWidth().height(WAITING_ROOM).then(if (working) Modifier.semantics { contentDescription = transcribing } else Modifier)) {
            val alpha = shown.value
            if (alpha > 0.01f) {
                val height = WAITING_HEIGHT.toPx()
                val width = size.width * WAITING_SHARE
                val reach = width * WAITING_LIGHT
                // The light comes from before the line's start and leaves past its end.
                val center = -reach + live.sweep * (width + 2 * reach)
                drawRoundRect(
                    Brush.horizontalGradient(0f to line, 0.5f to light, 1f to line, startX = center - reach, endX = center + reach),
                    topLeft = Offset(0f, (size.height - height) / 2),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(height / 2),
                    alpha = alpha,
                )
            }
        }
    }

    /** What the screen follows at each of its frames while a dictation records or its text is made. */
    private class Live {
        var level by mutableFloatStateOf(0f)
        var phase by mutableFloatStateOf(0f)
        var working by mutableStateOf(false)
        /** How far the voice line has widened, from 0 (at rest) to 1 (as wide as the text). */
        val spread = Animatable(0f)
        /** Where the light is along the waiting line, from 0 (before its start) to 1 (past its end). */
        var sweep by mutableFloatStateOf(0f)
    }

    /**
     * Follows the service at each frame of the screen, until cancelled. With animations off, the
     * values jump to their place and the waiting line has no light.
     */
    private suspend fun follow(live: Live, back: AnimationSpec<Float>): Unit = coroutineScope {
        val still = android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val waitMs = Settings.cut.value(this@MainActivity).toFloat()
        live.spread.snapTo(0f)
        var last = withFrameNanos { it }
        // When the voice stopped after words that have no text yet; 0 while it speaks or nothing waits.
        var quietSince = 0L
        var returning: Job? = null
        while (true) {
            // How far the cut silence has run, from 0 to 1; null while none runs.
            val run = withFrameNanos { now ->
                val heard = RecordingService.level
                live.level = if (still) heard else live.level + (heard - live.level) * FOLLOW
                if (!still) live.phase += (now - last) / 1e9f * WAVES_PER_SECOND * 2 * PI.toFloat()
                last = now
                val since = RecordingService.workingSince
                val worked = if (since == 0L) 0L else SystemClock.elapsedRealtime() - since - WORKING_AFTER_MS
                val working = since != 0L && worked >= 0
                live.working = working
                live.sweep = if (still || !working) 0f else SWEEP.transform(worked % SWEEP_MS / SWEEP_MS.toFloat())
                quietSince = if (RecordingService.holdsVoice && live.level < HEARD) quietSince.takeIf { it != 0L } ?: now else 0L
                if (quietSince != 0L && !working) ((now - quietSince) / 1e6f / waitMs).coerceAtMost(1f) else null
            }
            if (run != null && run < 1f) {
                // The line widens at the pace of the silence, the same from its start to its end.
                returning?.cancel()
                live.spread.snapTo(run)
            } else if (returning?.isActive != true && live.spread.value != 0f) {
                returning = launch { live.spread.animateTo(0f, back) }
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
                Button(onClick = { EventLog.info("activity", "model download pressed"); ModelDownload.start(this@MainActivity); version++ }) {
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
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
                for ((label, help, setting) in listOf(
                    Triple(R.string.settings_copy, R.string.settings_copy_help, Settings.copyOnStop),
                    Triple(R.string.settings_clear, R.string.settings_clear_help, Settings.clearOnStart),
                    Triple(R.string.settings_keep, null, Settings.keepSound),
                )) {
                    val on = setting.on(this@MainActivity).also { version }
                    ListItem(
                        headlineContent = { Text(stringResource(label)) },
                        supportingContent = help?.let { { Text(stringResource(it)) } },
                        trailingContent = { Switch(checked = on, onCheckedChange = null) },
                        colors = colors,
                        modifier = Modifier.toggleable(on, role = Role.Switch) { setting.set(this@MainActivity, it); version++ },
                    )
                }
                Length(colors, R.string.settings_cut, R.string.settings_cut_help, Settings.cut)
                Length(colors, R.string.settings_paragraph, R.string.settings_paragraph_help, Settings.paragraph)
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
                ListItem(
                    headlineContent = { Text(stringResource(R.string.send_log)) },
                    supportingContent = { Text(stringResource(R.string.send_log_help)) },
                    colors = colors,
                    modifier = Modifier.clickable { sendLog() },
                )
            }
        }
    }

    /** A length in seconds, one of a few values side by side. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Length(colors: androidx.compose.material3.ListItemColors, title: Int, help: Int?, setting: Settings.Choice) {
        val chosen = setting.value(this).also { version }
        ListItem(
            headlineContent = { Text(stringResource(title)) },
            supportingContent = help?.let { { Text(stringResource(it)) } },
            colors = colors,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            setting.values.forEachIndexed { i, ms ->
                SegmentedButton(
                    selected = ms == chosen,
                    onClick = { setting.set(this@MainActivity, ms); version++ },
                    shape = SegmentedButtonDefaults.itemShape(i, setting.values.size),
                ) { Text(stringResource(R.string.settings_seconds, NumberFormat.getInstance().format(ms / 1000.0))) }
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

    /** Seals the event log off the main thread, then hands it to Android's share sheet. */
    private fun sendLog() {
        Thread {
            try {
                val folder = File(cacheDir, "shared")
                folder.listFiles()?.forEach { it.delete() }
                folder.mkdirs()
                val bytes = Core.sealedEvents(File(filesDir, "events").path, EventLog.header(this))
                val file = File(folder, "deckle-keyboard-log-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.age")
                file.writeBytes(bytes)
                runOnUiThread {
                    try {
                        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        send.clipData = ClipData.newRawUri(file.name, uri)
                        startActivity(Intent.createChooser(send, getString(R.string.send_log)))
                        EventLog.info("share", "sealed log handed to the share sheet: ${bytes.size} bytes")
                    } catch (e: Exception) {
                        sendFailed(e)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { sendFailed(e) }
            }
        }.start()
    }

    /** Downloads [offered] off the main thread, showing the percent, then hands it to the installer. */
    private fun update(offered: Update.Release) {
        updating = 0
        EventLog.info("update", "update to ${offered.version} pressed")
        Thread {
            try {
                val apk = Update.download(this, offered) { runOnUiThread { updating = it } }
                Update.install(this, apk)
                runOnUiThread { updating = null }
            } catch (e: Exception) {
                EventLog.error("update", "update to ${offered.version} failed", e)
                runOnUiThread {
                    updating = null
                    told = getString(R.string.update_failed, e.message ?: e.javaClass.simpleName)
                }
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        installStatus(intent)
    }

    private fun installStatus(intent: Intent) {
        if (intent.action != Update.INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val name = EventLog.constant(PackageInstaller::class.java, "STATUS_", status)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            EventLog.info("update", "installer asks the user to confirm")
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { startActivity(it) }
            return
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        EventLog.info("update", "installer status $name: $message")
        if (status != PackageInstaller.STATUS_SUCCESS) told = getString(R.string.update_failed, message ?: name)
    }

    private fun sendFailed(e: Exception) {
        EventLog.error("share", "sealed log not sent", e)
        told = getString(R.string.send_log_failed, e.message ?: e.javaClass.simpleName)
    }

    private fun gigabytes(bytes: Long) = "%.1f".format(bytes / 1e9)

    /** Android carries a copied text in one transfer, which fails past about a million characters: then it says so. */
    private fun copy(text: String): Boolean {
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
            // Read back the way an app that pastes reads it: whether the clipboard holds it whole.
            EventLog.info("clipboard", "text copied: ${text.length} characters, the clipboard gives back ${clipboard.primaryClip?.getItemAt(0)?.text?.length}")
            return true
        } catch (e: RuntimeException) {
            EventLog.error("clipboard", "text not copied: ${text.length} characters", e)
            return false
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
            EventLog.info("activity", "untranscribed dictations found, transcription started")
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
        /** From the screen's side to the frame's, and from the frame's side to its text. */
        val FRAME_INSET = 16.dp
        val TEXT_INSET = 16.dp
        /** From the screen's side to the voice line at rest. */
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
        /** The waiting line: the room of a line of the text, its own height, and its share of the text's width. */
        val WAITING_ROOM = 24.dp
        val WAITING_HEIGHT = 12.dp
        const val WAITING_SHARE = 0.6f
        /** How far the light reaches on each side of its middle, as a share of the line. */
        const val WAITING_LIGHT = 0.4f
        /**
         * One run of the light along the waiting line. Material 3's springs settle a change and
         * cannot loop, so the run takes the longest duration and the standard easing of Material
         * 3's easing and duration system.
         */
        const val SWEEP_MS = 1000L
        val SWEEP = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    }
}
