package audiostems.ui

import androidx.compose.ui.BiasAlignment
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.focusable
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val ACTIVE = setOf("queued", "searching", "downloading", "downloaded", "separating")

/** The whole window, as app/web/index.html lays it out: the header, the project tabs and the open project.
 *  [pick] is the platform's file chooser; [dropped], files dropped into the window, open the add dialog to upload;
 *  a new [revision] reads the projects again. */
@Composable
fun EinspilaApp(backend: Backend, pick: (() -> List<File>)? = null, dropped: List<File> = emptyList(), revision: Int = 0) {
    var look by remember { mutableStateOf(Look.read(backend.prefs)) }
    Themed(look.palette) { Window(backend, pick, dropped, revision, look) { look = it } }
}

@Composable
private fun Window(backend: Backend, pick: (() -> List<File>)?, dropped: List<File>, revision: Int, look: Look, changeLook: (Look) -> Unit) {
    val palette = LocalPalette.current
    var projects by remember { mutableStateOf(emptyList<JSONObject>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var controls by remember { mutableStateOf<Controls?>(null) }
    var adding by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }  // "settings" or "help"
    var opening by remember { mutableStateOf<String?>(null) }  // the job of a project just added, to select once listed
    LaunchedEffect(dropped) { if (dropped.isNotEmpty()) adding = true }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(reload, revision) {  // revision: the store changed outside the window (the library's import)
        // as the page: poll every 2 s while a job runs, else once
        do {
            projects = withContext(Dispatchers.IO) { runCatching { backend.projects() }.getOrDefault(projects) }
            projects.firstOrNull { it.getString("job_id") == opening }?.let { selected = it.getString("project_id"); opening = null }
            if (selected == null || projects.none { it.getString("project_id") == selected }) selected = projects.firstOrNull()?.getString("project_id")
            val busy = projects.any { it.getString("job_status") in ACTIVE }
            if (busy) delay(2000)
        } while (busy)
    }
    fun open(step: Int?, index: Int?) {
        val ids = projects.map { it.getString("project_id") }
        if (ids.isEmpty()) return
        val current = ids.indexOf(selected)
        val target = index ?: if (current < 0) (if (step!! > 0) 0 else ids.size - 1) else (current + step!! + ids.size) % ids.size
        ids.getOrNull(target)?.let { selected = it }
    }
    Box(Modifier.fillMaxSize().focusRequester(focus).focusable().onKeyEvent {
        when {
            adding || dialog != null -> false  // a window over the project takes the keys (the page's search-open)
            it.type == KeyEventType.KeyDown && it.key == Key.F && (it.isCtrlPressed || it.isMetaPressed) -> { adding = true; true }
            else -> hotkey(it, controls, ::open)
        }
    }.background(palette.bg)
        .background(Brush.radialGradient(listOf(palette.accent.copy(alpha = if (look.night) .16f else 0f /* the day theme has no glow */), palette.bg.copy(alpha = 0f)), radius = 900f))) {
        Column(Modifier.fillMaxSize()) {
            Header(search = { adding = true }, help = { dialog = "help" }, settings = { dialog = "settings" }) { Queue(backend, reload) { reload++ } }
            Tabs(projects, selected, { selected = it }) { AllProjects(backend, projects, selected, { selected = it }) { reload++ } }
            val project = projects.firstOrNull { it.getString("project_id") == selected }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
                when {
                    project == null -> Empty()
                    // key: each project gets its own player and mixer state
                    project.getString("job_status") == "completed" -> key(selected) { Mixer(backend, project.getString("project_id"), { controls = it }) { reload++ } }
                    else -> Progress(backend, project) { reload++ }
                }
            }
        }
        val closeDialog: () -> Unit = { dialog = null; focus.requestFocus() }
        when (dialog) {
            "settings" -> SettingsDialog(backend, look, changeLook, closeDialog)
            "help" -> HelpDialog(closeDialog)
        }
        if (adding) AddDialog(backend, pick, dropped, close = { adding = false; focus.requestFocus() }) { jobs ->
            adding = false; opening = jobs.first(); reload++; focus.requestFocus()
        }
    }
}

/** The page's hotkeys (app.js keydown): a text field takes its own keys first, so they never reach here from one. */
private fun hotkey(event: KeyEvent, controls: Controls?, open: (Int?, Int?) -> Unit): Boolean {
    if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return false
    val digits = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
    val pad = listOf(Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9)
    val digit = digits.indexOf(event.key).takeIf { it >= 0 } ?: pad.indexOf(event.key).takeIf { it >= 0 }
    when {
        digit != null -> { open(null, digit); return true }
        event.key == Key.Q -> { open(-1, null); return true }
        event.key == Key.W -> { open(1, null); return true }
    }
    val c = controls ?: return false
    val action: (() -> Unit)? = when (event.key) {
        Key.Spacebar, Key.Enter, Key.NumPadEnter -> c::toggle
        Key.DirectionLeft -> { { c.seekBy(-5.0) } }
        Key.DirectionRight -> { { c.seekBy(5.0) } }
        Key.MoveHome -> { { c.seekTo(0.0) } }
        Key.Backspace -> c::toStartAndPause
        Key.DirectionUp -> { { c.nudgeMaster(5) } }
        Key.DirectionDown -> { { c.nudgeMaster(-5) } }
        Key.Tab -> { { c.cycle(if (event.isShiftPressed) -1 else 1) } }
        Key.Escape -> c::clearLoop
        Key.S -> { { c.press(solo = true) } }
        Key.M -> { { c.press(solo = false) } }
        Key.V -> { { c.select("vocals") } }
        Key.D -> { { c.select("drums") } }
        Key.B -> { { c.select("bass") } }
        Key.G -> { { c.select("guitar") } }
        Key.P -> { { c.select("piano") } }
        Key.O -> { { c.select("other") } }
        Key.Equals, Key.Plus, Key.NumPadAdd -> { { c.nudgeGain(10) } }
        Key.Minus, Key.NumPadSubtract -> { { c.nudgeGain(-10) } }
        else -> null
    }
    action?.invoke()
    return action != null
}

