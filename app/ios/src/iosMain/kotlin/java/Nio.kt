// java.nio's buffers as the shared code uses them: little-endian (every Apple processor's order) over an array, or
// over memory outside Kotlin's heap (allocateDirect, a mapped file), which ONNX Runtime reads in place.
package java.nio

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import kotlin.native.ref.createCleaner

enum class ByteOrder {
    LITTLE_ENDIAN;
    companion object { fun nativeOrder() = LITTLE_ENDIAN }
}

/** Memory outside the heap, kept while a buffer over it lives. */
internal class Memory(val address: CPointer<ByteVar>, release: (CPointer<ByteVar>) -> Unit) {
    @Suppress("unused") private val cleaner = createCleaner(address to release) { (at, free) -> free(at) }
}

abstract class Buffer<B : Buffer<B>>(protected val capacity: Int) {
    protected var at = 0
    protected var end = capacity
    @Suppress("UNCHECKED_CAST") private val self get() = this as B
    fun capacity() = capacity
    fun remaining() = end - at
    fun position() = at
    fun position(to: Int): B { require(to in 0..end); at = to; return self }
    fun limit(to: Int): B { require(to in 0..capacity); end = to; if (at > to) at = to; return self }
    fun rewind(): B { at = 0; return self }
    fun clear(): B { at = 0; end = capacity; return self }
    protected fun take(size: Int): Int {
        if (size > end - at) throw IndexOutOfBoundsException("$size at $at of $end")
        return at.also { at += size }
    }
    protected fun check(index: Int, size: Int = 1): Int {
        if (index < 0 || index + size > end) throw IndexOutOfBoundsException("$index of $end")
        return index
    }
}

class ByteBuffer internal constructor(private val bytes: ByteArray?, private val memory: Memory?, private val base: Int, capacity: Int) :
    Buffer<ByteBuffer>(capacity) {

    fun order(@Suppress("UNUSED_PARAMETER") order: ByteOrder) = this // little-endian is the only one there is
    fun array(): ByteArray = bytes!!
    fun slice() = ByteBuffer(bytes, memory, base + at, remaining())
    fun asFloatBuffer() = FloatBuffer(null, bytes, memory, base + at, remaining() / 4)
    fun asShortBuffer() = ShortBuffer(bytes!!, base + at, remaining() / 2)

    private fun address(index: Int) = (memory!!.address + (base + index).toLong())!!

    fun get(index: Int): Byte = check(index).let { if (bytes != null) bytes[base + it] else address(it)[0] }
    fun getShort(index: Int): Short = check(index, 2).let { if (bytes != null) bytes.getShortAt(base + it) else address(it).reinterpret<ShortVar>().pointed.value }
    fun getInt(index: Int): Int = check(index, 4).let { if (bytes != null) bytes.getIntAt(base + it) else address(it).reinterpret<IntVar>().pointed.value }
    fun getLong(index: Int): Long = check(index, 8).let { if (bytes != null) bytes.getLongAt(base + it) else address(it).reinterpret<LongVar>().pointed.value }
    fun getFloat(index: Int): Float = Float.fromBits(getInt(index))
    val short: Short get() = getShort(take(2))
    val int: Int get() = getInt(take(4))
    val float: Float get() = getFloat(take(4))

    fun get(into: ByteArray): ByteBuffer {
        val from = take(into.size)
        if (bytes != null) bytes.copyInto(into, 0, base + from, base + from + into.size)
        else if (into.isNotEmpty()) into.usePinned { memcpy(it.addressOf(0), address(from), into.size.toULong()) }
        return this
    }

    fun put(from: ByteArray): ByteBuffer = apply { from.copyInto(bytes!!, base + take(from.size)) }
    fun putShort(value: Short): ByteBuffer = apply { bytes!!.setShortAt(base + take(2), value) }
    fun putInt(value: Int): ByteBuffer = apply { bytes!!.setIntAt(base + take(4), value) }
    fun putLong(value: Long): ByteBuffer = apply { bytes!!.setLongAt(base + take(8), value) }
    fun putFloat(value: Float): ByteBuffer = putInt(value.toRawBits())
    fun putInt(index: Int, value: Int): ByteBuffer = apply { bytes!!.setIntAt(base + check(index, 4), value) }
    fun putShort(index: Int, value: Short): ByteBuffer = apply { bytes!!.setShortAt(base + check(index, 2), value) }

    companion object {
        fun wrap(bytes: ByteArray) = ByteBuffer(bytes, null, 0, bytes.size)
        fun wrap(bytes: ByteArray, offset: Int, length: Int) = ByteBuffer(bytes, null, 0, bytes.size).position(offset).limit(offset + length)
        fun allocate(size: Int) = wrap(ByteArray(size))
        fun allocateDirect(size: Int): ByteBuffer {
            val address = malloc(maxOf(size, 1).toULong()) ?: throw OutOfMemoryError("$size bytes")
            platform.posix.memset(address, 0, size.toULong())
            return ByteBuffer(null, Memory(address.reinterpret()) { free(it) }, 0, size)
        }
    }
}

