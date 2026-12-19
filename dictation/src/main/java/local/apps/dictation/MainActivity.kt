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
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.sin
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private var version by mutableIntStateOf(0)

    private var told by mutableStateOf<String?>(null)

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
        val recording = RecordingService.current.also { version } != null
        val micTaken = RecordingService.micTaken.also { version }
        val noVoice = RecordingService.noVoice.also { version }
        val dir = RecordingService.dictations(this).path
        val text = Core.text(dir).also { version }
        val notice = if (refused) getString(R.string.mic_refused) else if (micTaken) getString(R.string.mic_taken)
            else if (noVoice) getString(R.string.no_voice) else told ?: RecordingService.notice.also { version }
        val loading = notice == getString(R.string.model_loading)
        var noticeOpen by remember { mutableStateOf(false) }
        var settingsOpen by remember { mutableStateOf(false) }
        var profilesOpen by remember { mutableStateOf(false) }
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val alert = notice?.takeIf { it != getString(R.string.model_loading) && it != getString(R.string.model_missing_note) }
        LaunchedEffect(alert) { if (alert != null) snackbar.showSnackbar(alert) }
        val state = stringResource(DictationKeyboard.stateWord(RecordingService.state.also { version }))
        val modelReady = ModelDownload.ready(this).also { version }
        val transcribing = RecordingService.transcribing.also { version }
        val live = remember { Live() }
        val busy = recording || transcribing
        val back = remember { tween<Float>(300, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)) }
        if (busy) {
            LaunchedEffect(Unit) {
                try { follow(live, back) } finally { live.level = 0f; live.working = false }
            }
        }

        if (profilesOpen) ProfilesScreen(onBack = { profilesOpen = false }) else Scaffold(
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
                val frameColor = MaterialTheme.colorScheme.surfaceContainerLowest
                Surface(
                    Modifier.fillMaxSize().padding(start = FRAME_INSET, end = FRAME_INSET, top = 16.dp, bottom = LEVEL_ROOM),
                    shape = MaterialTheme.shapes.large,
                    color = frameColor,
                ) {
                    Column {
                        if (notice != null && !loading) {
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
                        val scroll = rememberScrollState()
                        LaunchedEffect(text, busy) { scroll.animateScrollTo(scroll.maxValue) }
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                                .padding(start = TEXT_INSET, end = TEXT_INSET, top = if (notice == null || loading || release != null || updating != null) 16.dp else 0.dp, bottom = 16.dp),
                        ) {
                            Words(text, frameColor)
                            if (loading) Loading(notice.orEmpty()) else if (busy) Waiting(live)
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

                if (recording) VoiceLine(live, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(LEVEL_ROOM))
            }
        }
        if (settingsOpen) SettingsSheet(modelReady, onClose = { settingsOpen = false }, onProfiles = { settingsOpen = false; profilesOpen = true })
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Toolbar(
        recording: Boolean,
        state: String,
        hasText: Boolean,
        onSettings: () -> Unit,
        onCopy: () -> Unit,
        onDictate: () -> Unit,
    ) {
        FlexibleBottomAppBar(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            expandedHeight = TOOLBAR_HEIGHT,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Action(R.drawable.settings, R.string.settings, ButtonDefaults.MinHeight, filled = false, Modifier, onClick = onSettings)
            }
            Action(
                if (recording) R.drawable.stop else R.drawable.mic, if (recording) R.string.stop else R.string.start,
                ButtonDefaults.MediumContainerHeight, filled = true, Modifier.semantics { stateDescription = state }, onClick = onDictate,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                // Android 13 and later confirm a copy themselves: the app adds no message of its own.
                Action(R.drawable.copy, R.string.copy, ButtonDefaults.MinHeight, filled = false, Modifier, enabled = hasText, onClick = onCopy)
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Action(icon: Int, word: Int, size: Dp, filled: Boolean, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
        var fits by remember { mutableStateOf(true) }
        val content: @Composable RowScope.() -> Unit = {
            Icon(painterResource(icon), if (fits) null else stringResource(word), Modifier.size(ButtonDefaults.iconSizeFor(size)))
            if (fits) {
                Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(size)))
                Text(
                    stringResource(word), style = ButtonDefaults.textStyleFor(size), maxLines = 1, softWrap = false,
                    onTextLayout = { if (it.hasVisualOverflow) fits = false },
                )
            }
        }
        val padding = ButtonDefaults.contentPaddingFor(size)
        if (filled) Button(
            onClick, shapes = ButtonDefaults.shapesFor(size), modifier = modifier.heightIn(min = size), enabled = enabled,
            contentPadding = padding, content = content,
        ) else TextButton(onClick, modifier.heightIn(min = size), enabled, contentPadding = padding, content = content)
    }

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

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Words(text: String, behind: Color) {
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
            Modifier.fillMaxWidth().drawWithContent {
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

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    private fun Loading(text: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LoadingIndicator()
            Text(
                text,
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    private class Live {
        var level by mutableFloatStateOf(0f)
        var phase by mutableFloatStateOf(0f)
        var working by mutableStateOf(false)
        val spread = Animatable(0f)
        var sweep by mutableFloatStateOf(0f)
    }

    private suspend fun follow(live: Live, back: AnimationSpec<Float>): Unit = coroutineScope {
        val still = android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        val waitMs = Settings.cut.value(this@MainActivity).toFloat()
        live.spread.snapTo(0f)
        var last = withFrameNanos { it }
        var quietSince = 0L
        var returning: Job? = null
        while (true) {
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
                returning?.cancel()
                live.spread.snapTo(run)
            } else if (returning?.isActive != true && live.spread.value != 0f) {
                returning = launch { live.spread.animateTo(0f, back) }
            }
        }
    }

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
                if (downloaded != null && now == null) version++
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

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsSheet(modelReady: Boolean, onClose: () -> Unit, onProfiles: () -> Unit) {
        ModalBottomSheet(onDismissRequest = onClose) {
            val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            var tab by remember { mutableIntStateOf(0) }
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf(R.string.settings_tab_dictation, R.string.settings_tab_about).forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(label)) })
                }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
                if (tab == 0) {
                    Length(colors, R.string.settings_cut, Settings.cut)
                    Length(colors, R.string.settings_paragraph, Settings.paragraph)
                    val keep = Settings.keepSound.on(this@MainActivity).also { version }
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_keep)) },
                        trailingContent = { Switch(checked = keep, onCheckedChange = null) },
                        colors = colors,
                        modifier = Modifier.toggleable(keep, role = Role.Switch) { Settings.keepSound.set(this@MainActivity, it); version++ },
                    )
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.profiles)) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(shownName(Settings.Profiles.active(this@MainActivity).also { version }), style = MaterialTheme.typography.labelSmall)
                                Spacer(Modifier.width(8.dp))
                                Icon(painterResource(R.drawable.chevron_right), null)
                            }
                        },
                        colors = colors,
                        modifier = Modifier.clickable { onProfiles() },
                    )
                } else {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.send_log)) },
                        supportingContent = { Text(stringResource(R.string.send_log_help)) },
                        leadingContent = { Icon(painterResource(R.drawable.send), null) },
                        trailingContent = { Icon(painterResource(R.drawable.chevron_right), null) },
                        colors = colors,
                        modifier = Modifier.clickable { sendLog() },
                    )
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.settings_information),
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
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
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Length(colors: androidx.compose.material3.ListItemColors, title: Int, setting: Settings.Choice) {
        val chosen = setting.value(this).also { version }
        ListItem(
            headlineContent = { Text(stringResource(title)) },
            colors = colors,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            setting.values.forEachIndexed { i, ms ->
                SegmentedButton(
                    selected = ms == chosen,
                    onClick = { setting.set(this@MainActivity, ms); version++ },
                    shape = SegmentedButtonDefaults.itemShape(i, setting.values.size),
                ) { Text(seconds(ms)) }
            }
        }
    }

    @Composable
    private fun seconds(ms: Int) = stringResource(R.string.settings_seconds, NumberFormat.getInstance().format(ms / 1000.0))

    @Composable
    private fun shownName(name: String) = if (name == Settings.Profiles.FIRST) stringResource(R.string.profile_default) else name

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ProfilesScreen(onBack: () -> Unit) {
        BackHandler(onBack = onBack)
        var creating by remember { mutableStateOf(false) }
        val names = Settings.Profiles.names(this).also { version }
        val active = Settings.Profiles.active(this).also { version }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.profiles)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.back)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            },
            floatingActionButton = {
                val newProfile = stringResource(R.string.profile_new)
                ExtendedFloatingActionButton(
                    onClick = { creating = true },
                    modifier = Modifier.semantics { contentDescription = newProfile },
                    icon = { Icon(painterResource(R.drawable.add), null) },
                    text = { Text(stringResource(R.string.profile_new)) },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
                val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                names.forEach { name ->
                    ListItem(
                        leadingContent = { RadioButton(selected = name == active, onClick = null) },
                        headlineContent = { Text(shownName(name)) },
                        supportingContent = {
                            Text(stringResource(R.string.profile_values, seconds(Settings.cut.value(this@MainActivity, name)), seconds(Settings.paragraph.value(this@MainActivity, name))))
                        },
                        trailingContent = if (name != Settings.Profiles.FIRST) {
                            {
                                IconButton(onClick = { Settings.Profiles.remove(this@MainActivity, name); version++ }) {
                                    Icon(painterResource(R.drawable.delete), contentDescription = stringResource(R.string.profile_delete))
                                }
                            }
                        } else null,
                        colors = colors,
                        modifier = Modifier.selectable(selected = name == active, role = Role.RadioButton) {
                            Settings.Profiles.choose(this@MainActivity, name); version++
                        },
                    )
                }
            }
        }
        if (creating) {
            var name by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { creating = false },
                title = { Text(stringResource(R.string.profile_new)) },
                text = {
                    OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.profile_name)) }, singleLine = true)
                },
                confirmButton = {
                    TextButton(
                        onClick = { Settings.Profiles.add(this@MainActivity, name); version++; creating = false },
                        enabled = name.isNotBlank() && name.trim() !in names,
                    ) { Text(stringResource(R.string.profile_create)) }
                },
                dismissButton = { TextButton(onClick = { creating = false }) { Text(stringResource(R.string.profile_cancel)) } },
            )
        }
    }

    @Composable
    private fun Info(label: Int, value: String) {
        ListItem(
            headlineContent = { Text(stringResource(label)) },
            trailingContent = { Text(value, style = MaterialTheme.typography.labelSmall) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }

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

    private fun copy(text: String): Boolean {
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
            EventLog.info("clipboard", "text copied: ${text.length} characters, the clipboard gives back ${clipboard.primaryClip?.getItemAt(0)?.text?.length}")
            return true
        } catch (e: RuntimeException) {
            EventLog.error("clipboard", "text not copied: ${text.length} characters", e)
            return false
        }
    }

    override fun onResume() {
        super.onResume()
        val dir = RecordingService.dictations(this).path
        Core.repair(dir, RecordingService.current?.path)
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
        val LEVEL_ROOM = 64.dp
        val LEVEL_CLEAR = 12.dp
        val FRAME_INSET = 16.dp
        val TEXT_INSET = 16.dp
        val LEVEL_INSET = 56.dp
        val TOOLBAR_HEIGHT = 80.dp
        val WAVE_LENGTH = 40.dp
        const val WAVES_PER_SECOND = 1f
        const val FOLLOW = 0.35f
        const val WORKING_AFTER_MS = 200L
        const val HEARD = 0.1f
        val WAITING_ROOM = 24.dp
        val WAITING_HEIGHT = 12.dp
        const val WAITING_SHARE = 0.6f
        const val WAITING_LIGHT = 0.4f
        const val SWEEP_MS = 1000L
        val SWEEP = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    }
}
