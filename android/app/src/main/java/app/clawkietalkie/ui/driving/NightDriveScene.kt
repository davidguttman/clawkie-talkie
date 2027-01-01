package app.clawkietalkie.ui.driving

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.clawkietalkie.voice.DrivingState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The talk screen's world: Clawkie on the dashboard, the highway ahead. Mirror of the web client's
// NightDriveScene.tsx: one grid of square cells, parked when idle, driving while the conversation is live.

private const val SPRITE_W = 49
private const val SPRITE_VISIBLE = 50
private const val SPEAKER_X = 24
private const val SPEAKER_Y = 33
private const val INK = 0xFF1A0D2E.toInt()
private const val ROAD_LINE = 0xFF6B4FA0.toInt()
private const val DARK_RED = 0xFFA3000C.toInt()
private const val POLE = 0xFF341A5C.toInt()

data class SceneLayout(val cell: Int, val cols: Int, val rows: Int, val left: Int, val top: Int, val dash: Int)

fun layoutScene(width: Int, height: Int, dashPx: Int): SceneLayout {
    val cell = max(3, min(width / 70, height / 150))
    val cols = ceil(width / cell.toFloat()).toInt()
    val dash = (height - dashPx) / cell
    return SceneLayout(
        cell = cell,
        cols = cols,
        rows = ceil(height / cell.toFloat()).toInt(),
        left = ((cols - SPRITE_W) / 2f).roundToInt(),
        top = dash - SPRITE_VISIBLE,
        dash = dash,
    )
}

data class SceneInput(
    val state: DrivingState,
    val color: Int,
    val level: Float,
    val muted: Boolean,
    /** Something went wrong: red antenna, sad eyes, and an exclamation mark on his speaker. */
    val trouble: Boolean = false,
)

private val SUNSET = listOf(
    0xFF1C0A33 to 7, 0xFF330B4D to 5, 0xFF5C0F6B to 4, 0xFF96197A to 3, 0xFFCF3A86 to 2, 0xFFE8A33A to 1,
)

/** The pictures on the talk key: 7 by 7, each reaching both sides, so they always center. Same as the web client. */
internal val GLYPHS = mapOf(
    "trouble" to listOf("..###..", "..###..", "..###..", "..###..", ".......", "..###..", "..###.."),
    "mic" to listOf("..###..", "..###..", "#.###.#", "#.....#", ".#####.", "...#...", ".#####."),
    "stop" to listOf("#######", "#######", "#######", "#######", "#######", "#######", "#######"),
    "note" to listOf(".######", ".######", ".#....#", ".#....#", ".#....#", "##...##", "##...##"),
    "muted" to listOf("#.#####", ".#.####", "..#...#", ".#.#..#", ".#..#.#", "##...#.", "##....#"),
)

private val ROLL = listOf(-1 to 0, 0 to -1, 1 to -1, 0 to 1)

/** A small grid of ARGB pixels to draw a scene on. */
internal class PixelGrid(val cols: Int, val rows: Int) {
    val pixels = IntArray(cols * rows)

    fun px(x: Number, y: Number, w: Number, h: Number, c: Int) {
        val x0 = x.toFloat().roundToInt()
        val y0 = y.toFloat().roundToInt()
        val x1 = min(cols, x0 + w.toFloat().roundToInt())
        val y1 = min(rows, y0 + h.toFloat().roundToInt())
        for (row in max(0, y0) until y1) for (col in max(0, x0) until x1) pixels[row * cols + col] = c
    }
}

internal fun PixelGrid.drawSky(horizon: Int) {
    px(0, 0, cols, rows, 0xFF0B0518.toInt())
    for (i in 0 until 26) {
        px((i * 37 + 11) % cols, (i * 23 + 5) % max(1, horizon - 24), 1, 1, if (i % 4 != 0) 0xFF2B1A4A.toInt() else 0xFF4A3270.toInt())
    }
    var y = horizon - SUNSET.sumOf { it.second }
    for ((c, h) in SUNSET) {
        px(0, y, cols, h, c.toInt())
        y += h
    }
    for (x in 0 until cols) {
        val peak = (3 + 4 * abs(((x + 9) % 26) / 13f - 1) + if ((x * 7) % 3 == 0) 1 else 0).roundToInt()
        px(x, horizon - peak, 1, peak, 0xFF170A2B.toInt())
    }
    px(0, horizon, cols, rows - horizon, 0xFF12081F.toInt())
}

