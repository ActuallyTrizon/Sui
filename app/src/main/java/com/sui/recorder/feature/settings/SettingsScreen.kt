package com.sui.recorder.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sui.recorder.R
import com.sui.recorder.core.device.InputRouting
import com.sui.recorder.core.model.AccentPreset
import com.sui.recorder.core.model.AppSettings
import com.sui.recorder.core.model.EncodingSettings
import com.sui.recorder.core.model.InputSource
import com.sui.recorder.core.model.OpusApplication
import com.sui.recorder.core.model.OutputFormat
import com.sui.recorder.core.model.VisualizerStyle
import com.sui.recorder.core.mode.PrivilegeState
import com.sui.recorder.core.util.NamingIssue
import com.sui.recorder.core.util.NamingTemplate
import com.sui.recorder.core.util.openRepository
import com.sui.recorder.core.util.openShizukuStore
import com.sui.recorder.di.AppContainer
import com.sui.recorder.ui.components.ChoiceChips
import com.sui.recorder.ui.components.ModePill
import com.sui.recorder.ui.components.PreferShizukuRow
import com.sui.recorder.ui.components.PrivilegeStatusRows
import com.sui.recorder.ui.components.SectionCard
import com.sui.recorder.ui.components.SettingSlider
import com.sui.recorder.ui.components.SettingSwitch
import com.sui.recorder.ui.theme.swatchColor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val privilege by viewModel.privilege.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineMedium,
        )

        PrivilegeSection(
            state = privilege,
            onGrant = viewModel::requestShizukuPermission,
            onGetShizuku = { openShizukuStore(context) },
            onPreferShizuku = viewModel::setPreferredMode,
        )
        AppearanceSection(settings = settings, viewModel = viewModel)
        VisualizerSection(settings = settings, viewModel = viewModel)
        NamingSection(settings = settings, viewModel = viewModel)
        DspSection(settings = settings, viewModel = viewModel)
        EncodingSection(settings = settings, viewModel = viewModel)
        InputSection(
            settings = settings,
            viewModel = viewModel,
            elevated = privilege.isElevated,
        )
        AboutSection()

        Text(
            text = stringResource(R.string.phase_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 24.dp, bottom = 24.dp),
        )
    }
}

