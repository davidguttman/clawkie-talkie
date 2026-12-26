package app.clawkietalkie.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

// Audio-source boundary for daemon STT. Mirror of the web client's
// `src/voice/audioSource.ts`: PCM16LE mono 16 kHz frames of 1024 samples
// (~64 ms). The underlying recorder is acquired once and reused across PTT
// turns (the web client keeps the MediaStream alive between turns so the
// browser doesn't re-prompt; here it avoids repeated AudioRecord startup
// latency and keeps the analyser warm). Only the per-turn reader is created
// and torn down on each start/stop.

const val SAMPLE_RATE = 16000
const val MIC_BUFFER_SIZE = 1024
const val MIC_FRAME_DURATION_MS = MIC_BUFFER_SIZE * 1000.0 / SAMPLE_RATE

class MicPermissionError(cause: Throwable? = null) : Exception("mic_denied", cause)

interface AudioSource {
    val kind: String
    /** Null while waiting for valid PCM, including while changing routes. */
    val activeInput: String? get() = null
    @Throws(Exception::class)
    fun start(onFrame: (ByteArray) -> Unit)
    fun resume() {}
    fun stop()
}

object MicAudio {
    private var cachedRecord: AudioRecord? = null
    private val latestMicBands = java.util.concurrent.atomic.AtomicReference<DoubleArray?>(null)
    @Volatile private var capturing = false
    private var activeRoute: MicrophoneRoute? = null

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @Synchronized
    @Throws(MicPermissionError::class)
    fun acquire(context: Context): AudioRecord {
        val existing = cachedRecord
        if (existing != null && existing.state == AudioRecord.STATE_INITIALIZED) return existing
        if (!hasPermission(context)) throw MicPermissionError()
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer, MIC_BUFFER_SIZE * 2 * 4),
            )
        } catch (err: SecurityException) {
            throw MicPermissionError(err)
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw MicPermissionError()
        }
        cachedRecord = record
        return record
    }

    @Synchronized
    internal fun beginCapture(context: Context, record: AudioRecord): MicrophoneRoute {
        activeRoute?.close()
        return MicrophoneRoute(
            context.getSystemService(AudioManager::class.java), record, AudioRoutes.state.value.microphones,
        ).also { activeRoute = it }
    }

    /** Stop the shared recorder only if [token] still owns the capture. */
    @Synchronized
    internal fun stopCapture(token: MicrophoneRoute, discard: Boolean = false) {
        if (token !== activeRoute) return
        token.close()
        activeRoute = null
        setCapturing(false)
        if (discard) release()
    }

    /** Latest mic band intensities for the visualizer (analyser equivalent). */
    fun activeMicBands(): DoubleArray? = if (capturing) latestMicBands.get() else null

    internal fun publishMicBands(bands: DoubleArray?) {
        latestMicBands.set(bands)
    }

    internal fun setCapturing(value: Boolean) {
        capturing = value
        if (!value) latestMicBands.set(null)
    }

    /**
     * Deliberate teardown for app shutdown / cancel. Releases the underlying
     * recorder, which is what clears the OS mic-in-use indicator.
     */
    @Synchronized
    fun release() {
        activeRoute?.close()
        activeRoute = null
        val record = cachedRecord
        cachedRecord = null
        capturing = false
        latestMicBands.set(null)
        if (record != null) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }
}

/**
 * Deterministic fixture source backed by a fetchable PCM/WAV asset, selected
 * by the `audio-fixture` query param on a handoff link. Fetches and decodes
 * on start but defers emission to resume() so the audio is paced in real
 * time from stt.ready (mirror of `createFixtureAudioSource`).
 */
class FixtureAudioSource(private val url: String) : AudioSource {
    override val kind = "fixture"
    @Volatile override var activeInput: String? = null
        private set

    private val fixtureFrameMs = 100L
    private val fixtureFrameBytes = (fixtureFrameMs * SAMPLE_RATE * 2 / 1000).toInt()

    @Volatile private var pcm: ByteArray? = null
    @Volatile private var stopped = false
    @Volatile private var onFrame: ((ByteArray) -> Unit)? = null
    private var thread: Thread? = null

