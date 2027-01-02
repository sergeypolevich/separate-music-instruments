package audiostems.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import audiostems.api.Analyses
import audiostems.api.LocalApi
import audiostems.app.Sources
import audiostems.api.ProjectStore
import audiostems.ui.App
import audiostems.ui.Backend
import audiostems.ui.EinspilaApp
import audiostems.ui.Prefs
import audiostems.ui.Themed
import audiostems.ui.night
import audiostems.ui.stemFiles
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import kotlin.concurrent.thread

/** The system's «Open» dialog, several audio files at once (the page's file input). */
private fun pickFiles(owner: Frame): List<File> = FileDialog(owner, "Open audio file", FileDialog.LOAD).run {
    isMultipleMode = true
    isVisible = true  // modal: returns once the user chose or cancelled
    files.toList()
}

/** No arguments: the app over <data home>/Native, with the desktop's library (Library.dataHome) shown over its own files
 *  (Library). `--home <folder>`: over <folder> alone (tests, screenshots). `<stems folder> [--measure] [--mute]`:
 *  the playback prototype tools/measure runs. */
fun main(args: Array<String>) {
    val given = args.indexOf("--home").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    val prototype = if (given == null) args.firstOrNull { !it.startsWith("--") } else null
    val home = given ?: File(Library.dataHome(File(System.getProperty("user.home"))), "Native")
    val started = ProcessHandle.current().info().startInstant().get().toEpochMilli() / 1000.0
    application {
        Window(onCloseRequest = ::exitApplication, title = "Einspila", state = rememberWindowState(width = 1400.dp, height = 900.dp)) {
            if (prototype == null) {
                var revision by remember { mutableStateOf(0) }
                val backend = remember {
                    val store = ProjectStore(File(home, "projects"))
                    // shortcut: beats of the library's projects only (Library); finding new ones comes with the Python analysis
                    val analyses = Analyses(store)
                    // shortcut: without the Python app (audio_stems and its .venv) projects wait queued; an installer brings it (version 41)
                    val app = DesktopWorker.find(File(System.getProperty("user.dir")))
                    val worker = app?.let { DesktopWorker(store, it).also(DesktopWorker::start) }
                    if (given == null && app != null) thread(isDaemon = true, name = "library") {
                        runCatching { Library.import(store, app) }.onFailure { System.err.println("library: ${it.stackTraceToString()}") }
                        revision++
                    }
                    Backend(Prefs(File(home, "settings.json"))) { picked -> LocalApi(store, picked = picked, sources = Sources.read, queued = { worker?.wake() }, analyses = analyses) }
                }
                var dropped by remember { mutableStateOf(emptyList<File>()) }
                DisposableEffect(window) {
                    window.dropTarget = object : DropTarget() {
                        override fun drop(event: DropTargetDropEvent) {
                            event.acceptDrop(DnDConstants.ACTION_COPY)
                            @Suppress("UNCHECKED_CAST")
                            dropped = (event.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File>).filter { it.isFile }
                            event.dropComplete(true)
                        }
                    }
                    onDispose { window.dropTarget = null }
                }
                EinspilaApp(backend, pick = { pickFiles(window) }, dropped = dropped, revision = revision)
            } else {
                val folder = File(prototype)
                App(stemFiles(folder), "--measure" in args, "--mute" in args, started, ::exitApplication)
            }
        }
    }
}
