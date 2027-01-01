package app.shuno.voice.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Process
import app.shuno.voice.core.TestInfoStore
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

data class RecordedAudio(
    val wavFile: File,
    val durationSecs: Double,
    val fellBehindLive: Boolean,
)

/**
 * High-priority microphone recorder (Section 8).
 * - Uses VOICE_RECOGNITION at 16 kHz mono 16-bit (falls back to 48 kHz + 3:1 decimation).
 * - Reads 100 ms chunks on an urgent-audio thread: updates RMS level, writes WAV, and enqueues
 *   320 ms (5,120-sample) chunks for live recognition.
 * - Never blocks on recognition: if live queue falls >10 s behind, pauses live feed while
 *   continuing to write lossless WAV audio.
 * - Monitors AudioRecordingCallback to detect when another app silences the microphone.
 */
class MicRecorder(
    private val context: Context,
    private val testInfoStore: TestInfoStore,
    private val onLevel: (Float) -> Unit = {},
    private val onSilencedChanged: (Boolean) -> Unit = {},
    private val onLiveBehind: () -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val livePausedBehind = AtomicBoolean(false)

    // >10 seconds of 320 ms chunks = 32 chunks
    val liveQueue: ArrayBlockingQueue<ShortArray> = ArrayBlockingQueue(MAX_LIVE_QUEUE_CHUNKS)

    private var recordThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var wavWriter: WavWriter? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    @SuppressLint("MissingPermission")
    fun start(outputWav: File) {
        if (!running.compareAndSet(false, true)) return
        paused.set(false)
        livePausedBehind.set(false)
        liveQueue.clear()

        val (record, actualRate) = openAudioRecord()
            ?: run {
                running.set(false)
                throw IllegalStateException("Could not initialize microphone AudioRecord")
            }

        audioRecord = record
        val writer = WavWriter(outputWav, TARGET_RATE)
        wavWriter = writer

        registerSilenceCallback(record.audioSessionId)
        testInfoStore.micState = "Recording (${actualRate}Hz)"

        record.startRecording()

        val thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val readSamples = actualRate / 10 // 100 ms
            val readBuf = ShortArray(readSamples)
            val liveAccum = ShortArray(LIVE_CHUNK_SAMPLES)
            var liveAccumPos = 0

            try {
                while (running.get()) {
                    val n = record.read(readBuf, 0, readSamples)
                    if (n <= 0) continue

                    if (paused.get()) {
                        onLevel(0f)
                        continue
                    }

                    val mono16k = if (actualRate == TARGET_RATE) {
                        if (n == readBuf.size) readBuf else readBuf.copyOf(n)
                    } else {
                        downsample3To1(readBuf, n)
                    }

                    // 1. Update meter level (0..1)
                    onLevel(computeRmsLevel(mono16k))

                    // 2. Always write lossless WAV (never lose audio)
                    writer.writeSamples(mono16k)

                    // 3. Feed 320 ms chunks to live recognition queue unless fallen >10 s behind
                    if (!livePausedBehind.get()) {
                        var offset = 0
                        while (offset < mono16k.size) {
                            val toCopy = minOf(LIVE_CHUNK_SAMPLES - liveAccumPos, mono16k.size - offset)
                            System.arraycopy(mono16k, offset, liveAccum, liveAccumPos, toCopy)
                            liveAccumPos += toCopy
                            offset += toCopy

                            if (liveAccumPos == LIVE_CHUNK_SAMPLES) {
                                val chunk = liveAccum.copyOf()
                                if (!liveQueue.offer(chunk)) {
                                    // Queue exceeded 10 s backlog -> pause live preview, keep recording
                                    liveQueue.clear()
                                    if (livePausedBehind.compareAndSet(false, true)) {
                                        onLiveBehind()
                                    }
                                }
                                liveAccumPos = 0
                            }
                        }
                    }
                }
                // Flush trailing partial chunk to live queue on clean stop
                if (!livePausedBehind.get() && liveAccumPos > 0) {
                    liveQueue.offer(liveAccum.copyOf(liveAccumPos))
                }
            } finally {
                try {
                    record.stop()
                } catch (_: Throwable) {
                }
                try {
                    record.release()
                } catch (_: Throwable) {
                }
                unregisterSilenceCallback()
                writer.close()
                onLevel(0f)
                testInfoStore.micState = "Closed"
            }
        }, "shuno-mic-capture")
        recordThread = thread
        thread.start()
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
    }

    fun stop(): RecordedAudio {
        running.set(false)
        try {
            recordThread?.join(3_000L)
        } catch (_: InterruptedException) {
        }
        recordThread = null
        audioRecord = null
        val w = wavWriter
        wavWriter = null
        testInfoStore.micState = "Closed"
        return RecordedAudio(
            wavFile = w?.file ?: throw IllegalStateException("Recorder was not started"),
            durationSecs = w.durationSecs,
            fellBehindLive = livePausedBehind.get(),
        )
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(): Pair<AudioRecord, Int>? {
        for (rate in intArrayOf(TARGET_RATE, FALLBACK_RATE)) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) continue
            val oneSecBytes = rate * 2
            val bufSize = maxOf(minBuf * 2, oneSecBytes)
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
            } catch (_: Throwable) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec to rate
            }
            rec?.release()
        }
        return null
    }

    private fun registerSilenceCallback(sessionId: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == sessionId }
                onSilencedChanged(mine?.isClientSilenced == true)
            }
        }
        recordingCallback = cb
        am.registerAudioRecordingCallback(cb, null)
    }

    private fun unregisterSilenceCallback() {
        val cb = recordingCallback ?: return
        recordingCallback = null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            am.unregisterAudioRecordingCallback(cb)
        } catch (_: Throwable) {
        }
    }

    private fun downsample3To1(src: ShortArray, count: Int): ShortArray {
        val outLen = count / 3
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val idx = i * 3
            val avg = (src[idx].toInt() + src[idx + 1].toInt() + src[idx + 2].toInt()) / 3
            out[i] = avg.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun computeRmsLevel(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in samples) {
            val f = s / 32768.0
            sumSq += f * f
        }
        val rms = sqrt(sumSq / samples.size)
        return (rms * 4.5).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val TARGET_RATE = 16_000
        private const val FALLBACK_RATE = 48_000
        const val LIVE_CHUNK_SAMPLES = 5_120 // 320 ms at 16 kHz
        private const val MAX_LIVE_QUEUE_CHUNKS = 32 // ~10.2 seconds
    }
}
