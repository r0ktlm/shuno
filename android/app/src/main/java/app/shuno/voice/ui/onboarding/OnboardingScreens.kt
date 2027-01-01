package app.shuno.voice.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.shuno.voice.ShunoApp
import app.shuno.voice.audio.MicRecorder
import app.shuno.voice.core.EngineHost
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.WordOut
import app.shuno.voice.typing.ShunoAccessibilityService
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
import app.shuno.voice.ui.components.ShunoSectionLabel
import app.shuno.voice.ui.components.ShunoTextButton
import app.shuno.voice.ui.theme.AnekBangla
import app.shuno.voice.ui.theme.LocalIsBangla
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.NotoSansBengali
import app.shuno.voice.ui.theme.n
import app.shuno.voice.ui.theme.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** A1: 2.5s matra intro animation, tap to skip, unpacks built-in models in background. */
@Composable
fun IntroScreen(
    app: ShunoApp,
    onDone: () -> Unit,
) {
    val c = LocalShunoColors.current
    val anim = remember { Animatable(0f) }
    var modelsReady by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        launch(Dispatchers.IO) {
            try {
                app.engineHost.ensureReady()
            } catch (_: Throwable) {
            }
            modelsReady = true
        }
        anim.animateTo(1f, animationSpec = tween(durationMillis = 2500))
        while (!modelsReady) delay(100L)
        onDone()
    }

    val p = anim.value
    val waveAmp = if (p < 0.65f) 0.36f * (1f - (p - 0.35f).coerceAtLeast(0f) / 0.30f) else 0f
    val wordAlpha = ((p - 0.55f) / 0.25f).coerceIn(0f, 1f)
    val taglineAlpha = ((p - 0.78f) / 0.22f).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .clickable { if (modelsReady) onDone() },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                MatraWave(
                    modifier = Modifier.fillMaxWidth().height(90.dp),
                    mode = if (waveAmp > 0.01f) MatraMode.LIVE else MatraMode.FLAT,
                    color = c.green,
                    amplitudeFraction = waveAmp.coerceAtLeast(0.01f),
                    strokeWidth = 9.dp,
                )
                Text(
                    text = "শুনো",
                    fontFamily = AnekBangla,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 108.sp,
                    color = c.green,
                    modifier = Modifier.padding(top = 18.dp).alpha(wordAlpha),
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = t("তুমি বলো, শুনো লিখবে।", "You speak. Shuno writes."),
                fontFamily = AnekBangla,
                fontWeight = FontWeight.Medium,
                fontSize = 20.sp,
                color = c.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.alpha(taglineAlpha),
            )
        }
    }
}

/** B1–B3: Three short onboarding pages with pager dots and Skip/Next/Get started. */
@Composable
fun IntroPagesScreen(
    onFinished: () -> Unit,
) {
    val c = LocalShunoColors.current
    var page by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShunoTextButton(text = t("বাদ দাও", "Skip"), onClick = onFinished)
        }

        // Visual hero per page
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            when (page) {
                0 -> B1Illustration()
                1 -> B2Illustration()
                else -> B3Illustration()
            }
        }

        // Copy + bottom bar
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            val title = when (page) {
                0 -> t("যেকোনো অ্যাপে বলে লেখো", "Type by voice in any app")
                1 -> t("মিটিং, ক্লাস, আড্ডা লিখে রাখো", "Keep meetings and classes as text")
                else -> t("সবকিছু তোমার ফোনেই থাকে", "Everything stays on your phone")
            }
            val desc = when (page) {
                0 -> t("বাটনে চাপো, কথা বলো, আবার চাপো। লেখা বসে যাবে।", "Tap the button, speak, tap again. Your words appear.")
                1 -> t("রেকর্ড করো, বা অডিও ফাইল দাও। বাংলা বাংলায়, English ইংরেজিতে লেখা হবে।", "Record, or bring an audio file. Bangla stays Bangla, English stays English.")
                else -> t("কোনো অ্যাকাউন্ট নেই, বিজ্ঞাপন নেই। সবসময় ফ্রি।", "No account, no ads, free forever.")
            }
            Text(title, fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 35.sp, color = c.ink)
            Spacer(Modifier.height(8.dp))
            Text(desc, fontFamily = NotoSansBengali, fontSize = 16.sp, lineHeight = 24.sp, color = c.soft)

            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 0..2) {
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(if (i == page) 22.dp else 6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (i == page) c.green else c.line),
                        )
                    }
                }
                ShunoPrimaryButton(
                    text = if (page < 2) t("পরের", "Next") else t("শুরু করি", "Get started"),
                    small = true,
                    onClick = { if (page < 2) page++ else onFinished() },
                )
            }
        }
    }
}

