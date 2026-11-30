package local.apps.dictation

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** The takes kept on the phone: one WAV file each, named by the moment it started. */
class Takes(private val dir: File) {

    fun create(start: LocalDateTime): File {
        dir.mkdirs()
        return File(dir, PREFIX + start.format(NAME) + ".wav")
    }

    /** Every take, newest first. */
    fun list(): List<File> =
        (dir.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(".wav") } ?: emptyArray())
            .sortedByDescending { it.name }

    /** Closes every take the app stopped writing without closing it, all but [recording]. */
    fun repair(recording: File?) {
        list().filter { it != recording && !Wav.isClosed(it) }.forEach(Wav::close)
    }

    companion object {
        private const val PREFIX = "take-"
        private val NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")

        fun startOf(take: File): LocalDateTime =
            LocalDateTime.parse(take.name.removePrefix(PREFIX).removeSuffix(".wav"), NAME)
    }
}
