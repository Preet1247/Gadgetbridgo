package dev.wearbridge.core.bluetooth

import android.content.Context
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.protocol.transport.GattLink
import dev.wearbridge.core.protocol.transport.LinkFactory
import dev.wearbridge.core.protocol.transport.StreamLink

/** Creates real Bluetooth links. A new link object is created for every connection attempt. */
class AndroidLinkFactory(context: Context, private val availability: BluetoothAvailability) : LinkFactory {
    private val appContext = context.applicationContext

    private fun adapter() = availability.adapter ?: throw DeviceException(ConnectionError.Unsupported("This phone has no Bluetooth adapter"))

    override fun gatt(address: String): GattLink = AndroidGattLink(appContext, adapter(), address)

    override fun stream(address: String): StreamLink = AndroidRfcommLink(appContext, adapter(), address)
}
