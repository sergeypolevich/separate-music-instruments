package audiostems.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.ValueCallback
import android.util.Log
import android.view.WindowInsets
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import audiostems.api.Analyses
import audiostems.engine.AllInOne
import audiostems.engine.BeatThis
import audiostems.api.LocalApi
import audiostems.api.Page
import audiostems.api.next
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.net.URLEncoder
import kotlin.concurrent.thread
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The desktop's page (app/web, packaged as assets) in a WebView. Every request goes to the app itself:
 * https://appassets.androidplatform.net is Android's reserved name for that, and as https the page is a secure
 * context (AudioWorklet works). `/` is the page in the user's language, `/api/v1` the local API, the rest web files.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var frame: FrameLayout
    private val api by lazy {
        LocalApi(Projects.store(this), skipsToRangeStart = true,
            // a file the app may not read (a sender that granted no access) is a failed upload, not a crash
            picked = { name -> picks[name]?.let(::next)?.let { runCatching { contentResolver.openInputStream(it) }.getOrNull() } }, queued = { Projects.separate(this) }, share = ::share,
            bodies = { id -> java.io.File(cacheDir, "bodies/$id").takeIf { BODY_ID.matches(id) && it.isFile } },
            exported = { Exports.exists(this, it) }, sources = Sources.read, catalog = ::plugins,
            // a stem or source is read through a decoded WAV in the cache, deleted after; beat_this and the sections'
            // models (tools/android_models/export_beat_this.py, export_sections.py) load for each analysis and are freed after it
            analyses = Analyses(Projects.store(this), { file -> java.io.File.createTempFile("analysis", ".wav", cacheDir)
                .also { f -> runCatching { decode(file, f) }.onFailure { f.delete(); throw it } } }, Projects.log(this),
                { signal, progress -> BeatThis(assets.open("beat_this.onnx").use { it.readBytes() }).use { it.logits(signal, progress) } },
                { spect, frames, progress -> AllInOne.logits(spect, frames, AllInOne.MODELS.map { name -> { assets.open(name).use { it.readBytes() } } }, progress) }),
            version = BuildConfig.VERSION_CODE.toString(), sendReport = ::sendReport, releases = ::releases,
            temp = cacheDir, models = { getExternalFilesDir(null)!!.listFiles { f -> f.isFile }!!.sumOf { it.length() } },
            saveExport = { wav, rate, name ->
                Exports.save(this, wav, rate, name)
                val text = translate("Saved to Music/Einspila: {name}").replace("{name}", name)
                runOnUiThread { android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show() }
            }, memory = ::totalMemory)
    }

    private fun totalMemory() = getSystemService(android.app.ActivityManager::class.java)
        .let { android.app.ActivityManager.MemoryInfo().also(it::getMemoryInfo).totalMem }
    /** The desktop's GitHubReleaseClient: the release list (at most 2 MB), read when the user checks for updates. */
    private fun releases(): String {
        val connection = java.net.URL(LocalApi.RELEASES_URL).openConnection() as java.net.HttpURLConnection
        try {
            connection.connectTimeout = 10_000; connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Einspila-Updater")
            if (connection.responseCode !in 200..299) throw java.io.IOException("GitHub answered ${connection.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val read = input.read(buffer).takeIf { it >= 0 } ?: break
                    out.write(buffer, 0, read)
                    if (out.size() > 2 * 1024 * 1024) throw java.io.IOException("the release list is too large")
                }
            }
            return out.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    /** The desktop's send_report: one POST to the author's receiver (PRIVACY.md); an answer other than 2xx throws. */
    private fun sendReport(report: org.json.JSONObject) {
        val connection = java.net.URL(REPORT_URL).openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000; connection.readTimeout = 15_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", "Einspila")
            connection.outputStream.use { it.write(report.toString().toByteArray()) }
            if (connection.responseCode !in 200..299) throw java.io.IOException("the receiver answered ${connection.responseCode}")
        } finally {
            connection.disconnect()
        }
    }

    // WebView does not hand request bodies to the app: an upload names the file, and the app reads the one picked;
    // files of one name (from different folders) wait in the order they were picked
    private val picks = ConcurrentHashMap<String, ConcurrentLinkedQueue<Uri>>()
    private var choosing: ValueCallback<Array<Uri>>? = null
    private var asking: PermissionRequest? = null // the page's microphone request while Android asks the user

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        // the separation's notification; the service runs without it too
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        if (savedInstanceState == null) Projects.log(this).write("app_started", mapOf("app_version" to packageManager.getPackageInfo(packageName, 0).versionName,
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "soc" to (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null),
            "android_sdk" to Build.VERSION.SDK_INT, "memory_mb" to totalMemory() / 1048576))
        Projects.separate(this)
        lowMemoryWarning()
        web = WebView(this)
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.i("AudioStems", "page: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                return true
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                choosing?.onReceiveValue(null)
                choosing = callback
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE), CHOOSE)
                return true
            }

            // Practice records the user through getUserMedia: the page gets the microphone once Android has given it
            override fun onPermissionRequest(request: PermissionRequest) {
                if (request.resources.toList() != listOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) return request.deny()
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return request.grant(request.resources)
                asking?.deny()
                asking = request
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), MICROPHONE)
            }
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true // the page keeps its settings in localStorage
        web.addJavascriptInterface(Bodies(), "AudioStemsBodies")
        web.addJavascriptInterface(MediaBridge(), "AudioStemsMedia")
        web.addJavascriptInterface(ThemeBridge(), "AudioStemsTheme")
        Media.act = { action, seconds ->
            runOnUiThread { web.evaluateJavascript("window.audioStemsMediaAction&&audioStemsMediaAction(${org.json.JSONObject.quote(action)},$seconds)", null) }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host != HOST) return null
                val path = url.path ?: "/"
                return when {
                    path.startsWith("/api/v1/") -> {
                        val query = url.queryParameterNames.associateWith { url.getQueryParameter(it)!! }
                        val answer = api.handle(request.method, path, query, request.requestHeaders)
                        WebResourceResponse(answer.mime, "utf-8", answer.status, REASONS[answer.status] ?: "OK", answer.headers, answer.body)
                    }
                    path == "/" || path == "/index.html" -> page()
                    else -> asset(path.removePrefix("/"))
                }
            }

            // GitHub's pages (a release's notes, its APK) open in the browser, which downloads the APK; others stay closed
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == HOST) return false
                if (url.scheme == "https" && url.host == "github.com") runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                return true
            }
        }
        // Android 15 draws the app under the status and navigation bars: keep the page clear of them.
        // A WebView does not draw with its own padding, so a frame around it takes it.
        frame = FrameLayout(this).apply { addView(web); setBackgroundColor(0xff101614.toInt()) } // the page's dark --bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(frame)
        if (savedInstanceState == null) web.loadUrl("https://$HOST/") else web.restoreState(savedInstanceState)
        if (savedInstanceState == null) shared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    /** Files sent with «Share» from another app (audio, or video whose sound is taken) become queued projects. */
    private fun shared(intent: Intent) {
        @Suppress("DEPRECATION") // the typed calls need Android 13; the app runs from Android 10
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> return
        }
        add(uris, "shared")
    }

    /** The files as queued projects, made here rather than by the page (which shows them after a reload). */
    private fun add(uris: List<Uri>, event: String) {
        val names = uris.map { uri ->
            val name = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment ?: "audio"
            name.also { keep(it, uri) }
        }
        if (names.isEmpty()) return
        thread {
            val statuses = names.map { api.handle("POST", "/api/v1/uploads", emptyMap(), mapOf("X-Filename" to URLEncoder.encode(it, "UTF-8"))).status }
            Projects.log(this).write(event, mapOf("files" to names.size, "statuses" to statuses.joinToString()))
            runOnUiThread {
                // the page cannot show these errors, as it did not ask: the message in its language instead
                statuses.firstOrNull { it != 202 }?.let { status ->
                    val text = if (status == 413) translate("The file is larger than {limit} MB").replace("{limit}", "${LocalApi.UPLOAD_LIMIT_MB}")
                    else translate("The request failed")
                    android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
                }
                web.reload()
            }
        }
    }

    /** A binary request body (the page's rendered WAV), written here in base64 parts: WebView gives the app none. */
    private inner class Bodies {
        @android.webkit.JavascriptInterface
        fun append(id: String, part: String) {
            if (!BODY_ID.matches(id)) return
            val file = java.io.File(cacheDir, "bodies/$id").apply { parentFile!!.mkdirs() }
            java.io.FileOutputStream(file, true).use { it.write(android.util.Base64.decode(part, android.util.Base64.DEFAULT)) }
        }
    }

    /** What the page plays (app.js reportMedia), for [PlaybackService]; [stop] when no song is open. */
    /** The page's background (its theme-color) behind the system bars, their icons dark on a light page. */
    private inner class ThemeBridge {
        @Suppress("DEPRECATION") // the bars' own colours and the old flags count before Android 15 and 11
        @android.webkit.JavascriptInterface
        fun color(hex: String) {
            val color = runCatching { android.graphics.Color.parseColor(hex) }.getOrNull() ?: return
            val light = android.graphics.Color.red(color) * 299 + android.graphics.Color.green(color) * 587 + android.graphics.Color.blue(color) * 114 > 127_500
            runOnUiThread {
                frame.setBackgroundColor(color)
                if (Build.VERSION.SDK_INT < 35) { window.statusBarColor = color; window.navigationBarColor = color }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bits = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    window.insetsController?.setSystemBarsAppearance(if (light) bits else 0, bits)
                } else window.decorView.systemUiVisibility =
                    if (light) android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
            }
        }
    }

    private inner class MediaBridge {
        @android.webkit.JavascriptInterface
        fun update(title: String, playing: Boolean, position: Double, duration: Double, rate: Double) {
            Media.title = title; Media.playing = playing; Media.position = position; Media.duration = duration; Media.rate = rate
            Media.update(this@MainActivity)
        }

        @android.webkit.JavascriptInterface
        fun stop() {
            Media.stop()
        }
    }

    override fun onDestroy() {
        Media.act = null
        Media.stop()
        super.onDestroy()
    }

    /** The phone's «Share» with the files, lent read-only through [StemsProvider]. */
    private fun share(files: List<Pair<java.io.File, String>>) {
        val uris = files.map { (file, name) -> Uri.parse("content://$packageName.stems/${file.nameWithoutExtension}/${Uri.encode(name)}") }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(if (files.all { it.second.endsWith(".audiostems") }) "application/json" else "audio/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // the grant travels with ClipData: EXTRA_STREAM alone is not granted to the app chosen in the chooser
        send.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        val chooser = Intent.createChooser(send, null) // not back into this app, which takes shared audio as new songs
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(this, MainActivity::class.java)))
        runOnUiThread { startActivity(chooser) }
    }

    /** The store's plugins the phone offers: their manifests from the page's assets, in the manifests' order. */
    private fun plugins() = PLUGINS.mapNotNull { id -> read("plugins/$id/manifest.json")?.let { org.json.JSONObject(it) } }
        .sortedBy { it.optInt("order", 99) }

    private fun keep(name: String, uri: Uri) = picks.computeIfAbsent(name) { ConcurrentLinkedQueue() }.add(uri)

    private fun translate(text: String) = Projects.dictionary(this).optString(text, text)

    /** Once: a phone under the 4 GB the network needs is told so (a «4 GB» phone reports about 3.6 GB). */
    private fun lowMemoryWarning() {
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val total = totalMemory()
        if (total >= LOW_MEMORY_BYTES || prefs.getBoolean("low_memory_warned", false)) return
        android.widget.Toast.makeText(this, translate("This phone has less than 4 GB of memory: separation may fail."), android.widget.Toast.LENGTH_LONG).show()
        prefs.edit().putBoolean("low_memory_warned", true).apply()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != MICROPHONE) return
        val request = asking ?: return
        asking = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) request.grant(request.resources) else request.deny()
    }

    @Deprecated("Activity.onActivityResult is what a plain Activity has")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != CHOOSE) return super.onActivityResult(requestCode, resultCode, data)
        val clips = data?.clipData
        val uris = if (clips != null) List(clips.itemCount) { clips.getItemAt(it).uri } else listOfNotNull(data?.data)
        val page = choosing
        choosing = null
        if (page != null) {
            for (uri in uris) contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) keep(it.getString(0), uri)
            }
            return page.onReceiveValue(if (resultCode == RESULT_OK) uris.toTypedArray() else null)
        }
        // Android closed the app while the chooser was open, and the page that asked is gone: add the files here
        if (resultCode == RESULT_OK) add(uris, "picked_after_restart")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Activity.onBackPressed is what a plain Activity has")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private fun read(path: String): String? = try {
        assets.open(path).use { String(it.readBytes()) }
    } catch (_: FileNotFoundException) {
        null
    }

    private fun cookie() = CookieManager.getInstance().getCookie("https://$HOST/")?.split(";")
        ?.map { it.trim().split("=", limit = 2) }?.firstOrNull { it[0] == Page.COOKIE }?.getOrNull(1)

    private fun page(): WebResourceResponse {
        val phone = resources.configuration.locales.toLanguageTags()
        val code = Page.choose(cookie(), phone, Page.offered(::read))
        // As the desktop: the page may load from and talk to the app only, so a plugin cannot send anything out.
        val headers = mapOf("Cache-Control" to "no-cache",
            "Content-Security-Policy" to "connect-src 'self'; img-src 'self' data:; media-src 'self' blob:; form-action 'self'")
        return WebResourceResponse("text/html", "utf-8", 200, "OK", headers, ByteArrayInputStream(Page.render(code, ::read).replaceFirst("<head>", "<head><script>$BODIES</script>").toByteArray()))
    }

    private fun asset(path: String): WebResourceResponse = try {
        val type = TYPES[path.substringAfterLast('.', "")] ?: "application/octet-stream"
        WebResourceResponse(type, "utf-8", 200, "OK", mapOf("Cache-Control" to "no-cache"), assets.open(path))
    } catch (_: FileNotFoundException) {
        WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    companion object {
        const val HOST = "appassets.androidplatform.net"
        private const val CHOOSE = 1
        private const val MICROPHONE = 2
        private const val LOW_MEMORY_BYTES = 3L * 1024 * 1024 * 1024
        // WebView drops request bodies before the app sees them: text bodies travel URL-encoded in a header instead
        private val BODY_ID = Regex("[0-9a-f-]{36}")
        // the plugins that work on the phone so far; the others join as their parts come (docs/ANDROID.md)
        private const val REPORT_URL = "https://audio-stems-reports.sergey-polevich.workers.dev/v1/report" // analytics.REPORT_URL
        private val PLUGINS = setOf("zoom", "beat-grid", "trim", "eq", "chords", "sections", "tuner", "practice") // the manifests' order
        // WebView drops request bodies before the app sees them: text bodies travel URL-encoded in a header, binary
        // ones (a rendered WAV, not a picked File, which the app reads itself) through AudioStemsBodies, by an id
        private const val BODIES = """window.audioStemsPlatform="android";{const f=window.fetch;window.fetch=(input,init={})=>{let b=init.body;if(typeof b==="string"&&b.length>2000)b=new TextEncoder().encode(b);if(typeof b==="string")return f(input,{...init,headers:{...init.headers,"X-Body":encodeURIComponent(b)}});if(b instanceof ArrayBuffer||ArrayBuffer.isView(b)){const bytes=b instanceof ArrayBuffer?new Uint8Array(b):new Uint8Array(b.buffer,b.byteOffset,b.byteLength),id=crypto.randomUUID();for(let i=0;i<bytes.length;i+=393216){const part=bytes.subarray(i,i+393216);let s="";for(let j=0;j<part.length;j+=8192)s+=String.fromCharCode.apply(null,part.subarray(j,j+8192));AudioStemsBodies.append(id,btoa(s))}const{body,...rest}=init;return f(input,{...rest,headers:{...init.headers,"X-Body-File":id}})}return f(input,init)}}"""
        private val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
            "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml", "md" to "text/markdown",
            "txt" to "text/plain", "png" to "image/png", "woff2" to "font/woff2")
        private val REASONS = mapOf(200 to "OK", 202 to "Accepted", 204 to "No Content", 206 to "Partial Content", 400 to "Bad Request", 404 to "Not Found", 409 to "Conflict", 413 to "Content Too Large",
            416 to "Range Not Satisfiable", 422 to "Unprocessable Content")
    }
}
