package java.util

import platform.Foundation.NSUUID

@kotlin.native.HiddenFromObjC // Swift has its own UUID
class UUID private constructor(private val text: String) {
    override fun toString() = text
    companion object { fun randomUUID() = UUID(NSUUID().UUIDString.lowercase()) }
}

interface Queue<T> {
    val size: Int
    fun add(item: T): Boolean
    fun peek(): T?
    fun poll(): T?
}

class ArrayDeque<T>(items: Collection<T> = emptyList()) : Queue<T> {
    private val items = kotlin.collections.ArrayDeque(items)
    override val size get() = items.size
    override fun add(item: T) = items.add(item)
    override fun peek() = items.firstOrNull()
    override fun poll() = items.removeFirstOrNull()
}
