package audiostems.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// The page's practice arithmetic (playback.mjs), the same rules: the audio core plays what these decide.

/** Index of the first beat at or after [songTime] (beats are sorted). */
fun firstBeatAtOrAfter(beats: List<Double>, songTime: Double): Int {
    var low = 0
    var high = beats.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (beats[middle] < songTime - 1e-6) low = middle + 1 else high = middle
    }
    return low
}

/** A loop dragged over the waveforms with its ends on the nearest beats, at least one beat long; as dragged without beats. */
fun snapLoop(from: Double, to: Double, beats: List<Double>): Pair<Double, Double> {
    val start = min(from, to)
    val end = max(from, to)
    if (beats.size < 2) return start to end
    fun nearest(time: Double): Int {
        val index = firstBeatAtOrAfter(beats, time)
        if (index == 0) return 0
        if (index == beats.size) return beats.size - 1
        return if (time - beats[index - 1] <= beats[index] - time) index - 1 else index
    }
    var first = nearest(start)
    var last = nearest(end)
    if (last <= first) last = first + 1
    if (last >= beats.size) {
        last = beats.size - 1
        first = min(first, last - 1)
    }
    return beats[first] to beats[last]
}

/** The count-in from the press: [clicks] one beat apart (the press is beat 0, silent), the stems from [audioStart];
 *  the next beat after the last click is the song's first beat at or after the position. Seconds after the press. */
class CountIn(val clicks: List<Double>, val audioStart: Double, val period: Double)

fun countInPlan(beats: List<Double>, position: Double, count: Int = 4, rate: Double = 1.0): CountIn? {
    if (beats.size < 2) return null
    val index = min(firstBeatAtOrAfter(beats, position), max(0, beats.size - 2))
    val near = beats.subList(index, min(beats.size, index + 5))
    val gaps = near.indices.drop(1).map { near[it] - near[it - 1] }.filter { it > 0 }.sorted()
    val period = gaps[gaps.size shr 1] / rate  // a song second lasts 1/rate seconds at another speed
    var downbeat = (count + 1) * period
    var audioStart = downbeat - max(0.0, beats[index] - position) / rate
    if (audioStart < 0) {  // a pickup longer than the count-in: everything later
        downbeat -= audioStart
        audioStart = 0.0
    }
    return CountIn(List(count) { downbeat - (count - it) * period }, audioStart, period)
}

/** The song's tempo at [songTime] from the analysis' [[time, bpm], ...]. */
fun tempoAt(tempo: List<Pair<Double, Double>>, songTime: Double): Double? {
    if (tempo.isEmpty()) return null
    var low = 0
    var high = tempo.size - 1
    while (low < high) {
        val middle = (low + high + 1) shr 1
        if (tempo[middle].first <= songTime) low = middle else high = middle - 1
    }
    return tempo[low].second
}

/** "150 BPM", "151.1 BPM": the tempo heard at this speed, to one decimal without a trailing ".0". */
fun formatBpm(bpm: Double?, rate: Double = 1.0): String {
    if (bpm == null || bpm == 0.0) return ""
    val tenths = (bpm * rate * 10).roundToLong()
    return if (tenths % 10 == 0L) "${tenths / 10} BPM" else "${tenths / 10}.${abs(tenths % 10)} BPM"
}

/** Speech or free-time music gives beats no metronome can follow. */
fun rhythmFound(bpm: Double, beats: Int) = bpm in 40.0..240.0 && beats >= 8

/** Metronome volume: 50 % is about as loud as the project, 100 % twice as loud. */
fun metronomeGain(percent: Float) = percent.coerceIn(0f, 100f) / 50f * 0.5f
