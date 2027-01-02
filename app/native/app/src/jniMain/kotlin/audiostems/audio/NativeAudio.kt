package audiostems.audio

/** The audio core (app/native/audio, einspila_audio.h) through JNI. A handle is one open project's player. */
object NativeAudio {
    init {
        // the packaged app's resources folder, else java.library.path (a development run)
        val packaged = System.getProperty("compose.application.resources.dir")?.let { java.io.File(it, System.mapLibraryName("einspila_audio")) }
        if (packaged != null && packaged.isFile) System.load(packaged.absolutePath) else System.loadLibrary("einspila_audio")
    }

    /** Opens the stems and the output device; an IOException names what failed. */
    external fun open(paths: Array<String>): Long
    external fun close(handle: Long)
    external fun play(handle: Long)
    external fun pause(handle: Long)
    external fun seek(handle: Long, seconds: Double)
    external fun setRate(handle: Long, rate: Double)
    external fun setGain(handle: Long, stem: Int, gain: Float)
    external fun position(handle: Long): Double
    external fun duration(handle: Long): Double
    external fun outputLatency(handle: Long): Double
    /** A gapless loop in seconds; end <= start: none. */
    external fun setLoop(handle: Long, start: Double, end: Double)
    /** The song's beats in seconds (empty: no metronome). */
    external fun setBeats(handle: Long, beats: DoubleArray)
    external fun setClickGain(handle: Long, gain: Float)
    /** Pauses and prepares a count-in for the next play: clicks and the stems' start in seconds after it. */
    external fun countIn(handle: Long, clicks: DoubleArray, start: Double)
    /** A stem's EQ: 4 floats a band (type 0 low shelf, 1 bell, 2 high shelf; Hz; dB; Q); empty: off. */
    external fun setEq(handle: Long, stem: Int, bands: FloatArray)

    /** The peak of each of [points] equal parts of the file (0–1), or null when it cannot be read. */
    external fun peaks(path: String, points: Int): FloatArray?
}
