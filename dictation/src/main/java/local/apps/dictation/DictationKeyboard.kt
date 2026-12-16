package local.apps.dictation

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
 * The dictation keyboard: a bar and a few keys under the field the user types in, always the
 * same height. The bar's microphone starts the dictation of [RecordingService], which runs on
 * its own: the dictation goes on when the keyboard folds, when the user switches keyboard,
 * leaves the app or locks the phone. While it listens, the microphone becomes the stop button
 * in the same place and the pause button shows beside it. No duration, no level, no word of
 * state.
 *
 * Two buttons at the bar's left choose what shows under it. The keys: the end of the
 * dictation's text in a frame, delete and Enter at its right, and under it the space key
 * between the few characters a command line asks for, and a key that takes back the last
 * change. Sliding sideways from the space key moves the cursor, by letters, then by words,
 * and sliding left from the delete key deletes letters, then words. Or the
 * texts copied while this keyboard is the chosen one, in place of all that; a touch writes
 * one whole into the field. After a copy, the bar also offers the text just copied, until it
 * is written from there or another copy replaces it. The keyboard writes into the field itself, so the field's app never reads the
 * clipboard. Android draws the buttons that fold the keyboard and switch it; the bar has none
 * of its own.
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

    /** Whether the copied texts show under the bar, in place of the keys and the dictation's text. */
    private var clipsOpen by mutableStateOf(false)
    /** The text on the clipboard; null when it holds none. */
    private var clip by mutableStateOf<Clip?>(null)
    /**
     * The texts copied while this keyboard is the chosen one, newest first. Android keeps no
     * such list; this one lives in memory only, and goes when Android ends the keyboard.
     */
    private val clips = mutableStateListOf<Clip>()
    /** Whether a text was copied and not yet written from the bar: the bar offers it until then. */
    private var clipFresh by mutableStateOf(false)
    private val clipWatcher = ClipboardManager.OnPrimaryClipChangedListener {
        readClip()
        clipFresh = true
    }

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Followed as long as the keyboard is the chosen one, shown or not: a text copied while
        // the keyboard is folded is in the list too.
        getSystemService(ClipboardManager::class.java).addPrimaryClipChangedListener(clipWatcher)
        readClip()
        EventLog.info("keyboard", "created")
    }

    // Compose finds what it needs on the window that holds the bar.
    override fun onCreateInputView(): View {
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(this).apply {
            setContent {
                val dark = isSystemInDarkTheme()
                // Android draws its two buttons under the keys in the tone the window asks for:
                // dark ones on a light keyboard. Unasked, they are light, and lost on it.
                SideEffect {
                    window.window?.insetsController?.setSystemBarsAppearance(
                        if (dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    )
                }
                MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)) { Bar() }
            }
        }
    }

    // A bar, never the whole screen, even in landscape.
    override fun onEvaluateFullscreenMode() = false

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        val type = editorInfo?.inputType ?: 0
        EventLog.info("keyboard", "input view started: class ${type and EditorInfo.TYPE_MASK_CLASS}, variation ${type and EditorInfo.TYPE_MASK_VARIATION}, restarting $restarting")
        RecordingService.watch(watcher)
        version++
        cursor = editorInfo?.initialSelEnd ?: -1
        // A text copied before the keyboard was chosen, or cleared by Android since.
        readClip()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        EventLog.info("keyboard", "input view finished, finishing input $finishingInput")
        RecordingService.unwatch(watcher)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        RecordingService.unwatch(watcher)
        getSystemService(ClipboardManager::class.java).removePrimaryClipChangedListener(clipWatcher)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        EventLog.info("keyboard", "destroyed")
        super.onDestroy()
    }

    @Composable
    private fun Bar() {
        val state = RecordingService.state.also { version }
        val words = RecordingService.lastWords.also { version }
        val listening = state == RecordingService.State.LISTENING || state == RecordingService.State.SUSPENDED
        val copied = clip
        val view = LocalView.current
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            // The keyboard's window reaches to the bottom of the screen: the bar stays above what
            // Android draws there. With gestures, Android draws the buttons that fold the keyboard
            // and switch it inside this window, and announces their strip as a caption bar, not as
            // the navigation bar, which may then measure nothing: the system bars hold both.
            Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))) {
                // The buttons at both ends stand 36 dp from the edges, in line with the two that
                // Android draws under the keyboard.
                Row(
                    Modifier.fillMaxWidth().height(BAR_HEIGHT).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tab(R.drawable.keyboard, R.string.tab_keys, selected = !clipsOpen) { clipsOpen = false }
                    Tab(R.drawable.paste, R.string.tab_clips, selected = clipsOpen) { clipsOpen = true }
                    // A shortcut to the text just copied: its start, which a touch writes whole
                    // into the field. It stands there until it is used or another copy replaces it.
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        if (copied != null && clipFresh) SuggestionChip(
                            onClick = { paste(copied.text, view); clipFresh = false },
                            label = {
                                if (copied.hidden) {
                                    val hidden = stringResource(R.string.paste_hidden_label)
                                    Text(stringResource(R.string.paste_hidden), Modifier.clearAndSetSemantics { contentDescription = hidden }, maxLines = 1)
                                } else Text(copied.start, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    val stateWord = stringResource(stateWord(state))
                    FilledIconButton(
                        onClick = { if (listening) send(RecordingService.ACTION_STOP) else start() },
                        Modifier.semantics { stateDescription = stateWord },
                    ) {
                        Icon(
                            painterResource(if (listening) R.drawable.stop else R.drawable.mic),
                            stringResource(if (listening) R.string.stop else R.string.start),
                        )
                    }
                }
                // Three rows of keys high whatever shows, so that the keyboard never moves. Each
                // key stands 2 dp inside its place: the first and the last are in line with the
                // bar's buttons.
                Box(Modifier.fillMaxWidth().height(KEY_ROW * 3).padding(horizontal = 14.dp)) {
                    if (clipsOpen) Clips(view) else Keys(words)
                }
            }
        }
    }

    /** One of the two buttons that choose what shows under the bar; the chosen one has a container. */
    @Composable
    private fun Tab(icon: Int, label: Int, selected: Boolean, onSelect: () -> Unit) {
        FilledTonalIconToggleButton(
            checked = selected, onCheckedChange = { onSelect() },
            // The colours of the keys, not the toggle's own: its chosen state is as strong as
            // the microphone's, and the bar has one main button.
            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                containerColor = Color.Transparent,
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
        ) { Icon(painterResource(icon), stringResource(label)) }
    }

    /**
     * The keys, and the end of the dictation's text in the room they leave: delete and Enter in
     * a column under the microphone, and along the bottom the space key between the characters
     * a command line asks for, then the key that takes back the last change.
     */
    @Composable
    private fun Keys(words: String) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Surface(Modifier.weight(1f).fillMaxWidth().padding(2.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    // Scrolled from the bottom: the text grows upwards and its newest words stay in view.
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                        Text(words, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(Modifier.fillMaxWidth().height(KEY_ROW)) {
                    for (char in LEFT_CHARS) CharKey(char)
                    // A finger that slides sideways from the space key moves the cursor with it:
                    // letter by letter up to an end of a word, then word by word.
                    Key(
                        Modifier.weight(1f).fillMaxHeight(), slideStep = 8.dp,
                        onSlide = { steps -> repeat(abs(steps)) { moveCursor(left = steps < 0) } }, onRelease = { movingWords = false },
                        onTap = { write(" ") },
                        actions = listOf(
                            CustomAccessibilityAction(stringResource(R.string.key_cursor_left)) { moveCursor(left = true); movingWords = false; true },
                            CustomAccessibilityAction(stringResource(R.string.key_cursor_right)) { moveCursor(left = false); movingWords = false; true },
                        ),
                    ) { Icon(painterResource(R.drawable.space), stringResource(R.string.key_space)) }
                    CharKey('/')
                    Key(Modifier.width(KEY_ROW).fillMaxHeight(), onTap = ::undo) { Icon(painterResource(R.drawable.undo), stringResource(R.string.key_undo)) }
                }
            }
            Column(Modifier.width(KEY_ROW).fillMaxHeight()) {
                // Held, the delete key goes on deleting. A finger that slides left from it
                // deletes letter by letter up to the start of the word it is in, then word by word.
                Key(
                    Modifier.fillMaxWidth().height(KEY_ROW), repeats = true, slideStep = 12.dp,
                    onSlide = { steps -> repeat(-steps) { deleteBack() } }, onRelease = { deletingWords = false },
                    onTap = { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) },
                    actions = listOf(
                        CustomAccessibilityAction(stringResource(R.string.key_delete_word)) { deletingWords = true; deleteBack(); deletingWords = false; true },
                    ),
                ) { Icon(painterResource(R.drawable.backspace), stringResource(R.string.key_delete)) }
                // Ends the line where the field takes lines; where it takes one, does what its
                // own Enter does (send, search), as any keyboard's.
                Key(Modifier.fillMaxWidth().weight(1f), repeats = true, onTap = { sendKeyChar('\n') }) {
                    Icon(painterResource(R.drawable.enter), stringResource(R.string.key_enter))
                }
            }
        }
    }

    /** A key that writes its character. */
    @Composable
    private fun CharKey(char: Char) {
        Key(Modifier.width(KEY_ROW).fillMaxHeight(), onTap = { write(char.toString()) }) {
            Text(char.toString(), style = MaterialTheme.typography.titleMedium)
        }
    }

    /** The copied texts, newest first, in two columns; a touch writes one whole into the field. */
    @Composable
    private fun Clips(view: View) {
        if (clips.isEmpty()) Text(
            stringResource(R.string.clips_empty), Modifier.padding(horizontal = 2.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        ) else LazyVerticalStaggeredGrid(
            StaggeredGridCells.Fixed(2), Modifier.fillMaxSize().padding(2.dp),
            verticalItemSpacing = 4.dp, horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(clips) { copied ->
                Surface(
                    onClick = { paste(copied.text, view) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(copied.start, Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    /**
     * A key: a tonal button in Material 3's colours, square with round corners, and squarer
     * while pressed; it stands 2 dp inside its place, all of which takes the touch. A touch calls [onTap]. With [repeats], a finger that stays
     * calls it again and again. With a [slideStep], a finger that slides sideways calls
     * [onSlide] at each step, with the steps made since the last call (negative to the left),
     * and the touch then counts for nothing else. [onRelease] is called when the finger leaves.
     * [actions] offer a screen reader what the gestures do.
     */
    @Composable
    private fun Key(
        modifier: Modifier,
        repeats: Boolean = false, slideStep: Dp = 0.dp, onSlide: (Int) -> Unit = {}, onRelease: () -> Unit = {}, onTap: () -> Unit,
        actions: List<CustomAccessibilityAction> = emptyList(),
        content: @Composable () -> Unit,
    ) {
        val tap by rememberUpdatedState(onTap)
        val slide by rememberUpdatedState(onSlide)
        val release by rememberUpdatedState(onRelease)
        var pressed by remember { mutableStateOf(false) }
        val colors = MaterialTheme.colorScheme
        Box(
            modifier
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    onClick { tap(); true }
                    customActions = actions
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
        ) {
            Box(
                Modifier.fillMaxSize().padding(2.dp)
                    .clip(if (pressed) MaterialTheme.shapes.small else MaterialTheme.shapes.medium)
                    .background(if (pressed) colors.onSecondaryContainer.copy(alpha = 0.1f).compositeOver(colors.secondaryContainer) else colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) { CompositionLocalProvider(LocalContentColor provides colors.onSecondaryContainer, content) }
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
            EventLog.warn("clipboard", "clipboard not read", e)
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

    /** Whether the finger sliding from the space key has reached an end of a word, and now moves by whole words; and which way it last went. */
    private var movingWords = false
    private var movingLeft = false

    /**
     * One step of the finger sliding from the space key, to the left when [left]: one character,
     * until an end of a word is reached; from then on, a whole word. A change of direction
     * starts again with characters, for a fine setting. Never past an end of the text. A field
     * that does not say where its cursor stands gets an arrow key instead.
     */
    private fun moveCursor(left: Boolean) {
        val field = currentInputConnection ?: return
        if (cursor < 0) {
            sendDownUpKeyEvents(if (left) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
            return
        }
        if (left != movingLeft) movingWords = false
        movingLeft = left
        // The text on the way, read in the direction of the move: its first character is the nearest.
        val ahead = (if (left) field.getTextBeforeCursor(200, 0)?.reversed() else field.getTextAfterCursor(200, 0)) ?: return
        if (ahead.isEmpty()) return
        val by = if (movingWords) {
            // The spaces on the way, then the word after them.
            val word = ahead.indexOfFirst { !it.isWhitespace() }
            val end = if (word < 0) -1 else ahead.drop(word).indexOfFirst { it.isWhitespace() }
            if (end < 0) ahead.length else word + end
        } else if (ahead.length >= 2 && Character.isSurrogate(ahead[0]) && Character.isSurrogate(ahead[1])) 2 else 1
        movingWords = movingWords || by == ahead.length || ahead[by].isWhitespace()
        // The field's app answers later: the place is counted here meanwhile, for the next step.
        cursor += if (left) -by else by
        field.setSelection(cursor, cursor)
    }

    /**
     * Asks the field to take back its last change, the way a keyboard with keys does: Ctrl+Z,
     * which the field's app answers or not.
     */
    private fun undo() {
        val field = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            field.sendKeyEvent(KeyEvent(now, now, action, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON))
        }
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

    /** Writes a copied text into the field, with the tap a key gives. */
    private fun paste(text: String, view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        write(text)
    }

    private fun send(action: String) {
        EventLog.info("keyboard", "sent ${action.substringAfterLast('.')}")
        startService(Intent(this, RecordingService::class.java).setAction(action))
    }

    /**
     * Starts a dictation from the keyboard. Without the microphone permission or the speech
     * model, the app opens and asks for them. Should Android refuse the start to the keyboard,
     * it goes the tile's way, through [StartActivity].
     */
    private fun start() {
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted || !ModelDownload.ready(this)) {
            EventLog.info("keyboard", "dictation asked, app opened: microphone permission $granted, model ready ${granted && ModelDownload.ready(this)}")
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        try {
            startForegroundService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_START_FROM_KEYBOARD))
            EventLog.info("keyboard", "dictation asked of the service")
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException is one.
            EventLog.warn("keyboard", "keyboard may not start the service", e)
            startThroughActivity(this)
        }
    }

    companion object {
        // Characters written into the field at once: far under what one message to an app holds.
        private const val WRITE_PIECE = 10_000
        private const val CLIPS_KEPT = 30
        // A key that repeats: how long the finger stays before it does, then between two calls.
        private const val HOLD_MS = 400L
        private const val REPEAT_MS = 50L
        private val BAR_HEIGHT = 56.dp
        // The side of a key's place, Material 3's least touch target: the key itself is 44 dp.
        private val KEY_ROW = 48.dp
        // The characters a command line asks for at the left of the space key; the slash stands at its right.
        private val LEFT_CHARS = listOf('@', '$')

        /** Where a dictation stands, in a word for a screen reader. */
        fun stateWord(state: RecordingService.State) = when (state) {
            RecordingService.State.LISTENING -> R.string.tile_recording
            RecordingService.State.SUSPENDED -> R.string.tile_suspended
            RecordingService.State.FINISHING -> R.string.transcribing
            RecordingService.State.IDLE -> R.string.state_idle
        }

        /** The tile's way: a window without content, which Android lets open the microphone. */
        fun startThroughActivity(service: android.content.Context) {
            EventLog.info("keyboard", "dictation started through StartActivity")
            service.startActivity(Intent(service, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
