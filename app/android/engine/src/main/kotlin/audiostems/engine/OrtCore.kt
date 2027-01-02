package audiostems.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import audiostems.engine.Spectrogram.BINS
import audiostems.engine.Spectrogram.FRAMES
import audiostems.engine.Spectrogram.SEGMENT
import java.io.File
import java.nio.FloatBuffer

/** ONNX Runtime's one environment, its usage events off: Windows builds hand them to Windows, where
 *  ORT_DISABLE_TELEMETRY does not reach (audio_stems/separator.py does the same from Python). */
fun ortEnvironment(): OrtEnvironment = OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }

/**
 * The exported network (tools/android_models/export_htdemucs.py) in ONNX Runtime; [nanos] sums its run times.
 * Either the whole model file, or the network without its weights (split_weights.py) and its [weights] built from the
 * author's file, which ONNX Runtime uses in place without copying.
 */
class OrtCore private constructor(open: (OrtEnvironment) -> OrtSession, private val tensors: List<OnnxTensor>) : Core, AutoCloseable {
    constructor(model: File, options: OrtSession.SessionOptions = options()) : this({ it.createSession(model.path, options) }, emptyList())

    private val environment = ortEnvironment()
    private val session = open(environment)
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

    override fun close() {
        session.close()
        tensors.forEach { it.close() }
    }

    companion object {
        fun withWeights(graph: ByteArray, weights: Map<String, Weights.Constant>, options: OrtSession.SessionOptions = options()): OrtCore {
            val environment = ortEnvironment()
            val tensors = weights.mapValues { (_, c) -> OnnxTensor.createTensor(environment, c.values, c.shape) }
            options.addExternalInitializers(tensors)
            return OrtCore({ it.createSession(graph, options) }, tensors.values.toList())
        }

        /** Options that keep one chunk under 0.9 GB instead of 2.6: ONNX Runtime's arena and planned buffers hold
         * every layer's activations, and its constant folding makes it hold buffers longer (measured, not understood). */
        fun options() = OrtSession.SessionOptions().apply {
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
            addConfigEntry("optimization.disable_specified_optimizers", "ConstantFolding")
        }
    }
}

/** BS-RoFormer's network (tools/android_models/export_bs_roformer.py) in ONNX Runtime: a window's features to its
 *  six stems' masks, as [Roformer] takes them; its weights built from the checkpoint as [OrtCore.withWeights] does. */
class OrtMasks(graph: ByteArray, weights: Map<String, Weights.Constant>, options: OrtSession.SessionOptions = OrtCore.options()) :
    (FloatArray) -> FloatArray, AutoCloseable {
    private val environment = ortEnvironment()
    private val tensors = weights.mapValues { (_, c) -> OnnxTensor.createTensor(environment, c.values, c.shape) }
    private val session = environment.createSession(graph, options.apply { addExternalInitializers(tensors) })

    override fun invoke(features: FloatArray): FloatArray =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), longArrayOf(1, Roformer.FRAMES.toLong(), Roformer.FEATURES.toLong())).use { input ->
            session.run(mapOf("features" to input)).use { (it.get(0) as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also(b::get) } }
        }

    override fun close() {
        session.close()
        tensors.values.forEach { it.close() }
    }
}
