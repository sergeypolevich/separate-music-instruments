package audiostems.android

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import audiostems.ui.App
import audiostems.ui.stemFiles
import java.io.File

/** The stems in the app's own folder (Android/data/<package>/files/stems, put there by adb); extras `measure`
 *  and `mute` as the desktop's --measure and --mute. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val started = (System.currentTimeMillis() - (SystemClock.uptimeMillis() - Process.getStartUptimeMillis())) / 1000.0
        val files = stemFiles(File(getExternalFilesDir(null), "stems"))
        setContent {
            App(files, intent.getBooleanExtra("measure", false), intent.getBooleanExtra("mute", false), started, ::finish)
        }
    }
}
