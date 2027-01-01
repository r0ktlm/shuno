package app.shuno.voice

import app.shuno.voice.audio.WavWriter
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class WavWriterUnitTest {
    @Test
    fun writesValidHeaderAndRepairsUnfinishedFile() {
        val tmp = File.createTempFile("shuno_wav_test_", ".wav")
        try {
            val samples = ShortArray(16_000) { (it % 1000).toShort() } // 1.0 s at 16 kHz
            WavWriter(tmp, 16_000).use { w ->
                w.writeSamples(samples)
                assertEquals(1.0, w.durationSecs, 0.001)
            }
            assertEquals(44L + 32_000L, tmp.length())

            // Simulate crash where header still says 0 bytes
            RandomAccessFile(tmp, "rw").use { raf ->
                raf.seek(0L)
                raf.write(WavWriter.buildHeader(16_000, 0L))
            }
            val repairedMs = WavWriter.repairHeaderIfNeeded(tmp, 16_000)
            assertEquals(1000L, repairedMs)
        } finally {
            tmp.delete()
        }
    }
}
