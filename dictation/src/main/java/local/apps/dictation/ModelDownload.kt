package local.apps.dictation

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File

object ModelDownload {

    private class Part(val path: String, val size: Long, val url: String)

    private fun parts(): List<Part> =
        Core.modelFiles().lines().filter { it.isNotBlank() }.map { line ->
            val (path, size, url) = line.split(' ')
            Part(path, size.toLong(), url)
        }

    fun total(): Long = parts().sumOf { it.size }

    fun start(context: Context) {
        val manager = context.getSystemService(DownloadManager::class.java)
        val dir = RecordingService.model(context)
        for (part in parts().sortedBy { it.size }) {
            val file = File(dir, part.path)
            if (file.length() == part.size) continue
            file.delete()
            file.parentFile?.mkdirs()
            manager.enqueue(
                DownloadManager.Request(Uri.parse(part.url))
                    .setDestinationInExternalFilesDir(context, null, "model/${part.path}")
                    .setTitle(context.getString(R.string.model_download_title))
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            )
        }
    }

    /** The download manager gives a file its whole size as soon as it starts, so a file counts only once its download is done. */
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
        if (received.isEmpty()) return null
        val dir = RecordingService.model(context)
        val bytes = parts().sumOf { part ->
            received[part.url] ?: if (File(dir, part.path).length() == part.size) part.size else 0L
        }
        return Progress(bytes, if (running) null else waiting)
    }

    class Progress(val bytes: Long, val waiting: Int?)

    fun ready(context: Context): Boolean =
        Core.modelComplete(RecordingService.model(context).path) && progress(context) == null
}
