package dev.wearbridge.core.protocol.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Correlates responses with requests by key (e.g. command type + subtype, or a sequence number).
 * The waiter is registered *before* the request is sent, so a fast response cannot be missed.
 *
 * Requests with the same key are serialised: responses carry no request id, so two in-flight
 * requests with one key could not be told apart. A second request waits until the first one has
 * completed, failed or timed out; its own timeout starts when it is sent.
 */
class PendingRequests<K : Any, V> {
    private val pending = ConcurrentHashMap<K, CompletableDeferred<V>>()
    private val keyLocks = ConcurrentHashMap<K, Mutex>()

    suspend fun await(key: K, timeoutMs: Long, send: suspend () -> Unit): V =
        keyLocks.computeIfAbsent(key) { Mutex() }.withLock { awaitExclusive(key, timeoutMs, send) }

    private suspend fun awaitExclusive(key: K, timeoutMs: Long, send: suspend () -> Unit): V {
        val deferred = CompletableDeferred<V>()
        check(pending.putIfAbsent(key, deferred) == null) { "A request for $key is already pending" }
        try {
            send()
            return withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            throw OperationTimeoutException("response $key", timeoutMs)
        } finally {
            pending.remove(key, deferred)
        }
    }

    /** Completes the waiter for [key]. Returns false if nobody was waiting (unsolicited message). */
    fun complete(key: K, value: V): Boolean = pending.remove(key)?.complete(value) ?: false

    fun isPending(key: K): Boolean = pending.containsKey(key)

    /** Fails every waiter, e.g. on disconnect. */
    fun failAll(cause: Throwable) {
        val all = pending.values.toList()
        pending.clear()
        all.forEach { it.completeExceptionally(cause) }
    }
}
