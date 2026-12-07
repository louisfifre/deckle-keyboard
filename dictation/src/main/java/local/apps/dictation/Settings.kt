package local.apps.dictation

import android.content.Context

/**
 * The user's settings, each declared once here with its key and its default, kept in Android's
 * shared preferences.
 */
object Settings {

    class Switch(private val key: String, private val default: Boolean) {
        fun on(context: Context) = store(context).getBoolean(key, default)
        fun set(context: Context, on: Boolean) = store(context).edit().putBoolean(key, on).apply()
    }

    /** A dictation's text goes to the clipboard once it is whole. */
    val copyOnStop = Switch("copy_on_stop", true)

    /** The frame empties when a dictation starts; off, the texts pile up until cleared. */
    val clearOnStart = Switch("clear_on_start", true)

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
