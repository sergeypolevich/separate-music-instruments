package audiostems.engine

import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import kotlin.math.sqrt

/** Reads [count] samples from [start] of the song into [left] and [right] from [into]. */
fun interface Source {
    fun read(start: Int, count: Int, left: FloatArray, right: FloatArray, into: Int)
}

/** Takes the next [count] samples of every stem: `stems[source][channel]` from index 0. */
fun interface Sink {
    fun write(stems: Array<Array<FloatArray>>, count: Int)
}

/** The network on one segment: (spec, mix) -> (spec_out, wave_out), flat as the ONNX model's tensors. */
fun interface Core {
    fun run(spec: FloatArray, mix: FloatArray): Pair<FloatArray, FloatArray>
}

/**
 * A song separated as `demucs` does with shifts 0 (`separate` in tools/android_models/export_htdemucs.py): the song
 * normalised, segments every 3/4 of a segment joined with triangular weights, a short last segment centred in
 * real audio. Stems leave through the sink as soon as no later segment adds to them, so memory holds one segment.
 */
class Separator(private val core: Core, private val sources: Int = 4) {
    private val stride = (0.75 * SEGMENT).toInt()
    private val weight = FloatArray(SEGMENT) { i -> (if (i < SEGMENT / 2) i + 1 else SEGMENT - i).toFloat() / (SEGMENT / 2) }

    fun separate(frames: Int, source: Source, sink: Sink, progress: (Double) -> Unit = {}) {
        val (mean, std) = stats(frames, source)
        val sum = Array(sources) { Array(2) { FloatArray(SEGMENT) } }
        val total = FloatArray(SEGMENT)
        val left = FloatArray(SEGMENT)
        val right = FloatArray(SEGMENT)
        val wave = Array(2) { FloatArray(SEGMENT) }
        val out = Array(sources) { Array(2) { FloatArray(stride) } }
        val offsets = (0 until frames step stride).toList()
        for ((index, offset) in offsets.withIndex()) {
            val length = minOf(SEGMENT, frames - offset)
            val start = offset - (SEGMENT - length) / 2
            left.fill(0f); right.fill(0f)
            val from = maxOf(start, 0)
            val until = minOf(start + SEGMENT, frames)
            source.read(from, until - from, left, right, from - start)
            for (i in 0 until SEGMENT) {
                left[i] = ((left[i] - mean) / std).toFloat()
                right[i] = ((right[i] - mean) / std).toFloat()
            }
            val (specOut, waveOut) = core.run(Spectrogram.spec(left, right), left + right)
            val trim = (SEGMENT - length) / 2
            for (s in 0 until sources) {
                Spectrogram.ispec(specOut, s * 4 * BINS * FRAMES, wave[0], wave[1])
                for (c in 0 until 2) {
                    val base = (s * 2 + c) * SEGMENT + trim
                    val acc = sum[s][c]
                    for (i in 0 until length) acc[i] += weight[i] * (wave[c][trim + i] + waveOut[base + i])
                }
            }
            for (i in 0 until length) total[i] += weight[i]
            // Samples before the next segment's start are final.
            val done = if (index == offsets.lastIndex) length else stride
            var at = 0
            while (at < done) {
                val count = minOf(stride, done - at)
                for (s in 0 until sources) for (c in 0 until 2) for (i in 0 until count) {
                    out[s][c][i] = (sum[s][c][at + i] / total[at + i] * std + mean).toFloat()
                }
                sink.write(out, count)
                at += count
            }
            for (acc in sum.flatMap { it.asList() } + listOf(total)) {
                acc.copyInto(acc, 0, done, SEGMENT)
                acc.fill(0f, SEGMENT - done, SEGMENT)
            }
            progress((index + 1).toDouble() / offsets.size)
        }
    }

    /** The mean and (unbiased, as torch's) standard deviation of the song's mono mix, which `demucs` normalises by. */
    private fun stats(frames: Int, source: Source): Pair<Double, Double> {
        val left = FloatArray(SEGMENT)
        val right = FloatArray(SEGMENT)
        var sum = 0.0
        var squares = 0.0
        for (start in 0 until frames step SEGMENT) {
            val count = minOf(SEGMENT, frames - start)
            source.read(start, count, left, right, 0)
            for (i in 0 until count) {
                val mono = (left[i] + right[i]) / 2.0
                sum += mono; squares += mono * mono
            }
        }
        val mean = sum / frames
        return mean to sqrt((squares - frames * mean * mean) / (frames - 1))
    }
}
