package app.shuno.voice.bubble

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.PopupMenu
import androidx.core.app.NotificationCompat
import app.shuno.voice.MainActivity
import app.shuno.voice.R
import app.shuno.voice.ShunoApp
import app.shuno.voice.audio.MicRecorder
import app.shuno.voice.core.EngineHost
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.WordOut
import app.shuno.voice.record.RecordingService
import app.shuno.voice.typing.InsertResult
import app.shuno.voice.typing.ShunoAccessibilityService
import app.shuno.voice.typing.TextInserter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Foreground microphone service that hosts the floating voice-typing button (Section 9).
 * - Started ONLY from inside Shuno or a notification tap (START_NOT_STICKY).
 * - Uses TYPE_ACCESSIBILITY_OVERLAY when ShunoAccessibilityService is enabled,
 *   or falls back to TYPE_APPLICATION_OVERLAY (top 55% + clipboard) when disabled.
 * - Microphone opens ONLY on bubble tap and closes immediately on stop/cancel.
 */
class BubbleService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var bubbleView: BubbleView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var usingAccessibilityOverlay = false

    private var savedSideRight = true
    private var savedYFraction = 0.45f
    private var activeMode = "bn"
    private var vibrateEnabled = true
    private var showOnlyWithKeyboard = false

    private var recorder: MicRecorder? = null
    private var isDictating = false
    private var liveConsumerJob: Job? = null
    @Volatile private var liveFinalWords: List<WordOut> = emptyList()
    private var timerJob: Job? = null
    private var idleFadeJob: Job? = null
    private var resetStateJob: Job? = null
    private var targetPackageOnStart: String? = null
    private var lastInsertedChunk: String? = null
    private var currentWavFile: File? = null
    private var silentSeconds = 0
    private var elapsedSeconds = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBubbleAndSelf()
                return START_NOT_STICKY
            }
            else -> startBubbleForeground()
        }
        return START_NOT_STICKY
    }

    private fun startBubbleForeground() {
        val app = application as ShunoApp
        try {
            val notif = buildOngoingNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (t: Throwable) {
            app.testInfoStore.recordLastError("bubble_fgs", t)
            showTapToRestartNotification(this)
            stopSelf()
            return
        }

        _isRunning.value = true

        // Proactively warm up the offline speech engine in background so tapping the bubble responds immediately
        scope.launch(Dispatchers.IO) {
            try {
                app.engineHost.ensureReady()
            } catch (_: Throwable) {
            }
        }

        scope.launch {
            val settings = app.settingsStore.current()
            savedSideRight = settings.bubbleSideRight
            savedYFraction = settings.bubbleYFraction
            activeMode = settings.languageMode
            vibrateEnabled = settings.vibrateEnabled
            showOnlyWithKeyboard = settings.bubbleShowMode == "keyboard_only"
            app.settingsStore.setBubbleEnabled(true)

            attachBubbleWindow()
            bubbleView?.circleSizeDp = when (settings.bubbleSize) {
                "small" -> 40f
                "large" -> 54f
                else -> 46f
            }
            observeEnvironment()
            // Live-apply bubble settings when changed in Settings -> Floating button (S2)
            launch {
                app.settingsStore.settingsFlow.collect { s ->
                    vibrateEnabled = s.vibrateEnabled
                    showOnlyWithKeyboard = s.bubbleShowMode == "keyboard_only"
                    activeMode = s.languageMode
                    bubbleView?.circleSizeDp = when (s.bubbleSize) {
                        "small" -> 40f
                        "large" -> 54f
                        else -> 46f
                    }
                    updatePosition(immediate = true)
                }
            }
        }
    }

    private fun attachBubbleWindow() {
        detachBubbleWindow()
        val acc = ShunoAccessibilityService.instance
        val canDrawOverlay = Settings.canDrawOverlays(this)

        val windowContext: Context
        val windowType: Int
        if (acc != null) {
            windowContext = acc
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            usingAccessibilityOverlay = true
        } else if (canDrawOverlay) {
            windowContext = this
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            usingAccessibilityOverlay = false
        } else {
            stopBubbleAndSelf()
            return
        }

        val wm = windowContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val view = BubbleView(
            context = windowContext,
            onTapMain = { onBubbleTapped() },
            onTapCancel = { cancelDictation() },
            onTapConfirm = { stopDictationAndInsert() },
            onTapUndo = { performUndo() },
            onLongPress = { showQuickMenu() },
            onDragMove = { dx, dy -> handleDragMove(dx, dy) },
            onDragEnd = { handleDragEnd() },
        )
        bubbleView = view

        val (initW, initH) = view.desiredSizePx()
        val params = WindowManager.LayoutParams(
            initW,
            initH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        layoutParams = params

        updatePosition(immediate = true)
        wm.addView(view, params)
        scheduleIdleFade()
    }

    private fun detachBubbleWindow() {
        val view = bubbleView ?: return
        view.stopAnimationLoop()
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
        }
        bubbleView = null
        layoutParams = null
        windowManager = null
    }

    private fun observeEnvironment() {
        scope.launch {
            combine(
                ShunoAccessibilityService.connected,
                ShunoAccessibilityService.environment,
            ) { connected, env -> connected to env }
                .collect { (connected, env) ->
                    // Re-attach if Accessibility was toggled on/off
                    if (connected != usingAccessibilityOverlay && bubbleView != null) {
                        attachBubbleWindow()
                    }
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                    val kbHidden = showOnlyWithKeyboard && env.imeBox == null
                    val hide = env.isPasswordFocused || km.isKeyguardLocked || kbHidden
                    bubbleView?.visibility = if (hide && !isDictating) android.view.View.GONE else android.view.View.VISIBLE
                    updatePosition(immediate = false)
                }
        }
    }

    private fun safeArea(): IntBox {
        val dm = resources.displayMetrics
        val topInset = (28 * dm.density).toInt()
        val bottomInset = (24 * dm.density).toInt()
        return IntBox(0, topInset, dm.widthPixels, (dm.heightPixels - bottomInset).coerceAtLeast(topInset + 200))
    }

    private fun updatePosition(immediate: Boolean) {
        val view = bubbleView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return

        val dm = resources.displayMetrics
        val edgeMargin = (8 * dm.density).toInt()
        val kbMargin = (12 * dm.density).toInt()
        val safe = safeArea()

        val (w, h) = view.desiredSizePx()

        val userBox = BubblePositioner.boxFromNormalized(
            sideRight = savedSideRight,
            yFraction = savedYFraction,
            bubbleWidth = w,
            bubbleHeight = h,
            safe = safe,
            edgeMarginPx = edgeMargin,
        )
        val env = ShunoAccessibilityService.environment.value
        val target = BubblePositioner.targetPosition(
            userPos = userBox,
            ime = env.imeBox,
            focusedBox = env.focusedBox,
            safe = safe,
            marginPx = kbMargin,
            fallbackTop55Only = !usingAccessibilityOverlay,
        )

        if (params.x != target.x || params.y != target.y || params.width != w || params.height != h || immediate) {
            params.width = w
            params.height = h
            params.x = target.x
            params.y = target.y
            if (view.isAttachedToWindow) {
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun handleDragMove(dx: Int, dy: Int) {
        val view = bubbleView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        params.x += dx
        params.y += dy
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun handleDragEnd() {
        val view = bubbleView ?: return
        val params = layoutParams ?: return
        val safe = safeArea()
        val (sideRight, yFrac) = BubblePositioner.snapToEdge(
            centerX = params.x + view.width / 2,
            topY = params.y,
            bubbleHeight = view.height,
            safe = safe,
        )
        savedSideRight = sideRight
        savedYFraction = yFrac
        val app = application as ShunoApp
        scope.launch { app.settingsStore.setBubblePosition(sideRight, yFrac) }
        updatePosition(immediate = true)
        scheduleIdleFade()
    }

    private fun onBubbleTapped() {
        if (RecordingService.state.value.isActive) {
            showTemporaryMessage("রেকর্ড চলছে")
            return
        }
        startDictation()
    }

    private fun startDictation() {
        if (isDictating || recorder != null) return
        isDictating = true
        val app = application as ShunoApp
        resetStateJob?.cancel()
        idleFadeJob?.cancel()
        vibrateLight()

        targetPackageOnStart = ShunoAccessibilityService.instance?.currentActivePackage()
        elapsedSeconds = 0
        silentSeconds = 0

        val view = bubbleView ?: run {
            isDictating = false
            return
        }
        view.idleFaded = false
        view.state = BubbleUiState.Listening(0, 0f, "")
        view.startAnimationLoop()
        updatePosition(immediate = true)

        scope.launch {
            try {
                if (!app.modelStore.isModeReady(activeMode)) {
                    isDictating = false
                    showTemporaryMessage("অ্যাপ থেকে ভাষা নামাও")
                    return@launch
                }
                liveFinalWords = emptyList()
                val mode = resolveMode(app, activeMode)
                val phrases = withContext(Dispatchers.IO) { app.database.shunoDao().getMyWordStrings() }
                val liveHandle = app.engineHost.startLive(mode, phrases)

                val workDir = File(cacheDir, "work").apply { mkdirs() }
                val wav = File(workDir, "bubble_${System.currentTimeMillis()}.wav")
                currentWavFile = wav

                val mic = MicRecorder(
                    context = this@BubbleService,
                    testInfoStore = app.testInfoStore,
                    onLevel = { lvl ->
                        if (lvl > 0.04f) silentSeconds = 0
                        // Always marshal View updates onto Main thread (never touch View from mic capture thread!)
                        scope.launch(Dispatchers.Main.immediate) {
                            val cur = bubbleView?.state
                            if (cur is BubbleUiState.Listening) {
                                bubbleView?.state = cur.copy(level = lvl)
                            }
                        }
                    },
                )
                mic.start(wav)
                recorder = mic

                val settings = app.settingsStore.current()
                val autoStopSecs = settings.silenceAutoStopSecs

                timerJob = launch {
                    while (isActive && recorder != null) {
                        delay(1000L)
                        elapsedSeconds++
                        silentSeconds++
                        val cur = bubbleView?.state
                        if (cur is BubbleUiState.Listening) {
                            bubbleView?.state = cur.copy(elapsedSecs = elapsedSeconds)
                        }
                        // Max 5 minutes or silence auto-stop (Section 9.4)
                        if (elapsedSeconds >= 300 || (autoStopSecs > 0 && elapsedSeconds >= 3 && silentSeconds >= autoStopSecs)) {
                            stopDictationAndInsert()
                            break
                        }
                    }
                }

                val committed = mutableListOf<WordOut>()
                liveConsumerJob = launch(Dispatchers.IO) {
                    try {
                        while (isActive || mic.liveQueue.isNotEmpty()) {
                            val chunk = mic.liveQueue.poll(40L, TimeUnit.MILLISECONDS)
                            if (chunk != null) {
                                val upd = liveHandle.push(chunk)
                                if (upd.committed.isNotEmpty()) committed.addAll(upd.committed)
                                val draft = buildString {
                                    append(EngineHost.joinWords(committed))
                                    if (committed.isNotEmpty() && upd.partial.isNotBlank()) append(' ')
                                    append(upd.partial)
                                }.trim()
                                withContext(Dispatchers.Main) {
                                    val cur = bubbleView?.state
                                    if (cur is BubbleUiState.Listening) {
                                        bubbleView?.state = cur.copy(draft = draft)
                                        bubbleView?.post { updatePosition(immediate = true) }
                                    }
                                }
                            } else if (recorder == null) {
                                break
                            }
                        }
                        val tail = liveHandle.finish()
                        if (tail.committed.isNotEmpty()) committed.addAll(tail.committed)
                        liveFinalWords = committed.toList()
                    } catch (t: Throwable) {
                        app.testInfoStore.recordLastError("bubble_live", t)
                    }
                }
            } catch (t: Throwable) {
                app.testInfoStore.recordLastError("bubble_start", t)
                isDictating = false
                cleanupWorkAudio()
                showTemporaryMessage("মাইক্রোফোন চালু হয়নি")
            }
        }
    }

    private fun cancelDictation() {
        val mic = recorder
        recorder = null
        isDictating = false
        timerJob?.cancel()
        timerJob = null
        scope.launch {
            withContext(Dispatchers.IO) { mic?.stop() }
            liveConsumerJob?.cancel()
            liveConsumerJob = null
            cleanupWorkAudio()
            resetToReady()
        }
    }

    private fun stopDictationAndInsert() {
        val mic = recorder ?: return
        recorder = null
        isDictating = false
        timerJob?.cancel()
        timerJob = null
        vibrateLight()

        bubbleView?.state = BubbleUiState.Working("লিখছি…")
        updatePosition(immediate = true)

        val app = application as ShunoApp
        scope.launch {
            try {
                val recorded = withContext(Dispatchers.IO) { mic.stop() }
                liveConsumerJob?.join()
                liveConsumerJob = null

                // Fast path: in single-language modes (e.g. default Bangla or English), live streaming
                // has ALREADY decoded and cleaned every chunk — use it immediately (~150-250ms) instead of
                // re-transcribing the entire WAV file from scratch (which added 1-2s delay!).
                // Only run a full offline WAV pass for Smart (bn+en) routing or if live fell behind.
                val streamedWords = liveFinalWords
                val finalWords: List<WordOut>
                val finalText: String
                if (activeMode != "smart" && !recorded.fellBehindLive && streamedWords.isNotEmpty()) {
                    finalWords = streamedWords
                    finalText = EngineHost.joinWords(streamedWords)
                } else {
                    val mode = resolveMode(app, activeMode)
                    val phrases = withContext(Dispatchers.IO) { app.database.shunoDao().getMyWordStrings() }
                    val res = app.engineHost.transcribeWav(
                        wavPath = recorded.wavFile.absolutePath,
                        audioDurationSecs = recorded.durationSecs,
                        mode = mode,
                        phrases = phrases,
                    )
                    finalWords = res.words
                    finalText = res.text
                }
                cleanupWorkAudio()

                if (finalText.isBlank()) {
                    showTemporaryMessage("কথা শোনা যায়নি")
                    return@launch
                }

                // Optionally save voice typing history if enabled in Settings -> Floating button
                val settings = app.settingsStore.current()
                if (settings.saveTypingHistory) {
                    launch(Dispatchers.IO) {
                        val title = finalText.take(40).trim().ifEmpty { "ভয়েস টাইপিং" }
                        val id = app.repository.createRecording(title, activeMode, "")
                        app.repository.updateAudioPath(id, null)
                        app.repository.saveFinalWords(id, finalWords, (recorded.durationSecs * 1000).toLong())
                    }
                }

                val result = TextInserter.insert(
                    context = this@BubbleService,
                    service = ShunoAccessibilityService.instance,
                    text = finalText,
                    expectedPackage = targetPackageOnStart,
                )

                when (result) {
                    is InsertResult.Inserted -> {
                        lastInsertedChunk = null
                        bubbleView?.stopAnimationLoop()
                        bubbleView?.state = BubbleUiState.Done
                        updatePosition(immediate = true)
                        resetStateJob = launch {
                            delay(900L)
                            resetToReady()
                        }
                    }
                    is InsertResult.CopiedToClipboard, is InsertResult.SwitchedAppCopied -> {
                        showTemporaryMessage("কপি হয়েছে, পেস্ট করো")
                    }
                    is InsertResult.BlockedPassword -> {
                        resetToReady()
                    }
                }
            } catch (t: Throwable) {
                app.testInfoStore.recordLastError("bubble_insert", t)
                cleanupWorkAudio()
                showTemporaryMessage("লেখা যায়নি")
            }
        }
    }

    private fun performUndo() {
        val chunk = lastInsertedChunk ?: return
        resetStateJob?.cancel()
        lastInsertedChunk = null
        TextInserter.undoLastInsert(ShunoAccessibilityService.instance, chunk)
        resetToReady()
    }

    private fun showQuickMenu() {
        val view = bubbleView ?: return
        val popup = PopupMenu(view.context, view)
        popup.menu.add(0, 1, 0, if (activeMode == "smart") "● স্মার্ট (BN+EN)" else "স্মার্ট (BN+EN)")
        popup.menu.add(0, 2, 1, if (activeMode == "bn") "● বাংলা" else "বাংলা")
        popup.menu.add(0, 3, 2, if (activeMode == "en") "● English" else "English")
        popup.menu.add(0, 4, 3, "শুনো খোলো")
        popup.menu.add(0, 5, 4, "লুকাও")
        popup.setOnMenuItemClickListener { item ->
            val app = application as ShunoApp
            when (item.itemId) {
                1 -> { activeMode = "smart"; scope.launch { app.settingsStore.setLanguageMode("smart") } }
                2 -> { activeMode = "bn"; scope.launch { app.settingsStore.setLanguageMode("bn") } }
                3 -> { activeMode = "en"; scope.launch { app.settingsStore.setLanguageMode("en") } }
                4 -> {
                    startActivity(
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                5 -> stopBubbleAndSelf()
            }
            true
        }
        popup.show()
    }

    private fun showTemporaryMessage(msg: String) {
        resetStateJob?.cancel()
        bubbleView?.stopAnimationLoop()
        bubbleView?.state = BubbleUiState.Message(msg)
        bubbleView?.post { updatePosition(immediate = true) }
        resetStateJob = scope.launch {
            delay(3000L)
            resetToReady()
        }
    }

    private fun resetToReady() {
        bubbleView?.stopAnimationLoop()
        bubbleView?.state = BubbleUiState.Ready
        bubbleView?.post { updatePosition(immediate = true) }
        scheduleIdleFade()
    }

    private fun scheduleIdleFade() {
        idleFadeJob?.cancel()
        idleFadeJob = scope.launch {
            delay(3000L)
            if (bubbleView?.state is BubbleUiState.Ready) {
                bubbleView?.idleFaded = true
            }
        }
    }

    private fun cleanupWorkAudio() {
        currentWavFile?.let { f ->
            try {
                f.delete()
            } catch (_: Throwable) {
            }
        }
        currentWavFile = null
    }

    private fun resolveMode(app: ShunoApp, mode: String): LanguageMode {
        val paths = app.modelStore.builtInModelPaths()
        return when (mode) {
            "bn" -> LanguageMode.Fixed("bn", paths.bn ?: "")
            "en" -> LanguageMode.Fixed("en", paths.en ?: "")
            else -> LanguageMode.Smart
        }
    }

    private fun vibrateLight() {
        if (!vibrateEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Throwable) {
        }
    }

    private fun stopBubbleAndSelf() {
        val app = application as ShunoApp
        scope.launch { app.settingsStore.setBubbleEnabled(false) }
        recorder?.stop()
        recorder = null
        cleanupWorkAudio()
        detachBubbleWindow()
        _isRunning.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Floating button",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the Shuno floating voice button ready"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildOngoingNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val turnOffIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, BubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0B6B52.toInt())
            .setContentTitle("শুনো বাটন চালু আছে")
            .setContentText("চাপ দিলে তবেই মাইক্রোফোন খোলে")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "বন্ধ করো", turnOffIntent)
            .build()
    }

    override fun onDestroy() {
        detachBubbleWindow()
        recorder?.stop()
        cleanupWorkAudio()
        _isRunning.value = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "shuno_bubble"
        private const val NOTIF_ID = 1002
        private const val RESTART_NOTIF_ID = 1003

        const val ACTION_START = "app.shuno.voice.bubble.START"
        const val ACTION_STOP = "app.shuno.voice.bubble.STOP"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, BubbleService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BubbleService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun showTapToRestartNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Floating button",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            nm.createNotificationChannel(ch)
            val startPi = PendingIntent.getForegroundService(
                context,
                12,
                Intent(context, BubbleService::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(0xFF0B6B52.toInt())
                .setContentTitle("শুনো বাটন চালু করতে চাপো")
                .setContentText("Tap to turn on the Shuno button")
                .setAutoCancel(true)
                .setContentIntent(startPi)
                .build()
            nm.notify(RESTART_NOTIF_ID, notif)
        }
    }
}
