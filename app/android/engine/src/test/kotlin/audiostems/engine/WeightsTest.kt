package audiostems.engine

import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class WeightsTest {
    @Test
    fun `half precision converts exactly, subnormals and infinities included`() {
        val cases = mapOf(0x3c00 to 1f, 0xc000 to -2f, 0x0001 to Math.scalb(1f, -24), 0x03ff to 1023 * Math.scalb(1f, -24),
            0x0400 to Math.scalb(1f, -14), 0x7bff to 65504f, 0x3555 to 0.33325195f, 0x7c00 to Float.POSITIVE_INFINITY)
        for ((half, value) in cases) assertEquals(value, Weights.halfToFloat(half), "0x%04x".format(half))
        assertEquals((-0f).toBits(), Weights.halfToFloat(0x8000).toBits())
        assertEquals(true, Weights.halfToFloat(0x7e00).isNaN())
        val positives = (0 until 0x7c00).map(Weights::halfToFloat) // every finite one, in order and halving exactly
        assertEquals(positives.sorted(), positives)
        assertEquals(positives.size, positives.toSet().size)
    }

    /** A (6, 2) tensor 0..11 and a (3,) one, as float16 in a safetensors file. */
    private fun small(): File {
        val halves = (0 until 12).map { it.toFloat() } + listOf(0.5f, 1f, 2f)
        fun half(v: Float): Short = if (v == 0f) 0 else { val e = Math.getExponent(v); ((e + 15) shl 10 or ((v / Math.scalb(1f, e) - 1) * 1024).toInt()).toShort() }
        val header = """{"w":{"dtype":"F16","shape":[6,2],"data_offsets":[0,24]},"b":{"dtype":"F16","shape":[3],"data_offsets":[24,30]}}"""
        val file = File(Files.createTempDirectory("weights").toFile(), "w.safetensors")
        val data = ByteBuffer.allocate(8 + header.length + 30).order(ByteOrder.LITTLE_ENDIAN).putLong(header.length.toLong()).put(header.toByteArray())
        halves.forEach { data.putShort(half(it)) }
        file.writeBytes(data.array())
        return file
    }

    private val recipes = JSONObject("""{
            "copy": {"key": "w", "shape": [6, 2]},
            "t": {"key": "w", "transpose": true, "shape": [2, 6]},
            "k": {"key": "w", "rows": [2, 4], "transpose": true, "shape": [2, 2]},
            "bias": {"key": "b", "rows": [1, 2], "shape": [1]},
            "scaled": {"key": "w", "rows": [0, 1], "scale": 10.0, "shape": [1, 2, 1]}}""")

    private fun values(built: Map<String, Weights.Constant>, name: String) = built.getValue(name).values.let { b -> FloatArray(b.capacity()) { b.get(it) } }

    @Test
    fun `the recipes copy, slice, transpose and scale the author's tensors`() {
        val built = Weights.build(small(), recipes)
        fun values(name: String) = values(built, name)
        assertContentEquals((0 until 12).map { it.toFloat() }.toFloatArray(), values("copy"))
        assertContentEquals(floatArrayOf(0f, 2f, 4f, 6f, 8f, 10f, 1f, 3f, 5f, 7f, 9f, 11f), values("t"))
        assertContentEquals(floatArrayOf(4f, 6f, 5f, 7f), values("k"))
        assertContentEquals(floatArrayOf(1f), values("bias"))
        assertContentEquals(floatArrayOf(0f, 10f), values("scaled"))
        assertContentEquals(longArrayOf(1, 2, 1), built.getValue("scaled").shape)
    }

    @Test
    fun `the built constants are kept as float32 and read back from that file`() {
        val file = small()
        val cache = File(file.parentFile, "w.f32")
        val first = Weights.cached(file, recipes, cache)
        assertEquals(4L * (12 + 12 + 4 + 1 + 2), cache.length())
        file.delete() // the second call must not need the author's file
        val second = Weights.cached(file, recipes, cache)
        for (name in recipes.keys()) {
            assertContentEquals(values(Weights.build(small(), recipes), name), values(first, name), name)
            assertContentEquals(values(first, name), values(second, name), name)
            assertContentEquals(first.getValue(name).shape, second.getValue(name).shape)
        }
        assertEquals(true, second.getValue("t").values.isDirect) // ONNX Runtime uses a direct buffer in place
        val cut = File(file.parentFile, "cut.f32").apply { writeBytes(ByteArray(8)) } // (Windows locks a mapped file)
        assertContentEquals(values(first, "k"), values(Weights.cached(small(), recipes, cut), "k")) // built again
        assertEquals(cache.length(), cut.length())
    }
}
