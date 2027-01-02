package audiostems.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import audiostems.audio.NativeAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val LABELS = mapOf("vocals" to "Vocal", "drums" to "Drums", "bass" to "Bass", "guitar" to "Guitar", "piano" to "Piano", "other" to "Other")
private val STEM_ICONS = mapOf("vocals" to Icons.vocals, "drums" to Icons.drums, "bass" to Icons.bass, "guitar" to Icons.guitar,
    "piano" to Icons.piano, "other" to Icons.other)
private val LEFT = 190.dp

private class Stem(val name: String, val assetId: String, val path: String)

/** A finished project: its stems in the audio core, a row each (name, S, M, volume 0–200 %, the waveform), the
 *  transport, the speed and the delete button, as app.js setupProjectPlayback lays them out. */
@Composable
fun Mixer(backend: Backend, projectId: String, deleted: () -> Unit) {
    val detail by produceState<JSONObject?>(null, projectId) { value = withContext(Dispatchers.IO) { runCatching { backend.project(projectId) }.onFailure { it.printStackTrace() }.getOrNull() } }
    val project = detail ?: return
    val stems = remember(project) {
        val assets = project.getJSONArray("assets")
        (0 until assets.length()).map(assets::getJSONObject)
            .filter { it.getString("asset_type") == "stem" && it.optBoolean("available", true) }
            .sortedBy { STEMS.indexOf(it.getString("stem_name")).let { i -> if (i < 0) 99 else i } }
            .mapNotNull { a -> backend.file(a.getString("asset_id"))?.takeIf { it.isFile }?.let { Stem(a.getString("stem_name"), a.getString("asset_id"), it.path) } }
    }
    if (stems.isEmpty()) return
    key(projectId) { Player(backend, project, stems, deleted) }
}

@Composable
private fun Player(backend: Backend, project: JSONObject, stems: List<Stem>, deleted: () -> Unit) {
    val palette = LocalPalette.current
    val player = remember { NativeAudio.open(stems.map { it.path }.toTypedArray()) }
    DisposableEffect(player) { onDispose { NativeAudio.close(player) } }
    val duration = remember { NativeAudio.duration(player) }
    val volumes = remember { mutableStateListOf(*Array(stems.size) { 1f }) }
    val solo = remember { mutableStateListOf(*Array(stems.size) { false }) }
    val muted = remember { mutableStateListOf(*Array(stems.size) { false }) }
    var master by remember { mutableStateOf(1f) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(100f) }
    var asking by remember { mutableStateOf(false) }
    val position = remember { mutableDoubleStateOf(0.0) }
    val seconds by remember { derivedStateOf { position.doubleValue.toInt() } }

    // what is heard: the volume, then M, then S (any solo silences the rest), then the master
    LaunchedEffect(volumes.toList(), solo.toList(), muted.toList(), master) {
        val anySolo = solo.any { it }
        stems.indices.forEach { i -> NativeAudio.setGain(player, i, if (muted[i] || (anySolo && !solo[i])) 0f else volumes[i] * master) }
    }
    LaunchedEffect(playing) {
        // 30 times a second, a new value only when the playhead moves 1/4096 of the song
        while (isActive) {
            position.doubleValue = Math.floor(NativeAudio.position(player) / duration * 4096) / 4096 * duration
            if (playing && NativeAudio.position(player) >= duration - 0.01) { NativeAudio.pause(player); playing = false }
            if (!playing) break
            delay(33)
        }
    }
    fun toggle() {
        if (playing) NativeAudio.pause(player) else NativeAudio.play(player)
        playing = !playing
    }
    fun seek(to: Double) {
        NativeAudio.seek(player, to.coerceIn(0.0, duration))
        position.doubleValue = NativeAudio.position(player)
    }

    Column(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(LEFT)) {
                Icon(Icons.speaker, "Master volume", Modifier.size(16.dp), tint = palette.muted)
                Fader(master, 0f..2f, "Master volume") { master = it }
            }
            Spacer(Modifier.width(12.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SquareButton(if (playing) Icons.pause else Icons.play, if (playing) "Pause" else "Play", size = 52) { toggle() }
                SquareButton(Icons.start, "To the start", size = 52) { seek(0.0) }
                Spacer(Modifier.width(8.dp))
                Text(projectName(project), Modifier.weight(1f), color = palette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("%d:%02d / %d:%02d".format(seconds / 60, seconds % 60, duration.toInt() / 60, duration.toInt() % 60), color = palette.text, fontSize = 15.sp)
            }
        }
        Column(Modifier.fillMaxWidth()) {
            stems.forEachIndexed { i, stem ->
                Row(Modifier.fillMaxWidth().height(65.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(LEFT).padding(end = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(STEM_ICONS[stem.name] ?: Icons.other, null, Modifier.size(16.dp), tint = palette.textSoft)
                            Text(LABELS[stem.name] ?: stem.name, Modifier.weight(1f), color = palette.text, fontSize = 14.sp)
                            Toggle("S", solo[i], palette.solo) { solo[i] = !solo[i] }
                            Toggle("M", muted[i], palette.mute) { muted[i] = !muted[i] }
                        }
                        Fader(volumes[i], 0f..2f, "${LABELS[stem.name] ?: stem.name} volume") { volumes[i] = it }
                    }
                    Lane(backend, stem.assetId, position, duration, Modifier.weight(1f).fillMaxHeight()) { seek(it) }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.lineSoft))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Icon(Icons.snail, "Slower", Modifier.size(20.dp), tint = palette.muted)
            Column(Modifier.width(260.dp).padding(horizontal = 8.dp)) {
                Text("${speed.toInt()} %", Modifier.align(Alignment.CenterHorizontally), color = palette.muted, fontSize = 10.sp)
                Fader(speed, 25f..150f, "Speed", step = 5f) { if (it != speed) { speed = it; NativeAudio.setRate(player, it / 100.0) } }
            }
            Icon(Icons.rabbit, "Faster", Modifier.size(20.dp), tint = palette.muted)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Text(formatBytes(project.optLong("disk_bytes")), color = palette.muted, fontSize = 12.sp)
            Spacer(Modifier.width(12.dp))
            Icon(Icons.trash, "Delete project", Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, palette.danger.copy(alpha = .6f), RoundedCornerShape(8.dp))
                .clickable { asking = true }.padding(7.dp), tint = palette.danger)
        }
    }
    if (asking) AlertDialog(onDismissRequest = { asking = false }, containerColor = palette.panel,
        title = { Text("Delete this project?", color = palette.text) },
        text = { Text("«${projectName(project)}» and its files (${formatBytes(project.optLong("disk_bytes"))}) will be deleted.", color = palette.muted) },
        confirmButton = { TextButton(onClick = {
            asking = false
            NativeAudio.pause(player)
            runCatching { backend.call("DELETE", "projects/${project.getString("project_id")}") }
            deleted()
        }) { Text("Delete", color = palette.danger) } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel", color = palette.text) } })
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "${Math.round(bytes / (1L shl 20).toDouble())} MB"
}

/** The page's range input (.mixer-fader): a 4 dp track filled with the accent up to the value, a 12 dp round thumb;
 *  a tap or a drag sets it, rounded to [step] when given. */
@Composable
fun Fader(value: Float, range: ClosedFloatingPointRange<Float>, label: String, step: Float = 0f, change: (Float) -> Unit) {
    val palette = LocalPalette.current
    val span = range.endInclusive - range.start
    fun at(x: Float, width: Float): Float {
        val raw = range.start + (x / width).coerceIn(0f, 1f) * span
        return if (step > 0) (Math.round((raw - range.start) / step) * step + range.start).coerceIn(range) else raw
    }
    Canvas(Modifier.fillMaxWidth().height(24.dp)
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            setProgress { change(it.coerceIn(range)); true }
        }
        .pointerInput(range, step) { detectTapGestures { change(at(it.x, size.width.toFloat())) } }
        .pointerInput(range, step) { detectHorizontalDragGestures { pointer, _ -> change(at(pointer.position.x, size.width.toFloat())) } }) {
        val thumb = 6.dp.toPx()
        val x = thumb + (value - range.start) / span * (size.width - 2 * thumb)
        val y = size.height / 2
        val track = 4.dp.toPx()
        drawRoundRect(palette.line, Offset(thumb, y - track / 2), Size(size.width - 2 * thumb, track), CornerRadius(track / 2))
        drawRoundRect(palette.accent, Offset(thumb, y - track / 2), Size(x - thumb, track), CornerRadius(track / 2))
        drawCircle(palette.accent, thumb, Offset(x, y))
    }
}