internal class ClawkiePose(
    val antenna: Int = 0xFF5FFBF1.toInt(),
    val look: Pair<Int, Int> = 0 to 0,
    val sad: Boolean = false,
    val blink: Boolean = false,
    /** How far his claws are raised, in pixels. */
    val lift: Int = 0,
)

internal fun PixelGrid.drawClawkie(left: Int, top: Int, pose: ClawkiePose) {
    CLAWKIE_ROWS.forEachIndexed { j, line ->
        line.forEachIndexed { i, c ->
            if (c == '.') return@forEachIndexed
            val claw = j in 6..25 && (if (i < 15) !(j < 15 && i > 10) else i > 34 && !(j < 15 && i < 38))
            val lift = if (claw) pose.lift else 0
            val fill = when (c) {
                '#' -> INK
                'r' -> 0xFFF0201F.toInt()
                'd' -> DARK_RED
                'w' -> 0xFFFFFFFF.toInt()
                else -> pose.antenna
            }
            px(left + i, top + j - lift, 1, 1 + if (j > 22) lift else 0, fill)
        }
    }
    for (eye in intArrayOf(20, 27)) {
        if (pose.blink) px(left + eye - 2, top + 16, 5, 3, DARK_RED)
        else px(left + eye + pose.look.first, top + 17 + pose.look.second, 2, 3, INK)
    }
    if (pose.sad) {
        // heavy lids, lower at the outside
        px(left + 17, top + 15, 7, 2, DARK_RED)
        px(left + 25, top + 15, 7, 2, DARK_RED)
        px(left + 16, top + 17, 3, 1, DARK_RED)
        px(left + 30, top + 17, 3, 1, DARK_RED)
    }
}

/** His chest is a loudspeaker: it moves and lights up when he talks or plays hold music, and is dark when he is quiet. */
internal fun PixelGrid.drawSpeaker(left: Int, top: Int, color: Int?, level: Float = 0f, t: Float = 0f, mark: Int? = null) {
    val cx = left + SPEAKER_X
    val cy = top + SPEAKER_Y
    val loud = if (color != null) min(1f, 0.25f + level) * (0.45f + 0.55f * abs(sin(t * 9))) else 0f
    for (dy in -9..9) for (dx in -9..9) {
        val d = hypot(dx.toFloat(), dy.toFloat())
        if (d > 9.4f) continue
        val reach = 1.5f + loud * 6.5f * (0.6f + 0.4f * sin(t * 7 + dy * 1.3f))
        val c = when {
            d > 8.4f -> INK
            d > 7.2f && dx + dy < -4 -> 0xFF9A84C9.toInt()
            d > 7.2f && dx + dy > 5 -> 0xFF33205C.toInt()
            d > 7.2f -> 0xFF5F4596.toInt()
            (dy + 10) % 2 != 1 -> 0xFF08040F.toInt()
            color != null && abs(dx) <= reach -> color
            else -> 0xFF3C2A5E.toInt()
        }
        px(cx + dx, cy + dy, 1, 1, c)
    }
    if (mark == null) return
    GLYPHS.getValue("trouble").forEachIndexed { y, row ->
        row.forEachIndexed { x, c -> if (c == '#') px(cx - 3 + x, cy - 3 + y, 1, 1, mark) }
    }
}

