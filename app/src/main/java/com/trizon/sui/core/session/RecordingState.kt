package com.trizon.sui.core.session

import com.trizon.sui.core.model.OutputFormat

/**
 * Recording state shared by the service and UI through `RecordingController`.
 * The process-wide StateFlow survives activity recreation.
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

    /** Start failed or the session died; [message] is user-facing. */
    data class Failed(val message: String) : RecordingState

    val isRecording: Boolean
        get() = this is Active

    val isBusy: Boolean
        get() = this is Starting || this is Stopping
}
