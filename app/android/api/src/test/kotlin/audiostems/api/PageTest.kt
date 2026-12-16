package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PageTest {
    private val web = File(System.getProperty("web"))
    private val read = { path: String -> File(web, path).takeIf { it.isFile }?.readText() }

    @Test
    fun `the languages are the desktop's`() {
        val python = Regex("\"(\\w+)\": \\(\"([^\"]+)\", \"([^\"]+)\"\\)").findAll(File(System.getProperty("i18nPy")).readText())
            .associate { it.groupValues[1] to (it.groupValues[2] to it.groupValues[3]) }
        assertEquals(python.toList(), Page.LANGUAGES.toList())
    }

    @Test
    fun `the page carries the language, its dictionary and the offered languages`() {
        val ru = Page.render("ru", read)
        assertTrue("<html lang=\"ru\" class=\"i18n-pending\">" in ru)
        val dictionary = Regex("window.AUDIO_STEMS_I18N = (.*);\n").find(ru)!!.groupValues[1]
        assertEquals(JSONObject(read("i18n/ru.json")!!).toMap(), JSONObject(dictionary).toMap())
        val languages = JSONArray(Regex("window.AUDIO_STEMS_LANGUAGES = (.*);").find(ru)!!.groupValues[1])
        assertEquals(Page.offered(read), (0 until languages.length()).map { languages.getJSONArray(it).getString(0) })
        assertTrue("ru" in Page.offered(read) && "en" in Page.offered(read))
        assertTrue("<html lang=\"ar\" data-rtl class=\"i18n-pending\">" in Page.render("ar", read))
        val en = Page.render("en", read)
        assertTrue("<html lang=\"en\">" in en && "window.AUDIO_STEMS_I18N = {};" in en && "i18n-pending" !in en)
    }

    @Test
    fun `the language is chosen as on the desktop`() {
        val offered = listOf("en", "de", "ru", "nb", "he")
        assertEquals("ru", Page.choose("ru", "de", offered))
        assertEquals("de", Page.choose(null, "fr-FR,de;q=0.9,ru;q=0.8", offered))
        assertEquals("ru", Page.choose(null, "fr-FR,de;q=0.8,ru;q=0.9", offered))
        assertEquals("nb", Page.choose("xx", "no-NO", offered))
        assertEquals("he", Page.choose(null, "iw", offered))
        assertEquals("en", Page.choose(null, "ja,ru;q=bad", offered))
    }
}
