package audiostems.api

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln

/**
 * The desktop's beats.py (algorithm 3) and analysis.song_result in Kotlin: from beat_this's frame logits, one chain of
 * beats through the song, cut into runs of one tempo, each on a fixed grid when one holds it, and the bar starts.
 * Read beats.py for the why of each step; the code here follows it line by line.
 */
object Beats {
    const val ALGORITHM = 3
    private const val FPS = 200
    private const val ALPHA = 400.0

    private fun sigmoid(x: Float) = 1 / (1 + exp(-x.toDouble()))
    private fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val sorted = values.sortedArray()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
    private fun diff(values: DoubleArray) = DoubleArray(maxOf(0, values.size - 1)) { values[it + 1] - values[it] }
    private fun arange(start: Double, stop: Double, step: Double) = DoubleArray(maxOf(0, ceil((stop - start) / step).toInt())) { start + it * step }
    private fun round(value: Double, digits: Int) = Math.rint(value * Math.pow(10.0, digits.toDouble())) / Math.pow(10.0, digits.toDouble())
    private fun argmax(values: DoubleArray): Int { var best = 0; for (i in values.indices) if (values[i] > values[best]) best = i; return best }

    /** _evidence: the beat activation upsampled from 50 to 200 frames a second. */
    private fun evidence(logits: FloatArray): DoubleArray {
        val act = DoubleArray(logits.size) { sigmoid(logits[it]) }
        return DoubleArray(((logits.size - 1) / 50.0 * FPS).toInt() + 1) { i ->
            val at = i * 50.0 / FPS
            val k = minOf(at.toInt(), act.size - 1)
            if (k + 1 < act.size) act[k] + (act[k + 1] - act[k]) * (at - k) else act[k]
        }
    }

    /** _chain: the frames of the beats maximising the activation under them less ALPHA * log(interval ratio)^2. */
    private fun chain(act: DoubleArray, period: Double, spread: Double = 0.25, maxStep: Int = 4): IntArray {
        val intervals = IntArray(ceil(period * (1 + spread)).toInt() - (period * (1 - spread)).toInt() + 1) { (period * (1 - spread)).toInt() + it }
        val n = act.size
        val m = intervals.size
        val score = Array(n) { DoubleArray(m) { Double.NEGATIVE_INFINITY } }
        val back = Array(n) { IntArray(m) { -1 } }
        val logI = DoubleArray(m) { ln(intervals[it].toDouble()) }
        for (t in 0 until n) for (i in 0 until m) {
            val prev = t - intervals[i]
            if (prev < 0) continue
            var bestOld = -1
            var best = Double.NEGATIVE_INFINITY
            for (j in maxOf(0, i - maxStep)..minOf(m - 1, i + maxStep)) { // further changes cost infinity
                val d = logI[i] - logI[j]
                val candidate = score[prev][j] - ALPHA * d * d
                if (candidate > best) { best = candidate; bestOld = j }
            }
            val opening = act[prev] // the previous beat starts the chain
            score[t][i] = maxOf(best, opening) + act[t]
            back[t][i] = if (opening > best) -2 else bestOld
        }
        var t = argmax(DoubleArray(n) { score[it].max() })
        var i = argmax(score[t])
        val beats = mutableListOf(t)
        while (true) {
            val step = back[t][i]
            t -= intervals[i]
            beats.add(t)
            if (step < 0) return beats.reversed().toIntArray()
            i = step
        }
    }

    private fun trim(frames: IntArray, act: DoubleArray, floor: Double = 0.3): IntArray {
        val clear = frames.indices.filter { act[frames[it]] >= floor }
        return if (clear.isEmpty()) frames else frames.copyOfRange(clear.first(), clear.last() + 1)
    }

