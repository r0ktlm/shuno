package app.shuno.voice.ui.record

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.shuno.voice.record.RecordingService
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoAppBar
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoSegmentedControl
import app.shuno.voice.ui.components.ShunoSwitch
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.formatTimer
import app.shuno.voice.ui.theme.t

/** R1: New recording setup screen matching design/screens/R1.png. */
@Composable
fun NewRecordingScreen(
    defaultLanguageMode: String,
    defaultLiveText: Boolean,
    onBack: () -> Unit,
    onStarted: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current

    var title by remember { mutableStateOf("") }
    var langMode by remember { mutableStateOf(defaultLanguageMode) }
    var liveText by remember { mutableStateOf(defaultLiveText) }

    val modes = listOf("bn", "smart", "en")
    val labels = listOf("বাংলা", t("স্মার্ট", "Smart"), "English")
    val selectedIdx = modes.indexOf(langMode).coerceAtLeast(0)

    fun launchRecord() {
        RecordingService.start(context, title, langMode, liveText)
        onStarted()
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) launchRecord()
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        ShunoAppBar(title = t("নতুন রেকর্ড", "New recording"), onBack = onBack)

        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            // Optional title field
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surface)
                    .border(1.dp, c.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = NotoSansBengali, fontSize = 16.sp, color = c.ink),
                    cursorBrush = SolidColor(c.green),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text(t("নাম দাও (না দিলেও চলবে)", "Title (optional)"), color = c.soft, fontSize = 16.sp)
                        }
                        inner()
                    },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("ভাষা", "Language"), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = c.ink)
                ShunoSegmentedControl(
                    options = labels,
                    selectedIndex = selectedIdx,
                    onSelect = { langMode = modes[it] },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(t("বলতে বলতেই লেখা দেখাও", "Live text"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                    Text(t("বন্ধ রাখলে চার্জ কম খরচ হয়", "Turn off to save battery"), fontSize = 14.sp, color = c.soft)
                }
                ShunoSwitch(checked = liveText, onCheckedChange = { liveText = it })
            }
        }

        Spacer(Modifier.weight(1f))
        Text(
            text = t("অন্যদের কথা রেকর্ড করার আগে তাদের জানাও।", "Tell people before you record them."),
            fontSize = 14.sp,
            color = c.soft,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 18.dp),
        )
        Box(
            modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(c.red)
                    .clickable {
                        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (micOk) {
                            launchRecord()
                        } else {
                            val reqs = mutableListOf(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                reqs.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permLauncher.launch(reqs.toTypedArray())
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(ShunoIcons.Mic, contentDescription = t("রেকর্ড করো", "Record"), tint = c.onRed, modifier = Modifier.size(40.dp))
            }
        }
    }
}

/** R2 (Active Recording) & R3 (Paused Recording) matching design/screens/R2.png & R3.png. */
@Composable
fun ActiveRecordingScreen(
    onBack: () -> Unit,
    onStoppedNavigateTranscript: (Long) -> Unit,
) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val state by RecordingService.state.collectAsState()
    val scroll = rememberScrollState()
    var lastTranscriptId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(state.transcriptId) {
        if (state.transcriptId != null) lastTranscriptId = state.transcriptId
    }

    // Auto-scroll live text
    LaunchedEffect(state.committedText, state.partialText) {
        scroll.animateScrollTo(scroll.maxValue)
    }

    val paused = state.isPaused
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        ShunoAppBar(
            title = state.title.ifEmpty { t("রেকর্ডিং", "Recording") },
            onBack = onBack,
            titleColor = c.soft,
        )

        // Hero 60sp timer
        Text(
            text = formatTimer(state.elapsedMs, isBn),
            fontFamily = AnekBangla,
            fontWeight = FontWeight.SemiBold,
            fontSize = 60.sp,
            color = if (paused) c.soft else c.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )

        // Edge-to-edge matra wave (red live vs muted flat when paused)
        MatraWave(
            modifier = Modifier.fillMaxWidth().height(110.dp).padding(vertical = 8.dp),
            mode = if (paused) MatraMode.FLAT else MatraMode.LIVE,
            color = if (paused) c.soft else c.red,
            amplitudeFraction = if (paused) 0f else (0.12f + state.level * 0.34f),
            strokeWidth = 4.5.dp,
        )

        if (state.languageMode == "smart" && state.isActive) {
            Text(
                text = t("খসড়া · শেষে ঠিক হবে", "Draft · improves when you stop"),
                fontSize = 13.sp,
                color = c.soft,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        if (state.silenced) {
            Text(
                text = t("অন্য অ্যাপ মাইক ব্যবহার করছে", "Another app is using the microphone"),
                fontSize = 14.sp,
                color = c.red,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        if (state.liveBehind) {
            Text(
                text = t("রেকর্ড চলছে। শেষে লেখা তৈরি হবে।", "Recording continues. Text will be ready at the end."),
                fontSize = 14.sp,
                color = c.green,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        // Two-tone live transcript
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 20.dp, vertical = 6.dp),
        ) {
            Text(
                text = buildAnnotatedString {
                    append(state.committedText)
                    if (!paused && state.partialText.isNotEmpty()) {
                        if (state.committedText.isNotEmpty()) append(' ')
                        withStyle(SpanStyle(color = c.soft)) { append(state.partialText) }
                    }
                },
                fontFamily = NotoSansBengali,
                fontSize = 20.sp,
                lineHeight = 34.sp,
                color = c.ink,
            )
        }

        // Bottom 3-button control row (anti-jump layout: Stop always centered!)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.Bottom,
        ) {
            // Left slot: Pause (R2) or Green Resume (R3)
            Column(modifier = Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(if (paused) c.green else c.tint)
                        .clickable {
                            RecordingService.sendAction(
                                context,
                                if (paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE,
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (paused) ShunoIcons.Mic else ShunoIcons.Pause,
                        contentDescription = if (paused) "Resume" else "Pause",
                        tint = if (paused) c.onGreen else c.ink,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (paused) t("আবার শুরু", "Resume") else t("থামাও", "Pause"),
                    fontSize = 13.sp,
                    color = c.soft,
                )
            }

            Spacer(Modifier.width(16.dp))

            // Center slot: Large red Stop button
            Column(modifier = Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(c.red)
                        .clickable {
                            val tid = lastTranscriptId
                            RecordingService.sendAction(context, RecordingService.ACTION_STOP)
                            if (tid != null) onStoppedNavigateTranscript(tid) else onBack()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ShunoIcons.Stop, contentDescription = "Stop", tint = c.onRed, modifier = Modifier.size(40.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text(t("শেষ করো", "Stop"), fontSize = 13.sp, color = c.soft)
            }

            Spacer(Modifier.width(16.dp))

            // Right slot: Bookmark in R2, empty spacer in R3 so Stop never shifts!
            Column(modifier = Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!paused) {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(c.tint)
                            .clickable { RecordingService.sendAction(context, RecordingService.ACTION_BOOKMARK) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(ShunoIcons.Bookmark, contentDescription = "Bookmark", tint = c.ink, modifier = Modifier.size(26.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(t("মনে রাখো", "Bookmark"), fontSize = 13.sp, color = c.soft)
                }
            }
        }
    }
}
