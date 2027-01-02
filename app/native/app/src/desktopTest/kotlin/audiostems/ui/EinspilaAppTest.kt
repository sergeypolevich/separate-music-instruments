package audiostems.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import audiostems.api.Analyses
import audiostems.api.LocalApi
import audiostems.api.ProjectStore
import audiostems.engine.WavWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.math.sin
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.centerLeft
import androidx.compose.ui.test.center
import androidx.compose.ui.test.performTextInput
import kotlin.test.assertEquals
import kotlin.test.Test

/** The window over a temporary store (never the user's folders): hotkeys reach the player and the tabs. Plays
 *  through the real audio core, so it needs an output device. */
@OptIn(ExperimentalTestApi::class)
class EinspilaAppTest {
    private fun project(root: File, title: String): String {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id).apply { mkdirs() }
        val assets = JSONArray()
        for ((k, stem) in listOf("vocals", "drums", "bass", "other").withIndex()) {
            val asset = UUID.randomUUID().toString()
            val tone = FloatArray(44100) { (0.2 * sin(2 * Math.PI * (220 + 110 * k) * it / 44100)).toFloat() }
            WavWriter(File(dir, "$asset.wav")).use { it.write(tone, tone, tone.size) }
            File(dir, "$asset.1024.json").writeText(JSONObject().put("levels", JSONArray(List(1024) { 0.2 })).toString())
            assets.put(JSONObject().put("asset_id", asset).put("asset_type", "stem").put("stem_name", stem).put("media_format", "wav")
                .put("byte_size", File(dir, "$asset.wav").length()).put("available", true))
        }
        File(dir, "project.json").writeText(JSONObject().put("project_id", id).put("batch_id", UUID.randomUUID().toString())
            .put("input_type", "local_file").put("input_value", "$title.wav").put("source_id", JSONObject.NULL).put("title", title)
            .put("name", JSONObject.NULL).put("created_at", "2027-01-0${root.list()!!.size}T00:00:00Z").put("assets", assets)
            .put("job", JSONObject().put("job_id", UUID.randomUUID().toString()).put("status", "completed").put("current_stage", JSONObject.NULL)
                .put("retry_count", 0).put("error_summary", JSONObject.NULL).put("input_value", "$title.wav"))
            .put("disk_bytes", 0).put("progress", 1.0).toString())
        // the beats as the analysis leaves them (Analyses reads beats.json): ten, 120 BPM
        File(dir, "beats.json").writeText(JSONObject().put("status", "done").put("progress", 1.0).put("error", JSONObject.NULL)
            .put("result", JSONObject().put("beats", JSONArray(List(10) { it / 10.0 })).put("bpm", 120.0)
                .put("tempo", JSONArray().put(JSONArray(listOf(0.0, 120.0))))).toString())
        return id
    }

    private val home: File = Files.createTempDirectory("einspila-ui").toFile()

    private fun backend(): Backend {
        val root = File(home, "projects").apply { mkdirs() }
        project(root, "First song")
        project(root, "Second song")
        val store = ProjectStore(root)
        return Backend(Prefs(File(home, "settings.json"))) { picked -> LocalApi(store, picked = picked, sources = { "search_query" to it }, analyses = Analyses(store)) }
    }

    @Test
    fun `Space plays and pauses, S solos the selected track, a deleted project leaves, the other opens`() = runComposeUiTest {
        val backend = backend()
        setContent { EinspilaApp(backend) }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Play").assertExists() }.isSuccess }
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithContentDescription("Pause").assertExists() }.isSuccess }
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithContentDescription("Play").assertExists() }.isSuccess }

        onRoot().performKeyInput { pressKey(Key.D); pressKey(Key.S) }
        onNodeWithContentDescription("Solo Drums").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        onNodeWithContentDescription("Solo Vocal").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        // All projects: the first opens from the list, the second is deleted after the question
        onNodeWithContentDescription("All projects").performClick()
        onNodeWithContentDescription("Delete: First song").performClick()
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithText("Delete the project?").assertExists() }.isSuccess }
        onNodeWithText("Delete").performClick()
        waitUntil(timeoutMillis = 10_000) { backend.projects().none { it.getString("title") == "First song" } }
        // the open project was deleted: the other opens
        // the title field of the opened project, not its tab
        waitUntil(timeoutMillis = 10_000) { runCatching { onNode(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Second song"))).assertExists() }.isSuccess }
        onNodeWithContentDescription("Solo Drums").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }

    @Test
    fun `settings keep the day theme, help closes on Esc, Ctrl+F opens the search`() = runComposeUiTest {
        val backend = backend()
        setContent { EinspilaApp(backend) }
        onNodeWithContentDescription("Settings").performClick()
        onNodeWithContentDescription("Day theme").performClick()
        assertEquals("light", backend.prefs.string("theme", "night"))
        onNodeWithContentDescription("Close settings").performClick()

        onNodeWithContentDescription("Keyboard shortcuts").performClick()
        onNodeWithText("Solo the selected stem").assertExists()
        onNodeWithText("Solo the selected stem").performKeyInput { pressKey(Key.Escape) }
        onNodeWithText("Solo the selected stem").assertDoesNotExist()

        onRoot().performKeyInput { keyDown(Key.CtrlLeft); pressKey(Key.F); keyUp(Key.CtrlLeft) }
        onNodeWithText("What shall we separate?").assertExists()
    }

    @Test
    fun `a typed line and a dropped file become queued projects, the new one opened`() = runComposeUiTest {
        val backend = backend()
        val dropped = mutableStateOf(emptyList<File>())
        setContent { EinspilaApp(backend, pick = { emptyList() }, dropped = dropped.value) }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Play").assertExists() }.isSuccess }

        onNodeWithText("Open an audio file or find a song…").performClick()
        onNodeWithContentDescription("Song title or link").performTextInput("Artist — Song")
        onNodeWithContentDescription("Song title or link").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithText("Queued", substring = true).assertExists() }.isSuccess }
        assertEquals(3, backend.projects().size)

        val file = File(home, "My take.wav").also { f -> WavWriter(f).use { it.write(FloatArray(4410), FloatArray(4410), 4410) } }
        dropped.value = listOf(file)
        waitUntil(timeoutMillis = 10_000) { backend.projects().any { it.optString("title") == "My take" } }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithText("What shall we separate?").assertDoesNotExist() }.isSuccess }

        // the queue: both wait; a waiting one is cancelled without asking
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Queue: 2 tasks").assertExists() }.isSuccess }
        onNodeWithContentDescription("Queue: 2 tasks").performClick()
        onNodeWithContentDescription("Cancel: Artist — Song").performClick()
        waitUntil(timeoutMillis = 10_000) { backend.projects().none { it.getString("title") == "Artist — Song" && it.getString("job_status") != "cancelled" } }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Queue: 1 task").assertExists() }.isSuccess }
    }

    @Test
    fun `the metronome shows the song's tempo, a drag over a waveform makes a loop, Esc drops it`() = runComposeUiTest {
        val backend = backend()
        setContent { EinspilaApp(backend) }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Metronome").assertExists() }.isSuccess }
        onNodeWithContentDescription("Metronome").performClick()
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithText("120 BPM").assertExists() }.isSuccess }
        onNodeWithContentDescription("Vocal waveform").performTouchInput { swipeRight(centerLeft.x + width * .2f, center.x + width * .1f) }
        // a band over every stem's waveform
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Loop", useUnmergedTree = true).fetchSemanticsNodes().size == 4 }
        // the picture, to look at (build/screenshots; not checked)
        File("build/screenshots").mkdirs()
        javax.imageio.ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File("build/screenshots/practice.png"))
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Loop", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }

        // the Vocal's EQ: its 800 Hz point dragged up is kept in the project's plugins/eq.json and lights the button
        onNodeWithContentDescription("Equalizer: Vocal").performClick()
        onNodeWithContentDescription("Equalizer curve").performTouchInput {
            val x = (xOfFrequency(800.0) * width).toFloat()
            swipe(androidx.compose.ui.geometry.Offset(x, height / 2f), androidx.compose.ui.geometry.Offset(x, height / 4f))
        }
        onRoot().performKeyInput { pressKey(Key.Escape) }
        onNodeWithContentDescription("Equalizer: Vocal").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        fun gain() = File(home, "projects").listFiles()!!.map { File(it, "plugins/eq.json") }.first { it.isFile }
            .let { JSONObject(it.readText()).getJSONObject("stems").getJSONArray("vocals").getJSONObject(2).getDouble("gain") }
        waitUntil(timeoutMillis = 5_000) { runCatching { gain() > 3 }.getOrDefault(false) }  // kept 0.4 s after the last change
    }
}
