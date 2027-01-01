package app.shuno.voice.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.shuno.voice.ffi.resampleFile
import java.io.File
import java.nio.ByteOrder

class MediaDecodeException(val userMessageBn: String, val userMessageEn: String) : Exception(userMessageEn)

data class DecodedMedia(
    val wav16kFile: File,
    val durationMs: Long,
)

/**
 * Streaming MediaExtractor + MediaCodec decoder (Section 8).
 * Decodes mp3, m4a, wav, mp4, ogg/opus -> mono PCM WAV -> Rust windowed-sinc resampler -> 16 kHz mono WAV.
 * Never holds the whole file in memory.
 */
object MediaDecoder {

    fun decodeTo16kMonoWav(
        context: Context,
        sourceUri: Uri,
        outputWav16k: File,
        onProgress: (Float) -> Unit = {},
    ): DecodedMedia {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val tempRawWav = File(outputWav16k.parentFile, "${outputWav16k.nameWithoutExtension}_raw.wav")

        try {
            try {
                extractor.setDataSource(context, sourceUri, null)
            } catch (_: SecurityException) {
                throw MediaDecodeException(
                    "এই ফাইলটা সুরক্ষিত, খোলা যাচ্ছে না।",
                    "This file is protected and cannot be opened.",
                )
            } catch (_: Throwable) {
                throw MediaDecodeException(
                    "এই ফাইল ফরম্যাটটা সমর্থিত নয়।",
                    "This file format is not supported.",
                )
            }

            var audioTrack = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    inputFormat = fmt
                    break
                }
            }

            if (audioTrack < 0 || inputFormat == null) {
                throw MediaDecodeException(
                    "এই ফাইলে কোনো অডিও নেই।",
                    "This file has no audio track.",
                )
            }

            extractor.selectTrack(audioTrack)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val totalDurationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                1L
            }

            codec = try {
                MediaCodec.createDecoderByType(mime).also {
                    it.configure(inputFormat, null, null, 0)
                    it.start()
                }
            } catch (_: Throwable) {
                throw MediaDecodeException(
                    "এই অডিও ফরম্যাটটা ফোনে ডিকোড করা যাচ্ছে না।",
                    "This audio format is not supported on this phone.",
                )
            }

            var currentSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var currentChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var currentPcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var wavWriter: WavWriter? = null

            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false

            while (!outputEos) {
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val pts = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                            if (totalDurationUs > 1L && pts >= 0L) {
                                onProgress((pts.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 0.9f))
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            currentSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            currentChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            currentPcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            if (wavWriter == null) {
                                wavWriter = WavWriter(tempRawWav, currentSampleRate)
                            }
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val mono = mixToMono16(outBuf, currentChannels, currentPcmEncoding)
                            if (mono.isNotEmpty()) {
                                wavWriter.writeSamples(mono)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                }
            }

            wavWriter?.close()
            if (!tempRawWav.isFile || tempRawWav.length() <= WavWriter.HEADER_BYTES) {
                throw MediaDecodeException(
                    "ফাইল থেকে কোনো শব্দ পাওয়া যায়নি।",
                    "Could not decode any audio from this file.",
                )
            }

            // Resample to 16 kHz mono via Rust windowed-sinc resampler
            onProgress(0.95f)
            val durationMs = if (currentSampleRate == 16_000) {
                if (outputWav16k.exists()) outputWav16k.delete()
                tempRawWav.renameTo(outputWav16k)
                ((outputWav16k.length() - WavWriter.HEADER_BYTES) * 1000L) / 32_000L
            } else {
                val ms = resampleFile(tempRawWav.absolutePath, outputWav16k.absolutePath).toLong()
                tempRawWav.delete()
                ms
            }
            onProgress(1f)
            return DecodedMedia(outputWav16k, durationMs)
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
            if (tempRawWav.exists() && tempRawWav != outputWav16k) {
                tempRawWav.delete()
            }
        }
    }

    private fun mixToMono16(buf: java.nio.ByteBuffer, channels: Int, pcmEncoding: Int): ShortArray {
        val slice = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
        return if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val totalFloats = slice.remaining() / 4
            val frames = totalFloats / channels
            val out = ShortArray(frames)
            for (f in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) {
                    sum += slice.float
                }
                val avg = (sum / channels).coerceIn(-1f, 1f)
                out[f] = (avg * 32767f).toInt().toShort()
            }
            out
        } else {
            val totalShorts = slice.remaining() / 2
            val frames = totalShorts / channels
            val out = ShortArray(frames)
            for (f in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) {
                    sum += slice.short.toInt()
                }
                out[f] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            out
        }
    }
}
