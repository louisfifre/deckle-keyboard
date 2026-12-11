package local.apps.dictation

import android.content.Context

object Settings {

    class Switch(private val key: String, private val default: Boolean) {
        fun on(context: Context) = store(context).getBoolean(key, default)
        fun set(context: Context, on: Boolean) = store(context).edit().putBoolean(key, on).apply()
    }

    val copyOnStop = Switch("copy_on_stop", true)

    val clearOnStart = Switch("clear_on_start", true)

    val keepSound = Switch("keep_sound", false)

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
