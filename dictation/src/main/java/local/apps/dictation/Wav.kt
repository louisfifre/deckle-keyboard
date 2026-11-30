package local.apps.dictation

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A WAV file of 16 kHz, 16-bit, mono sound: the form speech models read.
 *
 * The file is written as the sound comes, so its header cannot know the length
 * yet. [close] writes the real length into the header once the take ends, or
 * later, on a take whose end the app never saw.
 */
object Wav {
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_SAMPLE = 2
    const val HEADER_SIZE = 44

    fun header(dataSize: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((36 + dataSize).toInt())
        b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16)
        b.putShort(1) // PCM
        b.putShort(1) // mono
        b.putInt(SAMPLE_RATE)
        b.putInt(SAMPLE_RATE * BYTES_PER_SAMPLE)
        b.putShort(BYTES_PER_SAMPLE.toShort())
        b.putShort(16)
        b.put("data".toByteArray()).putInt(dataSize.toInt())
        return b.array()
    }

    /** Writes into the header the length of the sound the file holds. */
    fun close(file: File) {
        RandomAccessFile(file, "rw").use { f ->
            // A take cut mid-sample keeps every whole sample before the cut.
            val dataSize = (f.length() - HEADER_SIZE).coerceAtLeast(0) and -2L
            f.setLength(HEADER_SIZE + dataSize)
            f.seek(0)
            f.write(header(dataSize))
        }
    }

    /** Whether the header already carries the length of the sound in the file. */
    fun isClosed(file: File): Boolean {
        RandomAccessFile(file, "r").use { f ->
            if (f.length() < HEADER_SIZE) return false
            f.seek(40)
            val field = ByteArray(4)
            f.readFully(field)
            val dataSize = ByteBuffer.wrap(field).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            return dataSize == f.length() - HEADER_SIZE
        }
    }

    fun durationSeconds(file: File): Long =
        (file.length() - HEADER_SIZE).coerceAtLeast(0) / (SAMPLE_RATE * BYTES_PER_SAMPLE)
}
