package audiostems.ui

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EqTest {
    @Test
    fun `the curve - a bell has its gain at its frequency, a shelf far from it changes nothing there`() {
        assertTrue(abs(responseDb(Band("peaking", 1000.0, 6.0, 1.0), 1000.0) - 6.0) < 0.01)
        assertTrue(abs(responseDb(Band("lowshelf", 50.0, -12.0, 0.7), 1000.0)) < 0.2)
        assertTrue(abs(responseDb(Band("lowshelf", 50.0, -12.0, 0.7), 20.0) + 12.0) < 1.5)
        assertTrue(abs(responseDb(Band("highshelf", 8000.0, 9.0, 0.7), 19000.0) - 9.0) < 1.5)
    }

    @Test
    fun `saved bands are read back valid, flat ones reach the core as none`() {
        assertEquals(defaultBands(), readBands(JSONArray().put(JSONObject())))  // not five: the default
        val saved = readBands(JSONArray(List(5) { JSONObject().put("frequency", 1e6).put("gain", -40).put("q", 0.0) }))
        assertEquals(listOf(MAX_HZ, -MAX_DB, 0.2), listOf(saved[1].frequency, saved[1].gain, saved[1].q))
        assertEquals(0, coreBands(defaultBands(), off = false).size)
        val one = defaultBands().toMutableList().also { it[2] = it[2].copy(gain = 3.0) }
        assertEquals(listOf(1f, 800f, 3f, 1f), coreBands(one, off = false).toList().subList(8, 12))
        assertEquals(0, coreBands(one, off = true).size)
    }

    @Test
    fun `a project's EQ file keeps each stem's bands and switch as the plugin does`() {
        val file = File(Files.createTempDirectory("einspila-eq").toFile(), "plugins/eq.json")
        val bands = defaultBands().toMutableList().also { it[1] = it[1].copy(gain = -4.5) }
        EqData(file).save("vocals", bands, off = true)
        EqData(file).save("drums", defaultBands(), off = false)
        val read = EqData(file)
        assertEquals(bands, read.bands("vocals"))
        assertEquals(true, read.off("vocals"))
        assertEquals(false, read.off("drums"))
        assertEquals(listOf("vocals"), JSONObject(file.readText()).getJSONArray("off").toList())
    }
}
