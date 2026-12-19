package local.apps.dictation

object Core {
    init {
        System.loadLibrary("dictation")
    }

    external fun start(dir: String, year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, sampleRate: Int): Long

    external fun path(handle: Long): String

    external fun append(handle: Long, sound: ByteArray, length: Int)

    external fun heardVoice(handle: Long): Boolean

    external fun level(handle: Long): Float

    external fun finish(handle: Long)

    external fun repair(dir: String, recording: String?)

    external fun modelFiles(): String

    external fun modelComplete(dir: String): Boolean

    external fun loadModel(library: String, dir: String, npu: Boolean, cache: String, threads: Int): Long

    external fun engine(model: Long): String

    external fun npuRefusal(model: Long): String

    external fun speed(model: Long): Double

    external fun freeModel(model: Long)

    external fun openTranscriber(sound: String, cutMs: Int, paragraphMs: Int): Long

    external fun holdsVoice(transcriber: Long): Boolean

    external fun step(transcriber: Long, model: Long, ended: Boolean): String

    external fun isWhole(transcriber: Long): Boolean

    external fun freeTranscriber(transcriber: Long)

    external fun untranscribed(dir: String, recording: String?): String

    external fun text(dir: String): String

    external fun saveText(sound: String, dir: String)

    external fun giveBack(dir: String): Int

    external fun clear(dir: String)

    external fun appendEvent(dir: String, line: String)

    external fun sealedEvents(dir: String, header: String): ByteArray

    external fun newer(latest: String, current: String): Boolean
}
