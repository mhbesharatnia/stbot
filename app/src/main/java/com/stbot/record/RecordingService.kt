package com.stbot.record

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.stbot.MainActivity
import com.stbot.R
import com.stbot.StBotApp
import com.stbot.media.MediaLibrary
import com.stbot.media.RecordSource
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

sealed interface RecState {
    data object Idle : RecState
    data class Recording(
        val mode: RecordMode,
        val paused: Boolean,
        val elapsedMs: Long,
        val amplitude: Float,
        val file: File?,
    ) : RecState

    data class Error(val message: String) : RecState
}

class RecordingService : android.app.Service() {

    private var engine: RecordingEngine? = null
    private var notifThread: Thread? = null
    private val serviceScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                engine?.pause()
                _state.value = (_state.value as? RecState.Recording)?.copy(paused = true)
                    ?: _state.value
            }
            ACTION_RESUME -> {
                engine?.resume()
                _state.value = (_state.value as? RecState.Recording)?.copy(paused = false)
                    ?: _state.value
            }
            ACTION_STOP -> {
                engine?.stop()
            }
            else -> startRecording(intent)
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent?) {
        val mode = try {
            RecordMode.valueOf(intent?.getStringExtra(EXTRA_MODE) ?: RecordMode.MIC.name)
        } catch (_: Exception) {
            RecordMode.MIC
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val projectionData: Intent? = if (Build.VERSION.SDK_INT >= 29)
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA) else null

        startInForeground(mode)

        if (mode != RecordMode.MIC && (projectionData == null || resultCode == 0)) {
            Log.e(TAG, "device recording: projection result missing")
            _state.value = RecState.Error("مجوز ضبط صدای دستگاه دریافت نشد")
            stopSelf()
            return
        }

        val mediaLibrary = MediaLibrary(this)
        val outFile = mediaLibrary.newFile(
            mediaLibrary.recordingsDir, "", "m4a",
            when (mode) {
                RecordMode.MIC -> RecordSource.MIC
                RecordMode.DEVICE -> RecordSource.DEVICE
                RecordMode.BOTH -> RecordSource.BOTH
            },
            com.stbot.media.MediaKind.AUDIO
        )

        // Live transcription: stream the recorded audio through tinyasr's
        // session API and auto-save the transcript when recording ends.
        val prefs = com.stbot.util.Prefs(this)
        val liveLang = com.stbot.stt.SttLanguage.byCode(prefs.defaultSttLang)
        val transcriber = com.stbot.stt.LiveTranscriber(
            com.stbot.stt.ModelManager(this),
            liveLang,
            onFinalResult = { result ->
                try {
                    val mm = MediaLibrary(applicationContext)
                    mm.setTranscript(mm.loadItem(outFile), result.lang, result.text, result.words)
                    Log.i(TAG, "live transcript saved (${result.text.length} chars)")
                } catch (t: Throwable) {
                    Log.w(TAG, "saving live transcript failed", t)
                }
            }
        )
        transcriber.start()
        serviceScope.launch {
            transcriber.liveText.collect { _liveText.value = it }
        }
        serviceScope.launch {
            transcriber.status.collect { _liveStatus.value = it }
        }

        var projection: android.media.projection.MediaProjection? = null
        if (mode != RecordMode.MIC) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = try {
                val p = mpm.getMediaProjection(resultCode, projectionData!!)
                // Android 14+: a callback must be registered BEFORE capture
                // starts (createVirtualDisplay), to release resources when the
                // projection is revoked.
                p.registerCallback(
                    object : android.media.projection.MediaProjection.Callback() {
                        override fun onStop() {
                            Log.i(TAG, "media projection revoked by system; stopping recording")
                            engine?.stop()
                        }
                    },
                    android.os.Handler(android.os.Looper.getMainLooper())
                )
                // Keep the projection alive with a minimal virtual display; some
                // devices invalidate the token without one.
                p.createVirtualDisplay(
                    "stbot-audio", 1, 1, 1,
                    android.view.Display.FLAG_PRIVATE or android.view.Display.FLAG_PRESENTATION,
                    null, null, null
                )
                // Android 14 quirk (seen on MIUI): the MEDIA_PROJECTION type
                // passed to the first startForeground() is dropped while the
                // projection token is not yet started, and the system then
                // kills the projection ("FGS has no types"). Re-assert the
                // typed foreground state now that the token is live.
                if (Build.VERSION.SDK_INT >= 30) {
                    val types = when (mode) {
                        RecordMode.DEVICE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        RecordMode.BOTH -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        RecordMode.MIC -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    }
                    startForeground(NOTIF_ID, buildNotification(mode, paused = false, elapsedMs = 0), types)
                }
                p
            } catch (t: Throwable) {
                Log.e(TAG, "device recording: projection failed", t)
                _state.value = RecState.Error("اجازه ضبط صدای دستگاه نامعتبر شد: ${t.message}")
                stopSelf()
                return
            }
        }

        _state.value = RecState.Recording(mode, false, 0, 0f, outFile)

        val eng = RecordingEngine(
            outputFile = outFile,
            mode = mode,
            projection = projection,
            onAmplitude = { amp ->
                val cur = _state.value as? RecState.Recording ?: return@RecordingEngine
                _state.value = cur.copy(amplitude = amp)
            },
            onPcm16k = { pcm, n, rate, ch -> transcriber.feed(pcm, n, rate, ch) },
            onFinished = { result ->
                stopNotifLoop()
                transcriber.finish() // worker saves the transcript when done
                result
                    .onSuccess { file ->
                        val mm = MediaLibrary(this)
                        mm.updateDuration(mm.loadItem(file), engine?.recordedMs ?: 0L)
                        mm.refresh()
                    }
                    .onFailure { t ->
                        Log.e(TAG, "recording failed", t)
                        _state.value = RecState.Error(t.message ?: "خطای ضبط")
                        // A failed startup leaves an empty file behind; clean it up.
                        try {
                            if (outFile.exists() && outFile.length() == 0L) {
                                outFile.delete()
                                File(outFile.path + ".json").delete()
                                MediaLibrary(this).refresh()
                            }
                        } catch (_: Exception) {
                        }
                    }
                engine = null
                if (_state.value is RecState.Recording) _state.value = RecState.Idle
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        )
        engine = eng
        eng.start()
        startNotifLoop()
    }

    private fun startInForeground(mode: RecordMode) {
        val notification = buildNotification(mode, paused = false, elapsedMs = 0)
        if (Build.VERSION.SDK_INT >= 29) {
            val types = when (mode) {
                RecordMode.MIC -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                RecordMode.DEVICE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                RecordMode.BOTH -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            startForeground(NOTIF_ID, notification, types)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startNotifLoop() {
        notifThread = Thread {
            // Robustness: any crash here kills the whole process (the app
            // "jumps out"), so the loop swallows everything and exits cleanly.
            while (engine != null && !Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    break
                }
                try {
                    val cur = _state.value as? RecState.Recording ?: continue
                    val elapsed = engine?.recordedMs ?: 0L
                    _state.value = cur.copy(elapsedMs = elapsed)
                    val mode = cur.mode
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(mode, cur.paused, elapsed))
                } catch (t: Throwable) {
                    Log.w(TAG, "notif update failed", t)
                }
            }
        }.apply { start() }
    }

    private fun stopNotifLoop() {
        notifThread?.interrupt()
        notifThread = null
    }

    private fun buildNotification(mode: RecordMode, paused: Boolean, elapsedMs: Long): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun action(a: String, title: String): NotificationCompat.Action {
            val pi = PendingIntent.getService(
                this, a.hashCode(),
                Intent(this, RecordingService::class.java).setAction(a),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Action(0, title, pi)
        }
        val title = when (mode) {
            RecordMode.MIC -> "ضبط میکروفون"
            RecordMode.DEVICE -> "ضبط صدای دستگاه"
            RecordMode.BOTH -> "ضبط میکروفون + صدای دستگاه"
        } + if (paused) " (متوقف)" else ""
        return NotificationCompat.Builder(this, StBotApp.RECORD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(title)
            .setContentText(com.stbot.util.Fmt.duration(elapsedMs))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                if (paused) action(ACTION_RESUME, getString(R.string.notification_action_resume))
                else action(ACTION_PAUSE, getString(R.string.notification_action_pause))
            )
            .addAction(action(ACTION_STOP, getString(R.string.notification_action_stop)))
            .build()
    }

    override fun onDestroy() {
        engine?.stop()
        engine = null
        stopNotifLoop()
        serviceScope.cancel()
        _liveText.value = ""
        if (_state.value is RecState.Recording) _state.value = RecState.Idle
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val ACTION_PAUSE = "com.stbot.PAUSE"
        const val ACTION_RESUME = "com.stbot.RESUME"
        const val ACTION_STOP = "com.stbot.STOP"
        const val NOTIF_ID = 11
        private const val TAG = "RecordingService"

        private val _liveText = MutableStateFlow("")
        val liveText: StateFlow<String> = _liveText.asStateFlow()

        private val _liveStatus = MutableStateFlow("")
        val liveStatus: StateFlow<String> = _liveStatus.asStateFlow()

        private val _state = MutableStateFlow<RecState>(RecState.Idle)
        val state: StateFlow<RecState> = _state.asStateFlow()

        fun start(context: Context, mode: RecordMode, resultCode: Int, projectionData: Intent?) {
            val intent = Intent(context, RecordingService::class.java)
                .putExtra(EXTRA_MODE, mode.name)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
            if (projectionData != null) intent.putExtra(EXTRA_PROJECTION_DATA, projectionData)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, RecordingService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
