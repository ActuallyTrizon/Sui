package com.sui.recorder.feature.recorder

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sui.recorder.R
import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.VisualizerStyle
import com.sui.recorder.core.mode.PrivilegeState
import com.sui.recorder.core.nativebridge.NativeEngine
import com.sui.recorder.core.session.RecordingState
import com.sui.recorder.core.util.openShizukuStore
import com.sui.recorder.di.AppContainer
import com.sui.recorder.ui.components.ModePill
import com.sui.recorder.ui.components.PrivilegeModeDialog
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun RecorderScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val viewModel: RecorderViewModel = viewModel(factory = RecorderViewModel.factory(container))
    val dsp by viewModel.dsp.collectAsStateWithLifecycle()
    val visualizer by viewModel.visualizer.collectAsStateWithLifecycle()
    val privilege by viewModel.privilege.collectAsStateWithLifecycle()
    val recording by viewModel.recording.collectAsStateWithLifecycle()

    var showModeDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    // Capture needs the microphone permission, and on Android 13+ the recording
    // notification is invisible without POST_NOTIFICATIONS. Both are requested
    // together, but only the microphone grant gates starting the session.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            viewModel.startRecording()
        } else {
            Toast.makeText(context, R.string.recording_error_permission, Toast.LENGTH_LONG).show()
        }
    }

    val onStart = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startRecording()
        } else {
            val permissions = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            permissionLauncher.launch(permissions.toTypedArray())
        }
    }

    // A finished or failed take is acknowledged automatically so the control
    // returns to Ready without the user having to dismiss a toast.
    LaunchedEffect(recording) {
        if (recording is RecordingState.Saved || recording is RecordingState.Failed) {
            delay(4_000L)
            viewModel.acknowledgeRecording()
        }
    }

    val levels = rememberLevelHistory(active = recording is RecordingState.Active)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineLarge,
                )
                Text(
                    text = stringResource(R.string.app_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ModePill(state = privilege, onClick = { showModeDialog = true })
        }

        Spacer(Modifier.height(24.dp))
        VisualizerCard(
            style = visualizer,
            state = recording,
            levels = levels,
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp),
        )

        Spacer(Modifier.height(20.dp))
        DspChipRow(dsp = dsp, viewModel = viewModel)

        if (privilege.fallbackOccurred) {
            Spacer(Modifier.height(12.dp))
            FallbackNotice(onDismiss = viewModel::dismissFallbackNotice)
        }

        Spacer(Modifier.weight(1f))
        RecordControl(
            state = recording,
            onStart = onStart,
            onPause = viewModel::pauseRecording,
            onResume = viewModel::resumeRecording,
            onBookmark = viewModel::addBookmark,
            onStop = viewModel::stopRecording,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.recorder_engine_label) + ": " + viewModel.engineInfo,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
    }

    if (showModeDialog) {
        PrivilegeModeDialog(
            state = privilege,
            onRequestPermission = viewModel::requestShizukuPermission,
            onGetShizuku = { openShizukuStore(context) },
            onPreferShizuku = viewModel::setPreferredMode,
            onDismiss = { showModeDialog = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Live level history
// ---------------------------------------------------------------------------

/**
 * Rolling window of the native RMS meter, kept off the Compose snapshot list.
 *
 * The values live in a plain FloatArray and only [revision] is observable. The
 * visualizer reads it inside its draw scope, so a new level redraws the Canvas
 * without recomposing the screen around it.
 */
@Stable
private class LevelHistory(val size: Int = 42) {
    val values = FloatArray(size)
    var revision by mutableIntStateOf(0)

    /** Shifts left and appends [value]; allocation-free, 42 moves per poll. */
    fun push(value: Float) {
        for (index in 0 until size - 1) values[index] = values[index + 1]
        values[size - 1] = value
        revision += 1
    }

    fun clear() {
        values.fill(0f)
        revision += 1
    }
}

/**
 * Keeps a short rolling history of the native RMS meter.
 *
 * The native side exposes the level as a lock-free atomic read, so polling it at
 * ~30 fps crosses JNI with a single float and no allocation. The history is what
 * gives the bars memory instead of twitching to a single sample.
 */
@Composable
private fun rememberLevelHistory(active: Boolean, size: Int = 42): LevelHistory {
    val history = remember(size) { LevelHistory(size) }

    LaunchedEffect(active, history) {
        if (!active) {
            history.clear()
            return@LaunchedEffect
        }
        while (isActive) {
            if (NativeEngine.isAvailable) {
                history.push(NativeEngine.amplitude.coerceIn(0f, 1f))
            }
            delay(LEVEL_POLL_MS)
        }
    }
    return history
}

// ---------------------------------------------------------------------------
// Visualiser
// ---------------------------------------------------------------------------

@Composable
private fun VisualizerCard(
    style: VisualizerStyle,
    state: RecordingState,
    levels: LevelHistory,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val active = state is RecordingState.Active

    // Kept as State and read inside DrawScope: an infinite animation must redraw
    // the canvas, not recompose the card 60 times a second.
    val pulse = rememberInfiniteTransition(label = "wave").animateFloat(
        initialValue = 0f,
        targetValue = 2f * PI.toFloat() * 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    ElevatedCard(modifier = modifier, shape = MaterialTheme.shapes.large) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(titleFor(state)),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "48 kHz · 480",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
            ) {
                // Reading the revision here (draw scope, not composition) makes
                // the level poll invalidate only this Canvas draw.
                val revision = levels.revision
                drawWave(
                    style = style,
                    levels = levels.values,
                    active = active,
                    phase = pulse.value,
                    revision = revision,
                    primary = primary,
                    accent = secondary,
                )
            }
            Text(
                text = subtitleFor(state),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

private fun titleFor(state: RecordingState): Int = when (state) {
    is RecordingState.Idle -> R.string.recorder_idle_title
    is RecordingState.Starting -> R.string.recorder_starting
    is RecordingState.Active -> if (state.paused) R.string.recorder_paused_title else R.string.recorder_recording_title
    is RecordingState.Stopping -> R.string.recorder_saving
    is RecordingState.Saved -> R.string.recorder_saved_title
    is RecordingState.Failed -> R.string.recorder_failed_title
}

@Composable
private fun subtitleFor(state: RecordingState): String = when (state) {
    is RecordingState.Idle -> stringResource(R.string.recorder_idle_subtitle)
    is RecordingState.Starting -> stringResource(R.string.recorder_starting_subtitle)
    is RecordingState.Active -> formatElapsed(state.elapsedMillis) + " · " + state.filePath.substringAfterLast('/')
    is RecordingState.Stopping -> stringResource(R.string.recorder_saving_subtitle)
    is RecordingState.Saved -> stringResource(
        R.string.recorder_saved_subtitle,
        File(state.filePath).name,
        formatElapsed(state.durationMillis),
    )
    is RecordingState.Failed -> state.message
}

/**
 * Live rendering. When idle the geometry synthesises a gentle envelope so the
 * card is not dead; while recording every bar is driven by the measured RMS of
 * the processed signal, which is what the user actually hears.
 */
private fun DrawScope.drawWave(
    style: VisualizerStyle,
    levels: FloatArray,
    active: Boolean,
    phase: Float,
    revision: Int,
    primary: Color,
    accent: Color,
) {
    // `revision` is already read by the caller's draw block; referenced here so
    // the parameter stays part of the draw contract without a warning-free hack.
    @Suppress("UNUSED_VARIABLE")
    val drawRevision = revision
    val midY = size.height / 2f
    when (style) {
        VisualizerStyle.Bars, VisualizerStyle.Mirror -> {
            val count = levels.size.coerceAtLeast(1)
            val slot = size.width / count
            val barWidth = slot * 0.45f
            levels.forEachIndexed { index, level ->
                // sqrt expands the quiet end so speech at -30 dBFS is visible.
                val measured = (Math.sqrt(level.toDouble()).toFloat() * 2.4f).coerceIn(0.02f, 1f)
                val synthetic = idleEnvelope(index, count)
                val factor = if (active) measured else synthetic
                val mirrored = style == VisualizerStyle.Mirror && index % 2 == 0
                val barHeight = size.height * 0.85f * (factor * if (mirrored) 1.2f else 1f)
                val x = index * slot + (slot - barWidth) / 2f
                drawRoundRect(
                    color = if (active) {
                        if (index % 5 == 0) accent else primary.copy(alpha = 0.75f)
                    } else {
                        if (index % 5 == 0) accent else primary.copy(alpha = 0.4f)
                    },
                    topLeft = Offset(x, midY - barHeight / 2f),
                    size = Size(barWidth, barHeight.coerceAtLeast(1f)),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
        }
        VisualizerStyle.Line, VisualizerStyle.Minimal -> {
            val peak = levels.maxOrNull() ?: 0f
            val amplitude = when {
                active -> (Math.sqrt(peak.toDouble()).toFloat() * 1.1f).coerceIn(0.04f, 0.45f)
                style == VisualizerStyle.Minimal -> 0.06f
                else -> 0.22f
            }
            val path = Path()
            val steps = 128
            for (step in 0..steps) {
                val x = size.width * step / steps
                val theta = step.toFloat() / steps * 2f * PI.toFloat() * 3f + (if (active) phase else 0f)
                val y = midY + sin(theta) * size.height * amplitude
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = primary.copy(alpha = if (active) 0.85f else 0.6f),
                style = Stroke(width = if (style == VisualizerStyle.Minimal) 2f else 3f),
            )
        }
    }
}

private fun idleEnvelope(index: Int, count: Int): Float {
    val phase = index.toFloat() / count * 2f * PI.toFloat()
    val envelope = abs(sin(phase * 3f)) * (0.35f + 0.65f * abs(sin(phase)))
    return envelope.coerceIn(0.08f, 1f)
}

// ---------------------------------------------------------------------------
// Controls
// ---------------------------------------------------------------------------

/** One DSP toggle: its label plus the current state and setter. */
private class DspToggle(
    val labelRes: Int,
    val checked: Boolean,
    val onChange: (Boolean) -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DspChipRow(dsp: DspSettings, viewModel: RecorderViewModel) {
    val toggles = listOf(
        DspToggle(R.string.dsp_voice_isolation, dsp.voiceIsolation, viewModel::setVoiceIsolation),
        DspToggle(R.string.dsp_echo_cancellation, dsp.echoCancellation, viewModel::setEchoCancellation),
        DspToggle(R.string.dsp_auto_gain, dsp.autoGain, viewModel::setAutoGain),
        DspToggle(R.string.dsp_raw_bypass, dsp.rawBypass, viewModel::setRawBypass),
    )

    // Wrapping row: all four toggles stay visible instead of clipping off-screen.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        toggles.forEach { toggle ->
            FilterChip(
                selected = toggle.checked,
                // Toggles stay live during a take: the native chain rebuilds at a
                // frame boundary, so flipping them never interrupts capture.
                onClick = { toggle.onChange(!toggle.checked) },
                label = { Text(stringResource(toggle.labelRes)) },
            )
        }
    }
}

@Composable
private fun RecordControl(
    state: RecordingState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onBookmark: () -> Unit,
    onStop: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state is RecordingState.Active) {
            Text(
                text = formatElapsed(state.elapsedMillis),
                style = MaterialTheme.typography.headlineMedium,
                color = if (state.paused) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            if (state.bookmarks > 0) {
                Text(
                    text = stringResource(R.string.recorder_bookmarks_count, state.bookmarks),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (state) {
                is RecordingState.Active -> {
                    CircleButton(
                        icon = if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = stringResource(
                            if (state.paused) R.string.cd_resume else R.string.cd_pause,
                        ),
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                        size = 68.dp,
                        iconSize = 30.dp,
                        onClick = if (state.paused) onResume else onPause,
                    )
                    CircleButton(
                        icon = Icons.Rounded.Stop,
                        contentDescription = stringResource(R.string.cd_stop),
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer,
                        onClick = onStop,
                    )
                    CircleButton(
                        icon = Icons.Rounded.BookmarkAdd,
                        contentDescription = stringResource(R.string.cd_bookmark),
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        content = MaterialTheme.colorScheme.onTertiaryContainer,
                        size = 68.dp,
                        iconSize = 30.dp,
                        onClick = onBookmark,
                    )
                }
                else -> {
                    CircleButton(
                        icon = Icons.Rounded.Mic,
                        contentDescription = stringResource(R.string.cd_record),
                        container = MaterialTheme.colorScheme.primaryContainer,
                        content = MaterialTheme.colorScheme.onPrimaryContainer,
                        enabled = !state.isBusy,
                        onClick = onStart,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(
                when (state) {
                    is RecordingState.Idle -> R.string.recorder_tap_to_record
                    is RecordingState.Starting -> R.string.recorder_starting
                    is RecordingState.Active ->
                        if (state.paused) R.string.recorder_tap_to_resume else R.string.recorder_tap_to_pause
                    is RecordingState.Stopping -> R.string.recorder_saving
                    is RecordingState.Saved -> R.string.recorder_saved_title
                    is RecordingState.Failed -> R.string.recorder_failed_title
                },
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    container: Color,
    content: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    size: Dp = 104.dp,
    iconSize: Dp = 44.dp,
) {
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        modifier = Modifier
            .size(size)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
private fun FallbackNotice(onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.mode_fallback_notice),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.mode_dismiss))
            }
        }
    }
}

private fun formatElapsed(millis: Long): String {
    val totalSeconds = (millis / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }
}

private const val LEVEL_POLL_MS = 33L
