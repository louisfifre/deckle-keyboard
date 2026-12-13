package local.apps.dictation

import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 * In the middle of the bar stands the clipboard: the start of the copied text, which a touch
 * writes whole into the field. The keyboard writes it itself, so the field's app never reads
 * the clipboard. The button at the left opens a row of three keys: space, delete and Enter.
 * Android draws the buttons that fold the keyboard and switch it; the bar has none of its own.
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

    /** Whether the keys show under the bar. */
    private var keysOpen by mutableStateOf(false)
    /** The text on the clipboard, followed while the bar is shown; null when it holds none. */
    private var clip by mutableStateOf<Clip?>(null)
    private val clipWatcher = ClipboardManager.OnPrimaryClipChangedListener { readClip() }

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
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
        // Adding the same watcher twice would call it twice: it is taken off first.
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.removePrimaryClipChangedListener(clipWatcher)
        clipboard.addPrimaryClipChangedListener(clipWatcher)
        readClip()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        RecordingService.unwatch(watcher)
        getSystemService(ClipboardManager::class.java).removePrimaryClipChangedListener(clipWatcher)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        RecordingService.unwatch(watcher)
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
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { keysOpen = !keysOpen }) {
                        Icon(painterResource(R.drawable.keyboard), stringResource(if (keysOpen) R.string.keys_hide else R.string.keys_show))
                    }
                    // The clipboard: the start of the copied text, which a touch writes whole
                    // into the field; nothing while the clipboard holds no text.
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        if (copied != null) SuggestionChip(
                            onClick = { write(copied.text) },
                            label = {
                                Text(
                                    if (copied.hidden) stringResource(R.string.paste_hidden) else copied.start,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            icon = {
                                Icon(painterResource(R.drawable.paste), stringResource(R.string.paste), Modifier.size(SuggestionChipDefaults.IconSize))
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
                // The dictation's own line, there from its start so that the bar does not move
                // when the first words come. The newest words stay in view: it is cut at its start.
                if (state != RecordingService.State.IDLE) Box(
                    Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(words, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
                if (keysOpen) Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = { write(" ") }, Modifier.weight(1f)) {
                        Icon(painterResource(R.drawable.space), stringResource(R.string.key_space))
                    }
                    FilledTonalIconButton(onClick = { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }) {
                        Icon(painterResource(R.drawable.backspace), stringResource(R.string.key_delete))
                    }
                    // Ends the line where the field takes lines; where it takes one, does what
                    // its own Enter does (send, search), as any keyboard's Enter.
                    FilledTonalIconButton(onClick = { sendKeyChar('\n') }) {
                        Icon(painterResource(R.drawable.enter), stringResource(R.string.key_enter))
                    }
                }
            }
        }
    }

    /** The text on the clipboard: its [start] for the bar, and whether its app marked it as sensitive. */
    private class Clip(val text: CharSequence, val hidden: Boolean) {
        val start = text.take(80).toString().replace(Regex("\\s+"), " ").trim()
    }

    /** Reads the clipboard, which Android opens to the keyboard the user has chosen. */
    private fun readClip() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = try {
            clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)
        } catch (e: RuntimeException) {
            Log.w(RecordingService.TAG, "clipboard not read", e)
            null
        }
        val hidden = clipboard.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        clip = if (text.isNullOrBlank()) null else Clip(text, hidden)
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

        /** The tile's way: a window without content, which Android lets open the microphone. */
        fun startThroughActivity(service: android.content.Context) {
            Log.i(RecordingService.TAG, "dictation started through StartActivity")
            service.startActivity(Intent(service, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
