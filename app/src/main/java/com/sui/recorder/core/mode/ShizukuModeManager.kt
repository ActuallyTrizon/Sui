package com.sui.recorder.core.mode

import android.content.Context
import android.content.pm.PackageManager
import dev.rikka.shizuku.Shizuku
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * ModeManager backed by the Shizuku API.
 *
 * Every call into Shizuku is wrapped: if Shizuku is absent, not running, or dies
 * between two calls, Sui treats that as Base Mode rather than an error. The
 * binder death listener is sticky in practice (it also fires for a binder that
 * is already gone), so a cold start with Shizuku stopped resolves to Base
 * without any user action.
 */
class ShizukuModeManager(
    private val context: Context,
) : ModeManager {

    private val _state = MutableStateFlow(PrivilegeState())
    override val state: StateFlow<PrivilegeState> = _state.asStateFlow()

    private var observing = false

    private val onBinderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val onBinderDead = Shizuku.OnBinderDeadListener { handleBinderLost() }
    private val onPermissionResult = Shizuku.OnRequestPermissionResultListener { code, _ ->
        if (code == PERMISSION_REQUEST_CODE) refresh()
    }

    override fun start() {
        if (observing) return
        observing = runCatching {
            Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
            Shizuku.addBinderDeadListener(onBinderDead)
            Shizuku.addRequestPermissionResultListener(onPermissionResult)
        }.isSuccess
        refresh()
    }

    override fun stop() {
        if (!observing) return
        observing = false
        runCatching {
            Shizuku.removeBinderReceivedListener(onBinderReceived)
            Shizuku.removeBinderDeadListener(onBinderDead)
            Shizuku.removeRequestPermissionResultListener(onPermissionResult)
        }
        refresh()
    }

    override fun refresh() {
        val installed = isShizukuInstalled()
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = alive && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        val resolvedMode = if (alive && granted) PrivilegeMode.Shizuku else PrivilegeMode.Base

        _state.update { previous ->
            val justFellBack = previous.mode == PrivilegeMode.Shizuku &&
                resolvedMode == PrivilegeMode.Base
            previous.copy(
                mode = resolvedMode,
                shizuku = ShizukuStatus(
                    installed = installed,
                    binderAlive = alive,
                    permissionGranted = granted,
                ),
                fallbackOccurred = previous.fallbackOccurred || justFellBack,
            )
        }
    }

    override fun requestShizukuPermission(): Boolean {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) return false
        return runCatching {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true
        }.getOrDefault(false)
    }

    override fun clearFallbackNotice() {
        _state.update { it.copy(fallbackOccurred = false) }
    }

    /**
     * Shizuku went away while we were running. Drop to Base Mode immediately so
     * the caller can restart capture on standard streams; the recorder session
     * itself is not torn down.
     */
    private fun handleBinderLost() {
        _state.update { previous ->
            previous.copy(
                mode = PrivilegeMode.Base,
                shizuku = previous.shizuku.copy(
                    binderAlive = false,
                    permissionGranted = false,
                ),
                fallbackOccurred = previous.fallbackOccurred || previous.mode == PrivilegeMode.Shizuku,
            )
        }
    }

    private fun isShizukuInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private companion object {
        const val PERMISSION_REQUEST_CODE = 4301
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