@Composable
private fun Header(search: () -> Unit, help: () -> Unit, settings: () -> Unit, queue: @Composable () -> Unit) {
    val palette = LocalPalette.current
    Column {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
            val narrow = maxWidth < 560.dp
            Row(Modifier.widthIn(max = 760.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Brand(showName = !narrow)
                Row(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(10.dp)).background(palette.input)
                    .border(1.dp, palette.line, RoundedCornerShape(10.dp)).clickable(onClickLabel = "Open an audio file or find a song", onClick = search)
                    .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(Icons.search, null, Modifier.size(16.dp), tint = palette.accent)
                    Text(if (narrow) "Open a file or find a song" else "Open an audio file or find a song…", color = palette.muted,
                        fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                queue()
                TopIcon(Icons.help, "Keyboard shortcuts", help)
                TopIcon(Icons.settings, "Settings", settings)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(palette.lineSoft))
    }
}

@Composable
private fun Brand(showName: Boolean) {
    val palette = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (h in listOf(10, 21, 15, 10)) Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(4.dp)).background(palette.accent))
        }
        if (showName) Text("einspila", color = palette.text, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, letterSpacing = (-.7).sp)
    }
}

@Composable
fun TopIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Icon(icon, label, Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(8.dp), tint = LocalPalette.current.muted)
}

/** A square button of the page (.icon-button): a quiet border, the icon in the middle. */
@Composable
fun SquareButton(icon: ImageVector, label: String, size: Int = 36, active: Boolean = false, text: String? = null, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)).background(if (active) palette.accent.copy(alpha = .18f) else palette.panel)
        .border(1.dp, if (active) palette.accent else palette.line, RoundedCornerShape(10.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size((size * .5f).dp)) {
            Icon(icon, label, Modifier.fillMaxSize(), tint = palette.text)
            // the icon's <text> (the count-in's «4», left out by tools/native_icons.py), centred at x 6.5 of 24
            if (text != null) Text(text, Modifier.align(BiasAlignment(6.5f / 12 - 1, 0.15f)), color = palette.text,
                fontSize = (size * .5f * 14 / 24).sp, fontWeight = FontWeight.Bold, lineHeight = (size * .5f * 14 / 24).sp)
        }
    }
}

/** The name the user gave, else the source's title, else what was typed (app.js projectName). */
fun projectName(p: JSONObject): String = p.optString("name").takeIf { !p.isNull("name") && it.isNotBlank() }
    ?: p.optString("title").takeIf { it.isNotBlank() } ?: p.optString("input_value")

@Composable
private fun Tabs(projects: List<JSONObject>, selected: String?, select: (String) -> Unit, all: @Composable () -> Unit) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SquareButton(Icons.sets, "Song sets") {}
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in projects) {
                val id = p.getString("project_id")
                val on = id == selected
                val active = p.getString("job_status") in ACTIVE
                Box(Modifier.height(36.dp).widthIn(max = 220.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (on) palette.accent.copy(alpha = .12f) else palette.panel.copy(alpha = .82f))
                    .border(BorderStroke(1.dp, if (on) palette.accent else palette.line), RoundedCornerShape(10.dp))
                    .clickable { select(id) }) {
                    if (active) Box(Modifier.fillMaxWidth(p.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)).height(36.dp).background(palette.accent.copy(alpha = .14f)))
                    Text(projectName(p), Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp), color = if (on) palette.text else palette.textSoft,
                        fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textDecoration = null)
                }
            }
        }
        if (projects.isNotEmpty()) all()
    }
}

@Composable
private fun Empty() {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.music, null, Modifier.size(40.dp), tint = palette.faint)
        Spacer(Modifier.height(12.dp))
        Text("Open an audio file or drop it into the window to start.", color = palette.muted, fontSize = 14.sp)
    }
}


/** A project being downloaded or separated (app.js renderJobProgress): the stage, share and time left over the bar,
 *  ✕ beside it; a failed or cancelled one shows its status. */
@Composable
private fun Progress(backend: Backend, p: JSONObject, changed: () -> Unit) {
    val palette = LocalPalette.current
    val cancel = cancelling(backend, changed)
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(projectName(p), color = palette.text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        val status = p.getString("job_status")
        if (status !in ACTIVE) return@Column Text(STATES[status] ?: status, color = if (status == "failed") palette.danger else palette.muted, fontSize = 14.sp)
        val percent = Math.round(p.optDouble("progress", 0.0) * 100)
        val eta = (p.opt("eta_seconds") as? Number)?.toDouble()?.let {
            if (status == "separating") " · ${minutes(it)} left" else " · separation will take ${minutes(it)}"
        }.orEmpty()
        Text("${STATES[status] ?: status} · $percent%$eta", color = palette.muted, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LinearProgressIndicator(progress = { percent / 100f }, Modifier.weight(1f), color = palette.accent, trackColor = palette.line)
            SquareButton(Icons.close, "Cancel", 30) {
                cancel(JSONObject().put("kind", "job").put("job_id", p.getString("job_id")).put("title", projectName(p)).put("status", status))
            }
        }
    }
}
