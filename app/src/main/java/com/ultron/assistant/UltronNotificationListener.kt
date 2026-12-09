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

    /** Caller's name: the call-style "person" (Android 12+), else the title unless it's just "Incoming call". */
    private fun callerName(n: Notification, title: String): String {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val p: android.app.Person? = if (android.os.Build.VERSION.SDK_INT >= 33)
                n.extras.getParcelable(Notification.EXTRA_CALL_PERSON, android.app.Person::class.java)
            else @Suppress("DEPRECATION") n.extras.getParcelable(Notification.EXTRA_CALL_PERSON)
            p?.name?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val generic = Regex("(?i)incoming|call|कॉल|आ रही|आ रहा")
        return title.takeIf { it.isNotEmpty() && !generic.containsMatchIn(it) } ?: "Kisi"
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // A WhatsApp call stopped ringing (answered, declined or missed): stop announcing it.
        if (sbn?.notification?.category == Notification.CATEGORY_CALL && sbn.packageName.startsWith("com.whatsapp"))
            main.post { UltronCore.onCallEnded() }
    }
    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        // Calls: the dialer / WhatsApp post a CALL-category notification. A ringing (incoming) call has a full-screen
        // intent or says "incoming"; an outgoing or ongoing call doesn't, and means the ringing is over.
        if (n.category == Notification.CATEGORY_CALL) {
            val busyText = Regex("(?i)ongoing|on call|calling|ringing|चालू|कॉल कर")
            val incoming = (n.fullScreenIntent != null || text.contains("incoming", true) || text.contains("इनकमिंग")) &&
                !busyText.containsMatchIn(text)
            val isWa = sbn.packageName.startsWith("com.whatsapp")
            if (incoming) {
                val who = callerName(n, title)
                main.post { UltronCore.onIncomingCall(who, isWa) }
            } else if (isWa || !CallWatcher.canWatch(this)) {
                // SIM calls are tracked by CallWatcher when allowed; its ring/answer/hang-up signal is exact.
                main.post { UltronCore.onCallEnded() }
            }
            return
        }
        if (title.isEmpty() && text.isEmpty()) return
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }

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
