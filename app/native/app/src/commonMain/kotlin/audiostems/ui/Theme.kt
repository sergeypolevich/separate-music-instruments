package audiostems.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** app/web/app.css's colour tokens, night and light; the accent is one hue (Settings), as on the page. */
class Palette(
    val accent: Color, val accentInk: Color, val bg: Color, val panel: Color, val panelSoft: Color, val input: Color,
    val line: Color, val lineStrong: Color, val lineSoft: Color, val text: Color, val textSoft: Color, val muted: Color,
    val faint: Color, val waveformBg: Color, val overlay: Color, val ok: Color, val warn: Color, val danger: Color,
    val solo: Color, val mute: Color,
)

fun hsl(h: Float, s: Float, l: Float): Color {
    val a = s * minOf(l, 1 - l)
    fun f(n: Int): Float { val k = (n + h / 30) % 12; return l - a * maxOf(-1f, minOf(k - 3, 9 - k, 1f)) }
    return Color(f(0), f(8), f(4))
}

fun night(hue: Float = 197f) = Palette(
    accent = hsl(hue, .81f, .67f), accentInk = hsl(hue, .45f, .09f), bg = Color(0xFF101614), panel = Color(0xFF18211E),
    panelSoft = Color(0xFF1D2824), input = Color(0xFF111815), line = Color(0xFF2B3933), lineStrong = Color(0xFF425249),
    lineSoft = Color(151, 180, 160, 28), text = Color(0xFFF0F4F0), textSoft = Color(0xFFDBE3DD), muted = Color(0xFF9AA9A1),
    faint = Color(0xFF7F8E85), waveformBg = Color(9, 14, 12, 87), overlay = Color(4, 8, 6, 199), ok = Color(0xFF8DCE51),
    warn = Color(0xFFE3BD57), danger = Color(0xFFFF8378), solo = Color(0xFFD8C200), mute = Color(0xFFE22020),
)

fun light(hue: Float = 197f) = Palette(
    accent = hsl(hue, .60f, .50f), accentInk = Color.White, bg = Color(0xFFFAFBFA), panel = Color.White,
    panelSoft = Color(0xFFF3F5F3), input = Color(0xFFEEF1EE), line = Color(0xFFE4E8E4), lineStrong = Color(0xFFCAD1CB),
    lineSoft = Color(40, 60, 45, 15), text = Color(0xFF17201B), textSoft = Color(0xFF26332B), muted = Color(0xFF56655C),
    faint = Color(0xFF6F7D74), waveformBg = Color(30, 50, 35, 6), overlay = Color(20, 30, 24, 115), ok = Color(0xFF3F9A1E),
    warn = Color(0xFFB98A12), danger = Color(0xFFD93A2E), solo = Color(0xFFD8C200), mute = Color(0xFFE22020),
)

val LocalPalette = staticCompositionLocalOf { night() }
val RADIUS = 14.dp

@Composable
fun Themed(palette: Palette, content: @Composable () -> Unit) = CompositionLocalProvider(LocalPalette provides palette, content = content)
