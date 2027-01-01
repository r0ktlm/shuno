package app.shuno.voice.ui.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.shuno.voice.BuildConfig
import app.shuno.voice.ShunoApp
import app.shuno.voice.bubble.BubbleService
import app.shuno.voice.core.AppUpdater
import app.shuno.voice.core.UpdateCheckResult
import app.shuno.voice.core.UpdateInfo
import app.shuno.voice.data.ShunoSettings
import app.shuno.voice.typing.ShunoAccessibilityService
import app.shuno.voice.ui.components.FloatingBubbleBadge
import app.shuno.voice.ui.components.MatraMode
import app.shuno.voice.ui.components.MatraWave
import app.shuno.voice.ui.components.ShunoAppBar
import app.shuno.voice.ui.components.ShunoDivider
import app.shuno.voice.ui.components.ShunoIcons
import app.shuno.voice.ui.components.ShunoListRow
import app.shuno.voice.ui.components.ShunoOutlineButton
import app.shuno.voice.ui.components.ShunoPrimaryButton
import app.shuno.voice.ui.components.ShunoSegmentedControl
import app.shuno.voice.ui.components.ShunoSwitch
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val FEEDBACK_URL = "https://github.com/r0ktlm/shuno/issues/new"

/**
 * S1: Main Settings screen.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenBubbleSettings: () -> Unit,
    onOpenLanguages: () -> Unit,
    onOpenMyWords: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val settings by app.settingsStore.settingsFlow.collectAsState(initial = ShunoSettings())
    val lifecycleOwner = LocalLifecycleOwner.current

    fun checkMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun checkNotif() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun checkOverlay() = Settings.canDrawOverlays(context)

    var micOk by remember { mutableStateOf(checkMic()) }
    var notifOk by remember { mutableStateOf(checkNotif()) }
    var overlayOk by remember { mutableStateOf(checkOverlay()) }
    val accOk by ShunoAccessibilityService.connected.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micOk = checkMic()
                notifOk = checkNotif()
                overlayOk = checkOverlay()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Floating button works with Accessibility (TYPE_ACCESSIBILITY_OVERLAY) OR Draw Over Apps
    val floatingOk = accOk || overlayOk
    val missingCount = listOf(micOk, notifOk, floatingOk).count { !it }

    var showRecordingDialog by remember { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }
    var showLangThemeDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        ShunoAppBar(title = t("সেটিংস", "Settings"), onBack = onBack)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            ShunoListRow(
                title = t("ভাসমান বাটন", "Floating button"),
                subtitle = if (settings.bubbleEnabled) t("চালু আছে", "On") else t("বন্ধ আছে", "Off"),
                leadingIcon = ShunoIcons.ButtonIcon,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = onOpenBubbleSettings,
            )

            ShunoListRow(
                title = t("ভাষা", "Languages"),
                subtitle = when (settings.languageMode) {
                    "bn" -> t("বাংলা (ডিফল্ট)", "Bangla (default)")
                    "en" -> "English"
                    "smart" -> t("বাংলা + English", "Bangla + English")
                    else -> settings.languageMode
                },
                leadingIcon = ShunoIcons.Language,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = onOpenLanguages,
            )

            ShunoListRow(
                title = t("আমার শব্দ", "My words"),
                subtitle = t("নাম ও বদলানোর নিয়ম", "Teach words & replacements"),
                leadingIcon = ShunoIcons.Words,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = onOpenMyWords,
            )

            ShunoListRow(
                title = t("রেকর্ডিং", "Recording"),
                subtitle = if (settings.liveTextEnabled) t("লাইভ লেখা চালু", "Live text on") else t("লাইভ লেখা বন্ধ", "Live text off"),
                leadingIcon = ShunoIcons.Mic,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = { showRecordingDialog = true },
            )

            ShunoListRow(
                title = t("অনুমতি", "Permissions"),
                subtitle = if (missingCount == 0) {
                    t("সব ঠিক আছে", "All permissions granted")
                } else {
                    t("${n(missingCount.toString())}টি অনুমতি বাকি আছে", "$missingCount permission(s) needed")
                },
                subtitleColor = if (missingCount > 0) c.red else c.soft,
                leadingIcon = ShunoIcons.Bell,
                leadingTint = if (missingCount > 0) c.red else c.soft,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = onOpenPermissions,
            )

            ShunoListRow(
                title = t("স্টোরেজ", "Storage"),
                subtitle = t("অডিও ও ভাষার জায়গা দেখো", "Manage audio & language files"),
                leadingIcon = ShunoIcons.Storage,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = { showStorageDialog = true },
            )

            ShunoListRow(
                title = t("অ্যাপের ভাষা ও থিম", "App language & theme"),
                subtitle = "${
                    when (settings.appLanguage) {
                        "bn" -> "বাংলা"
                        "en" -> "English"
                        else -> t("সিস্টেম", "System")
                    }
                } · ${
                    when (settings.themeMode) {
                        "light" -> t("সাদা", "White")
                        "dark" -> t("কালো", "Black")
                        else -> t("সিস্টেম", "System")
                    }
                }",
                leadingIcon = ShunoIcons.Settings,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = { showLangThemeDialog = true },
            )

            ShunoListRow(
                title = t("ফিডব্যাক ও নতুন ফিচার জানান", "Send feedback & feature ideas"),
                subtitle = t("মতামত দিন বা নতুন ফিচারের প্রস্তাব করুন", "Rate, report a bug, or suggest a feature"),
                leadingIcon = ShunoIcons.Edit,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FEEDBACK_URL)))
                },
            )

            ShunoListRow(
                title = t("শুনো সম্পর্কে ও আপডেট", "About Shuno & Updates"),
                subtitle = "v${BuildConfig.VERSION_NAME}",
                leadingIcon = ShunoIcons.Info,
                showDivider = false,
                trailing = { Icon(ShunoIcons.Next, contentDescription = null, tint = c.soft, modifier = Modifier.size(20.dp)) },
                onClick = { showAboutDialog = true },
            )
        }
    }

    if (showRecordingDialog) {
        RecordingSettingsDialog(onDismiss = { showRecordingDialog = false })
    }
    if (showStorageDialog) {
        StorageManagerDialog(onDismiss = { showStorageDialog = false })
    }
    if (showLangThemeDialog) {
        AppLanguageThemeDialog(onDismiss = { showLangThemeDialog = false })
    }
    if (showAboutDialog) {
        AboutAndUpdateDialog(onDismiss = { showAboutDialog = false })
    }
}

/**
 * S2: Floating button settings with fixed diagonal white/charcoal split preview in BOTH themes.
 */
