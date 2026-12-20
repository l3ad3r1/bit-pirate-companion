package io.github.bitpirate.companion

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

internal fun notifyOperation(context: Context, text: String) {
    if (!context.getSharedPreferences("connection", Context.MODE_PRIVATE).getBoolean("notifications", false)) return
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java)
    if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
        NotificationChannel("firmware", "Firmware operations", NotificationManager.IMPORTANCE_DEFAULT))
    val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    manager.notify(42, NotificationCompat.Builder(context, "firmware")
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("Bit Pirate firmware manager").setContentText(text)
        .setContentIntent(open).setAutoCancel(true).build())
}
