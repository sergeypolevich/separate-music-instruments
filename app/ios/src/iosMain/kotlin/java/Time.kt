package java.time

import kotlin.time.Clock

class Instant private constructor(internal val value: kotlin.time.Instant) {
    override fun toString() = value.toString()
    companion object {
        fun now() = Instant(Clock.System.now())
        fun parse(text: String) = Instant(kotlin.time.Instant.parse(text))
    }
}

class Duration private constructor(private val value: kotlin.time.Duration) {
    fun toMillis() = value.inWholeMilliseconds
    companion object { fun between(from: Instant, to: Instant) = Duration(to.value - from.value) }
}
