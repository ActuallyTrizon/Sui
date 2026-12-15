package com.sui.recorder.core.mode

import android.content.Context
import android.content.pm.PackageManager
import com.sui.recorder.core.data.SettingsRepository
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/**
 * ModeManager backed by the Shizuku API.
 *
 * The effective mode is the user's stored preference filtered by what is
 * actually usable: Shizuku requested, installed, running and permitted. Every
 * call into Shizuku is wrapped — if the binder is absent or dies between two
 * calls, Sui reports Base Mode instead of an error. The binder-death listener is
 * sticky in practice (it also fires for a binder that is already gone), so a
 * cold start with Shizuku stopped resolves to Base with no user action.
 *
 * Switching is live: [setPreferredMode] writes the preference, the collector
 * below sees it and refreshes, so the pill and the recorder's capture preset
 * follow within a frame without an app restart.
 */
class ShizukuModeManager(
    private val context: Context,
    private val settings: SettingsRepository,
) : ModeManager {

    private val _state = MutableStateFlow(PrivilegeState())
    override val state: StateFlow<PrivilegeState> = _state.asStateFlow()

    private var observing = false
    private var scope: CoroutineScope? = null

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

        val collector = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = collector
        collector.launch {
            settings.settings
                .map { it.mode }
                .distinctUntilChanged()
                .catch { error -> if (error !is IOException) throw error }
                .collect { preferred ->
                    _state.update { it.copy(preferred = preferred) }
                    refresh()
                }
        }
        refresh()
    }

    override fun stop() {
        scope?.cancel()
        scope = null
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

        _state.update { previous ->
            val usable = alive && granted
            val resolved = if (previous.preferred == PrivilegeMode.Shizuku && usable) {
                PrivilegeMode.Shizuku
            } else {
                PrivilegeMode.Base
            }
            val justFellBack = previous.mode == PrivilegeMode.Shizuku && resolved == PrivilegeMode.Base
            previous.copy(
                mode = resolved,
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

    override fun setPreferredMode(mode: PrivilegeMode) {
        // Update the reported preference first so the switch does not flick back
        // while the write is in flight; the collector confirms it afterwards.
        _state.update { it.copy(preferred = mode) }
        refresh()

        val collector = scope
        if (collector == null) return
        collector.launch { settings.update { it.copy(mode = mode) } }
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
