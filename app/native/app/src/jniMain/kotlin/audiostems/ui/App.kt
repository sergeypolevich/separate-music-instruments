package audiostems.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import audiostems.audio.NativeAudio
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

val STEMS = listOf("vocals", "drums", "bass", "guitar", "piano", "other")

/** The stems of [folder] in the usual order, the ones that are there. */
fun stemFiles(folder: File) = STEMS.map { File(folder, "$it.flac") }.filter { it.isFile }

private fun mark(name: String, start: Double, end: Double = System.currentTimeMillis() / 1000.0) =
    println("MEASURE $name $start $end")

/** Prototype (version 35): one project's stems played by the audio core, the same on the desktop and Android.
 *  [measure] runs tools/measure's steps by itself and prints «MEASURE <name> <start> <end>» (seconds since 1970;
 *  [startedAt] is when the process started) for tools/measure/native.py and android_native.py. */
@Composable
fun App(files: List<File>, measure: Boolean, mute: Boolean, startedAt: Double, exit: () -> Unit) {
    val names = files.map { it.nameWithoutExtension }
    val player = remember { NativeAudio.open(files.map { it.absolutePath }.toTypedArray()) }
    DisposableEffect(player) { onDispose { NativeAudio.close(player) } }
    val peaks = remember { mutableStateListOf<FloatArray?>(*arrayOfNulls(files.size)) }
    var ready by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(100f) }
    // read only in draw lambdas and `seconds`, so a frame redraws the playheads, not the window
    val position = remember { mutableDoubleStateOf(0.0) }
    val seconds by remember { derivedStateOf { position.doubleValue.toInt() } }
    // --mute: every gain 0, the rest works as usual (as Chrome's --mute-audio for tools/measure/page.py)
    val gains = remember { mutableStateListOf(*Array(files.size) { if (mute) 0f else 1f }).also { g -> g.forEachIndexed { i, v -> NativeAudio.setGain(player, i, v) } } }
    val duration = remember { NativeAudio.duration(player) }

    LaunchedEffect(Unit) {
        coroutineScope {
            files.mapIndexed { i, file -> async(Dispatchers.IO) { peaks[i] = NativeAudio.peaks(file.absolutePath, 1024) } }.awaitAll()
        }
        ready = true
    }
    LaunchedEffect(playing) {
        // 30 times a second; a playhead redraws only when it moves a whole pixel (Playhead)
        while (playing && isActive) {
            position.doubleValue = NativeAudio.position(player)
            delay(33)
        }
    }
    fun toggle() {
        if (playing) NativeAudio.pause(player) else NativeAudio.play(player)
        playing = !playing
    }
    fun rate(percent: Float) {
        speed = percent
        NativeAudio.setRate(player, percent / 100.0)
    }
    if (measure) LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        mark("open_ready", startedAt)
        suspend fun phase(name: String, seconds: Long) {
            val start = System.currentTimeMillis() / 1000.0
            delay(seconds * 1000)
            mark(name, start)
        }
        phase("opened_idle", 15)
        val pressed = System.currentTimeMillis() / 1000.0
        toggle()
        withContext(Dispatchers.Default) { while (NativeAudio.position(player) < 0.05) delay(1) }
        mark("first_sound", pressed)
        phase("play_100", 60)
        val changed = System.currentTimeMillis() / 1000.0
        rate(75f)
        mark("speed_ready", changed)
        phase("play_75", 60)
        toggle()
        phase("paused", 30)
        println("MEASURE_LATENCY ${(NativeAudio.outputLatency(player) * 1000).toInt()}")
        exit()
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(onClick = ::toggle, enabled = ready) { Text(if (playing) "Pause" else "Play") }
                    Text("%d:%02d / %d:%02d".format(seconds / 60, seconds % 60, duration.toInt() / 60, duration.toInt() % 60))
                    Text("Speed ${speed.toInt()} %")
                    Slider(value = speed, onValueChange = { rate((it / 5).toInt() * 5f) }, valueRange = 25f..150f, modifier = Modifier.weight(1f))
                }
                names.forEachIndexed { i, name ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(name, Modifier.width(72.dp))
                        Slider(value = gains[i], onValueChange = { gains[i] = it; NativeAudio.setGain(player, i, it) },
                            valueRange = 0f..2f, modifier = Modifier.width(120.dp))
                        Box(Modifier.weight(1f).height(96.dp).background(Color(0xFF1B1D22))) {
                            Waveform(peaks[i], Color(0xFF6FA8FF))
                            Playhead(position, duration, Color.White, 1f)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Waveform(peaks: FloatArray?, color: Color) {
    Box(Modifier.fillMaxSize().graphicsLayer().drawWithCache {  // own layer: the playhead above does not re-rasterize it
        val path = Path()
        if (peaks != null && peaks.isNotEmpty()) {
            val middle = size.height / 2
            path.moveTo(0f, middle)
            for (i in peaks.indices) path.lineTo(i * size.width / peaks.size, middle - peaks[i] * middle)
            for (i in peaks.indices.reversed()) path.lineTo(i * size.width / peaks.size, middle + peaks[i] * middle)
            path.close()
        }
        onDrawBehind { drawPath(path, color) }
    }.fillMaxWidth())
}

/** The playhead over a lane: drawn again only when the position moves it a whole pixel (a 4-minute song across
 *  1000 px: 4 frames a second, not one for each poll). */
@Composable
fun Playhead(position: androidx.compose.runtime.DoubleState, duration: Double, color: Color, stroke: Float) {
    var width by remember { mutableIntStateOf(1) }
    val pixel by remember(duration) { derivedStateOf { (position.doubleValue / duration * width).toInt() } }
    Canvas(Modifier.fillMaxSize().onSizeChanged { width = it.width }) {
        drawLine(color, Offset(pixel.toFloat(), 0f), Offset(pixel.toFloat(), size.height), strokeWidth = stroke)
    }
}
