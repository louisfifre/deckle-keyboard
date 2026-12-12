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

    class Choice(private val key: String, private val default: Int, val values: List<Int>) {
        fun value(context: Context) = store(context).getInt(key, default)
        fun set(context: Context, value: Int) = store(context).edit().putInt(key, value).apply()
    }

    /**
     * The silence, in milliseconds, that ends a sentence: its text comes that much sooner, and a
     * hesitation that long splits it. Deckle waits 2 s; the phone waits 1 s unless told, since its
     * AI chip makes a text in about a second.
     */
    val sentenceEnd = Choice("sentence_end_ms", 1000, listOf(600, 1000, 2000))

    /** A dictation's text goes to the clipboard once it is whole. */
    val copyOnStop = Switch("copy_on_stop", true)

    /** The frame empties when a dictation starts; off, the texts pile up until cleared. */
    val clearOnStart = Switch("clear_on_start", true)

    /**
     * Each dictation's sound and journal are copied to the app's folder of the shared storage once
     * its text is whole, and stay there: the sound the tests of the cutting and of the speech model
     * are run on. Off by default: the app keeps no sound once its text is given back.
     */
    val keepSound = Switch("keep_sound", false)

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
