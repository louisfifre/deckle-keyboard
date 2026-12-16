package local.apps.dictation

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The update from the latest public release on GitHub: its APK, checked against its published
 * SHA-256, handed to Android's installer. Every call but [offered] and [install] is blocking.
 */
object Update {

    const val INSTALL_STATUS = "local.apps.dictation.INSTALL_STATUS"

    private const val LATEST = "https://api.github.com/repos/louisfifre/deckle-keyboard/releases/latest"
    private const val TIMEOUT_MS = 15_000

    class Release(val version: String, val apkUrl: String, val apkSize: Long, val shaUrl: String)

    /** The latest release with its APK and its checksum, or null when it cannot be read. */
    fun latest(): Release? = try {
        val json = JSONObject(open(LATEST, "application/vnd.github+json").inputStream.bufferedReader().use { it.readText() })
        val tag = json.getString("tag_name")
        val assets = json.getJSONArray("assets")
        val all = (0 until assets.length()).map { assets.getJSONObject(it) }
        val apk = all.firstOrNull { it.getString("name").endsWith(".apk") }
        val sha = all.firstOrNull { it.getString("name").endsWith(".apk.sha256") }
        if (apk == null || sha == null || apk.optLong("size") <= 0) {
            EventLog.warn("update", "release $tag found without its APK and checksum")
            null
        } else {
            EventLog.info("update", "release $tag found, APK ${apk.getLong("size")} bytes")
            Release(tag.removePrefix("dictation-v").removePrefix("v"), apk.getString("browser_download_url"), apk.getLong("size"), sha.getString("browser_download_url"))
        }
    } catch (e: Exception) {
        EventLog.warn("update", "latest release not read", e)
        null
    }

    /** A -Pchip build never offers an update: the published APK has no chip and would replace it. */
    fun offered(release: Release?): Boolean =
        !BuildConfig.CHIP && release != null && Core.newer(release.version, BuildConfig.VERSION_NAME)

    /** Downloads the APK of [release] and checks it against its checksum; reports the percent done. */
    fun download(context: Context, release: Release, progress: (Int) -> Unit): File {
        val folder = File(context.cacheDir, "update")
        folder.listFiles()?.forEach { it.delete() }
        folder.mkdirs()
        val apk = File(folder, "deckle-keyboard-${release.version}.apk")
        val started = SystemClock.elapsedRealtime()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            open(release.apkUrl).inputStream.use { input ->
                apk.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var shown = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        written += read
                        val percent = (written * 100 / release.apkSize).toInt().coerceAtMost(100)
                        if (percent != shown) { shown = percent; progress(percent) }
                    }
                }
            }
            EventLog.info("update", "APK downloaded: $written bytes in ${SystemClock.elapsedRealtime() - started} ms")
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val expected = open(release.shaUrl).inputStream.bufferedReader().use { it.readText() }.trim().substringBefore(' ').substringBefore('\t')
            if (!hash.equals(expected, ignoreCase = true)) throw IOException("the downloaded APK does not match its checksum")
            EventLog.info("update", "APK checksum matches")
            return apk
        } catch (e: Exception) {
            apk.delete()
            EventLog.error("update", "APK download failed after ${SystemClock.elapsedRealtime() - started} ms", e)
            throw e
        }
    }

    /** Hands [apk] to Android's installer, or first opens the setting that lets the app install. */
    fun install(activity: Activity, apk: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            EventLog.info("update", "install not allowed yet: unknown app sources setting opened")
            activity.runOnUiThread {
                activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            }
            return
        }
        val installer = activity.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(activity.packageName)
            setSize(apk.length())
        }
        val id = installer.createSession(params)
        EventLog.info("update", "install session $id created")
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("deckle-keyboard.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val status = PendingIntent.getActivity(
                activity,
                0,
                Intent(activity, MainActivity::class.java).setAction(INSTALL_STATUS),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(status.intentSender)
        }
        EventLog.info("update", "install session $id committed")
    }

    private fun open(url: String, accept: String? = null): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "deckle-keyboard")
        accept?.let { connection.setRequestProperty("Accept", it) }
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw IOException("HTTP $code from ${connection.url.host}")
        }
        return connection
    }
}
