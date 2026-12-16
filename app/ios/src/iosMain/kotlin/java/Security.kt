package java.security

import java.io.InputStream
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update

/** SHA-256, the one digest the app uses; good for one [digest]. */
class MessageDigest private constructor() {
    private val context = nativeHeap.alloc<CC_SHA256_CTX>().also { CC_SHA256_Init(it.ptr) }
    @Suppress("unused") private val cleaner = kotlin.native.ref.createCleaner(context) { nativeHeap.free(it) }

    fun update(bytes: ByteArray, from: Int = 0, count: Int = bytes.size) {
        if (count > 0) bytes.usePinned { CC_SHA256_Update(context.ptr, it.addressOf(from), count.toUInt()) }
    }

    fun digest(): ByteArray = ByteArray(32).also { out -> out.usePinned { CC_SHA256_Final(it.addressOf(0).reinterpret(), context.ptr) } }
    fun digest(bytes: ByteArray): ByteArray { update(bytes); return digest() }

    companion object {
        fun getInstance(name: String): MessageDigest { require(name == "SHA-256"); return MessageDigest() }
    }
}

class DigestInputStream(private val input: InputStream, private val digest: MessageDigest) : InputStream() {
    override fun read(): Int = input.read().also { if (it >= 0) digest.update(byteArrayOf(it.toByte())) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) digest.update(b, off, it) }
    override fun close() = input.close()
}
