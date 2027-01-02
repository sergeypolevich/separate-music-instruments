package audiostems.audio

import cnames.structs.ea_player
import einspila_audio.*
import kotlinx.cinterop.*

/** The audio core (app/native/audio, einspila_audio.h) through cinterop, as jniMain's through JNI. A handle is one
 *  open project's player. */
object NativeAudio {
    private fun player(handle: Long) = handle.toCPointer<ea_player>()

    /** Opens the stems and the output device; an IOException names what failed. */
    fun open(paths: Array<String>): Long = memScoped {
        val error = allocArray<ByteVar>(512)
        val player = ea_open(paths.toList().toCStringArray(this), paths.size, error, 512) ?: throw java.io.IOException(error.toKString())
        player.rawValue.toLong()
    }
    fun close(handle: Long) = ea_close(player(handle))
    fun play(handle: Long) = ea_play(player(handle))
    fun pause(handle: Long) = ea_pause(player(handle))
    fun seek(handle: Long, seconds: Double) = ea_seek(player(handle), seconds)
    fun setRate(handle: Long, rate: Double) = ea_set_rate(player(handle), rate)
    fun setGain(handle: Long, stem: Int, gain: Float) = ea_set_gain(player(handle), stem, gain)
    fun position(handle: Long): Double = ea_position(player(handle))
    fun duration(handle: Long): Double = ea_duration(player(handle))
    fun outputLatency(handle: Long): Double = ea_output_latency(player(handle))
    fun setLoop(handle: Long, start: Double, end: Double) = ea_set_loop(player(handle), start, end)
    fun setBeats(handle: Long, beats: DoubleArray) = beats.usePinned { ea_set_beats(player(handle), if (beats.isEmpty()) null else it.addressOf(0), beats.size) }
    fun setClickGain(handle: Long, gain: Float) = ea_set_click_gain(player(handle), gain)
    fun countIn(handle: Long, clicks: DoubleArray, start: Double) =
        clicks.usePinned { ea_count_in(player(handle), if (clicks.isEmpty()) null else it.addressOf(0), clicks.size, start) }
    fun setEq(handle: Long, stem: Int, bands: FloatArray) =
        bands.usePinned { ea_set_eq(player(handle), stem, if (bands.isEmpty()) null else it.addressOf(0), bands.size / 4) }

    /** The peak of each of [points] equal parts of the file (0–1), or null when it cannot be read. */
    fun peaks(path: String, points: Int): FloatArray? {
        val out = FloatArray(points)
        val count = out.usePinned { ea_peaks(path, points, it.addressOf(0)) }
        return if (count < 0) null else out.copyOf(count)
    }
}
