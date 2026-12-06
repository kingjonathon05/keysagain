/*
 * Copyright (C) K.Shoji (USB-MIDI-Driver, https://github.com/kshoji/USB-MIDI-Driver)
 * Copyright (C) 2026 Keys Again contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Ported to Kotlin from jp.kshoji.driver.midi.util.UsbMidiDeviceUtils (findMidiEndpoint) and
 * jp.kshoji.driver.usb.util.DeviceFilter (vendor matching from res/xml/device_filter.xml).
 */
package app.keysagain.midi.android

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import app.keysagain.midi.connection.UsbFallbackPolicy

/** Finds USB-MIDI endpoints, including the vendor-specific interfaces some Yamaha keyboards use. */
object UsbMidiInterfaces {
    data class Endpoints(
        val inInterface: UsbInterface,
        val inEndpoint: UsbEndpoint,
        val outInterface: UsbInterface?,
        val outEndpoint: UsbEndpoint?,
    )

    private fun isMidiClass(i: UsbInterface) = i.interfaceClass == UsbConstants.USB_CLASS_AUDIO && i.interfaceSubclass == 3

    /** Matches kshoji's findMidiEndpoint: standard USB-MIDI interfaces, else bulk/interrupt endpoints on known vendors. */
    fun findEndpoint(device: UsbDevice, intf: UsbInterface, direction: Int): UsbEndpoint? {
        if (isMidiClass(intf)) {
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e) ?: continue
                if (ep.direction == direction) return ep
            }
            return null
        }
        if (device.vendorId !in UsbFallbackPolicy.VENDOR_IDS) return null
        // Vendor-specific (non class-compliant) MIDI interface: any bulk or interrupt endpoint in that direction.
        if (intf.interfaceClass != UsbConstants.USB_CLASS_VENDOR_SPEC && intf.interfaceClass != UsbConstants.USB_CLASS_AUDIO) return null
        for (e in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(e) ?: continue
            if ((ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK || ep.type == UsbConstants.USB_ENDPOINT_XFER_INT) && ep.direction == direction) return ep
        }
        return null
    }

    fun find(device: UsbDevice): Endpoints? {
        var inPair: Pair<UsbInterface, UsbEndpoint>? = null
        var outPair: Pair<UsbInterface, UsbEndpoint>? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (inPair == null) findEndpoint(device, intf, UsbConstants.USB_DIR_IN)?.let { inPair = intf to it }
            if (outPair == null) findEndpoint(device, intf, UsbConstants.USB_DIR_OUT)?.let { outPair = intf to it }
        }
        val input = inPair ?: return null
        return Endpoints(input.first, input.second, outPair?.first, outPair?.second)
    }

    fun summary(device: UsbDevice): UsbFallbackPolicy.UsbDeviceSummary {
        val interfaces = (0 until device.interfaceCount).map { device.getInterface(it).let { i -> i.interfaceClass to i.interfaceSubclass } }
        var bulkIn = false
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.direction == UsbConstants.USB_DIR_IN && (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK || ep.type == UsbConstants.USB_ENDPOINT_XFER_INT)) bulkIn = true
            }
        }
        return UsbFallbackPolicy.UsbDeviceSummary(device.deviceName, device.vendorId, device.productId, interfaces, bulkIn)
    }

    fun displayName(device: UsbDevice): String {
        val product = runCatching { device.productName }.getOrNull()
        val maker = runCatching { device.manufacturerName }.getOrNull()
        return when {
            !product.isNullOrBlank() && !maker.isNullOrBlank() && !product.startsWith(maker) -> "$maker $product"
            !product.isNullOrBlank() -> product
            device.vendorId == UsbFallbackPolicy.YAMAHA_VENDOR_ID -> "Yamaha USB keyboard"
            else -> "USB MIDI device %04x:%04x".format(device.vendorId, device.productId)
        }
    }

    fun candidateId(device: UsbDevice) = "usbhost:%04x:%04x:%s".format(device.vendorId, device.productId, displayName(device))
}
