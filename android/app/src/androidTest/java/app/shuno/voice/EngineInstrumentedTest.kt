package app.shuno.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.shuno.voice.core.EngineHost
import app.shuno.voice.core.ModelStore
import app.shuno.voice.core.TestInfoStore
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.engineVersion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class EngineInstrumentedTest {

    @Test
    fun unpackModelsAndTranscribeMixedWavOffline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(10u, engineVersion())

        val modelStore = ModelStore(context)
        val testInfo = TestInfoStore(context)
        val host = EngineHost(context, modelStore, testInfo)

        host.ensureReady()
        assertTrue("Built-in models must be unpacked", modelStore.areBuiltInModelsReady())

        val wav = File(context.cacheDir, "test_sample_mixed.wav")
        context.assets.open("test/sample_mixed.wav").use { input ->
            FileOutputStream(wav).use { fos -> input.copyTo(fos) }
        }
        val durSecs = ((wav.length() - 44L).coerceAtLeast(0L)) / 32_000.0

        val result = host.transcribeWav(
            wavPath = wav.absolutePath,
            audioDurationSecs = durSecs,
            mode = LanguageMode.Smart,
        )

        assertTrue("Expected recognized words, got empty", result.words.isNotEmpty())
        assertTrue(
            "Expected Bangla script in mixed transcript: ${result.text}",
            result.text.any { it in '\u0980'..'\u09FF' },
        )
        assertTrue(
            "Expected English letters in mixed transcript: ${result.text}",
            result.text.any { it in 'a'..'z' || it in 'A'..'Z' },
        )

        // Timestamps must be monotonic
        var prevStart = 0u
        for (w in result.words) {
            assertTrue("Timestamps must not go backwards", w.startMs >= prevStart)
            prevStart = w.startMs
        }
    }
}
