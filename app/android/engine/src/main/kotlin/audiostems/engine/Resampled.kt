package audiostems.engine

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * [source] ([frames] samples at [from] Hz) read at [to] Hz, as Demucs's own loader resamples (julius.resample_frac:
 * a windowed sinc over 24 zero crossings, rolloff 0.945, the edges padded by repeating the first and last sample,
 * the length floored). Each output sample weighs only the inputs its kernel reaches, so any pair of rates works.
 */
class Resampled(private val source: Source, private val frames: Int, from: Int, to: Int = 44100) : Source {
    private val old: Int
    private val new: Int
    private val first: IntArray
    private val kernels: Array<FloatArray>
    val length: Int

    init {
        var a = from; var b = to
        while (b != 0) { val r = a % b; a = b; b = r }
        old = from / a; new = to / a
        length = (frames.toLong() * new / old).toInt()
        val sr = min(old, new) * 0.945
        val half = ZEROS * old / sr // the kernel's reach in input samples
        first = IntArray(new)
        kernels = Array(new) { i ->
            val centre = old.toDouble() * i / new
            val start = ceil(centre - half).toInt()
            first[i] = start
            val kernel = DoubleArray(floor(centre + half).toInt() - start + 1) { j ->
                val t = (start + j - centre) * sr / old * PI
                val window = cos(t / ZEROS / 2).let { it * it }
                (if (t == 0.0) 1.0 else sin(t) / t) * window
            }
            val sum = kernel.sum()
            FloatArray(kernel.size) { (kernel[it] / sum).toFloat() }
        }
    }

    override fun read(start: Int, count: Int, left: FloatArray, right: FloatArray, into: Int) {
        if (count <= 0) return
        val last = start + count - 1
        val from = ((start / new).toLong() * old + first.min()).toInt()
        val until = ((last / new).toLong() * old + (0 until new).maxOf { first[it] + kernels[it].size }).toInt()
        // The inputs this piece needs, read once; outside the song the edge sample repeats.
        val lo = from.coerceIn(0, frames - 1)
        val hi = until.coerceIn(lo + 1, frames)
        val inLeft = FloatArray(hi - lo)
        val inRight = FloatArray(hi - lo)
        source.read(lo, hi - lo, inLeft, inRight, 0)
        for (n in start..last) {
            val phase = n % new
            val kernel = kernels[phase]
            val base = ((n / new).toLong() * old + first[phase]).toInt()
            var l = 0.0
            var r = 0.0
            for (j in kernel.indices) {
                val at = (base + j).coerceIn(lo, hi - 1) - lo
                l += kernel[j] * inLeft[at]
                r += kernel[j] * inRight[at]
            }
            left[into + n - start] = l.toFloat()
            right[into + n - start] = r.toFloat()
        }
    }

    private companion object {
        const val ZEROS = 24
    }
}
