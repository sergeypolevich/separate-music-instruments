package audiostems.engine

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class WavTest {
    private val dir = createTempDirectory("wav-test").toFile().apply { deleteOnExit() }

    @Test
    fun `a float WAV written in pieces reads back the same`() {
        val (left, right) = testSignal(5000)
        val file = File(dir, "float.wav")
        WavWriter(file).use { w ->
            w.write(left, right, 3000)
            w.write(left.copyOfRange(3000, 5000), right.copyOfRange(3000, 5000), 2000)
        }
        WavSource(file).use { source ->
            assertEquals(5000, source.frames)
            assertEquals(44100, source.rate)
            val l = FloatArray(5010)
            val r = FloatArray(5010)
            source.read(0, 5000, l, r, 10)
            assertContentEquals(left, l.copyOfRange(10, 5010))
            assertContentEquals(right, r.copyOfRange(10, 5010))
        }
    }

    @Test
    fun `a 16-bit WAV is rounded and clipped as libsndfile writes it`() {
        val file = File(dir, "pcm16.wav")
        WavWriter(file, 48000, pcm16 = true).use { it.write(floatArrayOf(0.5f, 1.2f, -1f), floatArrayOf(-0.25f, 0f, 1f), 3) }
        WavSource(file).use { source ->
            assertEquals(3, source.frames)
            assertEquals(48000, source.rate)
            val l = FloatArray(3)
            val r = FloatArray(3)
            source.read(0, 3, l, r, 0)
            assertContentEquals(floatArrayOf(16384 / 32768f, 32767 / 32768f, -32767 / 32768f), l)
            assertContentEquals(floatArrayOf(-8192 / 32768f, 0f, 32767 / 32768f), r)
        }
    }

    @Test
    fun `a 16-bit WAV with an extra chunk before its data is read`() {
        val samples = shortArrayOf(16384, -16384, 32767, -32768)
        val data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it) } }.array()
        val wav = ByteBuffer.allocate(44 + 12 + 8).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + 12 + 8).put("WAVE".toByteArray())
            .put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(48000).putInt(48000 * 4)
            .putShort(4).putShort(16)
            .put("LIST".toByteArray()).putInt(4).put("INFO".toByteArray())
            .put("data".toByteArray()).putInt(8).put(data)
        val file = File(dir, "pcm.wav").apply { writeBytes(wav.array()) }
        WavSource(file).use { source ->
            assertEquals(2, source.frames)
            assertEquals(48000, source.rate)
            val l = FloatArray(2)
            val r = FloatArray(2)
            source.read(0, 2, l, r, 0)
            assertContentEquals(floatArrayOf(0.5f, 32767 / 32768f), l)
            assertContentEquals(floatArrayOf(-0.5f, -1f), r)
        }
    }
}
