package local.apps.dictation

import android.content.Context

object Settings {

    class Switch(private val key: String, private val default: Boolean) {
        fun on(context: Context) = store(context).getBoolean(key, default)
        fun set(context: Context, on: Boolean) = store(context).edit().putBoolean(key, on).apply()
    }

    class Choice(private val key: String, private val default: Int, val values: List<Int>) {
        fun value(context: Context) = value(context, Profiles.active(context))
        fun value(context: Context, profile: String) = store(context).getInt(keyOf(profile), default)
        fun set(context: Context, value: Int) = store(context).edit().putInt(keyOf(Profiles.active(context)), value).apply()

        internal fun copy(context: Context, from: String, to: String) =
            store(context).edit().putInt(keyOf(to), value(context, from)).apply()

        internal fun remove(context: Context, profile: String) = store(context).edit().remove(keyOf(profile)).apply()

        private fun keyOf(profile: String) = if (profile == Profiles.FIRST) key else "$key/$profile"
    }

    val cut = Choice("sentence_end_ms", 1000, listOf(600, 1000, 2000))

    val paragraph = Choice("paragraph_ms", 5000, listOf(3000, 5000, 8000))

    val keepSound = Switch("keep_sound", false)

    object Profiles {
        const val FIRST = ""

        fun names(context: Context): List<String> =
            listOf(FIRST) + (store(context).getString("profiles", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList())

        fun active(context: Context): String =
            store(context).getString("profile", FIRST)?.takeIf { it in names(context) } ?: FIRST

        fun choose(context: Context, name: String) {
            store(context).edit().putString("profile", name).apply()
            EventLog.info("settings", "profile chosen, ${names(context).size} profiles")
        }

        fun add(context: Context, name: String): Boolean {
            val clean = name.trim()
            if (clean.isEmpty() || '\n' in clean || '/' in clean || clean in names(context)) return false
            val from = active(context)
            store(context).edit().putString("profiles", (names(context).drop(1) + clean).joinToString("\n")).apply()
            cut.copy(context, from, clean)
            paragraph.copy(context, from, clean)
            store(context).edit().putString("profile", clean).apply()
            EventLog.info("settings", "profile added, ${names(context).size} profiles")
            return true
        }

        fun remove(context: Context, name: String) {
            if (name == FIRST || name !in names(context)) return
            val wasActive = active(context) == name
            store(context).edit().putString("profiles", names(context).drop(1).filter { it != name }.joinToString("\n")).apply()
            cut.remove(context, name)
            paragraph.remove(context, name)
            if (wasActive) store(context).edit().putString("profile", FIRST).apply()
            EventLog.info("settings", "profile removed, ${names(context).size} profiles")
        }
    }

    private fun store(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
