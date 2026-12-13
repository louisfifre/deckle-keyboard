package local.apps.dictation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
 * The dictation keyboard: no keys, one bar under the field the user types in. Its microphone
 * starts the dictation of [RecordingService], which runs on its own: the dictation goes on when
 * the keyboard folds, when the user switches keyboard, leaves the app or locks the phone. While
 * it listens, the microphone becomes the stop button in the same place, the pause button shows
 * beside it, and the last words show in the middle. Nothing else: no duration, no level, no
 * word of state (the bar's look waits for the maintainer's drawings).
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
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        RecordingService.unwatch(watcher)
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        RecordingService.unwatch(watcher)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    @Composable
    private fun Bar() {
        val state = RecordingService.state.also { version }
        val words = RecordingService.lastWords.also { version }
        val listening = state == RecordingService.State.LISTENING || state == RecordingService.State.SUSPENDED
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            // The keyboard's window reaches to the bottom of the screen: the bar stays above what
            // Android draws there. With gestures, Android draws the buttons that fold the keyboard
            // and switch it inside this window, and announces their strip as a caption bar, not as
            // the navigation bar, which may then measure nothing: the system bars hold both.
            Row(
                Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))
                    .fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = ::otherKeyboard) {
                    Icon(painterResource(R.drawable.keyboard), stringResource(R.string.keyboard_back))
                }
                // The newest words stay in view: the line is cut at its start.
                Text(
                    if (state == RecordingService.State.IDLE) "" else words,
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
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
        }
    }

    /** Back to the keyboard used before; Android's list of keyboards when there is none. */
    private fun otherKeyboard() {
        if (!switchToPreviousInputMethod()) getSystemService(InputMethodManager::class.java).showInputMethodPicker()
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
        /** The tile's way: a window without content, which Android lets open the microphone. */
        fun startThroughActivity(service: android.content.Context) {
            Log.i(RecordingService.TAG, "dictation started through StartActivity")
            service.startActivity(Intent(service, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
