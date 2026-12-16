package local.apps.dictation

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * The one hub every observation of the app goes through: to Logcat, and to the event log kept
 * on file by the core, written on its own thread. It holds lengths, counts, durations and
 * states, never what was said or copied.
 */
object EventLog {

    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS XXX")
    private val disk = Executors.newSingleThreadExecutor { Thread(it, "events") }

    @Volatile
    private var dir: File? = null

    /** Opens the log in the app's private folder; called first when the app starts. */
    fun start(context: Context) {
        dir = File(context.filesDir, "events")
        info("app", "header\n${header(context)}")
        val process = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        info("app", "process started: pid ${Process.myPid()}, importance ${importance(process.importance)}")
        val notifications = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        val battery = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        info(
            "app",
            "permissions: RECORD_AUDIO ${granted(context, Manifest.permission.RECORD_AUDIO)}, " +
                "POST_NOTIFICATIONS ${granted(context, Manifest.permission.POST_NOTIFICATIONS)}, " +
                "notifications enabled $notifications, ignoring battery optimizations $battery",
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            write(line("E", "crash", "uncaught in thread ${thread.name}", error))
            previous?.uncaughtException(thread, error)
        }
        exits(context)
    }

    /** What the log says of the app and the phone before its events, one fact per line. */
    fun header(context: Context): String {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return listOf(
            "app version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "chip build ${if (BuildConfig.CHIP) "yes" else "no"}",
            "manufacturer ${Build.MANUFACTURER}",
            "model ${Build.MODEL}",
            "device ${Build.DEVICE}",
            "soc manufacturer ${Build.SOC_MANUFACTURER}",
            "soc model ${Build.SOC_MODEL}",
            "android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})",
            "security patch ${Build.VERSION.SECURITY_PATCH}",
            "abis ${Build.SUPPORTED_ABIS.joinToString(",")}",
            "ram ${"%.1f".format(memory.totalMem / 1e9)} GB",
            "free storage ${"%.1f".format(context.filesDir.usableSpace / 1e9)} GB",
        ).joinToString("\n") { "header $it" }
    }

    fun info(source: String, message: String) = log(Log.INFO, "I", source, message, null)

    fun warn(source: String, message: String, error: Throwable? = null) = log(Log.WARN, "W", source, message, error)

    fun error(source: String, message: String, error: Throwable? = null) = log(Log.ERROR, "E", source, message, error)

    /** The name of the constant of [type] starting with [prefix] that holds [value], or the value itself. */
    fun constant(type: Class<*>, prefix: String, value: Int): String =
        type.fields.firstOrNull {
            it.name.startsWith(prefix) && it.type == Int::class.javaPrimitiveType && runCatching { it.getInt(null) == value }.getOrDefault(false)
        }?.name ?: "$value"

    private fun importance(value: Int) = constant(ActivityManager.RunningAppProcessInfo::class.java, "IMPORTANCE_", value)

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun log(priority: Int, level: String, source: String, message: String, error: Throwable?) {
        Log.println(priority, RecordingService.TAG, "$source: $message" + (error?.let { "\n" + Log.getStackTraceString(it) } ?: ""))
        val line = line(level, source, message, error)
        disk.execute { write(line) }
    }

    private fun line(level: String, source: String, message: String, error: Throwable?) =
        "${ZonedDateTime.now().format(time)} $level $source: $message" + (error?.let { " | " + it.stackTraceToString() } ?: "")

    private fun write(line: String) {
        val folder = dir ?: return
        try {
            Core.appendEvent(folder.path, line)
        } catch (e: Throwable) {
            Log.w(RecordingService.TAG, "event not written", e)
        }
    }

    /** Tells how the app's earlier processes ended, each once. */
    private fun exits(context: Context) {
        val store = context.getSharedPreferences("events", Context.MODE_PRIVATE)
        val last = store.getLong("last_exit", 0)
        val exits = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 0)
            .filter { it.timestamp > last }
            .sortedBy { it.timestamp }
        for (exit in exits) {
            val subReason = runCatching { ApplicationExitInfo::class.java.getMethod("getSubReason").invoke(exit) }.getOrNull()
            info(
                "exit",
                "process ended at ${ZonedDateTime.ofInstant(Instant.ofEpochMilli(exit.timestamp), ZoneId.systemDefault()).format(time)}: " +
                    "${constant(ApplicationExitInfo::class.java, "REASON_", exit.reason)}" +
                    (subReason?.let { ", sub reason $it" } ?: "") +
                    ", status ${exit.status}, importance ${importance(exit.importance)}" +
                    ", pss ${exit.pss / 1024} MB, rss ${exit.rss / 1024} MB, description ${exit.description}",
            )
        }
        exits.lastOrNull()?.let { store.edit().putLong("last_exit", it.timestamp).apply() }
    }
}
