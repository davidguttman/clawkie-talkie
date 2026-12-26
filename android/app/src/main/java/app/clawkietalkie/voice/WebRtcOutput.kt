package app.clawkietalkie.voice

import android.media.AudioTrack
import android.util.Log
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * stream-webrtc-android 1.3.8 exposes a preferred input but no output setter.
 * Bind the real playout track at startup, before the first samples are written.
 * WebRTC retains ownership (including mute, stop and release). These are library
 * fields, not hidden Android APIs; proguard-rules.pro keeps org.webrtc intact.
 */
internal class WebRtcOutput : JavaAudioDeviceModule.AudioTrackStateCallback {
    lateinit var module: JavaAudioDeviceModule
    private var track: AudioTrack? = null

    override fun onWebRtcAudioTrackStart() {
        onWebRtcAudioTrackStop()
        track = runCatching {
            val output = JavaAudioDeviceModule::class.java.getDeclaredField("audioOutput")
                .apply { isAccessible = true }.get(module)
            output.javaClass.getDeclaredField("audioTrack")
                .apply { isAccessible = true }.get(output) as AudioTrack
        }.onFailure {
            Log.w("WebRtcOutput", "WebRTC playout unavailable for routing; using Android Automatic", it)
        }.getOrNull()
        track?.let(AudioRoutes::attach)
    }

    override fun onWebRtcAudioTrackStop() {
        track?.let(AudioRoutes::detach)
        track = null
    }
}
