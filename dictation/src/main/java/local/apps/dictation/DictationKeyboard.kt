package local.apps.dictation

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * The dictation keyboard: one bar under the field the user types in. Its microphone starts the
 * dictation of [RecordingService], which runs on its own: the dictation goes on when the
 * keyboard folds, when the user switches keyboard, leaves the app or locks the phone. While it
 * listens, the microphone becomes the stop button in the same place, the pause button shows
 * beside it, and the last words show on a line under the bar. No duration, no level, no word
 * of state.
 *
 * For a few seconds after a text is copied, the middle of the bar offers it: its start, which
 * a touch writes whole into the field. The keyboard writes it itself, so the field's app never
 * reads the clipboard. The button at the left opens the keys: at the left the dictation's
 * text, or in its place the texts copied while this keyboard is the chosen one; at the right
 * a column with delete and Enter; under both, the space key. Sliding along the space key
 * moves the cursor, and sliding left from the delete key deletes letters, then words. Android
 * draws the buttons that fold the keyboard and switch it; the bar has none of its own.
 *
 * Android runs it only while the user has chosen it; under another keyboard it is not bound
 * and loads nothing. The bar watches the dictation only while it is shown.
 */
class DictationKeyboard : InputMethodService(), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry get() = savedState.savedStateRegistry

    // Bumped each time the dictation changes: the bar reads the state again.
    private var version by mutableIntStateOf(0)
    private val watcher: () -> Unit = { version++ }

    /** Whether the keys show under the bar, and whether the copied texts show above them. */
    private var keysOpen by mutableStateOf(false)
    private var clipsOpen by mutableStateOf(false)
    /** The text on the clipboard; null when it holds none. */
    private var clip by mutableStateOf<Clip?>(null)
    /**
     * The texts copied while this keyboard is the chosen one, newest first. Android keeps no
     * such list; this one lives in memory only, and goes when Android ends the keyboard.
     */
    private val clips = mutableStateListOf<Clip>()
    /** Whether a text was copied a moment ago: the bar then offers it for a few seconds. */
    private var clipFresh by mutableStateOf(false)
    private val main = Handler(Looper.getMainLooper())
    private val clipStale = Runnable { clipFresh = false }
    private val clipWatcher = ClipboardManager.OnPrimaryClipChangedListener {
        readClip()
        clipFresh = true
        main.removeCallbacks(clipStale)
        main.postDelayed(clipStale, CLIP_OFFERED_MS)
    }

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Followed as long as the keyboard is the chosen one, shown or not: a text copied while
        // the keyboard is folded is in the list too.
        getSystemService(ClipboardManager::class.java).addPrimaryClipChangedListener(clipWatcher)
        readClip()
    }

    // Compose finds what it needs on the window that holds the bar.
    override fun onCreateInputView(): View {
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(this).apply {
            setContent {
                MaterialTheme(
                    colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                ) { Bar() }
            }
        }
    }

    // A bar, never the whole screen, even in landscape.
    override fun onEvaluateFullscreenMode() = false

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        RecordingService.watch(watcher)
        version++
        cursor = editorInfo?.initialSelEnd ?: -1
        // A text copied before the keyboard was chosen, or cleared by Android since.
        readClip()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        RecordingService.unwatch(watcher)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        RecordingService.unwatch(watcher)
        main.removeCallbacks(clipStale)
        getSystemService(ClipboardManager::class.java).removePrimaryClipChangedListener(clipWatcher)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    @Composable
    private fun Bar() {
        val state = RecordingService.state.also { version }
        val words = RecordingService.lastWords.also { version }
        val listening = state == RecordingService.State.LISTENING || state == RecordingService.State.SUSPENDED
        val copied = clip
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            // The keyboard's window reaches to the bottom of the screen: the bar stays above what
            // Android draws there. With gestures, Android draws the buttons that fold the keyboard
            // and switch it inside this window, and announces their strip as a caption bar, not as
            // the navigation bar, which may then measure nothing: the system bars hold both.
            Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))) {
                // The buttons at both ends stand 36 dp from the edges, in line with the two that
                // Android draws under the bar.
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { keysOpen = !keysOpen }) {
                        Icon(painterResource(R.drawable.keyboard), stringResource(if (keysOpen) R.string.keys_hide else R.string.keys_show))
                    }
                    // A shortcut to the text just copied: its start, which a touch writes whole
                    // into the field. It stands there a few seconds after the copy, then goes.
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        if (copied != null && clipFresh) SuggestionChip(
                            onClick = { write(copied.text) },
                            label = {
                                Text(
                                    if (copied.hidden) stringResource(R.string.paste_hidden) else copied.start,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                    if (listening) {
                        val suspended = state == RecordingService.State.SUSPENDED
                        IconButton(onClick = { send(if (suspended) RecordingService.ACTION_RESUME else RecordingService.ACTION_SUSPEND) }) {
                            Icon(
                                painterResource(if (suspended) R.drawable.resume else R.drawable.pause),
                                stringResource(if (suspended) R.string.resume else R.string.pause),
                            )
                        }
                    }
                    FilledIconButton(onClick = { if (listening) send(RecordingService.ACTION_STOP) else start() }) {
                        Icon(
                            painterResource(if (listening) R.drawable.stop else R.drawable.mic),
                            stringResource(if (listening) R.string.stop else R.string.start),
                        )
                    }
                }
                val idle = state == RecordingService.State.IDLE
                if (keysOpen) {
                    // The keys open: the dictation's text at the left, or the copied texts in
                    // its place, and a column one key wide at the right.
                    Row(Modifier.fillMaxWidth().height(160.dp).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // With no dictation there is no text to show: the copied texts stand there.
                        Box(Modifier.weight(1f).fillMaxHeight()) { if (clipsOpen || idle) Clips() else Words(words, framed = true) }
                        Column(Modifier.width(56.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Held, the delete key goes on deleting. A finger that slides left
                            // from it deletes letter by letter up to the start of the word it
                            // is in, then word by word.
                            Key(
                                R.drawable.backspace, R.string.key_delete, Modifier.fillMaxWidth().height(48.dp),
                                repeats = true, slideStep = 12.dp, onSlide = { steps -> repeat(-steps) { deleteBack() } },
                                onRelease = { deletingWords = false },
                            ) { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }
                            // Ends the line where the field takes lines; where it takes one,
                            // does what its own Enter does (send, search), as any keyboard's.
                            Key(R.drawable.enter, R.string.key_enter, Modifier.fillMaxWidth().weight(1f), repeats = true) { sendKeyChar('\n') }
                        }
                    }
                    // The keys at both ends are centred 36 dp from the edges too.
                    Row(
                        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Key(
                            R.drawable.paste, if (clipsOpen || idle) R.string.clips_hide else R.string.clips_show,
                            Modifier.width(56.dp).height(48.dp), selected = clipsOpen || idle,
                        ) { clipsOpen = !clipsOpen }
                        // A finger that slides along the space key moves the cursor with it.
                        Key(R.drawable.space, R.string.key_space, Modifier.weight(1f).height(48.dp), slideStep = 8.dp, onSlide = ::moveCursor) { write(" ") }
                    }
                } else if (!idle) {
                    // The keys folded: two lines of the dictation's text, there from its start
                    // so that the bar does not move when the first words come.
                    Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 24.dp)) { Words(words, framed = false) }
                }
            }
        }
    }

    /** The end of the dictation's text, its newest words always in view; in a frame of its own when [framed]. */
    @Composable
    private fun Words(words: String, framed: Boolean) {
        Surface(
            Modifier.fillMaxSize(),
            shape = MaterialTheme.shapes.medium,
            color = if (framed) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer,
        ) {
            // Scrolled from the bottom: the text grows upwards and its end stays in place.
            Box(Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true).padding(if (framed) 12.dp else 0.dp)) {
                Text(words, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }

    /** The copied texts, newest first; a touch writes one whole into the field. */
    @Composable
    private fun Clips() {
        if (clips.isEmpty()) Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            Text(stringResource(R.string.clips_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(clips) { copied ->
                Surface(
                    onClick = { write(copied.text) },
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(copied.start, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    /**
     * A key of the bar. A touch calls [onTap]. With [repeats], a finger that stays calls it again
     * and again. With a [slideStep], a finger that slides sideways calls [onSlide] at each step,
     * with the steps made since the last call (negative to the left), and the touch then counts
     * for nothing else. [onRelease] is called when the finger leaves.
     */
    @Composable
    private fun Key(
        icon: Int, label: Int, modifier: Modifier = Modifier, selected: Boolean = false,
        repeats: Boolean = false, slideStep: Dp = 0.dp, onSlide: (Int) -> Unit = {}, onRelease: () -> Unit = {}, onTap: () -> Unit,
    ) {
        val tap by rememberUpdatedState(onTap)
        val slide by rememberUpdatedState(onSlide)
        val release by rememberUpdatedState(onRelease)
        var pressed by remember { mutableStateOf(false) }
        val colors = MaterialTheme.colorScheme
        Box(
            modifier.clip(MaterialTheme.shapes.large)
                .background(if (pressed) colors.surfaceContainerHighest else if (selected) colors.primaryContainer else colors.secondaryContainer)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    onClick { tap(); true }
                }
                .pointerInput(repeats, slideStep) {
                    val step = slideStep.toPx()
                    coroutineScope {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            pressed = true
                            var acted = false
                            var told = 0
                            val held = if (repeats) launch {
                                delay(HOLD_MS)
                                while (true) {
                                    acted = true
                                    tap()
                                    delay(REPEAT_MS)
                                }
                            } else null
                            try {
                                while (true) {
                                    val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!finger.pressed) break
                                    if (step > 0) {
                                        val steps = ((finger.position.x - down.position.x) / step).toInt()
                                        if (steps != told) {
                                            held?.cancel()
                                            acted = true
                                            slide(steps - told)
                                            told = steps
                                        }
                                    }
                                }
                            } finally {
                                held?.cancel()
                                pressed = false
                                release()
                            }
                            if (!acted) tap()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), stringResource(label), tint = if (selected && !pressed) colors.onPrimaryContainer else colors.onSecondaryContainer)
        }
    }

    /** A copied text: its [start] for the bar, and whether its app marked it as sensitive. */
    private class Clip(val text: String, val hidden: Boolean) {
        val start = text.take(200).replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Reads the clipboard, which Android opens to the keyboard the user has chosen, and puts its
     * text at the head of the copied texts. A text marked as sensitive is never kept.
     */
    private fun readClip() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = try {
            clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (e: RuntimeException) {
            Log.w(RecordingService.TAG, "clipboard not read", e)
            null
        }
        val hidden = clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        val copied = if (text.isNullOrBlank()) null else Clip(text, hidden)
        clip = copied
        if (copied == null || hidden || clips.firstOrNull()?.text == text) return
        clips.removeAll { it.text == text }
        clips.add(0, copied)
        if (clips.size > CLIPS_KEPT) clips.removeAt(clips.lastIndex)
    }

    /** Where the cursor stands in the field, as the field's app last said; -1 when it does not say. */
    private var cursor = -1

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd)
        cursor = newEnd
    }

    /**
     * Moves the cursor by [steps] characters, to the left when negative, and never past an end
     * of the text. A field that does not say where its cursor stands gets arrow keys instead.
     */
    private fun moveCursor(steps: Int) {
        val field = currentInputConnection ?: return
        val left = steps < 0
        if (cursor < 0) {
            repeat(abs(steps)) { sendDownUpKeyEvents(if (left) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT) }
            return
        }
        val room = (if (left) field.getTextBeforeCursor(-steps, 0) else field.getTextAfterCursor(steps, 0))?.length ?: 0
        val by = minOf(abs(steps), room)
        if (by == 0) return
        // The field's app answers later: the place is counted here meanwhile, for the next step.
        cursor += if (left) -by else by
        field.setSelection(cursor, cursor)
    }

    /** Whether the finger sliding from the delete key has reached the start of a word, and now deletes whole words. */
    private var deletingWords = false

    /**
     * One step of the finger sliding from the delete key: the character before the cursor, until
     * the start of the word it is in is reached; from then on, the word before the cursor with
     * the spaces after it. A selection, or nothing to read, gets the delete key.
     */
    private fun deleteBack() {
        val field = currentInputConnection ?: return
        val before = field.getTextBeforeCursor(200, 0)
        if (before.isNullOrEmpty() || !field.getSelectedText(0).isNullOrEmpty()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        if (deletingWords) {
            field.deleteSurroundingText(before.length - (before.trimEnd().indexOfLast { it.isWhitespace() } + 1), 0)
            return
        }
        // A character made of two is deleted whole.
        val one = if (before.length >= 2 && Character.isSurrogatePair(before[before.length - 2], before[before.length - 1])) 2 else 1
        field.deleteSurroundingText(one, 0)
        deletingWords = before.length == one || before[before.length - one - 1].isWhitespace()
    }

    /**
     * Writes [text] into the field, whatever its length: in pieces, because one message to the
     * field's app holds about a million bytes, and never cut inside a character made of two.
     */
    private fun write(text: CharSequence) {
        val field = currentInputConnection ?: return
        field.beginBatchEdit()
        var from = 0
        while (from < text.length) {
            var to = minOf(from + WRITE_PIECE, text.length)
            if (to < text.length && Character.isHighSurrogate(text[to - 1])) to--
            field.commitText(text.subSequence(from, to), 1)
            from = to
        }
        field.endBatchEdit()
    }

    private fun send(action: String) {
        startService(Intent(this, RecordingService::class.java).setAction(action))
    }

    /**
     * Starts a dictation from the keyboard. Without the microphone permission or the speech
     * model, the app opens and asks for them. Should Android refuse the start to the keyboard,
     * it goes the tile's way, through [StartActivity].
     */
    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED || !ModelDownload.ready(this)) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        try {
            startForegroundService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_START_FROM_KEYBOARD))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is one.
            Log.w(RecordingService.TAG, "keyboard may not start the service", e)
            startThroughActivity(this)
        }
    }

    companion object {
        // Characters written into the field at once: far under what one message to an app holds.
        private const val WRITE_PIECE = 10_000
        private const val CLIPS_KEPT = 30
        // How long the bar offers the text just copied.
        private const val CLIP_OFFERED_MS = 10_000L
        // A key that repeats: how long the finger stays before it does, then between two calls.
        private const val HOLD_MS = 400L
        private const val REPEAT_MS = 50L

        /** The tile's way: a window without content, which Android lets open the microphone. */
        fun startThroughActivity(service: android.content.Context) {
            Log.i(RecordingService.TAG, "dictation started through StartActivity")
            service.startActivity(Intent(service, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
