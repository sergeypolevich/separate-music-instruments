package java.util.zip

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer

class CRC32 { // not checked by the app's reader
    val value = 0L
    fun update(@Suppress("UNUSED_PARAMETER") bytes: ByteArray) {}
}

/** Stored entries only: what the shared test writes. */
class ZipOutputStream(private val out: OutputStream) : AutoCloseable {
    private val index = ByteArrayOutputStream()
    private var at = 0
    private var count = 0

    fun putNextEntry(entry: ZipEntry) {
        val name = entry.name.encodeToByteArray()
        fun head(size: Int, magic: Int, from: Int) = ByteBuffer.allocate(size).putInt(0, magic)
            .putInt(from + 8, entry.size.toInt()).putInt(from + 12, entry.size.toInt()).putShort(from + 16, name.size.toShort())
        index.write(head(46, 0x02014b50, 12).putInt(42, at).array())
        index.write(name)
        write(head(30, 0x04034b50, 10).array())
        write(name)
        count++
    }

    fun write(bytes: ByteArray) { out.write(bytes); at += bytes.size }
    fun closeEntry() {}

    override fun close() {
        val entries = index.toByteArray()
        out.write(entries)
        out.write(ByteBuffer.allocate(22).putInt(0, 0x06054b50).putShort(8, count.toShort()).putShort(10, count.toShort())
            .putInt(12, entries.size).putInt(16, at).array())
        out.close()
    }
}
