package audiostems.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** What to do with a dialog's work: the ids the API answered, to open the first new project. */
typealias Added = (jobIds: List<String>) -> Unit

/** «What shall we separate?» (index.html #search-overlay): the user's files, or songs by title or link, one per
 *  line. [pick] is the platform's file chooser (none: no button); [files] are dropped ones to upload at once. */
@Composable
fun AddDialog(backend: Backend, pick: (() -> List<File>)?, files: List<File>, close: () -> Unit, added: Added) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun upload(chosen: List<File>) {
        if (chosen.isEmpty() || busy) return
        busy = true
        scope.launch {
            var created: JSONObject? = null
            try {
                for (file in chosen) {
                    message = "Uploading “${file.name}”…"; error = false
                    created = try {
                        withContext(Dispatchers.IO) { backend.upload(file) }
                    } catch (e: Backend.Failed) { throw Backend.Failed(e.status, "“${file.name}”: ${e.message}") }
                }
                created?.let { added(ids(it)) }
            } catch (e: Backend.Failed) { message = e.message ?: ""; error = true }
            busy = false
        }
    }
    fun submit() {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) { message = "Enter a song title or a link."; error = true; return }
        if (busy) return
        busy = true; message = "Adding to the queue…"; error = false
        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) { backend.add(lines) }
                added(ids(created))
            } catch (e: Backend.Failed) {
                // the API names the problem with a link in English; the only place the dialog mentions YouTube (app.js)
                message = if (e.message.orEmpty().contains("URL")) "This link does not fit: YouTube links are supported (youtube.com, youtu.be)." else e.message.orEmpty()
                error = true
            }
            busy = false
        }
    }
    LaunchedEffect(files) { upload(files) }

    Sheet("What shall we separate?", "Close search", { if (!busy) close() }) {
            if (pick != null) {
                Button("Open audio file", enabled = !busy) { upload(pick()) }
                Text("Or drop files into the window.", Modifier.padding(top = 6.dp), color = palette.faint, fontSize = 10.sp)
                Row(Modifier.padding(top = 22.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f).height(1.dp).background(palette.line))
                    Text("or find a song", color = palette.faint, fontSize = 10.sp)
                    Box(Modifier.weight(1f).height(1.dp).background(palette.line))
                }
            }
            Text("Song title or link", Modifier.padding(bottom = 7.dp), color = palette.textSoft, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            BasicTextField(text, { text = it.take(2048) }, Modifier.fillMaxWidth().heightIn(min = 61.dp, max = 260.dp).focusRequester(focus)
                .semantics { contentDescription = "Song title or link" }
                // Enter adds the songs, Shift+Enter a line (app.js)
                .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed) { submit(); true } else false }
                .clip(RoundedCornerShape(10.dp)).background(palette.input).border(1.dp, palette.line, RoundedCornerShape(10.dp)).padding(12.dp),
                textStyle = TextStyle(color = palette.text, fontSize = 13.sp, lineHeight = 19.sp), cursorBrush = SolidColor(palette.accent),
                decorationBox = { inner -> if (text.isEmpty()) Text("Artist — Song", color = palette.faint, fontSize = 13.sp); inner() })
            Text("Several songs: one per line.", Modifier.padding(top = 6.dp), color = palette.faint, fontSize = 10.sp)
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(message, Modifier.weight(1f), color = if (error) palette.danger else palette.muted, fontSize = 11.sp)
                Button("Add songs", Icons.add, enabled = !busy, onClick = ::submit)
            }
    }
}

/** The page's dialog (.search-overlay, .search-dialog): over a dimmed window, closed by ×, Esc or a click beside it. */
@Composable
fun Sheet(title: String, closeLabel: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }  // Esc reaches the dialog even with nothing in it to focus
    // taps as gestures, not clickable: that would merge the dialog's contents into one node for screen readers
    Box(Modifier.fillMaxSize().background(palette.overlay).focusRequester(focus).focusable()
        .pointerInput(Unit) { detectTapGestures { close() } }
        .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false }
        .padding(horizontal = 18.dp, vertical = 48.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 820.dp).fillMaxWidth().heightIn(min = 420.dp).clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(palette.panelSoft, palette.panel)))
            .border(1.dp, palette.lineStrong, RoundedCornerShape(18.dp))
            .pointerInput(Unit) { detectTapGestures {} }  // a click inside keeps the dialog open
            .verticalScroll(rememberScrollState()).padding(30.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(title, Modifier.weight(1f), color = palette.text, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                TopIcon(Icons.close, closeLabel, close)
            }
            Spacer(Modifier.height(25.dp))
            content()
        }
    }
}

private fun ids(created: JSONObject) = created.getJSONArray("job_ids").let { a -> (0 until a.length()).map(a::getString) }

/** The page's .primary-button: the accent, 40 dp high. */
@Composable
fun Button(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(Modifier.height(40.dp).clip(RoundedCornerShape(9.dp)).background(if (enabled) palette.accent else palette.accent.copy(alpha = .5f))
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = palette.accentInk)
        Text(text, color = palette.accentInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}
