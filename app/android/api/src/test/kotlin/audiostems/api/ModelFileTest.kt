package audiostems.api

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ModelFileTest {
    private val dir = Files.createTempDirectory("model").toFile()
    private val file = File(dir, "model.onnx")
    private val bytes = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private var opened = 0
    private fun model(hash: String = sha, open: (String) -> java.io.InputStream = { opened++; bytes.inputStream() }) =
        ModelFile(file, "https://example.invalid/model.onnx", hash, bytes.size.toLong(), open)

    @Test
    fun `the model is downloaded once, checked, and reported from 0 to 1`() {
        val heard = mutableListOf<Double>()
        val model = model().apply { progress = { heard += it } }
        assertEquals(file, model.ensure())
        assertContentEquals(bytes, file.readBytes())
        assertEquals(1.0, heard.last())
        assertEquals(heard.sorted(), heard)
        model.ensure()
        model().ensure() // a new process: the file is hashed, not fetched
        assertEquals(1, opened)
        assertFalse(File(dir, "model.onnx.part").exists())
    }

    @Test
    fun `a wrong, cut or broken download leaves no model, and a damaged model is fetched again`() {
        assertFailsWith<ModelFile.Corrupt> { model(hash = "0".repeat(64)).ensure() }
        assertFailsWith<IOException> { model(open = { throw IOException("offline") }).ensure() }
        assertFailsWith<IOException> {
            model(open = { object : java.io.InputStream() { var n = 0; override fun read() = if (n++ < 1000) 1 else throw IOException("cut") } }).ensure()
        }
        assertEquals(listOf<String>(), dir.list()!!.toList())
        file.writeBytes(bytes.copyOf(1000))
        model().ensure()
        assertContentEquals(bytes, file.readBytes())
    }
}
