package audiostems.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** In-place radix-2 FFT of [n] points (a power of two); [inverse] runs it with the opposite sign and no 1/n. */
class Fft(private val n: Int) {
    private val cosTable = DoubleArray(n / 2) { cos(-2 * PI * it / n) }
    private val sinTable = DoubleArray(n / 2) { sin(-2 * PI * it / n) }
    private val bitReversed = IntArray(n).also { table ->
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun run(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = bitReversed[i]
            if (j > i) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            for (start in 0 until n step size) for (k in 0 until half) {
                val c = cosTable[k * step]
                val s = if (inverse) -sinTable[k * step] else sinTable[k * step]
                val a = start + k
                val b = a + half
                val tr = re[b] * c - im[b] * s
                val ti = re[b] * s + im[b] * c
                re[b] = re[a] - tr; im[b] = im[a] - ti
                re[a] += tr; im[a] += ti
            }
            size *= 2
        }
    }
}
