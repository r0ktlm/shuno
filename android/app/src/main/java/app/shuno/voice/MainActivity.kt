package app.shuno.voice

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.shuno.voice.record.RecordingService
import app.shuno.voice.record.ShunoTileService
import app.shuno.voice.ui.home.HomeScreen
import app.shuno.voice.ui.importfile.ImportProgressScreen
import app.shuno.voice.ui.importfile.ImportSetupScreen
import app.shuno.voice.ui.onboarding.AccessibilityExplainerScreen
import app.shuno.voice.ui.onboarding.IntroPagesScreen
import app.shuno.voice.ui.onboarding.IntroScreen
import app.shuno.voice.ui.onboarding.OnboardingLanguageScreen
import app.shuno.voice.ui.onboarding.PermissionsScreen
import app.shuno.voice.ui.onboarding.RestrictedSettingsScreen
import app.shuno.voice.ui.onboarding.TryItScreen
import app.shuno.voice.ui.record.ActiveRecordingScreen
import app.shuno.voice.ui.record.NewRecordingScreen
import app.shuno.voice.ui.settings.FloatingButtonSettingsScreen
import app.shuno.voice.ui.settings.LanguagesScreen
import app.shuno.voice.ui.settings.MyWordsScreen
import app.shuno.voice.ui.settings.SettingsScreen
import app.shuno.voice.ui.theme.LocalShunoColors
import app.shuno.voice.ui.theme.ShunoTheme
import app.shuno.voice.ui.transcript.TranscriptScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val incomingIntentFlow = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingIntentFlow.value = intent
        val app = application as ShunoApp

        setContent {
            ShunoRoot(app = app, incomingIntentFlow = incomingIntentFlow)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntentFlow.value = intent
    }
}

