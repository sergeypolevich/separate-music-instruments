package audiostems.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// The page's EQ plugin (web/plugins/eq) built in: five bands a stem, kept in <project>/plugins/eq.json as the plugin
// keeps them ({stems: {name: bands}, off: [names]}); the audio core filters with the same formulas.

data class Band(val type: String, val frequency: Double, val gain: Double, val q: Double)

const val MIN_HZ = 20.0
const val MAX_HZ = 20000.0
const val MAX_DB = 18.0

fun defaultBands() = listOf(Band("lowshelf", 50.0, 0.0, 0.7), Band("peaking", 200.0, 0.0, 1.0), Band("peaking", 800.0, 0.0, 1.0),
    Band("peaking", 2600.0, 0.0, 1.0), Band("highshelf", 8000.0, 0.0, 0.7))

fun flat(bands: List<Band>) = bands.all { kotlin.math.abs(it.gain) < 0.05 }
fun xOfFrequency(hz: Double) = ln(hz / MIN_HZ) / ln(MAX_HZ / MIN_HZ)
fun frequencyOfX(x: Double) = MIN_HZ * (MAX_HZ / MIN_HZ).pow(x.coerceIn(0.0, 1.0))
fun yOfGain(db: Double) = 0.5 - db / (2 * MAX_DB)
fun gainOfY(y: Double) = ((0.5 - y) * 2 * MAX_DB).coerceIn(-MAX_DB, MAX_DB)

/** Saved bands back as five valid ones (anything else falls back to the default), as the plugin's readBands. */
fun readBands(saved: JSONArray?): List<Band> {
    val bands = defaultBands()
    if (saved == null || saved.length() != bands.size) return bands
    return bands.mapIndexed { i, band ->
        val value = saved.optJSONObject(i) ?: JSONObject()
        fun number(key: String, low: Double, high: Double, fallback: Double) = value.optDouble(key).takeIf { it.isFinite() }?.coerceIn(low, high) ?: fallback
        Band(band.type, number("frequency", MIN_HZ, MAX_HZ, band.frequency), number("gain", -MAX_DB, MAX_DB, 0.0), number("q", 0.2, 12.0, band.q))
    }
}

fun bandsJson(bands: List<Band>) = JSONArray(bands.map { JSONObject().put("type", it.type).put("frequency", it.frequency).put("gain", it.gain).put("q", it.q) })

/** What the audio core takes: 4 floats a band (type 0 low shelf, 1 bell, 2 high shelf; Hz; dB; Q); empty: off. */
fun coreBands(bands: List<Band>, off: Boolean): FloatArray =
    if (off || flat(bands)) FloatArray(0)
    else bands.flatMap { listOf(if (it.type == "lowshelf") 0f else if (it.type == "peaking") 1f else 2f, it.frequency.toFloat(), it.gain.toFloat(), it.q.toFloat()) }.toFloatArray()

/** A band's response in dB at [hz]: RBJ's cookbook as Web Audio has it (shelves with slope 1), as the core's biquad. */
fun responseDb(band: Band, hz: Double, rate: Double = 44100.0): Double {
    val a = 10.0.pow(band.gain / 40)
    val w = 2 * PI * band.frequency.coerceIn(10.0, rate * 0.49) / rate
    val c = cos(w)
    val s = sin(w)
    val coefficients = if (band.type == "peaking") {
        val alpha = s / (2 * max(band.q, 0.01))
        doubleArrayOf(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    } else {
        val k = sqrt(a) * s * sqrt(2.0)
        if (band.type == "lowshelf") doubleArrayOf(a * ((a + 1) - (a - 1) * c + k), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - k),
            (a + 1) + (a - 1) * c + k, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - k)
        else doubleArrayOf(a * ((a + 1) + (a - 1) * c + k), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - k),
            (a + 1) - (a - 1) * c + k, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - k)
    }
    val phi = 2 * PI * hz / rate
    fun magnitude(x0: Double, x1: Double, x2: Double): Double {
        val re = x0 + x1 * cos(phi) + x2 * cos(2 * phi)
        val im = -x1 * sin(phi) - x2 * sin(2 * phi)
        return hypot(re, im)
    }
    val k = coefficients  // b0, b1, b2, a0, a1, a2
    return 20 * log10(max(magnitude(k[0], k[1], k[2]) / magnitude(k[3], k[4], k[5]), 1e-6))
}


/** A project's EQ file: every stem's bands and the stems switched off. */
class EqData(private val file: File?) {
    private val data = runCatching { JSONObject(file!!.readText()) }.getOrElse { JSONObject() }
    fun bands(stem: String) = readBands(data.optJSONObject("stems")?.optJSONArray(stem))
    fun off(stem: String) = data.optJSONArray("off")?.let { o -> (0 until o.length()).any { o.optString(it) == stem } } == true

    fun save(stem: String, bands: List<Band>, off: Boolean) {
        val stems = data.optJSONObject("stems") ?: JSONObject().also { data.put("stems", it) }
        stems.put(stem, bandsJson(bands))
        val names = (data.optJSONArray("off")?.let { o -> (0 until o.length()).map(o::optString) }.orEmpty() - stem) + listOfNotNull(stem.takeIf { off })
        data.put("off", JSONArray(names))
        val target = file ?: return
        target.parentFile.mkdirs()
        File(target.path + ".tmp").apply { writeText(data.toString()) }.let { if (!it.renameTo(target)) { target.delete(); it.renameTo(target) } }
    }
}

private val GRID_HZ = listOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0)

