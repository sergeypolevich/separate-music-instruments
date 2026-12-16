package kotlin.concurrent

fun thread(start: Boolean = true, isDaemon: Boolean = false, name: String? = null, block: () -> Unit): Thread =
    Thread(block, name).also { it.isDaemon = isDaemon; if (start) it.start() }
