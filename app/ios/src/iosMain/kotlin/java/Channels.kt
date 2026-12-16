package java.nio.channels

import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.Memory
import kotlinx.cinterop.reinterpret
import platform.posix.MAP_FAILED
import platform.posix.MAP_PRIVATE
import platform.posix.PROT_READ
import platform.posix.fileno
import platform.posix.mmap
import platform.posix.munmap

class FileChannel internal constructor(private val file: RandomAccessFile) {
    enum class MapMode { READ_ONLY }

    fun map(@Suppress("UNUSED_PARAMETER") mode: MapMode, from: Long, size: Long): ByteBuffer {
        require(from == 0L) // all the shared code asks for; another start would have to lie on a page
        val address = mmap(null, size.toULong(), PROT_READ, MAP_PRIVATE, fileno(file.handle), 0)
        if (address == null || address == MAP_FAILED) throw IOException("the file could not be mapped")
        return ByteBuffer(null, Memory(address.reinterpret()) { munmap(it, size.toULong()) }, 0, size.toInt())
    }

    fun write(buffer: ByteBuffer): Int = buffer.remaining().also { file.write(ByteArray(it).also(buffer::get)) }
}
