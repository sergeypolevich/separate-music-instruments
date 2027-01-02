package audiostems.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val FINISHED = setOf("completed", "failed", "cancelled")

/** The list of every project (the button right of the tabs, app.js renderTabList): a click opens one, ✕ deletes
 *  it after a question; one still being worked on is cancelled first. [changed] after a deletion. */
@Composable
fun AllProjects(backend: Backend, projects: List<JSONObject>, selected: String?, select: (String) -> Unit, changed: () -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Pair<JSONObject, Long?>?>(null) }  // the project and, when finished, its size
    var error by remember { mutableStateOf<String?>(null) }
    Box {
        SquareButton(Icons.menu, "All projects") { open = !open }
        if (open) Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, with(LocalDensity.current) { 44.dp.roundToPx() }),
            onDismissRequest = { open = false }, properties = PopupProperties(focusable = true)) {
            Column(Modifier.width(380.dp).heightIn(max = 480.dp).clip(RoundedCornerShape(12.dp)).background(palette.panel)
                .border(1.dp, palette.lineStrong, RoundedCornerShape(12.dp)).verticalScroll(rememberScrollState()).padding(6.dp)) {
                for (p in projects) {
                    val id = p.getString("project_id")
                    val name = projectName(p)
                    val share = if (p.getString("job_status") in FINISHED) 0f else p.optDouble("progress", 0.0).toFloat()
                    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (id == selected) palette.accent.copy(alpha = .12f) else palette.panel)
                        .drawBehind { drawRect(palette.accent.copy(alpha = .22f), size = Size(size.width * share, size.height)) }
                        .semantics { this.selected = id == selected }
                        .clickable { open = false; select(id) }.padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), color = palette.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.close, "Delete: $name", Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).clickable {
                            scope.launch {
                                // the list has no sizes; the project's own record has them, as for the bin
                                asking = p to if (p.getString("job_status") in FINISHED)
                                    withContext(Dispatchers.IO) { runCatching { backend.project(id).optLong("disk_bytes") }.getOrDefault(0L) } else null
                            }
                        }.padding(6.dp), tint = palette.muted)
                    }
                }
            }
        }
    }
    asking?.let { (p, bytes) ->
        val name = projectName(p)
        fun delete() = scope.launch {
            asking = null
            error = withContext(Dispatchers.IO) {
                try {
                    if (bytes == null) cancelled(backend, p)
                    runCatching { backend.call("DELETE", "projects/${p.getString("project_id")}") }
                        .exceptionOrNull()?.takeIf { (it as? Backend.Failed)?.status != 404 }?.message  // gone already: deleted with its cancel
                } catch (e: Backend.Failed) { e.message }
            }
            changed()
        }
        AlertDialog(onDismissRequest = { asking = null }, containerColor = palette.panel,
            title = { Text(if (bytes == null) "Cancel and delete the project?" else "Delete the project?", color = palette.text) },
            text = { Text(if (bytes == null) "“$name” is still processing: the processing will stop, the project and its files will be deleted."
                else "This frees ${formatBytes(bytes)}.", color = palette.muted) },
            confirmButton = { TextButton(onClick = { delete() }) { Text(if (bytes == null) "Cancel and delete" else "Delete", color = palette.danger) } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel", color = palette.textSoft) } })
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, containerColor = palette.panel, text = { Text(message, color = palette.text) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK", color = palette.textSoft) } })
    }
}

/** Cancels a project's job and waits (up to 30 s) until the worker has stopped it: a waiting one is deleted at once. */
private suspend fun cancelled(backend: Backend, p: JSONObject) {
    val answer = backend.call("POST", "jobs/${p.getString("job_id")}/cancel") as JSONObject
    if (answer.optString("state") == "deleted") return
    repeat(60) {
        val status = runCatching { backend.project(p.getString("project_id")).getJSONObject("job").getString("status") }.getOrNull() ?: return
        if (status in FINISHED) return
        delay(500)
    }
}
