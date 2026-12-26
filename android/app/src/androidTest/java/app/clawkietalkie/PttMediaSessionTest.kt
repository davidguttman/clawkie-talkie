package app.clawkietalkie

import android.Manifest
import android.media.session.MediaSessionManager
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.clawkietalkie.voice.PttMediaSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class PttMediaSessionTest {
    @Test fun transportAndKeyStopOnlyFinishActiveTurns() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val recording = AtomicBoolean(false)
        val transitions = LinkedBlockingQueue<Boolean>()
        lateinit var ptt: PttMediaSession
        instrumentation.runOnMainSync {
            ptt = PttMediaSession(context, recording::get) {
                recording.set(!recording.get())
                transitions.add(recording.get())
            }
            ptt.activate()
        }
        try {
            // Get the actual framework controller. No notification access or
            // media-control permission is needed by the shipping application.
            val automation = instrumentation.uiAutomation
            automation.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
            val controller = try {
                context.getSystemService(MediaSessionManager::class.java).getActiveSessions(null)
                    .single { it.packageName == context.packageName }
            } finally {
                automation.dropShellPermissionIdentity()
            }
            fun stopKey() {
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP))
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_STOP))
            }

            for (stop in listOf(controller.transportControls::stop, ::stopKey)) {
                controller.transportControls.play()
                assertEquals(true, transitions.poll(2, TimeUnit.SECONDS))
                // Allow longer than the key/transport duplicate suppression window.
                assertNull(transitions.poll(300, TimeUnit.MILLISECONDS))
                stop()
                assertEquals(false, transitions.poll(2, TimeUnit.SECONDS))
                assertNull(transitions.poll(300, TimeUnit.MILLISECONDS))
                stop()
                assertNull("Stop must not restart capture", transitions.poll(300, TimeUnit.MILLISECONDS))
            }
        } finally {
            instrumentation.runOnMainSync { ptt.release() }
        }
    }
}
