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
import audiostems.api.LocalApi
import audiostems.api.ModelFile
import audiostems.api.Page
import audiostems.api.ProjectStore
import audiostems.api.Worker
import audiostems.engine.OrtCore
import audiostems.engine.OrtMasks
import audiostems.engine.Weights
import org.json.JSONArray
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

    const val ROFORMER_SHA256 = "24e7d35ee9c64415673d3fd33e06a67cac2c103c5df6267ba1576459c775916e"
    @Volatile private var roformer: ModelFile? = null

    /** BS-RoFormer SW's float32 checkpoint (audio-separator's release, 700 MB), fetched on the first «Improve quality»;
     *  the network without its weights is in the app's assets (tools/android_models/split_weights.py). */
    fun roformer(context: Context): ModelFile = roformer ?: synchronized(this) {
        roformer ?: ModelFile(java.io.File(context.getExternalFilesDir(null), "BS-Roformer-SW.ckpt"),
            "https://github.com/nomadkaraoke/python-audio-separator/releases/download/model-configs/BS-Roformer-SW.ckpt",
            ROFORMER_SHA256, 699_412_152).also { roformer = it }
    }

    /** The page's dictionary in the user's language (their choice in the page, else the phone's), for texts the
     *  app shows itself: a notification, a toast. Empty in English. */
    fun dictionary(context: Context): JSONObject {
        val read = { path: String -> runCatching { context.assets.open(path).use { String(it.readBytes()) } }.getOrNull() }
        val cookie = android.webkit.CookieManager.getInstance().getCookie("https://${MainActivity.HOST}/")?.split(";")
            ?.map { it.trim().split("=", limit = 2) }?.firstOrNull { it[0] == Page.COOKIE }?.getOrNull(1)
        val code = Page.choose(cookie, context.resources.configuration.locales.toLanguageTags(), Page.offered(read))
        return read("i18n/$code.json")?.let(::JSONObject) ?: JSONObject()
    }

    /** Starts the service when a project or an improvement waits or was cut off mid-run. */
    fun separate(context: Context) {
        if (store(context).all().any { it.getJSONObject("job").getString("status") in setOf("queued", "searching", "downloading", "downloaded", "separating")
                || it.optJSONObject("upgrade_job")?.optString("status") in setOf("queued", "running") }) {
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
    private var words = JSONObject()
    @Volatile private var downloading = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        words = Projects.dictionary(this)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, translate("Separation"), NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        startForeground(NOTIFICATION, notification(translate("Separating stems")), type)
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
        words = Projects.dictionary(this) // the user may have changed the language since the service started
        val power = getSystemService(PowerManager::class.java)
        val worker = Worker(store, ::decode, ::core, { Log.e("AudioStems", "separation failed", it) }, Projects.log(this),
            { wav, flac -> encodeFlac(wav, flac) }, Projects.model(this), hot = { power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE },
            fetch = Sources.fetch, upgradeModel = Projects.roformer(this), masks = ::masks)
        var shown = 0L
        val progress = { share: Double ->
            downloading = share < 1.0
            // Android drops a notification's updates beyond about ten a second, the last one too: two a second
            if (downloading && System.nanoTime() - shown > 500_000_000) {
                shown = System.nanoTime()
                show(translate("Downloading the separation model: {percent}%").replace("{percent}", "${(share * 100).toInt()}"), share)
            }
        }
        Projects.model(this).progress = progress
        Projects.roformer(this).progress = progress
        val ticker = thread(name = "notification") { // the song, its progress and time left, as the page's queue has them
            val api = LocalApi(store)
            try {
                while (true) {
                    if (!downloading) api.handle("GET", "/api/v1/queue").body.use { JSONArray(String(it.readBytes())) }
                        .let { queue -> (0 until queue.length()).map(queue::getJSONObject).firstOrNull { it.getString("status") in setOf("searching", "downloading", "separating", "running") } }
                        ?.let(::showSong)
                    Thread.sleep(2000)
                }
            } catch (_: InterruptedException) {
            }
        }
        wake.acquire(12 * 60 * 60 * 1000L) // released below; the limit only guards against a hang
        try {
            while (true) {
                if (worker.runNext()) continue
                synchronized(lock) {
                    // an upload made just now is either seen here or starts a new run
                    if (store.nextQueued() != null || worker.nextUpgrade() != null) return@synchronized
                    running = false
                    stopSelf(lastStart)
                }
                if (!running) break
            }
        } finally {
            ticker.interrupt()
            if (wake.isHeld) wake.release()
        }
    }

    private fun showSong(item: JSONObject) {
        val title = item.getString("title")
        val paused = store().read(item.getString("project_id"))?.optBoolean("paused") == true
        val text = if (item.getString("status") !in setOf("separating", "running")) translate("Downloading audio") + ": " + title else if (paused) translate("Paused until the phone cools down: {title}").replace("{title}", title) else {
            val left = item.opt("eta_seconds") as? Number
            translate("Separating: {title}").replace("{title}", title) + (left?.let { " · " + translate("{time} left").replace("{time}", minutes(it.toLong())) } ?: "")
        }
        show(text, item.optDouble("progress", 0.0))
    }

    /** As the page's formatMinutes. */
    private fun minutes(seconds: Long) = if (seconds < 60) translate("less than a minute")
        else translate("~{n} min").replace("{n}", "${Math.round(seconds / 60.0)}")

    private fun show(text: String, share: Double) =
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(text, (share * 100).toInt()))

    private fun store() = Projects.store(this)
    private fun translate(text: String) = words.optString(text, text)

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

    /** BS-RoFormer for «Improve quality», its weights built from the checkpoint into a float32 cache (700 MB) the
     *  first time; built for each improvement and freed after it. */
    private fun masks(): OrtMasks {
        val recipes = assets.open("bs_roformer_weights.json").bufferedReader().use { it.readText() }
        val key = java.security.MessageDigest.getInstance("SHA-256").digest((recipes + Projects.ROFORMER_SHA256).toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
        val folder = getExternalFilesDir(null)!!
        folder.listFiles { f -> f.name.startsWith("bs_roformer-") && f.name != "bs_roformer-$key.f32" }?.forEach { it.delete() }
        val weights = Weights.fromCheckpoint(Projects.roformer(this).file, JSONObject(recipes), File(folder, "bs_roformer-$key.f32"))
        return OrtMasks(assets.open("bs_roformer_graph.onnx").use { it.readBytes() }, weights)
    }

    private fun notification(text: String, percent: Int? = null): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Audio Stems").setContentText(text).setContentIntent(open).setOngoing(true)
            .apply { if (percent != null) setProgress(100, percent, false) }.build()
    }

    private companion object {
        const val CHANNEL = "separation"
        const val NOTIFICATION = 1
    }
}
