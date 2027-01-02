package audiostems.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import audiostems.api.LocalApi
import audiostems.api.ProjectStore
import audiostems.ui.App
import audiostems.ui.Backend
import audiostems.ui.EinspilaApp
import audiostems.ui.Prefs
import audiostems.ui.Themed
import audiostems.ui.night
import audiostems.ui.stemFiles
import java.io.File

/** `--home <folder>`: the app over the projects in <folder>/projects (shortcut: the phones' store until the desktop's
 *  own reads ~/Einspila, version 36); `<stems folder> [--measure] [--mute]`: the playback prototype tools/measure runs. */
fun main(args: Array<String>) {
    val home = args.indexOf("--home").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    val started = ProcessHandle.current().info().startInstant().get().toEpochMilli() / 1000.0
    application {
        Window(onCloseRequest = ::exitApplication, title = "Einspila", state = rememberWindowState(width = 1400.dp, height = 900.dp)) {
            if (home != null) {
                val backend = Backend(LocalApi(ProjectStore(File(home, "projects"))), Prefs(File(home, "settings.json")))
                Themed(night()) { EinspilaApp(backend) }
            } else {
                val folder = File(args.firstOrNull { !it.startsWith("--") } ?: error("usage: --home <folder> | <stems folder> [--measure] [--mute]"))
                App(stemFiles(folder), "--measure" in args, "--mute" in args, started, ::exitApplication)
            }
        }
    }
}
