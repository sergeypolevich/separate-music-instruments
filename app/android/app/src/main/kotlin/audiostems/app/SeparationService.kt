package audiostems.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import audiostems.api.EventLog
import audiostems.api.ModelFile
import audiostems.api.ProjectStore
import audiostems.api.Worker
import audiostems.engine.OrtCore
import audiostems.engine.Weights
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/** The projects folder, one store for the page's API and the service: its writes are synchronized. */
object Projects {
    @Volatile private var store: ProjectStore? = null
    @Volatile private var log: EventLog? = null

    fun store(context: Context): ProjectStore = store ?: synchronized(this) {
        store ?: ProjectStore(context.getExternalFilesDir("projects")!!).also { store = it }
    }

    /** The app's log, files/logs/app.jsonl: adb pull reads it from Android/data/<package>/files/logs. */
    fun log(context: Context): EventLog = log ?: synchronized(this) {
        log ?: EventLog(java.io.File(context.getExternalFilesDir("logs"), "app.jsonl")).also { log = it }
    }

    const val MODEL_SHA256 = "d9fa14133cfcc034a6758923bb3a8ca9f8dfd0b582134643bbf83f72c17576dd"
    @Volatile private var model: ModelFile? = null

    /** The htdemucs weights, the author's float16 file (adefossez/HTDemucs on Hugging Face), fetched on the first
     *  separation; the network itself, without them, is in the app's assets (tools/android_models/split_weights.py). */
    fun model(context: Context): ModelFile = model ?: synchronized(this) {
        model ?: ModelFile(java.io.File(context.getExternalFilesDir(null), "htdemucs.safetensors"), BuildConfig.MODEL_URL,
            MODEL_SHA256, 84_025_440).also { model = it }
    }

    /** Starts the service when a project waits or was cut off mid-run. */
    fun separate(context: Context) {
        if (store(context).all().any { it.getJSONObject("job").getString("status") in setOf("queued", "separating") }) {
            context.startForegroundService(Intent(context, SeparationService::class.java))
        }
    }
}

/**
 * Separates the queue in the background (a foreground service, so Android lets it run with the screen off and
 * the app closed), then stops. The page follows the projects' progress through the local API.
 */
class SeparationService : Service() {
    private val lock = Any()
    private var running = false
    private var lastStart = 0
    private lateinit var wake: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Separation", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        startForeground(NOTIFICATION, notification("Separating…"), type)
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AudioStems:separation")
        Worker(Projects.store(this), ::decode, ::core).recover() // once per service: nothing else runs yet
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(lock) {
            lastStart = startId
            if (!running) { running = true; thread(name = "separation") { work() } }
        }
        return START_NOT_STICKY
    }

    private fun work() {
        val store = Projects.store(this)
        val worker = Worker(store, ::decode, ::core, { Log.e("AudioStems", "separation failed", it) }, Projects.log(this), { wav, flac -> encodeFlac(wav, flac) }, Projects.model(this))
        var title = ""
        var shown = 0L
        Projects.model(this).progress = { share ->
            // Android drops a notification's updates beyond about ten a second, the last one too: two a second
            if (share >= 1.0 || System.nanoTime() - shown > 500_000_000) {
                shown = System.nanoTime()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION,
                    notification(if (share < 1.0) "Downloading the separation model: ${(share * 100).toInt()}%" else "Separating: $title"))
            }
        }
        wake.acquire(12 * 60 * 60 * 1000L) // released below; the limit only guards against a hang
        try {
            while (true) {
                store.nextQueued()?.let { project ->
                    title = if (project.isNull("name")) project.getString("title") else project.getString("name")
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification("Separating: $title"))
                }
                if (worker.runNext()) continue
                synchronized(lock) {
                    // an upload made just now is either seen here or starts a new run
                    if (store.nextQueued() != null) return@synchronized
                    running = false
                    stopSelf(lastStart)
                }
                if (!running) break
            }
        } finally {
            if (wake.isHeld) wake.release()
        }
    }

    private fun core(): OrtCore {
        var at = System.nanoTime()
        fun lap() = ((System.nanoTime() - at) / 1e7).toLong() / 100.0
        val recipes = assets.open("htdemucs_weights.json").bufferedReader().use { it.readText() }
        // the built weights kept as float32 (168 MB) under a name that changes with the recipes and the weights file
        val key = java.security.MessageDigest.getInstance("SHA-256").digest((recipes + Projects.MODEL_SHA256).toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
        val folder = getExternalFilesDir(null)!!
        folder.listFiles { f -> f.name.startsWith("htdemucs-") && f.name != "htdemucs-$key.f32" }?.forEach { it.delete() }
        val weights = Weights.cached(Projects.model(this).file, JSONObject(recipes).getJSONObject("constants"), File(folder, "htdemucs-$key.f32"))
        val built = lap()
        at = System.nanoTime()
        return OrtCore.withWeights(assets.open("htdemucs_graph.onnx").use { it.readBytes() }, weights).also {
            Projects.log(this).write("network_built", mapOf("weights_seconds" to built, "session_seconds" to lap()))
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        // shortcut: English only; localize with the app's strings before release
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Audio Stems").setContentText(text).setContentIntent(open).setOngoing(true).build()
    }

    private companion object {
        const val CHANNEL = "separation"
        const val NOTIFICATION = 1
    }
}
