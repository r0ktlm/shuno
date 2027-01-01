package app.shuno.voice.record

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import app.shuno.voice.MainActivity
import app.shuno.voice.R
import app.shuno.voice.ShunoApp
import app.shuno.voice.audio.AacEncoder
import app.shuno.voice.audio.MicRecorder
import app.shuno.voice.core.EngineHost
import app.shuno.voice.ffi.LanguageMode
import app.shuno.voice.ffi.WordOut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class RecordingState(
    val isActive: Boolean = false,
    val isPaused: Boolean = false,
    val isFinalizing: Boolean = false,
    val transcriptId: Long? = null,
    val title: String = "",
    val languageMode: String = "smart",
    val elapsedMs: Long = 0L,
    val level: Float = 0f,
    val committedText: String = "",
    val partialText: String = "",
    val silenced: Boolean = false,
    val liveBehind: Boolean = false,
    val lowStorageWarning: Boolean = false,
    val bookmarksCount: Int = 0,
    val finalizeProgress: Float = 0f,
    val error: String? = null,
)

class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recorder: MicRecorder? = null
    private var liveConsumerJob: Job? = null
    private var timerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var activeTranscriptId: Long? = null
    private var activeLanguageMode: String = "smart"
    private var activeTitle: String = ""
    private var accumulatedMs: Long = 0L
    private var resumeStartMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val langMode = intent.getStringExtra(EXTRA_LANG_MODE) ?: "smart"
                val liveText = intent.getBooleanExtra(EXTRA_LIVE_TEXT, true)
                startRecording(title, langMode, liveText)
            }
            ACTION_PAUSE -> togglePause(true)
            ACTION_RESUME -> togglePause(false)
            ACTION_BOOKMARK -> addBookmark()
            ACTION_STOP -> stopRecordingAndFinalize()
            ACTION_RECOVER -> {
                val id = intent.getLongExtra(EXTRA_TRANSCRIPT_ID, -1L)
                if (id > 0L) recoverTranscript(id)
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording(rawTitle: String, langMode: String, liveText: Boolean) {
        if (_state.value.isActive) return

        val app = application as ShunoApp
        val freeBytes = StatFs(filesDir.absolutePath).availableBytes
        if (freeBytes < MIN_STOP_STORAGE_BYTES) {
            _state.value = RecordingState(error = "Not enough storage space (under 100 MB free).")
            stopSelf()
            return
        }
        val lowWarn = freeBytes < WARN_STORAGE_BYTES

        val defaultTitle = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date())
        activeTitle = rawTitle.trim().ifEmpty { defaultTitle }
        activeLanguageMode = langMode
        accumulatedMs = 0L
        resumeStartMs = System.currentTimeMillis()

        try {
            val notif = buildNotification(activeTitle, 0L, paused = false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (t: Throwable) {
            app.testInfoStore.recordLastError("rec_fgs", t)
            _state.value = RecordingState(error = "Could not start recording service: ${t.message}")
            stopSelf()
            return
        }

        acquireWakeLock()

        scope.launch {
            try {
                val audioDir = File(filesDir, "audio").apply { mkdirs() }
                val wavFile = File(audioDir, "rec_${System.currentTimeMillis()}.wav")
                val id = withContext(Dispatchers.IO) {
                    app.repository.createRecording(activeTitle, langMode, wavFile.absolutePath)
                }
                activeTranscriptId = id

                val mode = resolveLanguageMode(app, langMode)
                val phrases = withContext(Dispatchers.IO) { app.database.shunoDao().getMyWordStrings() }
                val liveHandle = if (liveText) app.engineHost.startLive(mode, phrases) else null

                val mic = MicRecorder(
                    context = this@RecordingService,
                    testInfoStore = app.testInfoStore,
                    onLevel = { lvl -> _state.value = _state.value.copy(level = lvl) },
                    onSilencedChanged = { s -> _state.value = _state.value.copy(silenced = s) },
                    onLiveBehind = { _state.value = _state.value.copy(liveBehind = true) },
                )
                mic.start(wavFile)
                recorder = mic

                _state.value = RecordingState(
                    isActive = true,
                    isPaused = false,
                    transcriptId = id,
                    title = activeTitle,
                    languageMode = langMode,
                    lowStorageWarning = lowWarn,
                )

                // Timer & notification updater + low-storage safety check
                timerJob = launch {
                    while (isActive && _state.value.isActive) {
                        delay(1000L)
                        val cur = currentElapsedMs()
                        _state.value = _state.value.copy(elapsedMs = cur)
                        updateNotification(activeTitle, cur, _state.value.isPaused)
                        if (StatFs(filesDir.absolutePath).availableBytes < MIN_STOP_STORAGE_BYTES) {
                            stopRecordingAndFinalize()
                            break
                        }
                    }
                }

                // Live recognition consumer
                if (liveHandle != null) {
                    val committedWords = mutableListOf<WordOut>()
                    liveConsumerJob = launch(Dispatchers.IO) {
                        try {
                            while (isActive || mic.liveQueue.isNotEmpty()) {
                                val chunk = mic.liveQueue.poll(150L, TimeUnit.MILLISECONDS)
                                if (chunk != null) {
                                    val upd = liveHandle.push(chunk)
                                    if (upd.committed.isNotEmpty()) {
                                        committedWords.addAll(upd.committed)
                                        val text = EngineHost.joinWords(committedWords)
                                        _state.value = _state.value.copy(committedText = text)
                                    }
                                    _state.value = _state.value.copy(partialText = upd.partial)
                                } else if (!_state.value.isActive) {
                                    break
                                }
                            }
                            val fin = liveHandle.finish()
                            if (fin.committed.isNotEmpty()) {
                                committedWords.addAll(fin.committed)
                                _state.value = _state.value.copy(
                                    committedText = EngineHost.joinWords(committedWords),
                                    partialText = "",
                                )
                            }
                        } catch (t: Throwable) {
                            app.testInfoStore.recordLastError("rec_live", t)
                        }
                    }
                }
            } catch (t: Throwable) {
                app.testInfoStore.recordLastError("rec_start", t)
                _state.value = RecordingState(error = t.message ?: t.javaClass.simpleName)
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun togglePause(pause: Boolean) {
        val cur = _state.value
        if (!cur.isActive || cur.isPaused == pause) return
        if (pause) {
            accumulatedMs += (System.currentTimeMillis() - resumeStartMs).coerceAtLeast(0L)
            recorder?.setPaused(true)
            _state.value = cur.copy(isPaused = true, elapsedMs = accumulatedMs, level = 0f, partialText = "")
            updateNotification(activeTitle, accumulatedMs, paused = true)
        } else {
            resumeStartMs = System.currentTimeMillis()
            recorder?.setPaused(false)
            _state.value = cur.copy(isPaused = false)
            updateNotification(activeTitle, accumulatedMs, paused = false)
        }
    }

    private fun addBookmark() {
        val id = activeTranscriptId ?: return
        val atMs = currentElapsedMs()
        val app = application as ShunoApp
        scope.launch(Dispatchers.IO) {
            app.repository.addBookmark(id, atMs)
            _state.value = _state.value.copy(bookmarksCount = _state.value.bookmarksCount + 1)
        }
    }

    private fun stopRecordingAndFinalize() {
        val mic = recorder ?: return
        recorder = null
        val app = application as ShunoApp
        val id = activeTranscriptId
        val langMode = activeLanguageMode
        val durationMs = currentElapsedMs()
        val draftText = buildString {
            append(_state.value.committedText)
            if (_state.value.committedText.isNotBlank() && _state.value.partialText.isNotBlank()) append(' ')
            append(_state.value.partialText)
        }

        timerJob?.cancel()
        timerJob = null
        _state.value = _state.value.copy(
            isActive = false,
            isPaused = false,
            isFinalizing = true,
            level = 0f,
            finalizeProgress = 0f,
        )

        scope.launch {
            try {
                val recorded = withContext(Dispatchers.IO) { mic.stop() }
                liveConsumerJob?.join()
                liveConsumerJob = null

                if (id != null) {
                    val actualDurMs = (recorded.durationSecs * 1000.0).toLong().coerceAtLeast(durationMs)
                    withContext(Dispatchers.IO) {
                        app.repository.saveDraft(id, draftText, actualDurMs)
                    }
                    finalizeTranscript(app, id, recorded.wavFile, recorded.durationSecs, langMode)
                }
            } catch (t: Throwable) {
                app.testInfoStore.recordLastError("rec_stop", t)
                if (id != null) {
                    withContext(Dispatchers.IO) {
                        app.repository.markFailed(id, t.javaClass.simpleName, durationMs)
                    }
                }
            } finally {
                _state.value = RecordingState()
                activeTranscriptId = null
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun recoverTranscript(transcriptId: Long) {
        val app = application as ShunoApp
        scope.launch {
            try {
                val item = withContext(Dispatchers.IO) { app.repository.getTranscript(transcriptId) }
                    ?: return@launch
                val wav = item.audioPath?.let(::File) ?: return@launch
                if (!wav.isFile) return@launch
                val durSecs = item.durationMs / 1000.0
                _state.value = RecordingState(isFinalizing = true, transcriptId = transcriptId, title = item.title)
                finalizeTranscript(app, transcriptId, wav, durSecs, item.languageMode)
            } catch (t: Throwable) {
                app.testInfoStore.recordLastError("rec_recover", t)
            } finally {
                _state.value = RecordingState()
                stopSelf()
            }
        }
    }

    private suspend fun finalizeTranscript(
        app: ShunoApp,
        transcriptId: Long,
        wavFile: File,
        durationSecs: Double,
        langMode: String,
    ) {
        val durationMs = (durationSecs * 1000.0).toLong()
        val mode = resolveLanguageMode(app, langMode)
        val phrases = withContext(Dispatchers.IO) { app.database.shunoDao().getMyWordStrings() }
        val res = app.engineHost.transcribeWav(
            wavPath = wavFile.absolutePath,
            audioDurationSecs = durationSecs,
            mode = mode,
            phrases = phrases,
            onProgress = { p ->
                _state.value = _state.value.copy(finalizeProgress = p)
                scope.launch(Dispatchers.IO) { app.repository.updateProgress(transcriptId, p, durationMs) }
            },
        )
        withContext(Dispatchers.IO) {
            app.repository.saveFinalWords(transcriptId, res.words, durationMs)
            // Convert WAV -> AAC .m4a (mono, 48 kbps), verify duration, then delete WAV (Section 8)
            val m4a = File(wavFile.parentFile, wavFile.nameWithoutExtension + ".m4a")
            if (AacEncoder.convertWavToM4a(wavFile, m4a, durationMs)) {
                app.repository.updateAudioPath(transcriptId, m4a.absolutePath)
                wavFile.delete()
            }
        }
    }

    private fun resolveLanguageMode(app: ShunoApp, mode: String): LanguageMode {
        val paths = app.modelStore.builtInModelPaths()
        return when (mode) {
            "bn" -> LanguageMode.Fixed("bn", paths.bn ?: "")
            "en" -> LanguageMode.Fixed("en", paths.en ?: "")
            else -> LanguageMode.Smart
        }
    }

    private fun currentElapsedMs(): Long {
        return if (_state.value.isPaused) {
            accumulatedMs
        } else {
            accumulatedMs + (System.currentTimeMillis() - resumeStartMs).coerceAtLeast(0L)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shuno::RecordingWakeLock")
        wl.acquire(4 * 60 * 60 * 1000L) // up to 4 hours safety cap
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Recording",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Controls while Shuno is recording"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(title: String, elapsedMs: Long, paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseOrResume = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bookmarkIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, RecordingService::class.java).setAction(ACTION_BOOKMARK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val totalSecs = elapsedMs / 1000L
        val timeText = String.format(Locale.US, "%d:%02d", totalSecs / 60, totalSecs % 60)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFD92D3A.toInt())
            .setContentTitle(if (paused) "Paused" else "Recording")
            .setContentText("$timeText · $title")
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openIntent)
            .addAction(0, if (paused) "Resume" else "Pause", pauseOrResume)
            .addAction(0, "Stop", stopIntent)
            .addAction(0, "Bookmark", bookmarkIntent)
            .build()
    }

    private fun updateNotification(title: String, elapsedMs: Long, paused: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(title, elapsedMs, paused))
    }

    override fun onDestroy() {
        recorder?.stop()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "shuno_recording"
        private const val NOTIF_ID = 1001
        private const val WARN_STORAGE_BYTES = 500L * 1024L * 1024L
        private const val MIN_STOP_STORAGE_BYTES = 100L * 1024L * 1024L

        const val ACTION_START = "app.shuno.voice.record.START"
        const val ACTION_PAUSE = "app.shuno.voice.record.PAUSE"
        const val ACTION_RESUME = "app.shuno.voice.record.RESUME"
        const val ACTION_BOOKMARK = "app.shuno.voice.record.BOOKMARK"
        const val ACTION_STOP = "app.shuno.voice.record.STOP"
        const val ACTION_RECOVER = "app.shuno.voice.record.RECOVER"

        const val EXTRA_TITLE = "title"
        const val EXTRA_LANG_MODE = "lang_mode"
        const val EXTRA_LIVE_TEXT = "live_text"
        const val EXTRA_TRANSCRIPT_ID = "transcript_id"

        private val _state = MutableStateFlow(RecordingState())
        val state: StateFlow<RecordingState> = _state.asStateFlow()

        fun start(context: Context, title: String, langMode: String, liveText: Boolean) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_LANG_MODE, langMode)
                putExtra(EXTRA_LIVE_TEXT, liveText)
            }
            context.startForegroundService(intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, RecordingService::class.java).setAction(action)
            context.startService(intent)
        }

        fun recover(context: Context, transcriptId: Long) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_RECOVER
                putExtra(EXTRA_TRANSCRIPT_ID, transcriptId)
            }
            context.startService(intent)
        }
    }
}
