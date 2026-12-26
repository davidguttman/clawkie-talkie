package app.clawkietalkie.voice

import android.media.AudioDeviceInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A remembered choice, never an Android port ID (those change on every reconnect). */
@Serializable
data class AudioChoice(val key: String, val label: String, val bluetooth: Boolean = false)

internal fun List<AudioChoice>.normalized() =
    filter { it.key.isNotBlank() && it.label.isNotBlank() }.distinctBy { it.key }

internal fun encodeOrder(order: List<AudioChoice>) = Json.encodeToString(order.normalized())

internal fun decodeOrder(value: String?): List<AudioChoice> =
    if (value == null) emptyList()
    else runCatching { Json.decodeFromString<List<AudioChoice>>(value).normalized() }.getOrDefault(emptyList())

internal fun microphoneChoice(type: Int, name: String, address: String): AudioChoice? {
    val product = name.trim()
    return when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioChoice("phone", "Phone microphone")
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> AudioChoice("wired", "Wired headset")
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
            AudioChoice("usb:" + product.lowercase(), product.ifBlank { "USB microphone" })
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> {
            val identity = address.trim().ifBlank { product }.lowercase()
            AudioChoice("bt:$type:$identity", product.ifBlank { "Bluetooth microphone" }, bluetooth = true)
        }
        else -> null // Exclude call audio, virtual inputs and remote submixes.
    }
}

internal fun outputChoice(type: Int, name: String): AudioChoice? {
    val product = name.trim()
    return when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioChoice("phone", "Phone speaker")
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
            AudioChoice("wired", "Wired headphones")
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
            AudioChoice("usb:" + product.lowercase(), product.ifBlank { "USB audio" })
        // As in Dog Ear, group the same headset's A2DP and LE media ports by name.
        // Don't require Nearby devices access to select a playback device.
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST ->
            AudioChoice("bt:" + product.lowercase(), product.ifBlank { "Bluetooth audio" }, bluetooth = true)
        else -> null
    }
}

/** Missing choices are skipped, not removed. An empty result always means Android Automatic. */
internal fun <T> rankedDevices(order: List<AudioChoice>, devices: List<Pair<AudioChoice, T>>): List<T> =
    order.flatMap { choice -> devices.filter { it.first.key == choice.key }.map { it.second } }

internal fun <T> preferFirst(candidates: List<T>, apply: (T?) -> Boolean) {
    for (device in candidates) if (apply(device)) return
    apply(null)
}
