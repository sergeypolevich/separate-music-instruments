// ONNX Runtime's Java API as the shared code uses it, over its C API: the app's OrtBridge.m implements [NativeRuntime].
package ai.onnxruntime

import java.nio.FloatBuffer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned

/** [count] floats at [address] with their shape. */
class NativeTensor(val name: String, val address: Long, val count: Long, val shape: List<Long>)

/** A run's outputs: their floats stay at their addresses until [close]. */
interface NativeResult {
    fun address(index: Int): Long
    fun count(index: Int): Long
    fun close()
}

interface NativeSession {
    /** Null when the run fails; [NativeRuntime.error] then says why. */
    fun run(inputs: List<NativeTensor>): NativeResult?
    fun close()
}

interface NativeRuntime {
    /** The network in the file [path], or in the [size] bytes at [model]; [weights] are read in place until it is closed. */
    fun open(path: String?, model: Long, size: Long, arena: Boolean, patterns: Boolean, config: Map<String, String>, weights: List<NativeTensor>): NativeSession?
    fun error(): String
}

class OrtException(message: String) : Exception(message)

class OrtEnvironment private constructor() {
    fun setTelemetry(on: Boolean) {} // iOS: ORT_DISABLE_TELEMETRY is set before ONNX Runtime loads
    fun createSession(path: String, options: OrtSession.SessionOptions) = OrtSession(open(path, 0, 0, options), options)
    fun createSession(model: ByteArray, options: OrtSession.SessionOptions) =
        model.usePinned { OrtSession(open(null, it.addressOf(0).toLong(), model.size.toLong(), options), options) }

    private fun open(path: String?, model: Long, size: Long, options: OrtSession.SessionOptions): NativeSession =
        native!!.open(path, model, size, options.arena, options.patterns, options.config, options.weights.map { (name, tensor) -> tensor.fixed(name) })
            ?: throw OrtException(native!!.error())

    companion object {
        /** Set by the app before anything separates. */
        var native: NativeRuntime? = null
        private val environment = OrtEnvironment()
        fun getEnvironment() = environment
    }
}

class OnnxTensor internal constructor(val floatBuffer: FloatBuffer, private val shape: LongArray) : AutoCloseable {
    internal fun <T> pinned(name: String, use: (NativeTensor) -> T): T =
        floatBuffer.pinned { use(NativeTensor(name, it.toLong(), floatBuffer.capacity().toLong(), shape.asList())) }

    /** As [pinned], for floats outside the heap, whose address never moves: the weights. */
    internal fun fixed(name: String): NativeTensor {
        require(floatBuffer.isDirect) { "$name must be in a direct buffer" }
        return pinned(name) { it }
    }

    override fun close() {}

    companion object {
        fun createTensor(@Suppress("UNUSED_PARAMETER") environment: OrtEnvironment, floats: FloatBuffer, shape: LongArray) = OnnxTensor(floats, shape)
    }
}

class OrtSession internal constructor(private val native: NativeSession, private val options: SessionOptions) : AutoCloseable {
    class SessionOptions {
        internal var arena = true
        internal var patterns = true
        internal val config = mutableMapOf<String, String>()
        internal var weights = emptyMap<String, OnnxTensor>()
        fun setCPUArenaAllocator(on: Boolean) { arena = on }
        fun setMemoryPatternOptimization(on: Boolean) { patterns = on }
        fun addConfigEntry(key: String, value: String) { config[key] = value }
        fun addExternalInitializers(tensors: Map<String, OnnxTensor>) { weights = tensors }
    }

    class Result internal constructor(private val native: NativeResult) : AutoCloseable {
        fun get(index: Int): Any {
            val count = native.count(index).toInt()
            return OnnxTensor(FloatBuffer(null, null, java.nio.Memory(native.address(index).toCPointer()!!) {}, 0, count), longArrayOf(count.toLong()))
        }
        override fun close() = native.close()
    }

    fun run(inputs: Map<String, OnnxTensor>): Result = pinned(inputs.toList(), emptyList()) { tensors ->
        Result(native.run(tensors) ?: throw OrtException(OrtEnvironment.native!!.error()))
    }

    private fun <T> pinned(inputs: List<Pair<String, OnnxTensor>>, ready: List<NativeTensor>, use: (List<NativeTensor>) -> T): T =
        if (inputs.isEmpty()) use(ready) else inputs[0].second.pinned(inputs[0].first) { pinned(inputs.drop(1), ready + it, use) }

    override fun close() {
        native.close()
        options.weights = emptyMap() // kept until here: the network reads them in place
    }
}
