package com.ultron.assistant

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.CallLog
import android.provider.MediaStore
import android.provider.Settings
import android.app.NotificationManager
import android.app.SearchManager
import android.os.BatteryManager
import android.telecom.TelecomManager
import android.view.KeyEvent
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

data class Contact(val name: String, val number: String, val norm: String)
data class AppEntry(val label: String, val pkg: String, val norm: String)

/** Everything Ultron can physically do on the phone. */
class PhoneActions(private val ctx: Context, private val prefs: Prefs) {

    private var contactsCache: List<Contact>? = null
    private var appsCache: List<AppEntry>? = null

    private fun has(perm: String) =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    /** Starts an activity. Goes through the accessibility service when it's on, because
     *  Android blocks plain background activity starts (e.g. while Instagram is open). */
    fun launch(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val svc = UltronAccessibilityService.instance
            if (svc != null) svc.startActivity(intent) else ctx.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    // ---------------- Contacts ----------------

    fun contacts(): List<Contact> {
        contactsCache?.let { return it }
        if (!has(Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = ArrayList<Contact>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                if (seen.add(name.lowercase())) out.add(Contact(name, num, TextNorm.norm(name)))
            }
        }
        contactsCache = out
        return out
    }

    fun refreshCaches() {
        contactsCache = null; appsCache = null
    }

    fun findContact(spoken: String): Contact? {
        val q = TextNorm.norm(spoken)
        if (q.isEmpty()) return null
        return contacts()
            .map { it to TextNorm.similarity(q, it.norm) }
            .filter { it.second >= 0.62 }
            .maxByOrNull { it.second }?.first
    }

    /** Returns a dialable number: either digits the user spoke, or a contact's number. */
    fun resolveNumber(target: String): Pair<String, String>? {
        val digits = target.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 3) return digits to digits
        val c = findContact(target) ?: return null
        return c.name to c.number
    }

    // ---------------- Calls & messages ----------------