/** Draws one frame as ARGB pixels, one per cell. Pure, so unit tests can look at it. */
fun renderNightDrive(layout: SceneLayout, input: SceneInput, t: Float, road: Float): IntArray {
    val (_, cols, rows, left, top, dash) = layout
    val grid = PixelGrid(cols, rows)
    val state = input.state
    val color = input.color
    val live = state != DrivingState.IDLE
    val horizon = top + 27

    grid.drawSky(horizon)

    val mid = cols / 2f
    val depth = dash - horizon
    for (row in 0 until depth) {
        val near = (row + 1) / depth.toFloat()
        val half = 1 + near * cols * 0.62f
        grid.px(mid - half, horizon + row, half * 2, 1, 0xFF1B0F2E.toInt())
        val edge = max(1f, near * 3)
        grid.px(mid - half, horizon + row, edge, 1, ROAD_LINE)
        grid.px(mid + half - edge, horizon + row, edge, 1, ROAD_LINE)
    }
    for (i in 0 until 3) {
        val z = ((i / 3f + road * 0.25f) % 1f).pow(2.2f)
        val h = 4 + z * 46
        val off = 3 + z * cols * 0.72f
        val foot = horizon + z * depth
        val w = max(1f, z * 2.5f)
        for (side in intArrayOf(-1, 1)) {
            grid.px(mid + side * off, foot - h, w, h, POLE)
            grid.px(mid + side * off - z * 4, foot - h + 2, w + z * 8, max(1f, z * 2), POLE)
        }
    }

    // waves: cyan leaves the antenna while the agent talks, pink comes in while you do
    if (state == DrivingState.AI || state == DrivingState.RECORDING) {
        val beat = floor(t * 5).toInt() % 4
        val reach = 1 + (min(1f, input.level * 1.6f) * 3).roundToInt()
        for (ring in 0 until reach) {
            if (ring == (if (state == DrivingState.AI) (beat + 3) % 4 else 3 - beat)) continue
            val r = 5 + ring * 4
            for (dy in -r..r) {
                if (abs(dy) > min(r * 0.68f, 6f)) continue
                val dx = sqrt((r * r - dy * dy).toFloat()).roundToInt()
                grid.px(left + 24 + dx, top + 1 + dy, 1, 1, color)
                grid.px(left + 24 - dx, top + 1 + dy, 1, 1, color)
            }
        }
    }

    val trouble = input.trouble
    val look = when {
        trouble || state == DrivingState.RECORDING -> 0 to 1 // looking at you
        state == DrivingState.AI -> 0 to -1 // reading the words above
        state == DrivingState.THINKING -> ROLL[floor(t * 2).toInt() % 4]
        else -> 0 to 0
    }
    grid.drawClawkie(
        left,
        top,
        ClawkiePose(
            antenna = if (live || trouble) color else 0xFF5FFBF1.toInt(),
            look = look,
            sad = trouble,
            blink = !live && t % 5 > 4.8f,
            lift = if (live && state != DrivingState.THINKING) floor(t * 4).toInt() % 2 else 0,
        ),
    )
    val sounding = state == DrivingState.AI || (state == DrivingState.THINKING && !input.muted)
    grid.drawSpeaker(
        left,
        top,
        color = if (sounding) color else null,
        level = if (state == DrivingState.AI) input.level else 0.3f,
        t = t,
        mark = if (trouble) color else null,
    )

    // the dashboard covers his tail
    grid.px(0, dash, cols, rows - dash, INK)
    grid.px(0, dash, cols, 1, if (live || trouble) color else ROAD_LINE)
    grid.px(0, dash + 1, cols, 1, 0xFF08040F.toInt())
    return grid.pixels
}

@Composable
fun NightDriveScene(
    layout: SceneLayout,
    state: DrivingState,
    color: Color,
    level: Float,
    muted: Boolean,
    modifier: Modifier = Modifier,
    trouble: Boolean = false,
) {
    val input by rememberUpdatedState(SceneInput(state, color.toArgb(), level, muted, trouble))
    val resolver = LocalContext.current.contentResolver
    val still = remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(layout) {
        val started = System.nanoTime()
        fun seconds() = (System.nanoTime() - started) / 1e9f
        var last = 0f
        var driven = 0f
        while (true) {
            val now = input
            val t = seconds()
            if (!still && now.state != DrivingState.IDLE) driven += t - last
            last = t
            val pixels = renderNightDrive(layout, now, if (still) 0f else t, driven)
            frame = android.graphics.Bitmap
                .createBitmap(pixels, layout.cols, layout.rows, android.graphics.Bitmap.Config.ARGB_8888)
                .asImageBitmap()
            // 10 frames a second suits the pixels and is easy on the battery, but a new state shows at once.
            withTimeoutOrNull(100) { snapshotFlow { input }.first { it.state != now.state } }
        }
    }

    Canvas(modifier) {
        frame?.let {
            drawImage(
                image = it,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(it.width * layout.cell, it.height * layout.cell),
                filterQuality = FilterQuality.None,
            )
        }
    }
}
