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

    /** The peak of each of [points] equal parts of the file (0–1), or null when it cannot be read. */
    external fun peaks(path: String, points: Int): FloatArray?
}
