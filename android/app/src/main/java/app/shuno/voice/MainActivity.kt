package app.shuno.voice

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.shuno.voice.audio.MicRecorder
import app.shuno.voice.core.EngineHost
import app.shuno.voice.core.ModelStore
import app.shuno.voice.core.TestInfoStore
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.WordOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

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
                    Step5LiveMicScreen(
                        engineHost = app.engineHost,
                        modelStore = app.modelStore,
                        testInfoStore = app.testInfoStore,
                    )
                }
            }
        }
    }
}

private enum class ModeChoice(val label: String) {
    SMART("স্মার্ট (BN+EN)"),
    BN("বাংলা"),
    EN("English"),
}

@Composable
private fun Step5LiveMicScreen(
    engineHost: EngineHost,
    modelStore: ModelStore,
    testInfoStore: TestInfoStore,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf("Preparing built-in Bangla + English models…") }
    var progress by remember { mutableFloatStateOf(0f) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    var selectedMode by remember { mutableStateOf(ModeChoice.SMART) }
    var isRecording by remember { mutableStateOf(false) }
    var micLevel by remember { mutableFloatStateOf(0f) }
    var elapsedSecs by remember { mutableLongStateOf(0L) }
    var micSilenced by remember { mutableStateOf(false) }
    var liveBehind by remember { mutableStateOf(false) }

    var committedText by remember { mutableStateOf("") }
    var partialText by remember { mutableStateOf("") }
    var finalText by remember { mutableStateOf("") }
    var statsLine by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var activeRecorder by remember { mutableStateOf<MicRecorder?>(null) }
    var liveConsumerJob by remember { mutableStateOf<Job?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

    var versionTapCount by remember { mutableIntStateOf(0) }
    var showTestInfo by remember { mutableStateOf(false) }

    fun toLanguageMode(choice: ModeChoice): LanguageMode {
        val paths = modelStore.builtInModelPaths()
        return when (choice) {
            ModeChoice.SMART -> LanguageMode.Smart
            ModeChoice.BN -> LanguageMode.Fixed("bn", paths.bn ?: "")
            ModeChoice.EN -> LanguageMode.Fixed("en", paths.en ?: "")
        }
    }

    fun startRecording() {
        scope.launch {
            errorMsg = null
            committedText = ""
            partialText = ""
            finalText = ""
            statsLine = ""
            micSilenced = false
            liveBehind = false
            elapsedSecs = 0L

            try {
                val mode = toLanguageMode(selectedMode)
                val liveHandle = engineHost.startLive(mode)
                val workDir = File(context.cacheDir, "work").apply { mkdirs() }
                val wavFile = File(workDir, "live_${System.currentTimeMillis()}.wav")

                val recorder = MicRecorder(
                    context = context,
                    testInfoStore = testInfoStore,
                    onLevel = { lvl -> micLevel = lvl },
                    onSilencedChanged = { silenced -> micSilenced = silenced },
                    onLiveBehind = { liveBehind = true },
                )
                recorder.start(wavFile)
                activeRecorder = recorder
                isRecording = true
                status = if (selectedMode == ModeChoice.SMART) {
                    "Listening… (খসড়া · শেষে ঠিক হবে)"
                } else {
                    "Listening…"
                }

                timerJob = launch {
                    while (isActive && isRecording) {
                        delay(1000L)
                        elapsedSecs++
                    }
                }

                val committedWords = mutableListOf<WordOut>()
                liveConsumerJob = launch(Dispatchers.IO) {
                    try {
                        while (isActive || recorder.liveQueue.isNotEmpty()) {
                            val chunk = recorder.liveQueue.poll(150L, TimeUnit.MILLISECONDS)
                            if (chunk != null) {
                                val upd = liveHandle.push(chunk)
                                if (upd.committed.isNotEmpty()) {
                                    committedWords.addAll(upd.committed)
                                    val joined = EngineHost.joinWords(committedWords)
                                    withContext(Dispatchers.Main) { committedText = joined }
                                }
                                withContext(Dispatchers.Main) { partialText = upd.partial }
                            } else if (!isRecording) {
                                break
                            }
                        }
                        val fin = liveHandle.finish()
                        if (fin.committed.isNotEmpty()) {
                            committedWords.addAll(fin.committed)
                            val joined = EngineHost.joinWords(committedWords)
                            withContext(Dispatchers.Main) {
                                committedText = joined
                                partialText = ""
                            }
                        }
                    } catch (t: Throwable) {
                        testInfoStore.recordLastError("live", t)
                    }
                }
            } catch (t: Throwable) {
                testInfoStore.recordLastError("mic_start", t)
                errorMsg = t.message ?: t.javaClass.simpleName
                isRecording = false
            }
        }
    }

    fun stopRecordingAndFinalize() {
        val recorder = activeRecorder ?: return
        activeRecorder = null
        isRecording = false
        timerJob?.cancel()
        timerJob = null
        busy = true
        status = "Running final pass…"
        progress = 0f

        scope.launch {
            try {
                val recorded = withContext(Dispatchers.IO) { recorder.stop() }
                liveConsumerJob?.join()
                liveConsumerJob = null

                val res = engineHost.transcribeWav(
                    wavPath = recorded.wavFile.absolutePath,
                    audioDurationSecs = recorded.durationSecs,
                    mode = toLanguageMode(selectedMode),
                    onProgress = { progress = it },
                )
                finalText = res.text
                committedText = ""
                partialText = ""
                statsLine = String.format(
                    Locale.US,
                    "Final pass: %.2fs (%.1fx real time) · %d words · %.1fs audio",
                    res.elapsedMs / 1000.0,
                    res.speedX,
                    res.words.size,
                    recorded.durationSecs,
                )
                status = "Done (100% offline)."
                recorded.wavFile.delete()
            } catch (t: Throwable) {
                testInfoStore.recordLastError("mic_stop", t)
                errorMsg = t.message ?: t.javaClass.simpleName
                status = "Final pass failed."
            } finally {
                busy = false
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startRecording()
        } else {
            errorMsg = "Microphone permission is needed to hear your voice."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeRecorder?.stop()
            timerJob?.cancel()
            liveConsumerJob?.cancel()
        }
    }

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
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(12.dp))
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
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }

        // Language mode selector
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChoice.entries.forEach { choice ->
                FilterChip(
                    selected = selectedMode == choice,
                    onClick = { if (!isRecording && !busy) selectedMode = choice },
                    label = { Text(choice.label) },
                )
            }
        }

        if (micSilenced) {
            Text(
                text = "অন্য অ্যাপ মাইক ব্যবহার করছে · Another app is using the microphone",
                color = Color(0xFFD92D3A),
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
            )
        }
        if (liveBehind) {
            Text(
                text = "Recording continues. Text will be ready at the end.",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 14.sp,
            )
        }

        // Main live mic record / stop button
        Button(
            onClick = {
                if (isRecording) {
                    stopRecordingAndFinalize()
                } else {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) startRecording() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            enabled = ready && !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRecording) Color(0xFFD92D3A) else MaterialTheme.colorScheme.primary,
                contentColor = if (isRecording) Color.White else MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            val mins = elapsedSecs / 60
            val secs = elapsedSecs % 60
            Text(
                text = if (isRecording) {
                    String.format(Locale.US, "Stop (%d:%02d)", mins, secs)
                } else {
                    "Speak live (মাইক্রোফোন)"
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (isRecording) {
            LinearProgressIndicator(
                progress = { micLevel },
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFD92D3A),
            )
        }

        if (busy) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }

        if (errorMsg != null) {
            Text(text = "Error: $errorMsg", color = Color(0xFFD92D3A), fontSize = 14.sp)
        }

        if (statsLine.isNotEmpty()) {
            Text(
                text = statsLine,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        val hasLive = committedText.isNotEmpty() || partialText.isNotEmpty()
        if (hasLive || finalText.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val ink = MaterialTheme.colorScheme.onSurface
                val softInk = ink.copy(alpha = 0.55f)
                val display = if (finalText.isNotEmpty()) {
                    buildAnnotatedString { append(finalText) }
                } else {
                    buildAnnotatedString {
                        append(committedText)
                        if (committedText.isNotEmpty() && partialText.isNotEmpty()) append(' ')
                        withStyle(SpanStyle(color = softInk)) { append(partialText) }
                    }
                }
                Text(
                    text = display,
                    fontSize = 18.sp,
                    lineHeight = 31.sp,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        OutlinedButton(
            onClick = {
                scope.launch {
                    busy = true
                    errorMsg = null
                    progress = 0f
                    committedText = ""
                    partialText = ""
                    status = "Transcribing bundled mixed WAV…"
                    try {
                        val (wavFile, durSecs) = extractBundledTestWav(context)
                        val res = engineHost.transcribeWav(
                            wavPath = wavFile.absolutePath,
                            audioDurationSecs = durSecs,
                            mode = toLanguageMode(selectedMode),
                            onProgress = { progress = it },
                        )
                        finalText = res.text
                        statsLine = String.format(
                            Locale.US,
                            "Done in %.2fs (%.1fx real time) · %d words",
                            res.elapsedMs / 1000.0,
                            res.speedX,
                            res.words.size,
                        )
                        status = "Bundled WAV complete (100% offline)."
                    } catch (t: Throwable) {
                        testInfoStore.recordLastError("transcribe", t)
                        errorMsg = t.message ?: t.javaClass.simpleName
                        status = "Transcription failed."
                    } finally {
                        busy = false
                    }
                }
            },
            enabled = ready && !busy && !isRecording,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Test bundled offline WAV")
        }

        Spacer(Modifier.height(16.dp))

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
        val snap = remember(showTestInfo, finalText, statsLine, isRecording) { testInfoStore.snapshot() }
        val report = remember(snap) { snap.toPlainText() }
        AlertDialog(
            onDismissRequest = { showTestInfo = false },
            title = { Text("Test info") },
            text = { Text(text = report, fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Shuno Test Info", report))
                    Toast.makeText(context, "Copied test info", Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
            },
            dismissButton = {
                TextButton(onClick = { showTestInfo = false }) { Text("Close") }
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
        val durSecs = ((out.length() - 44L).coerceAtLeast(0L)) / 32_000.0
        out to durSecs
    }
