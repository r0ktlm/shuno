package app.shuno.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.shuno.voice.core.EngineHost
import app.shuno.voice.core.TestInfoStore
import app.shuno.voice.ffi.LanguageMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as ShunoApp
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) {
                darkColorScheme(
                    background = Color(0xFF0B1512),
                    surface = Color(0xFF13211C),
                    primary = Color(0xFF4CC9A0),
                    onPrimary = Color(0xFF06231A),
                    onBackground = Color(0xFFE6F0EB),
                    onSurface = Color(0xFFE6F0EB),
                )
            } else {
                lightColorScheme(
                    background = Color(0xFFF5F8F6),
                    surface = Color(0xFFFFFFFF),
                    primary = Color(0xFF0B6B52),
                    onPrimary = Color(0xFFFFFFFF),
                    onBackground = Color(0xFF10231D),
                    onSurface = Color(0xFF10231D),
                )
            }

            MaterialTheme(colorScheme = scheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Step4VerificationScreen(
                        engineHost = app.engineHost,
                        testInfoStore = app.testInfoStore,
                    )
                }
            }
        }
    }
}

@Composable
private fun Step4VerificationScreen(
    engineHost: EngineHost,
    testInfoStore: TestInfoStore,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf("Preparing built-in Bangla + English models…") }
    var progress by remember { mutableFloatStateOf(0f) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf("") }
    var statsLine by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var versionTapCount by remember { mutableIntStateOf(0) }
    var showTestInfo by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            val ver = engineHost.ensureReady { p, name ->
                progress = p
                status = "Unpacking $name (${(p * 100).toInt()}%)…"
            }
            ready = true
            status = "Offline speech engine ready (TinyASR v$ver)."
        } catch (t: Throwable) {
            testInfoStore.recordLastError("unpack", t)
            errorMsg = t.message ?: t.javaClass.simpleName
            status = "Setup failed."
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        Text(
            text = "শুনো · Shuno",
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = status,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
        )

        if (!ready && errorMsg == null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (errorMsg != null) {
            Text(
                text = "Error: $errorMsg",
                color = Color(0xFFD92D3A),
                fontSize = 14.sp,
            )
        }

        Button(
            onClick = {
                scope.launch {
                    busy = true
                    errorMsg = null
                    progress = 0f
                    status = "Transcribing mixed Bangla + English test clip…"
                    try {
                        val (wavFile, durSecs) = extractBundledTestWav(context)
                        val res = engineHost.transcribeWav(
                            wavPath = wavFile.absolutePath,
                            audioDurationSecs = durSecs,
                            mode = LanguageMode.Smart,
                            onProgress = { progress = it },
                        )
                        transcript = res.text
                        statsLine = String.format(
                            Locale.US,
                            "Done in %.2fs (%.1fx real time) · %d words",
                            res.elapsedMs / 1000.0,
                            res.speedX,
                            res.words.size,
                        )
                        status = "Transcription complete (100% offline)."
                    } catch (t: Throwable) {
                        testInfoStore.recordLastError("transcribe", t)
                        errorMsg = t.message ?: t.javaClass.simpleName
                        status = "Transcription failed."
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = ready && !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Text(
                text = if (busy) "Listening & writing…" else "Test offline Bangla + English WAV",
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (busy) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (statsLine.isNotEmpty()) {
            Text(
                text = statsLine,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (transcript.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = transcript,
                    fontSize = 18.sp,
                    lineHeight = 30.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        Spacer(Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier
                    .clickable {
                        versionTapCount++
                        if (versionTapCount >= 7) {
                            versionTapCount = 0
                            showTestInfo = true
                        }
                    }
                    .padding(vertical = 8.dp),
            )
            if (BuildConfig.BUILD_TYPE == "qa" || BuildConfig.BUILD_TYPE == "debug") {
                TextButton(onClick = { showTestInfo = true }) {
                    Text("Test info")
                }
            }
        }
    }

    if (showTestInfo) {
        val snap = remember(showTestInfo, transcript, statsLine) { testInfoStore.snapshot() }
        val report = remember(snap) { snap.toPlainText() }
        AlertDialog(
            onDismissRequest = { showTestInfo = false },
            title = { Text("Test info") },
            text = {
                Text(
                    text = report,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Shuno Test Info", report))
                    Toast.makeText(context, "Copied test info", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTestInfo = false }) {
                    Text("Close")
                }
            },
        )
    }
}

private suspend fun extractBundledTestWav(context: Context): Pair<File, Double> =
    withContext(Dispatchers.IO) {
        val workDir = File(context.cacheDir, "work").apply { mkdirs() }
        val out = File(workDir, "sample_mixed.wav")
        if (!out.isFile || out.length() < 1024L) {
            context.assets.open("test/sample_mixed.wav").use { input ->
                FileOutputStream(out).use { fos -> input.copyTo(fos) }
            }
        }
        // 16 kHz mono 16-bit PCM -> 32,000 bytes/sec after 44-byte WAV header
        val durSecs = ((out.length() - 44L).coerceAtLeast(0L)) / 32_000.0
        out to durSecs
    }
