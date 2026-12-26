package app.clawkietalkie.voice

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import app.clawkietalkie.storage.Storage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioDeviceState(
    val microphones: List<AudioChoice> = emptyList(),
    val outputs: List<AudioChoice> = emptyList(),
    val availableMicrophones: List<AudioChoice> = emptyList(),
    val availableOutputs: List<AudioChoice> = emptyList(),
    val needsBluetoothPermission: Boolean = false,
)

/** One process-wide device observer, shared by settings and the app's long-lived players. */
object AudioRoutes {
    private lateinit var context: Application
    private lateinit var storage: Storage
    private val manager: AudioManager get() = context.getSystemService(AudioManager::class.java)
    private val current = MutableStateFlow(AudioDeviceState())
    val state = current.asStateFlow()

    // Playback tracks can start and stop on WebRTC, replay or TTS worker threads.
    private val tracks = mutableSetOf<AudioRouting>()
    private var outputs = emptyList<AudioDeviceInfo>()

    @MainThread
    fun init(app: Application, storage: Storage) {
        context = app
        this.storage = storage
        current.value = AudioDeviceState(
            microphones = storage.loadAudioOrder(input = true),
            outputs = storage.loadAudioOrder(input = false),
        )
        refresh()
        manager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refresh()
        }, Handler(Looper.getMainLooper()))
    }

    @MainThread
    fun setMicrophones(order: List<AudioChoice>) {
        storage.saveAudioOrder(input = true, order)
        current.value = current.value.copy(microphones = order.normalized())
    }

    @MainThread
    fun setOutputs(order: List<AudioChoice>) {
        storage.saveAudioOrder(input = false, order)
        current.value = current.value.copy(outputs = order.normalized())
        refresh()
    }

    private fun needsPermission() = Build.VERSION.SDK_INT >= 31 &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

    internal fun inputs() = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        .filter { it.isSource }.mapNotNull { device -> inputChoice(device)?.let { it to device } }

    // A Bluetooth mic may only expose its recording port after the headset starts communication.
    internal fun communicationInputs() =
        if (Build.VERSION.SDK_INT < 31 || needsPermission()) emptyList()
        else runCatching {
            manager.availableCommunicationDevices.mapNotNull { device ->
                inputChoice(device)?.takeIf { it.bluetooth }?.let { it to device }
            }
        }.getOrDefault(emptyList())

    internal fun inputChoice(device: AudioDeviceInfo): AudioChoice? {
        val bluetooth = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= 31 && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        if (bluetooth && needsPermission()) return null
        val address = if (bluetooth && Build.VERSION.SDK_INT >= 28) device.address.orEmpty() else ""
        return microphoneChoice(device.type, device.productName.toString(), address)
    }

    @MainThread
    fun refresh() {
        val devices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.isSink }.mapNotNull { device ->
                outputChoice(device.type, device.productName.toString())?.let { it to device }
            }
        val sources = inputs().filterNot { Build.VERSION.SDK_INT >= 31 && it.first.bluetooth }
        current.value = current.value.copy(
            availableMicrophones = (sources + communicationInputs()).map { it.first }.normalized(),
            availableOutputs = devices.map { it.first }.normalized(),
            needsBluetoothPermission = needsPermission(),
        )
        val next = rankedDevices(current.value.outputs, devices)
        synchronized(tracks) {
            if (outputs.map { it.id } == next.map { it.id }) return
            // Avoid also projecting an explicitly routed stream to Android Auto.
            // Restore Android's default capture policy when falling back to Automatic.
            if (Build.VERSION.SDK_INT >= 29 && next.isEmpty() != outputs.isEmpty()) {
                runCatching {
                    manager.setAllowedCapturePolicy(
                        if (next.isEmpty()) AudioAttributes.ALLOW_CAPTURE_BY_ALL else AudioAttributes.ALLOW_CAPTURE_BY_NONE,
                    )
                }
            }
            outputs = next
            tracks.forEach(::applyOutput)
        }
        HoldMusic.routeOutput(next.firstOrNull())
    }

    internal fun preferredOutput(): AudioDeviceInfo? = synchronized(tracks) { outputs.firstOrNull() }

    private fun applyOutput(track: AudioRouting) {
        preferFirst(outputs) { device -> runCatching { track.setPreferredDevice(device) }.getOrDefault(false) }
    }

    internal fun attach(track: AudioRouting) = synchronized(tracks) {
        tracks.add(track)
        if (outputs.isNotEmpty()) applyOutput(track)
    }

    internal fun detach(track: AudioRouting) {
        synchronized(tracks) { tracks.remove(track) }
    }
}
