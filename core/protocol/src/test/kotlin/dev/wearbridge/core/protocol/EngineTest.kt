package dev.wearbridge.core.protocol

import dev.wearbridge.core.protocol.engine.OperationQueue
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.engine.PendingRequests
import dev.wearbridge.core.protocol.engine.ReconnectPolicy
import dev.wearbridge.core.protocol.engine.RetryableLinkException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EngineTest {
    @Test
    fun `operations never overlap and run in FIFO order`() = runTest {
        val queue = OperationQueue(clock = { testScheduler.currentTime })
        var running = 0
        var maxRunning = 0
        val order = mutableListOf<Int>()
        val jobs = (1..5).map { i ->
            launch {
                queue.run("op$i", timeoutMs = 1_000) {
                    running++; maxRunning = maxOf(maxRunning, running)
                    delay(10L * (6 - i))
                    order += i
                    running--
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, maxRunning)
        assertEquals(listOf(1, 2, 3, 4, 5), order)
    }

    @Test
    fun `a lost callback times out instead of stalling the queue`() = runTest {
        val queue = OperationQueue(clock = { testScheduler.currentTime })
        val stuck = async { runCatching { queue.run("lost", timeoutMs = 500) { awaitCancellation() } } }
        val next = async { queue.run("next", timeoutMs = 500) { "ok" } }
        assertTrue(stuck.await().exceptionOrNull() is OperationTimeoutException)
        assertEquals("ok", next.await())
    }

    @Test
    fun `retryable failures are retried then surfaced`() = runTest {
        val queue = OperationQueue(clock = { testScheduler.currentTime })
        var calls = 0
        val result = queue.run("flaky", timeoutMs = 100, retries = 2) {
            if (++calls < 3) throw RetryableLinkException("status 133", 133)
            "connected"
        }
        assertEquals("connected", result)
        assertEquals(3, calls)

        calls = 0
        assertFailsWith<RetryableLinkException> {
            queue.run("always", timeoutMs = 100, retries = 1) { calls++; throw RetryableLinkException("nope") }
        }
        assertEquals(2, calls)
    }

    @Test
    fun `pending requests correlate responses registered before sending`() = runTest {
        val pending = PendingRequests<Int, String>()
        val response = pending.await(7, timeoutMs = 1_000) {
            // Respond synchronously during send: must not be lost.
            assertTrue(pending.complete(7, "seven"))
        }
        assertEquals("seven", response)
        assertFalse(pending.complete(7, "late"), "late/unsolicited responses are reported as unmatched")
        assertFailsWith<OperationTimeoutException> { pending.await(8, timeoutMs = 50) {} }
        assertFalse(pending.isPending(8))
    }

    @Test
    fun `requests with the same key are serialised instead of failing`() = runTest {
        val pending = PendingRequests<Int, String>()
        val order = mutableListOf<String>()
        val firstSent = CompletableDeferred<Unit>()
        val first = async { pending.await(3, 10_000) { order += "send1"; firstSent.complete(Unit) } }
        firstSent.await()
        val second = async { pending.await(3, 10_000) { order += "send2" } }
        testScheduler.runCurrent()
        assertEquals(listOf("send1"), order, "the second request waits for the first")
        assertTrue(pending.complete(3, "one"))
        assertEquals("one", first.await())
        testScheduler.runCurrent()
        assertEquals(listOf("send1", "send2"), order)
        assertTrue(pending.complete(3, "two"))
        assertEquals("two", second.await())
    }

    @Test
    fun `failAll releases waiters on disconnect`() = runTest {
        val pending = PendingRequests<Int, String>()
        val sent = CompletableDeferred<Unit>()
        val waiter = async { runCatching { pending.await(1, 10_000) { sent.complete(Unit) } } }
        sent.await()
        pending.failAll(IllegalStateException("disconnected"))
        assertTrue(waiter.await().exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `reconnect backoff grows, caps and stays within jitter bounds`() {
        val policy = ReconnectPolicy(initialDelayMs = 1_000, maxDelayMs = 60_000, factor = 2.0, jitterFraction = 0.2, maxAttempts = 10)
        val rnd = Random(42)
        for (attempt in 1..12) {
            val base = minOf(1_000.0 * (1 shl (attempt - 1)), 60_000.0)
            val d = policy.delayFor(attempt, rnd)
            assertTrue(d >= (base * 0.8).toLong() - 1 && d <= minOf((base * 1.2).toLong() + 1, 60_000), "attempt $attempt -> $d")
        }
        assertTrue(policy.shouldRetry(10))
        assertFalse(policy.shouldRetry(11))
    }
}
