package com.sui.recorder.service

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
import com.sui.recorder.MainActivity
import com.sui.recorder.R
import com.sui.recorder.SuiApplication
import com.sui.recorder.core.device.InputRouting
import com.sui.recorder.core.library.toTags
import com.sui.recorder.core.model.InputSource
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.nativebridge.CapturePreset
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.core.nativebridge.RecordingRequest
import com.sui.recorder.core.session.RecordingController
import com.sui.recorder.core.session.RecordingState
import com.sui.recorder.core.session.RecordingStorage
import com.sui.recorder.di.AppContainer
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
 * Keeps a capture session alive while Sui is in the background.
 *
 * The service owns the native session lifecycle: it resolves the destination,
 * opens the recording, keeps the process awake, mirrors state into
 * [RecordingController] and tears everything down on stop. It is deliberately
 * not bound — the UI only sends actions and observes the shared state, so an
 * activity recreation cannot interrupt a take.
 */
class RecordingForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val container: AppContainer
        get() = (application as SuiApplication).container

    private val controller: RecordingController
        get() = container.recordingController

    private var startJob: Job? = null
    private var tickerJob: Job? = null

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
        // Last-resort teardown: if the service is killed while a file is open, at
        // least finalise the container rather than leaking a truncated stream.
        if (filePath != null) {
            NativeEngine.stopRecording()
            filePath = null
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Session lifecycle
    // ---------------------------------------------------------------------

    private fun beginSession() {
        if (startJob?.isActive == true || filePath != null) return

        // The platform requires the notification to exist almost immediately
        // after startForegroundService, so post a "preparing" one synchronously
        // and refine it once the streams are live.
        startForegroundCompat(getString(R.string.recording_state_starting))
        controller.publish(RecordingState.Starting)

        startJob = scope.launch {
            // Track the destination so a failed or cancelled start can remove
            // the file that the native side may already have created.
            var destination: java.io.File? = null
            // Opening the file and the Oboe streams blocks, so it must stay off
            // the main thread. If a stop cancels this coroutine while the engine
            // is opening, the engine still has to be closed.
            val prepared = try {
                withContext(Dispatchers.IO) {
                    val settings = container.settingsRepository.settings.first()
                    val file = RecordingStorage.newRecording(this@RecordingForegroundService, settings)
                    destination = file
                    val format = settings.encoding.format
                    val bitrateKbps = settings.encoding.bitrateKbps

                    // Elevated mode is the only way to ask for a truly unprocessed input
                    // path; Base Mode keeps the speech-recognition preset.
                    val preset = if (container.modeManager.state.value.isElevated) {
                        CapturePreset.Unprocessed
                    } else {
                        CapturePreset.VoiceRecognition
                    }

                    // The endpoint is applied before the stream opens, so capture starts
                    // on the selected device instead of being moved afterwards.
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
                // The stop arrived while the engine was opening; close it now
                // and remove the file the native side may have created.
                withContext(NonCancellable) { NativeEngine.stopRecording() }
                destination?.delete()
                throw cancelled
            }

            if (prepared == null) {
                destination?.delete()
                controller.publish(RecordingState.Failed(getString(R.string.recording_error_start)))
                stopForegroundCompat()
                stopSelf()
                return@launch
            }

            // The user may have hit stop while the streams were opening; the
            // start call is blocking, so the answer only arrives here.
            if (!isActive) {
                NativeEngine.stopRecording()
                destination?.delete()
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
            // Tags describe the graph the take was captured with. They are held
            // on the shared controller until the save, because the row only
            // exists once the container is finalised.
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

    /**
     * Drops a marker at the current position.
     *
     * Bookmarks are stored per file rather than in the session state: the player
     * reads the same store, so a marker taken while recording is immediately
     * jumpable once the take is saved.
     */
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

    /**
     * Moves a running take to the endpoint the settings now name.
     *
     * The native side reopens the input stream; a failed reopen stops capture,
     * so the take is finalised and reported rather than saved with silence.
     */
    private fun applyInputRouting(sourceName: String?) {
        if (filePath == null) return
        scope.launch {
            val source = InputSource.entries.firstOrNull { it.name == sourceName }
                ?: container.settingsRepository.settings.first().input
            val resolved = InputRouting.resolve(this@RecordingForegroundService, source)
            if (resolved == inputDeviceId) return@launch
            inputDeviceId = resolved
            if (!NativeEngine.setInputDeviceId(resolved)) {
                endSession()
                controller.publish(RecordingState.Failed(getString(R.string.recording_error_route)))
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

    private fun endSession() {
        val path = filePath
        if (path == null) {
            // Still opening: abandon the start instead of letting it publish a
            // session nobody is listening to.
            startJob?.cancel()
            controller.publish(RecordingState.Idle)
            stopForegroundCompat()
            stopSelf()
            return
        }

        controller.publish(RecordingState.Stopping)
        tickerJob?.cancel()
        tickerJob = null
        releaseWakeLock()

        val duration = elapsedMillis()
        NativeEngine.stopRecording()

        // The envelope the DSP thread built is already complete and the file is
        // closed, so the index entry, its peaks and its duration are written in
        // one go here. Copy the array now: the next take would overwrite it.
        val peaks = NativeEngine.recordingPeaks().toList()
        container.recordingRepository.save(path, duration, controller.sessionTags(), peaks)
        controller.setSessionTags(emptyList())

        filePath = null
        paused = false
        startedAtMillis = 0L
        pausedTotalMillis = 0L
        inputDeviceId = 0

        controller.publish(RecordingState.Saved(path, duration, format))
        stopForegroundCompat()
        stopSelf()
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

    /** Elapsed wall time minus paused spans; the container's timeline, not the clock. */
    private fun elapsedMillis(): Long {
        if (startedAtMillis == 0L) return 0L
        val now = if (paused) pausedAtMillis else SystemClock.elapsedRealtime()
        return (now - startedAtMillis - pausedTotalMillis).coerceAtLeast(0L)
    }

    // ---------------------------------------------------------------------
    // Foreground notification
    // ---------------------------------------------------------------------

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

    // ---------------------------------------------------------------------
    // Wake lock
    // ---------------------------------------------------------------------

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // Held for exactly as long as the session is live; released in
            // endSession/onDestroy. A timeout here would silently stop the CPU
            // keeping up with the writer thread.
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        wakeLock = null
    }

    companion object {
        const val ACTION_START = "com.sui.recorder.action.START"
        const val ACTION_PAUSE = "com.sui.recorder.action.PAUSE"
        const val ACTION_RESUME = "com.sui.recorder.action.RESUME"
        const val ACTION_BOOKMARK = "com.sui.recorder.action.BOOKMARK"
        const val ACTION_APPLY_INPUT = "com.sui.recorder.action.APPLY_INPUT"
        const val EXTRA_INPUT = "com.sui.recorder.extra.INPUT"
        const val ACTION_STOP = "com.sui.recorder.action.STOP"

        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TAG = "Sui:recording"

        fun intent(context: Context, action: String): Intent =
            Intent(context, RecordingForegroundService::class.java).setAction(action)
    }
}