@Composable
fun FloatingButtonSettingsScreen(
    onBack: () -> Unit,
    onOpenPermissions: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settingsFlow.collectAsState(initial = ShunoSettings())

    val previewDp = when (settings.bubbleSize) {
        "small" -> 44.dp
        "large" -> 62.dp
        else -> 52.dp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg),
    ) {
        ShunoAppBar(title = t("ভাসমান বাটন", "Floating button"), onBack = onBack)

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .height(148.dp)
                    .clip(RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(color = Color(0xFFFFFFFF))
                    val darkHalf = Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(darkHalf, color = Color(0xFF1A1E1D))
                }
                FloatingBubbleBadge(size = previewDp)
            }

            // Master toggle — works if EITHER Accessibility OR Overlay is granted!
            ShunoListRow(
                title = t("ভাসমান বাটন চালু রাখো", "Show floating button"),
                subtitle = t("অন্য অ্যাপে কথা বলে লিখতে কাজে লাগে", "Dictate into WhatsApp, Messages, and any app"),
                trailing = {
                    ShunoSwitch(
                        checked = settings.bubbleEnabled,
                        onCheckedChange = { enable ->
                            val hasFloatingPerm = ShunoAccessibilityService.connected.value || Settings.canDrawOverlays(context)
                            if (enable && !hasFloatingPerm) {
                                onOpenPermissions()
                                return@ShunoSwitch
                            }
                            scope.launch {
                                app.settingsStore.setBubbleEnabled(enable)
                                if (enable) BubbleService.start(context) else BubbleService.stop(context)
                            }
                        },
                    )
                },
            )

            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(t("বাটনের আকার", "Button size"), fontFamily = NotoSansBengali, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = c.ink)
                Spacer(Modifier.height(10.dp))
                val sizeIdx = when (settings.bubbleSize) {
                    "small" -> 0
                    "large" -> 2
                    else -> 1
                }
                ShunoSegmentedControl(
                    options = listOf(t("ছোট", "Small"), t("সাধারণ", "Normal"), t("বড়", "Large")),
                    selectedIndex = sizeIdx,
                    onSelect = { idx ->
                        val v = when (idx) {
                            0 -> "small"
                            2 -> "large"
                            else -> "normal"
                        }
                        scope.launch { app.settingsStore.setBubbleSize(v) }
                    },
                )
            }
            ShunoDivider()

            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(t("কখন দেখাবে", "When to show"), fontFamily = NotoSansBengali, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = c.ink)
                Spacer(Modifier.height(10.dp))
                val showIdx = if (settings.bubbleShowMode == "always") 1 else 0
                ShunoSegmentedControl(
                    options = listOf(t("শুধু কীবোর্ড খোলা থাকলে", "With keyboard"), t("সব সময়", "Always")),
                    selectedIndex = showIdx,
                    onSelect = { idx ->
                        val v = if (idx == 1) "always" else "keyboard_only"
                        scope.launch { app.settingsStore.setBubbleShowMode(v) }
                    },
                )
            }
            ShunoDivider()

            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(t("চুপ থাকলে নিজে থামবে", "Stop after silence"), fontFamily = NotoSansBengali, fontWeight = FontWeight.Medium, fontSize = 15.sp, color = c.ink)
                Spacer(Modifier.height(10.dp))
                val secsOptions = listOf(5, 8, 15, 0)
                val labels = listOf(t("৫ সে.", "5s"), t("৮ সে.", "8s"), t("১৫ সে.", "15s"), t("বন্ধ", "Off"))
                val selIdx = secsOptions.indexOf(settings.silenceAutoStopSecs).coerceAtLeast(1)
                ShunoSegmentedControl(
                    options = labels,
                    selectedIndex = selIdx,
                    onSelect = { idx ->
                        scope.launch { app.settingsStore.setSilenceAutoStopSecs(secsOptions[idx]) }
                    },
                )
            }
            ShunoDivider()

            ShunoListRow(
                title = t("ভাইব্রেশন", "Vibrate on tap"),
                trailing = {
                    ShunoSwitch(
                        checked = settings.vibrateEnabled,
                        onCheckedChange = { scope.launch { app.settingsStore.setVibrateEnabled(it) } },
                    )
                },
            )

            ShunoListRow(
                title = t("ভয়েস টাইপিং সেভ রাখো", "Save voice typing history"),
                subtitle = t("চালু থাকলে ভাসমান বাটনে বলা কথাগুলো হোম-এ থাকবে", "Saves floating button dictations to Home"),
                showDivider = false,
                trailing = {
                    ShunoSwitch(
                        checked = settings.saveTypingHistory,
                        onCheckedChange = { scope.launch { app.settingsStore.setSaveTypingHistory(it) } },
                    )
                },
            )
        }
    }
}

