package com.trizon.sui.feature.settings

import android.Manifest
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.trizon.sui.R
import com.trizon.sui.core.device.InputRouting
import com.trizon.sui.core.model.AccentPreset
import com.trizon.sui.core.model.AppSettings
import com.trizon.sui.core.model.EncodingSettings
import com.trizon.sui.core.model.InputSource
import com.trizon.sui.core.model.OpusApplication
import com.trizon.sui.core.model.OutputFormat
import com.trizon.sui.core.model.VisualizerStyle
import com.trizon.sui.core.util.NamingIssue
import com.trizon.sui.core.util.NamingTemplate
import com.trizon.sui.core.util.openRepository
import com.trizon.sui.di.AppContainer
import com.trizon.sui.ui.components.ChoiceChips
import com.trizon.sui.ui.components.SectionCard
import com.trizon.sui.ui.components.SettingSlider
import com.trizon.sui.ui.components.SettingSwitch
import com.trizon.sui.ui.theme.swatchColor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen(
    container: AppContainer,
    modifier: Modifier = Modifier,
) {
    val viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val settings by viewModel.settings.collectAsStateWithLifecycle()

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

        AppearanceSection(settings = settings, viewModel = viewModel)
        VisualizerSection(settings = settings, viewModel = viewModel)
        NamingSection(settings = settings, viewModel = viewModel)
        DspSection(settings = settings, viewModel = viewModel)
        EncodingSection(settings = settings, viewModel = viewModel)
        InputSection(settings = settings, viewModel = viewModel)
        AboutSection()

        Text(
            text = stringResource(R.string.phase_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 24.dp, bottom = 24.dp),
        )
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

    LaunchedEffect(template) {
        delay(NAMING_DEBOUNCE_MS)
        if (issue == null && template != settings.namingTemplate) {
            viewModel.setNamingTemplate(template)
        }
    }

    // Save a valid pending template when the section is closed.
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
) {
    val context = LocalContext.current
    val currentSource by rememberUpdatedState(settings.input)
    var available by remember { mutableStateOf(InputRouting.isAvailable(context, settings.input)) }
    LaunchedEffect(settings.input) {
        available = InputRouting.isAvailable(context, settings.input)
    }
    val bluetoothPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) viewModel.setInputSource(InputSource.Bluetooth)
    }
    DisposableEffect(context) {
        val manager = context.getSystemService(AudioManager::class.java)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                available = InputRouting.isAvailable(context, currentSource)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                available = InputRouting.isAvailable(context, currentSource)
            }
        }
        manager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterAudioDeviceCallback(callback) }
    }
    SectionCard(title = stringResource(R.string.settings_section_input)) {
        val options = listOf(
            InputSource.MicBottom to stringResource(R.string.input_mic_bottom),
            InputSource.MicTop to stringResource(R.string.input_mic_top),
            InputSource.Bluetooth to stringResource(R.string.input_bluetooth),
            InputSource.WiredHeadset to stringResource(R.string.input_wired),
        )
        ChoiceChips(
            options = options,
            selected = settings.input,
            onSelected = { source ->
                val needsBluetooth = source == InputSource.Bluetooth &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.BLUETOOTH_CONNECT,
                    ) != PackageManager.PERMISSION_GRANTED
                if (needsBluetooth) {
                    bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    viewModel.setInputSource(source)
                }
            },
        )
        if (!available) {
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
        }.getOrNull() ?: "0.2.2"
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
