package app.clawkietalkie

import app.clawkietalkie.protocol.ControlMessage
import app.clawkietalkie.voice.AudioSource
import app.clawkietalkie.voice.SttStartOptions
import app.clawkietalkie.voice.startDaemonStt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MicLifecycleTest {
    private val events = mutableListOf<String>()
    private lateinit var receive: (ControlMessage) -> Unit
    private fun options(fail: Boolean = false) = SttStartOptions(
        sendControl = {
            events += it.t
            if (fail) error("disconnected")
            if (it.t == "stt.start") receive(ControlMessage.parse("""{"t":"stt.ready"}""")!!)
        },
        sendBinary = {},
        addControlListener = { listener ->
            receive = listener
            val detach: () -> Unit = { events += "detach" }
            detach
        },
        isConnected = { true },
        audioSource = object : AudioSource {
            override val kind = "test"
            override fun start(onFrame: (ByteArray) -> Unit) { events += "record" }
            override fun stop() { events += "release" }
        },
    )

    @Test fun releaseBeforeWaitingForTranscript() = runBlocking {
        val stt = startDaemonStt(options())
        val result = async(start = CoroutineStart.UNDISPATCHED) { stt.stop() }
        assertEquals(listOf("record", "stt.start", "release", "stt.audio.done"), events)
        receive(ControlMessage.parse("""{"t":"stt.done","text":"hello"}""")!!)
        assertEquals("hello", result.await())
        assertEquals("detach", events.last())
    }

    @Test fun disconnectWhileStartingReleasesRoute() = runBlocking {
        assertTrue(runCatching { startDaemonStt(options(fail = true)) }.isFailure)
        assertEquals(listOf("record", "stt.start", "release", "detach"), events)
    }

    @Test fun cancelDuringSpeechDropsQueuedFramesAndDoesNotSubmit() = runBlocking {
        lateinit var frame: (ByteArray) -> Unit
        val base = options()
        val handle = startDaemonStt(SttStartOptions(
            sendControl = base.sendControl,
            sendBinary = { events += "audio" },
            addControlListener = base.addControlListener,
            isConnected = base.isConnected,
            audioSource = object : AudioSource {
                override val kind = "test"
                override fun start(onFrame: (ByteArray) -> Unit) { frame = onFrame }
                override fun stop() { events += "release" }
            },
            chunkConfig = app.clawkietalkie.voice.SttChunkConfig(100, 3200),
        ))
        repeat(3) { frame(ByteArray(2048)) } // One batch sent, one frame still queued.
        handle.cancel()
        assertEquals(listOf("stt.start", "audio", "release", "detach", "stt.cancel"), events)
    }

    @Test fun cancellationReleasesRoute() = runBlocking {
        startDaemonStt(options()).cancel()
        assertEquals(listOf("record", "stt.start", "release", "detach", "stt.cancel"), events)
    }

    @Test fun waitsForDaemonAndForwardsBufferedBeginningBeforeSignalingReady() = runBlocking {
        val sentStart = CompletableDeferred<Unit>()
        val first = byteArrayOf(1, 2)
        val sent = mutableListOf<ByteArray>()
        val pending = async {
            startDaemonStt(SttStartOptions(
                sendControl = { if (it.t == "stt.start") sentStart.complete(Unit) },
                sendBinary = { sent += it },
                addControlListener = { listener -> receive = listener; {} },
                isConnected = { true },
                audioSource = object : AudioSource {
                    override val kind = "test"
                    override var activeInput: String? = null
                    override fun start(onFrame: (ByteArray) -> Unit) {
                        onFrame(first)
                        activeInput = "Headset"
                    }
                    override fun stop() { activeInput = null }
                },
            ))
        }
        sentStart.await()
        assertFalse(pending.isCompleted)
        assertTrue(sent.isEmpty())
        receive(ControlMessage.parse("""{"t":"stt.ready"}""")!!)
        val handle = pending.await()
        assertEquals("Headset", handle.activeInput)
        assertArrayEquals(first, sent.single())
        handle.cancel()
        assertNull(handle.activeInput)
    }
}