    @android.annotation.SuppressLint("MissingPermission") // CALL_PHONE is checked just below
    fun call(target: String): String {
        val (name, number) = resolveNumber(target)
            ?: return "NOT_FOUND: '$target' naam ka contact nahi mila"
        if (!has(Manifest.permission.CALL_PHONE)) {
            launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
            return "OK: dialer khola $name ke liye (call permission nahi hai, green button dabana hoga)"
        }
        val uri = Uri.parse("tel:" + Uri.encode(number))
        // Ask the dialer to start on speaker (hands-free), and also press Speaker on the call screen if it didn't.
        val placed = try {
            val extras = android.os.Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true) }
            (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).placeCall(uri, extras)
            true
        } catch (e: Exception) {
            launch(Intent(Intent.ACTION_CALL, uri).putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true))
        }
        if (!placed) return "ERROR: call nahi lag paayi"
        UltronAccessibilityService.instance?.speakerOnSoon()
        return "OK: calling $name ($number) on speaker"
    }

    private fun waNumber(number: String): String {
        var d = number.filter { it.isDigit() }
        if (number.trim().startsWith("+")) return d
        d = d.trimStart('0')
        return if (d.length <= 10) prefs.countryCode + d else d
    }

    fun sendSms(number: String, text: String): Boolean {
        if (!has(Manifest.permission.SEND_SMS)) {
            // Fall back to the SMS app with the text pre-filled
            return launch(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", text))
        }
        return try {
            val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = sms.divideMessage(text)
            sms.sendMultipartTextMessage(number, null, parts, null, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Opens the WhatsApp chat with text typed in; the accessibility service presses Send. */
    fun sendWhatsApp(number: String, text: String): Boolean {
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { isInstalled(it) } ?: return false
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=${waNumber(number)}&text=${Uri.encode(text)}")
        val ok = launch(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        if (ok && UltronAccessibilityService.instance != null) {
            UltronAccessibilityService.requestWhatsAppSend()
        }
        return ok
    }

    fun isInstalled(pkg: String) = try {
        ctx.packageManager.getPackageInfo(pkg, 0); true
    } catch (e: Exception) {
        false
    }

    // ---------------- Apps ----------------

    private val aliases = mapOf(
        "insta" to "instagram", "ig" to "instagram", "yt" to "youtube", "you tube" to "youtube",
        "wa" to "whatsapp", "whats app" to "whatsapp", "watsapp" to "whatsapp", "fb" to "facebook",
        "gallery" to "gallery", "photos" to "photos", "camera" to "camera", "setting" to "settings",
        "play store" to "play store", "playstore" to "play store", "gpay" to "gpay", "google pay" to "gpay",
        "phone pe" to "phonepe", "phonepay" to "phonepe", "map" to "maps", "calculator" to "calculator",
        "snap" to "snapchat", "telegram" to "telegram", "chrome" to "chrome", "spotify" to "spotify",
        "dialer" to "phone", "contacts" to "contacts", "clock" to "clock", "message" to "messages",
        "messages" to "messages", "file manager" to "files", "files" to "files"
    )

    fun apps(): List<AppEntry> {
        appsCache?.let { return it }
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(main, 0).map {
            val label = it.loadLabel(pm).toString()
            AppEntry(label, it.activityInfo.packageName, TextNorm.norm(label))
        }.distinctBy { it.pkg }
        appsCache = list
        return list
    }

    fun findApp(spoken: String): AppEntry? {
        var q = TextNorm.norm(spoken).removeSuffix(" app").removePrefix("app ").trim()
        aliases[q]?.let { q = it }
        if (q.isEmpty()) return null
        return apps().map { it to maxOf(TextNorm.similarity(q, it.norm), TextNorm.similarity(q, it.pkg.substringAfterLast('.'))) }
            .filter { it.second >= 0.6 }
            .maxByOrNull { it.second }?.first
    }

    fun openApp(spoken: String): String {
        val app = findApp(spoken) ?: return "NOT_FOUND: '$spoken' naam ka app nahi mila"
        val intent = ctx.packageManager.getLaunchIntentForPackage(app.pkg)
            ?: return "ERROR: ${app.label} khul nahi sakta"
        return if (launch(intent)) "OK: opened ${app.label}" else "ERROR: ${app.label} nahi khula"
    }

    // ---------------- Misc device controls ----------------

    fun torch(on: Boolean): String = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "ERROR: flashlight nahi hai"
        cm.setTorchMode(id, on)
        "OK: torch ${if (on) "on" else "off"}"
    } catch (e: Exception) {
        "ERROR: torch: ${e.message}"
    }

    fun volume(direction: Int): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (direction) {
            0 -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            else -> repeat(2) {
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
            }
        }
        return "OK: volume changed"
    }

    fun setAlarm(hour: Int, minute: Int, label: String?): String {
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!label.isNullOrBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return if (launch(i)) "OK: alarm set for %02d:%02d".format(hour, minute) else "ERROR: alarm app nahi mila"
    }

    fun setTimer(seconds: Int, label: String?): String {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (!label.isNullOrBlank()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        return if (launch(i)) "OK: timer set for $seconds seconds" else "ERROR: timer app nahi mila"
    }

    fun playYouTube(query: String): String {
        val search = Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", query)
        if (isInstalled("com.google.android.youtube") && launch(search)) return "OK: YouTube par '$query' search kiya"
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query)))
        return if (launch(web)) "OK: YouTube results khole" else "ERROR: YouTube nahi khula"
    }

    fun navigate(destination: String): String {
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destination)))
        if (launch(nav)) return "OK: navigation started to $destination"
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(destination)))
        return if (launch(geo)) "OK: map khola" else "ERROR: maps app nahi mila"
    }

    fun openUrl(url: String): String {
        val u = if (url.startsWith("http")) url else "https://$url"
        return if (launch(Intent(Intent.ACTION_VIEW, Uri.parse(u)))) "OK: opened $u" else "ERROR: link nahi khula"
    }

    // ---------------- Media ----------------

    fun media(action: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return "OK: media $action"
    }

    fun volumePercent(pct: Int): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * pct.coerceIn(0, 100) / 100f).toInt(), AudioManager.FLAG_SHOW_UI)
        return "OK: volume $pct%"
    }

    // ---------------- Screen settings ----------------

    private fun needWriteSettings(): String {
        launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
        return "NEED_PERMISSION: opened 'Modify system settings' screen – user must allow Ultron once"
    }

    fun brightness(pct: Int?, delta: Int = 0): String {
        if (!Settings.System.canWrite(ctx)) return needWriteSettings()
        val cr = ctx.contentResolver
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
        val target = if (pct != null) (pct.coerceIn(1, 100) * 255 / 100) else (cur + delta * 255 / 100)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target.coerceIn(5, 255))
        return "OK: brightness ${target.coerceIn(5, 255) * 100 / 255}%"
    }

    fun autoBrightness(on: Boolean): String {
        if (!Settings.System.canWrite(ctx)) return needWriteSettings()
        Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (on) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        return "OK: auto brightness ${if (on) "on" else "off"}"
    }

    fun autoRotate(on: Boolean): String {
        if (!Settings.System.canWrite(ctx)) return needWriteSettings()
        Settings.System.putInt(ctx.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
        return "OK: auto rotate ${if (on) "on" else "off"}"
    }

    // ---------------- Sound modes ----------------

    private fun hasDndAccess() =
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted

    private fun needDnd(): String {
        launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        return "NEED_PERMISSION: opened Do Not Disturb access – user must allow Ultron once"
    }

    fun ringer(mode: String): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return try {
            am.ringerMode = when (mode) {
                "silent" -> AudioManager.RINGER_MODE_SILENT
                "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                else -> AudioManager.RINGER_MODE_NORMAL
            }
            "OK: ringer $mode"
        } catch (e: SecurityException) {
            needDnd()
        }
    }

    fun dnd(on: Boolean): String {
        if (!hasDndAccess()) return needDnd()
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return "OK: do not disturb ${if (on) "on" else "off"}"
    }

    // ---------------- Connectivity & settings pages ----------------

    /** Android doesn't let apps flip Wi-Fi/Bluetooth directly any more, so we open the toggle panel
     *  and let the accessibility service tap the switch. */
    fun toggle(what: String, on: Boolean?): String {
        val intent = when (what) {
            "wifi" -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "mobile_data", "internet" -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            "nfc" -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_NFC) else Intent(Settings.ACTION_NFC_SETTINGS)
            "hotspot" -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
            "location", "gps" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "airplane" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            else -> return "ERROR: unknown toggle $what"
        }
        if (!launch(intent)) return "ERROR: settings nahi khule"
        val acc = UltronAccessibilityService.instance
        if (on != null && acc != null && what in setOf("wifi", "bluetooth", "nfc", "airplane", "location", "gps")) {
            acc.setFirstSwitchSoon(on)
            return "OK: $what panel opened and switch set ${if (on) "on" else "off"}"
        }
        return "OK: $what settings opened – user can tap the switch"
    }

    fun openSettings(page: String): String {
        val action = when (page) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "battery_saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            "date_time" -> Settings.ACTION_DATE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notifications" -> "android.settings.NOTIFICATION_SETTINGS"
            "network", "mobile_network" -> Settings.ACTION_WIRELESS_SETTINGS
            "developer" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "about" -> Settings.ACTION_DEVICE_INFO_SETTINGS
            "ultron" -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val i = Intent(action)
        if (page == "ultron") i.data = Uri.parse("package:" + ctx.packageName)
        return if (launch(i) || launch(Intent(Settings.ACTION_SETTINGS))) "OK: opened $page settings" else "ERROR"
    }

    // ---------------- Info ----------------

    fun battery(): String {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return "OK: battery $pct%${if (bm.isCharging) ", charging" else ""}"
    }

    fun recentCalls(): String {
        if (!has(Manifest.permission.READ_CALL_LOG)) return "ERROR: call log permission nahi hai"
        val sb = StringBuilder("OK: recent calls (newest first):")
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
            null, null, CallLog.Calls.DATE + " DESC"
        )?.use { c ->
            var n = 0
            while (c.moveToNext() && n < 8) {
                val type = when (c.getInt(2)) {
                    CallLog.Calls.MISSED_TYPE -> "missed"; CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"; else -> "other"
                }
                val ago = (System.currentTimeMillis() - c.getLong(3)) / 60000
                sb.append("\n- ${c.getString(0) ?: c.getString(1)} ($type, $ago min ago)")
                n++
            }
        }
        return sb.toString()
    }

    fun contactNumber(name: String): String {
        val c = findContact(name) ?: return "NOT_FOUND: '$name'"
        return "OK: ${c.name}: ${c.number}"
    }

    fun addContact(name: String, number: String): String {
        val i = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, name)
            .putExtra(ContactsContract.Intents.Insert.PHONE, number)
        contactsCache = null
        return if (launch(i)) "OK: new contact screen opened with $name $number – user taps Save" else "ERROR"
    }

    // ---------------- Calls in progress ----------------

    @android.annotation.SuppressLint("MissingPermission") // checked by has() above, and SecurityException is caught
    fun answerCall(): String {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) return "ERROR: answer-call permission nahi hai"
        return try {
            (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
            "OK: call answered"
        } catch (e: Exception) { "ERROR: ${e.message}" }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked by has() above, and SecurityException is caught
    fun endCall(): String {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) return "ERROR: end-call permission nahi hai"
        return try {
            @Suppress("DEPRECATION")
            val ok = if (Build.VERSION.SDK_INT >= 28) (ctx.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).endCall() else false
            if (ok) "OK: call ended" else "ERROR: call nahi kati"
        } catch (e: Exception) { "ERROR: ${e.message}" }
    }

    // ---------------- Camera, search, store ----------------

    fun camera(selfie: Boolean, capture: Boolean): String {
        val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        if (selfie) {
            i.putExtra("android.intent.extras.CAMERA_FACING", 1)
            i.putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
            i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
        }
        if (!launch(i)) return "ERROR: camera nahi khula"
        val acc = UltronAccessibilityService.instance
        if (capture && acc != null) { acc.pressShutterSoon(); return "OK: camera opened, taking photo in 3 seconds" }
        return "OK: camera opened"
    }

    fun googleSearch(q: String): String {
        val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)
        return if (launch(i) || launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)))))
            "OK: searched $q" else "ERROR"
    }

    fun playStore(q: String): String {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(q)))
        return if (launch(i)) "OK: Play Store search $q" else "ERROR"
    }

    fun whatsAppCall(target: String, video: Boolean): String {
        val (name, number) = resolveNumber(target) ?: return "NOT_FOUND: '$target'"
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { isInstalled(it) } ?: return "ERROR: WhatsApp installed nahi"
        val ok = launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=${waNumberPublic(number)}")).setPackage(pkg))
        val acc = UltronAccessibilityService.instance ?: return "OK: chat opened – accessibility off, user must tap call"
        if (ok) acc.tapLabelsSoon(if (video) listOf("Video call", "वीडियो कॉल") else listOf("Voice call", "Audio call", "वॉइस कॉल"), listOf("Call", "कॉल करें"))
        if (ok && !video) acc.speakerOnSoon(maxTries = 22) // the call screen opens a few seconds later
        return if (ok) "OK: WhatsApp ${if (video) "video" else "voice"} call to $name" else "ERROR"
    }

    fun waNumberPublic(number: String) = waNumber(number)
}