@Composable
private fun Toggle(text: String, on: Boolean, color: Color, click: () -> Unit) {
    val palette = LocalPalette.current
    Box(Modifier.size(24.dp).clip(RoundedCornerShape(5.dp)).background(if (on) color else palette.panel)
        .border(1.dp, if (on) color else palette.lineStrong, RoundedCornerShape(5.dp)).clickable(onClick = click), contentAlignment = Alignment.Center) {
        Text(text, color = if (on) Color.Black else palette.textSoft, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** A stem's waveform (the peak envelope and its mirror, as app.js waveformPath) in its own layer, the grid, and the
 *  playhead over it; a tap seeks there. */
@Composable
private fun Lane(backend: Backend, assetId: String, position: androidx.compose.runtime.DoubleState, duration: Double, modifier: Modifier, seek: (Double) -> Unit) {
    val palette = LocalPalette.current
    val levels by produceState<FloatArray?>(null, assetId) { value = withContext(Dispatchers.IO) { backend.levels(assetId) } }
    Box(modifier.background(palette.waveformBg).pointerInput(duration) { detectTapGestures { seek(it.x / size.width * duration) } }) {
        Box(Modifier.fillMaxSize().padding(vertical = 8.dp).graphicsLayer().drawWithCache {
            val path = Path()
            val peaks = levels
            if (peaks != null && peaks.isNotEmpty()) {
                val middle = size.height / 2
                path.moveTo(0f, middle)
                for (i in peaks.indices) path.lineTo(i * size.width / (peaks.size - 1), middle - peaks[i] * middle)
                for (i in peaks.indices.reversed()) path.lineTo(i * size.width / (peaks.size - 1), middle + peaks[i] * middle)
                path.close()
            }
            onDrawBehind {
                for (k in 1 until 10) drawLine(palette.lineSoft, Offset(size.width * k / 10, -8.dp.toPx()), Offset(size.width * k / 10, size.height + 8.dp.toPx()))
                drawPath(path, palette.accent)
            }
        })
        Canvas(Modifier.fillMaxSize()) {
            val x = (position.doubleValue / duration * size.width).toFloat()
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5f)
        }
    }
}
