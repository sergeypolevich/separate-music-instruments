package audiostems.engine

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.zip.ZipFile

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

    /**
     * As [build], from [cache] when it is there: the built constants one after another as float32, written on the
     * first call (converting 42 million halves took 11 s per song on the POCO; mapping the file takes nothing, and
     * its pages are the file's, which Android can drop and read again). [cache]'s name must change with the file or
     * the recipes. Should the cache not be written (a full disk), the constants built in memory serve.
     */
    fun cached(safetensors: File, recipes: JSONObject, cache: File): Map<String, Constant> {
        val shapes = recipes.keys().asSequence().associateWith { name ->
            recipes.getJSONObject(name).getJSONArray("shape").let { s -> LongArray(s.length()) { s.getLong(it) } }
        }
        val bytes = shapes.values.sumOf { shape -> shape.fold(4L) { a, b -> a * b } }
        if (!cache.isFile || cache.length() != bytes) {
            val built = build(safetensors, recipes)
            val partial = File(cache.path + ".part")
            try {
                RandomAccessFile(partial, "rw").use { file ->
                    file.setLength(0)
                    for (constant in built.values) {
                        val out = ByteBuffer.allocate(constant.values.capacity() * 4).order(ByteOrder.nativeOrder())
                        out.asFloatBuffer().put(constant.values.duplicate().apply { rewind() })
                        file.channel.write(out)
                    }
                }
                cache.delete() // a wrong-sized one; renameTo does not replace a file everywhere
                if (!partial.renameTo(cache)) return built
            } catch (_: java.io.IOException) {
                partial.delete()
                return built
            }
        }
        return mapped(cache, shapes, bytes)
    }

    /**
     * BS-RoFormer's constants from audio-separator's float32 checkpoint (a torch zip whose tensors are stored
     * uncompressed), by the recipes split_weights.py wrote: `tensors` (key → zip entry, element offset, shape) and
     * `constants` (name → key, rows, transpose, scale, shape). Written to [cache] one constant at a time, then mapped
     * as [cached] does; a cache that cannot be written (a full disk) throws.
     */
    fun fromCheckpoint(checkpoint: File, weights: JSONObject, cache: File): Map<String, Constant> {
        val recipes = weights.getJSONObject("constants")
        val tensors = weights.getJSONObject("tensors")
        val shapes = recipes.keys().asSequence().associateWith { name ->
            recipes.getJSONObject(name).getJSONArray("shape").let { s -> LongArray(s.length()) { s.getLong(it) } }
        }
        val bytes = shapes.values.sumOf { shape -> shape.fold(4L) { a, b -> a * b } }
        if (!cache.isFile || cache.length() != bytes) {
            val partial = File(cache.path + ".part")
            try {
                ZipFile(checkpoint).use { zip ->
                    RandomAccessFile(partial, "rw").use { file ->
                        file.setLength(0)
                        for (name in shapes.keys) {
                            val recipe = recipes.getJSONObject(name)
                            val tensor = tensors.getJSONObject(recipe.getString("key"))
                            val dims = tensor.getJSONArray("shape").let { s -> IntArray(s.length()) { s.getInt(it) } }
                            val rowSize = dims.drop(1).fold(1) { a, b -> a * b }
                            val rows = recipe.optJSONArray("rows")
                            val first = rows?.getInt(0) ?: 0
                            val count = (rows?.getInt(1) ?: dims.firstOrNull() ?: 1) - first
                            val size = count * rowSize
                            val raw = ByteArray(size * 4)
                            zip.getInputStream(zip.getEntry(tensor.getString("entry"))).use { input ->
                                var skip = (tensor.getLong("offset") + first.toLong() * rowSize) * 4
                                while (skip > 0) skip -= input.skip(skip).also { if (it <= 0) throw java.io.EOFException(name) }
                                var at = 0
                                while (at < raw.size) at += input.read(raw, at, raw.size - at).also { if (it < 0) throw java.io.EOFException(name) }
                            }
                            val values = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                            val transpose = recipe.optBoolean("transpose")
                            val scale = recipe.optDouble("scale", 1.0).toFloat()
                            val out = ByteBuffer.allocate(size * 4).order(ByteOrder.nativeOrder())
                            val floats = out.asFloatBuffer()
                            for (i in 0 until size) floats.put(if (transpose) (i % rowSize) * count + i / rowSize else i, values.get(i) * scale)
                            require(shapes.getValue(name).fold(1L) { a, b -> a * b } == size.toLong()) { "$name: the recipe's shape does not hold $size values" }
                            file.channel.write(out)
                        }
                    }
                }
                cache.delete()
                if (!partial.renameTo(cache)) throw java.io.IOException("the weights cache could not be renamed")
            } catch (e: Exception) {
                partial.delete()
                throw e
            }
        }
        return mapped(cache, shapes, bytes)
    }

    private fun mapped(cache: File, shapes: Map<String, LongArray>, bytes: Long): Map<String, Constant> {
        RandomAccessFile(cache, "r").use { file ->
            val mapped = file.channel.map(FileChannel.MapMode.READ_ONLY, 0, bytes)
            var offset = 0
            return shapes.mapValues { (_, shape) ->
                val size = shape.fold(4L) { a, b -> a * b }.toInt()
                // slice() resets the byte order: set it again before the float view; position and limit apart, as
                // android.jar's return a Buffer, not a ByteBuffer
                mapped.position(offset)
                mapped.limit(offset + size)
                val values = mapped.slice().order(ByteOrder.nativeOrder()).asFloatBuffer()
                mapped.clear()
                offset += size
                Constant(values, shape)
            }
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
