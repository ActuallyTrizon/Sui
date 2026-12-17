package com.sui.recorder.core.device

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import com.sui.recorder.core.model.InputSource

/**
 * Maps a user-selected [InputSource] to a real capture endpoint.
 *
 * Android exposes capture endpoints through `AudioManager.getDevices`; Oboe then
 * binds the stream to one of them with `setDeviceId`. The route is resolved when
 * a stream is opened rather than cached, because Bluetooth and wired headsets
 * come and go.
 *
 * Every lookup falls back to 0, which is "let the platform choose". A take must
 * never fail because the selected microphone is not plugged in.
 */
object InputRouting {

    /**
     * @return `AudioDeviceInfo` id, or 0 for the platform default
     */
    fun resolve(context: Context, source: InputSource): Int {
        val inputs = inputs(context)
        if (inputs.isEmpty()) return 0
        return when (source) {
            // The platform default input is the main bottom mic. Binding it to
            // one AudioDeviceInfo id can select a low-gain secondary mic.
            InputSource.MicBottom -> 0
            InputSource.MicTop -> builtInMic(inputs, preferTop = true)?.id ?: 0
            InputSource.Bluetooth -> bluetooth(inputs)?.id ?: 0
            InputSource.WiredHeadset -> wired(inputs)?.id ?: 0
            // Loopback is a playback-capture source, not an input endpoint; the
            // Oboe capture path cannot open it. Report the default instead of
            // silently recording from the wrong device.
            InputSource.SystemAudio -> 0
        }
    }

    /** True when [source] has an endpoint on this device right now. */
    fun isAvailable(context: Context, source: InputSource): Boolean {
        if (source == InputSource.SystemAudio) return false
        val inputs = inputs(context)
        return when (source) {
            InputSource.MicBottom -> builtInMic(inputs, preferTop = false) != null
            InputSource.MicTop -> builtInMic(inputs, preferTop = true) != null
            InputSource.Bluetooth -> bluetooth(inputs) != null
            InputSource.WiredHeadset -> wired(inputs) != null
            InputSource.SystemAudio -> false
        }
    }

    private fun inputs(context: Context): List<AudioDeviceInfo> =
        context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_INPUTS)
            ?.toList()
            .orEmpty()

    /**
     * Picks between the built-in microphones. Devices usually report a single
     * `TYPE_BUILTIN_MIC`, but handsets with two name them ("Bottom", "Top",
     * "Back"), so the name is the only signal available.
     */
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
