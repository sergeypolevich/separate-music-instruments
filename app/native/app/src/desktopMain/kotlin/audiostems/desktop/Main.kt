package audiostems.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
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

/** The system's «Open» dialog, several audio files at once (the page's file input). */
private fun pickFiles(owner: Frame): List<File> = FileDialog(owner, "Open audio file", FileDialog.LOAD).run {
    isMultipleMode = true
    isVisible = true  // modal: returns once the user chose or cancelled
    files.toList()
}

/** `--home <folder>`: the app over the projects in <folder>/projects (shortcut: the phones' store until the desktop's
 *  own reads ~/Einspila, version 36); `<stems folder> [--measure] [--mute]`: the playback prototype tools/measure runs. */
fun main(args: Array<String>) {
    val home = args.indexOf("--home").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    val started = ProcessHandle.current().info().startInstant().get().toEpochMilli() / 1000.0
    application {
        Window(onCloseRequest = ::exitApplication, title = "Einspila", state = rememberWindowState(width = 1400.dp, height = 900.dp)) {
            if (home != null) {
                val backend = remember {
                    val store = ProjectStore(File(home, "projects"))
                    // shortcut: without the Python app (audio_stems and its .venv) projects wait queued; an installer brings it (version 41)
                    val worker = DesktopWorker.find(File(System.getProperty("user.dir")))?.let { DesktopWorker(store, it).also(DesktopWorker::start) }
                    Backend(Prefs(File(home, "settings.json"))) { picked -> LocalApi(store, picked = picked, sources = Sources.read, queued = { worker?.wake() }) }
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
                Themed(night()) { EinspilaApp(backend, pick = { pickFiles(window) }, dropped = dropped) }
            } else {
                val folder = File(args.firstOrNull { !it.startsWith("--") } ?: error("usage: --home <folder> | <stems folder> [--measure] [--mute]"))
                App(stemFiles(folder), "--measure" in args, "--mute" in args, started, ::exitApplication)
            }
        }
    }
}
