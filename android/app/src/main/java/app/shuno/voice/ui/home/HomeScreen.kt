package app.shuno.voice.ui.home

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.shuno.voice.ShunoApp
import app.shuno.voice.bubble.BubbleService
import app.shuno.voice.data.TranscriptEntity
import app.shuno.voice.data.TranscriptListItem
import app.shuno.voice.record.RecordingService
import app.shuno.voice.typing.ShunoAccessibilityService
import app.shuno.voice.ui.components.FloatingBubbleBadge
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoDivider
import app.shuno.voice.ui.components.ShunoIconButton
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoSectionLabel
import app.shuno.voice.ui.components.ShunoSwitch
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.formatDuration
import app.shuno.voice.ui.theme.formatTimer
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** H1 (populated) & H2 (empty) Home screen matching design/screens/H1.png & H2.png. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    app: ShunoApp,
    onOpenSettings: () -> Unit,
    onOpenAccessibilityFix: () -> Unit,
    onStartNewRecord: () -> Unit,
    onOpenActiveRecord: () -> Unit,
    onPickImportFile: () -> Unit,
    onOpenTranscript: (Long) -> Unit,
) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val allItems by app.repository.observeAll().collectAsState(initial = emptyList())
    val recState by RecordingService.state.collectAsState()
    val bubbleRunning by BubbleService.isRunning.collectAsState()
    val accConnected by ShunoAccessibilityService.connected.collectAsState()

    var searching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<TranscriptListItem>>(emptyList()) }
    var recoverable by remember { mutableStateOf<List<TranscriptEntity>>(emptyList()) }
    var deleteCandidate by remember { mutableStateOf<TranscriptListItem?>(null) }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && (accConnected || Settings.canDrawOverlays(context))) {
            BubbleService.start(context)
        }
    }

    LaunchedEffect(Unit) {
        if (!recState.isActive) {
            recoverable = withContext(Dispatchers.IO) { app.repository.findAndRepairUnfinishedRecordings() }
        }
    }

    LaunchedEffect(searchQuery, searching) {
        if (searching && searchQuery.isNotBlank()) {
            searchResults = withContext(Dispatchers.IO) { app.repository.search(searchQuery) }
        } else {
            searchResults = emptyList()
        }
    }

    val displayed = if (searching && searchQuery.isNotBlank()) searchResults else allItems

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        // Top Header (H1/H2: bold primary-ink wordmark + search + sliders settings)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (searching) {
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = NotoSansBengali, fontSize = 18.sp, color = c.ink),
                    cursorBrush = SolidColor(c.green),
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                    decorationBox = { inner ->
                        if (searchQuery.isEmpty()) {
                            Text(t("লেখা খোঁজো…", "Search transcripts…"), fontSize = 18.sp, color = c.soft)
                        }
                        inner()
                    },
                )
                ShunoIconButton(
                    icon = ShunoIcons.Close,
                    contentDescription = "Close search",
                    onClick = { searching = false; searchQuery = "" },
                )
            } else {
                Text(
                    text = t("শুনো", "Shuno"),
                    fontFamily = AnekBangla,
                    fontWeight = FontWeight.Bold,
                    fontSize = 34.sp,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                ShunoIconButton(
                    icon = ShunoIcons.Search,
                    contentDescription = t("খোঁজো", "Search"),
                    onClick = { searching = true },
                )
                ShunoIconButton(
                    icon = ShunoIcons.Settings,
                    contentDescription = t("সেটিংস", "Settings"),
                    onClick = onOpenSettings,
                )
            }
        }

        // Floating button strip (exact H1/H2 layout: deep green badge + title/status + ShunoSwitch)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
                .clickable {
                    if (!accConnected && !Settings.canDrawOverlays(context)) onOpenAccessibilityFix()
                }
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            FloatingBubbleBadge(size = 46.dp)
            Column(modifier = Modifier.weight(1f)) {
                Text(t("ফ্লোটিং বাটন", "Floating button"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                Text(
                    text = when {
                        bubbleRunning -> t("চালু। যেকোনো অ্যাপে বলে লেখো", "On. Type by voice in any app")
                        !accConnected && !Settings.canDrawOverlays(context) -> t("চালু করতে অনুমতি দরকার", "Needs permission to turn on")
                        else -> t("বন্ধ আছে", "Off")
                    },
                    fontSize = 14.sp,
                    color = c.soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ShunoSwitch(
                checked = bubbleRunning,
                onCheckedChange = { turnOn ->
                    if (turnOn) {
                        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (!micOk) {
                            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (!accConnected && !Settings.canDrawOverlays(context)) {
                            onOpenAccessibilityFix()
                        } else {
                            BubbleService.start(context)
                        }
                    } else {
                        BubbleService.stop(context)
                    }
                },
            )
        }
        ShunoDivider()

        // Crash recovery banner if unfinished recording exists
        if (recoverable.isNotEmpty() && !recState.isActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.red.copy(alpha = 0.12f))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = t("অসম্পূর্ণ রেকর্ড পাওয়া গেছে", "Unfinished recording found"),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.red,
                )
                TextButton(onClick = {
                    val first = recoverable.first()
                    RecordingService.recover(context, first.id)
                    recoverable = recoverable.drop(1)
                }) {
                    Text(t("উদ্ধার করো", "Recover"), color = c.red, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Main history list (H1) or empty state (H2)
        if (displayed.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MatraWave(
                    modifier = Modifier.fillMaxWidth().height(36.dp),
                    mode = MatraMode.FLAT,
                    color = c.line,
                    strokeWidth = 5.dp,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (searching) {
                        t("কোনো মিল পাওয়া যায়নি।", "No matches found.")
                    } else {
                        t("এখনো কিছু নেই।\nএকটা রেকর্ড করে দেখো।", "Nothing here yet.\nTry a recording.")
                    },
                    fontFamily = NotoSansBengali,
                    fontSize = 18.sp,
                    lineHeight = 28.sp,
                    color = c.soft,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 40.dp),
                )
            }
        } else {
            val grouped = remember(displayed, isBn) { groupByDate(displayed, isBn) }
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                grouped.forEach { (header, rows) ->
                    item(key = "hdr_$header") { ShunoSectionLabel(header) }
                    items(rows, key = { it.id }) { item ->
                        var rowMenuOpen by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenTranscript(item.id) },
                                    onLongClick = { deleteCandidate = item },
                                )
                                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                    color = c.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.status == "PROCESSING") {
                                    val pct = (item.progress * 100).toInt().coerceIn(0, 99)
                                    Text(
                                        text = t("লেখা হচ্ছে, ${n("$pct")}%", "Writing, $pct%"),
                                        fontSize = 14.sp,
                                        color = c.soft,
                                    )
                                    MatraWave(
                                        modifier = Modifier.fillMaxWidth().height(16.dp).padding(vertical = 2.dp),
                                        mode = MatraMode.PROGRESS,
                                        progress = item.progress,
                                        color = c.green,
                                        strokeWidth = 2.5.dp,
                                        amplitudeFraction = 0.38f,
                                    )
                                } else {
                                    val preview = when (item.status) {
                                        "FAILED" -> t("আবার চেষ্টা দরকার", "Needs attention")
                                        else -> item.previewText ?: ""
                                    }
                                    if (preview.isNotEmpty()) {
                                        Text(
                                            text = preview,
                                            fontSize = 14.sp,
                                            color = if (item.status == "FAILED") c.red else c.soft,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                val typeStr = if (item.type == "IMPORT") t("ফাইল", "File") else t("রেকর্ড", "Recording")
                                Text(
                                    text = "${formatDuration(item.durationMs, isBn)} · $typeStr",
                                    fontSize = 13.sp,
                                    color = c.soft,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }

                            Box {
                                ShunoIconButton(
                                    icon = ShunoIcons.More,
                                    contentDescription = t("আরও", "More"),
                                    tint = c.soft,
                                    onClick = { rowMenuOpen = true },
                                )
                                DropdownMenu(
                                    expanded = rowMenuOpen,
                                    onDismissRequest = { rowMenuOpen = false },
                                    modifier = Modifier.background(c.surface),
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(t("শেয়ার করো", "Share"), fontFamily = NotoSansBengali, color = c.ink) },
                                        onClick = {
                                            rowMenuOpen = false
                                            scope.launch {
                                                val paras = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                                    app.database.shunoDao().getParagraphs(item.id)
                                                }
                                                val fullText = paras.joinToString("\n\n") { it.text }.ifBlank { item.previewText.orEmpty() }
                                                if (fullText.isNotBlank()) {
                                                    val send = Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(Intent.EXTRA_SUBJECT, item.title)
                                                        putExtra(Intent.EXTRA_TEXT, fullText)
                                                    }
                                                    context.startActivity(Intent.createChooser(send, if (isBn) "শেয়ার করো" else "Share"))
                                                }
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(t("কপি করো", "Copy text"), fontFamily = NotoSansBengali, color = c.ink) },
                                        onClick = {
                                            rowMenuOpen = false
                                            scope.launch {
                                                val paras = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                                    app.database.shunoDao().getParagraphs(item.id)
                                                }
                                                val fullText = paras.joinToString("\n\n") { it.text }.ifBlank { item.previewText.orEmpty() }
                                                if (fullText.isNotBlank()) {
                                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    cm.setPrimaryClip(ClipData.newPlainText("Shuno", fullText))
                                                    Toast.makeText(context, if (isBn) "কপি করা হয়েছে" else "Copied", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(t("মুছে ফেলো", "Delete"), fontFamily = NotoSansBengali, color = c.red) },
                                        onClick = {
                                            rowMenuOpen = false
                                            deleteCandidate = item
                                        },
                                    )
                                }
                            }
                        }
                        ShunoDivider()
                    }
                }
            }
        }

        // Active recording red bar (H1 spec: 48dp red bar above dock when recording in background)
        if (recState.isActive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(c.red)
                    .clickable(onClick = onOpenActiveRecord)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = t("রেকর্ড চলছে", "Recording") + " · ${formatTimer(recState.elapsedMs, isBn)}",
                    color = c.onRed,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                Text(t("খোলো", "Open"), color = c.onRed, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }

        // Bottom 2-tile dock (exact H1/H2 geometry: 62% green Record tile with wave + 38% tint Import tile)
        ShunoDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surface)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Left Record tile
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(92.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(c.green)
                    .clickable {
                        if (recState.isActive) onOpenActiveRecord() else onStartNewRecord()
                    }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                MatraWave(
                    modifier = Modifier.fillMaxWidth(0.75f).height(26.dp),
                    mode = MatraMode.LIVE,
                    color = c.onGreen,
                    strokeWidth = 3.dp,
                    amplitudeFraction = 0.35f,
                    animate = false,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(ShunoIcons.Mic, contentDescription = null, tint = c.onGreen, modifier = Modifier.size(22.dp))
                    Text(
                        text = t("রেকর্ড করো", "Record"),
                        fontFamily = AnekBangla,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp,
                        color = c.onGreen,
                    )
                }
            }

            // Right Import tile
            Column(
                modifier = Modifier
                    .width(120.dp)
                    .height(92.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(c.tint)
                    .clickable(onClick = onPickImportFile)
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(ShunoIcons.FileImport, contentDescription = null, tint = c.green, modifier = Modifier.size(26.dp))
                Text(
                    text = t("ফাইল আনো", "Import file"),
                    fontFamily = NotoSansBengali,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = c.green,
                    maxLines = 1,
                )
            }
        }
    }

    // Delete confirmation dialog
    deleteCandidate?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(t("মুছে ফেলবে?", "Delete transcript?")) },
            text = { Text(item.title) },
            confirmButton = {
                TextButton(onClick = {
                    deleteCandidate = null
                    scope.launch(Dispatchers.IO) { app.repository.deleteTranscript(item.id) }
                }) { Text(t("মুছো", "Delete"), color = c.red) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text(t("বাতিল", "Cancel")) }
            },
        )
    }
}

private fun groupByDate(items: List<TranscriptListItem>, isBn: Boolean): List<Pair<String, List<TranscriptListItem>>> {
    val todayCal = Calendar.getInstance()
    val yestCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val fmt = SimpleDateFormat("d MMM yyyy", if (isBn) Locale.forLanguageTag("bn-BD") else Locale.US)

    val map = linkedMapOf<String, MutableList<TranscriptListItem>>()
    for (item in items) {
        val cal = Calendar.getInstance().apply { timeInMillis = item.createdAt }
        val key = when {
            sameDay(cal, todayCal) -> if (isBn) "আজ" else "Today"
            sameDay(cal, yestCal) -> if (isBn) "গতকাল" else "Yesterday"
            else -> fmt.format(Date(item.createdAt))
        }
        map.getOrPut(key) { mutableListOf() }.add(item)
    }
    return map.entries.map { it.key to it.value }
}

private fun sameDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