    override fun start(onFrame: (ByteArray) -> Unit) {
        this.onFrame = onFrame
        val client = okhttp3.OkHttpClient()
        val request = okhttp3.Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception("fixture_fetch_${response.code}")
            pcm = parseFixture(response.body?.bytes() ?: ByteArray(0))
        }
    }

    override fun resume() {
        val data = pcm ?: return
        val callback = onFrame ?: return
        if (stopped) return
        val runner = Thread {
            var offset = 0
            while (!stopped && offset < data.size) {
                val end = minOf(offset + fixtureFrameBytes, data.size)
                callback(data.copyOfRange(offset, end))
                activeInput = "Test audio"
                offset = end
                // Fixture exhausted → stop emitting; do NOT loop or pad with
                // silence (silence tails can finalize empty transcripts).
                if (offset >= data.size) break
                try {
                    Thread.sleep(fixtureFrameMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        thread = runner.also {
            it.isDaemon = true
            it.start()
        }
    }

    override fun stop() {
        stopped = true
        thread?.interrupt()
        thread = null
        onFrame = null
    }

    companion object {
        /**
         * WAV parser: return the contents of the `data` chunk as raw bytes.
         * Inputs that don't start with RIFF are treated as raw PCM16LE.
         * Chunk sizes are unsigned 32-bit and may be the streaming-WAV
         * sentinel 0x7FFFFFFF / 0xFFFFFFFF — use Long math and clamp to the
         * buffer (the web's ArrayBuffer.slice clamps the same way).
         */
        fun parseFixture(buffer: ByteArray): ByteArray {
            if (buffer.size < 12) return buffer
            val isRiff = buffer[0] == 'R'.code.toByte() && buffer[1] == 'I'.code.toByte() &&
                buffer[2] == 'F'.code.toByte() && buffer[3] == 'F'.code.toByte() &&
                buffer[8] == 'W'.code.toByte() && buffer[9] == 'A'.code.toByte() &&
                buffer[10] == 'V'.code.toByte() && buffer[11] == 'E'.code.toByte()
            if (!isRiff) return buffer
            var offset = 12L
            while (offset + 8 <= buffer.size) {
                val base = offset.toInt()
                val chunkId = String(buffer, base, 4, Charsets.US_ASCII)
                val chunkSize = (((buffer[base + 4].toLong() and 0xff)) or
                    ((buffer[base + 5].toLong() and 0xff) shl 8) or
                    ((buffer[base + 6].toLong() and 0xff) shl 16) or
                    ((buffer[base + 7].toLong() and 0xff) shl 24))
                if (chunkId == "data") {
                    val start = offset + 8
                    val end = minOf(start + chunkSize, buffer.size.toLong())
                    if (end <= start) return ByteArray(0)
                    return buffer.copyOfRange(start.toInt(), end.toInt())
                }
                offset += 8 + chunkSize
            }
            throw Exception("no_data_chunk_in_wav")
        }
    }
}

class MicAudioSource(
    private val context: Context,
    private val onFailure: () -> Unit = {},
) : AudioSource {
    override val kind = "mic"
    @Volatile override var activeInput: String? = null
        private set

    private val stopped = AtomicBoolean(false)
    private var thread: Thread? = null
    @Volatile private var captureToken: MicrophoneRoute? = null

    @Throws(MicPermissionError::class)
    override fun start(onFrame: (ByteArray) -> Unit) {
        if (stopped.get()) return
        val record = MicAudio.acquire(context)
        val route = MicAudio.beginCapture(context, record)
        captureToken = route
        try {
            if (stopped.get() || !route.startNext()) throw MicPermissionError()
        } catch (err: Exception) {
            MicAudio.stopCapture(route, discard = !stopped.get())
            if (err is SecurityException) throw MicPermissionError(err)
            throw Exception("mic_unavailable", err)
        }
        MicAudio.setCapturing(true)
        fun readFrames() {
            val frame = ByteArray(MIC_BUFFER_SIZE * 2)
            var lastRead = SystemClock.elapsedRealtime()
            capture@ while (!stopped.get() && !route.closed) {
                var offset = 0
                while (offset < frame.size && !stopped.get() && !route.closed) {
                    val read = record.read(frame, offset, frame.size - offset, AudioRecord.READ_NON_BLOCKING)
                    if (stopped.get() || route.closed) return
                    val now = SystemClock.elapsedRealtime()
                    if (read == AudioRecord.ERROR_DEAD_OBJECT) return
                    if (read < 0 || now - lastRead > 2000) {
                        activeInput = null
                        route.reset()
                        if (!route.tryFallback()) return
                        lastRead = SystemClock.elapsedRealtime()
                        continue@capture
                    }
                    if (read == 0) {
                        Thread.sleep(10)
                        continue
                    }
                    lastRead = now
                    offset += read
                }
                if (stopped.get() || route.closed) return
                val device = record.routedDevice
                val actual = device?.let(AudioRoutes::inputChoice)
                if (route.lostInput(actual)) {
                    activeInput = null
                    route.reset()
                    if (!route.tryFallback()) return
                    lastRead = SystemClock.elapsedRealtime()
                    continue
                }
                if (device == null || (android.os.Build.VERSION.SDK_INT >= 29 &&
                        record.activeRecordingConfiguration?.isClientSilenced == true)
                ) {
                    activeInput = null
                    continue
                }
                onFrame(frame.copyOf())
                activeInput = actual?.label ?: "Android Automatic"
            }
        }
        thread = Thread({
            try {
                readFrames()
            } catch (_: InterruptedException) {
                // Normal stop while waiting for the next frame.
            } catch (_: RuntimeException) {
                // A driver can become unavailable between the route check and read.
            } finally {
                activeInput = null
                val failed = !stopped.get() && !route.closed
                MicAudio.stopCapture(route, discard = failed)
                if (failed) onFailure()
            }
        }, "mic-frames").also {
            it.isDaemon = true
            it.start()
        }
    }

    override fun stop() {
        // Stop only the per-turn reader. Leave the cached recorder alive so
        // the next PTT starts instantly (mirrors the web client keeping the
        // mic stream warm between turns). The ownership token ensures a
        // stale deferred stop can't halt a newer turn's recording.
        if (!stopped.compareAndSet(false, true)) return
        activeInput = null
        thread?.interrupt()
        thread = null
        captureToken?.let { MicAudio.stopCapture(it) }
    }
}
