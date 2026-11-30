package local.apps.dictation

import java.io.File
import java.time.LocalDateTime

/**
 * The Rust core of a take (library `dictation`): it writes, repairs and lists the WAV files.
 * Every method throws [java.io.IOException] when the disk refuses.
 */
object Core {
    init {
        System.loadLibrary("dictation")
    }

    /** Creates the take named by this moment in [dir] and writes its header; returns its handle, valid until [finish]. */
    external fun start(dir: String, year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long

    /** The path of the take behind [handle]. */
    external fun path(handle: Long): String

    /** Writes the first [length] bytes of [sound] at the end of the take. */
    external fun append(handle: Long, sound: ByteArray, length: Int)

    /** Writes the real length into the take's header and frees [handle]. */
    external fun finish(handle: Long)

    /** Closes every take in [dir] left open by a dead app, all but [recording]. */
    external fun repair(dir: String, recording: String?)

    /** One line per take in [dir], newest first: path, start (ISO) and seconds, separated by tabs. */
    external fun list(dir: String): String

    /** A take on disk: its [file], the moment it started and its length in whole seconds. */
    data class Take(val file: File, val start: LocalDateTime, val seconds: Long)

    /** Every take in [dir], newest first. */
    fun takes(dir: File): List<Take> =
        list(dir.path).lines().filter { it.isNotEmpty() }.map { line ->
            val (path, start, seconds) = line.split('\t')
            Take(File(path), LocalDateTime.parse(start), seconds.toLong())
        }
}
