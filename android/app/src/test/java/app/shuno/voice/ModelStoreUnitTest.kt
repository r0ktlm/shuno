package app.shuno.voice

import app.shuno.voice.core.ModelStore
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelStoreUnitTest {
    @Test
    fun builtInModelsIncludeAllFourRequiredFiles() {
        assertEquals(4, ModelStore.BUILT_IN_MODELS.size)
        val names = ModelStore.BUILT_IN_MODELS.map { it.outputName }.toSet()
        assertEquals(setOf("bn.tzf", "en-ru-uk.tzf", "tinylid.bin", "silero_vad.onnx"), names)
    }
}
