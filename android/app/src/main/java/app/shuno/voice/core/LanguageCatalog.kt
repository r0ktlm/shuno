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

data class DownloadProgress(
    val fraction: Float,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val verifying: Boolean = false,
)

/**
 * Manages TinyASR's language catalog (Section 7 + on-demand bn/en download):
 * - Ships offline catalog in assets/models_catalog.json
 * - Applies TinyASR's version rule: highest version <= engineVersion()
 * - Supports HTTP Range resumable downloads, live byte/percent progress, unpack + TinyASR load check, and deletion
 * - Protects core system models (tinylid, silero_vad)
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

        val byFile = linkedMapOf<String, CatalogEntry>()
        for (e in bestByLang.values) {
            val fname = e.model.substringAfterLast('/').removeSuffix(".gz")
            if (fname !in byFile) {
                byFile[fname] = e
            }
        }

        val dir = modelStore.modelsDir
        val packs = byFile.map { (fname, entry) ->
            val file = File(dir, fname)
            val installed = file.isFile && file.length() > 100_000L
            LanguagePackInfo(
                fileName = fname,
                url = entry.model,
                version = entry.version,
                languages = entry.languages,
                isBuiltIn = false,
                isInstalled = installed,
                installedSizeBytes = if (file.isFile) file.length() else 0L,
            )
        }
        // Sort Bangla first, then English, then alphabetical
        return packs.sortedWith(
            compareBy<LanguagePackInfo>(
                { if ("bn" in it.languages) 0 else if ("en" in it.languages) 1 else 2 },
                { displayTitle(it.languages) },
            )
        )
    }

    fun findPackForCode(code: String): LanguagePackInfo? =
        loadOfflineCatalog().firstOrNull { pack ->
            pack.languages.any { it.equals(code, ignoreCase = true) }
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
        onProgress: (DownloadProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (!modelStore.areBuiltInModelsReady()) {
            modelStore.unpackBuiltInModels()
        }
        val dir = modelStore.modelsDir
        val partFile = File(dir, "${pack.fileName}.gz.part")
        val existingBytes = if (partFile.isFile) partFile.length() else 0L

        val reqBuilder = Request.Builder().url(pack.url)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        var finalTotal = existingBytes
        client.newCall(reqBuilder.build()).execute().use { resp ->
            val append = resp.code == 206 && existingBytes > 0L
            if (!resp.isSuccessful && resp.code != 206) {
                throw IllegalStateException("Download failed (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IllegalStateException("Empty download body")
            val contentLen = body.contentLength().coerceAtLeast(1L)
            val total = if (append) existingBytes + contentLen else contentLen
            finalTotal = total
            var written = if (append) existingBytes else 0L

            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(partFile, append).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress(
                            DownloadProgress(
                                fraction = (written.toFloat() / total.toFloat()).coerceIn(0f, 0.92f),
                                downloadedBytes = written,
                                totalBytes = total,
                                verifying = false,
                            )
                        )
                    }
                    out.fd.sync()
                }
            }
        }

        onProgress(DownloadProgress(0.95f, finalTotal, finalTotal, verifying = true))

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
            onProgress(DownloadProgress(1f, finalTotal, finalTotal, verifying = false))
        } catch (t: Throwable) {
            tmpUnpacked.delete()
            partFile.delete()
            throw t
        }
    }

    suspend fun deletePack(pack: LanguagePackInfo): Boolean = withContext(Dispatchers.IO) {
        if (pack.fileName in SYSTEM_PROTECTED) return@withContext false
        val f = File(modelStore.modelsDir, pack.fileName)
        val ok = !f.exists() || f.delete()
        dao.deleteDownload(pack.fileName)
        ok
    }

    companion object {
        private val SYSTEM_ENTRIES = setOf("tinylid", "tinypar", "silero-vad")
        private val SYSTEM_PROTECTED = setOf("tinylid.bin", "silero_vad.onnx")

        /**
         * Returns a clean deduplicated primary human-readable title for a language pack,
         * e.g. "Polski (Polish) · Čeština (Czech) · Slovenčina (Slovak)" or "العربية (Arabic)".
         */
        fun displayTitle(codes: List<String>): String {
            val seenEnglish = linkedSetOf<String>()
            val parts = mutableListOf<String>()
            for (code in codes) {
                val (nat, eng) = nativeName(code)
                if (eng in seenEnglish) continue
                seenEnglish.add(eng)
                parts.add(if (nat == eng) eng else "$nat ($eng)")
            }
            return parts.joinToString(" · ")
        }

        fun displayCodes(codes: List<String>): String = codes.joinToString(" · ")

        fun nativeName(code: String): Pair<String, String> = when (code.lowercase()) {
            "bn" -> "বাংলা" to "Bangla"
            "en" -> "English" to "English"
            "ru" -> "Русский" to "Russian"
            "uk" -> "Українська" to "Ukrainian"
            "es" -> "Español" to "Spanish"
            "it" -> "Italiano" to "Italian"
            "pt" -> "Português" to "Portuguese"
            "fr" -> "Français" to "French"
            "de" -> "Deutsch" to "German"
            "pl" -> "Polski" to "Polish"
            "cs" -> "Čeština" to "Czech"
            "sk" -> "Slovenčina" to "Slovak"
            "nl" -> "Nederlands" to "Dutch"
            "sv" -> "Svenska" to "Swedish"
            "no-bokmål", "no-nynorsk", "no" -> "Norsk" to "Norwegian"
            "da" -> "Dansk" to "Danish"
            "is" -> "Íslenska" to "Icelandic"
            "af" -> "Afrikaans" to "Afrikaans"
            "ro" -> "Română" to "Romanian"
            "sq" -> "Shqip" to "Albanian"
            "hu" -> "Magyar" to "Hungarian"
            "fi" -> "Suomi" to "Finnish"
            "et" -> "Eesti" to "Estonian"
            "el" -> "Ελληνικά" to "Greek"
            "bg" -> "Български" to "Bulgarian"
            "sr", "sr-latn" -> "Српски" to "Serbian"
            "hr" -> "Hrvatski" to "Croatian"
            "bs" -> "Bosanski" to "Bosnian"
            "sl" -> "Slovenščina" to "Slovenian"
            "mk" -> "Македонски" to "Macedonian"
            "be" -> "Беларуская" to "Belarusian"
            "lt" -> "Lietuvių" to "Lithuanian"
            "lv" -> "Latviešu" to "Latvian"
            "hi", "hi-deva" -> "हिन्दी" to "Hindi"
            "mr", "mr-deva" -> "मराठी" to "Marathi"
            "ur" -> "اردو" to "Urdu"
            "gu" -> "ગુજરાતી" to "Gujarati"
            "pa" -> "ਪੰਜਾਬੀ" to "Punjabi"
            "si" -> "සිංහල" to "Sinhala"
            "or" -> "ଓଡ଼ିଆ" to "Odia"
            "as" -> "অসমীয়া" to "Assamese"
            "ta" -> "தமிழ்" to "Tamil"
            "te" -> "తెలుగు" to "Telugu"
            "kn" -> "ಕನ್ನಡ" to "Kannada"
            "ml" -> "മലയാളം" to "Malayalam"
            "zh-hans", "zh-hant", "zh" -> "中文" to "Chinese"
            "ja", "ja-hira", "ja-kana" -> "日本語" to "Japanese"
            "yue" -> "粵語" to "Cantonese"
            "ko" -> "한국어" to "Korean"
            "ar", "ar-eg", "ar-levantine", "ar-gulf", "ar-iq", "ar-ma", "ar-dz", "ar-tn", "ar-ly", "ar-sd", "ar-ye", "ar-mr" -> "العربية" to "Arabic"
            "fa" -> "فارسی" to "Persian"
            "am" -> "አማርኛ" to "Amharic"
            "ku-kurmanji", "ku-sorani", "ku" -> "Kurdî" to "Kurdish"
            "he" -> "עברית" to "Hebrew"
            "id" -> "Bahasa Indonesia" to "Indonesian"
            "ms" -> "Bahasa Melayu" to "Malay"
            "vi" -> "Tiếng Việt" to "Vietnamese"
            "th" -> "ไทย" to "Thai"
            "lo" -> "ລາວ" to "Lao"
            "my" -> "မြန်မာ" to "Burmese"
            "km" -> "ខ្មែរ" to "Khmer"
            "tr" -> "Türkçe" to "Turkish"
            "az" -> "Azərbaycan" to "Azerbaijani"
            "uz-latn", "uz-latin-russian", "uz-cyrl", "uz" -> "Oʻzbek" to "Uzbek"
            "kk" -> "Қазақша" to "Kazakh"
            "ky" -> "Кыргызча" to "Kyrgyz"
            "tg" -> "Тоҷикӣ" to "Tajik"
            "tk" -> "Türkmen" to "Turkmen"
            "mn" -> "Монгол" to "Mongolian"
            "tt" -> "Татарча" to "Tatar"
            "ba" -> "Башҡортса" to "Bashkir"
            "ka" -> "ქართული" to "Georgian"
            "hy" -> "Հայերեն" to "Armenian"
            else -> code.uppercase() to code.uppercase()
        }
    }
}
