package com.sui.recorder.core.mode

import kotlinx.coroutines.flow.StateFlow

/**
 * The two privilege levels Sui can run at.
 *
 * [Base] is the default and needs nothing but the normal Android permission
 * grant. [Shizuku] is an opt-in upgrade that reaches a subset of system audio
 * APIs through Shizuku's privileged binder.
 */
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

/**
 * Observable mode state.
 *
 * [preferred] is what the user asked for and [mode] is what Sui can actually
 * run right now, so a switch left on while Shizuku is stopped shows the request
 * without pretending to fulfil it.
 *
 * [fallbackOccurred] is a one-shot flag rather than a message: it stays true
 * until the UI acknowledges it, which is what lets the recorder survive a
 * Shizuku death without dropping the session or losing the user's attention.
 */
data class PrivilegeState(
    val preferred: PrivilegeMode = PrivilegeMode.Shizuku,
    val mode: PrivilegeMode = PrivilegeMode.Base,
    val shizuku: ShizukuStatus = ShizukuStatus(),
    val fallbackOccurred: Boolean = false,
) {
    /** True when elevated audio capabilities are actually usable right now. */
    val isElevated: Boolean
        get() = mode == PrivilegeMode.Shizuku && shizuku.permissionGranted
}

/**
 * Owns the Base <-> Shizuku transition.
 *
 * Implementations must never throw: the app has to keep recording even when the
 * privilege layer is missing, denied or killed mid-session.
 */
interface ModeManager {
    val state: StateFlow<PrivilegeState>

    /** Starts observing Shizuku binder lifeness. Idempotent. */
    fun start()

    /** Stops observing. Safe to call when never started. */
    fun stop()

    /** Re-reads binder and permission state. */
    fun refresh()

    /**
     * Shows the Shizuku permission dialog.
     * @return true when a request was actually dispatched.
     */
    fun requestShizukuPermission(): Boolean

    /** Acknowledges the fallback notice so it stops surfacing in the UI. */
    fun clearFallbackNotice()

    /**
     * Asks for [mode] from now on. Persisted, so the choice survives a restart.
     * Choosing Shizuku while it is unavailable is allowed; [PrivilegeState.mode]
     * then reports Base until the prerequisite appears.
     */
    fun setPreferredMode(mode: PrivilegeMode)
}
