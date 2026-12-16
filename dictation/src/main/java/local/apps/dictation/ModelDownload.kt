package local.apps.dictation

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File

/**
 * Fetches the speech model's files with Android's download manager: it goes on with the app
 * closed, resumes after a cut, and shows itself in the notifications. The files land in the
 * app's own folder of the shared storage, where the core reads them.
 */
object ModelDownload {

    private class Part(val path: String, val size: Long, val url: String)

    private fun parts(): List<Part> =
        Core.modelFiles().lines().filter { it.isNotBlank() }.map { line ->
            val (path, size, url) = line.split(' ')
            Part(path, size.toLong(), url)
        }

    /** The size of the whole model, in bytes. */
    fun total(): Long = parts().sumOf { it.size }

    private val told = HashMap<Long, String>()
    private val asked = HashMap<Long, Long>()
    private var startedAt = 0L

    /** Asks for every file that is missing or not at its size. */
    fun start(context: Context) {
        val manager = context.getSystemService(DownloadManager::class.java)
        val dir = RecordingService.model(context)
        val missing = parts().filter { File(dir, it.path).length() != it.size }
        EventLog.info("download", "asked: ${missing.size} files, ${missing.sumOf { it.size } / 1_000_000} MB of ${total() / 1_000_000} MB")
        synchronized(this) { startedAt = SystemClock.elapsedRealtime() }
        // The small files first: queued behind the 1.2 GB encoder, they waited on the emulator.
        for (part in parts().sortedBy { it.size }) {
            val file = File(dir, part.path)
            if (file.length() == part.size) continue
            file.delete()
            file.parentFile?.mkdirs()
            val id = manager.enqueue(
                DownloadManager.Request(Uri.parse(part.url))
                    .setDestinationInExternalFilesDir(context, null, "model/${part.path}")
                    .setTitle(context.getString(R.string.model_download_title))
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            )
            synchronized(this) { asked[id] = SystemClock.elapsedRealtime() }
        }
    }

    /**
     * The bytes of the model on the phone while a download runs; null when none runs. The
     * download manager gives a file its whole size as soon as it starts, so a file counts only
     * once its download is done. A failed download is removed with its file, so that the button
     * offers it again.
     */
    fun progress(context: Context): Progress? {
        val manager = context.getSystemService(DownloadManager::class.java)
        val received = HashMap<String, Long>()
        var running = false
        var waiting: Int? = null
        manager.query(DownloadManager.Query()).use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val uri = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val reason = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val bytes = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            while (cursor.moveToNext()) {
                tell(cursor.getLong(id), cursor.getString(uri), cursor.getInt(status), cursor.getInt(reason))
                when (cursor.getInt(status)) {
                    DownloadManager.STATUS_FAILED -> manager.remove(cursor.getLong(id))
                    DownloadManager.STATUS_SUCCESSFUL -> {}
                    else -> {
                        received[cursor.getString(uri)] = cursor.getLong(bytes)
                        when (cursor.getInt(status)) {
                            DownloadManager.STATUS_RUNNING -> running = true
                            DownloadManager.STATUS_PENDING -> waiting = waiting ?: R.string.model_waiting_turn
                            else -> waiting = waiting ?: when (cursor.getInt(reason)) {
                                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> R.string.model_waiting_wifi
                                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> R.string.model_waiting_network
                                DownloadManager.PAUSED_WAITING_TO_RETRY -> R.string.model_waiting_retry
                                else -> R.string.model_waiting_paused
                            }
                        }
                    }
                }
            }
        }
        if (received.isEmpty()) {
            synchronized(this) {
                if (startedAt != 0L) EventLog.info("download", "ended after ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s, model complete ${Core.modelComplete(RecordingService.model(context).path)}")
                startedAt = 0L
            }
            return null
        }
        val dir = RecordingService.model(context)
        val bytes = parts().sumOf { part ->
            received[part.url] ?: if (File(dir, part.path).length() == part.size) part.size else 0L
        }
        return Progress(bytes, if (running) null else waiting)
    }

    private fun tell(id: Long, url: String, status: Int, reason: Int) = synchronized(this) {
        val name = EventLog.constant(DownloadManager::class.java, "STATUS_", status) + when (status) {
            DownloadManager.STATUS_PAUSED -> ", " + EventLog.constant(DownloadManager::class.java, "PAUSED_", reason)
            DownloadManager.STATUS_FAILED -> ", " + EventLog.constant(DownloadManager::class.java, "ERROR_", reason)
            else -> ""
        }
        val before = told.put(id, name)
        if (before == name || (before == null && status == DownloadManager.STATUS_SUCCESSFUL && id !in asked)) return@synchronized
        val file = parts().firstOrNull { it.url == url }?.path ?: "unknown file"
        val took = asked[id]?.takeIf { status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED }
            ?.let { " after ${(SystemClock.elapsedRealtime() - it) / 1000} s" } ?: ""
        if (status == DownloadManager.STATUS_FAILED) EventLog.error("download", "$file: $name$took")
        else EventLog.info("download", "$file: $name$took")
    }

    class Progress(val bytes: Long, val waiting: Int?)

    /** Whether the model is whole on the phone and no download is still writing it. */
    fun ready(context: Context): Boolean =
        Core.modelComplete(RecordingService.model(context).path) && progress(context) == null
}
