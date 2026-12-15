package com.sui.recorder.core.session

import com.sui.recorder.core.model.OutputFormat

/**
 * Public state of the recording session, mirrored by both the foreground
 * service and the recorder screen.
 *
 * It lives in the process-wide `RecordingController` rather than in the service
 * binder: the UI and the service are always in the same process, and a
 * StateFlow survives activity recreation without a bind/unbind dance.
 */
sealed interface RecordingState {

    /** No session, nothing captured yet. */
    data object Idle : RecordingState

    /** The service is opening the file and the audio streams. */
    data object Starting : RecordingState

    /** Capture is running. [elapsedMillis] already excludes paused time. */
    data class Active(
        val filePath: String,
        val format: OutputFormat,
        val bitrateKbps: Int,
        val startedAtMillis: Long,
        val elapsedMillis: Long,
        val paused: Boolean,
        val bookmarks: Int = 0,
    ) : RecordingState

    /** The file is being finalised; the capture streams are already stopped. */
    data object Stopping : RecordingState

    /** A finished take, kept until the UI acknowledges it. */
    data class Saved(
        val filePath: String,
        val durationMillis: Long,
        val format: OutputFormat,
    ) : RecordingState

    /** The session could not start or died; [message] is already user-facing. */
    data class Failed(val message: String) : RecordingState

    val isRecording: Boolean
        get() = this is Active

    val isBusy: Boolean
        get() = this is Starting || this is Stopping
}
