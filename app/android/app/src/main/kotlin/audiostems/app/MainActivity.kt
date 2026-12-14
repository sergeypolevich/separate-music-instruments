package audiostems.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ApplicationInfo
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

/**
 * The desktop's page (app/web, packaged as assets) in a WebView. Every request goes to the app itself:
 * https://appassets.androidplatform.net is Android's reserved name for that, and as https the page is a secure
 * context (AudioWorklet works). `/` is the page in the user's language, `/api/v1` the local API, the rest web files.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private val api by lazy { LocalApi(getExternalFilesDir("projects")!!, skipsToRangeStart = true) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        web = WebView(this)
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.i("AudioStems", "page: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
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
        return WebResourceResponse("text/html", "utf-8", 200, "OK", headers, ByteArrayInputStream(Page.render(code, ::read).toByteArray()))
    }

    private fun asset(path: String): WebResourceResponse = try {
        val type = TYPES[path.substringAfterLast('.', "")] ?: "application/octet-stream"
        WebResourceResponse(type, "utf-8", 200, "OK", mapOf("Cache-Control" to "no-cache"), assets.open(path))
    } catch (_: FileNotFoundException) {
        WebResourceResponse("text/plain", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    companion object {
        const val HOST = "appassets.androidplatform.net"
        private val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript",
            "css" to "text/css", "json" to "application/json", "svg" to "image/svg+xml", "md" to "text/markdown",
            "txt" to "text/plain", "png" to "image/png", "woff2" to "font/woff2")
        private val REASONS = mapOf(200 to "OK", 204 to "No Content", 206 to "Partial Content", 404 to "Not Found",
            416 to "Range Not Satisfiable", 422 to "Unprocessable Content")
    }
}
