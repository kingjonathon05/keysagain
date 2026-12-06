package app.keysagain.midi.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import app.keysagain.audio.AudioKeepAlive
import app.keysagain.midi.R
import app.keysagain.midi.connection.ConnectionManager
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Foreground service held during practice so Android (and One UI's battery manager) never pauses the
 * keyboard connection, microphone or audio. Its foreground types match what is in use: media playback
 * always, connected device for USB/Bluetooth MIDI, microphone for the mic input.
 */
@AndroidEntryPoint
class PracticeService : Service() {
    @Inject lateinit var connections: ConnectionManager
    @Inject lateinit var audio: AudioKeepAlive

    private var audioHold: AutoCloseable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val reason = intent?.getStringExtra(EXTRA_REASON) ?: "Practising"
        val notification = buildNotification(reason)
        try {
            startForeground(NOTIFICATION_ID, notification, foregroundTypes())
        } catch (e: Exception) {
            // A type's prerequisite was missing (e.g. Bluetooth permission revoked): fall back to media playback only.
            Log.w(TAG, "startForeground with full types failed: ${e.message}")
            try {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } catch (e2: Exception) {
                Log.w(TAG, "Practice service could not enter the foreground", e2)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (audioHold == null) audioHold = audio.acquire("practice")
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KeysAgain:practice")?.apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_MS)
            }
        }
        return START_NOT_STICKY
    }

    private fun foregroundTypes(): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        val conn = connections.connection.value as? ConnectionState.Connected
        when (conn?.type) {
            ConnectionType.MICROPHONE ->
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            ConnectionType.BLUETOOTH_MIDI ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            ConnectionType.USB_MIDI, ConnectionType.USB_HOST_DRIVER -> {
                val usb = getSystemService(UsbManager::class.java)
                if (usb?.deviceList?.values?.any { usb.hasPermission(it) } == true) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            else -> Unit
        }
        return types
    }

    private fun buildNotification(reason: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.midi_practice_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.midi_practice_channel_desc)
                setShowBadge(false)
            })
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val content = launch?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val device = (connections.connection.value as? ConnectionState.Connected)?.deviceName
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.midi_ic_practice)
            .setContentTitle(reason)
            .setContentText(device?.let { getString(R.string.midi_practice_connected, it) } ?: getString(R.string.midi_practice_listening))
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(content)
            .build()
    }

    override fun onDestroy() {
        audioHold?.close()
        audioHold = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REASON = "reason"
        private const val CHANNEL = "practice"
        private const val NOTIFICATION_ID = 4101
        private const val MAX_WAKE_MS = 4 * 60 * 60 * 1000L
        private const val TAG = "KeysPractice"
    }
}
