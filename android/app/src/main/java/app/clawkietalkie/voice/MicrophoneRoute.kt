package app.clawkietalkie.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.SystemClock

/**
 * One PTT turn. Consume the order only forwards: a newly connected higher priority
 * device must not steal an ongoing recording. Reuse the same PCM recorder and STT
 * session if the selected input vanishes.
 */
internal class MicrophoneRoute(
    private val manager: AudioManager,
    private val record: AudioRecord,
    order: List<AudioChoice>,
) : AutoCloseable {
    private val remaining = order.iterator()
    @Volatile var closed = false
        private set
    private var ownsMode = false
    private var ownsCommunication = false
    private var selected: AudioChoice? = null

    /** Called on a capture worker. No wait holds the lock needed to stop the mic. */
    fun startNext(): Boolean {
        while (!closed && remaining.hasNext()) {
            val choice = remaining.next()
            val accepted = runCatching {
                val source = resolve(choice) ?: return@runCatching false
                if (!startRecording(source)) return@runCatching false
                // A successful setPreferredDevice is a request, not a route guarantee.
                val deadline = SystemClock.elapsedRealtime() + 500
                while (!closed && !matches(choice) && SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(20)
                }
                !closed && matches(choice)
            }.getOrDefault(false)
            if (accepted) {
                selected = choice
                return true
            }
            reset()
        }
        selected = null
        return startRecording(null)
    }

    private fun resolve(choice: AudioChoice): AudioDeviceInfo? {
        if (choice.bluetooth && Build.VERSION.SDK_INT >= 31) {
            val sink = AudioRoutes.communicationInputs().firstOrNull { it.first.key == choice.key }?.second
                ?: return null
            synchronized(this) {
                // Never take over another app's call. Only unwind changes we own.
                if (closed || manager.mode != AudioManager.MODE_NORMAL) return null
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                ownsMode = true
                if (!manager.setCommunicationDevice(sink)) return null
                ownsCommunication = true
            }
            // SCO/LE activation is asynchronous. A communication sink is not a
            // recording source: wait for Android to publish the matching input.
            val deadline = SystemClock.elapsedRealtime() + 2_500
            while (!closed && SystemClock.elapsedRealtime() < deadline) {
                if (manager.communicationDevice?.id == sink.id) {
                    input(choice)?.let { return it }
                }
                Thread.sleep(40)
            }
            return null
        }
        return input(choice)
    }

    private fun input(choice: AudioChoice) =
        AudioRoutes.inputs().firstOrNull { it.first.key == choice.key }?.second

    private fun matches(choice: AudioChoice) =
        record.routedDevice?.let { AudioRoutes.inputChoice(it)?.key } == choice.key

    @Synchronized
    private fun startRecording(device: AudioDeviceInfo?): Boolean {
        if (closed) return false
        if (device != null && !record.setPreferredDevice(device)) return false
        if (device == null && record.preferredDevice != null) record.setPreferredDevice(null)
        record.startRecording()
        return record.recordingState == AudioRecord.RECORDSTATE_RECORDING
    }

    /** Drop a frame straddling a device change, then continue on the next preference. */
    fun lostInput(actual: AudioChoice?): Boolean = selected?.let { it.key != actual?.key } ?: false

    fun tryFallback(): Boolean = selected != null && startNext()

    @Synchronized
    fun reset() {
        if (closed) return
        runCatching { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
        runCatching { if (record.preferredDevice != null) record.setPreferredDevice(null) }
        if (ownsCommunication && Build.VERSION.SDK_INT >= 31) runCatching { manager.clearCommunicationDevice() }
        if (ownsMode) runCatching { manager.mode = AudioManager.MODE_NORMAL }
        ownsCommunication = false
        ownsMode = false
    }

    @Synchronized
    override fun close() {
        reset()
        closed = true
    }
}
