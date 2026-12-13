package dev.wearbridge.core.protocol.engine

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

class OperationTimeoutException(val operation: String, val timeoutMs: Long) :
    Exception("Operation '$operation' timed out after $timeoutMs ms")

/** Thrown by a transport for failures worth retrying (e.g. Android GATT status 133). */
class RetryableLinkException(message: String, val status: Int? = null) : Exception(message)

/**
 * Serialises asynchronous operations: at most one runs at a time, in FIFO order (kotlinx Mutex is
 * fair). Every operation has a timeout. Unlike Gadgetbridge's BtLEQueue, a lost callback can never
 * stall the queue forever: the waiting operation fails with [OperationTimeoutException] and the next
 * one proceeds.
 */
class OperationQueue(
    private val onOperation: (name: String, durationMs: Long, error: Throwable?) -> Unit = { _, _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    suspend fun <T> run(
        name: String,
        timeoutMs: Long,
        retries: Int = 0,
        retryDelayMs: Long = 300,
        block: suspend () -> T,
    ): T = mutex.withLock { runWithRetries(name, timeoutMs, retries, retryDelayMs, block) }

    private suspend fun <T> runWithRetries(
        name: String,
        timeoutMs: Long,
        retries: Int,
        retryDelayMs: Long,
        block: suspend () -> T,
    ): T {
        var attempt = 0
        while (true) {
            val start = clock()
            try {
                val result = withTimeout(timeoutMs) { block() }
                onOperation(name, clock() - start, null)
                return result
            } catch (e: TimeoutCancellationException) {
                val timeout = OperationTimeoutException(name, timeoutMs)
                onOperation(name, clock() - start, timeout)
                if (attempt++ >= retries) throw timeout
            } catch (e: RetryableLinkException) {
                onOperation(name, clock() - start, e)
                if (attempt++ >= retries) throw e
            }
            delay(retryDelayMs * attempt)
        }
    }
}
