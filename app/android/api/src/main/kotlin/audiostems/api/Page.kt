package audiostems.api

import org.json.JSONArray
import org.json.JSONObject

/** The page in the user's language, as the desktop's i18n.page and i18n.choose make it (app/audio_stems/i18n.py). */
object Page {
    const val COOKIE = "audio-stems-language"

    /** i18n.LANGUAGES in its order: code to (English name, own name). PageTest keeps it equal to the Python one. */
    val LANGUAGES = linkedMapOf(
        "sq" to ("Albanian" to "Shqip"), "ar" to ("Arabic" to "العربية"), "be" to ("Belarusian" to "Беларуская"),
        "bs" to ("Bosnian" to "Bosanski"), "bg" to ("Bulgarian" to "Български"), "ca" to ("Catalan" to "Català"),
        "zh" to ("Chinese" to "中文（简体）"), "hr" to ("Croatian" to "Hrvatski"), "cs" to ("Czech" to "Čeština"),
        "da" to ("Danish" to "Dansk"), "nl" to ("Dutch" to "Nederlands"), "en" to ("English" to "English"),
        "et" to ("Estonian" to "Eesti"), "fi" to ("Finnish" to "Suomi"), "fr" to ("French" to "Français"),
        "gl" to ("Galician" to "Galego"), "de" to ("German" to "Deutsch"), "el" to ("Greek" to "Ελληνικά"),
        "he" to ("Hebrew" to "עברית"), "hi" to ("Hindi" to "हिन्दी"), "hu" to ("Hungarian" to "Magyar"),
        "it" to ("Italian" to "Italiano"), "lv" to ("Latvian" to "Latviešu"), "lt" to ("Lithuanian" to "Lietuvių"),
        "mk" to ("Macedonian" to "Македонски"), "nb" to ("Norwegian" to "Norsk"), "fa" to ("Persian" to "فارسی"),
        "pl" to ("Polish" to "Polski"), "pt" to ("Portuguese" to "Português"), "ro" to ("Romanian" to "Română"),
        "ru" to ("Russian" to "Русский"), "sr" to ("Serbian" to "Српски"), "sk" to ("Slovak" to "Slovenčina"),
        "sl" to ("Slovenian" to "Slovenščina"), "es" to ("Spanish" to "Español"), "sv" to ("Swedish" to "Svenska"),
        "tr" to ("Turkish" to "Türkçe"), "ua" to ("Ukrainian" to "Українська"),
    )
    private val RIGHT_TO_LEFT = setOf("ar", "he", "fa")
    private val ALIASES = mapOf("no" to "nb", "nn" to "nb", "iw" to "he", "uk" to "ua")
    private val TAGS = mapOf("ua" to "uk") // i18n.TAGS: <html lang> carries the BCP 47 tag

    /** English and every language whose translation ships (`read` gives a web file's text, or null). */
    fun offered(read: (String) -> String?) = LANGUAGES.keys.filter { it == "en" || read("i18n/$it.json") != null }

    /** The Settings choice from the cookie; else the phone's first offered language (as Accept-Language); else English. */
    fun choose(cookie: String?, acceptLanguage: String, languages: List<String>): String {
        if (cookie in languages) return cookie!!
        val ranked = acceptLanguage.split(",").mapIndexedNotNull { position, part ->
            val pieces = part.trim().split(";q=", limit = 2)
            val quality = pieces.getOrNull(1)?.toDoubleOrNull() ?: if (pieces.size > 1) return@mapIndexedNotNull null else 1.0
            Triple(-quality, position, pieces[0].trim().lowercase())
        }.sortedWith(compareBy({ it.first }, { it.second }))
        for ((_, _, tag) in ranked) {
            val primary = tag.split("-")[0]
            val code = ALIASES[primary] ?: primary
            if (code in languages) return code
        }
        return "en"
    }

    fun render(code: String, read: (String) -> String?): String {
        val html = read("index.html")!!
        val dictionary = if (code == "en") "{}" else JSONObject(read("i18n/$code.json")!!).toString()
        val languages = JSONArray(offered(read).map { JSONArray(listOf(it, LANGUAGES[it]!!.second, LANGUAGES[it]!!.first, it in RIGHT_TO_LEFT)) })
        var script = "window.AUDIO_STEMS_I18N = $dictionary;\nwindow.AUDIO_STEMS_LANGUAGES = $languages;"
        var attributes = "lang=\"${TAGS[code] ?: code}\"" + if (code in RIGHT_TO_LEFT) " data-rtl" else ""
        if (code != "en") {
            attributes += " class=\"i18n-pending\""
            script += "\nsetTimeout(() => document.documentElement.classList.remove(\"i18n-pending\"), 1500);"
        }
        script = script.replace("</", "<\\/") // a text can never close the script element
        check("<html lang=\"en\">" in html && "<link rel=\"stylesheet\"" in html) { "index.html changed its head" }
        return html.replaceFirst("<html lang=\"en\">", "<html $attributes>")
            .replaceFirst("<link rel=\"stylesheet\"", "<script>$script</script>\n    <link rel=\"stylesheet\"")
    }
}
