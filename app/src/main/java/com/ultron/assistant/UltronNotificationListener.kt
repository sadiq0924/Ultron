package com.ultron.assistant

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Lets Ultron read notifications aloud and announce incoming calls / messages. */
class UltronNotificationListener : NotificationListenerService() {

    data class Item(val app: String, val pkg: String, val title: String, val text: String, val time: Long)

    companion object {
        @Volatile var connected = false
            private set
        private val items = ArrayList<Item>()
        private val main = Handler(Looper.getMainLooper())
        private val messagingApps = setOf("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "org.telegram.messenger", "com.instagram.android")

        fun recent(filter: String?, max: Int = 10): List<Item> = synchronized(items) {
            val f = filter?.let { TextNorm.norm(it) }?.takeIf { it.isNotEmpty() }
            items.asReversed().filter { f == null || TextNorm.norm(it.app).contains(f) || TextNorm.norm(it.title).contains(f) }.take(max)
        }
    }

    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }

        // Incoming call (dialer posts a CALL-category notification with the caller's name)
        if (n.category == Notification.CATEGORY_CALL && (sbn.isOngoing || n.fullScreenIntent != null) &&
            !text.contains("ongoing", true) && !text.contains("चालू", true)
        ) {
            val isWa = sbn.packageName.startsWith("com.whatsapp")
            main.post { UltronCore.onIncomingCall(title.ifEmpty { "Koi" }, isWa) }
            return
        }
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (sbn.isOngoing) return

        synchronized(items) {
            items.add(Item(app, sbn.packageName, title, text, sbn.postTime))
            while (items.size > 40) items.removeAt(0)
        }
        if (sbn.packageName in messagingApps) {
            main.post { UltronCore.onNewMessage(app, title, text) }
        }
    }
}
