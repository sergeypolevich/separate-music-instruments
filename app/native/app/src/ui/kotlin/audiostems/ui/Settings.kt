package audiostems.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The look the user chose (index.html «Appearance»): night or day and the accent's hue, kept in [Prefs]. */
class Look(val night: Boolean, val hue: Float) {
    val palette get() = if (night) night(hue) else light(hue)

    companion object {
        const val DEFAULT_HUE = 197f
        fun read(prefs: Prefs) = Look(prefs.string("theme", "night") != "light", prefs.float("accent-hue", DEFAULT_HUE))
    }
}

/** «Settings» (index.html #screen-settings): the appearance, which applies at once, and the disk space. */
@Composable
fun SettingsDialog(backend: Backend, look: Look, changeLook: (Look) -> Unit, close: () -> Unit) {
    val palette = LocalPalette.current
    fun set(next: Look) {
        backend.prefs.put("theme", if (next.night) "night" else "light")
        backend.prefs.put("accent-hue", next.hue.toDouble())
        changeLook(next)
    }
    Sheet("Settings", "Close settings", close) {
        Heading("Appearance")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Theme", Modifier.width(120.dp), color = palette.textSoft, fontSize = 13.sp)
            Choice(Icons.moon, "Night theme", look.night) { set(Look(true, look.hue)) }
            Choice(Icons.sun, "Day theme", !look.night) { set(Look(false, look.hue)) }
        }
        Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Accent colour", Modifier.width(120.dp), color = palette.textSoft, fontSize = 13.sp)
            Fader(look.hue, 0f..360f, "Accent colour", 1f) { set(Look(look.night, it)) }
        }
        Spacer(Modifier.height(28.dp))
        Disk(backend)
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(bottom = 12.dp), color = LocalPalette.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Choice(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, click: () -> Unit) {
    val palette = LocalPalette.current
    Icon(icon, label, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
        .background(if (on) palette.accent.copy(alpha = .18f) else palette.panel)
        .border(1.dp, if (on) palette.accent else palette.line, RoundedCornerShape(10.dp))
        .semantics { role = Role.RadioButton; selected = on }.clickable(onClick = click).padding(10.dp), tint = palette.text)
}

/** «Disk space» (GET /api/v1/storage): what the projects, leftovers, temporary files and models take; «Clean up»
 *  removes leftovers and temporary files after a confirmation, not while a separation runs. */
@Composable
private fun Disk(backend: Backend) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) { storage = withContext(Dispatchers.IO) { runCatching { backend.call("GET", "storage") as JSONObject }.getOrNull() } }
    Heading("Disk space")
    val s = storage ?: return Text("Counting…", color = palette.muted, fontSize = 12.sp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((label, key) in listOf("Projects" to "projects_bytes", "Files without a project" to "unused_bytes",
            "Temporary files" to "temp_bytes", "Separation models" to "models_bytes")) Row {
            Text(label, Modifier.width(220.dp), color = palette.textSoft, fontSize = 13.sp)
            Text(formatBytes(s.optLong(key)), color = palette.text, fontSize = 13.sp)
        }
    }
    val leftovers = s.optLong("unused_bytes") + s.optLong("temp_bytes")
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button("Clean up", enabled = leftovers > 0 && !s.optBoolean("busy")) { asking = true }
        Text(message, color = palette.muted, fontSize = 11.sp)
    }
    if (asking) AlertDialog(onDismissRequest = { asking = false }, containerColor = palette.panel,
        title = { Text("Clean up?", color = palette.text) },
        text = { Text("Files without a project and temporary files will be deleted (${formatBytes(leftovers)}). Projects stay.", color = palette.muted) },
        confirmButton = { TextButton(onClick = {
            asking = false
            scope.launch {
                message = try {
                    val freed = withContext(Dispatchers.IO) { backend.call("POST", "storage/cleanup", JSONObject().put("confirmed", true)) as JSONObject }
                    "Freed ${formatBytes(freed.optLong("freed_bytes"))}"
                } catch (e: Backend.Failed) { e.message.orEmpty() }
                reload++
            }
        }) { Text("Clean up", color = palette.danger) } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel", color = palette.textSoft) } })
}

/** The page's HOTKEYS (app.js), as «Keyboard shortcuts» lists them: the action, then its keys. */
private val HOTKEYS = listOf(
    "Play / pause" to "Space, Enter", "Back / forward 5 seconds" to "←, →", "To the start" to "Home",
    "To the start and pause" to "Backspace", "Next / previous stem, in a loop" to "Tab, Shift+Tab", "Open tab 1–9" to "1–9",
    "Tab: previous / next" to "Q, W", "Select Vocal, Drums, Bass, Guitar, Piano, Other" to "V, D, B, G, P, O",
    "Solo the selected stem" to "S", "Mute the selected stem" to "M", "Selected stem volume +10% / −10%" to "+, −",
    "Master volume +5% / −5%" to "↑, ↓",
    "Open a file or find a song" to if (System.getProperty("os.name").orEmpty().startsWith("Mac")) "⌘F" else "Ctrl+F",
    "New line in the search field" to "Shift+Enter", "Clear loop" to "Esc", "Close the window" to "Esc",
)

@Composable
fun HelpDialog(close: () -> Unit) {
    val palette = LocalPalette.current
    Sheet("Keyboard shortcuts", "Close help", close) {
        for ((action, keys) in HOTKEYS) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(action, color = palette.textSoft, fontSize = 13.sp)
            Text(keys, color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
