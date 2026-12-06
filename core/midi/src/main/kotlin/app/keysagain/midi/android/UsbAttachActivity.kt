package app.keysagain.midi.android

import androidx.activity.ComponentActivity
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import app.keysagain.midi.connection.ConnectionManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Invisible activity started by Android when a USB MIDI keyboard is plugged in (see device_filter.xml). Being
 * launched this way grants USB permission for the device, so the built-in driver can open it without another
 * prompt. It hands the device to the connection manager and brings the app forward.
 */
@AndroidEntryPoint
class UsbAttachActivity : ComponentActivity() {
    @Inject lateinit var connections: ConnectionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(it)
        }
        finish()
    }

    @Suppress("DEPRECATION")
    private fun handle(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        device?.let { connections.onUsbDeviceAttached(it) }
    }
}
