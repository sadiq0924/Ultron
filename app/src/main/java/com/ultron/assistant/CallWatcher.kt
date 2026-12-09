package com.ultron.assistant

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * Hears the phone ring straight from the phone system (not from the dialer's notification, which looks different on
 * every brand), finds the caller's name in contacts and lets Ultron announce it. Works even when notification access
 * is off. Registered in the manifest and again by UltronService, so a duplicate broadcast is ignored.
 */
class CallWatcher : BroadcastReceiver() {

    companion object {
        private val main = Handler(Looper.getMainLooper())
        private var ringing = false
        private var number = ""
        private var announced = false
        private val announce = Runnable { fire() }
        private var appCtx: Context? = null

        fun canWatch(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

        fun register(ctx: Context): BroadcastReceiver? {
            if (!canWatch(ctx)) return null
            val r = CallWatcher()
            val f = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            return try {
                if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(r, f)
                r
            } catch (_: Exception) { null }
        }

        private fun fire() {
            val ctx = appCtx ?: return
            if (!ringing || announced) return
            announced = true
            UltronCore.init(ctx)
            UltronCore.onIncomingCall(nameFor(ctx, number), whatsApp = false, fromPhone = true)
        }

        /** Contact name for the number, or the number itself read in two parts ("98765 43210"). */
        fun nameFor(ctx: Context, num: String): String {
            if (num.isBlank()) return "Kisi"
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                try {
                    val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num))
                    ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                } catch (_: Exception) {}
            }
            val d = num.filter { it.isDigit() }.takeLast(10)
            return "Anjaan number " + if (d.length == 10) d.take(5) + " " + d.drop(5) else d
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        appCtx = ctx.applicationContext
        @Suppress("DEPRECATION")
        val num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
        when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                if (num.isNotBlank()) number = num
                if (!ringing) {
                    ringing = true; announced = false
                    // Android sends "ringing" once without the number and once with it; wait a moment for the number.
                    main.postDelayed(announce, 900)
                } else if (num.isNotBlank() && !announced) {
                    main.removeCallbacks(announce); main.post(announce)
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK, TelephonyManager.EXTRA_STATE_IDLE -> {
                val was = ringing
                ringing = false; number = ""; announced = false
                main.removeCallbacks(announce)
                if (was) main.post { UltronCore.onCallEnded() }
            }
        }
    }
}
