package app.shuno.voice.core

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import app.shuno.voice.BuildConfig
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Locale

data class TestInfoSnapshot(
    val appVersion: String,
    val buildType: String,
    val device: String,
    val androidApi: Int,
    val totalRamMb: Long,
    val keepTwoModels: Boolean,
    val engineVersion: Int,
    val modelUnpackMs: Long,
    val modelLoadMs: Long,
    val lastSpeedX: Double,
    val lastAudioSecs: Double,
    val nativeHeapMb: Long,
    val micState: String,
    val lastCrash: String?,
) {
    fun toPlainText(): String = buildString {
        appendLine("Shuno Test Info (contains no spoken text)")
        appendLine("App: $appVersion ($buildType)")
        appendLine("Device: $device (API $androidApi)")
        appendLine("RAM: $totalRamMb MB (keepTwoModels=$keepTwoModels)")
        appendLine("TinyASR engine version: $engineVersion")
        appendLine("Model unpack time: $modelUnpackMs ms")
        appendLine("Model load time: $modelLoadMs ms")
        appendLine(
            "Last speed: ${String.format(Locale.US, "%.2fx real time (%.1fs audio)", lastSpeedX, lastAudioSecs)}"
        )
        appendLine("Native heap allocated: $nativeHeapMb MB")
        appendLine("Microphone state: $micState")
        appendLine("Last crash: ${lastCrash ?: "None"}")
    }
}

class TestInfoStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("shuno_test_info", Context.MODE_PRIVATE)

    @Volatile var engineVersion: Int = 0
    @Volatile var modelUnpackMs: Long = 0L
    @Volatile var modelLoadMs: Long = 0L
    @Volatile var lastSpeedX: Double = 0.0
    @Volatile var lastAudioSecs: Double = 0.0
    @Volatile var micState: String = "Closed"

    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stack = sw.toString().take(2000)
                prefs.edit().putString(KEY_LAST_CRASH, "[${thread.name}] $stack").commit()
            } catch (_: Throwable) {
                // Ignore storage failure during crash
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    fun recordLastError(tag: String, throwable: Throwable) {
        val msg = "$tag: ${throwable.javaClass.simpleName}: ${throwable.message ?: ""}".take(500)
        prefs.edit().putString(KEY_LAST_CRASH, msg).apply()
    }

    fun totalRamMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024L * 1024L)
    }

    fun keepTwoModels(): Boolean = totalRamMb() >= 6_000L

    fun snapshot(): TestInfoSnapshot {
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        return TestInfoSnapshot(
            appVersion = BuildConfig.VERSION_NAME,
            buildType = BuildConfig.BUILD_TYPE,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidApi = Build.VERSION.SDK_INT,
            totalRamMb = totalRamMb(),
            keepTwoModels = keepTwoModels(),
            engineVersion = engineVersion,
            modelUnpackMs = modelUnpackMs,
            modelLoadMs = modelLoadMs,
            lastSpeedX = lastSpeedX,
            lastAudioSecs = lastAudioSecs,
            nativeHeapMb = nativeMb,
            micState = micState,
            lastCrash = prefs.getString(KEY_LAST_CRASH, null),
        )
    }

    companion object {
        private const val KEY_LAST_CRASH = "last_crash"
    }
}