@Composable
private fun ShunoRoot(
    app: ShunoApp,
    incomingIntentFlow: MutableStateFlow<Intent?>,
) {
    val settingsState = app.settingsStore.settingsFlow.collectAsState(initial = null)
    val settings = settingsState.value
    val scope = rememberCoroutineScope()

    if (settings == null) {
        ShunoTheme {
            Box(Modifier.fillMaxSize().background(LocalShunoColors.current.bg))
        }
        return
    }

    ShunoTheme(
        themeMode = settings.themeMode,
        appLanguage = settings.appLanguage,
    ) {
        val c = LocalShunoColors.current
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val ctrl = WindowCompat.getInsetsController(window, view)
                ctrl.isAppearanceLightStatusBars = !c.isDark
                ctrl.isAppearanceLightNavigationBars = !c.isDark
            }
        }

        val navController = rememberNavController()
        var pendingImportUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
        val startDestination = remember(settings.onboardingDone) {
            if (settings.onboardingDone) "home" else "intro"
        }

        // Background warm-up & crash recovery on app open
        LaunchedEffect(Unit) {
            launch(Dispatchers.IO) {
                try {
                    app.engineHost.ensureReady()
                    val reps = app.repository.getReplacements().map { it.fromText to it.toText }
                    app.engineHost.applyCleaningOptions(settings.numberStyle, reps)
                    app.repository.findAndRepairUnfinishedRecordings()
                } catch (_: Throwable) {
                }
            }
        }

        // Handle Share-In intents, Quick Settings Tile, and Notification deep-links
        val incomingIntent by incomingIntentFlow.collectAsState()
        LaunchedEffect(incomingIntent) {
            val intent = incomingIntent ?: return@LaunchedEffect
            incomingIntentFlow.value = null
            when (intent.action) {
                Intent.ACTION_SEND -> {
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) {
                        pendingImportUris = listOf(uri)
                        navController.navigate("import_setup")
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    if (!uris.isNullOrEmpty()) {
                        pendingImportUris = uris
                        navController.navigate("import_setup")
                    }
                }
                ShunoTileService.ACTION_QUICK_RECORD -> {
                    if (RecordingService.state.value.isActive) {
                        navController.navigate("record_active")
                    } else {
                        navController.navigate("record_new")
                    }
                }
                else -> {
                    val openId = intent.getLongExtra("open_transcript_id", -1L)
                    if (openId > 0L) {
                        navController.navigate("transcript/$openId")
                    }
                }
            }
        }

        val filePicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNotEmpty()) {
                pendingImportUris = uris
                navController.navigate("import_setup")
            }
        }

        // Root edge-to-edge background + safe system bar & keyboard insets for ALL screens
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.bg)
                .systemBarsPadding()
                .imePadding(),
        ) {
            NavHost(
                navController = navController,
                startDestination = startDestination,
            ) {
                // --- Onboarding (A1, B1-B3, C1-C3, D1, E1) ---
                composable("intro") {
                    IntroScreen(
                        app = app,
                        onDone = {
                            navController.navigate("intro_pages") {
                                popUpTo("intro") { inclusive = true }
                            }
                        },
                    )
                }

                composable("intro_pages") {
                    IntroPagesScreen(
                        onFinished = { navController.navigate("onb_perms") },
                    )
                }

                composable("onb_perms") {
                    PermissionsScreen(
                        stepLabel = "1/3",
                        onBack = { navController.popBackStack() },
                        onOpenAccessibilityExplainer = { navController.navigate("acc_explain") },
                        onContinue = { navController.navigate("onb_lang") },
                    )
                }

                composable("onb_lang") {
                    OnboardingLanguageScreen(
                        app = app,
                        selectedMode = settings.languageMode,
                        onSelectMode = { mode -> scope.launch { app.settingsStore.setLanguageMode(mode) } },
                        onBack = { navController.popBackStack() },
                        onMoreLanguages = { navController.navigate("languages") },
                        onContinue = { navController.navigate("onb_try") },
                    )
                }

                composable("onb_try") {
                    TryItScreen(
                        app = app,
                        selectedMode = settings.languageMode,
                        onBack = { navController.popBackStack() },
                        onComplete = {
                            scope.launch { app.settingsStore.setOnboardingDone(true) }
                            navController.navigate("home") {
                                popUpTo(0) { inclusive = true }
                            }
                        },
                    )
                }

                // --- Home (H1, H2) ---
                composable("home") {
                    HomeScreen(
                        app = app,
                        onOpenSettings = { navController.navigate("settings") },
                        onOpenAccessibilityFix = { navController.navigate("acc_explain") },
                        onStartNewRecord = { navController.navigate("record_new") },
                        onOpenActiveRecord = { navController.navigate("record_active") },
                        onPickImportFile = { filePicker.launch(arrayOf("audio/*", "video/*")) },
                        onOpenTranscript = { id -> navController.navigate("transcript/$id") },
                    )
                }

                // --- Recording (R1, R2, R3) ---
                composable("record_new") {
                    NewRecordingScreen(
                        defaultLanguageMode = settings.languageMode,
                        defaultLiveText = settings.liveTextEnabled,
                        onBack = { navController.popBackStack() },
                        onStarted = {
                            navController.navigate("record_active") {
                                popUpTo("record_new") { inclusive = true }
                            }
                        },
                    )
                }

                composable("record_active") {
                    ActiveRecordingScreen(
                        onBack = { navController.popBackStack() },
                        onStoppedNavigateTranscript = { id ->
                            navController.navigate("transcript/$id") {
                                popUpTo("record_active") { inclusive = true }
                            }
                        },
                    )
                }

                // --- File Import (I1, I2) ---
                composable("import_setup") {
                    ImportSetupScreen(
                        uris = pendingImportUris,
                        defaultLanguageMode = settings.languageMode,
                        onBack = { navController.popBackStack() },
                        onStarted = {
                            navController.navigate("import_progress") {
                                popUpTo("import_setup") { inclusive = true }
                            }
                        },
                    )
                }

                composable("import_progress") {
                    ImportProgressScreen(
                        onBackToHome = {
                            navController.navigate("home") {
                                popUpTo("home") { inclusive = false }
                            }
                        },
                        onDoneOpenTranscript = { id ->
                            navController.navigate("transcript/$id") {
                                popUpTo("import_progress") { inclusive = true }
                            }
                        },
                    )
                }

                // --- Transcript (T1, T2, T3, T4) ---
                composable(
                    route = "transcript/{id}",
                    arguments = listOf(navArgument("id") { type = NavType.LongType }),
                ) { backStackEntry ->
                    val id = backStackEntry.arguments?.getLong("id") ?: -1L
                    TranscriptScreen(
                        transcriptId = id,
                        onBack = { navController.popBackStack() },
                    )
                }

                // --- Settings (S1, S2, L1, W1) ---
                composable("settings") {
                    SettingsScreen(
                        onBack = { navController.popBackStack() },
                        onOpenBubbleSettings = { navController.navigate("settings_bubble") },
                        onOpenLanguages = { navController.navigate("languages") },
                        onOpenMyWords = { navController.navigate("my_words") },
                        onOpenPermissions = { navController.navigate("permissions") },
                    )
                }

                composable("settings_bubble") {
                    FloatingButtonSettingsScreen(
                        onBack = { navController.popBackStack() },
                        onOpenPermissions = { navController.navigate("permissions") },
                    )
                }

                composable("languages") {
                    LanguagesScreen(onBack = { navController.popBackStack() })
                }

                composable("my_words") {
                    MyWordsScreen(onBack = { navController.popBackStack() })
                }

                // --- Permissions & Accessibility Guides (C1, C2, C3) ---
                composable("permissions") {
                    PermissionsScreen(
                        stepLabel = null,
                        onBack = { navController.popBackStack() },
                        onOpenAccessibilityExplainer = { navController.navigate("acc_explain") },
                        onContinue = { navController.popBackStack() },
                    )
                }

                composable("acc_explain") {
                    AccessibilityExplainerScreen(
                        onClose = { navController.popBackStack() },
                        onOpenRestrictedHelp = { navController.navigate("restricted_help") },
                    )
                }

                composable("restricted_help") {
                    RestrictedSettingsScreen(onClose = { navController.popBackStack() })
                }
            }
        }
    }
}
