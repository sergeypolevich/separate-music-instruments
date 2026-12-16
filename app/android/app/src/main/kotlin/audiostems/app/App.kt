package audiostems.app

import android.app.Application
import android.content.Context
import android.system.Os

/** Runs before everything else in the process: ONNX Runtime's builds send usage events to Microsoft unless told not to. */
class App : Application() {
    override fun attachBaseContext(base: Context) {
        Os.setenv("ORT_DISABLE_TELEMETRY", "1", true)
        super.attachBaseContext(base)
    }
}
