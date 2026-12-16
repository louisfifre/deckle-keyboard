package local.apps.dictation

import android.content.Context

object Settings {

    class Switch(private val key: String, private val default: Boolean) {
        fun on(context: Context) = store(context).getBoolean(key, default)
        fun set(context: Context, on: Boolean) = store(context).edit().putBoolean(key, on).apply()
    }

    class Choice(private val key: String, private val default: Int, val values: List<Int>) {
        fun value(context: Context) = store(context).getInt(key, default)
        fun set(context: Context, value: Int) = store(context).edit().putInt(key, value).apply()
    }

    val cut = Choice("sentence_end_ms", 1000, listOf(600, 1000, 2000))

    val paragraph = Choice("paragraph_ms", 5000, listOf(3000, 5000, 8000))

    val copyOnStop = Switch("copy_on_stop", true)

    val clearOnStart = Switch("clear_on_start", true)

    val keepSound = Switch("keep_sound", false)

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
