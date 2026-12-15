package audiostems.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * beat_this "final0" (tools/android_models/export_beat_this.py): the frame logits of beats and downbeats, 50 a second,
 * as the desktop's Audio2Frames gives them. The log-mel spectrogram (LogMelSpect), the 1500-frame chunks with 6-frame
 * borders (split_predict_aggregate, keep_first) and the peaks (Postprocessor "minimal") are here; ONNX Runtime runs
 * the network on each chunk.
 */
class BeatThis(model: ByteArray) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = environment.createSession(model, OrtSession.SessionOptions().apply {
        // as OrtCore's: without the arena and planned buffers a chunk's activations are freed as they go
        setCPUArenaAllocator(false)
        setMemoryPatternOptimization(false)
    })

    /** Beat and downbeat logits of a mono signal at 22.05 kHz; [progress] after each chunk, 0 to 1. */
    fun logits(signal: FloatArray, progress: (Double) -> Unit = {}): Pair<FloatArray, FloatArray> = logits(mel(signal), progress) { chunk ->
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(chunk), longArrayOf(1, chunk.size / MELS.toLong(), MELS.toLong())).use { input ->
            session.run(mapOf("spect" to input)).use { result ->
                fun flat(i: Int) = (result.get(i) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                flat(0) to flat(1)
            }
        }
    }

    override fun close() = session.close()

    companion object {
        const val RATE = 22050
        const val MELS = 128
        private const val NFFT = 1024
        private const val HOP = 441
        private const val CHUNK = 1500
        private const val BORDER = 6

        private val window = DoubleArray(NFFT) { 0.5 - 0.5 * cos(2 * PI * it / NFFT) } // torch.hann_window, periodic
        private val norm = sqrt(NFFT.toDouble()) // normalized="frame_length": torch.stft divides by the frame length's root
        private val cosines = DoubleArray(NFFT / 2) { cos(-2 * PI * it / NFFT) }
        private val sines = DoubleArray(NFFT / 2) { sin(-2 * PI * it / NFFT) }

        /** torchaudio's melscale_fbanks(513, 30, 11000, 128, 22050, norm=None, mel_scale="slaney"): [mel][bin]. */
        private val bank: Array<DoubleArray> = run {
            fun toMel(hz: Double) = if (hz < 1000) hz * 3 / 200 else 15 + ln(hz / 1000) / (ln(6.4) / 27)
            fun toHz(mel: Double) = if (mel < 15) mel * 200 / 3 else 1000 * exp(ln(6.4) / 27 * (mel - 15))
            val low = toMel(30.0)
            val high = toMel(11000.0)
            val points = DoubleArray(MELS + 2) { toHz(low + (high - low) * it / (MELS + 1)) }
            Array(MELS) { m ->
                DoubleArray(NFFT / 2 + 1) { bin ->
                    val hz = RATE / 2.0 * bin / (NFFT / 2)
                    val down = (hz - points[m]) / (points[m + 1] - points[m])
                    val up = (points[m + 2] - hz) / (points[m + 2] - points[m + 1])
                    maxOf(0.0, minOf(down, up))
                }
            }
        }

        /** LogMelSpect: log1p(1000 * mel magnitude), frames of 128 one after another (frames x 128). */
        fun mel(signal: FloatArray): FloatArray {
            val frames = 1 + signal.size / HOP
            val out = FloatArray(frames * MELS)
            val re = DoubleArray(NFFT)
            val im = DoubleArray(NFFT)
            val magnitude = DoubleArray(NFFT / 2 + 1)
            for (f in 0 until frames) {
                for (i in 0 until NFFT) { re[i] = signal[reflect(f * HOP + i - NFFT / 2, signal.size)] * window[i]; im[i] = 0.0 }
                fft(re, im)
                for (bin in magnitude.indices) magnitude[bin] = sqrt(re[bin] * re[bin] + im[bin] * im[bin]) / norm
                for (m in 0 until MELS) {
                    var sum = 0.0
                    val row = bank[m]
                    for (bin in row.indices) if (row[bin] > 0) sum += row[bin] * magnitude[bin]
                    out[f * MELS + m] = ln1p(1000 * sum).toFloat()
                }
            }
            return out
        }

        /** split_predict_aggregate over [mel] with [run] for each chunk (frames x 128 in, logits per frame out). */
        fun logits(mel: FloatArray, progress: (Double) -> Unit = {}, run: (FloatArray) -> Pair<FloatArray, FloatArray>): Pair<FloatArray, FloatArray> {
            val frames = mel.size / MELS
            val starts = (-BORDER until frames - BORDER step CHUNK - 2 * BORDER).toMutableList()
            if (frames > CHUNK - 2 * BORDER) starts[starts.size - 1] = frames - (CHUNK - BORDER)
            val beat = FloatArray(frames) { -1000f }
            val downbeat = FloatArray(frames) { -1000f }
            for (start in starts.reversed()) { // keep_first: earlier chunks overwrite later ones
                val from = maxOf(start, 0)
                val until = minOf(start + CHUNK, frames)
                val left = maxOf(0, -start)
                val right = maxOf(0, minOf(BORDER, start + CHUNK - frames))
                val chunk = FloatArray((left + until - from + right) * MELS)
                System.arraycopy(mel, from * MELS, chunk, left * MELS, (until - from) * MELS)
                val (b, d) = run(chunk)
                for (i in BORDER until b.size - BORDER) {
                    val at = start + i
                    if (at in 0 until frames) { beat[at] = b[i]; downbeat[at] = d[i] }
                }
                progress((starts.size - starts.indexOf(start)).toDouble() / starts.size)
            }
            return beat to downbeat
        }

        /** Postprocessor "minimal": the beat times (s) of the logits' local maxima above 0, adjacent ones merged. */
        fun peaks(logits: FloatArray): DoubleArray {
            val frames = logits.indices.filter { t ->
                logits[t] > 0 && (maxOf(0, t - 3)..minOf(logits.size - 1, t + 3)).all { logits[it] <= logits[t] }
            }
            val merged = mutableListOf<Double>()
            var p = 0.0
            var count = 0
            for (frame in frames) {
                if (count > 0 && frame - p <= 1) { count++; p += (frame - p) / count }
                else { if (count > 0) merged.add(p); p = frame.toDouble(); count = 1 }
            }
            if (count > 0) merged.add(p)
            return DoubleArray(merged.size) { merged[it] / 50 }
        }

        /** numpy's `mode="reflect"`, as torch.stft's padding. */
        private fun reflect(i: Int, n: Int): Int {
            var k = i
            while (k < 0 || k >= n) k = if (k < 0) -k else 2 * (n - 1) - k
            return k
        }

        private fun fft(re: DoubleArray, im: DoubleArray) {
            var j = 0
            for (i in 1 until NFFT) {
                var bit = NFFT shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } }
            }
            var size = 2
            while (size <= NFFT) {
                val half = size / 2
                val step = NFFT / size
                for (start in 0 until NFFT step size) for (k in 0 until half) {
                    val c = cosines[k * step]
                    val s = sines[k * step]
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
}
