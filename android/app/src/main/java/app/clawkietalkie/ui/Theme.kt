package app.clawkietalkie.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.clawkietalkie.R

// The night drive: near-black violet, and color means state (pink recording, yellow thinking, cyan talking).
// Mirror of the web client's `src/tokens.ts`.

object Hifi {
    val bg = Color(0xFF08040F)
    val surface = Color(0xFF1A0D2E)
    val surface2 = Color(0xFF2A1650)
    val stroke = Color(0xFF3C2A5E)
    val strokeStrong = Color(0xFF6B4FA0)
    val ink = Color(0xFFFFFFFF)
    val ink2 = Color(0xFFD4C9E3)
    val ink3 = Color(0xFFA593C4)
    val ink4 = Color(0xFF7D6BA3)

    val ai = Color(0xFF5FFBF1)
    val aiGlow = Color(0xFF5FFBF1).copy(alpha = 0.4f)
    val think = Color(0xFFF9F871)
    val thinkGlow = Color(0xFFF9F871).copy(alpha = 0.4f)

    val errorRed = Color(0xFFFF7A7A)

    data class Accent(val rec: Color, val recGlow: Color)

    val accents: Map<String, Accent> = mapOf(
        "amber" to Accent(Color(0xFFFF9E3B), Color(0xFFFF9E3B).copy(alpha = 0.45f)),
        "red" to Accent(Color(0xFFFF5A4A), Color(0xFFFF5A4A).copy(alpha = 0.45f)),
        "cyan" to Accent(Color(0xFF5FFBF1), Color(0xFF5FFBF1).copy(alpha = 0.45f)),
        "green" to Accent(Color(0xFF4ED29A), Color(0xFF4ED29A).copy(alpha = 0.45f)),
        "magenta" to Accent(Color(0xFFFF6EC7), Color(0xFFFF6EC7).copy(alpha = 0.45f)),
    )

    val mono = FontFamily(
        Font(R.font.ibm_plex_mono_regular, FontWeight.Normal),
        Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
        Font(R.font.ibm_plex_mono_semibold, FontWeight.SemiBold),
        Font(R.font.ibm_plex_mono_bold, FontWeight.Bold),
    )

    val sans = mono
}

/** CSS hex-suffix alpha equivalent: `${color}55` → color.a(0x55). */
fun Color.a(hexByte: Int): Color = copy(alpha = hexByte / 255f)
