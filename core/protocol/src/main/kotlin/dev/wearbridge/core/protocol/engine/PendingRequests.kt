package dev.wearbridge.core.protocol.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Correlates responses with requests by key (e.g. command type + subtype, or a sequence number).
 * The waiter is registered *before* the request is sent, so a fast response cannot be missed.
 */
class PendingRequests<K : Any, V> {
    private val pending = ConcurrentHashMap<K, CompletableDeferred<V>>()

    suspend fun await(key: K, timeoutMs: Long, send: suspend () -> Unit): V {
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
