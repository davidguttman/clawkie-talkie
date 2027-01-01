package app.clawkietalkie.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clawkietalkie.ui.driving.ClawkiePose
import app.clawkietalkie.ui.driving.PixelGrid
import app.clawkietalkie.ui.driving.drawClawkie
import app.clawkietalkie.ui.driving.drawSky
import app.clawkietalkie.ui.driving.drawSpeaker
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// Every screen that isn't the talk screen: Clawkie peeks over the top of the list, his antenna is the
// connection light, and the keys sit on the dashboard below. Mirror of the web client's PeekScreen.tsx.

enum class PeekTone(val color: Color) { OK(Hifi.ai), BUSY(Hifi.think), BAD(Color(0xFFFF5A5A)) }

private const val PEEK_ROWS = 36
private val PEEK_HEIGHT = 144.dp
private val NARROW_COLUMN = 760.dp

@Composable
private fun PeekArt(tone: PeekTone, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val cell = max(1, constraints.maxHeight / PEEK_ROWS)
        val cols = max(60, ceil(constraints.maxWidth / cell.toFloat()).toInt())
        var frame by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(cols, tone) {
            val started = System.nanoTime()
            while (true) {
                val t = (System.nanoTime() - started) / 1e9f
                val lit = tone != PeekTone.BUSY || (t * 2.5f).toInt() % 2 == 0
                val grid = PixelGrid(cols, PEEK_ROWS)
                val left = min(cols - 50, cols / 2 + 46)
                grid.drawSky(30)
                grid.drawClawkie(
                    left,
                    3,
                    ClawkiePose(
                        antenna = if (lit) tone.color.toArgb() else 0xFF3C2A5E.toInt(),
                        look = if (tone == PeekTone.BAD) 0 to 1 else -1 to 1,
                        sad = tone == PeekTone.BAD,
                        blink = t % 5 > 4.8f,
                    ),
                )
                grid.drawSpeaker(left, 3, color = null)
                frame = Bitmap.createBitmap(grid.pixels, cols, PEEK_ROWS, Bitmap.Config.ARGB_8888).asImageBitmap()
                delay(200)
            }
        }
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            frame?.let {
                drawImage(it, dstSize = IntSize(it.width * cell, it.height * cell), filterQuality = FilterQuality.None)
            }
        }
    }
}