@Composable
private fun B1Illustration() {
    val c = LocalShunoColors.current
    Box(
        modifier = Modifier
            .size(width = 250.dp, height = 310.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(c.surface)
            .border(1.5.dp, c.line, RoundedCornerShape(26.dp)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).padding(18.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.tint)
                        .padding(12.dp),
                ) {
                    Text(
                        text = t("কাল সকাল দশটায় দেখা হবে", "See you tomorrow at ten"),
                        fontFamily = NotoSansBengali,
                        fontSize = 15.sp,
                        color = c.ink,
                    )
                }
            }
            // Keyboard mock
            Box(modifier = Modifier.fillMaxWidth().height(110.dp).background(c.line))
        }
        // Floating green pill above keyboard (invariant deep bottle green)
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 122.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF0B6B52))
                .border(1.2.dp, Color.White.copy(alpha = 0.78f), RoundedCornerShape(22.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(ShunoIcons.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            MatraWave(modifier = Modifier.width(68.dp).height(22.dp), mode = MatraMode.LIVE, color = Color.White, strokeWidth = 2.5.dp)
            Text(n("0:04"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Box(modifier = Modifier.size(32.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Icon(ShunoIcons.Check, contentDescription = null, tint = Color(0xFF0B6B52), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun B2Illustration() {
    val c = LocalShunoColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        MatraWave(modifier = Modifier.fillMaxWidth().height(60.dp), mode = MatraMode.LIVE, color = c.red, strokeWidth = 3.5.dp)
        Spacer(Modifier.height(10.dp))
        Text(
            text = buildAnnotatedString {
                append(t("পরের ক্লাস হবে ", "Our next class is on "))
                withStyle(SpanStyle(background = c.gold, color = c.onGold)) {
                    append(t("রবিবার", "Sunday"))
                }
                append(t("। Chapter three পড়ে আসবে সবাই।", ". Everyone please read chapter three."))
            },
            fontFamily = NotoSansBengali,
            fontSize = 19.sp,
            lineHeight = 32.sp,
            color = c.ink,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(modifier = Modifier.size(36.dp).clip(CircleShape).background(c.green), contentAlignment = Alignment.Center) {
                Icon(ShunoIcons.Play, contentDescription = null, tint = c.onGreen, modifier = Modifier.size(20.dp))
            }
            Text(t("শব্দে চাপলে সেখান থেকে শোনা যায়", "Tap a word to hear it"), fontSize = 14.sp, color = c.soft)
        }
    }
}

@Composable
private fun B3Illustration() {
    val c = LocalShunoColors.current
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(ShunoIcons.Plane, contentDescription = null, tint = c.green, modifier = Modifier.size(96.dp))
        Spacer(Modifier.height(24.dp))
        MatraWave(modifier = Modifier.fillMaxWidth().height(32.dp), mode = MatraMode.FLAT, color = c.green, strokeWidth = 4.dp)
        Text(t("ইন্টারনেট বন্ধ, তবু কাজ করছে", "No internet, still working"), fontSize = 14.sp, color = c.soft)
    }
}

/** C1: Permissions screen (also reused in Settings -> Permissions check). */
@Composable
fun PermissionsScreen(
    stepLabel: String?,
    onBack: () -> Unit,
    onOpenAccessibilityExplainer: () -> Unit,
    onContinue: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val accOn by ShunoAccessibilityService.connected.collectAsState()

    fun checkMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun checkNotif() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun checkOverlay() = Settings.canDrawOverlays(context)

    var micGranted by remember { mutableStateOf(checkMic()) }
    var notifGranted by remember { mutableStateOf(checkNotif()) }
    var overlayGranted by remember { mutableStateOf(checkOverlay()) }
    var allowAllPendingAccessibility by remember { mutableStateOf(false) }

    // Refresh permissions whenever user returns from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = checkMic()
                notifGranted = checkNotif()
                overlayGranted = checkOverlay()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val floatingOk = accOn || overlayGranted
    val allGranted = micGranted && notifGranted && floatingOk

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = it }
    val multiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        micGranted = result[Manifest.permission.RECORD_AUDIO] ?: checkMic()
        notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result[Manifest.permission.POST_NOTIFICATIONS] ?: checkNotif()
        } else true
        if (allowAllPendingAccessibility && !accOn && !checkOverlay()) {
            allowAllPendingAccessibility = false
            onOpenAccessibilityExplainer()
        } else {
            allowAllPendingAccessibility = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShunoIconButton(icon = ShunoIcons.Back, contentDescription = "Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            if (stepLabel != null) {
                Text(n(stepLabel), fontSize = 14.sp, color = c.soft, modifier = Modifier.padding(end = 12.dp))
            }
        }

        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(t("কয়েকটা অনুমতি লাগবে", "Shuno needs a few permissions"), fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(t("পরে সেটিংস থেকেও বদলানো যায়।", "You can change these later in Settings."), fontSize = 15.sp, color = c.soft)
        }
        Spacer(Modifier.height(14.dp))

        PermRow(
            icon = ShunoIcons.Mic,
            title = t("মাইক্রোফোন", "Microphone"),
            subtitle = t("তোমার কথা শোনার জন্য", "To hear you speak"),
            granted = micGranted,
            actionLabel = t("চালু করো", "Turn on"),
            onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
        )
        PermRow(
            icon = ShunoIcons.Bell,
            title = t("নোটিফিকেশন", "Notifications"),
            subtitle = t("রেকর্ড চলার সময় থামানোর বাটন দেখাতে", "To show a stop button while recording"),
            granted = notifGranted,
            actionLabel = t("চালু করো", "Turn on"),
            onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
        )
        PermRow(
            icon = ShunoIcons.ButtonIcon,
            title = t("ফ্লোটিং বাটন", "Floating button"),
            subtitle = t("অন্য অ্যাপে বলে লেখার জন্য", "To type by voice in other apps"),
            granted = floatingOk,
            actionLabel = t("দেখো", "See how"),
            onClick = onOpenAccessibilityExplainer,
            showDivider = false,
        )

        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!allGranted) {
                ShunoOutlineButton(
                    text = t("সবগুলো অনুমতি দাও", "Allow all"),
                    onClick = {
                        val runtimeNeeded = mutableListOf<String>()
                        if (!micGranted) runtimeNeeded.add(Manifest.permission.RECORD_AUDIO)
                        if (!notifGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            runtimeNeeded.add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        if (runtimeNeeded.isNotEmpty()) {
                            allowAllPendingAccessibility = !floatingOk
                            multiLauncher.launch(runtimeNeeded.toTypedArray())
                        } else if (!floatingOk) {
                            onOpenAccessibilityExplainer()
                        }
                    },
                )
            }
            ShunoPrimaryButton(text = t("এগিয়ে যাও", "Continue"), onClick = onContinue)
        }
    }
}

@Composable
private fun PermRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
    showDivider: Boolean = true,
) {
    val c = LocalShunoColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(icon, contentDescription = null, tint = c.green, modifier = Modifier.size(24.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                Text(subtitle, fontSize = 14.sp, color = c.soft)
            }
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(ShunoIcons.Check, contentDescription = null, tint = c.green, modifier = Modifier.size(20.dp))
                    Text(t("চালু", "On"), color = c.green, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            } else {
                ShunoOutlineButton(text = actionLabel, small = true, onClick = onClick)
            }
        }
        if (showDivider) ShunoDivider()
    }
}

