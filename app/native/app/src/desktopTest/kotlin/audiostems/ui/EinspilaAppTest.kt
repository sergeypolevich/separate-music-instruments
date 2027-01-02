package audiostems.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import audiostems.api.LocalApi
import audiostems.api.ProjectStore
import audiostems.engine.WavWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.math.sin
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
        return id
    }

    private fun backend(): Backend {
        val home = Files.createTempDirectory("einspila-ui").toFile()
        val root = File(home, "projects").apply { mkdirs() }
        project(root, "First song")
        project(root, "Second song")
        return Backend(LocalApi(ProjectStore(root)), Prefs(File(home, "settings.json")))
    }

    @Test
    fun `Space plays and pauses, S solos the selected track, 2 opens the second tab`() = runComposeUiTest {
        setContent { Themed(night()) { EinspilaApp(backend()) } }
        waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithContentDescription("Play").assertExists() }.isSuccess }
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithContentDescription("Pause").assertExists() }.isSuccess }
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithContentDescription("Play").assertExists() }.isSuccess }

        onRoot().performKeyInput { pressKey(Key.D); pressKey(Key.S) }
        onNodeWithContentDescription("Solo Drums").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        onNodeWithContentDescription("Solo Vocal").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        onRoot().performKeyInput { pressKey(Key.Two) }
        // the title field of the opened project, not its tab
        waitUntil(timeoutMillis = 10_000) { runCatching { onNode(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Second song"))).assertExists() }.isSuccess }
        onNodeWithContentDescription("Solo Drums").assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }
}
