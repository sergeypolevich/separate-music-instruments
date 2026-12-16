package java.util.concurrent.atomic

class AtomicInteger {
    private var value = 0
    fun incrementAndGet() = synchronized(this) { ++value }
    fun getAndIncrement() = synchronized(this) { value++ }
    fun get() = synchronized(this) { value }
}
