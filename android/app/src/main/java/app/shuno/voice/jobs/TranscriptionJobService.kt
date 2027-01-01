package app.shuno.voice.jobs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.shuno.voice.MainActivity
import app.shuno.voice.R
import app.shuno.voice.ShunoApp
import app.shuno.voice.audio.AacEncoder
import app.shuno.voice.audio.MediaDecoder
import app.shuno.voice.data.TranscriptEntity
import app.shuno.voice.ffi.LanguageMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

data class ImportJobItem(
    val uri: Uri,
    val title: String,
    val languageMode: String,
    val transcriptId: Long = 0L,
)

data class ImportJobState(
    val isRunning: Boolean = false,
    val transcriptId: Long? = null,
    val title: String = "",
    val stage: String = "", // preparing | listening | done | error
    val progress: Float = 0f,
    val durationMs: Long = 0L,
    val queueCount: Int = 0,
    val error: String? = null,
)

/**
 * Background service for imported & shared audio/video transcription (Sections 10 & 12.4).
 * Uses FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING on Android 15+ and DATA_SYNC below.
 */
class TranscriptionJobService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<ImportJobItem>()
    private val processing = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelled.set(true)
                queue.clear()
                return START_NOT_STICKY
            }
            ACTION_ENQUEUE -> {
                val uriStr = intent.getStringExtra(EXTRA_URI) ?: return START_NOT_STICKY
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Imported audio"
                val langMode = intent.getStringExtra(EXTRA_LANG_MODE) ?: "bn"
                queue.add(ImportJobItem(Uri.parse(uriStr), title, langMode))
                startForegroundCompat(buildProgressNotification(title, 0))
                if (processing.compareAndSet(false, true)) {
                    scope.launch { processQueue() }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun processQueue() {
        val app = application as ShunoApp
        try {
            while (true) {
                val item = queue.poll() ?: break
                cancelled.set(false)
                var transcriptId = item.transcriptId
                val audioDir = File(filesDir, "audio").apply { mkdirs() }
                val workDir = File(cacheDir, "work").apply { mkdirs() }
                val wav16k = File(workDir, "import_${System.currentTimeMillis()}.wav")

                try {
                    if (transcriptId <= 0L) {
                        transcriptId = app.database.shunoDao().insertTranscript(
                            TranscriptEntity(
                                title = item.title,
                                type = "IMPORT",
                                status = "PROCESSING",
                                createdAt = System.currentTimeMillis(),
                                durationMs = 0L,
                                languageMode = item.languageMode,
                                audioPath = null,
                                progress = 0f,
                                isDraft = true,
                            )
                        )
                    }

                    _state.value = ImportJobState(
                        isRunning = true,
                        transcriptId = transcriptId,
                        title = item.title,
                        stage = "preparing",
                        progress = 0.05f,
                        queueCount = queue.size,
                    )
                    updateNotification(item.title, 5)

                    val decoded = MediaDecoder.decodeTo16kMonoWav(
                        context = this,
                        sourceUri = item.uri,
                        outputWav16k = wav16k,
                        onProgress = { p ->
                            val pct = 0.05f + p * 0.25f
                            _state.value = _state.value.copy(progress = pct)
                        },
                    )
                    if (cancelled.get()) {
                        app.repository.deleteTranscript(transcriptId)
                        continue
                    }

                    val durationMs = decoded.durationMs
                    _state.value = _state.value.copy(
                        stage = "listening",
                        durationMs = durationMs,
                        progress = 0.30f,
                    )
                    updateNotification(item.title, 30)

                    val mode = resolveMode(app, item.languageMode)
                    val phrases = app.database.shunoDao().getMyWordStrings()
                    val res = app.engineHost.transcribeWav(
                        wavPath = wav16k.absolutePath,
                        audioDurationSecs = durationMs / 1000.0,
                        mode = mode,
                        phrases = phrases,
                        onProgress = { p ->
                            val overall = 0.30f + p * 0.65f
                            _state.value = _state.value.copy(progress = overall)
                            updateNotification(item.title, (overall * 100).toInt())
                            scope.launch { app.repository.updateProgress(transcriptId, overall, durationMs) }
                        },
                    )

                    if (cancelled.get()) {
                        app.repository.deleteTranscript(transcriptId)
                        continue
                    }

                    // Save playable AAC copy in filesDir/audio/ (Section 8)
                    val m4a = File(audioDir, "imp_${transcriptId}.m4a")
                    val savedPath = if (AacEncoder.convertWavToM4a(wav16k, m4a, durationMs)) {
                        m4a.absolutePath
                    } else {
                        val wavCopy = File(audioDir, "imp_${transcriptId}.wav")
                        wav16k.copyTo(wavCopy, overwrite = true)
                        wavCopy.absolutePath
                    }
                    app.repository.updateAudioPath(transcriptId, savedPath)
                    app.repository.saveFinalWords(transcriptId, res.words, durationMs)

                    _state.value = ImportJobState(
                        isRunning = false,
                        transcriptId = transcriptId,
                        title = item.title,
                        stage = "done",
                        progress = 1f,
                        durationMs = durationMs,
                    )
                    showDoneNotification(item.title, transcriptId)
                } catch (t: Throwable) {
                    app.testInfoStore.recordLastError("import", t)
                    if (transcriptId > 0L) {
                        app.repository.markFailed(transcriptId, t.message ?: t.javaClass.simpleName, 0L)
                    }
                    _state.value = ImportJobState(
                        isRunning = false,
                        transcriptId = transcriptId,
                        title = item.title,
                        stage = "error",
                        error = t.message ?: "Import failed",
                    )
                } finally {
                    wav16k.delete()
                }
            }
        } finally {
            processing.set(false)
            withContext(Dispatchers.Main) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun resolveMode(app: ShunoApp, mode: String): LanguageMode {
        val paths = app.modelStore.builtInModelPaths()
        return when (mode) {
            "smart" -> LanguageMode.Smart
            "bn" -> LanguageMode.Fixed("bn", paths.bn ?: "")
            "en" -> LanguageMode.Fixed("en", paths.en ?: "")
            else -> {
                val extra = app.languageCatalog.findInstalledModelFile(mode)
                if (extra != null) LanguageMode.Fixed(mode, extra.absolutePath)
                else LanguageMode.Fixed("bn", paths.bn ?: "")
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 35) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        } else {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "File transcription", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildProgressNotification(title: String, pct: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 20, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this, 21, Intent(this, TranscriptionJobService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0B6B52.toInt())
            .setContentTitle("লেখা হচ্ছে, $pct%")
            .setContentText(title)
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "বাতিল করো", cancelIntent)
            .build()
    }

    private fun updateNotification(title: String, pct: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildProgressNotification(title, pct))
    }

    private fun showDoneNotification(title: String, transcriptId: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this,
            22,
            Intent(this, MainActivity::class.java).putExtra("open_transcript_id", transcriptId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0B6B52.toInt())
            .setContentTitle("লেখা তৈরি")
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(DONE_NOTIF_ID, notif)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "shuno_jobs"
        private const val NOTIF_ID = 1004
        private const val DONE_NOTIF_ID = 1005

        const val ACTION_ENQUEUE = "app.shuno.voice.jobs.ENQUEUE"
        const val ACTION_CANCEL = "app.shuno.voice.jobs.CANCEL"
        const val EXTRA_URI = "uri"
        const val EXTRA_TITLE = "title"
        const val EXTRA_LANG_MODE = "lang_mode"

        private val _state = MutableStateFlow(ImportJobState())
        val state: StateFlow<ImportJobState> = _state.asStateFlow()

        fun enqueue(context: Context, uri: Uri, title: String, langMode: String) {
            val intent = Intent(context, TranscriptionJobService::class.java).apply {
                action = ACTION_ENQUEUE
                putExtra(EXTRA_URI, uri.toString())
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_LANG_MODE, langMode)
            }
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, TranscriptionJobService::class.java).setAction(ACTION_CANCEL))
        }
    }
}
