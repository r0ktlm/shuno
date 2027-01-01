package app.shuno.voice

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import app.shuno.voice.bubble.BubbleService
import app.shuno.voice.core.AppUpdater
import app.shuno.voice.core.UpdateCheckResult
import app.shuno.voice.core.UpdateInfo
import app.shuno.voice.data.TranscriptEntity
import app.shuno.voice.record.RecordingService
import app.shuno.voice.typing.ShunoAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
                    Step6And7TestHub(app)
                }
            }
        }
    }
}

@Composable
private fun Step6And7TestHub(app: ShunoApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var ready by remember { mutableStateOf(false) }
    var unpackProgress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Preparing built-in models…") }
    var selectedMode by remember { mutableStateOf("smart") }
    var recoverable by remember { mutableStateOf<List<TranscriptEntity>>(emptyList()) }
    var openedTranscriptId by remember { mutableStateOf<Long?>(null) }
    var showRestrictedHelp by remember { mutableStateOf(false) }
    var showTestInfo by remember { mutableStateOf(false) }
    var versionTapCount by remember { mutableIntStateOf(0) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }

    val recState by RecordingService.state.collectAsState()
    val bubbleRunning by BubbleService.isRunning.collectAsState()
    val accConnected by ShunoAccessibilityService.connected.collectAsState()
    val transcripts by app.repository.observeAll().collectAsState(initial = emptyList())

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { }

    LaunchedEffect(Unit) {
        try {
            val ver = app.engineHost.ensureReady { p, name ->
                unpackProgress = p
                statusText = "Unpacking $name (${(p * 100).toInt()}%)…"
            }
            ready = true
            statusText = "Ready (TinyASR v$ver · 100% offline)"
            if (!recState.isActive) {
                recoverable = withContext(Dispatchers.IO) {
                    app.repository.findAndRepairUnfinishedRecordings()
                }
            }
        } catch (t: Throwable) {
            app.testInfoStore.recordLastError("init", t)
            statusText = "Error: ${t.message}"
        }
    }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun requestCorePermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Text("শুনো · Shuno", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(
            text = statusText,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
        )

        if (!ready) {
            LinearProgressIndicator(progress = { unpackProgress }, modifier = Modifier.fillMaxWidth())
        }

        // Crash recovery banner (Step 6)
        if (recoverable.isNotEmpty() && !recState.isActive) {
            Surface(
                color = Color(0x22D92D3A),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "অসম্পূর্ণ রেকর্ড পাওয়া গেছে (${recoverable.size})",
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFD92D3A),
                    )
                    recoverable.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${item.title} (${item.durationMs / 1000}s)", fontSize = 14.sp)
                            Button(onClick = {
                                RecordingService.recover(context, item.id)
                                recoverable = recoverable.filterNot { it.id == item.id }
                            }) { Text("Recover") }
                        }
                    }
                }
            }
        }

        // Step 7: Floating Button Control Card
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("ফ্লোটিং বাটন · Floating button", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            text = when {
                                bubbleRunning && accConnected -> "চালু (Accessibility: auto-type + above keyboard)"
                                bubbleRunning -> "চালু (Overlay fallback: clipboard mode)"
                                else -> "বন্ধ আছে"
                            },
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        )
                    }
                    Switch(
                        checked = bubbleRunning,
                        enabled = ready,
                        onCheckedChange = { turnOn ->
                            if (turnOn) {
                                if (!hasMicPermission()) {
                                    requestCorePermissions()
                                    Toast.makeText(context, "Allow Microphone first, then toggle on", Toast.LENGTH_SHORT).show()
                                    return@Switch
                                }
                                if (!accConnected && !Settings.canDrawOverlays(context)) {
                                    Toast.makeText(context, "Enable Accessibility (or Display over apps) below first", Toast.LENGTH_LONG).show()
                                    return@Switch
                                }
                                BubbleService.start(context)
                            } else {
                                BubbleService.stop(context)
                            }
                        },
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (accConnected) "Accessibility ✓" else "Enable Accessibility", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { showRestrictedHelp = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("If blocked (⋮)", fontSize = 12.sp)
                    }
                }
                if (!accConnected) {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            )
                        )
                    }) {
                        val granted = Settings.canDrawOverlays(context)
                        Text(if (granted) "Overlay fallback granted ✓" else "Or allow Display over other apps (clipboard mode)")
                    }
                }
            }
        }

        // Language selector
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("smart" to "স্মার্ট (BN+EN)", "bn" to "বাংলা", "en" to "English").forEach { (id, label) ->
                FilterChip(
                    selected = selectedMode == id,
                    onClick = {
                        if (!recState.isActive) {
                            selectedMode = id
                            scope.launch { app.settingsStore.setLanguageMode(id) }
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        // Step 6: Screen-off background Recording Service controls
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("ব্যাকগ্রাউন্ড রেকর্ডিং · Screen-off Recording", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

                if (recState.isActive) {
                    val secs = recState.elapsedMs / 1000L
                    Text(
                        text = String.format(Locale.US, "%d:%02d  %s", secs / 60, secs % 60, if (recState.isPaused) "(Paused)" else "● REC"),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (recState.isPaused) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f) else Color(0xFFD92D3A),
                    )
                    LinearProgressIndicator(
                        progress = { recState.level },
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFFD92D3A),
                    )
                    if (recState.silenced) {
                        Text("অন্য অ্যাপ মাইক ব্যবহার করছে", color = Color(0xFFD92D3A), fontSize = 13.sp)
                    }
                    if (recState.committedText.isNotEmpty() || recState.partialText.isNotEmpty()) {
                        val ink = MaterialTheme.colorScheme.onSurface
                        Text(
                            text = buildAnnotatedString {
                                append(recState.committedText)
                                if (recState.committedText.isNotEmpty() && recState.partialText.isNotEmpty()) append(' ')
                                withStyle(SpanStyle(color = ink.copy(alpha = 0.55f))) { append(recState.partialText) }
                            },
                            fontSize = 17.sp,
                            lineHeight = 29.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                RecordingService.sendAction(
                                    context,
                                    if (recState.isPaused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(if (recState.isPaused) "Resume" else "Pause") }
                        Button(
                            onClick = { RecordingService.sendAction(context, RecordingService.ACTION_STOP) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD92D3A), contentColor = Color.White),
                            modifier = Modifier.weight(1f),
                        ) { Text("Stop") }
                        OutlinedButton(
                            onClick = { RecordingService.sendAction(context, RecordingService.ACTION_BOOKMARK) },
                            modifier = Modifier.weight(1f),
                        ) { Text("Mark (${recState.bookmarksCount})") }
                    }
                } else if (recState.isFinalizing) {
                    Text("Running final Smart pass… (${(recState.finalizeProgress * 100).toInt()}%)")
                    LinearProgressIndicator(progress = { recState.finalizeProgress }, modifier = Modifier.fillMaxWidth())
                } else {
                    Button(
                        onClick = {
                            if (!hasMicPermission()) {
                                requestCorePermissions()
                            } else {
                                RecordingService.start(context, "", selectedMode, liveText = true)
                            }
                        },
                        enabled = ready,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        Text("রেকর্ড করো · Start background recording", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Saved transcripts list (Room DB)
        Text("সংরক্ষিত লেখা · Saved transcripts (${transcripts.size})", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        if (transcripts.isEmpty()) {
            Text(
                "এখনো কিছু নেই। একটা রেকর্ড করে দেখো।",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
            )
        } else {
            transcripts.forEach { item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openedTranscriptId = item.id }
                        .padding(vertical = 10.dp),
                ) {
                    Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(
                        text = item.previewText?.take(120) ?: item.status,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                    )
                    Text(
                        text = "${item.durationMs / 1000}s · ${item.status} · ${item.languageMode}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalDivider()
            }
        }

        Spacer(Modifier.height(12.dp))
        // In-app GitHub Release updater
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("অ্যাপ আপডেট · In-app update", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    OutlinedButton(
                        enabled = !updateDownloading,
                        onClick = {
                            scope.launch {
                                updateStatus = "Checking GitHub Releases…"
                                when (val res = AppUpdater.checkForUpdate()) {
                                    is UpdateCheckResult.Available -> {
                                        availableUpdate = res.info
                                        updateStatus = "New update ready: ${res.info.releaseName}"
                                    }
                                    UpdateCheckResult.UpToDate -> {
                                        availableUpdate = null
                                        updateStatus = "Already up to date (build #${BuildConfig.VERSION_CODE})."
                                    }
                                    is UpdateCheckResult.Error -> {
                                        updateStatus = "Check failed: ${res.message}"
                                    }
                                }
                            }
                        },
                    ) { Text("Check update") }
                }
                updateStatus?.let {
                    Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
                }
                if (updateDownloading) {
                    LinearProgressIndicator(progress = { updateProgress }, modifier = Modifier.fillMaxWidth())
                }
                availableUpdate?.let { info ->
                    Button(
                        enabled = !updateDownloading,
                        onClick = {
                            scope.launch {
                                updateDownloading = true
                                updateProgress = 0f
                                updateStatus = "Downloading & verifying SHA-256…"
                                try {
                                    val apk = AppUpdater.downloadAndVerifyApk(context, info) { p ->
                                        updateProgress = p
                                    }
                                    val launched = AppUpdater.launchInstall(context, apk)
                                    updateStatus = if (launched) {
                                        "Installer opened — tap Update!"
                                    } else {
                                        "Allow 'Install unknown apps' for Shuno, then tap Install update again."
                                    }
                                } catch (t: Throwable) {
                                    updateStatus = "Update failed: ${t.message}"
                                } finally {
                                    updateDownloading = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Download & Install ${info.releaseName}")
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                TextButton(onClick = { showTestInfo = true }) { Text("Test info") }
            }
        }
    }

    // Transcript detail modal
    openedTranscriptId?.let { tid ->
        val paras by app.repository.observeParagraphs(tid).collectAsState(initial = emptyList())
        val fullText = paras.joinToString("\n\n") { it.text }
        AlertDialog(
            onDismissRequest = { openedTranscriptId = null },
            title = { Text("Transcript #$tid") },
            text = {
                Text(
                    text = fullText.ifEmpty { "(Processing or empty)" },
                    fontSize = 16.sp,
                    lineHeight = 27.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Shuno Transcript", fullText))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
            },
            dismissButton = {
                TextButton(onClick = { openedTranscriptId = null }) { Text("Close") }
            },
        )
    }

    // Restricted settings help dialog (Section 10 / Screen C3)
    if (showRestrictedHelp) {
        AlertDialog(
            onDismissRequest = { showRestrictedHelp = false },
            title = { Text("অ্যান্ড্রয়েড আটকে দিলে · If Android blocks it") },
            text = {
                Text(
                    "1. Open App info for Shuno (button below).\n" +
                        "2. Tap ⋮ at the top right.\n" +
                        "3. Tap 'Allow restricted settings'.\n" +
                        "4. Go back to Accessibility and turn on Shuno.",
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRestrictedHelp = false
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        )
                    )
                }) { Text("Open App info") }
            },
            dismissButton = {
                TextButton(onClick = { showRestrictedHelp = false }) { Text("Close") }
            },
        )
    }

    if (showTestInfo) {
        val report = remember(showTestInfo, recState, bubbleRunning) { app.testInfoStore.snapshot().toPlainText() }
        AlertDialog(
            onDismissRequest = { showTestInfo = false },
            title = { Text("Test info") },
            text = { Text(report, fontSize = 13.sp, lineHeight = 19.sp) },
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
