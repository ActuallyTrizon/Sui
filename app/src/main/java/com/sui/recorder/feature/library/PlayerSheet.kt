package com.sui.recorder.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sui.recorder.R
import com.sui.recorder.core.playback.PlaybackState
import com.sui.recorder.core.util.formatDuration
import com.sui.recorder.ui.components.Waveform
import java.util.Locale

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
private const val SKIP_MS = 5_000L

/**
 * Player surface for the recording the library has open.
 *
 * The waveform here is the same envelope the list draws, but with the played
 * portion filled, bookmarks as ticks and the A-B region shaded. Seeking is a
 * tap or drag on it, which is why the sheet keeps the transport to a single row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerSheet(
    state: PlaybackState,
    bookmarks: List<Long>,
    onDismiss: () -> Unit,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onMarkLoop: () -> Unit,
    onClearLoop: () -> Unit,
    onAddBookmark: () -> Unit,
    onRemoveBookmark: (Long) -> Unit,
) {
    val entry = state.entry ?: return
    val duration = if (state.durationMs > 0) state.durationMs else entry.durationMs
    val progress = if (duration > 0) (state.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val markerFractions = bookmarks.mapNotNull { position ->
        if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else null
    }
    val loop = if (state.loopStartMs != null && state.loopEndMs != null && duration > 0) {
        (state.loopStartMs.toFloat() / duration).coerceIn(0f, 1f)..
            (state.loopEndMs.toFloat() / duration).coerceIn(0f, 1f)
    } else {
        null
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.player_position,
                            formatDuration(state.positionMs),
                            formatDuration(duration),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.player_close),
                    )
                }
            }

            Waveform(
                peaks = entry.peaks,
                progress = progress,
                bookmarks = markerFractions,
                loopRange = loop,
                height = 96.dp,
                onSeekFraction = { fraction -> onSeek((duration * fraction).toLong()) },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = { onSeek((state.positionMs - SKIP_MS).coerceAtLeast(0L)) }) {
                    Icon(
                        imageVector = Icons.Rounded.Replay5,
                        contentDescription = stringResource(R.string.player_skip_back),
                    )
                }
                FilledIconButton(onClick = onToggle) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(
                            if (state.isPlaying) R.string.player_pause else R.string.player_play,
                        ),
                    )
                }
                IconButton(onClick = { onSeek((state.positionMs + SKIP_MS).coerceAtMost(duration)) }) {
                    Icon(
                        imageVector = Icons.Rounded.Forward5,
                        contentDescription = stringResource(R.string.player_skip_forward),
                    )
                }
                IconButton(onClick = onAddBookmark) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkAdd,
                        contentDescription = stringResource(R.string.player_bookmark_add),
                    )
                }
                IconButton(onClick = { if (state.hasLoop) onClearLoop() else onMarkLoop() }) {
                    Icon(
                        imageVector = Icons.Rounded.Repeat,
                        contentDescription = stringResource(R.string.player_loop),
                        tint = if (state.hasLoop) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            if (state.loopStartMs != null && state.loopEndMs == null) {
                Text(
                    text = stringResource(R.string.player_loop_pending),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            } else if (state.hasLoop) {
                TextButton(onClick = onClearLoop) {
                    Text(stringResource(R.string.player_loop_clear))
                }
            }

            Text(
                text = stringResource(R.string.player_speed),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SPEEDS.forEach { speed ->
                    FilterChip(
                        selected = kotlin.math.abs(state.speed - speed) < 0.01f,
                        onClick = { onSpeed(speed) },
                        label = {
                            Text(
                                stringResource(
                                    R.string.player_speed_value,
                                    formatSpeed(speed),
                                ),
                            )
                        },
                    )
                }
            }

            if (bookmarks.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.player_bookmarks),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    bookmarks.forEach { position ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onSeek(position) }) {
                                Text(formatDuration(position))
                            }
                            IconButton(onClick = { onRemoveBookmark(position) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.player_bookmark_remove),
                                    modifier = Modifier.padding(0.dp),
                                )
                            }
                        }
                    }
                }
            }

            state.error?.let { error ->
                Text(
                    text = stringResource(R.string.player_error, error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** `1`, `0.5`, `1.25`: no trailing zeros, locale aware. */
private fun formatSpeed(speed: Float): String =
    if (speed == speed.toInt().toFloat()) {
        speed.toInt().toString()
    } else {
        String.format(Locale.getDefault(), "%s", speed.toString().trimEnd('0').trimEnd('.'))
    }
