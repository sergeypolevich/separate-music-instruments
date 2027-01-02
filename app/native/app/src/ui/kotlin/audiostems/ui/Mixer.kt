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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import audiostems.audio.NativeAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val LABELS = mapOf("vocals" to "Vocal", "drums" to "Drums", "bass" to "Bass", "guitar" to "Guitar", "piano" to "Piano", "other" to "Other")
private val STEM_ICONS = mapOf("vocals" to Icons.vocals, "drums" to Icons.drums, "bass" to Icons.bass, "guitar" to Icons.guitar,
    "piano" to Icons.piano, "other" to Icons.other)
private val LEFT = 190.dp

private class Stem(val name: String, val assetId: String, val path: String)

/** A finished project: its stems in the audio core, a row each (name, S, M, volume 0–200 %, the waveform), the
 *  transport, the speed and the delete button, as app.js setupProjectPlayback lays them out. [register] hands the
 *  window its hotkeys' targets (null when the player goes). */
@Composable
fun Mixer(backend: Backend, projectId: String, register: (Controls?) -> Unit, changed: () -> Unit) {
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
    key(projectId) { Player(backend, project, stems, register, changed) }
}

/** The page's fader snap (playback.mjs snapFaderPercent): 95–105 % is 100 %. */
fun snap(value: Float) = if (value in .95f..1.05f) 1f else value