/** C2: Accessibility explained cleanly before opening Android Settings. */
@Composable
fun AccessibilityExplainerScreen(
    onClose: () -> Unit,
    onOpenRestrictedHelp: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    var openedSettings by remember { mutableStateOf(false) }
    val accOn by ShunoAccessibilityService.connected.collectAsState()

    LaunchedEffect(accOn) {
        if (accOn && openedSettings) onClose()
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState())) {
        ShunoAppBar(title = "", onBack = onClose, backIcon = ShunoIcons.Close)
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(t("বাটনটা কীভাবে কাজ করে", "How the button works"), fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(t("এর জন্য অ্যান্ড্রয়েডের \"অ্যাক্সেসিবিলিটি\" চালু করতে হয়।", "It needs Android's Accessibility setting."), fontSize = 15.sp, color = c.soft)
        }

        ShunoSectionLabel(t("শুনো এটা দিয়ে যা করে", "What Shuno uses it for"))
        ShunoListRow(
            title = t("কিবোর্ড কোথায়, সেটা দেখে", "Finds where the keyboard is"),
            subtitle = t("যাতে বাটন ওপরে সরে যায়", "So the button can move above it"),
            leadingIcon = ShunoIcons.ButtonIcon,
        )
        ShunoListRow(
            title = t("তোমার কথা লেখার ঘরে বসায়", "Puts your words in the text box"),
            leadingIcon = ShunoIcons.TextLines,
        )

        ShunoSectionLabel(t("যা কখনোই করে না", "What it never does"))
        ShunoListRow(
            title = t("স্ক্রিনের কিছু জমা রাখে না, কাউকে পাঠায় না", "Never saves or sends what is on your screen"),
            leadingIcon = ShunoIcons.Close,
            leadingTint = c.red,
        )
        ShunoListRow(
            title = t("পাসওয়ার্ডের ঘরে কাজ করে না", "Never works in password boxes"),
            leadingIcon = ShunoIcons.Close,
            leadingTint = c.red,
        )

        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ShunoPrimaryButton(
                text = t("বুঝেছি, সেটিংস খোলো", "I understand, open Settings"),
                onClick = {
                    openedSettings = true
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
            )
            ShunoTextButton(
                text = t("অ্যান্ড্রয়েড আটকে দিলে (⋮)", "If Android blocks it (⋮)"),
                onClick = onOpenRestrictedHelp,
            )
            ShunoTextButton(
                text = t("অ্যাক্সেসিবিলিটি ছাড়া ব্যবহার করব", "Use it without accessibility"),
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                },
            )
        }
    }
}