    /** _sections: runs of one tempo, [first, end) beat indices. */
    private fun sections(chain: DoubleArray, minLen: Int = 32, penalty: Double = 16.0, merge: Double = 0.04, step: Int = 4): List<IntArray> {
        val n = chain.size
        val win = 8
        val local = DoubleArray(n) { k -> 60.0 * 2 * win / (chain[minOf(n - 1, k + win)] - chain[maxOf(0, k - win)]) }
        if (n < 2 * minLen) return listOf(intArrayOf(0, n))
        val cuts = (0 until n step step).filter { it == 0 || it in minLen..n - minLen } + n
        val best = HashMap<Int, Pair<Double, List<IntArray>>>().apply { put(0, 0.0 to emptyList()) }
        for (j in cuts.drop(1)) {
            var chosen: Pair<Double, List<IntArray>>? = null
            for (i in cuts) {
                val before = best[i] ?: continue
                if (i >= j || j - i < minLen) continue
                val part = local.copyOfRange(i, j)
                val mid = median(part)
                val cost = before.first + part.sumOf { val off = minOf(abs(it / mid - 1) * 100, 3.0); off * off } / 16 + penalty
                if (chosen == null || cost < chosen.first) chosen = cost to before.second + listOf(intArrayOf(i, j))
            }
            if (chosen != null) best[j] = chosen
        }
        val found = best.getValue(n).second
        val runs = mutableListOf(found[0])
        for (run in found.drop(1)) {
            val last = runs.last()
            if (abs(median(local.copyOfRange(last[0], last[1])) / median(local.copyOfRange(run[0], run[1])) - 1) < merge) runs[runs.size - 1] = intArrayOf(last[0], run[1])
            else runs.add(run)
        }
        return runs
    }

    /** _grid: the fixed grid that sits on the most activation (a whole BPM when as good), or null below [fit]. */
    private fun grid(act: DoubleArray, first: Double, last: Double, bpm: Double, fit: Double = 0.6): DoubleArray? {
        fun bestPhase(tempo: Double, step: Double): Pair<Double, DoubleArray> {
            val period = 60 / tempo
            val count = ((last - first + 0.2) / period).toInt() + 1
            val phases = arange(-0.1, period - 0.1, step)
            var bestScore = Double.NEGATIVE_INFINITY
            var bestPhase = 0.0
            for (phase in phases) {
                var sum = 0.0
                for (k in 0 until count) sum += act[Math.rint((first + phase + k * period) * FPS).toInt().coerceIn(0, act.size - 1)]
                if (sum / count > bestScore) { bestScore = sum / count; bestPhase = phase }
            }
            return bestScore to DoubleArray(count) { first + bestPhase + it * period }
        }
        var (score, beats) = arange(bpm * 0.985, bpm * 1.015, 0.02).map { bestPhase(it, 0.005) }.reduce { a, b -> if (b.first > a.first) b else a }
        val tempo = 60 / median(diff(beats))
        val whole = Math.rint(tempo)
        if (abs(tempo - whole) < 0.06) {
            val (wholeScore, wholeBeats) = bestPhase(whole, 0.002)
            if (wholeScore >= score - 0.01) { score = wholeScore; beats = wholeBeats }
        }
        return if (score >= fit) beats else null
    }

    /** _smooth: a straight line through +-half beats around each one. */
    private fun smooth(beats: DoubleArray, half: Int = 4) = DoubleArray(beats.size) { i ->
        val lo = maxOf(0, i - half)
        val hi = minOf(beats.size, i + half + 1)
        val count = hi - lo
        val meanK = (lo until hi).average()
        val meanB = (lo until hi).sumOf { beats[it] } / count
        val slope = (lo until hi).sumOf { (it - meanK) * (beats[it] - meanB) } / (lo until hi).sumOf { (it - meanK) * (it - meanK) }
        meanB + slope * (i - meanK)
    }

    class Track(val beats: DoubleArray, val tempo: List<Pair<Double, Double>>, val mode: String)

