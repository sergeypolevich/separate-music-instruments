package java.nio.file

import java.io.File
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class Path(private val file: File) { fun toFile() = file }

object Files {
    fun createTempDirectory(prefix: String) = Path(File(NSTemporaryDirectory(), "$prefix-${NSUUID().UUIDString}").also { it.mkdirs() })
}
