package java.util.zip

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

class ZipEntry(val name: String) {
    var size = 0L
    var crc = 0L
    var method = STORED
    internal var header = 0L // where its local header starts
    companion object { const val STORED = 0 }
}

/** Entries kept uncompressed, as torch writes its tensors (a compressed one is refused); ZIP64 sizes included. */
class ZipFile(file: File) : AutoCloseable {
    private val input = RandomAccessFile(file, "r")
    private val entries = HashMap<String, ZipEntry>()

    private fun bytes(at: Long, count: Int): java.nio.ByteBuffer {
        input.seek(at)
        return java.nio.ByteBuffer.wrap(ByteArray(count).also(input::readFully))
    }

    init {
        try { index() } catch (e: Throwable) { input.close(); throw e }
    }

    private fun index() {
        val length = input.length()
        // the end record: 22 bytes and a comment of up to 64 KB after them
        val tail = bytes(maxOf(0L, length - 65557), minOf(length, 65557L).toInt())
        val end = (tail.capacity() - 22 downTo 0).firstOrNull { tail.getInt(it) == 0x06054b50 } ?: throw IOException("not a zip file")
        var count = (tail.getShort(end + 10).toInt() and 0xffff).toLong()
        var at = tail.getInt(end + 16).toLong() and 0xffffffffL
        if (end >= 20 && tail.getInt(end - 20) == 0x07064b50) { // the ZIP64 locator before it
            val record = bytes(tail.getLong(end - 20 + 8), 56)
            count = record.getLong(32)
            at = record.getLong(48)
        }
        repeat(count.toInt()) {
            val head = bytes(at, 46)
            if (head.getInt(0) != 0x02014b50) throw IOException("damaged zip file")
            val nameSize = head.getShort(28).toInt() and 0xffff
            val extraSize = head.getShort(30).toInt() and 0xffff
            val rest = bytes(at + 46, nameSize + extraSize)
            val entry = ZipEntry(String(rest.array(), 0, nameSize))
            entry.method = head.getShort(10).toInt()
            entry.size = head.getInt(24).toLong() and 0xffffffffL
            entry.header = head.getInt(42).toLong() and 0xffffffffL
            var extra = nameSize
            while (extra + 4 <= nameSize + extraSize) { // the ZIP64 field holds, in this order, only the values cut off above
                if (rest.getShort(extra).toInt() == 1) {
                    var value = extra + 4
                    if (entry.size == 0xffffffffL) { entry.size = rest.getLong(value); value += 8 }
                    if (head.getInt(20) == -1) value += 8
                    if (entry.header == 0xffffffffL) entry.header = rest.getLong(value)
                }
                extra += 4 + (rest.getShort(extra + 2).toInt() and 0xffff)
            }
            entries[entry.name] = entry
            at += 46 + nameSize + extraSize + (head.getShort(32).toInt() and 0xffff)
        }
    }

    fun getEntry(name: String): ZipEntry? = entries[name]

    fun getInputStream(entry: ZipEntry?): InputStream {
        if (entry == null) throw IOException("no such entry")
        if (entry.method != ZipEntry.STORED) throw IOException("${entry.name} is compressed")
        val head = bytes(entry.header, 30)
        val start = entry.header + 30 + (head.getShort(26).toInt() and 0xffff) + (head.getShort(28).toInt() and 0xffff)
        return object : InputStream() {
            private var at = 0L
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at >= entry.size) return -1
                input.seek(start + at)
                val count = input.read(b, off, minOf(len.toLong(), entry.size - at).toInt())
                if (count < 0) throw EOFException(entry.name)
                at += count
                return count
            }
            override fun skip(n: Long): Long = minOf(n, entry.size - at).also { at += it }
        }
    }

    override fun close() = input.close()
}
