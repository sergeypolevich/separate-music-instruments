package java.util.concurrent

import platform.Foundation.NSCondition

class ConcurrentHashMap<K : Any, V : Any> {
    private val map = HashMap<K, V>()
    operator fun get(key: K): V? = synchronized(this) { map[key] }
    operator fun set(key: K, value: V) { synchronized(this) { map[key] = value } }
    fun remove(key: K): V? = synchronized(this) { map.remove(key) }
    fun isNotEmpty(): Boolean = synchronized(this) { map.isNotEmpty() }
    fun getOrPut(key: K, make: () -> V): V = synchronized(this) { map.getOrPut(key, make) }
}

/** One thread, made with the first task, that works the tasks in turn. */
class Executors private constructor(private val thread: (() -> Unit) -> Thread) {
    private val waiting = kotlin.collections.ArrayDeque<() -> Unit>()
    private val added = NSCondition()
    private var started = false

    fun execute(task: () -> Unit) {
        added.lock()
        waiting.addLast(task)
        if (!started) {
            started = true
            thread { while (true) next().invoke() }.start()
        }
        added.signal()
        added.unlock()
    }

    private fun next(): () -> Unit {
        added.lock()
        while (waiting.isEmpty()) added.wait()
        return waiting.removeFirst().also { added.unlock() }
    }

    companion object { fun newSingleThreadExecutor(thread: (() -> Unit) -> Thread) = Executors(thread) }
}

class CompletableFuture<T> private constructor(work: () -> T) {
    private var result: Result<T>? = null
    private val thread = Thread({ result = runCatching(work) }).also { it.start() }
    fun join(): T { thread.join(); return result!!.getOrThrow() }
    companion object { fun <T> supplyAsync(work: () -> T) = CompletableFuture(work) }
}
