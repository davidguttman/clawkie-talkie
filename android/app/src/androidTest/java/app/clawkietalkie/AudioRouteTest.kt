package app.clawkietalkie

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.clawkietalkie.voice.AudioChoice
import app.clawkietalkie.voice.AudioRoutes
import app.clawkietalkie.voice.MicAudio
import app.clawkietalkie.voice.MicAudioSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Run on a test emulator. Grant RECORD_AUDIO first for the real capture test. */
@RunWith(AndroidJUnit4::class)
class AudioRouteTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as ClawkieApp
    private val missing = AudioChoice("usb:absent", "Disconnected USB")

    @Test fun activePlaybackFollowsPriorityAndClearsOnAutomatic() {
        val before = AudioRoutes.state.value
        val speaker = before.availableOutputs.first { it.key == "phone" }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(48000).build()
        try {
            AudioRoutes.attach(track)
            instrumentation.runOnMainSync { AudioRoutes.setOutputs(listOf(missing, speaker)) }
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, track.preferredDevice?.type)
            assertEquals(listOf(missing, speaker), app.storage.loadAudioOrder(input = false))
            instrumentation.runOnMainSync { AudioRoutes.setOutputs(listOf(missing)) }
            assertNull(track.preferredDevice)
            assertEquals(before.microphones, AudioRoutes.state.value.microphones)
        } finally {
            AudioRoutes.detach(track)
            track.release()
            instrumentation.runOnMainSync { AudioRoutes.setOutputs(before.outputs) }
        }
    }

    @Test fun captureUsesNextConnectedInputAndResetsWarmRecorder() {
        assumeTrue(MicAudio.hasPermission(app))
        val before = AudioRoutes.state.value
        val mic = before.availableMicrophones.first { it.key == "phone" }
        ActivityScenario.launch(MainActivity::class.java).use {
            val source = MicAudioSource(app)
            try {
                instrumentation.runOnMainSync { AudioRoutes.setMicrophones(listOf(missing, mic)) }
                val frames = CountDownLatch(2)
                assertNull(source.activeInput)
                source.start { frames.countDown() }
                assertTrue("Timed out waiting for PCM", frames.await(5, TimeUnit.SECONDS))
                assertEquals(mic.label, source.activeInput)
                val recorder = MicAudio.acquire(app)
                assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, recorder.routedDevice?.type)
                assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, recorder.preferredDevice?.type)
                source.stop()
                assertNull(source.activeInput)
                assertNull(recorder.preferredDevice)
                assertEquals(AudioRecord.RECORDSTATE_STOPPED, recorder.recordingState)
                assertEquals(before.outputs, AudioRoutes.state.value.outputs)
            } finally {
                source.stop()
                instrumentation.runOnMainSync { AudioRoutes.setMicrophones(before.microphones) }
            }
        }
    }
}
