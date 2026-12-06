package app.keysagain.midi.connection

/**
 * Decides when the built-in USB host driver should take a device: it looks like a MIDI device (USB-MIDI class
 * interface, or Yamaha's vendor id with its vendor-specific MIDI interface) but Android's MIDI service has not
 * listed it within a grace period after it was attached.
 */
object UsbFallbackPolicy {
    const val YAMAHA_VENDOR_ID = 0x0499
    /** Vendors whose non-class-compliant MIDI interfaces the host driver understands (from kshoji's device_filter.xml). */
    val VENDOR_IDS = setOf(YAMAHA_VENDOR_ID, 0x0582 /* Roland */, 0x07FD /* MOTU */, 0x16D0 /* MCS */, 0x0944 /* Korg */, 0x7104 /* CME */)
    const val GRACE_NANOS = 2_000_000_000L

    /** Plain description of a USB device, so the policy is testable without Android. */
    data class UsbDeviceSummary(
        val deviceName: String,
        val vendorId: Int,
        val productId: Int,
        /** Interfaces as (class, subclass) pairs. */
        val interfaces: List<Pair<Int, Int>>,
        /** Interface indices that have a bulk/interrupt IN endpoint. */
        val hasBulkIn: Boolean,
    )

    fun hasMidiClassInterface(d: UsbDeviceSummary) = d.interfaces.any { it.first == 1 && it.second == 3 }

    fun looksLikeMidi(d: UsbDeviceSummary): Boolean =
        hasMidiClassInterface(d) || (d.vendorId in VENDOR_IDS && d.hasBulkIn)

    fun shouldUseHostDriver(
        d: UsbDeviceSummary,
        listedByMidiManager: Set<String>,
        attachedAtNanos: Long,
        nowNanos: Long,
    ): Boolean {
        if (!looksLikeMidi(d)) return false
        if (d.deviceName in listedByMidiManager) return false
        return nowNanos - attachedAtNanos >= GRACE_NANOS
    }
}
