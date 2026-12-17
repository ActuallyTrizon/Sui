package com.sui.recorder.core.mode

import kotlinx.coroutines.flow.StateFlow

/** Base uses normal permissions; Shizuku adds privileged audio APIs. */
enum class PrivilegeMode {
    Base,
    Shizuku,
}

/** Live Shizuku facts the UI needs to explain itself. */
data class ShizukuStatus(
    val installed: Boolean = false,
    val binderAlive: Boolean = false,
    val permissionGranted: Boolean = false,
)

/** [preferred] is the requested mode; [mode] is the mode that works now. */
data class PrivilegeState(
    val preferred: PrivilegeMode = PrivilegeMode.Shizuku,
    val mode: PrivilegeMode = PrivilegeMode.Base,
    val shizuku: ShizukuStatus = ShizukuStatus(),
    val fallbackOccurred: Boolean = false,
) {
    val isElevated: Boolean
        get() = mode == PrivilegeMode.Shizuku && shizuku.permissionGranted
}

/** Owns Base and Shizuku switching. Implementations must not throw. */
interface ModeManager {
    val state: StateFlow<PrivilegeState>

    fun start()

    fun stop()

    fun refresh()

    /// Shows the Shizuku permission dialog; returns true if it was sent.
    fun requestShizukuPermission(): Boolean

    fun clearFallbackNotice()

    /// Persists the preferred mode. Reports Base while Shizuku is unavailable.
    fun setPreferredMode(mode: PrivilegeMode)
}
