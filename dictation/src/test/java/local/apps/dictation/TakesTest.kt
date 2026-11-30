package local.apps.dictation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime

class TakesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val oneSecond = Wav.SAMPLE_RATE * Wav.BYTES_PER_SAMPLE

    /** Writes a take the way the recording service does, without closing it. */
    private fun writeOpen(take: File, soundBytes: Int) {
        FileOutputStream(take).use { out ->
            out.write(Wav.header(0))
            out.write(ByteArray(soundBytes) { it.toByte() })
        }
    }

    @Test
    fun `a take the app never closed is closed with all its sound`() {
        val takes = Takes(folder.root)
        val take = takes.create(LocalDateTime.of(2026, 11, 30, 9, 0, 0))
        writeOpen(take, 3 * oneSecond)
        assertFalse(Wav.isClosed(take))

        takes.repair(recording = null)

        assertTrue(Wav.isClosed(take))
        assertEquals(3L, Wav.durationSeconds(take))
        assertArrayEquals(Wav.header(3L * oneSecond), take.readBytes().copyOf(Wav.HEADER_SIZE))
    }

    @Test
    fun `the take being recorded is left as it is`() {
        val takes = Takes(folder.root)
        val take = takes.create(LocalDateTime.of(2026, 11, 30, 9, 0, 0))
        writeOpen(take, oneSecond)

        takes.repair(recording = take)

        assertFalse(Wav.isClosed(take))
    }

    @Test
    fun `a take cut in the middle of a sample keeps every whole sample`() {
        val take = File(folder.root, "take-2026-11-30T09-00-00.wav")
        writeOpen(take, oneSecond + 1)

        Wav.close(take)

        assertEquals(Wav.HEADER_SIZE + oneSecond.toLong(), take.length())
        assertTrue(Wav.isClosed(take))
    }

    @Test
    fun `takes are listed newest first, with the moment each started`() {
        val takes = Takes(folder.root)
        val older = LocalDateTime.of(2026, 11, 29, 23, 59, 59)
        val newer = LocalDateTime.of(2026, 11, 30, 8, 0, 0)
        writeOpen(takes.create(older), 0)
        writeOpen(takes.create(newer), 0)
        File(folder.root, "something-else.wav").writeText("")

        val listed = takes.list()

        assertEquals(listOf(newer, older), listed.map(Takes::startOf))
    }
}
