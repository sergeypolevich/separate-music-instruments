package audiostems.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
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
import org.json.JSONArray
import org.json.JSONObject

/** The page's words for a job's status (app.js stateDescriptions). */
val STATES = mapOf("queued" to "Queued", "searching" to "Finding the source", "downloading" to "Downloading audio",
    "downloaded" to "Audio downloaded", "separating" to "Separating stems", "completed" to "Done", "failed" to "Processing failed",
    "cancelled" to "Task cancelled")
private val WORKING = setOf("searching", "downloading", "separating", "running")

/** As the page's formatMinutes. */
fun minutes(seconds: Double) = if (seconds < 60) "less than a minute" else "~${Math.round(seconds / 60)} min"

/** The queue (GET /api/v1/queue): a ring in the header, hidden while empty, filled with the running task's share
 *  (turning while it has none), and a list with a cancel button for each task. [changed] after a cancel; a new
 *  [version] looks again at once. */
@Composable
fun Queue(backend: Backend, version: Int, changed: () -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<JSONObject>()) }
    var open by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(refresh, version) {  // version: the projects were reloaded (a song added)
        while (true) {
            items = withContext(Dispatchers.IO) { runCatching { (backend.call("GET", "queue") as JSONArray).let { a -> (0 until a.length()).map(a::getJSONObject) } }.getOrDefault(items) }
            if (items.isEmpty()) open = false
            delay(if (items.isEmpty()) 10_000 else 2_000)
        }
    }
    val cancel = cancelling(backend) { refresh++; changed() }
    if (items.isEmpty()) return
    val current = items.firstOrNull { it.getString("status") in WORKING && it.optDouble("progress", 0.0) > 0 }
    val label = "Queue: ${items.size} task" + if (items.size == 1) "" else "s"
    Box {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = label) { open = !open }
            .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            val share = current?.let { maxOf(.02f, it.optDouble("progress").toFloat()) }
            val turn = if (share == null) rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing))).value else 0f
            Canvas(Modifier.size(22.dp)) {
                val stroke = 3.dp.toPx()
                val inset = stroke / 2 + 1.5.dp.toPx()
                val box = Size(size.width - 2 * inset, size.height - 2 * inset)
                val at = androidx.compose.ui.geometry.Offset(inset, inset)
                drawArc(palette.line, 0f, 360f, false, at, box, style = Stroke(stroke))
                rotate(turn) { drawArc(palette.accent, -90f, 360f * (share ?: .25f), false, at, box, style = Stroke(stroke, cap = StrokeCap.Round)) }
            }
        }
        if (open) Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, with(LocalDensity.current) { 42.dp.roundToPx() }), onDismissRequest = { open = false }, properties = PopupProperties(focusable = true)) {
            Column(Modifier.width(380.dp).clip(RoundedCornerShape(12.dp)).background(palette.panel)
                .border(1.dp, palette.lineStrong, RoundedCornerShape(12.dp)).padding(6.dp)) {
                for (item in items) QueueRow(item) { cancel(item) }
            }
        }
    }
}

/** Cancels a queue item (kind, job_id or project_id, title, status), as app.js cancelTask: one that runs loses its
 *  progress, so that one asks first. [done] after the cancel. */
@Composable
fun cancelling(backend: Backend, done: () -> Unit): (JSONObject) -> Unit {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<JSONObject?>(null) }
    fun cancel(item: JSONObject) = scope.launch {
        withContext(Dispatchers.IO) {
            runCatching {
                if (item.getString("kind") == "upgrade") backend.call("DELETE", "projects/${item.getString("project_id")}/upgrade")
                else backend.call("POST", "jobs/${item.getString("job_id")}/cancel")
            }
        }
        done()
    }
    asking?.let { item ->
        val title = item.getString("title")
        val what = if (item.getString("kind") == "upgrade") "the quality improvement of “$title”" else "“$title”"
        AlertDialog(onDismissRequest = { asking = null }, containerColor = palette.panel,
            title = { Text("Cancel $what?", color = palette.text) },
            text = { Text("What is already done will be lost.", color = palette.muted) },
            confirmButton = { TextButton(onClick = { asking = null; cancel(item) }) { Text("Cancel task", color = palette.danger) } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel", color = palette.textSoft) } })
    }
    return { item -> if (item.getString("status") in WORKING) asking = item else cancel(item) }
}

@Composable
private fun QueueRow(item: JSONObject, cancel: () -> Unit) {
    val palette = LocalPalette.current
    val status = item.getString("status")
    val share = if (status in WORKING) item.optDouble("progress", 0.0).toFloat() else 0f
    val left = (item.opt("eta_seconds") as? Number)?.let { " · ${minutes(it.toDouble())} left" }.orEmpty()
    val text = if (item.getString("kind") == "upgrade") "Quality improvement" + (if (status == "queued") " · queued" else "") + left
        else (STATES[status] ?: status) + left
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(RoundedCornerShape(8.dp))
        .drawBehind { drawRect(palette.accent.copy(alpha = .22f), size = Size(size.width * share, size.height)) }
        .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(item.getString("title"), color = palette.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text, color = palette.muted, fontSize = 11.sp)
        }
        Icon(Icons.close, "Cancel: ${item.getString("title")}", Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = cancel).padding(6.dp), tint = palette.muted)
    }
}
