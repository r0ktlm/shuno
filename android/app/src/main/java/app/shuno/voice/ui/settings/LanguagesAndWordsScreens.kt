package app.shuno.voice.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.shuno.voice.ShunoApp
import app.shuno.voice.core.DownloadProgress
import app.shuno.voice.core.LanguageCatalog
import app.shuno.voice.core.LanguagePackInfo
import app.shuno.voice.data.ShunoSettings
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoAppBar
import app.shuno.voice.ui.components.ShunoDivider
import app.shuno.voice.ui.components.ShunoIconButton
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoSectionLabel
import app.shuno.voice.ui.components.ShunoSegmentedControl
import app.shuno.voice.ui.components.ShunoTextButton
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * L1: Languages screen — full human-readable language names as primary title, language codes below,
 * and live percentage + MB download progress alongside the MatraWave animation.
 */
@Composable
fun LanguagesScreen(onBack: () -> Unit) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var packs by remember { mutableStateOf<List<LanguagePackInfo>>(emptyList()) }
    var downloadingFile by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf(DownloadProgress(0f, 0L, 0L)) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var meteredConfirmPack by remember { mutableStateOf<LanguagePackInfo?>(null) }
    var deleteConfirmPack by remember { mutableStateOf<LanguagePackInfo?>(null) }

    fun reload() {
        packs = app.languageCatalog.loadOfflineCatalog()
    }

    LaunchedEffect(Unit) { reload() }

    fun isMeteredNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun startDownload(pack: LanguagePackInfo) {
        downloadJob?.cancel()
        downloadingFile = pack.fileName
        downloadProgress = DownloadProgress(0.02f, 0L, 0L)
        downloadJob = scope.launch {
            try {
                app.languageCatalog.downloadAndInstallPack(pack) { p ->
                    downloadProgress = p
                }
                app.engineHost.refreshEngine()
                reload()
                Toast.makeText(context, if (isBn) "ভাষা নামানো হয়েছে" else "Language installed", Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Toast.makeText(context, t.message ?: "Download failed", Toast.LENGTH_LONG).show()
            } finally {
                downloadingFile = null
                downloadProgress = DownloadProgress(0f, 0L, 0L)
            }
        }
    }

    val filtered = remember(packs, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) packs
        else packs.filter { pack ->
            pack.languages.any { code ->
                val (nat, eng) = LanguageCatalog.nativeName(code)
                code.lowercase().contains(q) || nat.lowercase().contains(q) || eng.lowercase().contains(q)
            }
        }
    }

    val installed = filtered.filter { it.isInstalled }
    val available = filtered.filter { !it.isInstalled }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        ShunoAppBar(title = t("ভাষা", "Languages"), onBack = onBack)

        // Search box
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(c.tint)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ShunoIcons.Search, contentDescription = null, tint = c.soft, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = TextStyle(fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink),
                cursorBrush = SolidColor(c.green),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(t("ভাষা খুঁজো…", "Search languages…"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.soft)
                    }
                    inner()
                },
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (installed.isNotEmpty()) {
                item { ShunoSectionLabel(t("ফোনে আছে (অফলাইন)", "On this phone (offline)")) }

                items(installed, key = { "inst_${it.fileName}" }) { pack ->
                    val primary = LanguageCatalog.displayTitle(pack.languages)
                    val codes = LanguageCatalog.displayCodes(pack.languages)
                    val mb = (pack.installedSizeBytes / (1024.0 * 1024.0)).let { "%.0f MB".format(it) }
                    val secondary = "$codes · $mb"

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(primary, fontFamily = NotoSansBengali, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                                Text(secondary, fontFamily = NotoSansBengali, fontSize = 13.sp, color = c.soft)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(ShunoIcons.Check, contentDescription = null, tint = c.green, modifier = Modifier.size(18.dp))
                                ShunoIconButton(
                                    icon = ShunoIcons.Trash,
                                    contentDescription = t("মুছো", "Remove"),
                                    tint = c.soft,
                                    onClick = { deleteConfirmPack = pack },
                                )
                            }
                        }
                        ShunoDivider()
                    }
                }
            }

            if (available.isNotEmpty()) {
                item { ShunoSectionLabel(t("নামানো যায় (ইন্টারনেট লাগবে)", "Available to download")) }

                items(available, key = { "avail_${it.fileName}" }) { pack ->
                    val primary = LanguageCatalog.displayTitle(pack.languages)
                    val codes = LanguageCatalog.displayCodes(pack.languages)
                    val isThisDownloading = downloadingFile == pack.fileName

                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(primary, fontFamily = NotoSansBengali, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                                Text(codes, fontFamily = NotoSansBengali, fontSize = 13.sp, color = c.soft)
                                if (isThisDownloading) {
                                    Spacer(Modifier.height(8.dp))
                                    val pct = (downloadProgress.fraction * 100).toInt().coerceIn(0, 100)
                                    val progressText = if (downloadProgress.verifying) {
                                        t("যাচাই করা হচ্ছে… ${n("$pct")}%", "Verifying… $pct%")
                                    } else if (downloadProgress.totalBytes > 0L) {
                                        val dlMb = downloadProgress.downloadedBytes / (1024.0 * 1024.0)
                                        val totMb = downloadProgress.totalBytes / (1024.0 * 1024.0)
                                        n("$pct% · %.1f / %.1f MB".format(dlMb, totMb))
                                    } else {
                                        n("$pct%")
                                    }
                                    Text(
                                        text = progressText,
                                        fontFamily = NotoSansBengali,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = c.green,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    MatraWave(
                                        modifier = Modifier.fillMaxWidth().height(16.dp),
                                        mode = MatraMode.PROGRESS,
                                        color = c.green,
                                        progress = downloadProgress.fraction,
                                        strokeWidth = 3.dp,
                                    )
                                }
                            }
                            if (isThisDownloading) {
                                ShunoTextButton(
                                    text = t("বাতিল", "Cancel"),
                                    color = c.red,
                                    onClick = {
                                        downloadJob?.cancel()
                                        downloadingFile = null
                                    },
                                )
                            } else {
                                ShunoIconButton(
                                    icon = ShunoIcons.Download,
                                    contentDescription = t("নামাও", "Download"),
                                    tint = if (downloadingFile == null) c.green else c.soft,
                                    onClick = {
                                        if (downloadingFile != null) return@ShunoIconButton
                                        if (isMeteredNetwork()) {
                                            meteredConfirmPack = pack
                                        } else {
                                            startDownload(pack)
                                        }
                                    },
                                )
                            }
                        }
                        ShunoDivider()
                    }
                }
            }
        }
    }

    meteredConfirmPack?.let { pack ->
        AlertDialog(
            onDismissRequest = { meteredConfirmPack = null },
            containerColor = c.surface,
            title = { Text(t("মোবাইল ডেটা দিয়ে নামাবে?", "Download on mobile data?"), fontFamily = AnekBangla, color = c.ink) },
            text = {
                Text(
                    t("একটি ভাষার প্যাক প্রায় ৩৫–৫০ MB হতে পারে।", "A language pack is typically around 35–50 MB."),
                    fontFamily = NotoSansBengali,
                    color = c.soft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        meteredConfirmPack = null
                        startDownload(pack)
                    },
                ) { Text(t("নামাও", "Download"), color = c.green, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { meteredConfirmPack = null }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }

    deleteConfirmPack?.let { pack ->
        AlertDialog(
            onDismissRequest = { deleteConfirmPack = null },
            containerColor = c.surface,
            title = { Text(t("ভাষা মুছবে?", "Remove language pack?"), fontFamily = AnekBangla, color = c.ink) },
            text = {
                Text(
                    t("ফোন থেকে এই ভাষার ফাইল মুছে যাবে। পরে চাইলে আবার নামানো যাবে।", "This language file will be removed from your phone. You can download it again later."),
                    fontFamily = NotoSansBengali,
                    color = c.soft,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmPack = null
                        scope.launch {
                            app.languageCatalog.deletePack(pack)
                            app.engineHost.refreshEngine()
                            reload()
                        }
                    },
                ) { Text(t("মুছো", "Remove"), color = c.red, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmPack = null }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }
}

/**
 * W1: My words screen (Teach words + Replace rules, max 200 each).
 */
@Composable
fun MyWordsScreen(onBack: () -> Unit) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()

    val words by app.repository.observeMyWords().collectAsState(initial = emptyList())
    val replacements by app.repository.observeReplacements().collectAsState(initial = emptyList())
    val settings by app.settingsStore.settingsFlow.collectAsState(initial = ShunoSettings())

    var tabIndex by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var inputWord by remember { mutableStateOf("") }
    var inputFrom by remember { mutableStateOf("") }
    var inputTo by remember { mutableStateOf("") }

    var undoMessage by remember { mutableStateOf<String?>(null) }
    var undoAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    LaunchedEffect(undoMessage) {
        if (undoMessage != null) {
            delay(5000L)
            undoMessage = null
            undoAction = null
        }
    }

    fun syncEngineReplacements() {
        scope.launch {
            val reps = app.repository.getReplacements().map { it.fromText to it.toText }
            app.engineHost.applyCleaningOptions(settings.numberStyle, reps)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        ShunoAppBar(
            title = t("আমার শব্দ", "My words"),
            onBack = onBack,
            actions = {
                ShunoIconButton(
                    icon = ShunoIcons.Plus,
                    contentDescription = t("যোগ করো", "Add"),
                    tint = c.green,
                    onClick = {
                        val count = if (tabIndex == 0) words.size else replacements.size
                        if (count >= 200) {
                            Toast.makeText(context, if (isBn) "সর্বোচ্চ ২০০টি যোগ করা যায়" else "Maximum 200 entries reached", Toast.LENGTH_SHORT).show()
                        } else {
                            inputWord = ""
                            inputFrom = ""
                            inputTo = ""
                            showAddDialog = true
                        }
                    },
                )
            },
        )

        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            ShunoSegmentedControl(
                options = listOf(t("চেনাও", "Teach"), t("বদলাও", "Replace")),
                selectedIndex = tabIndex,
                onSelect = { tabIndex = it },
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (tabIndex == 0) {
                        t("নাম, জায়গা বা বিশেষ শব্দ যোগ করো", "Add names, places, or special words")
                    } else {
                        t("ভুল লেখা হলে নিজে থেকেই বদলে দেবে", "Automatically replace misheard words")
                    },
                    fontFamily = NotoSansBengali,
                    fontSize = 13.sp,
                    color = c.soft,
                    modifier = Modifier.weight(1f),
                )
                val count = if (tabIndex == 0) words.size else replacements.size
                Text(
                    text = n("$count/200"),
                    fontFamily = NotoSansBengali,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.soft,
                )
            }
        }

        ShunoDivider()

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (tabIndex == 0) {
                if (words.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                t("এখনও কোনো শব্দ যোগ করা হয়নি। উপরের + বাটনে চাপো।", "No words added yet. Tap + above to add."),
                                fontFamily = NotoSansBengali,
                                fontSize = 15.sp,
                                color = c.soft,
                            )
                        }
                    }
                }
                items(words, key = { it.id }) { item ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(item.text, fontFamily = NotoSansBengali, fontSize = 16.sp, color = c.ink, modifier = Modifier.weight(1f))
                            ShunoIconButton(
                                icon = ShunoIcons.Trash,
                                contentDescription = t("মুছো", "Delete"),
                                tint = c.soft,
                                onClick = {
                                    scope.launch {
                                        app.repository.deleteMyWord(item.id)
                                        undoMessage = if (isBn) "মুছে ফেলা হয়েছে: ${item.text}" else "Deleted: ${item.text}"
                                        undoAction = {
                                            scope.launch { app.repository.addMyWord(item.text) }
                                        }
                                    }
                                },
                            )
                        }
                        ShunoDivider()
                    }
                }
            } else {
                if (replacements.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                t("এখনও কোনো নিয়ম যোগ করা হয়নি। উপরের + বাটনে চাপো।", "No replacement rules yet. Tap + above to add."),
                                fontFamily = NotoSansBengali,
                                fontSize = 15.sp,
                                color = c.soft,
                            )
                        }
                    }
                }
                items(replacements, key = { it.id }) { rule ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${rule.fromText}  →  ${rule.toText}",
                                fontFamily = NotoSansBengali,
                                fontSize = 16.sp,
                                color = c.ink,
                                modifier = Modifier.weight(1f),
                            )
                            ShunoIconButton(
                                icon = ShunoIcons.Trash,
                                contentDescription = t("মুছো", "Delete"),
                                tint = c.soft,
                                onClick = {
                                    scope.launch {
                                        app.repository.deleteReplacement(rule.id)
                                        syncEngineReplacements()
                                        undoMessage = if (isBn) "মুছে ফেলা হয়েছে" else "Rule deleted"
                                        undoAction = {
                                            scope.launch {
                                                app.repository.addReplacement(rule.fromText, rule.toText)
                                                syncEngineReplacements()
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        ShunoDivider()
                    }
                }
            }
        }

        undoMessage?.let { msg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.ink)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(msg, fontFamily = NotoSansBengali, fontSize = 14.sp, color = c.bg, modifier = Modifier.weight(1f))
                Text(
                    text = t("ফিরিয়ে আনো", "Undo"),
                    fontFamily = NotoSansBengali,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = c.green,
                    modifier = Modifier.clickable {
                        undoAction?.invoke()
                        undoMessage = null
                        undoAction = null
                    },
                )
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = c.surface,
            title = {
                Text(
                    if (tabIndex == 0) t("নতুন শব্দ চেনাও", "Teach a word")
                    else t("বদলানোর নিয়ম যোগ করো", "Add replacement"),
                    fontFamily = AnekBangla,
                    color = c.ink,
                )
            },
            text = {
                if (tabIndex == 0) {
                    OutlinedTextField(
                        value = inputWord,
                        onValueChange = { inputWord = it },
                        placeholder = { Text(t("যেমন: মতিঝিল বা রোক্তিম", "e.g. Motijheel"), fontFamily = NotoSansBengali) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = inputFrom,
                            onValueChange = { inputFrom = it },
                            label = { Text(t("যা শোনে", "When heard"), fontFamily = NotoSansBengali) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = inputTo,
                            onValueChange = { inputTo = it },
                            label = { Text(t("যা লিখবে", "Write instead"), fontFamily = NotoSansBengali) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAddDialog = false
                        scope.launch {
                            if (tabIndex == 0 && inputWord.isNotBlank()) {
                                app.repository.addMyWord(inputWord)
                            } else if (tabIndex == 1 && inputFrom.isNotBlank() && inputTo.isNotBlank()) {
                                app.repository.addReplacement(inputFrom, inputTo)
                                syncEngineReplacements()
                            }
                        }
                    },
                ) { Text(t("যোগ করো", "Add"), color = c.green, fontFamily = NotoSansBengali) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(t("বাতিল", "Cancel"), color = c.soft, fontFamily = NotoSansBengali)
                }
            },
        )
    }
}
