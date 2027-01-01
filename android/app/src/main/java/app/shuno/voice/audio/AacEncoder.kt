package app.shuno.voice.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs

/**
 * Converts a 16 kHz mono 16-bit PCM WAV file into AAC .m4a (mono, 48 kbps)
 * and verifies output duration before allowing the caller to delete the source WAV.
 */
object AacEncoder {
    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BIT_RATE = 48_000

    fun convertWavToM4a(wavFile: File, outM4a: File, expectedDurationMs: Long): Boolean {
        if (!wavFile.isFile || wavFile.length() <= WavWriter.HEADER_BYTES) return false
        val tmp = File(outM4a.parentFile, "${outM4a.name}.tmp")
        if (tmp.exists()) tmp.delete()

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            FileInputStream(wavFile).use { fis ->
                // Skip 44-byte WAV header
                var skipped = 0L
                while (skipped < WavWriter.HEADER_BYTES) {
                    val s = fis.skip(WavWriter.HEADER_BYTES - skipped)
                    if (s <= 0) break
                    skipped += s
                }

                val readChunk = ByteArray(4096)
                var inputDone = false
                var outputDone = false
                var totalBytesRead = 0L

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val maxRead = minOf(readChunk.size, inBuf.capacity())
                            val n = fis.read(readChunk, 0, maxRead)
                            if (n <= 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(readChunk, 0, n)
                                val ptsUs = (totalBytesRead * 1_000_000L) / (SAMPLE_RATE * 2L)
                                totalBytesRead += n
                                codec.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if (bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            if (muxerStarted) muxer.stop()
            muxer.release()
            muxer = null
            codec.stop()
            codec.release()
            codec = null

            // Verify duration before replacing WAV
            val verifiedMs = readDurationMs(tmp)
            val ok = verifiedMs > 0 && (expectedDurationMs <= 1_500L || abs(verifiedMs - expectedDurationMs) < maxOf(2_000L, expectedDurationMs / 10))
            if (!ok) {
                tmp.delete()
                return false
            }
            if (outM4a.exists()) outM4a.delete()
            return tmp.renameTo(outM4a)
        } catch (_: Throwable) {
            tmp.delete()
            return false
        } finally {
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Throwable) {
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            retriever.release()
        }
    }
}
