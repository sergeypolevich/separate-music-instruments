package audiostems.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import java.io.File
import java.nio.FloatBuffer

/** The exported network (tools/android_models/export_htdemucs.py) in ONNX Runtime; [nanos] sums its run times. */
class OrtCore(model: File, options: OrtSession.SessionOptions = OrtSession.SessionOptions()) : Core, AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = environment.createSession(model.path, options)
    var nanos = 0L
        private set

    override fun run(spec: FloatArray, mix: FloatArray): Pair<FloatArray, FloatArray> {
        val started = System.nanoTime()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(spec), longArrayOf(1, 4, BINS.toLong(), FRAMES.toLong())).use { s ->
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(mix), longArrayOf(1, 2, SEGMENT.toLong())).use { m ->
                session.run(mapOf("spec" to s, "mix" to m)).use { result ->
                    fun flat(i: Int) = (result.get(i) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }
                    return (flat(0) to flat(1)).also { nanos += System.nanoTime() - started }
                }
            }
        }
    }

    override fun close() = session.close()
}
