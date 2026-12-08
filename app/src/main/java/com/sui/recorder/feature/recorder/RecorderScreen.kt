package com.sui.recorder.feature.recorder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sui.recorder.R
import com.sui.recorder.core.model.DspSettings
import com.sui.recorder.core.model.VisualizerStyle
import com.sui.recorder.core.mode.PrivilegeState
import com.sui.recorder.core.util.openShizukuStore
import com.sui.recorder.di.AppContainer
import com.sui.recorder.ui.components.ModePill
import com.sui.recorder.ui.components.PrivilegeModeDialog
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun RecorderScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val viewModel: RecorderViewModel = viewModel(factory = RecorderViewModel.factory(container))
    val dsp by viewModel.dsp.collectAsStateWithLifecycle()
    val visualizer by viewModel.visualizer.collectAsStateWithLifecycle()
    val privilege by viewModel.privilege.collectAsStateWithLifecycle()

    var showModeDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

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
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp),
        )

        Spacer(Modifier.height(20.dp))
        DspChipRow(dsp = dsp, viewModel = viewModel)

        if (privilege.fallbackOccurred) {
            Spacer(Modifier.height(12.dp))
            FallbackNotice(onDismiss = viewModel::dismissFallbackNotice)
        }

        Spacer(Modifier.weight(1f))
        RecordControl()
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
            onDismiss = { showModeDialog = false },
        )
    }
}

@Composable
private fun VisualizerCard(style: VisualizerStyle, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary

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
                    text = stringResource(R.string.recorder_idle_title),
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
                drawIdleWave(style = style, primary = primary, accent = secondary)
            }
            Text(
                text = stringResource(R.string.recorder_idle_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Idle placeholder rendering. Phase 3 swaps the synthetic envelope for the
 * post-DSP RMS/peak stream, but the per-style geometry stays the same.
 */
private fun DrawScope.drawIdleWave(
    style: VisualizerStyle,
    primary: Color,
    accent: Color,
) {
    val midY = size.height / 2f
    when (style) {
        VisualizerStyle.Bars, VisualizerStyle.Mirror -> {
            val barCount = 42
            val slot = size.width / barCount
            val barWidth = slot * 0.45f
            for (index in 0 until barCount) {
                val phase = index.toFloat() / barCount * 2f * PI.toFloat()
                val envelope = abs(sin(phase * 3f)) * (0.35f + 0.65f * abs(sin(phase)))
                val mirrored = style == VisualizerStyle.Mirror && index % 2 == 0
                val heightFactor = (envelope * (if (mirrored) 1.25f else 1f)).coerceIn(0.08f, 1f)
                val barHeight = size.height * 0.85f * heightFactor
                val x = index * slot + (slot - barWidth) / 2f
                drawRoundRect(
                    color = if (index % 5 == 0) accent else primary.copy(alpha = 0.55f),
                    topLeft = Offset(x, midY - barHeight / 2f),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
        }
        VisualizerStyle.Line, VisualizerStyle.Minimal -> {
            val amplitude = if (style == VisualizerStyle.Minimal) 0.06f else 0.22f
            val path = Path()
            val steps = 128
            for (step in 0..steps) {
                val x = size.width * step / steps
                val phase = step.toFloat() / steps * 2f * PI.toFloat() * 3f
                val y = midY + sin(phase) * size.height * amplitude
                if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = primary.copy(alpha = 0.7f),
                style = Stroke(width = if (style == VisualizerStyle.Minimal) 2f else 3f),
            )
        }
    }
}

/** One DSP toggle: its label plus the current state and setter. */
private class DspToggle(
    val labelRes: Int,
    val checked: Boolean,
    val onChange: (Boolean) -> Unit,
)

@Composable
private fun DspChipRow(dsp: DspSettings, viewModel: RecorderViewModel) {
    val toggles = listOf(
        DspToggle(R.string.dsp_voice_isolation, dsp.voiceIsolation, viewModel::setVoiceIsolation),
        DspToggle(R.string.dsp_echo_cancellation, dsp.echoCancellation, viewModel::setEchoCancellation),
        DspToggle(R.string.dsp_auto_gain, dsp.autoGain, viewModel::setAutoGain),
        DspToggle(R.string.dsp_raw_bypass, dsp.rawBypass, viewModel::setRawBypass),
    )

    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(toggles) { toggle ->
            FilterChip(
                selected = toggle.checked,
                onClick = { toggle.onChange(!toggle.checked) },
                label = { Text(stringResource(toggle.labelRes)) },
            )
        }
    }
}

@Composable
private fun RecordControl() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(104.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = stringResource(R.string.cd_record),
                    modifier = Modifier.size(44.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.recorder_capture_pending),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
