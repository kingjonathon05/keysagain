package app.keysagain.midi

import app.keysagain.midi.connection.ConnectionPolicy
import app.keysagain.midi.connection.InputCandidate
import app.keysagain.midi.connection.ProfileMatcher
import app.keysagain.midi.connection.UsbFallbackPolicy
import app.keysagain.midi.connection.UsbFallbackPolicy.UsbDeviceSummary
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionPolicyTest {
    private val usb = InputCandidate("midi:DGX", ConnectionType.USB_MIDI, "DGX-305")
    private val host = InputCandidate("usbhost:0499", ConnectionType.USB_HOST_DRIVER, "Yamaha")
    private val ble = InputCandidate("ble:AA", ConnectionType.BLUETOOTH_MIDI, "WIDI")
    private val mic = InputCandidate("mic", ConnectionType.MICROPHONE, "Microphone")
    private val fake = InputCandidate("fake", ConnectionType.FAKE, "Fake")
    private val all = listOf(fake, mic, ble, host, usb)

    @Test fun prefersUsbThenHostDriverThenBleThenMic() {
        assertEquals(usb, ConnectionPolicy.choose(all, null, null, micAllowed = true))
        assertEquals(host, ConnectionPolicy.choose(all - usb, null, null, true))
        assertEquals(ble, ConnectionPolicy.choose(all - usb - host, null, null, true))
        assertEquals(mic, ConnectionPolicy.choose(listOf(fake, mic), null, null, true))
    }

    @Test fun micOnlyWhenAllowedAndFakeNeverAutomatic() {
        assertNull(ConnectionPolicy.choose(listOf(fake, mic), null, null, micAllowed = false))
        assertNull(ConnectionPolicy.choose(listOf(fake), null, null, true))
    }

    @Test fun pinnedChoiceWins() {
        assertEquals(fake, ConnectionPolicy.choose(all, "fake", "midi:DGX", true))
        assertEquals(mic, ConnectionPolicy.choose(all, "mic", null, micAllowed = false))
    }

    @Test fun unavailablePinnedFallsBackToAuto() {
        assertEquals(usb, ConnectionPolicy.choose(all - ble + ble.copy(available = false), "ble:AA", null, true))
    }

    @Test fun failedInputsAreSkipped() {
        assertEquals(host, ConnectionPolicy.choose(all, null, null, true, failedIds = setOf("midi:DGX")))
        assertEquals(usb, ConnectionPolicy.choose(all, "ble:AA", null, true, failedIds = setOf("ble:AA")))
    }

    @Test fun keepsCurrentWhenEquallyGoodButUpgradesWhenBetter() {
        val usb2 = InputCandidate("midi:Other", ConnectionType.USB_MIDI, "Other")
        assertEquals(usb2, ConnectionPolicy.choose(listOf(usb, usb2), null, "midi:Other", true))
        // On Bluetooth, a USB keyboard being plugged in wins.
        assertEquals(usb, ConnectionPolicy.choose(listOf(ble, usb), null, "ble:AA", true))
    }

    @Test fun permissionBlockedCandidatesAreNotChosen() {
        assertNull(ConnectionPolicy.choose(listOf(mic.copy(available = false, needsPermission = true)), null, null, true))
    }
}

class UsbFallbackPolicyTest {
    private val yamahaVendorSpecific = UsbDeviceSummary("/dev/bus/usb/001/002", 0x0499, 0x1054, interfaces = listOf(255 to 3), hasBulkIn = true)
    private val classCompliant = UsbDeviceSummary("/dev/bus/usb/001/003", 0x1234, 0x0001, interfaces = listOf(1 to 1, 1 to 3), hasBulkIn = true)
    private val storage = UsbDeviceSummary("/dev/bus/usb/001/004", 0x0781, 0x5581, interfaces = listOf(8 to 6), hasBulkIn = true)

    @Test fun recognisesMidiDevices() {
        assertTrue(UsbFallbackPolicy.looksLikeMidi(yamahaVendorSpecific))
        assertTrue(UsbFallbackPolicy.looksLikeMidi(classCompliant))
        assertFalse(UsbFallbackPolicy.looksLikeMidi(storage))
    }

    @Test fun waitsForAndroidMidiBeforeTakingOver() {
        val t0 = 1_000_000_000L
        assertFalse(UsbFallbackPolicy.shouldUseHostDriver(yamahaVendorSpecific, emptySet(), t0, t0 + 500_000_000L))
        assertTrue(UsbFallbackPolicy.shouldUseHostDriver(yamahaVendorSpecific, emptySet(), t0, t0 + UsbFallbackPolicy.GRACE_NANOS))
    }

    @Test fun neverTakesDevicesAndroidAlreadyListed() {
        val t0 = 0L
        assertFalse(UsbFallbackPolicy.shouldUseHostDriver(classCompliant, setOf(classCompliant.deviceName), t0, t0 + 10_000_000_000L))
        assertTrue(UsbFallbackPolicy.shouldUseHostDriver(classCompliant, setOf("/dev/other"), t0, t0 + 10_000_000_000L))
        assertFalse(UsbFallbackPolicy.shouldUseHostDriver(storage, emptySet(), t0, t0 + 10_000_000_000L))
    }
}

class ProfileMatcherTest {
    private val dgx = KeyboardProfile(ProfileMatcher.idFor(ConnectionType.USB_MIDI, "Digital Keyboard"), "My DGX", ConnectionType.USB_MIDI, latencyOffsetMs = 8.0)
    private val micProfile = KeyboardProfile("kb-mic", "Upright", ConnectionType.MICROPHONE, latencyOffsetMs = 0.0)

    @Test fun matchesTheConnectedKeyboardById() {
        val conn = ConnectionState.Connected(ConnectionType.USB_MIDI, "Digital Keyboard", true)
        assertEquals(dgx, ProfileMatcher.match(conn, activeId = "kb-mic", list = listOf(micProfile, dgx)))
    }

    @Test fun neverAppliesAProfileForAnotherConnectionType() {
        val conn = ConnectionState.Connected(ConnectionType.BLUETOOTH_MIDI, "WIDI", true)
        assertNull(ProfileMatcher.match(conn, activeId = dgx.id, list = listOf(dgx)))
    }

    @Test fun fallsBackToActiveProfileOfSameType() {
        val conn = ConnectionState.Connected(ConnectionType.MICROPHONE, "Microphone (chords)", false)
        assertEquals(micProfile, ProfileMatcher.match(conn, activeId = "kb-mic", list = listOf(dgx, micProfile)))
        assertEquals(dgx, ProfileMatcher.match(ConnectionState.Disconnected, dgx.id, listOf(dgx)))
    }

    @Test fun idsAreSlugs() {
        assertEquals("kb-usb_midi-yamaha-dgx-305", ProfileMatcher.idFor(ConnectionType.USB_MIDI, "Yamaha DGX-305"))
    }
}
