// The Java names only the shared tests use.
package kotlin

import java.io.File
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.posix.timeval
import platform.posix.utimes

fun Math.scalb(value: Float, power: Int): Float = value * platform.posix.pow(2.0, power.toDouble()).toFloat()
fun Math.getExponent(value: Float): Int = ((value.toRawBits() ushr 23) and 0xff) - 127

/** -Dname=… of the Android build: here the environment variable NAME. */
fun System.getProperty(name: String): String = getenv(name) ?: error("$name is not set")

class JavaTestClass
val <T : Any> kotlin.reflect.KClass<T>.java: JavaTestClass get() = JavaTestClass()
fun JavaTestClass.getResource(name: String): File? = File(System.getProperty("testResources"), name.trimStart('/'))

fun File.list(): Array<String>? = listFiles()?.map { it.name }?.toTypedArray()
fun File.setLastModified(millis: Long): Boolean = memScoped {
    val times = allocArray<timeval>(2)
    for (i in 0..1) { times[i].tv_sec = millis / 1000; times[i].tv_usec = (millis % 1000 * 1000).toInt() }
    utimes(path, times) == 0
}
fun File.deleteOnExit() {} // the simulator's temporary folder goes with it