@Composable
fun PeekScreen(
    title: String,
    modifier: Modifier = Modifier,
    status: String? = null,
    tone: PeekTone = PeekTone.OK,
    onBack: (() -> Unit)? = null,
    keys: (@Composable RowScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxSize().background(Hifi.bg), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(PEEK_HEIGHT), contentAlignment = Alignment.TopCenter) {
            PeekArt(tone, Modifier.fillMaxSize())
            Box(Modifier.widthIn(max = NARROW_COLUMN).fillMaxSize().padding(start = 16.dp, bottom = 14.dp)) {
                if (onBack != null) {
                    Box(
                        modifier = Modifier
                            .offset(x = (-8).dp)
                            .size(48.dp)
                            .semantics { contentDescription = "Back" }
                            .clickable(role = Role.Button) { onBack() },
                        contentAlignment = Alignment.Center,
                    ) { PixelPicture(BACK_ARROW, Hifi.ink, Modifier.size(24.dp)) }
                }
                Column(Modifier.align(Alignment.BottomStart).widthIn(max = 196.dp)) {
                    Text(
                        title,
                        style = TextStyle(
                            fontFamily = Hifi.mono,
                            fontSize = 29.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Bold,
                            color = Hifi.ink,
                            shadow = Shadow(Hifi.surface, Offset(8f, 8f)),
                        ),
                        modifier = Modifier.semantics { heading() },
                    )
                    if (status != null) {
                        Text(
                            status,
                            fontFamily = Hifi.mono,
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tone.color,
                            modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).widthIn(max = NARROW_COLUMN).fillMaxWidth(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
        if (keys != null) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(Hifi.strokeStrong))
            Box(Modifier.fillMaxWidth().background(Hifi.surface), contentAlignment = Alignment.Center) {
                Row(
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    content = keys,
                )
            }
        }
    }
}

/** A hard-edged key: lit top, and a lip along the bottom. Pink when it is the main thing to do, yellow when it is on. */
@Composable
fun PixelKey(
    label: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    go: Boolean = false,
    on: Boolean = false,
) {
    val enabled = onClick != null
    val face = if (on) Hifi.think else if (go && enabled) Color(0xFFFF6EC7) else Hifi.surface2
    val lit = if (on) Color.White else if (go && enabled) Color(0xFFFFC0E6) else Color(0xFF4B2F7D)
    val lip = if (on) Color(0xFFB3A93A) else if (go && enabled) Color(0xFFD0308F) else Color(0xFF150A26)
    Box(
        modifier = modifier
            .height(58.dp)
            .drawBehind {
                val edge = 3.dp.toPx()
                val inner = Size(size.width - edge * 2, size.height - edge * 2)
                drawRect(Hifi.bg)
                drawRect(face, Offset(edge, edge), inner)
                drawRect(lit, Offset(edge, edge), Size(inner.width, edge))
                drawRect(lip, Offset(edge, size.height - edge * 3), Size(inner.width, edge * 2))
            }
            .clickable(enabled = enabled, role = Role.Button) { onClick?.invoke() }
            .padding(start = 8.dp, end = 8.dp, bottom = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontFamily = Hifi.mono,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            color = if (!enabled) Hifi.ink4 else if (go || on) Hifi.surface else Hifi.ink,
        )
    }
}

/** One thing to open. */
@Composable
fun PeekRow(
    title: String,
    onClick: () -> Unit,
    star: Boolean = false,
    meta: List<String> = emptyList(),
    text: String? = null,
    titleLines: Int = 1,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Hifi.surface)
            .border(3.dp, Hifi.stroke, RectangleShape)
            .clickable(role = Role.Button) { onClick() }
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            buildAnnotatedString {
                if (star) withStyle(SpanStyle(color = Hifi.think)) { append("★ ") }
                append(title)
            },
            fontFamily = Hifi.mono,
            fontSize = if (titleLines > 1) 18.sp else 20.sp,
            lineHeight = 25.sp,
            fontWeight = if (titleLines > 1) FontWeight.SemiBold else FontWeight.Bold,
            color = Hifi.ink,
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotEmpty()) {
            Text(
                meta.joinToString("  "),
                fontFamily = Hifi.mono,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                color = Hifi.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (text != null) {
            Text(
                text,
                fontFamily = Hifi.mono,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                color = Hifi.ink2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun PeekEmpty(message: String) {
    Text(
        message,
        fontFamily = Hifi.mono,
        fontSize = 18.sp,
        lineHeight = 27.sp,
        color = Hifi.ink2,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 24.dp),
    )
}

@Composable
fun PeekNotice(message: String, error: Boolean) {
    val color = if (error) Hifi.errorRed else Hifi.think
    Text(
        message,
        fontFamily = Hifi.mono,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        color = color,
        modifier = Modifier.fillMaxWidth().border(3.dp, color, RectangleShape).padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

/** A small underlined action, for things you rarely need. */
@Composable
fun QuietLink(label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontFamily = Hifi.mono,
            fontSize = 16.sp,
            color = Hifi.ink3,
            textDecoration = if (onClick != null) TextDecoration.Underline else null,
        )
    }
}

@Composable
fun PixelPicture(rows: List<String>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / rows.size
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, c ->
                if (c == '#') drawRect(color, Offset(x * unit, y * unit), Size(unit + 0.5f, unit + 0.5f))
            }
        }
    }
}

private val BACK_ARROW = listOf(
    "........", "...##...", "..##....", ".##.....", "########", ".##.....", "..##....", "...##...",
)