private fun formatHz(hz: Double) = if (hz >= 1000) "${(hz / 100).roundToInt() / 10.0} kHz".replace(".0 kHz", " kHz") else "${hz.roundToInt()} Hz"
private fun formatDb(db: Double) = (if (db > 0) "+" else "") + "${(db * 10).roundToInt() / 10.0} dB"

/** The editor for one stem (the plugin's dialog): drag a point (frequency and gain), the wheel over it sets a bell's
 *  width, a double click puts the band back; the switch hears before and after; Reset flattens all five. */
@Composable
fun EqDialog(label: String, shown: List<Band>, off: Boolean, change: (List<Band>, Boolean) -> Unit, close: () -> Unit) {
    val palette = LocalPalette.current
    var selected by remember { mutableStateOf(1) }
    // the gestures read the latest bands: restarted on every change, a drag would stop after its first step
    val latest by rememberUpdatedState(shown)
    val offNow by rememberUpdatedState(off)
    val bands = shown
    Sheet("Equalizer · $label", "Close", close) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val band = bands[selected]
            Text(listOfNotNull(when (band.type) { "lowshelf" -> "Low shelf"; "highshelf" -> "High shelf"; else -> "Bell" }, formatHz(band.frequency),
                formatDb(band.gain), "Q ${(band.q * 100).roundToInt() / 100.0}".takeIf { band.type == "peaking" }).joinToString(" · "),
                color = palette.textSoft, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Text(if (off) "Off" else "On", color = palette.muted, fontSize = 13.sp)
            Switch(!off, { change(bands, !it) }, Modifier.semantics { contentDescription = "Equalizer on" },
                colors = SwitchDefaults.colors(checkedTrackColor = palette.accent))
        }
        fun distance(i: Int, point: Offset, width: Float, height: Float) =
            hypot(xOfFrequency(latest[i].frequency) * width - point.x, yOfGain(latest[i].gain) * height - point.y)
        fun nearest(point: Offset, width: Float, height: Float): Int? =
            latest.indices.minByOrNull { distance(it, point, width, height) }?.takeIf { distance(it, point, width, height) < 18 }
        fun moved(index: Int, point: Offset, width: Float, height: Float) = latest.toMutableList().also {
            it[index] = it[index].copy(frequency = frequencyOfX(point.x / width.toDouble()).roundToInt().toDouble(),
                gain = (gainOfY(point.y / height.toDouble()) * 10).roundToInt() / 10.0)
        }
        Canvas(Modifier.fillMaxWidth().height(260.dp).padding(vertical = 8.dp).semantics { contentDescription = "Equalizer curve" }
            .pointerInput(Unit) {
                // a press near a point takes the pointer at once (the dialog's scroll must not get a vertical drag);
                // a second press on the same point soon after puts the band back
                var lastUp = 0L
                var lastIndex = -1
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val i = nearest(down.position, size.width.toFloat(), size.height.toFloat()) ?: return@awaitEachGesture
                    down.consume()
                    selected = i
                    if (i == lastIndex && down.uptimeMillis - lastUp < 400) {
                        change(latest.toMutableList().also { it[i] = defaultBands()[i] }, offNow)
                        lastIndex = -1
                        return@awaitEachGesture
                    }
                    var dragged = false
                    while (true) {
                        val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) { lastUp = pointer.uptimeMillis; break }
                        if (pointer.position != down.position || dragged) {
                            dragged = true
                            change(moved(i, pointer.position, size.width.toFloat(), size.height.toFloat()), offNow)
                        }
                        pointer.consume()
                    }
                    lastIndex = if (dragged) -1 else i
                }
            }
            .pointerInput(Unit) {  // the wheel: a bell's width (Q 0.2–12)
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val at = event.changes.first()
                        val i = nearest(at.position, size.width.toFloat(), size.height.toFloat()) ?: selected
                        selected = i
                        val q = (min(12.0, max(0.2, latest[i].q * exp(-at.scrollDelta.y * 0.2))) * 100).roundToInt() / 100.0
                        change(latest.toMutableList().also { it[i] = it[i].copy(q = q) }, offNow)
                        at.consume()
                    }
                }
            }) {
            for (hz in GRID_HZ) { val x = (xOfFrequency(hz) * size.width).toFloat(); drawLine(palette.line, Offset(x, 0f), Offset(x, size.height)) }
            for (db in listOf(-12.0, -6.0, 0.0, 6.0, 12.0)) { val y = (yOfGain(db) * size.height).toFloat(); drawLine(palette.line, Offset(0f, y), Offset(size.width, y)) }
            val path = Path()
            val points = 256
            for (i in 0 until points) {
                val db = bands.sumOf { responseDb(it, frequencyOfX(i / (points - 1.0))) }.coerceIn(-MAX_DB, MAX_DB)
                val x = i / (points - 1f) * size.width
                val y = (yOfGain(db) * size.height).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, palette.accent.copy(alpha = if (off) .4f else 1f), style = Stroke(2.dp.toPx()))
            bands.forEachIndexed { i, band ->
                val center = Offset((xOfFrequency(band.frequency) * size.width).toFloat(), (yOfGain(band.gain) * size.height).toFloat())
                val radius = (if (i == selected) 7f else 5.5f).dp.toPx()
                drawCircle(if (i == selected) palette.accent else palette.panel, radius, center)
                drawCircle(palette.accent, radius, center, style = Stroke(2.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            TextButton({ change(defaultBands(), off) }) { Text("Reset", color = palette.text) }
            Spacer(Modifier.width(4.dp))
        }
    }
}
