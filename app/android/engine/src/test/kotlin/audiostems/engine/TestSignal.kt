package audiostems.engine

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** `test_signal` of tools/android_models/export_htdemucs.py: computed in double, stored as float. */
fun testSignal(frames: Int): Pair<FloatArray, FloatArray> {
    val left = FloatArray(frames)
    val right = FloatArray(frames)
    for (n in 0 until frames) {
        val t = n / 44100.0
        val tones = 0.3 * sin(2 * PI * 110 * t) + 0.2 * sin(2 * PI * 440 * t) + 0.1 * sin(2 * PI * 1320 * t)
        val pulse = 0.5 * exp(-30 * (t % 0.5)) * sin(2 * PI * 60 * t)
        val sweep = 0.05 * sin(2 * PI * (200 * t + 300 * t * t))
        left[n] = (tones + pulse + sweep).toFloat()
        right[n] = (0.8 * tones + pulse - sweep).toFloat()
    }
    return left to right
}

/** A song held in memory. */
class ArraySource(private val left: FloatArray, private val right: FloatArray) : Source {
    override fun read(start: Int, count: Int, left: FloatArray, right: FloatArray, into: Int) {
        this.left.copyInto(left, into, start, start + count)
        this.right.copyInto(right, into, start, start + count)
    }
}

/** Collects the stems a separation writes. */
class ArraySink(frames: Int, sources: Int = 4) : Sink {
    val stems = Array(sources) { Array(2) { FloatArray(frames) } }
    var written = 0

    override fun write(stems: Array<Array<FloatArray>>, count: Int) {
        for (s in stems.indices) for (c in 0 until 2) stems[s][c].copyInto(this.stems[s][c], written, 0, count)
        written += count
    }
}
