package local.apps.dictation

/**
 * The Rust core (library `dictation`): it writes and repairs the WAV file that keeps a
 * dictation's sound until its text exists, makes that text with the speech model, and says what
 * to show. Every method that touches the disk or the model throws [java.io.IOException] when it fails.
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

    external fun heardVoice(handle: Long): Boolean

    /** The voice level to show now, from 0 (silence) to 1. */
    external fun level(handle: Long): Float

    /** Writes the real length into the file's header and frees [handle]. */
    external fun finish(handle: Long)

    /** Closes every dictation's file in [dir] left open by a dead app, all but [recording]. */
    external fun repair(dir: String, recording: String?)

    /** The speech model's files, one per line: "<path in the model folder> <size in bytes> <url>". */
    external fun modelFiles(): String

    /** Whether every file of the model is in [dir] at its size. */
    external fun modelComplete(dir: String): Boolean

    /**
     * Loads the model in [dir] with ONNX Runtime's [library]. With [npu], its encoder goes on the
     * AI chip first, compiled once into [cache]; when the chip refuses, it runs on the processor.
     * Returns its handle, valid until [freeModel].
     */
    external fun loadModel(library: String, dir: String, npu: Boolean, cache: String, threads: Int): Long

    /** "npu" or "processor": where the encoder runs. */
    external fun engine(model: Long): String

    /** Why the AI chip was asked for and refused; empty when it was not. */
    external fun npuRefusal(model: Long): String

    /** Seconds of speech transcribed per second of work so far; 0 before the first. */
    external fun speed(model: Long): Double

    external fun freeModel(model: Long)

    /**
     * Opens the text of the dictation whose sound is [sound], where its journal stops. An
     * utterance ends after [cutMs] of silence, and the voice resuming after [paragraphMs] starts a paragraph.
     */
    external fun openTranscriber(sound: String, cutMs: Int, paragraphMs: Int): Long

    /** Whether words were heard that have no text yet: their utterance has not ended. */
    external fun holdsVoice(transcriber: Long): Boolean

    /** Transcribes the sound written since the last step; [ended] says the sound is complete. Returns the text added. */
    external fun step(transcriber: Long, model: Long, ended: Boolean): String

    /** Whether the text of the whole dictation is made. */
    external fun isWhole(transcriber: Long): Boolean

    external fun freeTranscriber(transcriber: Long)

    /** The sounds in [dir] whose text is not whole, oldest first, one per line, all but [recording]. */
    external fun untranscribed(dir: String, recording: String?): String

    /** The text of every dictation kept in [dir], oldest first, one paragraph each. */
    external fun text(dir: String): String

    /** The text was copied: the sounds whose text is whole go. Returns how many went. */
    external fun giveBack(dir: String): Int

    /** The frame empties: every dictation whose text is whole leaves; the others stay until their text is made. */
    external fun clear(dir: String)

    /** Appends [line] to the event log in [dir], which keeps two files of at most 1 MiB. */
    external fun appendEvent(dir: String, line: String)

    /** [header] then the whole event log of [dir], sealed with age to the maintainer's key. */
    external fun sealedEvents(dir: String, header: String): ByteArray

    /** Whether the release version [latest] is newer than [current]; false when either does not parse. */
    external fun newer(latest: String, current: String): Boolean
}