/** C3: Restricted settings 4-step guide. */
@Composable
fun RestrictedSettingsScreen(onClose: () -> Unit) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val steps = listOf(
        t("শুনো-র App info খোলো", "Open App info for Shuno") to t("নিচের বাটনে চাপলেই খুলবে", "The button below opens it"),
        t("ওপরে ⋮ চাপো", "Tap ⋮ at the top") to t("ডান কোণায় তিনটা ডট", "Three dots in the right corner"),
        t("“Allow restricted settings” চাপো", "Tap “Allow restricted settings”") to t("ফোনের লক চাইলে দাও", "Unlock if the phone asks"),
        t("শুনোতে ফিরে এসে আবার চালু করো", "Come back and turn it on again") to "",
    )

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        ShunoAppBar(title = "", onBack = onClose, backIcon = ShunoIcons.Close)
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(t("অ্যান্ড্রয়েড আটকে দিলে", "If Android blocks it"), fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(t("Play Store-এর বাইরের অ্যাপে এটা একবার করতে হয়।", "Apps from outside the Play Store need this once."), fontSize = 15.sp, color = c.soft)
            Spacer(Modifier.height(18.dp))
            steps.forEachIndexed { idx, (title, sub) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(n("${idx + 1}"), fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = c.green, modifier = Modifier.width(26.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.ink)
                        if (sub.isNotEmpty()) Text(sub, fontSize = 14.sp, color = c.soft)
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Box(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            ShunoPrimaryButton(
                text = t("App info খোলো", "Open App info"),
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    )
                },
            )
        }
    }
}

