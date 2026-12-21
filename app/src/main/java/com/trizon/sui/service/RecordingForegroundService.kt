package com.trizon.sui.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.trizon.sui.MainActivity
import com.trizon.sui.R
import com.trizon.sui.SuiApplication
import com.trizon.sui.core.device.InputRouting
import com.trizon.sui.core.library.toTags
import com.trizon.sui.core.model.InputSource
import com.trizon.sui.core.model.OpusApplication
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.nativebridge.CapturePreset
import com.trizon.sui.core.nativebridge.NativeEngine
import com.trizon.sui.core.nativebridge.RecordingRequest
import com.trizon.sui.core.session.RecordingController
import com.trizon.sui.core.session.RecordingState
import com.trizon.sui.core.session.RecordingStorage
import com.trizon.sui.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Runs capture in the background. The service owns the native session and
 * publishes state through [RecordingController].
 */
class RecordingForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val container: AppContainer
        get() = (application as SuiApplication).container

    private val controller: RecordingController
        get() = container.recordingController

    private var startJob: Job? = null
    private var tickerJob: Job? = null
    private var finalizing: Boolean = false

    private var filePath: String? = null
    private var format: OutputFormat = OutputFormat.Opus
    private var bitrateKbps: Int = 32
    private var startedAtMillis: Long = 0L
    private var pausedAtMillis: Long = 0L
    private var pausedTotalMillis: Long = 0L
    private var paused: Boolean = false
    private var bookmarkCount: Int = 0
    private var inputDeviceId: Int = 0

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> beginSession()
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            ACTION_BOOKMARK -> addBookmark()
            ACTION_APPLY_INPUT -> applyInputRouting(intent?.getStringExtra(EXTRA_INPUT))
            ACTION_STOP -> endSession()
            else -> if (filePath == null) stopSelf()
        }
        // A capture cannot be resumed by the system: the audio streams and the
        // half-written file are gone. Restarting would silently produce a file
        // with a hole in it.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        startJob?.cancel()
        releaseWakeLock()
        if (finalizing) {
            // Let the stop coroutine publish its result before the scope dies.
            super.onDestroy()
            return
        }
        val path = filePath
        if (path != null) {
            filePath = null
            val duration = elapsedMillis()
            val savedFormat = format
            val tags = controller.sessionTags()
            paused = false
            pausedAtMillis = 0L
            pausedTotalMillis = 0L
            startedAtMillis = 0L
            inputDeviceId = 0
            // Last-resort teardown: finalise and index the take before the
            // service goes away, so the library and UI do not keep a stale row.
            val ok = runCatching {
                NativeEngine.stopRecording()
                val peaks = NativeEngine.recordingPeaks().toList()
                container.recordingRepository.setActiveRecording(null)
                val file = java.io.File(path)
                if (file.exists()) {
                    container.recordingRepository.save(path, duration, tags, peaks)
                    controller.setSessionTags(emptyList())
                    controller.publish(RecordingState.Saved(path, duration, savedFormat))
                } else {
                    controller.setSessionTags(emptyList())
                    controller.publish(RecordingState.Failed(getString(R.string.recording_error_save)))
                }
            }.isSuccess
            if (!ok) {
                container.recordingRepository.setActiveRecording(null)
                controller.setSessionTags(emptyList())
                controller.publish(RecordingState.Failed(getString(R.string.recording_error_save)))
            }
        } else if (controller.state.value is RecordingState.Starting) {
            container.recordingRepository.setActiveRecording(null)
            controller.publish(RecordingState.Idle)
        }
        scope.cancel()
        super.onDestroy()
    }

    // Session lifecycle

    private fun beginSession() {
        if (startJob?.isActive == true || filePath != null) return

        startForegroundCompat(getString(R.string.recording_state_starting))
        controller.publish(RecordingState.Starting)

        startJob = scope.launch {
            var destination: java.io.File? = null
            val prepared = try {
                withContext(Dispatchers.IO) {
                    val settings = container.settingsRepository.settings.first()
                    val file = RecordingStorage.newRecording(this@RecordingForegroundService, settings)
                    destination = file
                    container.recordingRepository.setActiveRecording(file.absolutePath)
                    val format = settings.encoding.format
                    val bitrateKbps = settings.encoding.bitrateKbps

                    // Unprocessed input is very quiet on many devices. Keep the
                    // 0.1.0 preset that gave normal microphone gain.
                    val preset = CapturePreset.VoiceRecognition

                    // Apply the endpoint before opening the stream.
                    val deviceId = InputRouting.resolve(this@RecordingForegroundService, settings.input)
                    NativeEngine.setInputDeviceId(deviceId)

                    val request = RecordingRequest(
                        path = file.absolutePath,
                        format = format,
                        bitrateKbps = bitrateKbps,
                        voipOpus = settings.encoding.application == OpusApplication.Voip,
                        preset = preset,
                        monitor = false,
                    )

                    if (NativeEngine.startRecording(request, settings.dsp)) {
                        PreparedStart(
                            destination = file.absolutePath,
                            format = format,
                            bitrateKbps = bitrateKbps,
                            inputDeviceId = deviceId,
                            tags = settings.dsp.toTags().map { it.token },
                        )
                    } else {
                        null
                    }
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    NativeEngine.stopRecording()
                    destination?.delete()
                }
                container.recordingRepository.setActiveRecording(null)
                throw cancelled
            }

            if (prepared == null) {
                withContext(NonCancellable + Dispatchers.IO) { destination?.delete() }
                container.recordingRepository.setActiveRecording(null)
                controller.publish(RecordingState.Failed(getString(R.string.recording_error_start)))
                stopForegroundCompat()
                stopSelf()
                return@launch
            }

            if (!isActive) {
                withContext(NonCancellable + Dispatchers.IO) {
                    NativeEngine.stopRecording()
                    destination?.delete()
                }
                container.recordingRepository.setActiveRecording(null)
                return@launch
            }

            format = prepared.format
            bitrateKbps = prepared.bitrateKbps
            inputDeviceId = prepared.inputDeviceId
            filePath = prepared.destination
            startedAtMillis = SystemClock.elapsedRealtime()
            pausedTotalMillis = 0L
            pausedAtMillis = 0L
            paused = false

            bookmarkCount = 0
            controller.setSessionTags(prepared.tags)

            acquireWakeLock()
            publishActive()
            startTicker()
        }
    }

    private data class PreparedStart(
        val destination: String,
        val format: OutputFormat,
        val bitrateKbps: Int,
        val inputDeviceId: Int,
        val tags: List<String>,
    )

    /// Adds a bookmark at the current position.
    private fun addBookmark() {
        val path = filePath ?: return
        val position = elapsedMillis()
        scope.launch {
            if (container.recordingRepository.addBookmark(path, position)) {
                bookmarkCount += 1
                publishActive()
                updateNotification()
            }
        }
    }

    /// Switches a running take to the selected input device.
    private fun applyInputRouting(sourceName: String?) {
        val path = filePath ?: return
        scope.launch {
            val source = InputSource.entries.firstOrNull { it.name == sourceName }
                ?: container.settingsRepository.settings.first().input
            if (filePath != path) return@launch
            val resolved = InputRouting.resolve(this@RecordingForegroundService, source)
            if (filePath != path || resolved == inputDeviceId) return@launch
            val applied = withContext(Dispatchers.IO) { NativeEngine.setInputDeviceId(resolved) }
            if (filePath != path) return@launch
            if (!applied) {
                // Stop and clean up the partial take; endSession publishes Failed.
                endSession(failureMessage = getString(R.string.recording_error_route))
            } else {
                inputDeviceId = resolved
            }
        }
    }

    private fun setPaused(pause: Boolean) {
        val path = filePath ?: return
        if (pause == paused) return

        val changed = if (pause) NativeEngine.pauseRecording() else NativeEngine.resumeRecording()
        if (!changed) return

        if (pause) {
            pausedAtMillis = SystemClock.elapsedRealtime()
            releaseWakeLock()
        } else {
            pausedTotalMillis += SystemClock.elapsedRealtime() - pausedAtMillis
            acquireWakeLock()
        }
        paused = pause
        controller.publish(
            RecordingState.Active(
                filePath = path,
                format = format,
                bitrateKbps = bitrateKbps,
                startedAtMillis = startedAtMillis,
                elapsedMillis = elapsedMillis(),
                paused = paused,
                bookmarks = bookmarkCount,
            ),
        )
        updateNotification()
    }

    private fun endSession(failureMessage: String? = null) {
        if (finalizing) return
        val path = filePath
        if (path == null) {
            if (failureMessage == null) {
                startJob?.cancel()
                controller.publish(RecordingState.Idle)
            }
            stopForegroundCompat()
            stopSelf()
            return
        }

        finalizing = true
        filePath = null
        controller.publish(RecordingState.Stopping)
        tickerJob?.cancel()
        tickerJob = null
        releaseWakeLock()

        val duration = elapsedMillis()
        val savedFormat = format
        val tags = controller.sessionTags()
        paused = false
        pausedAtMillis = 0L
        pausedTotalMillis = 0L
        startedAtMillis = 0L
        inputDeviceId = 0

        scope.launch {
            val failure = runCatching {
                withContext(Dispatchers.IO) {
                    NativeEngine.stopRecording()
                    val peaks = NativeEngine.recordingPeaks().toList()
                    container.recordingRepository.setActiveRecording(null)
                    if (failureMessage == null) {
                        container.recordingRepository.save(path, duration, tags, peaks)
                    } else {
                        java.io.File(path).delete()
                    }
                }
            }.exceptionOrNull()
            controller.setSessionTags(emptyList())
            controller.publish(
                when {
                    failureMessage != null -> RecordingState.Failed(failureMessage)
                    failure != null -> RecordingState.Failed(
                        failure.message ?: getString(R.string.recording_error_save),
                    )
                    else -> RecordingState.Saved(path, duration, savedFormat)
                },
            )
            finalizing = false
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (true) {
                delay(1_000L)
                if (filePath == null) break
                publishActive()
                updateNotification()
            }
        }
    }

    private fun publishActive() {
        val path = filePath ?: return
        controller.publish(
            RecordingState.Active(
                filePath = path,
                format = format,
                bitrateKbps = bitrateKbps,
                startedAtMillis = startedAtMillis,
                elapsedMillis = elapsedMillis(),
                paused = paused,
                bookmarks = bookmarkCount,
            ),
        )
    }

    private fun elapsedMillis(): Long {
        if (startedAtMillis == 0L) return 0L
        val now = if (paused) pausedAtMillis else SystemClock.elapsedRealtime()
        return (now - startedAtMillis - pausedTotalMillis).coerceAtLeast(0L)
    }

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun buildNotification(text: String): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        val primaryAction = if (paused) R.string.recording_resume else R.string.recording_pause
        val primaryActionName = if (paused) ACTION_RESUME else ACTION_PAUSE
        builder.addAction(
            0,
            getString(primaryAction),
            servicePendingIntent(primaryActionName, 1),
        )
        builder.addAction(
            0,
            getString(R.string.recording_bookmark),
            servicePendingIntent(ACTION_BOOKMARK, 3),
        )
        builder.addAction(
            0,
            getString(R.string.recording_stop),
            servicePendingIntent(ACTION_STOP, 2),
        )
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, RecordingForegroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun updateNotification() {
        val elapsed = formatDuration(elapsedMillis())
        val text = if (bookmarkCount > 0) {
            getString(R.string.recording_state_with_bookmarks, elapsed, bookmarkCount)
        } else {
            getString(
                if (paused) R.string.recording_state_paused else R.string.recording_state_active,
                elapsed,
            )
        }
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.recording_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.recording_channel_description)
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun formatDuration(millis: Long): String {
        val totalSeconds = millis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.trizon.sui.action.START"
        const val ACTION_PAUSE = "com.trizon.sui.action.PAUSE"
        const val ACTION_RESUME = "com.trizon.sui.action.RESUME"
        const val ACTION_BOOKMARK = "com.trizon.sui.action.BOOKMARK"
        const val ACTION_APPLY_INPUT = "com.trizon.sui.action.APPLY_INPUT"
        const val EXTRA_INPUT = "com.trizon.sui.extra.INPUT"
        const val ACTION_STOP = "com.trizon.sui.action.STOP"

        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TAG = "Sui:recording"

        fun intent(context: Context, action: String): Intent =
            Intent(context, RecordingForegroundService::class.java).setAction(action)
    }
}
