package io.github.bitpirate.companion

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps the process and CPU running while [FlashSession] transfers flash over USB.
 * The session still owns the transfer. If the service cannot start, the transfer continues without it.
 */
class FlashService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Firmware transfer in progress", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 2,
            Intent(this, FlashActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Firmware transfer in progress")
            .setContentText("Keep USB connected until it finishes.")
            .setContentIntent(open).setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification, type)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Transfer continues without a foreground service", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BitPirate:flash")
            .apply { setReferenceCounted(false); acquire(MAX_TRANSFER_MS) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FlashService"
        private const val CHANNEL = "firmware-progress"
        private const val NOTIFICATION = 43
        private const val MAX_TRANSFER_MS = 60 * 60 * 1000L

        /**
         * Call from a tap while the app is visible. A plain start is allowed there, and unlike
         * startForegroundService it does not crash the app if [stop] arrives before the service runs.
         */
        fun start(context: Context) {
            try {
                context.startService(Intent(context, FlashService::class.java))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Transfer continues without a foreground service", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FlashService::class.java))
        }
    }
}
