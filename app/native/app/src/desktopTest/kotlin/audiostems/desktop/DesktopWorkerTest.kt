package audiostems.desktop

import audiostems.api.ProjectStore
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Python process's plumbing over a stand-in separator (audio_stems/separator.py of a temporary app folder),
 *  run by the repository's .venv; the real model is not run. */
class DesktopWorkerTest {
    private val venv = DesktopWorker.python(DesktopWorker.find(File(System.getProperty("user.dir")))!!)
    private val app = Files.createTempDirectory("einspila-app").toFile()
    private val store = ProjectStore(Files.createTempDirectory("einspila-projects").toFile())

    private fun separator(body: String) = File(app, "audio_stems").apply { mkdirs() }.let { dir ->
        File(dir, "__init__.py").writeText("")
        File(dir, "separator.py").writeText("import json, sys\nimport numpy as np, soundfile\n\ndef main(argv):\n$body\n")
    }

    private fun waitFor(id: String, status: String): JSONObject {
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until) {
            store.read(id)!!.takeIf { it.getJSONObject("job").getString("status") == status }?.let { return it }
            Thread.sleep(100)
        }
        error("still ${store.read(id)}")
    }

    @Test
    fun `a queued file is separated by the Python process and stored at the source's level`() {
        separator("""
    audio, work, model = argv
    assert model == "hdemucs_mmi"
    print("progress 0.5", flush=True)
    stems = {}
    for name in ("vocals", "drums", "bass", "other"):
        stems[name] = f"{work}/{name}.wav"
        soundfile.write(stems[name], np.full((4410, 2), 0.1, dtype=np.float32), 44100, "FLOAT")
    print(json.dumps({"stems": stems, "level": 0.5}), flush=True)
    return 0""")
        val worker = DesktopWorker(store, app, python = venv).also { it.start() }
        val id = store.create("Song.wav", "RIFF".byteInputStream()).getString("project_id")
        worker.wake()
        val project = waitFor(id, "completed")
        assertEquals(listOf("vocals", "drums", "bass", "other"), (1 until 5).map { project.getJSONArray("assets").getJSONObject(it).getString("stem_name") })
    }

    @Test
    fun `the separator's message fails the project`() {
        separator("""
    print("error Audio could not be decoded for separation", flush=True)
    return 1""")
        val worker = DesktopWorker(store, app, python = venv).also { it.start() }
        val id = store.create("Song.wav", "RIFF".byteInputStream()).getString("project_id")
        worker.wake()
        assertEquals("Audio could not be decoded for separation", waitFor(id, "failed").getJSONObject("job").getString("error_summary"))
    }
}
