package app.clawkietalkie

import app.clawkietalkie.ui.driving.GLYPHS
import app.clawkietalkie.ui.driving.SceneInput
import app.clawkietalkie.ui.driving.layoutScene
import app.clawkietalkie.ui.driving.renderNightDrive
import app.clawkietalkie.voice.DrivingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightDriveSceneTest {
    private val pink = 0xFFFF6EC7.toInt()

    @Test
    fun hisSpeakerLightsOnlyWhenHeMakesSound() {
        val layout = layoutScene(1080, 2400, 420)
        fun speaker(state: DrivingState, muted: Boolean = false): Int {
            val pixels = renderNightDrive(layout, SceneInput(state, pink, 0.5f, muted), 0f, 0f)
            return pixels[(layout.top + 32) * layout.cols + layout.left + 24]
        }
        assertEquals(pink, speaker(DrivingState.AI))
        assertEquals(pink, speaker(DrivingState.THINKING))
        for (quiet in listOf(speaker(DrivingState.THINKING, muted = true), speaker(DrivingState.RECORDING), speaker(DrivingState.IDLE))) {
            assertTrue(quiet != pink)
        }
    }

    @Test
    fun clawkieFitsBetweenTheHeaderAndTheDashboardOnSmallAndLargeScreens() {
        for ((w, h) in listOf(720 to 1280, 1080 to 2400, 2560 to 1600)) {
            val layout = layoutScene(w, h, h / 5)
            assertTrue("$w x $h", layout.left >= 0 && layout.top > 20)
            for (state in DrivingState.entries) {
                val pixels = renderNightDrive(layout, SceneInput(state, pink, 1f, true), 7.3f, 2.1f)
                assertEquals(layout.cols * layout.rows, pixels.size)
                System.getenv("SCENE_DUMP")?.let { dump(it, "$state-$w", layout.cols, layout.rows, pixels) }
            }
        }
    }

    @Test
    fun buttonPicturesAreCentered() {
        for ((name, rows) in GLYPHS) {
            assertEquals(name, 7, rows.size)
            val columns = rows.flatMap { row -> row.indices.filter { row[it] == '#' } }
            assertEquals(name, 6, columns.min() + columns.max())
            assertTrue(name, '#' in rows.first() && '#' in rows.last())
        }
    }

    /** SCENE_DUMP=<dir> writes every state as a .ppm picture, for looking at the scene without a phone. */
    private fun dump(dir: String, name: String, w: Int, h: Int, pixels: IntArray) {
        val body = pixels.joinToString("\n") { "${(it shr 16) and 255} ${(it shr 8) and 255} ${it and 255}" }
        java.io.File(dir, "$name.ppm").writeText("P3\n$w $h\n255\n$body\n")
    }
}
