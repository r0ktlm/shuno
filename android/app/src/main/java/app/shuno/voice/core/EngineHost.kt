package app.shuno.voice.core

import android.content.Context
import app.shuno.voice.ffi.Engine
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.WordOut
import app.shuno.voice.ffi.engineVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class TranscriptionResult(
    val words: List<WordOut>,
    val text: String,
    val elapsedMs: Long,
    val speedX: Double,
)

class EngineHost(
    private val context: Context,
    private val modelStore: ModelStore,
    private val testInfo: TestInfoStore,
) {
    private val mutex = Mutex()
    private var engine: Engine? = null

    suspend fun ensureReady(onUnpackProgress: (Float, String) -> Unit = { _, _ -> }): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val ver = engineVersion().toInt()
                testInfo.engineVersion = ver

                if (!modelStore.areBuiltInModelsReady()) {
                    testInfo.modelUnpackMs = modelStore.unpackBuiltInModels(onUnpackProgress)
                }

                if (engine == null) {
                    val t0 = System.nanoTime()
                    engine = Engine(modelStore.builtInModelPaths(), testInfo.keepTwoModels())
                    testInfo.modelLoadMs = (System.nanoTime() - t0) / 1_000_000L
                }
                ver
            }
        }

    suspend fun transcribeWav(
        wavPath: String,
        audioDurationSecs: Double,
        mode: LanguageMode = LanguageMode.Smart,
        phrases: List<String> = emptyList(),
        onProgress: (Float) -> Unit = {},
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        ensureReady()
        val eng = mutex.withLock {
            engine ?: throw IllegalStateException("Engine not initialized")
        }
        val t0 = System.nanoTime()
        val job = eng.startJob(wavPath, mode, phrases)
        try {
            var finalWords: List<WordOut> = emptyList()
            while (true) {
                val upd = mutex.withLock { job.runStep() }
                onProgress(upd.progress)
                if (upd.done) {
                    finalWords = upd.newWords
                    break
                }
            }
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            val elapsedSecs = elapsedMs / 1000.0
            val speedX = if (audioDurationSecs > 0.0) audioDurationSecs / elapsedSecs else 0.0
            testInfo.lastAudioSecs = audioDurationSecs
            testInfo.lastSpeedX = speedX
            if (testInfo.modelLoadMs == 0L) {
                testInfo.modelLoadMs = elapsedMs
            }

            TranscriptionResult(
                words = finalWords,
                text = joinWords(finalWords),
                elapsedMs = elapsedMs,
                speedX = speedX,
            )
        } finally {
            job.close()
        }
    }

    fun unloadModels() {
        engine?.unloadModels()
    }

    companion object {
        fun joinWords(words: List<WordOut>): String = buildString {
            words.forEachIndexed { idx, w ->
                if (idx > 0) {
                    if (w.paragraphBefore) append("\n\n")
                    else if (!w.noSpaceBefore) append(' ')
                }
                append(w.text)
            }
        }
    }
}