/** D1: Default language chooser with on-demand download (Bangla default). */
@Composable
fun OnboardingLanguageScreen(
    app: ShunoApp,
    selectedMode: String,
    onSelectMode: (String) -> Unit,
    onBack: () -> Unit,
    onMoreLanguages: () -> Unit,
    onContinue: () -> Unit,
) {
    val c = LocalShunoColors.current
    val isBn = LocalIsBangla.current
    val scope = rememberCoroutineScope()

    var bnInstalled by remember { mutableStateOf(app.modelStore.isBnInstalled()) }
    var enInstalled by remember { mutableStateOf(app.modelStore.isEnInstalled()) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var progressLabel by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                bnInstalled = app.modelStore.isBnInstalled()
                enInstalled = app.modelStore.isEnInstalled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val neededCodes = remember(selectedMode, bnInstalled, enInstalled) {
        when (selectedMode) {
            "bn" -> if (bnInstalled) emptyList() else listOf("bn")
            "en" -> if (enInstalled) emptyList() else listOf("en")
            else -> buildList {
                if (!bnInstalled) add("bn")
                if (!enInstalled) add("en")
            }
        }
    }
    val selectedReady = neededCodes.isEmpty()
    val approxMb = neededCodes.sumOf { if (it == "bn") 35 else 33 }

    fun startSelectedDownload() {
        if (downloading || neededCodes.isEmpty()) return
        downloading = true
        errorMsg = null
        progress = 0.02f
        scope.launch {
            try {
                val totalPacks = neededCodes.size
                neededCodes.forEachIndexed { idx, code ->
                    val pack = app.languageCatalog.findPackForCode(code)
                        ?: throw IllegalStateException("Pack not found for $code")
                    val langTitle = if (code == "bn") (if (isBn) "বাংলা" else "Bangla") else "English"
                    app.languageCatalog.downloadAndInstallPack(pack) { dp ->
                        val overall = (idx.toFloat() + dp.fraction) / totalPacks.toFloat()
                        progress = overall
                        val pct = (overall * 100).toInt().coerceIn(0, 100)
                        val dlMb = dp.downloadedBytes / (1024.0 * 1024.0)
                        val totMb = dp.totalBytes / (1024.0 * 1024.0)
                        progressLabel = if (dp.verifying) {
                            if (isBn) "$langTitle যাচাই করা হচ্ছে… $pct%" else "Verifying $langTitle… $pct%"
                        } else {
                            val mbStr = String.format("%.1f / %.1f MB", dlMb, totMb)
                            if (isBn) "$langTitle নামছে… $pct% · $mbStr" else "Downloading $langTitle… $pct% · $mbStr"
                        }
                    }
                    bnInstalled = app.modelStore.isBnInstalled()
                    enInstalled = app.modelStore.isEnInstalled()
                }
                app.engineHost.refreshEngine()
                downloading = false
                onContinue()
            } catch (t: Throwable) {
                downloading = false
                errorMsg = t.message ?: (if (isBn) "ডাউনলোড ব্যর্থ হয়েছে" else "Download failed")
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShunoIconButton(icon = ShunoIcons.Back, contentDescription = "Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            Text(n("2/3"), fontSize = 14.sp, color = c.soft, modifier = Modifier.padding(end = 12.dp))
        }
        Text(
            text = t("কোন ভাষায় কথা বলবে?", "Which language will you speak?"),
            fontFamily = AnekBangla,
            fontWeight = FontWeight.Bold,
            fontSize = 28.sp,
            color = c.ink,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = t("একবার নামিয়ে নিলে এরপর ১০০% অফলাইনে চলবে।", "Download once — works 100% offline afterwards."),
            fontSize = 14.sp,
            color = c.soft,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(14.dp))

        LangChoiceRow(
            selected = selectedMode == "bn",
            title = t("শুধু বাংলা", "বাংলা only"),
            subtitle = if (bnInstalled) {
                t("ডিফল্ট · ফোনে নামানো আছে", "Default · Installed on phone")
            } else {
                t("ডিফল্ট · প্রায় ৩৫ MB নামাতে হবে", "Default · ~35 MB download")
            },
            onClick = { if (!downloading) onSelectMode("bn") },
        )
        LangChoiceRow(
            selected = selectedMode == "smart",
            title = t("স্মার্ট: বাংলা + English", "Smart: বাংলা + English"),
            subtitle = if (bnInstalled && enInstalled) {
                t("দুই ভাষাই ফোনে নামানো আছে", "Both languages installed")
            } else {
                t("দুই ভাষা মিশিয়ে বলো · প্রায় ৬৮ MB", "Mix both languages · ~68 MB download")
            },
            onClick = { if (!downloading) onSelectMode("smart") },
        )
        LangChoiceRow(
            selected = selectedMode == "en",
            title = t("শুধু English", "English only"),
            subtitle = if (enInstalled) {
                t("ফোনে নামানো আছে", "Installed on phone")
            } else {
                t("প্রায় ৩৩ MB নামাতে হবে", "~33 MB download")
            },
            onClick = { if (!downloading) onSelectMode("en") },
            showDivider = false,
        )

        if (downloading) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(n(progressLabel), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = c.green)
                MatraWave(
                    modifier = Modifier.fillMaxWidth().height(18.dp),
                    mode = MatraMode.PROGRESS,
                    color = c.green,
                    progress = progress,
                    strokeWidth = 3.dp,
                )
            }
        } else if (selectedReady) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(ShunoIcons.Check, contentDescription = null, tint = c.green, modifier = Modifier.size(20.dp))
                Text(t("নির্বাচিত ভাষা ফোনে প্রস্তুত আছে", "Selected language is ready offline"), color = c.green, fontSize = 14.sp)
            }
        }

        errorMsg?.let { err ->
            Text(
                text = err,
                color = c.red,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selectedReady) {
                ShunoPrimaryButton(text = t("এগিয়ে যাও", "Continue"), onClick = onContinue)
            } else {
                ShunoPrimaryButton(
                    text = if (downloading) {
                        t("নামানো হচ্ছে…", "Downloading…")
                    } else {
                        t("ডাউনলোড করো (~${n("$approxMb")} MB)", "Download (~$approxMb MB)")
                    },
                    enabled = !downloading,
                    onClick = { startSelectedDownload() },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShunoTextButton(text = t("আরও ভাষা", "More languages"), onClick = onMoreLanguages)
                if (!selectedReady && !downloading) {
                    ShunoTextButton(text = t("পরে নামাবো", "Skip for now"), onClick = onContinue, color = c.soft)
                }
            }
        }
    }
}

