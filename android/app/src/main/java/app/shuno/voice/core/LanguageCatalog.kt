package app.shuno.voice.core

import android.content.Context
import app.shuno.voice.data.DownloadEntity
import app.shuno.voice.data.ShunoDao
import app.shuno.voice.ffi.Engine
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.ModelPaths
import app.shuno.voice.ffi.engineVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

@Serializable
data class CatalogEntry(
    val languages: List<String>,
    val model: String,
    val version: Int,
)

data class LanguagePackInfo(
    val fileName: String,
    val url: String,
    val version: Int,
    val languages: List<String>,
    val isBuiltIn: Boolean,
    val isInstalled: Boolean,
    val installedSizeBytes: Long,
)

/**
 * Manages TinyASR's extra language catalog (Section 7):
 * - Ships offline copy in assets/models_catalog.json
 * - Applies TinyASR's version rule: highest version <= engineVersion()
 * - Supports HTTP Range resumable downloads, unpack + load test verification, and safe deletion
 * - Never allows deleting bn, en, tinylid, or silero_vad
 */
class LanguageCatalog(
    private val context: Context,
    private val modelStore: ModelStore,
    private val dao: ShunoDao,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun loadOfflineCatalog(): List<LanguagePackInfo> {
        val raw = context.assets.open("models_catalog.json").bufferedReader().use { it.readText() }
        val entries = json.decodeFromString<List<CatalogEntry>>(raw)
        val ver = try {
            engineVersion().toInt()
        } catch (_: Throwable) {
            10
        }
        return filterByVersionRule(entries, ver)
    }

    fun filterByVersionRule(entries: List<CatalogEntry>, maxEngineVersion: Int): List<LanguagePackInfo> {
        // Keep only speech models (skip tinylid, tinypar, silero-vad) with version <= maxEngineVersion
        val bestByLang = mutableMapOf<String, CatalogEntry>()
        for (e in entries) {
            if (e.version > maxEngineVersion) continue
            if (e.languages.any { it in SYSTEM_ENTRIES }) continue
            for (code in e.languages) {
                val prev = bestByLang[code]
                if (prev == null || e.version > prev.version) {
                    bestByLang[code] = e
                }
            }
        }

        // Deduplicate by model file name so multi-language packs appear once
        val byFile = linkedMapOf<String, CatalogEntry>()
        for (e in bestByLang.values) {
            val fname = e.model.substringAfterLast('/').removeSuffix(".gz")
            if (fname !in byFile) {
                byFile[fname] = e
            }
        }

        val dir = modelStore.modelsDir
        return byFile.map { (fname, entry) ->
            val builtIn = fname in BUILT_IN_PROTECTED
            val file = File(dir, fname)
            val installed = builtIn || (file.isFile && file.length() > 100_000L)
            LanguagePackInfo(
                fileName = fname,
                url = entry.model,
                version = entry.version,
                languages = entry.languages,
                isBuiltIn = builtIn,
                isInstalled = installed,
                installedSizeBytes = if (file.isFile) file.length() else 0L,
            )
        }
    }

    fun findInstalledModelFile(code: String): File? {
        val pack = loadOfflineCatalog().firstOrNull { pack ->
            pack.isInstalled && pack.languages.any { it.equals(code, ignoreCase = true) }
        } ?: return null
        val f = File(modelStore.modelsDir, pack.fileName)
        return if (f.isFile) f else null
    }

    suspend fun downloadAndInstallPack(
        pack: LanguagePackInfo,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val dir = modelStore.modelsDir
        val partFile = File(dir, "${pack.fileName}.gz.part")
        val existingBytes = if (partFile.isFile) partFile.length() else 0L

        val reqBuilder = Request.Builder().url(pack.url)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val append = resp.code == 206 && existingBytes > 0L
            if (!resp.isSuccessful && resp.code != 206) {
                throw IllegalStateException("Download failed (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IllegalStateException("Empty download body")
            val contentLen = body.contentLength().coerceAtLeast(1L)
            val total = if (append) existingBytes + contentLen else contentLen
            var written = if (append) existingBytes else 0L

            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(partFile, append).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress((written.toFloat() / total.toFloat()).coerceIn(0f, 0.92f))
                    }
                    out.fd.sync()
                }
            }
        }

        // Unpack to temp file
        val tmpUnpacked = File(dir, "${pack.fileName}.tmp")
        val destFile = File(dir, pack.fileName)
        try {
            GZIPInputStream(FileInputStream(partFile), 64 * 1024).use { gz ->
                FileOutputStream(tmpUnpacked).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = gz.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }

            // Verify by loading once through TinyASR before marking installed (Section 7)
            val testCode = pack.languages.first()
            val base = modelStore.builtInModelPaths()
            val testEngine = Engine(
                ModelPaths(bn = base.bn, en = base.en, lid = base.lid, vad = base.vad),
                keepTwoModels = false,
            )
            try {
                val sess = testEngine.startLive(LanguageMode.Fixed(testCode, tmpUnpacked.absolutePath), emptyList())
                sess.finish()
                sess.close()
            } finally {
                testEngine.unloadModels()
                testEngine.close()
            }

            if (destFile.exists()) destFile.delete()
            if (!tmpUnpacked.renameTo(destFile)) {
                throw IllegalStateException("Failed to finalize model file")
            }
            partFile.delete()
            dao.upsertDownload(
                DownloadEntity(
                    fileName = pack.fileName,
                    url = pack.url,
                    version = pack.version,
                    installedAt = System.currentTimeMillis(),
                    state = "INSTALLED",
                )
            )
            onProgress(1f)
        } catch (t: Throwable) {
            tmpUnpacked.delete()
            partFile.delete()
            throw t
        }
    }

    suspend fun deletePack(pack: LanguagePackInfo): Boolean = withContext(Dispatchers.IO) {
        if (pack.isBuiltIn || pack.fileName in BUILT_IN_PROTECTED) return@withContext false
        val f = File(modelStore.modelsDir, pack.fileName)
        val ok = !f.exists() || f.delete()
        dao.deleteDownload(pack.fileName)
        ok
    }

    companion object {
        private val SYSTEM_ENTRIES = setOf("tinylid", "tinypar", "silero-vad")
        private val BUILT_IN_PROTECTED = setOf("bn.tzf", "en-ru-uk.tzf", "tinylid.bin", "silero_vad.onnx")

        fun nativeName(code: String): Pair<String, String> = when (code.lowercase()) {
            "bn" -> "বাংলা" to "Bangla"
            "en" -> "English" to "English"
            "hi", "hi-deva" -> "हिन्दी" to "Hindi"
            "mr", "mr-deva" -> "मराठी" to "Marathi"
            "ur" -> "اردو" to "Urdu"
            "ar" -> "العربية" to "Arabic"
            "es" -> "Español" to "Spanish"
            "fr" -> "Français" to "French"
            "de" -> "Deutsch" to "German"
            "it" -> "Italiano" to "Italian"
            "pt" -> "Português" to "Portuguese"
            "ru" -> "Русский" to "Russian"
            "uk" -> "Українська" to "Ukrainian"
            "tr" -> "Türkçe" to "Turkish"
            "id" -> "Bahasa Indonesia" to "Indonesian"
            "ms" -> "Bahasa Melayu" to "Malay"
            "ja" -> "日本語" to "Japanese"
            "ko" -> "한국어" to "Korean"
            "zh-hans" -> "中文 (简体)" to "Chinese"
            "ta" -> "தமிழ்" to "Tamil"
            "te" -> "తెలుగు" to "Telugu"
            "fa" -> "فارسی" to "Persian"
            else -> code to code
        }
    }
}
