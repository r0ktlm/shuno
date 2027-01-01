package app.shuno.voice.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Incremental 16-bit mono PCM WAV writer.
 * Updates the 44-byte RIFF header and syncs to disk every 5 seconds so a sudden
 * force-stop or crash still leaves a recoverable recording.
 */
class WavWriter(
    val file: File,
    val sampleRate: Int = 16_000,
) : AutoCloseable {

    private val raf: RandomAccessFile
    private var dataBytes: Long = 0L
    private var lastHeaderSyncMs: Long = System.currentTimeMillis()
    private var closed = false

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        raf.setLength(0L)
        raf.write(buildHeader(sampleRate, 0L))
    }

    @Synchronized
    fun writeSamples(samples: ShortArray, count: Int = samples.size) {
        if (closed || count <= 0) return
        val byteBuf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            byteBuf.putShort(samples[i])
        }
        raf.write(byteBuf.array())
        dataBytes += count * 2L

        val now = System.currentTimeMillis()
        if (now - lastHeaderSyncMs >= HEADER_SYNC_INTERVAL_MS) {
            updateHeaderAndSync()
            lastHeaderSyncMs = now
        }
    }

    @Synchronized
    fun updateHeaderAndSync() {
        if (closed) return
        val pos = raf.filePointer
        raf.seek(0L)
        raf.write(buildHeader(sampleRate, dataBytes))
        raf.seek(pos)
        raf.fd.sync()
    }

    val durationSecs: Double
        get() = dataBytes.toDouble() / (sampleRate * 2.0)

    @Synchronized
    override fun close() {
        if (closed) return
        updateHeaderAndSync()
        raf.close()
        closed = true
    }

    companion object {
        private const val HEADER_SYNC_INTERVAL_MS = 5_000L
        const val HEADER_BYTES = 44L

        fun buildHeader(sampleRate: Int, dataBytes: Long): ByteArray {
            val clampedData = dataBytes.coerceAtMost(0xFFFF_FFD0L).toInt()
            val riffSize = clampedData + 36
            val byteRate = sampleRate * 2
            val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("RIFF".toByteArray(Charsets.US_ASCII))
            buf.putInt(riffSize)
            buf.put("WAVE".toByteArray(Charsets.US_ASCII))
            buf.put("fmt ".toByteArray(Charsets.US_ASCII))
            buf.putInt(16) // PCM fmt chunk size
            buf.putShort(1) // PCM format
            buf.putShort(1) // mono
            buf.putInt(sampleRate)
            buf.putInt(byteRate)
            buf.putShort(2) // block align
            buf.putShort(16) // bits per sample
            buf.put("data".toByteArray(Charsets.US_ASCII))
            buf.putInt(clampedData)
            return buf.array()
        }

        /**
         * Repairs an unfinished WAV file header from its actual disk length.
         * Returns the repaired duration in milliseconds, or 0 if invalid.
         */
        fun repairHeaderIfNeeded(file: File, sampleRate: Int = 16_000): Long {
            if (!file.isFile || file.length() <= HEADER_BYTES) return 0L
            val actualDataBytes = (file.length() - HEADER_BYTES) and -2L // align to 2-byte sample
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0L)
                raf.write(buildHeader(sampleRate, actualDataBytes))
                raf.fd.sync()
            }
            return (actualDataBytes * 1000L) / (sampleRate * 2L)
        }
    }
}