@Composable
private fun RecordingSettingsDialog(onDismiss: () -> Unit) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settingsFlow.collectAsState(initial = ShunoSettings())

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(t("রেকর্ডিং সেটিংস", "Recording settings"), fontFamily = AnekBangla, color = c.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t("বলার সাথে সাথে লেখা দেখাও", "Show live text"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink, modifier = Modifier.weight(1f))
                    ShunoSwitch(checked = settings.liveTextEnabled, onCheckedChange = { scope.launch { app.settingsStore.setLiveTextEnabled(it) } })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(t("লেখা শেষ হলে অডিও রাখো", "Keep audio after transcribing"), fontFamily = NotoSansBengali, fontSize = 15.sp, color = c.ink, modifier = Modifier.weight(1f))
                    ShunoSwitch(checked = settings.keepAudioAfterTranscribe, onCheckedChange = { scope.launch { app.settingsStore.setKeepAudio(it) } })
                }
                Text(t("সংখ্যা লেখার ধরন", "Number style"), fontFamily = NotoSansBengali, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = c.soft)
                val styles = listOf("as_heard", "bangla", "english")
                val labels = listOf(t("যেমন বলি", "As heard"), t("১২৩", "১২৩"), "123")
                ShunoSegmentedControl(
                    options = labels,
                    selectedIndex = styles.indexOf(settings.numberStyle).coerceAtLeast(0),
                    onSelect = { idx ->
                        val st = styles[idx]
                        scope.launch {
                            app.settingsStore.setNumberStyle(st)
                            val reps = app.repository.getReplacements().map { it.fromText to it.toText }
                            app.engineHost.applyCleaningOptions(st, reps)
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(t("ঠিক আছে", "Done"), color = c.green, fontFamily = NotoSansBengali) }
        },
    )
}

