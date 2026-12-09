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

/**
 * Keeps Ultron listening in the background: while you use other apps, with the screen off, and after the app
 * is closed from Recents. Started when the app opens (if "always on") and by the accessibility service after a
 * reboot.
 */
class UltronService : Service() {

    companion object {
        private const val CH = "ultron_listen"
        private const val ACTION_STOP = "com.ultron.assistant.STOP"
        @Volatile var running = false
            private set

        /** Returns false if Android refused to start it from the background. */
        fun start(ctx: Context): Boolean = try {
            val i = Intent(ctx, UltronService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            true
        } catch (e: Exception) {
            false
        }

        /** Ask the user with one tap when Android didn't let Ultron start by itself (e.g. after a reboot). */
        fun notifyTapToStart(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Ultron listening", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(ctx, CH)
                .setContentTitle("Ultron so raha hai")
                .setContentText("Tap karo, Ultron phir se sunne lagega")
                .setSmallIcon(R.drawable.ic_ultron)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try { nm.notify(8, n) } catch (_: SecurityException) {}
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, UltronService::class.java))
    }

    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs(this).alwaysOn = false // the user switched it off from the notification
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
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else startForeground(7, n)
        } catch (e: Exception) {
            // Android 14+ won't give a background-started service the mic: ask for one tap instead.
            notifyTapToStart(this)
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).cancel(8)

        running = true
        holdWakeLock()
        UltronCore.init(this)
        UltronCore.setContinuous(true)
        if (callWatcher == null) callWatcher = CallWatcher.register(this)
        return START_STICKY
    }

    private var callWatcher: android.content.BroadcastReceiver? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val renew = Runnable { holdWakeLock() }

    /** Keep the CPU awake for listening with the screen off; renewed every hour instead of one long lock. */
    private fun holdWakeLock() {
        val w = wake ?: (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultron:listen").also { wake = it }
        w.acquire(65 * 60 * 1000L)
        handler.removeCallbacks(renew)
        handler.postDelayed(renew, 60 * 60 * 1000L)
    }

    /** Closing the app from Recents must not stop listening. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (Prefs(this).alwaysOn) UltronCore.setContinuous(true)
    }

    override fun onDestroy() {
        handler.removeCallbacks(renew)
        callWatcher?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        callWatcher = null
        running = false
        UltronCore.setContinuous(false)
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}