@Composable
private fun Player(backend: Backend, project: JSONObject, stems: List<Stem>, register: (Controls?) -> Unit, changed: () -> Unit) {
    val palette = LocalPalette.current
    val projectId = project.getString("project_id")
    val player = remember { NativeAudio.open(stems.map { it.path }.toTypedArray()) }
    DisposableEffect(player) { onDispose { register(null); NativeAudio.close(player) } }
    val duration = remember { NativeAudio.duration(player) }
    val volumes = remember { mutableStateListOf(*Array(stems.size) { 1f }) }
    val solo = remember { mutableStateListOf(*Array(stems.size) { false }) }
    val muted = remember { mutableStateListOf(*Array(stems.size) { false }) }
    val masterKey = "master-volume:$projectId"  // remembered for each project, as the page's audio-stems-master-volume
    var master by remember { mutableStateOf(backend.prefs.float(masterKey, 1f)) }
    var playing by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(100f) }
    var selected by remember { mutableStateOf(0) }
    var asking by remember { mutableStateOf(false) }
    val position = remember { mutableDoubleStateOf(0.0) }
    val seconds by remember { derivedStateOf { position.doubleValue.toInt() } }
    // practice (version 37): the beats in file time (null until found), the metronome, the loop, the count-in
    val start = project.optDouble("start_seconds", 0.0)
    var beats by remember { mutableStateOf<List<Double>?>(null) }
    var tempo by remember { mutableStateOf(emptyList<Pair<Double, Double>>()) }
    var rhythm by remember { mutableStateOf(true) }
    var finding by remember { mutableStateOf<Double?>(null) }  // the beats' analysis running: its share done
    var metronomeOn by remember { mutableStateOf(false) }
    var metronomeVolume by remember { mutableStateOf(backend.prefs.float("metronome-volume", 50f)) }
    var loop by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var draft by remember { mutableStateOf<Pair<Double, Double>?>(null) }  // a loop being dragged
    var counting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // each stem's EQ (the page's EQ plugin, built in): its bands and switch, kept in the project's plugins/eq.json
    val eq = remember { EqData(backend.api.store.dir(projectId)?.let { java.io.File(it, "plugins/eq.json") }) }
    val eqBands = remember { mutableStateListOf(*stems.map { eq.bands(it.name) }.toTypedArray()) }
    val eqOff = remember { mutableStateListOf(*stems.map { eq.off(it.name) }.toTypedArray()) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val anySolo = solo.any { it }
    fun heard(i: Int) = !muted[i] && (!anySolo || solo[i])

    // what is heard: the volume, then M, then S (any solo silences the rest), then the master
    LaunchedEffect(volumes.toList(), solo.toList(), muted.toList(), master) {
        stems.indices.forEach { i -> NativeAudio.setGain(player, i, if (heard(i)) volumes[i] * master else 0f) }
    }
    LaunchedEffect(playing) {
        // 30 times a second; a playhead redraws only when it moves a whole pixel (Playhead)
        while (isActive) {
            position.doubleValue = NativeAudio.position(player)
            if (playing && NativeAudio.position(player) >= duration - 0.01) { NativeAudio.pause(player); playing = false }
            if (!playing) break
            delay(33)
        }
    }
    fun toggle() {
        if (counting) {  // Space or play during the count-in stops it
            NativeAudio.pause(player)
            NativeAudio.seek(player, NativeAudio.position(player))  // drops the clicks still to come
            counting = false
            playing = false
            return
        }
        if (playing) NativeAudio.pause(player) else NativeAudio.play(player)
        playing = !playing
    }
    // The project's beats (GET, else POST and wait, as the page's loadBeats): none when no rhythm was found.
    suspend fun loadBeats(): List<Double>? {
        beats?.let { return it }
        fun ask(method: String) = runCatching { backend.call(method, "projects/$projectId/beats") as JSONObject }.getOrNull()
        var state = withContext(Dispatchers.IO) { ask("GET") } ?: return null
        if (state.getString("status") in setOf("none", "failed")) state = withContext(Dispatchers.IO) { ask("POST") } ?: return null
        while (state.getString("status") in setOf("queued", "running")) {
            finding = state.optDouble("progress", 0.0)
            delay(1000)
            state = withContext(Dispatchers.IO) { ask("GET") } ?: break
        }
        finding = null
        val result = state.optJSONObject("result")?.takeIf { state.getString("status") == "done" } ?: return null
        val found = result.getJSONArray("beats").let { b -> (0 until b.length()).map(b::getDouble) }
        tempo = result.optJSONArray("tempo")?.let { t -> (0 until t.length()).map { t.getJSONArray(it).getDouble(0) to t.getJSONArray(it).getDouble(1) } }.orEmpty()
        rhythm = rhythmFound(result.optDouble("bpm", 0.0), found.size)
        return (if (rhythm) found.map { it + start } else emptyList()).also { beats = it }
    }
    fun countIn() {
        scope.launch {
            if (counting) return@launch
            if (playing) toggle()
            val plan = loadBeats()?.let { countInPlan(it, NativeAudio.position(player), 4, speed / 100.0) }
            if (plan == null) { toggle(); return@launch }  // no rhythm: plays at once
            NativeAudio.countIn(player, plan.clicks.toDoubleArray(), plan.audioStart)
            NativeAudio.play(player)
            playing = true
            counting = true
            delay((plan.audioStart * 1000).toLong())
            counting = false
        }
    }
    fun setLoop(from: Double, to: Double) {
        loop = snapLoop(from, to, beats.orEmpty())
        if (beats == null) scope.launch {  // the first loop finds the beats, then snaps to them
            val found = loadBeats()
            if (found != null && loop != null) loop = snapLoop(from, to, found)
        }
    }
    LaunchedEffect(metronomeOn, beats) { NativeAudio.setBeats(player, if (metronomeOn) beats.orEmpty().toDoubleArray() else DoubleArray(0)) }
    LaunchedEffect(metronomeVolume) { NativeAudio.setClickGain(player, metronomeGain(metronomeVolume)) }
    LaunchedEffect(eqBands.toList(), eqOff.toList()) { stems.indices.forEach { NativeAudio.setEq(player, it, coreBands(eqBands[it], eqOff[it])) } }
    var eqChanged by remember { mutableStateOf(false) }  // nothing is written until the user changes something
    LaunchedEffect(eqBands.toList(), eqOff.toList()) {  // kept a moment after the last change, as the plugin's save timer
        if (!eqChanged) return@LaunchedEffect
        delay(400)
        withContext(Dispatchers.IO) { stems.indices.forEach { eq.save(stems[it].name, eqBands[it], eqOff[it]) } }
    }
    LaunchedEffect(loop) { NativeAudio.setLoop(player, loop?.first ?: 0.0, loop?.second ?: 0.0) }
    fun seek(to: Double) {
        NativeAudio.seek(player, to.coerceIn(0.0, duration))
        position.doubleValue = NativeAudio.position(player)
    }
    fun setMaster(value: Float) { master = value.coerceIn(0f, 2f); backend.prefs.put(masterKey, master.toDouble()) }
    fun setSpeed(value: Float) { if (value != speed) { speed = value; NativeAudio.setRate(player, value / 100.0) } }
    LaunchedEffect(Unit) {
        register(object : Controls {
            override fun toggle() = toggle()
            override fun seekBy(seconds: Double) = seek(NativeAudio.position(player) + seconds)
            override fun seekTo(seconds: Double) = seek(seconds)
            override fun toStartAndPause() { if (playing) toggle(); seek(0.0) }
            override fun nudgeMaster(percent: Int) = setMaster(Math.round(master * 100 + percent) / 100f)
            override fun nudgeGain(percent: Int) { volumes[selected] = snap((Math.round(volumes[selected] * 100 + percent) / 100f).coerceIn(0f, 2f)) }
            override fun press(solo: Boolean) { if (solo) solo(selected) else mute(selected) }
            override fun select(stem: String) { stems.indexOfFirst { it.name == stem }.takeIf { it >= 0 }?.let { selected = it } }
            override fun cycle(step: Int) { selected = (selected + step + stems.size) % stems.size }
            override fun clearLoop() { loop = null }
            private fun solo(i: Int) { solo[i] = !solo[i] }
            private fun mute(i: Int) { muted[i] = !muted[i] }
        })
    }

    Column(Modifier.fillMaxSize().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(LEFT)) {
                Icon(Icons.speaker, "Master volume", Modifier.size(16.dp), tint = palette.muted)
                Fader(master, 0f..2f, "Master volume") { setMaster(snap(it)) }
            }
            Spacer(Modifier.width(12.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SquareButton(if (playing) Icons.pause else Icons.play, if (playing) "Pause" else "Play", size = 52) { toggle() }
                SquareButton(Icons.countin, "Count-in and play", size = 52, active = counting, text = "4") { countIn() }
                SquareButton(Icons.start, "Stop and go to the start", size = 52) { if (playing) toggle(); seek(0.0) }
                Spacer(Modifier.width(8.dp))
                Title(projectName(project), Modifier.weight(1f)) { name ->
                    runCatching { backend.call("PATCH", "projects/$projectId", JSONObject().put("name", name)) }
                    changed()
                }
                Text("%d:%02d / %d:%02d".format(seconds / 60, seconds % 60, duration.toInt() / 60, duration.toInt() % 60), color = palette.text,
                    fontSize = 15.sp, fontWeight = FontWeight.Light)
            }
        }
        Column(Modifier.fillMaxWidth()) {
            stems.forEachIndexed { i, stem ->
                val label = LABELS[stem.name] ?: stem.name
                Row(Modifier.fillMaxWidth().height(65.dp), verticalAlignment = Alignment.CenterVertically) {
                    // the selected track (Tab, V, D…) has a bar on its left
                    Box(Modifier.width(3.dp).fillMaxHeight().padding(vertical = 4.dp).background(if (i == selected) palette.accent else Color.Transparent))
                    Column(Modifier.width(LEFT - 3.dp).padding(start = 6.dp, end = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(STEM_ICONS[stem.name] ?: Icons.other, null, Modifier.size(16.dp), tint = palette.textSoft)
                            Text(label, Modifier.weight(1f), color = palette.text, fontSize = 14.sp)
                            Toggle("S", solo[i], palette.solo, "Solo $label") { solo[i] = !solo[i]; selected = i }
                            Toggle("M", muted[i], palette.mute, "Mute $label") { muted[i] = !muted[i]; selected = i }
                            Toggle("EQ", !eqOff[i] && !flat(eqBands[i]), palette.accent, "Equalizer: $label", width = 30) { editing = i; selected = i }
                        }
                        Fader(volumes[i], 0f..2f, "$label volume") { volumes[i] = snap(it); selected = i }
                    }
                    Lane(backend, stem.assetId, position, duration, if (heard(i)) 1f else .2f, draft ?: loop, Modifier.weight(1f).fillMaxHeight()
                        .semantics { contentDescription = "$label waveform" },
                        drag = { from, to, done -> if (done) { draft = null; setLoop(from, to) } else draft = snapLoop(from, to, beats.orEmpty()) }) { at ->
                        loop?.let { if (at < it.first || at >= it.second) loop = null }  // a click out of the loop drops it
                        seek(at)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.lineSoft))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // the footer (app.js): the metronome, its volume and the tempo heard, then the speed
            SquareButton(Icons.metronome, "Metronome", size = 32, active = metronomeOn) {
                metronomeOn = !metronomeOn
                if (metronomeOn && beats == null) scope.launch { loadBeats() }
            }
            Box(Modifier.width(110.dp)) {
                Fader(metronomeVolume, 0f..100f, "Metronome volume", step = 1f) { metronomeVolume = it; backend.prefs.put("metronome-volume", it.toDouble()) }
            }
            val bpm = when {
                finding != null -> "Finding the beats… ${Math.round(finding!! * 100)}%"
                beats != null && !rhythm -> "No beat found"
                beats != null -> formatBpm(tempoAt(tempo, position.doubleValue - start), speed / 100.0)
                else -> ""
            }
            Text(bpm, color = palette.muted, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Icon(Icons.snail, "Slower", Modifier.size(20.dp), tint = palette.muted)
            SpeedFader(speed, Modifier.width(260.dp).padding(horizontal = 8.dp)) { setSpeed(it) }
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
    editing?.let { i ->
        EqDialog(LABELS[stems[i].name] ?: stems[i].name, eqBands[i], eqOff[i], { bands, off -> eqBands[i] = bands; eqOff[i] = off; eqChanged = true }) { editing = null }
    }
    if (asking) AlertDialog(onDismissRequest = { asking = false }, containerColor = palette.panel,
        title = { Text("Delete the project?", color = palette.text) },
        text = { Text("This frees ${formatBytes(project.optLong("disk_bytes"))}.", color = palette.muted) },
        confirmButton = { TextButton(onClick = {
            asking = false
            if (playing) toggle()
            runCatching { backend.call("DELETE", "projects/$projectId") }
            changed()
        }) { Text("Delete", color = palette.danger) } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel", color = palette.text) } })
}

/** The title, edited in place (app.js editName): a click puts the cursor in it; leaving it or Enter saves, Esc
 *  keeps the old one; an empty name shows the source's title again (the server does that). */
@Composable
private fun Title(name: String, modifier: Modifier, save: (String) -> Unit) {
    val palette = LocalPalette.current
    var text by remember(name) { mutableStateOf(name) }
    var editing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BasicTextField(text, { text = it.replace("\n", "") }, modifier.onFocusChanged {
            if (it.isFocused) editing = true
            else if (editing) { editing = false; if (text.trim() != name) save(text.trim()) }
        }.onPreviewKeyEvent {
            when {
                it.type != KeyEventType.KeyDown -> false
                it.key == Key.Enter || it.key == Key.NumPadEnter -> { focus.clearFocus(); true }
                it.key == Key.Escape -> { text = name; editing = false; focus.clearFocus(); true }
                else -> false
            }
        },
        textStyle = TextStyle(color = palette.text, fontSize = 24.sp, fontWeight = FontWeight.Bold), maxLines = 2,
        cursorBrush = SolidColor(palette.text))
}

/** The speed (25–150 % in 5 % steps) with 25 %, 100 % and 150 % over it and a tick at each value, 100 % longer;
 *  a double click is 100 %. */
@Composable
private fun SpeedFader(speed: Float, modifier: Modifier, change: (Float) -> Unit) {
    val palette = LocalPalette.current
    Column(modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { change(100f) }) }) {
        Box(Modifier.fillMaxWidth().height(12.dp)) {
            for ((value, align) in listOf(25f to 0f, 100f to 3f / 5f, 150f to 1f)) Text("${value.toInt()}%",
                Modifier.align(BiasAlignment(align * 2 - 1, 0f)), color = palette.muted, fontSize = 9.sp)
        }
        Fader(speed, 25f..150f, "Speed", step = 5f, change = change)
        Canvas(Modifier.fillMaxWidth().height(6.dp)) {
            val thumb = 6.dp.toPx()
            for (k in 0..25) {
                val x = thumb + k / 25f * (size.width - 2 * thumb)
                drawLine(palette.line, Offset(x, 0f), Offset(x, if (k == 15) size.height else size.height / 2), 1f)
            }
        }
    }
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
private fun Toggle(text: String, on: Boolean, color: Color, label: String, width: Int = 24, click: () -> Unit) {
    val palette = LocalPalette.current
    Box(Modifier.size(width.dp, 24.dp).clip(RoundedCornerShape(5.dp)).background(if (on) color else palette.panel)
        .border(1.dp, if (on) color else palette.lineStrong, RoundedCornerShape(5.dp)).clickable(onClick = click)
        .semantics { contentDescription = label; toggleableState = ToggleableState(on) }, contentAlignment = Alignment.Center) {
        Text(text, color = if (on) Color.White else palette.textSoft, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** A stem's waveform (the peak envelope and its mirror, as app.js waveformPath) in its own layer, the grid, and the
 *  playhead over it; a tap seeks there. */
@Composable
private fun Lane(backend: Backend, assetId: String, position: androidx.compose.runtime.DoubleState, duration: Double, alpha: Float,
                 loop: Pair<Double, Double>?, modifier: Modifier, drag: (from: Double, to: Double, done: Boolean) -> Unit, seek: (Double) -> Unit) {
    val palette = LocalPalette.current
    val levels by produceState<FloatArray?>(null, assetId) { value = withContext(Dispatchers.IO) { backend.levels(assetId) } }
    Box(modifier.background(palette.waveformBg).pointerInput(duration) { detectTapGestures { seek(it.x / size.width * duration) } }
        .pointerInput(duration) {  // a drag makes a loop (app.js: its ends on the nearest beats)
            var from = 0.0
            var to = 0.0
            detectHorizontalDragGestures(
                onDragStart = { from = it.x / size.width * duration; to = from },
                onDragEnd = { drag(from, to, true) },
                onDragCancel = { drag(from, from, true) },
            ) { change, _ -> to = (change.position.x / size.width * duration).coerceIn(0.0, duration); drag(from, to, false) }
        }) {
        if (loop != null) Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Loop" }) {  // the loop: a light band between its ends
            val x = (loop.first / duration * size.width).toFloat()
            drawRect(palette.accent.copy(alpha = .16f), Offset(x, 0f), Size(((loop.second - loop.first) / duration * size.width).toFloat(), size.height))
        }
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
                drawPath(path, palette.accent, alpha = alpha)  // a track silenced by S or M is 80 % more transparent
            }
        })
        Playhead(position, duration, Color.White, 1.5f)
    }
}