@Composable
private fun StorageManagerDialog(onDismiss: () -> Unit) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()

    var audioBytes by remember { mutableStateOf(0L) }
    var modelsBytes by remember { mutableStateOf(0L) }

    fun measure() {
        val recDir = File(context.filesDir, "recordings")
        audioBytes = recDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        modelsBytes = app.modelStore.modelsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    remember { measure(); true }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(t("স্টোরেজ", "Storage"), fontFamily = AnekBangla, color = c.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    t("অডিও রেকর্ডিং: %.1f MB".format(audioBytes / (1024.0 * 1024.0)), "Audio recordings: %.1f MB".format(audioBytes / (1024.0 * 1024.0))),
                    fontFamily = NotoSansBengali,
                    fontSize = 15.sp,
                    color = c.ink,
                )
                Text(
                    t("অফলাইন ভাষার মডেল: %.1f MB".format(modelsBytes / (1024.0 * 1024.0)), "Offline language models: %.1f MB".format(modelsBytes / (1024.0 * 1024.0))),
                    fontFamily = NotoSansBengali,
                    fontSize = 15.sp,
                    color = c.ink,
                )
                if (audioBytes > 0L) {
                    Spacer(Modifier.height(4.dp))
                    ShunoOutlineButton(
                        text = t("সব অডিও মুছো (লেখা থাকবে)", "Delete all audio (keep text)"),
                        small = true,
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                File(context.filesDir, "recordings").listFiles()?.forEach { it.delete() }
                                withContext(Dispatchers.Main) {
                                    measure()
                                    Toast.makeText(context, if (isBn) "অডিও মুছে ফেলা হয়েছে" else "Audio files deleted", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(t("ঠিক আছে", "Close"), color = c.green, fontFamily = NotoSansBengali) }
        },
    )
}

@Composable
private fun AppLanguageThemeDialog(onDismiss: () -> Unit) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settingsFlow.collectAsState(initial = ShunoSettings())

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(t("ভাষা ও থিম", "Language & Theme"), fontFamily = AnekBangla, color = c.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(t("অ্যাপের ভাষা", "App language"), fontFamily = NotoSansBengali, fontSize = 14.sp, color = c.soft)
                val langs = listOf("bn", "en", "system")
                ShunoSegmentedControl(
                    options = listOf("বাংলা", "English", t("সিস্টেম", "System")),
                    selectedIndex = langs.indexOf(settings.appLanguage).coerceAtLeast(0),
                    onSelect = { idx -> scope.launch { app.settingsStore.setAppLanguage(langs[idx]) } },
                )

                Text(t("থিম", "Theme"), fontFamily = NotoSansBengali, fontSize = 14.sp, color = c.soft)
                val themes = listOf("light", "dark", "system")
                ShunoSegmentedControl(
                    options = listOf(t("সাদা", "White"), t("কালো", "Black"), t("সিস্টেম", "System")),
                    selectedIndex = themes.indexOf(settings.themeMode).coerceAtLeast(0),
                    onSelect = { idx -> scope.launch { app.settingsStore.setThemeMode(themes[idx]) } },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(t("ঠিক আছে", "Done"), color = c.green, fontFamily = NotoSansBengali) }
        },
    )
}

