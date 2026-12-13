package dev.wearbridge.testing.simulator

import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.LinkFactory
import dev.wearbridge.core.protocol.transport.StreamLink

/** [LinkFactory] that connects to simulated devices registered by address. */
class SimulatedLinkFactory(private val streams: Map<String, StreamLink> = emptyMap()) : LinkFactory {
    override fun gatt(address: String): GattLink = throw UnsupportedOperationException("No simulated GATT device at $address")
    override fun stream(address: String): StreamLink =
        streams[address] ?: throw IllegalArgumentException("No simulated device at $address")
}
