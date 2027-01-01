package app.shuno.voice.core

import android.content.Context
import android.os.StatFs
import app.shuno.voice.ffi.ModelPaths
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

data class BuiltInModelSpec(
    val assetName: String,
    val outputName: String,
    val expectedUnpackedBytes: Long,
    val requiredInAssets: Boolean,
)

class InsufficientStorageException(val neededMb: Long) :
    Exception("Need at least $neededMb MB of free storage to unpack speech models.")

class ModelStore(private val context: Context) {

    companion object {
        val BUILT_IN_MODELS = listOf(
            BuiltInModelSpec("tinylid.bin.pack", "tinylid.bin", 4_443_098L, requiredInAssets = true),
            BuiltInModelSpec("silero_vad.onnx.pack", "silero_vad.onnx", 2_204_103L, requiredInAssets = true),
            // Bundled in debug builds for offline CI emulator tests; downloaded on-demand in QA/Release builds
            BuiltInModelSpec("bn.tzf.pack", "bn.tzf", 40_115_488L, requiredInAssets = false),
            BuiltInModelSpec("en-ru-uk.tzf.pack", "en-ru-uk.tzf", 38_257_705L, requiredInAssets = false),
        )
        private const val SAFETY_MARGIN_BYTES = 32L * 1024L * 1024L
    }

    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    private fun bundledAssetNames(): Set<String> = try {
        context.assets.list("models")?.toSet() ?: emptySet()
    } catch (_: Throwable) {
        emptySet()
    }

    fun areBuiltInModelsReady(): Boolean {
        val dir = modelsDir
        val assets = bundledAssetNames()
        return BUILT_IN_MODELS.all { spec ->
            if (!spec.requiredInAssets && spec.assetName !in assets) {
                true
            } else {
                val f = File(dir, spec.outputName)
                f.isFile && f.length() == spec.expectedUnpackedBytes
            }
        }
    }

    fun isBnInstalled(): Boolean {
        val f = File(modelsDir, "bn.tzf")
        return f.isFile && f.length() > 100_000L
    }

    fun isEnInstalled(): Boolean {
        val f = File(modelsDir, "en-ru-uk.tzf")
        return f.isFile && f.length() > 100_000L
    }

    fun isModeReady(mode: String): Boolean = when (mode) {
        "bn" -> isBnInstalled()
        "en" -> isEnInstalled()
        "smart" -> isBnInstalled() && isEnInstalled()
        else -> true
    }

    fun unpackBuiltInModels(onProgress: (Float, String) -> Unit = { _, _ -> }): Long {
        val t0 = System.nanoTime()
        val dir = modelsDir
        val assets = bundledAssetNames()

        val specsToUnpack = BUILT_IN_MODELS.filter { spec ->
            spec.requiredInAssets || spec.assetName in assets
        }

        val missingBytes = specsToUnpack.sumOf { spec ->
            val f = File(dir, spec.outputName)
            if (f.isFile && f.length() == spec.expectedUnpackedBytes) 0L else spec.expectedUnpackedBytes
        }

        if (missingBytes > 0L) {
            val available = StatFs(context.filesDir.absolutePath).availableBytes
            val required = missingBytes + SAFETY_MARGIN_BYTES
            if (available < required) {
                val shortfallMb = ((required - available) / (1024L * 1024L)).coerceAtLeast(1L)
                throw InsufficientStorageException(shortfallMb)
            }
        }

        val buf = ByteArray(64 * 1024)
        specsToUnpack.forEachIndexed { index, spec ->
            val dest = File(dir, spec.outputName)
            if (dest.isFile && dest.length() == spec.expectedUnpackedBytes) {
                onProgress((index + 1).toFloat() / specsToUnpack.size, spec.outputName)
                return@forEachIndexed
            }

            onProgress(index.toFloat() / specsToUnpack.size, spec.outputName)
            val tmp = File(dir, "${spec.outputName}.tmp")
            if (tmp.exists()) tmp.delete()

            var written = 0L
            context.assets.open("models/${spec.assetName}").use { raw ->
                GZIPInputStream(raw, 64 * 1024).use { gz ->
                    FileOutputStream(tmp).use { out ->
                        while (true) {
                            val n = gz.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            written += n
                        }
                        out.fd.sync()
                    }
                }
            }

            if (written != spec.expectedUnpackedBytes) {
                tmp.delete()
                throw IllegalStateException(
                    "Unpacked size mismatch for ${spec.outputName}: expected ${spec.expectedUnpackedBytes}, got $written"
                )
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.delete()
                throw IllegalStateException("Failed to rename ${tmp.name} to ${dest.name}")
            }
            onProgress((index + 1).toFloat() / specsToUnpack.size, spec.outputName)
        }

        return (System.nanoTime() - t0) / 1_000_000L
    }

    fun builtInModelPaths(): ModelPaths {
        val dir = modelsDir
        val bnFile = File(dir, "bn.tzf")
        val enFile = File(dir, "en-ru-uk.tzf")
        return ModelPaths(
            bn = bnFile.takeIf { it.isFile && it.length() > 100_000L }?.absolutePath,
            en = enFile.takeIf { it.isFile && it.length() > 100_000L }?.absolutePath,
            lid = File(dir, "tinylid.bin").absolutePath,
            vad = File(dir, "silero_vad.onnx").absolutePath,
        )
    }
}
