package dev.wearbridge.core.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.core.protocol.transport.LinkState
import dev.wearbridge.core.protocol.transport.StreamLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Bluetooth Classic RFCOMM link (SPP). One instance per connection attempt.
 *
 * - Uses a *secure* (authenticated, encrypted) socket, like Gadgetbridge, so the OS bond protects the link.
 * - Cancels discovery first: an ongoing inquiry makes RFCOMM connects slow and unreliable.
 * - The blocking connect runs on its own thread and is aborted by closing the socket on timeout/cancel.
 * - A reader thread pushes received chunks into an unbounded channel (single collector, see [StreamLink]).
 */
@SuppressLint("MissingPermission") // Checked in connect(); every entry point requires BLUETOOTH_CONNECT.
class AndroidRfcommLink(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    override val address: String,
    private val connectTimeoutMs: Long = 20_000,
) : StreamLink {
    private val _state = MutableStateFlow(LinkState.DISCONNECTED)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    private var inbox = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming: Flow<ByteArray> get() = inbox.receiveAsFlow()

    private val writeLock = Mutex()
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var closing = false

    override suspend fun connect(serviceUuid: UUID) {
        if (!BluetoothPermissions.canConnect(context)) {
            throw DeviceException(ConnectionError.PermissionMissing(BluetoothPermissions.connectPermission ?: "BLUETOOTH"))
        }
        if (!adapter.isEnabled) throw DeviceException(ConnectionError.BluetoothOff())
        check(_state.value == LinkState.DISCONNECTED) { "Link already in use" }
        closing = false
        _state.value = LinkState.CONNECTING
        inbox = Channel(Channel.UNLIMITED)
        try {
            // cancelDiscovery needs BLUETOOTH_SCAN on Android 12+; skip silently if not granted.
            if (BluetoothPermissions.canScan(context)) runCatching { adapter.cancelDiscovery() }
            val device = adapter.getRemoteDevice(address)
            val s = withContext(Dispatchers.IO) { device.createRfcommSocketToServiceRecord(serviceUuid) }
            socket = s
            try {
                withTimeout(connectTimeoutMs) { blockingConnect(s) }
            } catch (e: TimeoutCancellationException) {
                throw OperationTimeoutException("RFCOMM connect", connectTimeoutMs)
            }
            output = s.outputStream
            startReader(s.inputStream)
            _state.value = LinkState.CONNECTED
        } catch (e: IOException) {
            cleanup()
            throw DeviceException(ConnectionError.DeviceNotFound("RFCOMM connect failed: ${e.message}"), e)
        } catch (e: Throwable) {
            cleanup()
            throw e
        }
    }

    private suspend fun blockingConnect(s: BluetoothSocket) = suspendCancellableCoroutine { cont ->
        thread(name = "wb-rfcomm-connect", isDaemon = true) {
            try {
                s.connect()
                cont.resume(Unit)
            } catch (e: IOException) {
                cont.resumeWithException(e)
            }
        }
        // Closing the socket is the only way to abort a blocking connect().
        cont.invokeOnCancellation { runCatching { s.close() } }
    }

    private fun startReader(input: InputStream) {
        val target = inbox
        thread(name = "wb-rfcomm-reader", isDaemon = true) {
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n > 0) target.trySend(buffer.copyOf(n))
                }
            } catch (_: IOException) {
                // Socket closed or link lost.
            } finally {
                target.close()
                if (!closing) {
                    cleanup()
                }
            }
        }
    }

    override suspend fun write(data: ByteArray) = writeLock.withLock {
        val out = output ?: throw IOException("RFCOMM link not connected")
        withContext(Dispatchers.IO) {
            try {
                out.write(data)
                out.flush()
            } catch (e: IOException) {
                cleanup()
                throw e
            }
        }
    }

    override suspend fun close() {
        closing = true
        _state.value = LinkState.DISCONNECTING
        // NonCancellable: close() is called from cancelled coroutines (aborted connects, teardown).
        // Without it withContext would throw at once and leak the socket and its reader thread.
        withContext(NonCancellable + Dispatchers.IO) { cleanup() }
    }

    private fun cleanup() {
        runCatching { output?.close() }
        runCatching { socket?.close() }
        output = null
        socket = null
        inbox.close()
        _state.value = LinkState.DISCONNECTED
    }
}
