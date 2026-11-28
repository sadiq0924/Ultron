package com.ultron.assistant

import android.app.Notification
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

/** Keeps Ultron listening ("hands-free") while you use other apps, e.g. Instagram reels. */
class UltronService : Service() {

    companion object {
        private const val CH = "ultron_listen"
        private const val ACTION_STOP = "com.ultron.assistant.STOP"
        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, UltronService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, UltronService::class.java))
    }

    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf(); return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Ultron listening", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, UltronService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CH)
            .setContentTitle("Ultron sun raha hai")
            .setContentText("Bolo \"Ultron …\" — call, message, reels, apps, kuch bhi")
            .setSmallIcon(R.drawable.ic_ultron)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(7, n)

        running = true
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultron:listen").apply { acquire(4 * 60 * 60 * 1000L) }
        UltronCore.init(this)
        UltronCore.setContinuous(true)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        UltronCore.setContinuous(false)
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}