@Composable
private fun PrivilegeSection(
    state: PrivilegeState,
    onGrant: () -> Unit,
    onGetShizuku: () -> Unit,
    onPreferShizuku: (Boolean) -> Unit,
) {
    SectionCard(title = stringResource(R.string.settings_section_mode)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModePill(state = state, onClick = {})
            Text(
                text = stringResource(
                    if (state.isElevated) R.string.mode_dialog_shizuku_title
                    else R.string.mode_dialog_base_title,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PrivilegeStatusRows(state = state)
        PreferShizukuRow(state = state, onChange = onPreferShizuku)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!state.shizuku.permissionGranted) {
                Button(onClick = onGrant, enabled = state.shizuku.binderAlive) {
                    Text(stringResource(R.string.mode_grant))
                }
            }
            if (!state.shizuku.installed) {
                TextButton(onClick = onGetShizuku) {
                    Text(stringResource(R.string.mode_get_shizuku))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection(settings: AppSettings, viewModel: SettingsViewModel) {
    SectionCard(title = stringResource(R.string.settings_section_appearance)) {
        SettingSwitch(
            title = stringResource(R.string.settings_dynamic_color),
            description = stringResource(R.string.settings_dynamic_color_desc),
            checked = settings.theme.dynamicColor,
            onCheckedChange = viewModel::setDynamicColor,
        )
        SettingSwitch(
            title = stringResource(R.string.settings_amoled),
            description = stringResource(R.string.settings_amoled_desc),
            checked = settings.theme.amoled,
            onCheckedChange = viewModel::setAmoled,
        )
        Text(
            text = stringResource(R.string.settings_accent),
            style = MaterialTheme.typography.bodyLarge,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.alpha(if (settings.theme.dynamicColor) DISABLED_ALPHA else 1f),
        ) {
            AccentPreset.entries.forEach { preset ->
                AccentSwatch(
                    preset = preset,
                    selected = settings.theme.accent == preset,
                    onClick = { viewModel.setAccent(preset) },
                )
            }
        }
    }
}

@Composable
private fun AccentSwatch(preset: AccentPreset, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(preset.swatchColor())
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.cd_accent_swatch),
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun VisualizerSection(settings: AppSettings, viewModel: SettingsViewModel) {
    SectionCard(title = stringResource(R.string.settings_section_visualizer)) {
        val options = listOf(
            VisualizerStyle.Bars to stringResource(R.string.visualizer_bars),
            VisualizerStyle.Line to stringResource(R.string.visualizer_line),
            VisualizerStyle.Mirror to stringResource(R.string.visualizer_mirror),
            VisualizerStyle.Minimal to stringResource(R.string.visualizer_minimal),
        )
        ChoiceChips(
            options = options,
            selected = settings.visualizer,
            onSelected = viewModel::setVisualizer,
        )
    }
}

@Composable
private fun NamingSection(settings: AppSettings, viewModel: SettingsViewModel) {
    var template by remember(settings.namingTemplate) { mutableStateOf(settings.namingTemplate) }
    val issue = NamingTemplate.issue(template)

    // Debounced write: the text field stays responsive without a DataStore
    // transaction per keystroke. An invalid template is kept local until fixed.
    LaunchedEffect(template) {
        delay(NAMING_DEBOUNCE_MS)
        if (issue == null && template != settings.namingTemplate) {
            viewModel.setNamingTemplate(template)
        }
    }

    // Leaving Settings inside the debounce window cancels the effect above, so
    // flush a valid pending template when the section leaves composition.
    val latestTemplate by rememberUpdatedState(template)
    val latestSaved by rememberUpdatedState(settings.namingTemplate)
    DisposableEffect(Unit) {
        onDispose {
            val pending = latestTemplate
            if (NamingTemplate.issue(pending) == null && pending != latestSaved) {
                viewModel.setNamingTemplate(pending)
            }
        }
    }

    SectionCard(title = stringResource(R.string.settings_section_naming)) {
        Text(
            text = stringResource(R.string.settings_naming_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = template,
            onValueChange = { template = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = issue != null,
            label = { Text(stringResource(R.string.settings_naming_template)) },
            supportingText = {
                val message = when (issue) {
                    NamingIssue.Blank -> stringResource(R.string.naming_error_blank)
                    NamingIssue.IllegalCharacters -> stringResource(R.string.naming_error_illegal)
                    NamingIssue.TooLong -> stringResource(R.string.naming_error_long)
                    null -> stringResource(
                        R.string.settings_naming_preview,
                        NamingTemplate.format(template),
                    )
                }
                Text(
                    text = message,
                    color = if (issue != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            },
            shape = MaterialTheme.shapes.medium,
        )
    }
}

@Composable
private fun DspSection(settings: AppSettings, viewModel: SettingsViewModel) {
    SectionCard(title = stringResource(R.string.settings_section_dsp)) {
        SettingSlider(
            title = stringResource(R.string.settings_vad_threshold),
            description = stringResource(R.string.settings_vad_threshold_desc),
            value = settings.dsp.vadThreshold,
            valueRange = 0f..1f,
            formatValue = { "%.2f".format(it) },
            steps = 9,
            onValueChangeFinished = viewModel::setVadThreshold,
        )
        SettingSlider(
            title = stringResource(R.string.settings_agc_target),
            description = stringResource(R.string.settings_agc_target_desc),
            value = settings.dsp.agcTargetDb,
            valueRange = -40f..0f,
            formatValue = { "${it.roundToInt()} dB" },
            steps = 7,
            onValueChangeFinished = viewModel::setAgcTargetDb,
        )
        SettingSlider(
            title = stringResource(R.string.settings_ns_strength),
            description = stringResource(R.string.settings_ns_strength_desc),
            value = settings.dsp.noiseSuppression,
            valueRange = 0f..1f,
            formatValue = { "${(it * 100).roundToInt()}%" },
            steps = 9,
            onValueChangeFinished = viewModel::setNoiseSuppression,
        )
    }
}

@Composable
private fun EncodingSection(settings: AppSettings, viewModel: SettingsViewModel) {
    val context = LocalContext.current
    SectionCard(title = stringResource(R.string.settings_section_encoding)) {
        Text(
            text = stringResource(R.string.settings_format),
            style = MaterialTheme.typography.bodyLarge,
        )
        ChoiceChips(
            options = listOf(
                OutputFormat.Opus to stringResource(R.string.format_opus),
                OutputFormat.Wav16 to stringResource(R.string.format_wav16),
                OutputFormat.Wav24 to stringResource(R.string.format_wav24),
            ),
            selected = settings.encoding.format,
            onSelected = viewModel::setFormat,
        )

        if (settings.encoding.format == OutputFormat.Opus) {
            SettingSlider(
                title = stringResource(R.string.settings_bitrate),
                description = stringResource(R.string.settings_bitrate_desc),
                value = settings.encoding.bitrateKbps.toFloat(),
                valueRange = EncodingSettings.BITRATE_MIN.toFloat()..EncodingSettings.BITRATE_MAX.toFloat(),
                formatValue = { value ->
                    context.getString(R.string.settings_bitrate_value, value.roundToInt())
                },
                steps = BITRATE_STEPS,
                onValueChangeFinished = { viewModel.setBitrateKbps(it.roundToInt()) },
            )
            Text(
                text = stringResource(R.string.settings_opus_application),
                style = MaterialTheme.typography.bodyLarge,
            )
            ChoiceChips(
                options = listOf(
                    OpusApplication.Voip to stringResource(R.string.settings_application_voip),
                    OpusApplication.Audio to stringResource(R.string.settings_application_audio),
                ),
                selected = settings.encoding.application,
                onSelected = viewModel::setOpusApplication,
            )
        }
    }
}

@Composable
private fun InputSection(
    settings: AppSettings,
    viewModel: SettingsViewModel,
    elevated: Boolean,
) {
    val context = LocalContext.current
    // One AudioManager query per selected source, not one per recomposition.
    val available = remember(settings.input) { InputRouting.isAvailable(context, settings.input) }
    SectionCard(title = stringResource(R.string.settings_section_input)) {
        val options = buildList {
            add(InputSource.MicBottom to stringResource(R.string.input_mic_bottom))
            add(InputSource.MicTop to stringResource(R.string.input_mic_top))
            add(InputSource.Bluetooth to stringResource(R.string.input_bluetooth))
            add(InputSource.WiredHeadset to stringResource(R.string.input_wired))
            if (elevated) {
                add(InputSource.SystemAudio to stringResource(R.string.input_system_audio))
            }
        }
        ChoiceChips(
            options = options,
            // The real endpoint is resolved from AudioManager when a stream opens,
            // so a missing device falls back to the default instead of failing.
            selected = settings.input,
            onSelected = viewModel::setInputSource,
        )
        if (!elevated) {
            Text(
                text = stringResource(R.string.input_system_audio_locked),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
        if (settings.input == InputSource.SystemAudio) {
            Text(
                text = stringResource(R.string.input_system_audio_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        } else if (!available) {
            Text(
                text = stringResource(R.string.input_device_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "0.2.1"
    }
    SectionCard(title = stringResource(R.string.about_title)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.dev_avatar_trizon),
                contentDescription = stringResource(R.string.about_avatar),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape),
            )
            Column {
                Text(
                    text = stringResource(R.string.about_developer_name),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(R.string.about_developer_handle),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.about_developer_bio),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = stringResource(R.string.about_repository),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { openRepository(context) },
            shape = MaterialTheme.shapes.medium,
        ) {
            Text(stringResource(R.string.about_open_repository))
        }
        Text(
            text = stringResource(R.string.about_license),
            style = MaterialTheme.typography.labelLarge,
        )
        Text(
            text = stringResource(R.string.about_version, versionName),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val DISABLED_ALPHA = 0.45f
private const val NAMING_DEBOUNCE_MS = 350L
private const val BITRATE_STEPS = 13
