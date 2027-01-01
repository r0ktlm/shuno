package app.shuno.voice.ui.transcript

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import app.shuno.voice.ShunoApp
import app.shuno.voice.data.BookmarkEntity
import app.shuno.voice.data.ParagraphEntity
import app.shuno.voice.data.StoredWord
import app.shuno.voice.data.TranscriptEntity
import app.shuno.voice.ffi.Paragraph
import app.shuno.voice.ffi.WordOut
import app.shuno.voice.ffi.exportSrt
import app.shuno.voice.ffi.exportTxt
import app.shuno.voice.jobs.TranscriptionJobService
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoAppBar
import app.shuno.voice.ui.components.ShunoDivider
import app.shuno.voice.ui.components.ShunoIconButton
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoListRow
import app.shuno.voice.ui.components.ShunoOutlineButton
import app.shuno.voice.ui.components.ShunoPrimaryButton
import app.shuno.voice.ui.components.ShunoRadio
import app.shuno.voice.ui.components.ShunoSwitch
import app.shuno.voice.ui.components.ShunoTextButton
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.formatTimer
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TranscriptScreen(
    transcriptId: Long,
    onBack: () -> Unit,
) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()

    val transcript by app.repository.observeTranscript(transcriptId).collectAsState(initial = null)
    val paragraphs by app.repository.observeParagraphs(transcriptId).collectAsState(initial = emptyList())
    val bookmarks by app.repository.observeBookmarks(transcriptId).collectAsState(initial = emptyList())

    // Editing state (T2)
    var editingParaId by remember { mutableStateOf<Long?>(null) }
    var editingText by remember { mutableStateOf("") }
    var editingOriginalText by remember { mutableStateOf("") }

    // Title editing
    var showTitleDialog by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf("") }

    // Search inside transcript
    var showFindBar by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }

    // Overflow & dialogs
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDeleteAudioConfirm by remember { mutableStateOf(false) }

    // Sheets (T3 Speaker, T4 Share/Export)
    var speakerSheetPara by remember { mutableStateOf<ParagraphEntity?>(null) }
    var showShareSheet by remember { mutableStateOf(false) }

    // Audio playback via Media3 ExoPlayer
    val audioPath = transcript?.audioPath?.takeIf { File(it).isFile }
    val exoPlayer = remember(audioPath) {
        if (audioPath != null) {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(File(audioPath))))
                prepare()
            }
        } else {
            null
        }
    }
    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer?.release() }
    }

    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(transcript?.durationMs ?: 0L) }
    var speedIndex by remember { mutableStateOf(1) } // 1.0x
    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    LaunchedEffect(exoPlayer) {
        if (exoPlayer == null) return@LaunchedEffect
        while (true) {
            isPlaying = exoPlayer.isPlaying
            currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val d = exoPlayer.duration
            if (d > 0L) durationMs = d
            delay(80L)
        }
    }

    fun seekTo(ms: Long, autoPlay: Boolean = false) {
        val p = exoPlayer ?: return
        p.seekTo(ms.coerceAtLeast(0L))
        currentPosMs = ms.coerceAtLeast(0L)
        if (autoPlay && !p.isPlaying) p.play()
    }

    val item = transcript
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top AppBar
        ShunoAppBar(
            title = item?.title?.ifBlank { t("লিপি", "Transcript") } ?: t("লিপি", "Transcript"),
            onBack = {
                if (editingParaId != null) {
                    editingParaId = null
                } else {
                    onBack()
                }
            },
            actions = {
                ShunoIconButton(
                    icon = ShunoIcons.Share,
                    contentDescription = t("শেয়ার করো", "Share"),
                    onClick = { showShareSheet = true },
                    tint = c.ink,
                )
                Box {
                    ShunoIconButton(
                        icon = ShunoIcons.More,
                        contentDescription = t("আরও", "More"),
                        onClick = { showMoreMenu = true },
                        tint = c.ink,
                    )
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                        modifier = Modifier.background(c.surface),
                    ) {
                        DropdownMenuItem(
                            text = { Text(t("শিরোনাম বদলাও", "Rename"), fontFamily = NotoSansBengali, color = c.ink) },
                            onClick = {
                                showMoreMenu = false
                                titleDraft = item?.title.orEmpty()
                                showTitleDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(t("ভেতরে খুঁজো", "Find in transcript"), fontFamily = NotoSansBengali, color = c.ink) },
                            onClick = {
                                showMoreMenu = false
                                showFindBar = !showFindBar
                            },
                        )
                        if (audioPath != null) {
                            DropdownMenuItem(
                                text = { Text(t("আবার লেখো", "Transcribe again"), fontFamily = NotoSansBengali, color = c.ink) },
                                onClick = {
                                    showMoreMenu = false
                                    if (item != null) {
                                        TranscriptionJobService.enqueue(
                                            context = context,
                                            uri = Uri.fromFile(File(audioPath)),
                                            title = item.title,
                                            langMode = item.languageMode,
                                        )
                                        Toast.makeText(context, if (isBn) "আবার লেখা শুরু হয়েছে" else "Re-transcribing…", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(t("শুধু অডিও মুছো", "Delete audio only"), fontFamily = NotoSansBengali, color = c.ink) },
                                onClick = {
                                    showMoreMenu = false
                                    showDeleteAudioConfirm = true
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(t("লিপি মুছে ফেলো", "Delete transcript"), fontFamily = NotoSansBengali, color = c.red) },
                            onClick = {
                                showMoreMenu = false
                                showDeleteConfirm = true
                            },
                        )
                    }
                }
            },
        )

        // Processing progress banner if still refining
        if (item?.status == "PROCESSING") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.tint)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = t("গুছিয়ে লেখা হচ্ছে…", "Refining transcript…"),
                        fontFamily = NotoSansBengali,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = c.green,
                    )
                    Text(
                        text = n("${(item.progress * 100).toInt()}%"),
                        fontFamily = NotoSansBengali,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.green,
                    )
                }
                Spacer(Modifier.height(6.dp))
                MatraWave(
                    modifier = Modifier.fillMaxWidth().height(16.dp),
                    mode = MatraMode.PROGRESS,
                    color = c.green,
                    progress = item.progress,
                    strokeWidth = 3.dp,
                )
            }
        }

        // In-transcript search bar
        if (showFindBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.tint)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ShunoIcons.Search, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = findQuery,
                    onValueChange = { findQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink),
                    cursorBrush = SolidColor(c.green),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (findQuery.isEmpty()) {
                            Text(t("শব্দ খুঁজো…", "Find word…"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.soft)
                        }
                        inner()
                    },
                )
                ShunoIconButton(
                    icon = ShunoIcons.Close,
                    contentDescription = t("বন্ধ", "Close"),
                    onClick = {
                        findQuery = ""
                        showFindBar = false
                    },
                    tint = c.soft,
                )
            }
        }

        // Paragraphs list (T1 + T2 inline edit band)
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
        ) {
            if (paragraphs.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (item?.status == "PROCESSING") {
                                t("কথা লেখা হচ্ছে, একটু অপেক্ষা করো…", "Transcribing, please wait…")
                            } else {
                                t("কোনো লেখা পাওয়া যায়নি।", "No text in this transcript yet.")
                            },
                            fontFamily = NotoSansBengali,
                            fontSize = 16.sp,
                            color = c.soft,
                        )
                    }
                }
            }

            items(paragraphs, key = { it.id }) { para ->
                val isEditing = editingParaId == para.id
                val dimOthers = editingParaId != null && !isEditing
                val words = remember(para.wordsJson) { app.repository.decodeStoredWords(para.wordsJson) }

                if (isEditing) {
                    // T2: Full-bleed elevated edit band with top/bottom green borders
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .background(c.surface)
                            .border(width = 1.5.dp, color = c.green)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = formatTimer(para.startMs, isBn),
                                fontFamily = NotoSansBengali,
                                fontSize = 13.sp,
                                color = c.green,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (exoPlayer != null) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(c.tint)
                                        .clickable { seekTo(para.startMs, autoPlay = true) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(ShunoIcons.Play, contentDescription = null, tint = c.green, modifier = Modifier.size(14.dp))
                                    Text(
                                        text = t("শোনো", "Listen"),
                                        fontFamily = NotoSansBengali,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.green,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        BasicTextField(
                            value = editingText,
                            onValueChange = { editingText = it },
                            textStyle = TextStyle(
                                fontFamily = NotoSansBengali,
                                fontSize = 18.sp,
                                lineHeight = 30.sp,
                                color = c.ink,
                            ),
                            cursorBrush = SolidColor(c.green),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { editingText = editingOriginalText }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(ShunoIcons.Undo, contentDescription = null, tint = c.soft, modifier = Modifier.size(18.dp))
                                Text(
                                    text = t("আগের মতো", "Undo"),
                                    fontFamily = NotoSansBengali,
                                    fontSize = 14.sp,
                                    color = c.soft,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ShunoTextButton(
                                    text = t("বাতিল", "Cancel"),
                                    onClick = { editingParaId = null },
                                    color = c.soft,
                                )
                                ShunoPrimaryButton(
                                    text = t("সংরক্ষণ", "Save"),
                                    small = true,
                                    onClick = {
                                        val updated = editingText.trim()
                                        editingParaId = null
                                        if (updated.isNotEmpty() && updated != para.text) {
                                            scope.launch {
                                                app.repository.updateParagraphEdited(para, updated)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else {
                    // T1: Normal paragraph row
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (dimOthers) 0.4f else 1f)
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = formatTimer(para.startMs, isBn),
                                    fontFamily = NotoSansBengali,
                                    fontSize = 13.sp,
                                    color = c.soft,
                                    modifier = Modifier.clickable { seekTo(para.startMs, autoPlay = true) },
                                )
                                val speakerLabel = para.speaker?.takeIf { it.isNotBlank() }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(c.tint)
                                        .clickable { speakerSheetPara = para }
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = speakerLabel ?: t("নাম দাও", "Add speaker"),
                                        fontFamily = NotoSansBengali,
                                        fontSize = 12.sp,
                                        fontWeight = if (speakerLabel != null) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (speakerLabel != null) c.green else c.soft,
                                    )
                                }
                            }
                            Icon(
                                imageVector = ShunoIcons.Edit,
                                contentDescription = t("সম্পাদনা", "Edit"),
                                tint = c.soft,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable {
                                        editingParaId = para.id
                                        editingText = para.text
                                        editingOriginalText = para.text
                                    },
                            )
                        }

                        Spacer(Modifier.height(6.dp))

                        if (words.isNotEmpty() && findQuery.isBlank()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                words.forEach { w ->
                                    val isSpoken = exoPlayer != null &&
                                        currentPosMs in w.s..w.e.coerceAtLeast(w.s + 120L)
                                    Text(
                                        text = w.t,
                                        fontFamily = NotoSansBengali,
                                        fontSize = 18.sp,
                                        lineHeight = 30.sp,
                                        color = c.ink,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isSpoken) c.gold.copy(alpha = 0.45f) else Color.Transparent)
                                            .clickable { seekTo(w.s, autoPlay = true) }
                                            .padding(horizontal = if (isSpoken) 2.dp else 0.dp),
                                    )
                                }
                            }
                        } else {
                            val isMatch = findQuery.isNotBlank() &&
                                para.text.contains(findQuery, ignoreCase = true)
                            Text(
                                text = para.text,
                                fontFamily = NotoSansBengali,
                                fontSize = 18.sp,
                                lineHeight = 30.sp,
                                color = c.ink,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isMatch) c.gold.copy(alpha = 0.45f) else Color.Transparent)
                                    .clickable {
                                        editingParaId = para.id
                                        editingText = para.text
                                        editingOriginalText = para.text
                                    },
                            )
                        }
                    }
                }
            }
        }

        // Bottom Audio Player Bar (when audio file exists)
        if (exoPlayer != null) {
            ShunoDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                val safeDur = durationMs.coerceAtLeast(1L)
                // Seekbar with amber bookmark markers
                Box(modifier = Modifier.fillMaxWidth()) {
                    Slider(
                        value = (currentPosMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f),
                        onValueChange = { frac ->
                            val target = (frac * safeDur).toLong()
                            exoPlayer.seekTo(target)
                            currentPosMs = target
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = c.green,
                            activeTrackColor = c.green,
                            inactiveTrackColor = c.line,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (bookmarks.isNotEmpty()) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .align(Alignment.TopCenter)
                                .padding(horizontal = 10.dp),
                        ) {
                            bookmarks.forEach { bm ->
                                val x = (bm.atMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) * size.width
                                drawCircle(color = c.gold, radius = 4.dp.toPx(), center = Offset(x, size.height / 2f))
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(formatTimer(currentPosMs, isBn), fontFamily = NotoSansBengali, fontSize = 12.sp, color = c.soft)
                    Text(formatTimer(durationMs, isBn), fontFamily = NotoSansBengali, fontSize = 12.sp, color = c.soft)
                }

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Speed toggle
                    val spd = speeds[speedIndex]
                    val spdLabel = if (spd == 1.0f) "1×" else "${spd}×"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.tint)
                            .clickable {
                                speedIndex = (speedIndex + 1) % speeds.size
                                exoPlayer.playbackParameters = PlaybackParameters(speeds[speedIndex])
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(n(spdLabel), fontFamily = NotoSansBengali, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.ink)
                    }

                    ShunoIconButton(
                        icon = ShunoIcons.Back5,
                        contentDescription = "-5s",
                        onClick = { seekTo((currentPosMs - 5000L).coerceAtLeast(0L)) },
                        tint = c.ink,
                    )

                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(c.green)
                            .clickable {
                                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) ShunoIcons.Pause else ShunoIcons.Play,
                            contentDescription = if (isPlaying) t("থামাও", "Pause") else t("শোনো", "Play"),
                            tint = c.onGreen,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    ShunoIconButton(
                        icon = ShunoIcons.Forward5,
                        contentDescription = "+5s",
                        onClick = { seekTo((currentPosMs + 5000L).coerceAtMost(safeDur)) },
                        tint = c.ink,
                    )

                    // Spacer matching speed chip width
                    Spacer(Modifier.width(42.dp))
                }
            }
        }
    }

    // Rename title dialog
    if (showTitleDialog && item != null) {
        AlertDialog(
            onDismissRequest = { showTitleDialog = false },
            containerColor = c.surface,
            title = { Text(t("শিরোনাম বদলাও", "Rename transcript"), fontFamily = AnekBangla, color = c.ink) },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showTitleDialog = false
                        if (titleDraft.isNotBlank()) {
                            scope.launch { app.repository.updateTitle(item.id, titleDraft) }
                        }
                    },
                ) { Text(t("সংরক্ষণ", "Save"), color = c.green, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { showTitleDialog = false }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }

    // Delete audio only confirmation
    if (showDeleteAudioConfirm && item != null) {
        AlertDialog(
            onDismissRequest = { showDeleteAudioConfirm = false },
            containerColor = c.surface,
            title = { Text(t("শুধু অডিও মুছবে?", "Delete audio only?"), fontFamily = AnekBangla, color = c.ink) },
            text = {
                Text(
                    t("অডিও ফাইল মুছে যাবে, তবে লেখাটি থেকে যাবে।", "The audio file will be deleted, but your transcript text will remain."),
                    fontFamily = NotoSansBengali,
                    color = c.soft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAudioConfirm = false
                        exoPlayer?.stop()
                        scope.launch { app.repository.deleteAudioOnly(item.id) }
                    },
                ) { Text(t("মুছো", "Delete"), color = c.red, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAudioConfirm = false }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }

    // Delete transcript confirmation
    if (showDeleteConfirm && item != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = c.surface,
            title = { Text(t("লিপি মুছে ফেলবে?", "Delete transcript?"), fontFamily = AnekBangla, color = c.ink) },
            text = {
                Text(
                    t("এই লেখা ও এর অডিও ফোন থেকে স্থায়ীভাবে মুছে যাবে।", "This transcript and its audio will be permanently deleted from your phone."),
                    fontFamily = NotoSansBengali,
                    color = c.soft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        exoPlayer?.stop()
                        scope.launch {
                            app.repository.deleteTranscript(item.id)
                            onBack()
                        }
                    },
                ) { Text(t("মুছো", "Delete"), color = c.red, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }

    // T3: Speaker Picker Bottom Sheet
    speakerSheetPara?.let { targetPara ->
        SpeakerPickerSheet(
            targetPara = targetPara,
            existingSpeakers = paragraphs.mapNotNull { it.speaker?.takeIf { s -> s.isNotBlank() } }.distinct(),
            onDismiss = { speakerSheetPara = null },
            onApply = { name, applyDownward ->
                speakerSheetPara = null
                scope.launch {
                    if (applyDownward) {
                        app.repository.applySpeakerDownward(transcriptId, targetPara.id, name)
                    } else {
                        app.repository.updateParagraphSpeaker(targetPara.id, name)
                    }
                }
            },
        )
    }

    // T4: Share & Export Bottom Sheet
    if (showShareSheet && item != null) {
        ShareExportSheet(
            transcript = item,
            paragraphs = paragraphs,
            decodeWords = { app.repository.decodeStoredWords(it) },
            onDismiss = { showShareSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerPickerSheet(
    targetPara: ParagraphEntity,
    existingSpeakers: List<String>,
    onDismiss: () -> Unit,
    onApply: (String?, Boolean) -> Unit,
) {
    val c = LocalShunoColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selected by remember { mutableStateOf(targetPara.speaker) }
    var newName by remember { mutableStateOf("") }
    var showNewInput by remember { mutableStateOf(false) }
    var applyDownward by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = t("কে বলছে?", "Who is speaking?"),
                fontFamily = AnekBangla,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                color = c.ink,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = t(
                    "শুনো নিজে থেকে বক্তা আলাদা করে না — আপনি চাইলে নাম দিতে পারেন।",
                    "Shuno does not separate speakers automatically — you can label them here.",
                ),
                fontFamily = NotoSansBengali,
                fontSize = 13.sp,
                color = c.soft,
            )
            Spacer(Modifier.height(14.dp))

            // None option
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selected = null }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShunoRadio(selected = selected == null)
                Text(t("নাম নেই", "No speaker"), fontFamily = NotoSansBengali, fontSize = 16.sp, color = c.ink)
            }

            existingSpeakers.forEach { sp ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selected = sp }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShunoRadio(selected = selected == sp)
                    Text(sp, fontFamily = NotoSansBengali, fontSize = 16.sp, color = c.ink)
                }
            }

            if (showNewInput) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text(t("বক্তার নাম", "Speaker name"), fontFamily = NotoSansBengali) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    ShunoPrimaryButton(
                        text = t("যোগ", "Add"),
                        small = true,
                        enabled = newName.isNotBlank(),
                        onClick = {
                            selected = newName.trim()
                            showNewInput = false
                            newName = ""
                        },
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showNewInput = true }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(ShunoIcons.Plus, contentDescription = null, tint = c.green, modifier = Modifier.size(20.dp))
                    Text(
                        text = t("নতুন নাম যোগ করো", "Add new name"),
                        fontFamily = NotoSansBengali,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.green,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            ShunoDivider()
            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = t("এখান থেকে নিচে সবখানে দাও", "Apply from here downward"),
                        fontFamily = NotoSansBengali,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = c.ink,
                    )
                    Text(
                        text = t("পরের নাম দেওয়া অনুচ্ছেদের আগে থামবে", "Stops before the next named paragraph"),
                        fontFamily = NotoSansBengali,
                        fontSize = 12.sp,
                        color = c.soft,
                    )
                }
                ShunoSwitch(checked = applyDownward, onCheckedChange = { applyDownward = it })
            }

            Spacer(Modifier.height(18.dp))
            ShunoPrimaryButton(
                text = t("ঠিক আছে", "Apply"),
                onClick = { onApply(selected, applyDownward) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareExportSheet(
    transcript: TranscriptEntity,
    paragraphs: List<ParagraphEntity>,
    decodeWords: (String) -> List<StoredWord>,
    onDismiss: () -> Unit,
) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var includeTimes by remember { mutableStateOf(true) }
    var includeSpeakers by remember { mutableStateOf(true) }
    var pendingSaveContent by remember { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val content = pendingSaveContent
        pendingSaveContent = null
        if (uri != null && content != null) {
            scope.launch(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, if (isBn) "ফাইল সংরক্ষণ হয়েছে" else "File saved", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun buildTxt(): String {
        val rustParas = paragraphs.map { p ->
            Paragraph(
                startMs = p.startMs.coerceAtLeast(0L).toUInt(),
                endMs = p.endMs.coerceAtLeast(p.startMs).toUInt(),
                speaker = p.speaker,
                text = p.text,
            )
        }
        return exportTxt(rustParas, includeTimes, includeSpeakers)
    }

    fun buildSrt(): String {
        val allWords = mutableListOf<WordOut>()
        paragraphs.forEachIndexed { pIdx, p ->
            val stored = decodeWords(p.wordsJson)
            if (stored.isNotEmpty()) {
                stored.forEachIndexed { wIdx, w ->
                    allWords.add(
                        WordOut(
                            text = w.t,
                            startMs = w.s.coerceAtLeast(0L).toUInt(),
                            endMs = w.e.coerceAtLeast(w.s + 1L).toUInt(),
                            lang = w.lang,
                            noSpaceBefore = w.j,
                            paragraphBefore = pIdx > 0 && wIdx == 0,
                        )
                    )
                }
            } else if (p.text.isNotBlank()) {
                allWords.add(
                    WordOut(
                        text = p.text,
                        startMs = p.startMs.coerceAtLeast(0L).toUInt(),
                        endMs = p.endMs.coerceAtLeast(p.startMs + 500L).toUInt(),
                        lang = "bn",
                        noSpaceBefore = false,
                        paragraphBefore = pIdx > 0,
                    )
                )
            }
        }
        return exportSrt(allWords)
    }

    fun shareTextFile(fileName: String, content: String, mime: String) {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, if (isBn) "শেয়ার করো" else "Share"))
    }

    val safeName = transcript.title.replace(Regex("[^a-zA-Z0-9\\u0980-\\u09FF _-]"), "_").ifBlank { "shuno" }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = t("শেয়ার ও এক্সপোর্ট", "Share & Export"),
                fontFamily = AnekBangla,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )

            // Toggles
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t("সময় সহ", "Include timestamps"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink)
                ShunoSwitch(checked = includeTimes, onCheckedChange = { includeTimes = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t("বক্তার নাম সহ", "Include speaker names"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink)
                ShunoSwitch(checked = includeSpeakers, onCheckedChange = { includeSpeakers = it })
            }

            Spacer(Modifier.height(6.dp))
            ShunoDivider()

            ShunoListRow(
                title = t("লেখা কপি করো", "Copy text"),
                subtitle = t("ক্লিপবোর্ডে কপি হবে", "Copies formatted text to clipboard"),
                leadingIcon = ShunoIcons.Copy,
                onClick = {
                    val txt = buildTxt()
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Shuno", txt))
                    Toast.makeText(context, if (isBn) "কপি করা হয়েছে" else "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    onDismiss()
                },
            )

            ShunoListRow(
                title = t("TXT ফাইল হিসেবে শেয়ার", "Share as TXT file"),
                subtitle = "$safeName.txt",
                leadingIcon = ShunoIcons.TextLines,
                trailing = {
                    ShunoTextButton(
                        text = t("সেভ", "Save"),
                        onClick = {
                            pendingSaveContent = buildTxt()
                            saveLauncher.launch("$safeName.txt")
                        },
                    )
                },
                onClick = {
                    shareTextFile("$safeName.txt", buildTxt(), "text/plain")
                    onDismiss()
                },
            )

            ShunoListRow(
                title = t("SRT সাবটাইটেল ফাইল", "SRT subtitles file"),
                subtitle = "$safeName.srt",
                leadingIcon = ShunoIcons.Captions,
                trailing = {
                    ShunoTextButton(
                        text = t("সেভ", "Save"),
                        onClick = {
                            pendingSaveContent = buildSrt()
                            saveLauncher.launch("$safeName.srt")
                        },
                    )
                },
                onClick = {
                    shareTextFile("$safeName.srt", buildSrt(), "application/x-subrip")
                    onDismiss()
                },
            )

            val audioFile = transcript.audioPath?.let { File(it) }?.takeIf { it.isFile }
            if (audioFile != null) {
                ShunoListRow(
                    title = t("অডিও ফাইল শেয়ার", "Share audio file"),
                    subtitle = audioFile.name,
                    leadingIcon = ShunoIcons.AudioEq,
                    showDivider = false,
                    onClick = {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", audioFile)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "audio/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, if (isBn) "অডিও শেয়ার করো" else "Share audio"))
                        onDismiss()
                    },
                )
            }
        }
    }
}