    /** beats.track: beat times (seconds of the file), [start, bpm] of each tempo run, and «steady» or «live». */
    fun track(logits: FloatArray, peaks: DoubleArray): Track {
        if (peaks.size < 8) return Track(peaks, emptyList(), "live")
        val gaps = diff(peaks)
        val typical = median(gaps)
        val period = median(gaps.filter { it > 0.75 * typical && it < 1.33 * typical }.toDoubleArray())
        val act = evidence(logits)
        val chain = trim(chain(act, period * FPS), act).map { it.toDouble() / FPS }.toDoubleArray()
        val found = mutableListOf<DoubleArray>()
        val tempo = mutableListOf<Pair<Double, Double>>()
        var grids = 0
        for ((first, end) in sections(chain).map { it[0] to it[1] }) {
            var part = chain.copyOfRange(first, end)
            val bpm = 60 / median(diff(part))
            val grid = if (part.size > 8) grid(act, part[0], part[part.size - 1], bpm) else null
            part = grid ?: smooth(part)
            if (grid != null) grids++
            if (found.isNotEmpty()) { // the run before ends on its own grid: no beat closer than half a beat to its last one
                val after = found.last().last() + 0.5 * median(diff(part))
                part = part.filter { it > after }.toDoubleArray()
            }
            if (part.isNotEmpty()) {
                found.add(part)
                tempo.add(part[0] to if (part.size > 1) round(60 / median(diff(part)), 1) else round(bpm, 1))
            }
        }
        return Track(found.flatMap { it.toList() }.toDoubleArray(), tempo, if (grids == tempo.size && grids == 1) "steady" else "live")
    }

    /** beats.bars: bar starts among the beats, one meter (4, or 3 when clearly better) for the song. */
    fun bars(beats: DoubleArray, downbeatLogits: FloatArray, switch: Double = 4.0): List<Double> {
        if (beats.isEmpty()) return emptyList()
        val act = DoubleArray(downbeatLogits.size) { sigmoid(downbeatLogits[it]) }
        val strength = DoubleArray(beats.size) { k ->
            val frame = Math.rint(beats[k] * 50).toInt().coerceIn(0, act.size - 1)
            (maxOf(0, frame - 2)..minOf(act.size - 1, frame + 2)).maxOf { act[it] }
        }
        val found = listOf(3, 4).map { meter ->
            var score = DoubleArray(meter)
            val back = Array(beats.size) { IntArray(meter) }
            for ((k, value) in strength.withIndex()) {
                val top = argmax(score)
                val jump = score[top] - switch
                back[k] = IntArray(meter) { if (score[it] >= jump) it else top }
                score = DoubleArray(meter) { maxOf(score[it], jump) + if (it == k % meter) value else 0.0 }
            }
            var phase = argmax(score)
            val starts = mutableListOf<Double>()
            for (k in beats.indices.reversed()) {
                if (k % meter == phase) starts.add(beats[k])
                phase = back[k][phase]
            }
            score.max() * meter / beats.size to starts.reversed()
        }
        return if (found[0].first > found[1].first + 0.1) found[0].second else found[1].second
    }

    /** analysis.song_result: song time (0 = where the music starts), the longest run's tempo as `bpm`. */
    fun songResult(track: Track, downbeats: List<Double>, start: Double): JSONObject {
        val found = track.beats.map { it - start }.filter { it >= -0.05 }.toDoubleArray()
        val bars = downbeats.map { it - start }.filter { it >= -0.05 }.sorted().map { round(it, 4) }
        val result = JSONObject().put("beats", JSONArray(found.map { round(it, 4) })).put("downbeats", JSONArray(bars))
            .put("mode", track.mode).put("algorithm", ALGORITHM)
        if (found.size < 2) return result.put("bpm", JSONObject.NULL).put("tempo", JSONArray())
        val runs = track.tempo.ifEmpty { listOf(found[0] + start to round(60 / median(diff(found)), 1)) }
        val tempo = runs.filter { it.first - start < found.last() }.map { round(maxOf(found[0], it.first - start), 3) to it.second }
        val ends = tempo.drop(1).map { it.first } + found.last()
        val bpm = tempo.indices.maxByOrNull { ends[it] - tempo[it].first }?.let { tempo[it].second }
        return result.put("bpm", bpm ?: JSONObject.NULL).put("tempo", JSONArray(tempo.map { JSONArray(listOf(it.first, it.second)) }))
    }
}