@Composable
private fun AboutAndUpdateDialog(onDismiss: () -> Unit) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val context = LocalContext.current
    val app = context.applicationContext as ShunoApp
    val scope = rememberCoroutineScope()

    var versionTaps by remember { mutableIntStateOf(0) }
    var showTestInfo by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(t("শুনো সম্পর্কে", "About Shuno"), fontFamily = AnekBangla, color = c.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Shuno v${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})",
                    fontFamily = NotoSansBengali,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = c.ink,
                    modifier = Modifier.clickable {
                        versionTaps++
                        if (versionTaps >= 7) {
                            showTestInfo = true
                            versionTaps = 0
                        }
                    },
                )
                Text(
                    text = t(
                        "১০০% অফলাইন, ফ্রি এবং ওপেন-সোর্স (GPL-3.0)। আপনার কোনো কথা ইন্টারনেটে যায় না, কোনো অ্যাকাউন্ট লাগে না।",
                        "100% offline, free, and open-source (GPL-3.0). Your voice never leaves your phone. No account, no tracking.",
                    ),
                    fontFamily = NotoSansBengali,
                    fontSize = 13.sp,
                    color = c.soft,
                )

                if (downloading) {
                    Text(
                        text = t("আপডেট নামছে… ${n("${(downloadProgress * 100).toInt()}%")}", "Downloading update… ${(downloadProgress * 100).toInt()}%"),
                        fontFamily = NotoSansBengali,
                        fontSize = 13.sp,
                        color = c.green,
                    )
                    MatraWave(
                        modifier = Modifier.fillMaxWidth().height(16.dp),
                        mode = MatraMode.PROGRESS,
                        color = c.green,
                        progress = downloadProgress,
                        strokeWidth = 3.dp,
                    )
                } else if (availableUpdate != null) {
                    val info = availableUpdate!!
                    ShunoPrimaryButton(
                        text = t("আপডেট ইনস্টল করো (${info.releaseName})", "Install update (${info.releaseName})"),
                        small = true,
                        onClick = {
                            downloading = true
                            downloadProgress = 0.02f
                            scope.launch {
                                try {
                                    val file = AppUpdater.downloadAndVerifyApk(context, info) { p ->
                                        downloadProgress = p
                                    }
                                    val launched = AppUpdater.launchInstall(context, file)
                                    if (!launched) {
                                        updateStatus = if (isBn) "সেটিংস থেকে ইনস্টল অনুমতি দাও, তারপর আবার চাপো।" else "Allow install permission in Settings, then tap again."
                                    }
                                } catch (t: Throwable) {
                                    updateStatus = t.message ?: "Update failed"
                                } finally {
                                    downloading = false
                                }
                            }
                        },
                    )
                } else {
                    ShunoOutlineButton(
                        text = t("আপডেট আছে কি না দেখো", "Check for updates"),
                        small = true,
                        onClick = {
                            updateStatus = if (isBn) "খোঁজা হচ্ছে…" else "Checking GitHub Releases…"
                            scope.launch {
                                when (val res = AppUpdater.checkForUpdate()) {
                                    is UpdateCheckResult.Available -> {
                                        availableUpdate = res.info
                                        updateStatus = if (isBn) "নতুন ভার্সন পাওয়া গেছে!" else "New version available!"
                                    }
                                    UpdateCheckResult.UpToDate -> {
                                        updateStatus = if (isBn) "আপনার কাছে সবচেয়ে নতুন ভার্সন আছে।" else "You have the latest version."
                                    }
                                    is UpdateCheckResult.Error -> {
                                        updateStatus = res.message
                                    }
                                }
                            }
                        },
                    )
                }

                updateStatus?.let { st ->
                    Text(st, fontFamily = NotoSansBengali, fontSize = 13.sp, color = c.soft)
                }

                ShunoDivider()

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = t("ফিডব্যাক দিন", "Send feedback"),
                        fontFamily = NotoSansBengali,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.green,
                        modifier = Modifier.clickable {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(FEEDBACK_URL)))
                        },
                    )
                    Text(
                        text = t("সোর্স কোড", "Source"),
                        fontFamily = NotoSansBengali,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.green,
                        modifier = Modifier.clickable {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/r0ktlm/shuno")))
                        },
                    )
                    Text(
                        text = t("তথ্য কপি", "Copy info"),
                        fontFamily = NotoSansBengali,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = c.green,
                        modifier = Modifier.clickable {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Shuno Info", app.testInfoStore.snapshot().toPlainText()))
                            Toast.makeText(context, if (isBn) "কপি করা হয়েছে" else "Problem details copied", Toast.LENGTH_SHORT).show()
                        },
                    )
                }

                if (showTestInfo) {
                    Text(
                        text = app.testInfoStore.snapshot().toPlainText(),
                        fontFamily = NotoSansBengali,
                        fontSize = 11.sp,
                        color = c.soft,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(t("বন্ধ", "Close"), color = c.green, fontFamily = NotoSansBengali) }
        },
    )
}
