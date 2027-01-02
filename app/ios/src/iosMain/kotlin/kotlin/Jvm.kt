// What Kotlin/JVM code sees without an import (java.lang, kotlin.jvm, kotlin.io): the same names for iOS, so the
// Android app's files compile here unchanged. Only what they use.
package kotlin

import kotlinx.cinterop.toKString
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSThread
import platform.Foundation.timeIntervalSince1970
import kotlin.native.identityHashCode

typealias Volatile = kotlin.concurrent.Volatile

object System {
    private val start = kotlin.time.TimeSource.Monotonic.markNow()
    fun nanoTime(): Long = start.elapsedNow().inWholeNanoseconds
    fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()
    fun getenv(name: String): String? = platform.posix.getenv(name)?.toKString()
    /** os.name; else -Dname=… of the Android test build, here the environment variable NAME (the shared tests). */
    fun getProperty(name: String): String = if (name == "os.name") "iOS" else getenv(name) ?: error("$name is not set")
    fun arraycopy(from: FloatArray, at: Int, to: FloatArray, toAt: Int, count: Int) { from.copyInto(to, toAt, at, at + count) }
}

object Math {
    fun round(value: Double): Long = kotlin.math.floor(value + 0.5).toLong()
    fun round(value: Float): Int = kotlin.math.floor(value + 0.5f).toInt()
    fun rint(value: Double): Double = kotlin.math.round(value) // halves to even, as Java's
    fun pow(base: Double, power: Double): Double = platform.posix.pow(base, power)
    fun floorMod(a: Int, b: Int): Int = a.mod(b)
}

object Integer {
    fun numberOfTrailingZeros(value: Int) = value.countTrailingZeroBits()
    fun reverse(value: Int): Int {
        var left = value
        var result = 0
        repeat(32) { result = (result shl 1) or (left and 1); left = left ushr 1 }
        return result
    }
}

class Thread(private val work: () -> Unit, private val name: String? = null) {
    var isDaemon = true
    private val done = NSCondition()
    private var finished = false

    fun start() {
        val thread = NSThread { work(); done.lock(); finished = true; done.broadcast(); done.unlock() }
        if (name != null) thread.name = name
        thread.stackSize = 4UL * 1024UL * 1024UL
        thread.start()
    }

    fun join() {
        done.lock()
        while (!finished) done.wait()
        done.unlock()
    }

    companion object {
        fun sleep(millis: Long) = NSThread.sleepForTimeInterval(millis / 1000.0)
    }
}

/** Java's monitor of an object: a lock for each object ever locked (the app's few stores and files, made once). */
internal object Monitors {
    private val guard = NSRecursiveLock()
    private val locks = HashMap<Int, NSRecursiveLock>()
    fun of(owner: Any): NSRecursiveLock {
        guard.lock()
        return locks.getOrPut(owner.identityHashCode()) { NSRecursiveLock() }.also { guard.unlock() }
    }
}

@PublishedApi internal fun enter(owner: Any) = Monitors.of(owner).lock()
@PublishedApi internal fun leave(owner: Any) = Monitors.of(owner).unlock()

inline fun <T> synchronized(owner: Any, work: () -> T): T {
    enter(owner)
    try {
        return work()
    } finally {
        leave(owner)
    }
}

class JavaClass(val name: String)
val Any.javaClass: JavaClass get() = JavaClass(this::class.qualifiedName ?: "${this::class}")

fun String(bytes: ByteArray): String = bytes.decodeToString()
fun String(bytes: ByteArray, @Suppress("UNUSED_PARAMETER") charset: kotlin.text.Charsets.Charset): String = bytes.decodeToString()
fun String(bytes: ByteArray, from: Int, count: Int): String = bytes.decodeToString(from, from + count)
