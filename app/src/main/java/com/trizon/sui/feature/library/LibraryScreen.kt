package com.trizon.sui.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.trizon.sui.R
import com.trizon.sui.core.library.DspTag
import com.trizon.sui.core.library.LibrarySort
import com.trizon.sui.core.library.RecordingEntry
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.util.formatByteSize
import com.trizon.sui.core.util.formatDuration
import com.trizon.sui.di.AppContainer
import com.trizon.sui.ui.components.ChoiceChips
import com.trizon.sui.ui.components.Waveform
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Library and player.
 *
 * The list comes from the Room index (see `RecordingRepository`), which is kept
 * in step with the recording folder, so there is no separate "import" step:
 * anything Sui or the user drops there shows up on the next refresh, with its
 * real container metadata and a waveform envelope.
 */
@Composable
fun LibraryScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val viewModel: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(container))
    val libraryState by viewModel.libraryState.collectAsStateWithLifecycle()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    // Re-sync with the folder whenever the Library screen enters composition,
    // so a file copied in while Sui was running shows up on returning here.
    LaunchedEffect(Unit) { viewModel.refresh() }
    val noticeText = notice?.let { messageFor(it) }

    LaunchedEffect(notice, noticeText) {
        if (noticeText != null) {
            snackbar.showSnackbar(noticeText)
            viewModel.dismissNotice()
        }
    }

    Box(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.nav_library),
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text(stringResource(R.string.library_search_hint)) },
            )

            Spacer(Modifier.height(8.dp))
            ChoiceChips(
                options = LibrarySort.entries.map { it to sortLabel(it) },
                selected = sort,
                onSelected = viewModel::setSort,
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                item {
                    Spacer(Modifier.height(8.dp))
                    if (working) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            LinearProgressIndicator(modifier = Modifier.weight(1f))
                            Text(
                                text = stringResource(R.string.library_render_running),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }

                if (libraryState.loading && entries.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp),
                            contentAlignment = Alignment.Center,
                        ) { CircularProgressIndicator() }
                    }
                } else if (entries.isEmpty()) {
                    item { EmptyLibrary() }
                } else {
                    items(items = entries, key = { it.path }) { entry ->
                        val isCurrent = playback.entry?.path == entry.path
                        RecordingCard(
                            entry = entry,
                            isPlaying = isCurrent && playback.isPlaying,
                            mimeType = viewModel.mimeType(entry),
                            exportFileName = viewModel.exportTargetName(entry),
                            onOpen = {
                                if (isCurrent) viewModel.togglePlayback() else viewModel.open(entry)
                            },
                            onShare = {
                                runCatching { context.startActivity(viewModel.shareIntent(entry)) }
                                    .onFailure { viewModel.shareFailed() }
                            },
                            onExport = { uri -> viewModel.exportTo(entry, uri) },
                            onReRender = { viewModel.reRender(entry) },
                            onDelete = { viewModel.delete(entry) },
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }

    if (playback.entry != null) {
        PlayerSheet(
            state = playback,
            bookmarks = bookmarks,
            onDismiss = viewModel::closePlayer,
            onToggle = viewModel::togglePlayback,
            onSeek = viewModel::seekTo,
            onSpeed = viewModel::setSpeed,
            onMarkLoop = viewModel::markLoopPoint,
            onClearLoop = viewModel::clearLoop,
            onAddBookmark = viewModel::addBookmark,
            onRemoveBookmark = viewModel::removeBookmark,
            onRename = viewModel::rename,
            onDelete = viewModel::delete,
            onShare = { entry ->
                runCatching { context.startActivity(viewModel.shareIntent(entry)) }
                    .onFailure { viewModel.shareFailed() }
            },
            onReRender = viewModel::reRender,
        )
    }
}

@Composable
private fun EmptyLibrary() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.outline,
        )
        Text(
            text = stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.library_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RecordingCard(
    entry: RecordingEntry,
    isPlaying: Boolean,
    mimeType: String,
    exportFileName: String,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onExport: (android.net.Uri) -> Unit,
    onReRender: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeType),
    ) { uri -> if (uri != null) onExport(uri) }

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = entry.describe(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onOpen) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(R.string.library_play),
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.library_actions),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_share)) },
                            leadingIcon = { Icon(Icons.Rounded.IosShare, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onShare()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_export)) },
                            leadingIcon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                exportLauncher.launch(exportFileName)
                            },
                        )
                        if (entry.canReRender) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_render)) },
                                leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onReRender()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_delete)) },
                            leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                confirmDelete = true
                            },
                        )
                    }
                }
            }

            Waveform(
                peaks = entry.peaks,
                progress = 0f,
                height = 40.dp,
                idleColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
            )

            if (entry.tags.isNotEmpty()) {
                // `map` is inline, so the resource lookup may stay inline too;
                // joining happens on the resolved strings.
                val labels = entry.tags.map { stringResource(tagLabelRes(it)) }
                Text(
                    text = labels.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.library_delete_title)) },
            text = { Text(stringResource(R.string.library_delete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                ) { Text(stringResource(R.string.library_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.library_cancel))
                }
            },
        )
    }
}

/** Duration · format · bitrate · sample rate, or the unreadable hint. */
@Composable
private fun RecordingEntry.describe(): String {
    val media = metadata
    val date = date(millis = modifiedAtMillis)
    if (media == null) {
        return stringResource(R.string.library_meta_unknown, date, formatByteSize(sizeBytes))
    }
    val format = stringResource(
        when (media.format) {
            OutputFormat.Opus -> R.string.format_opus
            OutputFormat.Wav16 -> R.string.format_wav16
            OutputFormat.Wav24 -> R.string.format_wav24
        },
    )
    return stringResource(
        R.string.library_meta,
        formatDuration(media.durationMs),
        format,
        media.bitrateKbps,
        media.sampleRate,
    )
}

private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

private fun date(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate().format(dateFormatter)

@Composable
private fun sortLabel(sort: LibrarySort): String = stringResource(
    when (sort) {
        LibrarySort.Newest -> R.string.library_sort_newest
        LibrarySort.Oldest -> R.string.library_sort_oldest
        LibrarySort.Longest -> R.string.library_sort_longest
        LibrarySort.Name -> R.string.library_sort_name
    },
)

private fun tagLabelRes(tag: DspTag): Int = when (tag) {
    DspTag.VoiceIsolation -> R.string.dsp_voice_isolation
    DspTag.EchoCancellation -> R.string.dsp_echo_cancellation
    DspTag.AutoGain -> R.string.dsp_auto_gain
    DspTag.RawBypass -> R.string.dsp_raw_bypass
}

@Composable
private fun messageFor(notice: LibraryNotice): String = when (notice) {
    is LibraryNotice.Rendered -> stringResource(R.string.library_notice_rendered, notice.fileName)
    is LibraryNotice.RenderFailed ->
        stringResource(R.string.library_notice_render_failed, notice.reason.orEmpty())
    LibraryNotice.DeleteFailed -> stringResource(R.string.library_notice_delete_failed)
    is LibraryNotice.Renamed -> stringResource(R.string.library_notice_renamed, notice.fileName)
    is LibraryNotice.RenameFailed ->
        stringResource(R.string.library_notice_rename_failed, notice.reason.orEmpty())
    LibraryNotice.Exported -> stringResource(R.string.library_notice_exported)
    LibraryNotice.ExportFailed -> stringResource(R.string.library_notice_export_failed)
    LibraryNotice.ShareFailed -> stringResource(R.string.library_notice_share_failed)
}
