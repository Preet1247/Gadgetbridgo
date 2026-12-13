package dev.wearbridge.core.protocol.engine

import kotlin.math.min
import kotlin.random.Random

/**
 * Exponential backoff with jitter for automatic reconnection. Attempts are counted from 1.
 * Jitter spreads reconnects so a flaky link does not produce a tight retry loop that drains battery.
 */
data class ReconnectPolicy(
    val initialDelayMs: Long = 2_000,
    val maxDelayMs: Long = 5 * 60_000,
    val factor: Double = 2.0,
    val jitterFraction: Double = 0.2,
    /** Give up after this many consecutive failures (null = never; the user can always retry). */
    val maxAttempts: Int? = null,
) {
    init {
        require(initialDelayMs > 0 && maxDelayMs >= initialDelayMs && factor >= 1.0 && jitterFraction in 0.0..1.0)
    }

    fun shouldRetry(attempt: Int): Boolean = maxAttempts == null || attempt <= maxAttempts

    fun delayFor(attempt: Int, random: Random = Random.Default): Long {
        require(attempt >= 1)
        var base = initialDelayMs.toDouble()
        repeat(attempt - 1) { base = min(base * factor, maxDelayMs.toDouble()) }
        val jitter = base * jitterFraction * (random.nextDouble() * 2 - 1)
        return (base + jitter).toLong().coerceIn(initialDelayMs / 2, maxDelayMs)
    }
}
