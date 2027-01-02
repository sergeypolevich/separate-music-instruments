package audiostems.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import audiostems.ui.App
import audiostems.ui.stemFiles
import java.io.File

/** `<stems folder> [--measure] [--mute]` */
fun main(args: Array<String>) {
    val folder = File(args.firstOrNull { !it.startsWith("--") } ?: error("usage: <stems folder> [--measure] [--mute]"))
    val started = ProcessHandle.current().info().startInstant().get().toEpochMilli() / 1000.0
    application {
        Window(onCloseRequest = ::exitApplication, title = "Einspila — ${folder.name}",
            state = rememberWindowState(width = 1400.dp, height = 900.dp)) {
            App(stemFiles(folder), "--measure" in args, "--mute" in args, started, ::exitApplication)
        }
    }
}
