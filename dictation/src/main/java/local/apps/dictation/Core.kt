package local.apps.dictation

/**
 * The Rust core (library `dictation`): it writes and repairs the WAV file that keeps a
 * dictation's sound until its text exists. Every method throws [java.io.IOException] when the
 * disk refuses.
 */
object Core {
    init {
        System.loadLibrary("dictation")
    }

    /**
     * Creates the file of the dictation started at this moment in [dir], with a header for
     * [sampleRate]; returns its handle, valid until [finish].
     */
    external fun start(dir: String, year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, sampleRate: Int): Long

    /** The path of the file behind [handle]. */
    external fun path(handle: Long): String

    /** Writes the first [length] bytes of [sound] at the end of the file. */
    external fun append(handle: Long, sound: ByteArray, length: Int)

    /** Writes the real length into the file's header and frees [handle]. */
    external fun finish(handle: Long)

    /** Closes every dictation's file in [dir] left open by a dead app, all but [recording]. */
    external fun repair(dir: String, recording: String?)
}
