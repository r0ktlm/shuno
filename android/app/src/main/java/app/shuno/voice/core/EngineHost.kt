package app.shuno.voice.core

import android.content.Context
import app.shuno.voice.ffi.Engine
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.LiveSession
import app.shuno.voice.ffi.LiveUpdate
import app.shuno.voice.ffi.NumberStyle
import app.shuno.voice.ffi.ReplacementRule
import app.shuno.voice.ffi.WordOut
import app.shuno.voice.ffi.engineVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class TranscriptionResult(
    val words: List<WordOut>,
    val text: String,
    val elapsedMs: Long,
    val speedX: Double,
)

class LiveHandle internal constructor(
    private val session: LiveSession,
    private val mutex: Mutex,
    private val onTouch: () -> Unit,
) {
    suspend fun push(pcm16: ShortArray): LiveUpdate = withContext(Dispatchers.IO) {
        onTouch()
        mutex.withLock {
            session.push(pcm16.asList())
        }
    }

    suspend fun finish(): LiveUpdate = withContext(Dispatchers.IO) {
        onTouch()
        try {
            mutex.withLock {
                session.finish()
            }
        } finally {
            session.close()
        }
    }
}

class EngineHost(
    private val context: Context,
    private val modelStore: ModelStore,
    private val testInfo: TestInfoStore,
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: Engine? = null
    private var idleUnloadJob: Job? = null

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
                scheduleIdleUnload()
                ver
            }
        }

    suspend fun startLive(
        mode: LanguageMode = LanguageMode.Smart,
        phrases: List<String> = emptyList(),
    ): LiveHandle = withContext(Dispatchers.IO) {
        ensureReady()
        val session = mutex.withLock {
            cancelIdleUnload()
            val eng = engine ?: throw IllegalStateException("Engine not initialized")
            eng.startLive(mode, phrases)
        }
        LiveHandle(session, mutex) { scheduleIdleUnload() }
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
            cancelIdleUnload()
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

            TranscriptionResult(
                words = finalWords,
                text = joinWords(finalWords),
                elapsedMs = elapsedMs,
                speedX = speedX,
            )
        } finally {
            job.close()
            scheduleIdleUnload()
        }
    }

    fun unloadModels() {
        cancelIdleUnload()
        engine?.unloadModels()
    }

    /**
     * Re-initializes the Rust Engine with updated ModelPaths (called after downloading/removing bn or en packs).
     */
    suspend fun refreshEngine() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cancelIdleUnload()
            engine?.unloadModels()
            engine?.close()
            engine = null
            if (!modelStore.areBuiltInModelsReady()) {
                testInfo.modelUnpackMs = modelStore.unpackBuiltInModels()
            }
            val t0 = System.nanoTime()
            engine = Engine(modelStore.builtInModelPaths(), testInfo.keepTwoModels())
            testInfo.modelLoadMs = (System.nanoTime() - t0) / 1_000_000L
            scheduleIdleUnload()
        }
    }

    suspend fun applyCleaningOptions(
        numberStyle: String,
        replacements: List<Pair<String, String>>,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val eng = engine ?: return@withLock
            val style = when (numberStyle) {
                "bangla" -> NumberStyle.BANGLA_DIGITS
                "english" -> NumberStyle.ENGLISH_DIGITS
                else -> NumberStyle.AS_HEARD
            }
            eng.setNumberStyle(style)
            eng.setReplacements(replacements.map { (f, t) -> ReplacementRule(f, t) })
        }
    }

    private fun cancelIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            mutex.withLock {
                engine?.unloadModels()
            }
        }
    }

    companion object {
        private const val IDLE_UNLOAD_MS = 120_000L // 2 idle minutes (Section 6.4)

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
