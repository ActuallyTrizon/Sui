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

/** Shares through FileProvider and exports through SAF. */
class RecordingExporter(private val context: Context) {

    fun mimeType(entry: RecordingEntry): String = when (entry.format) {
        OutputFormat.Wav16, OutputFormat.Wav24 -> "audio/wav"
        OutputFormat.Opus, null -> "audio/ogg"
    }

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

    /// Copies the recording into the document the user picked.
    suspend fun copyTo(entry: RecordingEntry, target: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val source = File(entry.path)
            require(source.isFile) { "The recording is gone." }
            val output = context.contentResolver.openOutputStream(target)
                ?: error("Could not open the destination.")
            output.use { sink ->
                source.inputStream().use { input -> input.copyTo(sink) }
            }
            Unit
        }
    }
}
