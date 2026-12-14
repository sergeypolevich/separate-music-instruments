package audiostems.engine

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/**
 * The network's constants built from the author's float16 safetensors file by the recipes
 * tools/android_models/split_weights.py wrote (`constants`: name → key, rows, transpose, scale, shape), exactly as
 * its `build` does. The project does not redistribute the weights; the app fetches the author's file.
 */
object Weights {
    class Constant(val values: FloatBuffer, val shape: LongArray)

    fun build(safetensors: File, recipes: JSONObject): Map<String, Constant> {
        RandomAccessFile(safetensors, "r").use { file ->
            val data = file.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN)
            val headerSize = data.getLong(0).toInt()
            val header = JSONObject(String(ByteArray(headerSize).also { data.position(8); data.get(it) }, Charsets.UTF_8))
            val start = 8 + headerSize
            val result = LinkedHashMap<String, Constant>()
            for (name in recipes.keys()) {
                val recipe = recipes.getJSONObject(name)
                val tensor = header.getJSONObject(recipe.getString("key"))
                require(tensor.getString("dtype") == "F16") { "expected float16, got ${tensor.getString("dtype")}" }
                val dims = tensor.getJSONArray("shape").let { s -> IntArray(s.length()) { s.getInt(it) } }
                val rowSize = dims.drop(1).fold(1) { a, b -> a * b }
                val offset = tensor.getJSONArray("data_offsets").getLong(0)
                val rows = recipe.optJSONArray("rows")
                val first = rows?.getInt(0) ?: 0
                val count = (rows?.getInt(1) ?: dims[0]) - first
                val transpose = recipe.optBoolean("transpose")
                val scale = recipe.optDouble("scale", 1.0).toFloat()
                val size = count * rowSize
                val out = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                val at = start + offset + first.toLong() * rowSize * 2
                for (i in 0 until size) {
                    // transposing a 2-D slice of count × rowSize: element (r, c) goes to (c, r)
                    val target = if (transpose) (i % rowSize) * count + i / rowSize else i
                    out.put(target, halfToFloat(data.getShort((at + 2L * i).toInt()).toInt() and 0xffff) * scale)
                }
                val shape = recipe.getJSONArray("shape").let { s -> LongArray(s.length()) { s.getLong(it) } }
                require(shape.fold(1L) { a, b -> a * b } == size.toLong()) { "$name: the recipe's shape does not hold $size values" }
                result[name] = Constant(out, shape)
            }
            return result
        }
    }

    /** IEEE 754 half precision to float, subnormals, infinities and NaN included (Float.float16ToFloat is Java 20). */
    fun halfToFloat(half: Int): Float {
        val sign = (half ushr 15) shl 31
        val exponent = (half ushr 10) and 0x1f
        var mantissa = half and 0x3ff
        val bits = when {
            exponent == 31 -> sign or (0xff shl 23) or (mantissa shl 13)
            exponent != 0 -> sign or ((exponent - 15 + 127) shl 23) or (mantissa shl 13)
            mantissa == 0 -> sign
            else -> { // subnormal: normalise the mantissa
                var shifts = 0
                while (mantissa and 0x400 == 0) { mantissa = mantissa shl 1; shifts++ }
                sign or ((127 - 14 - shifts) shl 23) or ((mantissa and 0x3ff) shl 13)
            }
        }
        return Float.fromBits(bits)
    }
}
