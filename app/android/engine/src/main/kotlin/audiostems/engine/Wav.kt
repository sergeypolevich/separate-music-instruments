package audiostems.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A stereo WAV read in pieces: 16-bit PCM or 32-bit float at any rate (the caller checks [rate]). */
class WavSource(file: File) : Source, AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    private val dataStart: Long
    private val float: Boolean
    val rate: Int
    val frames: Int

    init {
        val header = ByteArray(12).also { input.readFully(it) }
        require(String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WAVE") { "not a WAV file" }
        var format = 0
        var channels = 0
        var bits = 0
        var sampleRate = 0
        while (true) {
            val chunk = ByteArray(8).also { input.readFully(it) }
            val size = ByteBuffer.wrap(chunk, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            val id = String(chunk, 0, 4)
            if (id == "fmt ") {
                val fmt = ByteBuffer.wrap(ByteArray(size.toInt()).also { input.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
                format = fmt.getShort(0).toInt()
                channels = fmt.getShort(2).toInt()
                sampleRate = fmt.getInt(4)
                bits = fmt.getShort(14).toInt()
                if (format == 0xFFFE) format = fmt.getShort(24).toInt() // WAVE_FORMAT_EXTENSIBLE: the sub-format
            } else if (id == "data") {
                dataStart = input.filePointer
                float = format == 3 && bits == 32
                require(channels == 2 && (float || (format == 1 && bits == 16))) { "needs stereo 16-bit or float WAV" }
                rate = sampleRate
                frames = (size / (channels * bits / 8)).toInt()
                break
            } else {
                input.seek(input.filePointer + size + (size and 1))
            }
        }
    }

    override fun read(start: Int, count: Int, left: FloatArray, right: FloatArray, into: Int) {
        val width = if (float) 8 else 4
        val bytes = ByteArray(count * width)
        input.seek(dataStart + start.toLong() * width)
        input.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            if (float) {
                left[into + i] = buffer.float
                right[into + i] = buffer.float
            } else {
                left[into + i] = buffer.short / 32768f
                right[into + i] = buffer.short / 32768f
            }
        }
    }

    override fun close() = input.close()
}

/** Writes a stereo WAV as it comes, 32-bit float or [pcm16] (rounded as libsndfile, clipped); [close] fills in the sizes. */
class WavWriter(private val file: File, private val rate: Int = 44100, private val pcm16: Boolean = false) : AutoCloseable {
    // Buffered: small writes are slow on Android's shared storage.
    private val output = file.outputStream().buffered(1 shl 20).apply { write(ByteArray(44)) }
    private var frames = 0L

    fun write(left: FloatArray, right: FloatArray, count: Int) {
        if (pcm16) {
            val samples = ShortArray(count * 2)
            for (i in 0 until count * 2) {
                val v = if (i % 2 == 0) left[i / 2] else right[i / 2]
                samples[i] = Math.round(v * 32767f).coerceIn(-32768, 32767).toShort()
            }
            val buffer = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asShortBuffer().put(samples)
            output.write(buffer.array())
        } else {
            val samples = FloatArray(count * 2)
            for (i in 0 until count) { samples[2 * i] = left[i]; samples[2 * i + 1] = right[i] }
            val buffer = ByteBuffer.allocate(count * 8).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asFloatBuffer().put(samples)
            output.write(buffer.array())
        }
        frames += count
    }

    override fun close() {
        val width = if (pcm16) 4 else 8
        val data = frames * width
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt((36 + data).toInt()).put("WAVE".toByteArray())
            .put("fmt ".toByteArray()).putInt(16).putShort(if (pcm16) 1 else 3).putShort(2).putInt(rate).putInt(rate * width)
            .putShort(width.toShort()).putShort(if (pcm16) 16 else 32).put("data".toByteArray()).putInt(data.toInt())
        output.close()
        RandomAccessFile(file, "rw").use { it.write(header.array()) }
    }
}

/** Each stem into its own float WAV: `<name>.wav` in [dir]. */
class WavStemSink(dir: File, names: List<String>) : Sink, AutoCloseable {
    private val writers = names.map { WavWriter(File(dir, "$it.wav")) }

    override fun write(stems: Array<Array<FloatArray>>, count: Int) {
        for ((s, writer) in writers.withIndex()) writer.write(stems[s][0], stems[s][1], count)
    }

    override fun close() = writers.forEach { it.close() }
}
