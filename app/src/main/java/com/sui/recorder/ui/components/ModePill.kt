package com.sui.recorder.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sui.recorder.R
import com.sui.recorder.core.mode.PrivilegeMode
import com.sui.recorder.core.mode.PrivilegeState

/**
 * Active-mode badge. Reads `BASE` or `SHIZUKU` with a status dot; tapping opens
 * the privilege dialog.
 */
@Composable
fun ModePill(
    state: PrivilegeState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val elevated = state.mode == PrivilegeMode.Shizuku
    val container = if (elevated) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val contentColor = if (elevated) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dotColor = if (elevated) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.outline
    }

    Surface(
        color = container,
        contentColor = contentColor,
        shape = CircleShape,
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(dotColor, CircleShape),
            )
            Text(
                text = stringResource(
                    if (elevated) R.string.mode_shizuku else R.string.mode_base,
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Installed / running / granted triple, shared by the dialog and settings. */
@Composable
fun PrivilegeStatusRows(state: PrivilegeState, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusRow(
            ok = state.shizuku.installed,
            text = stringResource(
                if (state.shizuku.installed) R.string.mode_status_installed
                else R.string.mode_status_not_installed,
            ),
        )
        StatusRow(
            ok = state.shizuku.binderAlive,
            text = stringResource(
                if (state.shizuku.binderAlive) R.string.mode_status_running
                else R.string.mode_status_stopped,
            ),
        )
        StatusRow(
            ok = state.shizuku.permissionGranted,
            text = stringResource(
                if (state.shizuku.permissionGranted) R.string.mode_status_granted
                else R.string.mode_status_denied,
            ),
        )
    }
}

@Composable
private fun StatusRow(ok: Boolean, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Explains Base vs Shizuku, drives the permission request and the live switch. */
@Composable
fun PrivilegeModeDialog(
    state: PrivilegeState,
    onRequestPermission: () -> Unit,
    onGetShizuku: () -> Unit,
    onPreferShizuku: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mode_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ModeExplanation(
                    title = stringResource(R.string.mode_dialog_base_title),
                    body = stringResource(R.string.mode_dialog_base_body),
                )
                ModeExplanation(
                    title = stringResource(R.string.mode_dialog_shizuku_title),
                    body = stringResource(R.string.mode_dialog_shizuku_body),
                )
                HorizontalDivider()
                PrivilegeStatusRows(state = state)
                PreferShizukuRow(state = state, onChange = onPreferShizuku)
            }
        },
        confirmButton = {
            if (!state.shizuku.permissionGranted) {
                TextButton(
                    onClick = onRequestPermission,
                    enabled = state.shizuku.binderAlive,
                ) {
                    Text(stringResource(R.string.mode_grant))
                }
            }
        },
        dismissButton = {
            Row {
                if (!state.shizuku.installed) {
                    TextButton(onClick = onGetShizuku) {
                        Text(stringResource(R.string.mode_get_shizuku))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.mode_close))
                }
            }
        },
    )
}

/**
 * The live Base <-> Shizuku switch, shared by the dialog and Settings.
 *
 * It stays on when Shizuku is not usable: the request is remembered, and the
 * caption says what Sui is doing meanwhile.
 */
@Composable
fun PreferShizukuRow(
    state: PrivilegeState,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.mode_prefer),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(
                        when {
                            state.preferred == PrivilegeMode.Base -> R.string.mode_prefer_desc
                            state.mode == PrivilegeMode.Shizuku -> R.string.mode_dialog_shizuku_body
                            else -> R.string.mode_prefer_unavailable
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = state.preferred == PrivilegeMode.Shizuku,
                onCheckedChange = onChange,
                enabled = state.shizuku.permissionGranted || state.preferred == PrivilegeMode.Shizuku,
            )
        }
        if (!state.shizuku.permissionGranted) {
            Text(
                text = stringResource(R.string.mode_prefer_locked),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun ModeExplanation(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
