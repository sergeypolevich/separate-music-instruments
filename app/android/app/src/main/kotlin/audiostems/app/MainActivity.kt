package audiostems.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.ValueCallback
import android.util.Log
import android.view.WindowInsets
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import audiostems.api.LocalApi
import audiostems.api.Page
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.net.URLEncoder
import kotlin.concurrent.thread
import java.util.concurrent.ConcurrentHashMap

/**
 * The desktop's page (app/web, packaged as assets) in a WebView. Every request goes to the app itself:
 * https://appassets.androidplatform.net is Android's reserved name for that, and as https the page is a secure
 * context (AudioWorklet works). `/` is the page in the user's language, `/api/v1` the local API, the rest web files.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val api by lazy {
        LocalApi(Projects.store(this), skipsToRangeStart = true,
            picked = { name -> picks[name]?.let { contentResolver.openInputStream(it) } }, queued = { Projects.separate(this) })
    }
    // WebView does not hand request bodies to the app: an upload names the file, and the app reads the one picked
    private val picks = ConcurrentHashMap<String, Uri>()
    private var choosing: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        // the separation's notification; the service runs without it too
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        if (savedInstanceState == null) Projects.log(this).write("app_started", mapOf("app_version" to packageManager.getPackageInfo(packageName, 0).versionName,
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "soc" to (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null),
            "android_sdk" to Build.VERSION.SDK_INT, "memory_mb" to getSystemService(android.app.ActivityManager::class.java).let {
                android.app.ActivityManager.MemoryInfo().also(it::getMemoryInfo).totalMem / 1048576 }))
        Projects.separate(this)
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
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true // the page keeps its settings in localStorage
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

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.host != HOST
        }
        // Android 15 draws the app under the status and navigation bars: keep the page clear of them.
        // A WebView does not draw with its own padding, so a frame around it takes it.
        val frame = FrameLayout(this).apply { addView(web) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(frame)
        if (savedInstanceState == null) web.loadUrl("https://$HOST/") else web.restoreState(savedInstanceState)
    }

    @Deprecated("Activity.onActivityResult is what a plain Activity has")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != CHOOSE) return super.onActivityResult(requestCode, resultCode, data)
        val clips = data?.clipData
        val uris = if (clips != null) List(clips.itemCount) { clips.getItemAt(it).uri } else listOfNotNull(data?.data)
        val names = uris.mapNotNull { uri ->
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0).also { name -> picks[name] = uri } else null
            }
        }
        val page = choosing
        choosing = null
        if (page != null) return page.onReceiveValue(if (resultCode == RESULT_OK) uris.toTypedArray() else null)
        // Android closed the app while the chooser was open, and the page that asked is gone: add the files here
        if (resultCode != RESULT_OK || names.isEmpty()) return
        thread {
            val statuses = names.map { api.handle("POST", "/api/v1/uploads", emptyMap(), mapOf("X-Filename" to URLEncoder.encode(it, "UTF-8"))).status }
            Projects.log(this).write("picked_after_restart", mapOf("files" to names.size, "statuses" to statuses.joinToString()))
            runOnUiThread { web.reload() }
        }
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

    private fun page(): WebResourceResponse {
        val cookie = CookieManager.getInstance().getCookie("https://$HOST/")?.split(";")
            ?.map { it.trim().split("=", limit = 2) }?.firstOrNull { it[0] == Page.COOKIE }?.getOrNull(1)
        val phone = resources.configuration.locales.toLanguageTags()
        val code = Page.choose(cookie, phone, Page.offered(::read))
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
        // WebView drops request bodies before the app sees them: text bodies travel URL-encoded in a header instead
        private const val BODIES = """{const f=window.fetch;window.fetch=(input,init={})=>typeof init.body==="string"?f(input,{...init,headers:{...init.headers,"X-Body":encodeURIComponent(init.body)}}):f(input,init)}"""
        private val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
            "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml", "md" to "text/markdown",
            "txt" to "text/plain", "png" to "image/png", "woff2" to "font/woff2")
        private val REASONS = mapOf(200 to "OK", 202 to "Accepted", 204 to "No Content", 206 to "Partial Content", 400 to "Bad Request", 404 to "Not Found", 409 to "Conflict", 413 to "Content Too Large",
            416 to "Range Not Satisfiable", 422 to "Unprocessable Content")
    }
}
