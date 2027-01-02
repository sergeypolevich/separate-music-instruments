package audiostems.ui

import androidx.compose.ui.window.ComposeUIViewController
import audiostems.api.LocalApi
import audiostems.api.ProjectStore
import audiostems.app.Sources
import java.io.File
import platform.UIKit.UIViewController

/** The app's screen for the Xcode app (../ios): projects and settings in [home] (the app's Documents folder).
 *  shortcut: no file chooser and no separation yet, projects wait queued; both come with the iPhone's worker (version 42) */
fun MainViewController(home: String): UIViewController {
    val store = ProjectStore(File(home, "projects"))
    val backend = Backend(Prefs(File(home, "settings.json"))) { picked -> LocalApi(store, picked = picked, sources = Sources.read) }
    return ComposeUIViewController { EinspilaApp(backend) }
}
