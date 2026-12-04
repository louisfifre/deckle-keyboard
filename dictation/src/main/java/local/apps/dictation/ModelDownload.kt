package local.apps.dictation

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Fetches the speech model's files with Android's download manager: it goes on with the app
 * closed, resumes after a cut, and shows itself in the notifications. The files land in the
 * app's own folder of the shared storage, where the core reads them.
 */
object ModelDownload {

    private class Part(val path: String, val size: Long)

    private fun parts(): List<Part> =
        Core.modelFiles().lines().filter { it.isNotBlank() }.map { line ->
            val (path, size) = line.split(' ')
            Part(path, size.toLong())
        }

    /** The size of the whole model, in bytes. */
    fun total(): Long = parts().sumOf { it.size }

    /** Asks for every file that is missing or not at its size. */
    fun start(context: Context) {
        val manager = context.getSystemService(DownloadManager::class.java)
        val dir = RecordingService.model(context)
        // The small files first: queued behind the 1.2 GB encoder, they waited on the emulator.
        for (part in parts().sortedBy { it.size }) {
            val file = File(dir, part.path)
            if (file.length() == part.size) continue
            file.delete()
            file.parentFile?.mkdirs()
            manager.enqueue(
                DownloadManager.Request(Uri.parse("${Core.modelUrl()}/${part.path}"))
                    .setDestinationInExternalFilesDir(context, null, "model/${part.path}")
                    .setTitle(context.getString(R.string.model_download_title))
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            )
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
            received["${Core.modelUrl()}/${part.path}"] ?: if (File(dir, part.path).length() == part.size) part.size else 0L
        }
        return Progress(bytes, if (running) null else waiting)
    }

    class Progress(val bytes: Long, val waiting: Int?)

    /** Whether the model is whole on the phone and no download is still writing it. */
    fun ready(context: Context): Boolean =
        Core.modelComplete(RecordingService.model(context).path) && progress(context) == null
}
