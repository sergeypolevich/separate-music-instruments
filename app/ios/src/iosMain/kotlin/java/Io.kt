// The part of java.io the shared code uses, over POSIX files. Members that Kotlin/JVM has as extensions
// (readText, copyTo, use…) are members here.
package java.io

import kotlinx.cinterop.alloc
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSUUID
import platform.posix.FILE
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.closedir
import platform.posix.errno
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseeko
import platform.posix.ftello
import platform.posix.ftruncate
import platform.posix.fwrite
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.stat
import platform.posix.strerror

open class IOException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)
class EOFException(message: String? = null) : IOException(message)
class FileNotFoundException(message: String? = null) : IOException(message)

private fun reason() = strerror(errno)?.toKString() ?: "error $errno"

abstract class InputStream : AutoCloseable {
    abstract fun read(): Int

    open fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var count = 0
        while (count < len) {
            val byte = read()
            if (byte < 0) break
            b[off + count++] = byte.toByte()
        }
        return if (count == 0) -1 else count
    }

    fun read(b: ByteArray): Int = read(b, 0, b.size)

    open fun skip(n: Long): Long {
        val buffer = ByteArray(minOf(n, 1L shl 16).toInt())
        var left = n
        while (left > 0) {
            val count = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count < 0) break
            left -= count
        }
        return n - left
    }

    fun copyTo(out: OutputStream): Long {
        val buffer = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return total
            out.write(buffer, 0, count)
            total += count
        }
    }

    fun readBytes(): ByteArray = ByteArrayOutputStream().also { copyTo(it) }.toByteArray()

    override fun close() {}
}

class ByteArrayInputStream(private val bytes: ByteArray) : InputStream() {
    private var at = 0
    override fun read(): Int = if (at < bytes.size) bytes[at++].toInt() and 0xff else -1
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (at >= bytes.size) return -1
        val count = minOf(len, bytes.size - at)
        bytes.copyInto(b, off, at, at + count)
        at += count
        return count
    }
}

abstract class OutputStream : AutoCloseable {
    abstract fun write(b: ByteArray, off: Int, len: Int)
    fun write(b: ByteArray) = write(b, 0, b.size)
    /** A C file buffers by itself (fopen), so the stream is already what was asked for. */
    fun buffered(@Suppress("UNUSED_PARAMETER") size: Int = 0): OutputStream = this
    override fun close() {}
}

class ByteArrayOutputStream : OutputStream() {
    private var bytes = ByteArray(1024)
    private var size = 0
    override fun write(b: ByteArray, off: Int, len: Int) {
        if (size + len > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + len))
        b.copyInto(bytes, size, off, off + len)
        size += len
    }
    fun toByteArray() = bytes.copyOf(size)
    override fun toString() = toByteArray().decodeToString()
}

class DataInputStream(private val input: InputStream) : InputStream() {
    override fun read() = input.read()
    override fun read(b: ByteArray, off: Int, len: Int) = input.read(b, off, len)
    override fun close() = input.close()
    fun readFully(b: ByteArray) {
        var at = 0
        while (at < b.size) at += input.read(b, at, b.size - at).also { if (it < 0) throw EOFException() }
    }
}

class FileOutputStream(file: File, append: Boolean = false) : OutputStream() {
    private var handle: CPointer<FILE>? = fopen(file.path, if (append) "ab" else "wb") ?: throw FileNotFoundException("${file.path}: ${reason()}")

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > 0 && b.usePinned { fwrite(it.addressOf(off), 1u, len.toULong(), handle) } != len.toULong()) throw IOException(reason())
    }

    override fun close() {
        val open = handle ?: return
        handle = null
        if (fclose(open) != 0) throw IOException(reason()) // the buffered rest did not fit on the disk, say
    }
}

/** Modes "r" and "rw" (made when absent). */
class RandomAccessFile(file: File, mode: String) : AutoCloseable {
    internal val handle: CPointer<FILE> = (if (mode == "r") fopen(file.path, "rb") else fopen(file.path, "r+b") ?: fopen(file.path, "w+b"))
        ?: throw FileNotFoundException("${file.path}: ${reason()}")
    private var open = true

    val filePointer: Long get() = ftello(handle)
    val channel: java.nio.channels.FileChannel get() = java.nio.channels.FileChannel(this)

    fun seek(at: Long) { if (fseeko(handle, at, SEEK_SET) != 0) throw IOException(reason()) }

    fun length(): Long {
        val at = filePointer
        fseeko(handle, 0, SEEK_END)
        return filePointer.also { seek(at) }
    }

    fun setLength(size: Long) {
        fflush(handle)
        if (ftruncate(fileno(handle), size) != 0) throw IOException(reason())
        if (filePointer > size) seek(size)
    }

    fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

    fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        return b.usePinned { fread(it.addressOf(off), 1u, len.toULong(), handle) }.toInt().let { if (it == 0) -1 else it }
    }

    fun readFully(b: ByteArray) {
        if (b.isNotEmpty() && read(b, 0, b.size) != b.size) throw EOFException()
    }

    fun write(b: ByteArray) {
        if (b.isNotEmpty() && b.usePinned { fwrite(it.addressOf(0), 1u, b.size.toULong(), handle) } != b.size.toULong()) throw IOException(reason())
    }

    override fun close() {
        if (!open) return
        open = false
        if (fclose(handle) != 0) throw IOException(reason())
    }
}

private class FileInputStream(file: File) : InputStream() {
    private val input = RandomAccessFile(file, "r")
    override fun read() = input.read()
    override fun read(b: ByteArray, off: Int, len: Int) = input.read(b, off, len)
    override fun skip(n: Long): Long {
        val from = input.filePointer
        input.seek(minOf(input.length(), from + n))
        return input.filePointer - from
    }
    override fun close() = input.close()
}

class File(path: String) {
    constructor(parent: File?, child: String) : this(if (parent == null) child else "${parent.path}/$child")
    constructor(parent: String, child: String) : this("$parent/$child")

    val path: String = if (path.length > 1) path.trimEnd('/') else path
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = name.substringBeforeLast('.')
    val parentFile: File get() = File(path.substringBeforeLast('/', "").ifEmpty { "/" })
    val absoluteFile: File get() = this // the app makes absolute paths only

    private fun <T> info(read: (stat) -> T): T? = memScoped { alloc<stat>().let { if (stat(path, it.ptr) == 0) read(it) else null } }
    private fun type() = info { it.st_mode.toInt() and S_IFMT.toInt() }

    val isFile: Boolean get() = type() == S_IFREG.toInt()
    val isDirectory: Boolean get() = type() == S_IFDIR.toInt()
    fun exists() = type() != null
    fun length(): Long = info { it.st_size } ?: 0L
    fun lastModified(): Long = info { it.st_mtimespec.tv_sec * 1000L + it.st_mtimespec.tv_nsec / 1_000_000 } ?: 0L

    /** What iOS would free for something the user asked for (it counts caches it can drop), as Settings shows it. */
    val usableSpace: Long get() {
        val important = NSURL.fileURLWithPath(path).resourceValuesForKeys(listOf(NSURLVolumeAvailableCapacityForImportantUsageKey), null)
            ?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber
        return important?.longLongValue?.takeIf { it > 0 }
            ?: (NSFileManager.defaultManager.attributesOfFileSystemForPath(path, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
    }

    fun mkdirs(): Boolean {
        if (exists()) return false
        parentFile.mkdirs()
        return mkdir(path, 0x1EDu) == 0 // 755
    }

    fun delete(): Boolean = remove(path) == 0
    fun renameTo(to: File): Boolean = rename(path, to.path) == 0
    fun deleteRecursively(): Boolean {
        listFiles()?.forEach { it.deleteRecursively() }
        return delete() || !exists()
    }

    fun listFiles(): Array<File>? {
        if (!isDirectory) return null // not a link to one either: deleteRecursively must not leave the folder
        val dir = opendir(path) ?: return null
        val found = mutableListOf<File>()
        while (true) {
            val name = readdir(dir)?.pointed?.d_name?.toKString() ?: break
            if (name != "." && name != "..") found += File(this, name)
        }
        closedir(dir)
        return found.toTypedArray()
    }

    fun listFiles(filter: (File) -> Boolean): Array<File>? = listFiles()?.filter(filter)?.toTypedArray()

    fun walkTopDown(): Sequence<File> = sequence {
        if (!exists()) return@sequence
        yield(this@File)
        listFiles()?.forEach { yieldAll(it.walkTopDown()) }
    }

    fun resolve(child: String) = File(this, child)
    fun startsWith(other: File) = path == other.path || path.startsWith(other.path + "/")

    fun inputStream(): InputStream = FileInputStream(this)
    fun outputStream(): OutputStream = FileOutputStream(this)
    fun readBytes(): ByteArray = RandomAccessFile(this, "r").use { file -> ByteArray(length().toInt()).also(file::readFully) }
    fun writeBytes(bytes: ByteArray) = outputStream().use { it.write(bytes) }
    fun readText(): String = readBytes().decodeToString()
    fun writeText(text: String) = writeBytes(text.encodeToByteArray())
    fun appendText(text: String) = FileOutputStream(this, append = true).use { it.write(text.encodeToByteArray()) }
    fun readLines(): List<String> = readText().removeSuffix("\n").lines()

    fun copyTo(target: File, overwrite: Boolean = false): File {
        if (target.exists() && !overwrite) throw IOException("${target.path} is there already")
        inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    override fun equals(other: Any?) = other is File && other.path == path
    override fun hashCode() = path.hashCode()
    override fun toString() = path

    companion object {
        fun createTempFile(prefix: String, suffix: String, directory: File = File(NSTemporaryDirectory())): File =
            File(directory, "$prefix-${NSUUID().UUIDString}$suffix").also { directory.mkdirs(); it.writeBytes(ByteArray(0)) }
    }
}
