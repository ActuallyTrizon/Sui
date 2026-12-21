package com.trizon.sui.core.device

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.trizon.sui.core.model.InputSource

/**
 * Maps an [InputSource] to an `AudioDeviceInfo` id for `setDeviceId`.
 * Routes are resolved at open time. Missing devices fall back to 0.
 */
object InputRouting {

    /** Returns an `AudioDeviceInfo` id, or 0 for the platform default. */
    fun resolve(context: Context, source: InputSource): Int {
        val inputs = inputs(context)
        if (inputs.isEmpty()) return 0
        return when (source) {
            // Bind bottom mic to the platform default to avoid a low-gain mic.
            InputSource.MicBottom -> 0
            InputSource.MicTop -> builtInMic(inputs, preferTop = true)?.id ?: 0
            InputSource.Bluetooth -> bluetooth(inputs)?.id ?: 0
            InputSource.WiredHeadset -> wired(inputs)?.id ?: 0
        }
    }

    /** True when [source] has an endpoint on this device right now. */
    fun isAvailable(context: Context, source: InputSource): Boolean {
        // The bottom mic resolves to the platform default, which always exists.
        if (source == InputSource.MicBottom) return true
        val inputs = inputs(context)
        return when (source) {
            InputSource.MicBottom -> true
            InputSource.MicTop -> builtInMic(inputs, preferTop = true) != null
            InputSource.Bluetooth -> bluetooth(inputs) != null
            InputSource.WiredHeadset -> wired(inputs) != null
        }
    }

    private fun inputs(context: Context): List<AudioDeviceInfo> =
        context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_INPUTS)
            ?.toList()
            .orEmpty()

    /** Picks a built-in mic by name when a device reports more than one. */
    private fun builtInMic(inputs: List<AudioDeviceInfo>, preferTop: Boolean): AudioDeviceInfo? {
        val mics = inputs.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        if (mics.size <= 1) return mics.firstOrNull()

        val wanted = if (preferTop) TOP_HINTS else BOTTOM_HINTS
        val unwanted = if (preferTop) BOTTOM_HINTS else TOP_HINTS
        return mics.firstOrNull { device -> wanted.any { hint -> device.label().contains(hint, true) } }
            ?: mics.firstOrNull { device -> unwanted.none { hint -> device.label().contains(hint, true) } }
            ?: mics.first()
    }

    private fun bluetooth(inputs: List<AudioDeviceInfo>): AudioDeviceInfo? =
        inputs.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

    private fun wired(inputs: List<AudioDeviceInfo>): AudioDeviceInfo? =
        inputs.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }

    private fun AudioDeviceInfo.label(): String = productName?.toString().orEmpty()

    private val TOP_HINTS = listOf("top", "front", "upper")
    private val BOTTOM_HINTS = listOf("bottom", "back", "rear", "lower")
}
