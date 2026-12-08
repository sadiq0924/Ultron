package com.ultron.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Html
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity(), UltronCore.Ui {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private lateinit var hud: UltronHudView
    private lateinit var handsfree: Button
    private val logLines = ArrayList<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        UltronCore.init(this)

        status = findViewById(R.id.status)
        log = findViewById(R.id.log)
        scroll = findViewById(R.id.scroll)
        hud = findViewById(R.id.hud)
        handsfree = findViewById(R.id.handsfree)
        val input = findViewById<EditText>(R.id.input)

        hud.setOnClickListener { if (!hasMic()) askPermissions() else UltronCore.onMicPressed() }
        findViewById<Button>(R.id.profile).setOnClickListener { showProfile() }
        findViewById<Button>(R.id.mind).setOnClickListener { showMind() }
        findViewById<Button>(R.id.send).setOnClickListener { sendTyped(input) }
        input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { sendTyped(input); true } else false
        }
        handsfree.setOnClickListener {
            if (!hasMic()) { askPermissions(); return@setOnClickListener }
            val p = UltronCore.prefs
            p.alwaysOn = !UltronService.running
            if (p.alwaysOn) {
                UltronService.start(this)
                Toast.makeText(this, "Ultron ab app band hone ke baad bhi sunega. Bas \"Ultron …\" bolo.", Toast.LENGTH_LONG).show()
            } else UltronService.stop(this)
            handsfree.postDelayed({ refreshButtons() }, 400)
        }
        findViewById<Button>(R.id.access).setOnClickListener { showPermissions() }
        findViewById<Button>(R.id.settings).setOnClickListener { showSettings() }

        askPermissions()
        (application as? UltronApp)?.takeCrashReport()?.let {
            addLog("Ultron", "Pichli baar app band ho gaya tha. Ye error screenshot karke bhej dijiye:\n" + it.take(600))
        }
        val who = UltronCore.prefs.callName.ifBlank { UltronCore.prefs.userName }
        addLog("Ultron", (if (who.isNotBlank()) "Namaste $who! " else "Namaste! ") + "Main Ultron hoon. Bas boliye \"Ultron, Rahul ko call lagao\", \"Ultron, agli reel\", \"Ultron, WhatsApp message bhejo\" — ya orb dabakar seedha boliye.")
        if (!UltronAccessibilityService.isOn || !UltronNotificationListener.connected) {
            addLog("Ultron", "Poora phone control karne ke liye \"Permissions\" button dabakar sab ON kar dijiye.")
        }
        handleAssist(intent)
        if (!UltronCore.prefs.profileAsked) hud.postDelayed({ showProfile() }, 800)
    }

    private fun handleAssist(i: Intent?) {
        if (i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND) {
            hud.post { if (hasMic()) UltronCore.onMicPressed() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAssist(intent)
        if (!UltronCore.prefs.profileAsked) hud.postDelayed({ showProfile() }, 800)
    }

    override fun onResume() {
        super.onResume()
        UltronCore.ui = this
        UltronCore.refreshCaches()
        Backend.refreshAsync()
        UltronCore.onActivityVisible(true)
        // Always listening (also after the app is closed) unless the user switched it off.
        if (UltronCore.prefs.alwaysOn && hasMic() && !UltronService.running) UltronService.start(this)
        refreshButtons()
        hud.postDelayed({ refreshButtons() }, 600)
    }

    override fun onPause() {
        UltronCore.onActivityVisible(false)
        if (UltronCore.ui === this) UltronCore.ui = null
        super.onPause()
    }

    private fun refreshButtons() {
        handsfree.text = if (UltronService.running) "Hands-free ON" else "Hands-free OFF"
        val who = UltronCore.prefs.userName.split(" ").firstOrNull().orEmpty()
        findViewById<Button>(R.id.mind).text = if (who.isNotBlank()) "Mind: ${who.take(8)}" else "Mind"
        val allOk = UltronAccessibilityService.isOn && UltronNotificationListener.connected
        findViewById<Button>(R.id.access).text = if (allOk) "Permission ✓" else "Permission !"
    }

    private fun sendTyped(input: EditText) {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        UltronCore.handleText(t, fromVoice = false)
    }

    private fun hasMic() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        UltronCore.refreshCaches()
        UltronCore.ensureListening()
        if (UltronCore.prefs.alwaysOn && hasMic() && !UltronService.running) UltronService.start(this)
        refreshButtons()
    }

    // ---------------- UI callbacks from UltronCore ----------------

    override fun onStatus(text: String) { status.text = text; hud.statusLine = text }
    override fun onMode(mode: UltronHudView.Mode) { hud.mode = mode }
    override fun onLog(who: String, text: String) = addLog(who, text)
    override fun onEmotion(e: Emotion) { hud.mood = e.name }
    override fun onRms(level: Float) = hud.setLevel(level)
    override fun onListening(on: Boolean) {}

    private fun addLog(who: String, text: String) {
        val color = if (who == "Ultron") "#FF5A64" else "#7FB2FF"
        logLines.add("<font color='$color'><b>${Html.escapeHtml(who)}:</b></font> ${Html.escapeHtml(text).replace("\n", "<br>")}")
        while (logLines.size > 60) logLines.removeAt(0)
        log.text = Html.fromHtml(logLines.joinToString("<br><br>"), Html.FROM_HTML_MODE_LEGACY)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------------- Permissions hub ----------------

    @SuppressLint("BatteryLife")
    private fun showPermissions() {
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val items = listOf(
            Triple("Accessibility (reels, WhatsApp Send, typing, back/home)", UltronAccessibilityService.isOn) {
                Toast.makeText(this, "List mein 'Ultron' dhundo aur ON karo", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            Triple("Notification access (call/message announce, padhna)", UltronNotificationListener.connected) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            Triple("System settings badalna (brightness, rotate)", Settings.System.canWrite(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            },
            Triple("Do Not Disturb / Silent mode", nm.isNotificationPolicyAccessGranted) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            },
            Triple("Battery optimization off (background mein band na ho)", pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            },
            Triple("Autostart / background allow (Xiaomi, Oppo, Vivo, Realme…)", false) { openAutostart() },
            Triple("Default assistant (home/power long-press)", isDefaultAssistant()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    val rm = getSystemService(RoleManager::class.java)
                    if (rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), 9)
                    else startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                } else startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            },
            Triple("Baaki permissions (mic, call, contacts, SMS)", hasMic()) { askPermissions() },
        )
        val labels = items.map { (if (it.second) "✅  " else "⬜  ") + it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Ultron ko poora control do")
            .setItems(labels) { _, which -> items[which].third() }
            .setPositiveButton("Done", null)
            .show()
    }

    /** Phone makers' own "autostart" screens; without it some phones kill background apps. */
    private fun openAutostart() {
        val tries = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
        )
        for (c in tries) {
            try { startActivity(Intent().setComponent(c)); Toast.makeText(this, "Ultron ko ON karo", Toast.LENGTH_LONG).show(); return } catch (_: Exception) {}
        }
        Toast.makeText(this, "App info → Battery → \"Unrestricted\" / \"Background allow\" chuno", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun isDefaultAssistant(): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) return rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        }
        val cur = Settings.Secure.getString(contentResolver, "assistant") ?: return false
        return ComponentName.unflattenFromString(cur)?.packageName == packageName
    }

    // ---------------- Profile ----------------

    private fun showProfile() {
        val p = UltronCore.prefs
        p.profileAsked = true
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }
        val name = EditText(this).apply { setText(p.userName); hint = "Jaise: Rahul Sharma"; isSingleLine = true }
        val call = EditText(this).apply { setText(p.callName); hint = "Jaise: Boss, Rahul bhai, Sir, Bhaiya"; isSingleLine = true }
        val about = EditText(this).apply {
            setText(p.aboutMe); minLines = 4; gravity = android.view.Gravity.TOP
            hint = "Apne baare mein likho: kahan se ho, kya kaam karte ho, ghar mein kaun hai (Mummy, Papa, wife ka naam), kya pasand hai (cricket, gaane, khana), roz ka routine…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val style = EditText(this).apply {
            setText(p.talkStyle); minLines = 2; gravity = android.view.Gravity.TOP
            hint = "Aap kaise baat karte ho? Jaise: Haryanvi desi, Bihari andaaz, Mumbai tapori, Punjabi swag, ekdum dost jaisa mazaakiya, ya izzat se 'aap' wala"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val lang = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rH = RadioButton(this).apply { text = "Hinglish"; id = View.generateViewId() }
        val rHi = RadioButton(this).apply { text = "Hindi"; id = View.generateViewId() }
        val rEn = RadioButton(this).apply { text = "English"; id = View.generateViewId() }
        lang.addView(rH); lang.addView(rHi); lang.addView(rEn)
        lang.check(when (p.replyLanguage) { "hindi" -> rHi.id; "english" -> rEn.id; else -> rH.id })

        box.addView(label("Ultron aapko kya bulaye?")); box.addView(call)
        box.addView(label("Apne baare mein")); box.addView(about)
        box.addView(label("Baat karne ka andaaz / lehja")); box.addView(style)
        box.addView(label("Jawab ki bhasha")); box.addView(lang)

        AlertDialog.Builder(this)
            .setTitle("Mera Profile — Ultron aapko jaane")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                p.userName = name.text.toString()
                p.callName = call.text.toString()
                p.aboutMe = about.text.toString()
                p.talkStyle = style.text.toString()
                p.replyLanguage = when (lang.checkedRadioButtonId) { rHi.id -> "hindi"; rEn.id -> "english"; else -> "hinglish" }
                UltronCore.profileSaved()
                refreshButtons()
                val who = p.callName.ifBlank { p.userName.split(" ").firstOrNull().orEmpty() }
                UltronCore.speaker.speak(
                    if (who.isNotBlank()) "Shukriya $who! Ab main aapko achhe se jaanta hoon." else "Shukriya! Profile save ho gaya.",
                    Emotion.HAPPY
                ) {}
            }
            .setNegativeButton("Baad mein", null)
            .show()
    }

    // ---------------- Mind (per-user memory) ----------------

    private fun showMind() {
        val p = UltronCore.prefs
        val mind = UltronCore.mind
        val facts = mind.facts(p.currentUser)
        val who = p.userName.ifBlank { "Main user" }
        val body = if (facts.isEmpty()) "Abhi kuch yaad nahi hai.\n\nUltron se baat karo — jaise \"yaad rakhna, mummy ka birthday 5 June ko hai\" — wo khud yaad rakh lega."
            else facts.joinToString("\n") { "• $it" }
        AlertDialog.Builder(this)
            .setTitle("🧠 $who ka Mind (${facts.size})")
            .setMessage(body)
            .setPositiveButton("User badlo") { _, _ -> showUserPicker() }
            .setNeutralButton("Sab bhula do") { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage("$who ki saari yaadein aur purani baatein mita dein?")
                    .setPositiveButton("Haan, mita do") { _, _ ->
                        UltronCore.forgetEverything()
                        Toast.makeText(this, "Mind saaf ho gaya", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Nahi", null)
                    .show()
            }
            .setNegativeButton("Band karo", null)
            .show()
    }

    private fun showUserPicker() {
        val p = UltronCore.prefs
        val users = UltronCore.mind.users()
        val labels = users.map { (id, name) -> if (id == p.currentUser) "$name  ✓" else name } + "➕ Naya user"
        AlertDialog.Builder(this)
            .setTitle("Kaun baat kar raha hai?")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == users.size) {
                    val input = EditText(this).apply { hint = "Naam, jaise: Priya"; isSingleLine = true }
                    AlertDialog.Builder(this)
                        .setTitle("Naye user ka naam")
                        .setView(input)
                        .setPositiveButton("Banao") { _, _ ->
                            val n = input.text.toString().trim()
                            if (n.isNotEmpty()) { UltronCore.switchUser(n); afterUserSwitch(true) }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    UltronCore.switchUser(users[which].second, users[which].first)
                    afterUserSwitch(false)
                }
            }
            .show()
    }

    private fun afterUserSwitch(isNew: Boolean) {
        val p = UltronCore.prefs
        refreshButtons()
        val who = p.callName.ifBlank { p.userName.split(" ").firstOrNull().orEmpty() }
        addLog("Ultron", "Ab $who ka Mind chal raha hai.")
        UltronCore.speaker.speak(
            if (isNew) "Namaste $who! Main aapko jaanna chahta hoon, apne baare mein bataiye." else "Welcome back $who! Mujhe sab yaad hai.",
            Emotion.HAPPY
        ) {}
        if (isNew) showProfile()
    }

    // ---------------- Settings ----------------

    private fun showVoicePicker() {
        val sp = UltronCore.speaker
        val voices = sp.indianVoices()
        if (voices.isEmpty()) {
            Toast.makeText(this, "Koi Hindi/Indian voice nahi mili. 'Speech Services by Google' install/update karein.", Toast.LENGTH_LONG).show()
            startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            return
        }
        val p = UltronCore.prefs
        val labels = voices.mapIndexed { i, v ->
            val lang = if (v.locale.language == "hi") "Hindi" else "English (India)"
            val net = if (v.isNetworkConnectionRequired) " · online" else ""
            "Awaaz ${i + 1} — $lang$net"
        }.toTypedArray()
        var chosen = voices.indexOfFirst { it.name == p.voiceName }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Awaaz chuno (tap = suno)")
            .setSingleChoiceItems(labels, chosen) { _, which -> chosen = which; sp.preview(voices[which].name) }
            .setPositiveButton("Ye wali") { _, _ ->
                p.voiceName = voices[chosen].name
                UltronCore.applySettings()
                Toast.makeText(this, "Awaaz set ho gayi", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel") { _, _ -> sp.stop() }
            .show()
    }

    private fun showSettings() {
        val p = UltronCore.prefs
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 0) }
        fun field(v: String, hint: String) = EditText(this).apply { setText(v); this.hint = hint; isSingleLine = true }
        fun slider(min: Float, max: Float, value: Float) = SeekBar(this).apply {
            this.max = 100; progress = (((value - min) / (max - min)) * 100).toInt().coerceIn(0, 100)
        }
        fun SeekBar.value(min: Float, max: Float) = min + (max - min) * progress / 100f

        // Voice
        val pickVoice = Button(this).apply { text = if (Backend.voiceUsable()) "🎙 Backup awaaz chuno (server band ho tab)" else "🎙 Awaaz chuno (male / female)"; setOnClickListener { showVoicePicker() } }
        val pitch = slider(0.5f, 1.2f, p.voicePitch)
        val rate = slider(0.7f, 1.3f, p.voiceRate)
        val test = Button(this).apply {
            text = "▶ Test awaaz"
            setOnClickListener {
                p.voicePitch = pitch.value(0.5f, 1.2f); p.voiceRate = rate.value(0.7f, 1.3f)
                UltronCore.speaker.speak("Main Ultron hoon. Hukum kijiye, aaj kya karna hai?", Emotion.CALM) {}
            }
        }

        // Listening
        val engine = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rCloud = RadioButton(this).apply { text = "Accurate (server) — sabse sahi, koi beep nahi (recommended)"; id = View.generateViewId() }
        val rVosk = RadioButton(this).apply { text = "Offline — bina internet, kam accurate"; id = View.generateViewId() }
        val rGoogle = RadioButton(this).apply { text = "Google — internet chahiye, beep aa sakti hai"; id = View.generateViewId() }
        engine.addView(rCloud); engine.addView(rVosk); engine.addView(rGoogle)
        engine.check(when (p.sttEngine) { "google" -> rGoogle.id; "vosk" -> rVosk.id; else -> rCloud.id })
        val glang = field(p.speechLang, "en-IN")

        // Messages & other
        val cc = field(p.countryCode, "91").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rWa = RadioButton(this).apply { text = "WhatsApp"; id = View.generateViewId() }
        val rSms = RadioButton(this).apply { text = "SMS"; id = View.generateViewId() }
        group.addView(rWa); group.addView(rSms)
        group.check(if (p.defaultMsgApp == "sms") rSms.id else rWa.id)
        val confirm = CheckBox(this).apply { text = "Message bhejne se pehle padh ke sunao"; isChecked = p.confirmBeforeSend }
        val announce = CheckBox(this).apply { text = "Aane wali call / message bol ke batao"; isChecked = p.announce }

        box.addView(label("AWAAZ")); box.addView(pickVoice)
        box.addView(label("Bhaari ⟵ Pitch ⟶ Patli")); box.addView(pitch)
        box.addView(label("Dheere ⟵ Speed ⟶ Tez")); box.addView(rate)
        box.addView(test)
        box.addView(label("SUNNA")); box.addView(engine)
        box.addView(label("Google ki bhasha (en-IN = Hinglish, hi-IN = Hindi)")); box.addView(glang)
        box.addView(label("Wake word: \"Ultron\" — har command mein Ultron bolna zaroori hai. Bina Ultron bole wo jawab nahi dega."))
        box.addView(label("MESSAGES")); box.addView(group); box.addView(confirm); box.addView(announce)
        box.addView(label("Country code (WhatsApp ke liye)")); box.addView(cc)

        AlertDialog.Builder(this)
            .setTitle("Ultron Settings")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                p.voicePitch = pitch.value(0.5f, 1.2f)
                p.voiceRate = rate.value(0.7f, 1.3f)
                p.sttEngine = when (engine.checkedRadioButtonId) { rGoogle.id -> "google"; rVosk.id -> "vosk"; else -> "cloud" }
                p.speechLang = glang.text.toString()
                p.countryCode = cc.text.toString()
                p.defaultMsgApp = if (group.checkedRadioButtonId == rSms.id) "sms" else "whatsapp"
                p.confirmBeforeSend = confirm.isChecked
                p.announce = announce.isChecked
                UltronCore.applySettings()
                Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
