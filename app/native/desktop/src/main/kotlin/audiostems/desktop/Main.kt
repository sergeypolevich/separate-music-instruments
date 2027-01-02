package audiostems.desktop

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
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import audiostems.audio.NativeAudio
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val STEMS = listOf("vocals", "drums", "bass", "guitar", "piano", "other")

/** Prototype (version 35): one project's stems from a folder, played by the audio core. `--measure` runs
 *  tools/measure's steps by itself and prints «MEASURE <name> <start> <end>» for tools/measure/native.py. */
fun main(args: Array<String>) {
    val folder = File(args.firstOrNull { !it.startsWith("--") } ?: error("usage: <stems folder> [--measure] [--mute]"))
    val names = STEMS.filter { File(folder, "$it.flac").isFile }
    application {
        Window(onCloseRequest = ::exitApplication, title = "Einspila — ${folder.name}",
            state = rememberWindowState(width = 1400.dp, height = 900.dp)) {
            App(names.map { File(folder, "$it.flac") }, names, "--measure" in args, "--mute" in args, ::exitApplication)
        }
    }
}

private fun mark(name: String, start: Double, end: Double = System.currentTimeMillis() / 1000.0) =
    println("MEASURE $name $start $end")

@Composable
private fun App(files: List<File>, names: List<String>, measure: Boolean, mute: Boolean, exit: () -> Unit) {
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
        // 30 times a second, and a new value only when it moves 1/4096 of the song (finer than a 4K screen's pixel), so a frame is drawn only when the playhead visibly moves
        while (playing && isActive) {
            position.doubleValue = Math.floor(NativeAudio.position(player) / duration * 4096) / 4096 * duration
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
        mark("open_ready", ProcessHandle.current().info().startInstant().get().toEpochMilli() / 1000.0)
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
                    Slider(value = speed, onValueChange = { rate((it / 5).toInt() * 5f) }, valueRange = 25f..150f, modifier = Modifier.width(320.dp))
                }
                names.forEachIndexed { i, name ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(name, Modifier.width(72.dp))
                        Slider(value = gains[i], onValueChange = { gains[i] = it; NativeAudio.setGain(player, i, it) },
                            valueRange = 0f..2f, modifier = Modifier.width(160.dp))
                        Box(Modifier.weight(1f).height(96.dp).background(Color(0xFF1B1D22))) {
                            Waveform(peaks[i], Color(0xFF6FA8FF))
                            Canvas(Modifier.fillMaxSize()) {  // the playhead: the only thing drawn every frame
                                val x = (position.doubleValue / duration * size.width).toFloat()
                                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                            }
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
