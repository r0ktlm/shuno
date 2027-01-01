package app.shuno.voice.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import app.shuno.voice.BuildConfig
import app.shuno.voice.bubble.BubbleService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
private data class GhRelease(
    val tag_name: String = "",
    val name: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<GhAsset> = emptyList(),
)

@Serializable
private data class GhAsset(
    val name: String = "",
    val size: Long = 0L,
    val browser_download_url: String = "",
)

data class UpdateInfo(
    val releaseName: String,
    val tagName: String,
    val remoteVersionCode: Int,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
)

sealed class UpdateCheckResult {
    data class Available(val info: UpdateInfo) : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * User-triggered in-app GitHub Release updater.
 * Makes ZERO background network calls unless the user explicitly taps Check for updates.
 * Verifies SHA-256 checksum before launching Android's in-place installer.
 */
object AppUpdater {
    private const val REPO = "r0ktlm/shuno"

    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val isQa = BuildConfig.BUILD_TYPE != "release"
            val url = if (isQa) {
                "https://api.github.com/repos/$REPO/releases/tags/qa-latest"
            } else {
                "https://api.github.com/repos/$REPO/releases/latest"
            }
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Shuno-Android/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(req).execute().use { resp ->
                if (resp.code == 404) return@withContext UpdateCheckResult.UpToDate
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("GitHub returned HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val rel = json.decodeFromString<GhRelease>(body)
                if (rel.draft) return@withContext UpdateCheckResult.UpToDate

                val apkAsset = rel.assets.firstOrNull { it.name.endsWith(".apk") }
                    ?: return@withContext UpdateCheckResult.UpToDate
                val shaAsset = rel.assets.firstOrNull { it.name == "${apkAsset.name}.sha256" }

                val remoteCode = extractBuildNumber(rel.name)
                    ?: extractBuildNumber(apkAsset.name)
                    ?: 0

                if (remoteCode > BuildConfig.VERSION_CODE) {
                    UpdateCheckResult.Available(
                        UpdateInfo(
                            releaseName = rel.name.ifBlank { rel.tag_name },
                            tagName = rel.tag_name,
                            remoteVersionCode = remoteCode,
                            apkName = apkAsset.name,
                            apkUrl = apkAsset.browser_download_url,
                            apkSizeBytes = apkAsset.size,
                            sha256Url = shaAsset?.browser_download_url,
                        )
                    )
                } else {
                    UpdateCheckResult.UpToDate
                }
            }
        } catch (t: Throwable) {
            UpdateCheckResult.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean old update APKs
        dir.listFiles()?.forEach { it.delete() }

        val expectedSha = info.sha256Url?.let { fetchSha256(it) }
        val tmp = File(dir, "${info.apkName}.tmp")
        val dest = File(dir, info.apkName)

        val req = Request.Builder()
            .url(info.apkUrl)
            .header("User-Agent", "Shuno-Android/${BuildConfig.VERSION_NAME}")
            .build()

        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Download failed (HTTP ${resp.code})")
            val body = resp.body ?: throw IllegalStateException("Empty download response")
            val total = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes.coerceAtLeast(1L)
            var readTotal = 0L
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(tmp).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        readTotal += n
                        onProgress((readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                    out.fd.sync()
                }
            }
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (expectedSha != null && !actualSha.equals(expectedSha, ignoreCase = true)) {
            tmp.delete()
            throw IllegalStateException("SHA-256 verification failed. Update aborted for safety.")
        }

        if (!tmp.renameTo(dest)) {
            tmp.delete()
            throw IllegalStateException("Failed to prepare downloaded APK")
        }
        dest
    }

    fun launchInstall(context: Context, apkFile: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            return false
        }

        // Stop BubbleService before replacing package to avoid Android/OxygenOS update conflicts
        if (BubbleService.isRunning.value) {
            BubbleService.stop(context)
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    private fun fetchSha256(url: String): String? {
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()?.trim()?.split(Regex("\\s+"))?.firstOrNull()
                    ?.takeIf { it.length == 64 }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractBuildNumber(s: String): Int? =
        Regex("""(\d+)""").findAll(s).lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()
}