@Composable
private fun LangChoiceRow(
    selected: Boolean,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    showDivider: Boolean = true,
) {
    val c = LocalShunoColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            ShunoRadio(selected = selected)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, fontSize = 16.sp, color = c.ink)
                if (!subtitle.isNullOrEmpty()) Text(subtitle, fontSize = 14.sp, color = c.soft)
            }
        }
        if (showDivider) ShunoDivider()
    }
}

/** E1: Real offline Try-It screen (3/3). Never shows fake transcript text. */
@Composable
fun TryItScreen(
    app: ShunoApp,
    selectedMode: String,
    onBack: () -> Unit,
    onComplete: () -> Unit,
) {
    val c = LocalShunoColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var listening by remember { mutableStateOf(false) }
    var finalizing by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var committed by remember { mutableStateOf("") }
    var partial by remember { mutableStateOf("") }
    var finalResult by remember { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MicRecorder?>(null) }
    var consumerJob by remember { mutableStateOf<Job?>(null) }

    fun modeObj(): LanguageMode {
        val p = app.modelStore.builtInModelPaths()
        return when (selectedMode) {
            "smart" -> LanguageMode.Smart
            "en" -> LanguageMode.Fixed("en", p.en ?: "")
            else -> LanguageMode.Fixed("bn", p.bn ?: "")
        }
    }

    fun startTry() {
        val isBnNow = context.resources.configuration.locales[0].language == "bn"
        if (!app.modelStore.isModeReady(selectedMode)) {
            finalResult = if (isBnNow) {
                "আগে ভাষা ডাউনলোড করতে হবে (পিছনে গিয়ে ডাউনলোড করো অথবা সেটিংস → ভাষা)।"
            } else {
                "Please download the language pack first (go back or open Settings → Languages)."
            }
            return
        }
        scope.launch {
            committed = ""
            partial = ""
            finalResult = ""
            try {
                val handle = app.engineHost.startLive(modeObj())
                val wav = File(File(context.cacheDir, "work").apply { mkdirs() }, "try_${System.currentTimeMillis()}.wav")
                val mic = MicRecorder(context, app.testInfoStore, onLevel = { level = it })
                mic.start(wav)
                recorder = mic
                listening = true

                val words = mutableListOf<WordOut>()
                consumerJob = launch(Dispatchers.IO) {
                    while (isActive || mic.liveQueue.isNotEmpty()) {
                        val chunk = mic.liveQueue.poll(40L, TimeUnit.MILLISECONDS)
                        if (chunk != null) {
                            val upd = handle.push(chunk)
                            if (upd.committed.isNotEmpty()) {
                                words.addAll(upd.committed)
                                val j = EngineHost.joinWords(words)
                                withContext(Dispatchers.Main) { committed = j }
                            }
                            withContext(Dispatchers.Main) { partial = upd.partial }
                        } else if (!listening) break
                    }
                    val tail = handle.finish()
                    if (tail.committed.isNotEmpty()) {
                        words.addAll(tail.committed)
                        val j = EngineHost.joinWords(words)
                        withContext(Dispatchers.Main) { committed = j; partial = "" }
                    }
                }
            } catch (_: Throwable) {
                listening = false
            }
        }
    }

    fun stopTry() {
        val mic = recorder ?: return
        recorder = null
        listening = false
        finalizing = true
        scope.launch {
            try {
                val rec = withContext(Dispatchers.IO) { mic.stop() }
                consumerJob?.join()
                val res = app.engineHost.transcribeWav(rec.wavFile.absolutePath, rec.durationSecs, modeObj())
                finalResult = res.text
                committed = ""
                partial = ""
                rec.wavFile.delete()
            } finally {
                finalizing = false
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startTry()
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder?.stop()
            consumerJob?.cancel()
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShunoIconButton(icon = ShunoIcons.Back, contentDescription = "Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            Text(n("3/3"), fontSize = 14.sp, color = c.soft, modifier = Modifier.padding(end = 12.dp))
        }

        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(t("একবার বলে দেখো", "Try it once"), fontFamily = AnekBangla, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = c.ink)
            Spacer(Modifier.height(6.dp))
            Text(
                text = t("বলো:", "Say:") + " আজ আবহাওয়া খুব সুন্দর। Let's start the meeting.",
                fontSize = 15.sp,
                color = c.soft,
            )
        }

        Spacer(Modifier.weight(1f))
        MatraWave(
            modifier = Modifier.fillMaxWidth().height(88.dp),
            mode = if (listening) MatraMode.LIVE else MatraMode.FLAT,
            color = if (listening) c.red else c.green,
            amplitudeFraction = if (listening) (0.14f + level * 0.32f) else 0f,
            strokeWidth = 4.dp,
        )

        Box(modifier = Modifier.fillMaxWidth().height(130.dp).padding(horizontal = 20.dp)) {
            val shown = when {
                finalResult.isNotEmpty() -> buildAnnotatedString { append(finalResult) }
                committed.isNotEmpty() || partial.isNotEmpty() -> buildAnnotatedString {
                    append(committed)
                    if (committed.isNotEmpty() && partial.isNotEmpty()) append(' ')
                    withStyle(SpanStyle(color = c.soft)) { append(partial) }
                }
                finalizing -> buildAnnotatedString { withStyle(SpanStyle(color = c.soft)) { append(t("লিখছি…", "Writing…")) } }
                else -> buildAnnotatedString {}
            }
            Text(shown, fontFamily = NotoSansBengali, fontSize = 21.sp, lineHeight = 34.sp, color = c.ink)
        }

        Spacer(Modifier.weight(1f))
        if (finalResult.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShunoPrimaryButton(text = t("শুনো ব্যবহার শুরু করি", "Start using Shuno"), onClick = onComplete)
                ShunoOutlineButton(text = t("আবার বলো", "Again"), onClick = { finalResult = "" })
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(if (listening) c.red else c.green)
                        .clickable(enabled = !finalizing) {
                            if (listening) {
                                stopTry()
                            } else {
                                val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (ok) startTry() else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (listening) ShunoIcons.Stop else ShunoIcons.Mic,
                        contentDescription = if (listening) "Stop" else "Speak",
                        tint = if (listening) c.onRed else c.onGreen,
                        modifier = Modifier.size(38.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (listening) t("শেষ হলে চাপো", "Tap when done") else t("বলতে চাপো", "Tap to speak"),
                    fontSize = 14.sp,
                    color = c.soft,
                )
                Spacer(Modifier.height(6.dp))
                ShunoTextButton(text = t("পরে করব", "Do this later"), onClick = onComplete)
            }
        }
    }
}
