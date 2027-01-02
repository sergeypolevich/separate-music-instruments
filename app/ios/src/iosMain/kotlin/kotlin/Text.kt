package kotlin.text

import java.io.ByteArrayInputStream
import java.io.InputStream

/** Text is UTF-8 everywhere here; the ASCII the shared code reads (chunk names in a WAV) is UTF-8 too. */
object Charsets {
    class Charset internal constructor()
    val UTF_8 = Charset()
    val US_ASCII = Charset()
}

fun String.toByteArray(): ByteArray = encodeToByteArray()
fun ByteArray.toString(@Suppress("UNUSED_PARAMETER") charset: Charsets.Charset): String = decodeToString()
fun String.byteInputStream(): InputStream = ByteArrayInputStream(encodeToByteArray())

private val FORMAT = Regex("%(?:\\.(\\d+)f|0(\\d)[xd]|s|d)")

/** %.Nf, %0Nx (a byte without its sign), %0Nd, %s and %d. */
fun String.format(vararg values: Any?): String {
    var next = 0
    return FORMAT.replace(this) { found ->
        val value = values[next++]
        when {
            found.value.endsWith("x") -> (if (value is Byte) value.toInt() and 0xff else (value as Number).toInt()).toString(16).padStart(found.groupValues[2].toInt(), '0')
            found.groupValues[2].isNotEmpty() -> (value as Number).toLong().toString().padStart(found.groupValues[2].toInt(), '0')
            found.value.endsWith("f") -> {
                val digits = found.groupValues[1].toInt()
                var scale = 1L
                repeat(digits) { scale *= 10 }
                val number = (value as Number).toDouble()
                val scaled = kotlin.math.round(kotlin.math.abs(number) * scale).toLong()
                (if (number < 0 && scaled != 0L) "-" else "") + (scaled / scale) + if (digits > 0) "." + (scaled % scale).toString().padStart(digits, '0') else ""
            }
            else -> value.toString()
        }
    }
}
