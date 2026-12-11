package com.sui.recorder.core.library

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.sui.recorder.core.model.OutputFormat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hands a recording to the rest of the system.
 *
 * Sharing goes through [FileProvider] because the recordings live in the app's
 * own external files directory: `file://` URIs have thrown
 * `FileUriExposedException` since Android 7, and the system music picker only
 * accepts content URIs.
 *
 * Exporting uses the Storage Access Framework (`ACTION_CREATE_DOCUMENT`) rather
 * than writing into `MediaStore.Downloads` directly: SAF works identically on
 * API 26 through 36, needs no permission, and lets the user choose the
 * destination instead of inheriting a hardcoded folder.
 */
class RecordingExporter(private val context: Context) {

    /** MIME type the chooser should advertise for [entry]. */
    fun mimeType(entry: RecordingEntry): String = when (entry.format) {
        OutputFormat.Wav16, OutputFormat.Wav24 -> "audio/wav"
        OutputFormat.Opus, null -> "audio/ogg"
    }

    /** Chooser intent that shares [entry] as a readable attachment. */
    fun shareIntent(entry: RecordingEntry): Intent {
        val uri = contentUri(entry)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType(entry)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, entry.name)
            clipData = ClipData.newRawUri(entry.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, entry.name)
    }

    fun contentUri(entry: RecordingEntry): Uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.files",
        File(entry.path),
    )

    /**
     * Copies the recording into the document the user picked.
     *
     * The source stream is opened per call rather than kept around: an export is
     * a one-shot operation and a recording can be large.
     */
    suspend fun copyTo(entry: RecordingEntry, target: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val source = File(entry.path)
            require(source.isFile) { "The recording is gone." }
            val output = context.contentResolver.openOutputStream(target)
                ?: error("Could not open the destination.")
            output.use { sink ->
                source.inputStream().use { input -> input.copyTo(sink) }
            }
            // `copyTo` returns the byte count; the caller only cares that the
            // copy completed, so the block's value is deliberately discarded.
            Unit
        }
    }
}
