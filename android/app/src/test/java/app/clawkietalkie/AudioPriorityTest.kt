package app.clawkietalkie

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import app.clawkietalkie.voice.AudioChoice
import app.clawkietalkie.voice.decodeOrder
import app.clawkietalkie.voice.encodeOrder
import app.clawkietalkie.voice.microphoneChoice
import app.clawkietalkie.voice.outputChoice
import app.clawkietalkie.voice.preferFirst
import app.clawkietalkie.voice.rankedDevices
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.audio.JavaAudioDeviceModule

class AudioPriorityTest {
    private val phone = outputChoice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Pixel")!!
    private val headset = outputChoice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Jess’s buds")!!
    private val wired = outputChoice(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "")!!

    @Test fun rememberedOrderSurvivesDisconnectAndRebindsNewPortIds() {
        val order = listOf(headset, wired, phone)
        val live = listOf(phone to 1, wired to 2)
        assertEquals(listOf(2, 1), rankedDevices(order, live))
        val reconnected = outputChoice(AudioDeviceInfo.TYPE_BLE_HEADSET, "Jess’s buds")!!
        assertEquals(listOf(39, 2, 1), rankedDevices(order, live + (reconnected to 39)))
        assertEquals(listOf(1, 2), rankedDevices(order.reversed(), live))
        assertEquals(emptyList<Int>(), rankedDevices(emptyList(), live))
    }

    @Test fun rejectionTriesNextThenClearsStalePreference() {
        val attempts = mutableListOf<Int?>()
        preferFirst(listOf(3, 5, 9)) { attempts.add(it); it == 5 }
        assertEquals(listOf(3, 5), attempts)
        attempts.clear()
        preferFirst(listOf(3, 5)) { attempts.add(it); false }
        assertEquals(listOf(3, 5, null), attempts)
        attempts.clear()
        preferFirst(emptyList<Int>()) { attempts.add(it) }
        assertEquals(listOf(null), attempts)
    }

    @Test fun roundTripKeepsLabelsDeduplicatesAndDefaultsToAutomatic() {
        val usb = AudioChoice("usb:|", "USB \"A\" | 1")
        val saved = encodeOrder(listOf(usb, headset, usb, phone, AudioChoice("", "invalid")))
        assertEquals(listOf(usb, headset, phone), decodeOrder(saved))
        assertTrue(decodeOrder(null).isEmpty())
        assertTrue(decodeOrder("bad json").isEmpty())
        assertTrue(decodeOrder("[]").isEmpty())
    }

    @Test fun microphoneMatchesByStableAddressNotDisplayNameOrOtherSameNameHeadsets() {
        val type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        val mic = microphoneChoice(type, "Car", "AA:BB")!!
        assertTrue(mic.bluetooth)
        assertEquals(mic.key, microphoneChoice(type, "Car audio", "aa:bb")!!.key)
        assertNotEquals(mic.key, microphoneChoice(type, "Car", "00:11")!!.key)
        assertNull(microphoneChoice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Car", ""))
        assertNull(outputChoice(type, "Car"))
        assertNull(outputChoice(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, "Projection"))
        assertNull(microphoneChoice(AudioDeviceInfo.TYPE_TELEPHONY, "Call", ""))
    }

    @Test fun webrtcUpgradeMustStillExposePlatformPlayoutTrack() {
        val output = JavaAudioDeviceModule::class.java.getDeclaredField("audioOutput")
        assertEquals(AudioTrack::class.java, output.type.getDeclaredField("audioTrack").type)
    }
}