class ShortBuffer internal constructor(private val bytes: ByteArray, private val base: Int, capacity: Int) : Buffer<ShortBuffer>(capacity) {
    fun put(from: ShortArray): ShortBuffer = apply {
        val to = base + take(from.size) * 2
        if (from.isNotEmpty()) from.usePinned { source -> bytes.usePinned { memcpy(it.addressOf(to), source.addressOf(0), from.size * 2UL) } }
    }
}

private operator fun Int.times(size: ULong) = toULong() * size

/** Floats in an array of their own ([floats]), or in a byte buffer's array or memory from byte [base]. */
class FloatBuffer internal constructor(private val floats: FloatArray?, private val bytes: ByteArray?, private val memory: Memory?, private val base: Int, capacity: Int) :
    Buffer<FloatBuffer>(capacity) {

    val isDirect get() = memory != null
    private val address get() = (memory!!.address + base.toLong())!!.reinterpret<FloatVar>()

    /** The floats' address while [use] runs: for the native code that reads them (all of them, from the start). */
    internal fun <T> pinned(use: (CPointer<FloatVar>) -> T): T = when {
        floats != null -> floats.usePinned { use(it.addressOf(0)) }
        bytes != null -> bytes.usePinned { use(it.addressOf(base).reinterpret()) }
        else -> use(address)
    }

    fun duplicate() = FloatBuffer(floats, bytes, memory, base, capacity).limit(end).position(at)
    fun get(index: Int): Float = check(index).let { if (floats != null) floats[it] else if (bytes != null) bytes.getFloatAt(base + it * 4) else address[it] }

    fun get(into: FloatArray): FloatBuffer {
        val from = take(into.size)
        if (into.isNotEmpty()) into.usePinned { target -> pinned { memcpy(target.addressOf(0), it + from, into.size * 4UL) } }
        return this
    }

    fun put(index: Int, value: Float): FloatBuffer = apply {
        check(index).let { if (floats != null) floats[it] = value else if (bytes != null) bytes.setFloatAt(base + it * 4, value) else address[it] = value }
    }

    fun put(from: FloatArray): FloatBuffer {
        val to = take(from.size)
        if (from.isNotEmpty()) from.usePinned { source -> pinned { memcpy(it + to, source.addressOf(0), from.size * 4UL) } }
        return this
    }

    fun put(from: FloatBuffer): FloatBuffer {
        val count = from.remaining()
        val start = from.take(count)
        val to = take(count)
        if (count > 0) from.pinned { source -> pinned { memcpy(it + to, source + start, count * 4UL) } }
        return this
    }

    companion object {
        fun wrap(floats: FloatArray) = FloatBuffer(floats, null, null, 0, floats.size)
    }
}
