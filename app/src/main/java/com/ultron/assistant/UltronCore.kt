package com.ultron.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The orchestrator: hears (continuous, no beeps), understands (fast local commands first, the Groq AI brain for
 * the rest), acts on the phone and answers with an emotional voice. All state lives on the main thread.
 */
object UltronCore {

    interface Ui {
        fun onStatus(text: String)
        fun onLog(who: String, text: String)
        fun onEmotion(e: Emotion)
        fun onRms(level: Float)
        fun onListening(on: Boolean)
        fun onMode(mode: UltronHudView.Mode) {}
    }

    private enum class Pending { NONE, CALL_WHO, MSG_WHO, MSG_TEXT, MSG_CONFIRM, CALL_ANSWER }

    private lateinit var app: Context
    lateinit var prefs: Prefs
        private set
    lateinit var speaker: Speaker
        private set
    private lateinit var actions: PhoneActions
    private lateinit var brain: UltronBrain
    lateinit var mind: Mind
    private var stt: Stt? = null
    private var sttKind = ""
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var initialized = false

    var ui: Ui? = null
        set(v) { field = v; v?.onListening(listeningUi); v?.onStatus(lastStatus); v?.onMode(mode) }
    private var mode = UltronHudView.Mode.IDLE
    private fun setMode(m: UltronHudView.Mode) { mode = m; ui?.onMode(m) }
    private fun restMode() = setMode(if (listeningUi) UltronHudView.Mode.LISTENING else UltronHudView.Mode.IDLE)
    /** How Ultron addresses the user ("Boss", "Rahul bhai"…). */
    private fun callName() = prefs.callName.ifBlank { prefs.userName.split(" ").firstOrNull().orEmpty() }
    private var listeningUi = false
    private var lastStatus = "Shuru ho raha hoon…"

    var continuous = false
        private set
    private var activityVisible = false
    private var busy = false
    private var pending = Pending.NONE
    private var msgNumber: String? = null
    private var msgName = ""
    private var msgText = ""
    private var msgApp = "whatsapp"
    private var callerIsWhatsApp = false
    private var followUpUntil = 0L
    private val dictation = StringBuilder()
    private val finishDictation = Runnable { val t = dictation.toString().trim(); dictation.clear(); if (t.isNotEmpty()) handleText(t, fromVoice = true) }
    private var autoScrollSec = 0
    private val autoScroll = object : Runnable {
        override fun run() {
            if (autoScrollSec <= 0) return
            if (!speaker.speaking) UltronAccessibilityService.instance?.swipe(true)
            main.postDelayed(this, autoScrollSec * 1000L)
        }
    }

    fun init(ctx: Context) {
        if (initialized) return
        app = ctx.applicationContext
        prefs = Prefs(app)
        speaker = Speaker(app, prefs)
        actions = PhoneActions(app, prefs)
        Backend.init(app)
        mind = Mind(java.io.File(app.filesDir, "minds"))
        mind.ensure(prefs.currentUser, prefs.userName)
        brain = UltronBrain({
            val id = prefs.currentUser
            BrainConfig(Backend.url, Backend.appToken, prefs.userName,
                prefs.callName, prefs.aboutMe, prefs.talkStyle, prefs.replyLanguage,
                id, mind.facts(id))
        }, mind) { name, input -> runTool(name, input) }
        initialized = true
        // Warm up the offline model in the background so the first command is fast
        // The offline model is also the backup for the cloud engine, so warm it up either way.
        if (prefs.sttEngine != "google") io.execute { try { VoskStt.loadModel(app) } catch (_: Throwable) {} }
        Backend.onRefreshed = { main.post { ensureListening() } }
    }

    private fun status(s: String) { lastStatus = s; ui?.onStatus(s) }
    private fun log(who: String, s: String) = ui?.onLog(who, s)
    private fun setListeningUi(on: Boolean) {
        if (on != listeningUi) { listeningUi = on; ui?.onListening(on) }
        if (!busy && !speaker.speaking) restMode()
    }
    private fun idleStatus() = status(
        if (prefs.wakeWordRequired) "Sun raha hoon… \"${prefs.wakeWord.replaceFirstChar { it.uppercase() }} …\" bolo"
        else "Sun raha hoon… boliye"
    )

    // ======================= Mic lifecycle =======================

    private val sttCallback = object : Stt.Callback {
        override fun onState(state: String) {
            if (state == "ready") {
                setListeningUi(true)
                if (!busy && !speaker.speaking && pending == Pending.NONE) idleStatus()
            } else status(state)
        }
        override fun onPartial(text: String) {
            if (busy || speaker.speaking) return
            status("… $text")
            if (pending == Pending.MSG_TEXT && dictation.isNotEmpty()) {
                main.removeCallbacks(finishDictation); main.postDelayed(finishDictation, 2500)
            }
        }
        override fun onRms(level: Float) { ui?.onRms(level) }
        override fun onResult(text: String) = onHeard(text)
        override fun onFatal(message: String) {
            setListeningUi(false)
            status(message)
            log("Ultron", message)
            if (sttKind == "vosk" && prefs.sttEngine == "vosk") { // fall back to Google so the app still works
                stt = null; sttKind = ""
                prefs.sttEngine = "google"
                main.postDelayed({ ensureListening() }, 500)
            }
        }
    }

    private fun wantMic() = continuous || activityVisible

    /** Starts or stops the microphone so it matches what the app needs. Safe to call any time. */
    fun ensureListening() {
        if (!initialized) return
        val kind = engineKind()
        if (stt != null && sttKind != kind) { stt?.stop(); stt = null }
        if (androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            status("Mic permission dijiye"); return
        }
        if (wantMic()) {
            val s = stt ?: when (kind) {
                "google" -> GoogleStt(app) { prefs.speechLang }
                "cloud" -> CloudStt(prefs.noiseCancel).also { c -> c.onTrouble = { onCloudTrouble() } }
                else -> VoskStt(app)
            }.also { stt = it; sttKind = kind }
            if (!s.running) s.start(sttCallback)
            if (speaker.speaking || busy) s.pause() else s.resume()
        } else {
            stt?.stop(); stt = null
            setListeningUi(false)
            status("Mic band hai")
        }
    }

    private var cloudTroubleUntil = 0L
    private val cloudTroubles = ArrayDeque<Long>()

    /** Accurate cloud listening when Ultron's server is set up; otherwise (or while it has trouble) the offline model. */
    private fun engineKind(): String {
        val k = prefs.sttEngine
        if (k != "cloud") return k
        return if (Backend.url.isNotBlank() && System.currentTimeMillis() > cloudTroubleUntil) "cloud" else "vosk"
    }

    /** Server busy or unreachable 3 times in 2 minutes: use the offline model for 5 minutes, then try again. */
    private fun onCloudTrouble() {
        val now = System.currentTimeMillis()
        cloudTroubles.addLast(now)
        while (cloudTroubles.isNotEmpty() && now - cloudTroubles.first() > 120_000) cloudTroubles.removeFirst()
        if (cloudTroubles.size >= 3) {
            cloudTroubles.clear()
            cloudTroubleUntil = now + 5 * 60_000
            log("Ultron", "Server abhi busy hai, 5 minute offline sun raha hoon.")
            ensureListening()
            main.postDelayed({ ensureListening() }, 5 * 60_000 + 1000)
        }
    }

    fun onActivityVisible(visible: Boolean) {
        activityVisible = visible
        ensureListening()
    }

    fun setContinuous(on: Boolean) {
        continuous = on
        ensureListening()
    }

    /** Orb tapped: listen for the next sentence without needing the wake word. */
    fun onMicPressed() {
        if (speaker.speaking) { speaker.stop(); stt?.resume() }
        followUpUntil = System.currentTimeMillis() + 15_000
        ensureListening()
        status("Boliye…")
        ui?.onEmotion(Emotion.HAPPY)
    }

    fun restartMic() { stt?.stop(); stt = null; ensureListening() }

    /** Speak a reply that starts with an [emotion] tag. The mic is paused meanwhile so Ultron doesn't hear itself. */
    /** [expressive]: a conversation reply from the brain, spoken with full emotion (slower, richer voice). */
    private fun speak(reply: String, expressive: Boolean = false, after: (() -> Unit)? = null) {
        val (emo, text) = Emotion.split(reply)
        if (text.isBlank()) { after?.invoke(); return }
        ui?.onEmotion(emo)
        log("Ultron", Emotion.plain(text))
        status("Bol raha hoon…")
        stt?.pause()
        setMode(UltronHudView.Mode.SPEAKING)
        speaker.speak(text, emo, expressive) {
            if (!busy) restMode()
            after?.invoke()
            // No open "follow-up" window: the next command needs "Ultron" again.
            // Only an open question from Ultron (message text, "bhej doon?") is answered without it, for a short time.
            main.removeCallbacks(expirePending)
            if (pending != Pending.NONE && pending != Pending.CALL_ANSWER) main.postDelayed(expirePending, 25_000)
            if (!busy) stt?.resume()
            if (pending == Pending.NONE && !busy) idleStatus()
        }
    }

    private fun silentDone(note: String) {
        status("✓ $note")
        main.postDelayed({ if (!busy && !speaker.speaking && lastStatus == "✓ $note") idleStatus() }, 2000)
    }

    // ======================= Understanding =======================

    /**
     * Finds "Ultron" anywhere in the sentence and returns the command without it, "" if only the name was said,
     * or null if "Ultron" wasn't said. "Ultron, Instagram kholo" and "Instagram kholo Ultron" both give "Instagram kholo".
     */
    private fun afterWakeWord(raw: String): String? = WakeWord.find(raw)

    /** Nobody answered Ultron's question: drop it so later speech without "Ultron" is ignored again. */
    private val expirePending = Runnable {
        if (pending != Pending.NONE && pending != Pending.CALL_ANSWER && !busy && !speaker.speaking &&
            !(pending == Pending.MSG_TEXT && dictation.isNotEmpty())) {
            pending = Pending.NONE
            dictation.clear()
            followUpUntil = 0
            idleStatus()
        }
    }

    /** Text coming from the microphone. */
    private fun onHeard(raw: String) {
        if (busy || speaker.speaking) return
        val text = raw.trim()
        if (text.isEmpty()) return

        if (pending == Pending.MSG_TEXT) { // collect the whole message, even with pauses
            if (dictation.isNotEmpty()) dictation.append(' ')
            dictation.append(text)
            status("✍ $dictation")
            main.removeCallbacks(finishDictation); main.postDelayed(finishDictation, 2500)
            return
        }

        val needWake = pending == Pending.NONE && prefs.wakeWordRequired && System.currentTimeMillis() > followUpUntil
        if (needWake) {
            val rest = afterWakeWord(text)
            if (rest == null) {
                if (autoScrollSec > 0 && isStop(norm(text), text)) { stopAutoScroll(); silentDone("Auto-scroll band") }
                else {
                    // Show what was heard, so it's clear Ultron is listening and just waits for its name.
                    val note = "Suna: \"${text.take(60)}\" — pehle 'Ultron' boliye"
                    status(note)
                    main.postDelayed({ if (!busy && !speaker.speaking && pending == Pending.NONE && lastStatus == note) idleStatus() }, 4000)
                }
                return
            }
            if (rest.isEmpty()) {
                log("Aap", text)
                // Just "Ultron": answer and listen to the next sentence (10 s) without needing the name again.
                speak("[happy] Haan ${callName()}, boliye?".replace("  ", " ").replace(" ,", ",")) {
                    followUpUntil = System.currentTimeMillis() + 10_000
                }
                return
            }
            handleText(rest, fromVoice = true)
            return
        }
        // Strip a leading wake word even when it's not required ("Ultron, Instagram kholo")
        handleText(afterWakeWord(text)?.takeIf { it.isNotEmpty() } ?: text, fromVoice = true)
    }

    /** Text from the mic (after the wake word) or typed in the app. */
    fun handleText(raw: String, fromVoice: Boolean) {
        val text = raw.trim()
        if (text.isEmpty()) return
        log("Aap", text)
        if (pending != Pending.NONE) { handlePending(text); return }
        followUpUntil = 0
        if (tryLocal(text)) return
        askBrain(text)
    }

    private fun askBrain(text: String) {
        busy = true
        stt?.pause()
        status("Soch raha hoon…")
        setMode(UltronHudView.Mode.THINKING)
        ui?.onEmotion(Emotion.CALM)
        io.execute {
            if (Backend.url.isBlank()) Backend.refresh() // first run / server address just published
            val reply = try { brain.ask(text) } catch (t: Throwable) { "[sad] Kuch gadbad ho gayi: ${t.message?.take(60)}" }
            main.post {
                busy = false
                if (reply.isBlank()) { if (!speaker.speaking) { stt?.resume(); idleStatus(); restMode() } }
                else speak(reply, expressive = true)
            }
        }
    }

    // ---------- keyword matching that works for Roman Hinglish and Devanagari ----------

    private fun norm(s: String) = TextNorm.norm(s)

    private fun fold(s: String) = s.replace("ee", "i").replace("oo", "u").replace("aa", "a").replace('w', 'v')
        .replace('z', 'j').replace("ph", "f").replace('q', 'k').replace(Regex("(.)\\1"), "$1")

    private val vowels = "aeiou"
    private val keyCache = HashMap<String, Regex>()

    /** "agli" also matches "agali" (how Devanagari "अगली" transliterates). */
    private fun keyRegex(k: String): Regex = keyCache.getOrPut(k) {
        val f = fold(k)
        val sb = StringBuilder("(^| )")
        for (i in f.indices) {
            sb.append(Regex.escape(f[i].toString()))
            val c = f[i]; val nx = f.getOrNull(i + 1)
            if (nx != null && c != ' ' && nx != ' ' && c !in vowels && nx !in vowels && c !in "hy" ) sb.append("a?")
            if ((nx == null || nx == ' ') && c !in vowels) sb.append("a?")
        }
        sb.append("( |$)")
        Regex(sb.toString())
    }

    private fun has(n: String, r: String, vararg keys: String): Boolean {
        val fn = fold(n)
        return keys.any { k -> if (TextNorm.hasDevanagari(k)) r.contains(k) else keyRegex(k).containsMatchIn(fn) }
    }

    private fun isStop(n: String, r: String) =
        has(n, r, "stop", "ruko", "ruk jao", "bas", "band karo", "band kar do", "रुको", "रुक जाओ", "बस", "बंद करो", "बंद")

    private val filler = setOf(
        "ko", "ke", "ka", "ki", "pe", "par", "se", "karo", "kar", "do", "de", "dena", "lagao", "laga", "lagado", "please",
        "plz", "zara", "jara", "ek", "mujhe", "mera", "meri", "mere", "number", "app", "abhi", "jaldi", "the", "to", "a",
        "kholo", "khol", "open", "start", "launch", "chalu", "call", "phone", "dial", "message", "msg", "sms", "send",
        "bhejo", "bhej", "text", "whatsapp", "whats", "pr", "hey", "ok", "okay", "ultron", "yaar", "bhai", "ji", "voice", "video"
    )
    private val devFiller = setOf(
        "कॉल", "फोन", "फ़ोन", "मैसेज", "मेसेज", "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप", "एसएमएस", "खोलो", "खोल", "ओपन", "करो", "कर", "दो",
        "दे", "देना", "को", "के", "की", "का", "पे", "पर", "से", "लगाओ", "लगा", "भेजो", "भेज", "अल्ट्रॉन", "ज़रा", "जरा", "प्लीज", "ऐप",
        "एप", "मेरा", "मेरी", "मुझे", "एक", "अभी", "वीडियो", "वॉइस", "नंबर", "जल्दी", "यार", "भाई", "जी", "चालू", "स्टार्ट"
    )
    private val openFiller = setOf(
        "kholo", "khol", "open", "start", "launch", "chalu", "karo", "kar", "do", "de", "dena", "app", "zara", "jara",
        "please", "plz", "ko", "ultron", "hey", "ok", "yaar", "bhai", "ji", "the", "to", "a", "mera", "meri", "abhi", "jaldi"
    )

    /** Removes command words, leaving the name: "राहुल को कॉल करो" -> "rahula". */
    private fun nameFrom(raw: String, set: Set<String> = filler): String {
        val cleaned = raw.split(Regex("\\s+")).filter { it !in devFiller }.joinToString(" ")
        return norm(cleaned).split(" ").filter { tok -> tok.isNotEmpty() && set.none { f -> keyRegex(f).matches(fold(tok)) || fold(tok) == fold(f) } }
            .joinToString(" ").trim()
    }

    private val numberWords = mapOf(
        "zero" to '0', "shunya" to '0', "शून्य" to '0', "जीरो" to '0', "ज़ीरो" to '0',
        "one" to '1', "ek" to '1', "एक" to '1', "two" to '2', "do" to '2', "दो" to '2',
        "three" to '3', "teen" to '3', "तीन" to '3', "four" to '4', "char" to '4', "चार" to '4',
        "five" to '5', "paanch" to '5', "panch" to '5', "पांच" to '5', "पाँच" to '5',
        "six" to '6', "chhah" to '6', "chhe" to '6', "छह" to '6', "छः" to '6', "छे" to '6',
        "seven" to '7', "saat" to '7', "सात" to '7', "eight" to '8', "aath" to '8', "आठ" to '8',
        "nine" to '9', "nau" to '9', "नौ" to '9'
    )

    /** Spoken digits ("नौ आठ सात ...") -> "987..." when at least 5 come in a row. */
    private fun spokenDigits(raw: String): String {
        val direct = raw.filter { it.isDigit() }
        if (direct.length >= 3) return direct
        var best = ""; val cur = StringBuilder()
        for (t in raw.lowercase().split(Regex("\\s+"))) {
            val d = numberWords[t] ?: t.singleOrNull()?.takeIf { it.isDigit() }
            if (d != null) cur.append(d) else { if (cur.length > best.length) best = cur.toString(); cur.clear() }
        }
        if (cur.length > best.length) best = cur.toString()
        return if (best.length >= 5) best else ""
    }

    private fun pct(n: String, r: String): Int? =
        Regex("(\\d{1,3})").find(r)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
            ?: if (has(n, r, "full", "poora", "pura", "max", "फुल", "पूरा")) 100 else null

    private val upWords = arrayOf("badhao", "badha", "badha do", "up", "tez", "jyada", "zyada", "high", "increase", "बढ़ाओ", "बढ़ा", "तेज", "ज्यादा", "ज़्यादा")
    private val downWords = arrayOf("kam", "down", "dheere", "dheemi", "low", "ghatao", "decrease", "कम", "धीमी", "घटाओ")
    private val onWords = arrayOf("on", "chalu", "start", "jalao", "enable", "ऑन", "चालू", "जलाओ")
    private val offWords = arrayOf("off", "band", "bujhao", "bujha", "disable", "ऑफ", "बंद", "बुझाओ")

    /** Fast, offline handling of common commands. Returns true if handled. */
    private fun tryLocal(text: String): Boolean {
        val n = norm(text)
        val r = text
        val acc = UltronAccessibilityService.instance
        val words = n.split(" ").size

        if (has(n, r, "nayi baat", "new chat", "reset", "नई बात")) {
            brain.reset(); speak("[happy] Theek hai, nayi shuruaat karte hain!"); return true
        }

        // --- calls in progress
        if (has(n, r, "call utha", "call uthao", "call utha lo", "phone utha", "phone uthao", "answer", "pick up", "कॉल उठा", "फोन उठा", "उठाओ")) {
            answerIncoming(); return true
        }
        if (has(n, r, "call kaat", "call kato", "call kaat do", "phone kaat", "call cut", "call band", "phone rakh", "kaat do", "कॉल काट", "फोन काट", "काट दो", "फोन रख")) {
            rejectIncoming(); return true
        }

        // --- reels, stories, scrolling
        val pageScroll = has(n, r, "scroll") && has(n, r, "niche", "neeche", "down", "upar", "up", "नीचे", "ऊपर")
        if (pageScroll) {
            if (acc == null) { needAccessibility(); return true }
            acc.swipeDir(if (has(n, r, "upar", "up", "ऊपर")) "down" else "up", long = false)
            silentDone("Scroll"); return true
        }
        if (has(n, r, "story", "stories", "स्टोरी")) {
            if (acc == null) { needAccessibility(); return true }
            if (has(n, r, "pichli", "pichla", "previous", "peeche", "पिछली")) acc.tapAt(0.1f, 0.5f) else acc.tapAt(0.92f, 0.5f)
            silentDone("Story"); return true
        }
        if (has(n, r, "swipe", "स्वाइप")) {
            if (acc == null) { needAccessibility(); return true }
            acc.swipeDir(when {
                has(n, r, "left", "baayen", "बाएं", "लेफ्ट") -> "left"
                has(n, r, "right", "daayen", "दाएं", "राइट") -> "right"
                has(n, r, "down", "niche", "नीचे") -> "down"
                else -> "up"
            }); silentDone("Swipe"); return true
        }
        val stepWord = has(n, r, "next", "agli", "agla", "pichli", "pichla", "previous", "scroll", "skip", "change", "badlo", "अगली", "अगला", "पिछली")
        val songWord = has(n, r, "gaana", "gana", "song", "music", "gaane", "गाना", "गाने", "म्यूजिक", "सॉन्ग")
        val reelWord = !songWord && (has(n, r, "reel", "reels", "scroll", "shorts", "रील", "रील्स", "स्क्रॉल") ||
                (has(n, r, "video", "short", "वीडियो") && stepWord))
        if (reelWord || (autoScrollSec > 0 && isStop(n, r))) {
            if (acc == null) { needAccessibility(); return true }
            when {
                isStop(n, r) -> { stopAutoScroll(); speak("[calm] Auto scroll band kar diya.") }
                has(n, r, "auto", "lagatar", "chalate raho", "automatic", "ऑटो", "अपने आप", "लगातार") -> {
                    val sec = Regex("(\\d+)").find(r)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(3, 120) ?: 10
                    startAutoScroll(sec)
                    speak("[excited] Har $sec second mein agli reel! Rokna ho to bolo stop.")
                }
                has(n, r, "pichli", "pichla", "previous", "peeche", "upar", "back", "पिछली", "पीछे") -> { acc.swipe(false); silentDone("Pichli reel") }
                has(n, r, "like", "लाइक") -> { acc.doubleTap(); silentDone("Like ❤") }
                else -> { acc.swipe(true); silentDone("Agli reel") }
            }
            return true
        }
        if (has(n, r, "like karo", "like kar do", "like it", "लाइक करो", "लाइक कर दो")) {
            if (acc == null) needAccessibility() else { acc.doubleTap(); silentDone("Like ❤") }
            return true
        }

        // --- media
        if (songWord || has(n, r, "pause", "पॉज")) {
            when {
                has(n, r, "agla", "next", "badlo", "change", "skip", "अगला") -> { actions.media("next"); silentDone("Agla gaana") }
                has(n, r, "pichla", "previous", "पिछला") -> { actions.media("previous"); silentDone("Pichla gaana") }
                has(n, r, "roko", "ruko", "pause", "band", "stop", "रोको", "बंद", "पॉज") -> { actions.media("pause"); silentDone("Pause") }
                has(n, r, "chalao", "play", "bajao", "shuru", "chala", "चलाओ", "बजाओ") && words <= 3 -> { actions.media("play"); silentDone("Play") }
                else -> return false // "Arijit ke gaane chalao" → the AI plays it on YouTube
            }
            return true
        }
        if (n == "next" || (has(n, r, "next", "agli", "agla", "skip", "अगली", "अगला") && words <= 2)) {
            if (acc == null) { needAccessibility(); return true }
            acc.swipe(true); silentDone("Next"); return true
        }

        // --- system navigation
        if (words <= 5) {
            when {
                has(n, r, "screenshot", "screen shot", "स्क्रीनशॉट") -> {
                    if (acc == null) needAccessibility() else { acc.screenshot(); silentDone("Screenshot") }; return true
                }
                has(n, r, "lock", "लॉक") && has(n, r, "phone", "screen", "mobile", "karo", "kar do", "फोन", "स्क्रीन", "करो") -> {
                    if (acc == null) needAccessibility() else acc.lockScreen(); return true
                }
                has(n, r, "power menu", "power button", "switch off", "restart", "पावर") -> {
                    if (acc == null) needAccessibility() else { acc.powerDialog(); silentDone("Power menu") }; return true
                }
                has(n, r, "recent", "recent apps", "रीसेंट") -> {
                    if (acc == null) needAccessibility() else { acc.recents(); silentDone("Recent apps") }; return true
                }
                has(n, r, "quick settings", "क्विक सेटिंग") -> {
                    if (acc == null) needAccessibility() else { acc.quickSettings(); silentDone("Quick settings") }; return true
                }
                has(n, r, "split screen", "स्प्लिट") -> {
                    if (acc == null) needAccessibility() else { acc.splitScreen(); silentDone("Split screen") }; return true
                }
                has(n, r, "notification", "notifications", "नोटिफिकेशन") && has(n, r, "kholo", "dikhao", "open", "panel", "खोलो", "दिखाओ") -> {
                    if (acc == null) needAccessibility() else { acc.notifications(); silentDone("Notifications") }; return true
                }
                has(n, r, "back jao", "go back", "peeche jao", "wapas jao", "wapas", "back", "वापस", "पीछे जाओ") -> {
                    if (acc == null) needAccessibility() else { acc.back(); silentDone("Back") }; return true
                }
                n == "home" || has(n, r, "home jao", "home screen", "go home", "home pe jao", "home par jao", "होम") -> {
                    if (acc == null) needAccessibility() else { acc.home(); silentDone("Home") }; return true
                }
            }
        }

        // --- read notifications aloud
        if (has(n, r, "notification", "notifications", "नोटिफिकेशन") ||
            (has(n, r, "message", "messages", "मैसेज") && has(n, r, "padho", "sunao", "aaye", "aya", "kya", "पढ़ो", "सुनाओ", "आए", "आया"))) {
            speak(notificationsSpeech(if (has(n, r, "whatsapp", "व्हाट्सएप")) "whatsapp" else null)); return true
        }

        // --- torch
        if (has(n, r, "torch", "flashlight", "flash light", "टॉर्च", "फ्लैशलाइट")) {
            val off = has(n, r, *offWords)
            actions.torch(!off)
            speak(if (off) "[calm] Torch band." else "[happy] Torch on kar di!")
            return true
        }

        // --- volume
        if (has(n, r, "volume", "awaaz", "aawaz", "awaz", "आवाज़", "आवाज", "वॉल्यूम")) {
            val p = pct(n, r)
            when {
                has(n, r, "mute", "म्यूट") || (has(n, r, *offWords) && !has(n, r, *onWords)) -> actions.volume(0)
                p != null -> actions.volumePercent(p)
                has(n, r, *downWords) -> actions.volume(-1)
                has(n, r, *upWords) -> actions.volume(1)
                else -> return false
            }
            silentDone("Volume"); return true
        }

        // --- brightness
        if (has(n, r, "brightness", "roshni", "light", "ब्राइटनेस", "रोशनी", "लाइट")) {
            val p = pct(n, r)
            val res = when {
                has(n, r, "auto", "ऑटो") -> actions.autoBrightness(!has(n, r, *offWords))
                p != null -> actions.brightness(p)
                has(n, r, *downWords) -> actions.brightness(null, -25)
                has(n, r, *upWords) -> actions.brightness(null, 25)
                else -> return false
            }
            if (res.startsWith("NEED")) speak("[caring] Ek baar Ultron ko 'system settings badalne' ki permission de dijiye, screen khol di hai.")
            else silentDone("Brightness")
            return true
        }

        // --- connectivity toggles
        val toggleWhat = when {
            has(n, r, "wifi", "wi fi", "वाईफाई", "वाई फाई") -> "wifi"
            has(n, r, "bluetooth", "ब्लूटूथ") -> "bluetooth"
            has(n, r, "mobile data", "data", "internet", "डेटा", "इंटरनेट") -> "mobile_data"
            has(n, r, "hotspot", "हॉटस्पॉट") -> "hotspot"
            has(n, r, "location", "gps", "लोकेशन") -> "location"
            has(n, r, "airplane", "aeroplane", "flight mode", "एयरप्लेन", "फ्लाइट") -> "airplane"
            has(n, r, "nfc") -> "nfc"
            else -> null
        }
        if (toggleWhat != null && words <= 6) {
            val on = if (has(n, r, *offWords)) false else if (has(n, r, *onWords)) true else null
            actions.toggle(toggleWhat, on)
            speak("[calm] ${toggleWhat.replace('_', ' ')} ${if (on == true) "on" else if (on == false) "off" else "settings khol"} kar raha hoon.")
            return true
        }

        // --- sound modes
        if (has(n, r, "silent", "साइलेंट")) { speakRes(actions.ringer("silent"), "[calm] Phone silent par."); return true }
        if (has(n, r, "vibrate", "vibration", "वाइब्रेट")) { speakRes(actions.ringer("vibrate"), "[calm] Vibrate mode on."); return true }
        if (has(n, r, "ringer", "normal mode", "general mode", "रिंगर") ) { speakRes(actions.ringer("normal"), "[happy] Ringer wapas on."); return true }
        if (has(n, r, "dnd", "do not disturb", "डीएनडी")) {
            val off = has(n, r, *offWords)
            speakRes(actions.dnd(!off), if (off) "[calm] Do not disturb band." else "[calm] Do not disturb on, ab koi pareshaan nahi karega.")
            return true
        }
        if (has(n, r, "rotate", "rotation", "रोटेट")) {
            val off = has(n, r, *offWords)
            speakRes(actions.autoRotate(!off), "[calm] Auto rotate ${if (off) "off" else "on"}.")
            return true
        }

        // --- info
        if (has(n, r, "battery", "बैटरी", "charge", "चार्ज") && words <= 6) {
            val b = actions.battery().removePrefix("OK: battery ")
            speak("[calm] Battery $b hai."); return true
        }
        if (words <= 6 && has(n, r, "time", "kitne baje", "samay", "टाइम", "समय", "कितने बजे")) {
            speak("[calm] Abhi " + SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date()) + " ho rahe hain."); return true
        }
        if (words <= 6 && has(n, r, "date", "tarikh", "aaj kya din", "तारीख", "डेट")) {
            speak("[calm] Aaj " + SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(Date()) + " hai."); return true
        }

        // --- camera
        if (has(n, r, "photo", "selfie", "camera", "pic", "picture", "फोटो", "सेल्फी", "कैमरा")) {
            val selfie = has(n, r, "selfie", "front", "सेल्फी")
            val capture = has(n, r, "khicho", "kheecho", "khinch", "lo", "click", "le lo", "खींचो", "लो", "क्लिक") || selfie
            actions.camera(selfie, capture)
            speak(if (capture) "[excited] Smile please! Teen second mein photo." else "[happy] Camera khol diya."); return true
        }

        // --- notes
        Regex("^(note karo|note kar lo|yaad rakhna|yaad rakho|likh lo|नोट करो|याद रखना)\\s+(.+)$", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            saveNote(m.groupValues[2]); speak("[happy] Note kar liya!"); return true
        }
        if (has(n, r, "notes", "mere notes", "नोट्स") && has(n, r, "sunao", "padho", "batao", "सुनाओ", "पढ़ो", "बताओ")) {
            val notes = prefs.notes.lines().filter { it.isNotBlank() }.takeLast(5)
            speak(if (notes.isEmpty()) "[calm] Abhi koi note nahi hai." else "[calm] Aapke notes: " + notes.joinToString(". ")); return true
        }

        // --- WhatsApp voice/video call
        if (has(n, r, "whatsapp", "व्हाट्सएप", "व्हाट्सऐप") && has(n, r, "call", "कॉल") && !has(n, r, "message", "मैसेज")) {
            val video = has(n, r, "video", "वीडियो")
            val who = nameFrom(r)
            if (who.isEmpty()) return false
            val res = actions.whatsAppCall(who, video)
            if (res.startsWith("OK")) speak("[happy] WhatsApp par ${if (video) "video" else "voice"} call laga raha hoon.")
            else speak("[sad] ${res.substringAfter(": ")}.")
            return true
        }

        // --- messages
        val msgWord = has(n, r, "message", "msg", "sms", "whatsapp", "messej", "massage", "मैसेज", "मेसेज", "व्हाट्सएप", "व्हाट्सऐप", "संदेश", "एसएमएस")
        val openWord = has(n, r, "open", "kholo", "khol do", "khol", "chalu karo", "launch", "start karo", "खोलो", "ओपन", "खोल")
        val explicitMsg = has(n, r, "message", "msg", "sms", "bhejo", "bhej", "send", "मैसेज", "मेसेज", "भेजो", "भेज")
        if (!(openWord && !explicitMsg) &&
            (msgWord && has(n, r, "bhejo", "bhej", "send", "karo", "kar", "likho", "bhejna", "भेजो", "भेज", "करो", "कर") || has(n, r, "message bhejo", "msg bhejo", "मैसेज भेजो"))
        ) {
            msgApp = when {
                has(n, r, "whatsapp", "whats app", "व्हाट्सएप", "व्हाट्सऐप") -> "whatsapp"
                has(n, r, "sms", "एसएमएस") -> "sms"
                else -> prefs.defaultMsgApp
            }
            // "Rahul ko message bhejo ki main late aaunga"
            val split = Regex("\\s(ki|ke|that|bolo|likho|कि|की|बोलो|लिखो)\\s", RegexOption.IGNORE_CASE).find(r)
            val head = if (split != null) r.substring(0, split.range.first) else r
            val body = split?.let { r.substring(it.range.last + 1).trim() } ?: ""
            startMessage(spokenDigits(head).ifEmpty { nameFrom(head) }, body)
            return true
        }

        // --- calls
        if (has(n, r, "call", "phone lagao", "phone karo", "phone laga", "dial", "कॉल", "फोन लगाओ", "फोन करो", "फ़ोन लगाओ")) {
            val digits = spokenDigits(r)
            val who = nameFrom(r)
            if (who.isEmpty() && digits.isEmpty()) { pending = Pending.CALL_WHO; speak("[calm] Kisko call lagaun?") }
            else doCall(digits.ifEmpty { who })
            return true
        }

        // --- open app
        if (openWord) {
            val name = nameFrom(r, openFiller)
            if (name.isEmpty()) return false
            val appEntry = actions.findApp(name) ?: return false // let the AI figure it out
            actions.openApp(appEntry.label)
            speak("[happy] ${appEntry.label} khol raha hoon.")
            return true
        }

        // --- typing on screen: "type karo hello world" / "likho hello"
        Regex("^(type karo|type kar do|type|likho|लिखो|टाइप करो)\\s+(.+)$", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            if (acc == null) { needAccessibility(); return true }
            if (acc.typeText(m.groupValues[2])) silentDone("Type kar diya") else speak("[sad] Screen par koi text box nahi mila.")
            return true
        }
        return false
    }

    private fun speakRes(res: String, okSpeech: String) {
        when {
            res.startsWith("OK") -> speak(okSpeech)
            res.startsWith("NEED") -> speak("[caring] Iske liye ek baar permission deni hogi, maine screen khol di hai. Ultron ko allow kar dijiye.")
            else -> speak("[sad] Ye nahi ho paaya.")
        }
    }

    private fun needAccessibility() =
        speak("[caring] Iske liye Ultron ki Accessibility permission on karni hogi. App mein Accessibility button dabaiye.")

    private fun startAutoScroll(sec: Int) {
        main.removeCallbacks(autoScroll)
        autoScrollSec = sec
        main.postDelayed(autoScroll, sec * 1000L)
    }

    private fun stopAutoScroll() {
        autoScrollSec = 0
        main.removeCallbacks(autoScroll)
    }

    private fun saveNote(t: String) {
        val stamp = SimpleDateFormat("d MMM h:mm a", Locale.ENGLISH).format(Date())
        prefs.notes = (prefs.notes + "\n$stamp — $t").trim().lines().takeLast(50).joinToString("\n")
    }

    private fun notificationsSpeech(filter: String?): String {
        if (!UltronNotificationListener.connected)
            return "[caring] Notifications padhne ke liye Ultron ko Notification access dena hoga. App mein Notifications button dabaiye."
        val items = UltronNotificationListener.recent(filter, 5)
        if (items.isEmpty()) return "[happy] Koi naya notification nahi hai."
        return "[calm] " + items.joinToString(". ") { "${it.app} par ${it.title}: ${it.text.take(100)}" }
    }

    // ======================= Incoming calls & messages =======================

    private var savedRingVolume = -1
    private var callRepeats = 0

    /** The ringtone is turned down while Ultron says who is calling, so the name can be heard. */
    private fun quietRing(on: Boolean) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        try {
            if (on) {
                if (savedRingVolume >= 0) return
                val cur = am.getStreamVolume(android.media.AudioManager.STREAM_RING)
                if (cur <= 1) return
                savedRingVolume = cur
                am.setStreamVolume(android.media.AudioManager.STREAM_RING, maxOf(1, cur / 4), 0)
            } else if (savedRingVolume >= 0) {
                am.setStreamVolume(android.media.AudioManager.STREAM_RING, savedRingVolume, 0)
                savedRingVolume = -1
            }
        } catch (_: Exception) { savedRingVolume = -1 }
    }

    private val repeatCall = Runnable {
        if (pending == Pending.CALL_ANSWER && callRepeats < 2) sayIncoming()
    }
    private var callerName = ""

    private fun sayIncoming() {
        callRepeats++
        quietRing(true)
        speak("[excited] $callerName ka ${if (callerIsWhatsApp) "WhatsApp " else ""}call aa raha hai. Uthaun?") {
            quietRing(false)
            // say it once more if nobody answered (the ringtone may have drowned it)
            if (pending == Pending.CALL_ANSWER) { main.removeCallbacks(repeatCall); main.postDelayed(repeatCall, 7000) }
        }
    }

    /**
     * A call is ringing. [fromPhone] = seen by the phone system (SIM calls); otherwise from the dialer/WhatsApp
     * notification. SIM calls are taken from the phone system when it's allowed, so they aren't announced twice.
     */
    fun onIncomingCall(name: String, whatsApp: Boolean, fromPhone: Boolean = false) {
        if (!initialized || !prefs.announce) return
        if (!fromPhone && !whatsApp && CallWatcher.canWatch(app)) return
        if (pending == Pending.CALL_ANSWER) return
        // A ringing call matters more than whatever Ultron was doing.
        if (speaker.speaking) speaker.stop()
        main.removeCallbacks(expirePending); main.removeCallbacks(finishDictation); dictation.clear()
        callerIsWhatsApp = whatsApp
        callerName = name
        callRepeats = 0
        pending = Pending.CALL_ANSWER
        ensureListening()
        sayIncoming()
        main.postDelayed({ if (pending == Pending.CALL_ANSWER) { pending = Pending.NONE; quietRing(false); idleStatus() } }, 40_000)
    }

    /** The call was answered or ended (by hand or by Ultron): stop announcing and give the ringtone its volume back. */
    fun onCallEnded() {
        if (!initialized) return
        main.removeCallbacks(repeatCall)
        quietRing(false)
        if (pending == Pending.CALL_ANSWER) {
            pending = Pending.NONE
            if (speaker.speaking) speaker.stop()
            stt?.resume()
            restMode()
            idleStatus()
        }
    }

    private fun answerIncoming() {
        pending = Pending.NONE
        main.removeCallbacks(repeatCall); quietRing(false)
        if (callerIsWhatsApp) {
            UltronAccessibilityService.instance?.tapLabelsSoon(listOf("Answer", "Accept", "उत्तर दें", "स्वीकार करें"))
            UltronAccessibilityService.instance?.speakerOnSoon() // answered hands-free, so talk on speaker
            status("Call utha raha hoon"); return
        }
        val res = actions.answerCall()
        if (!res.startsWith("OK")) speak("[sad] Call nahi utha paaya, khud utha lijiye.")
        else { status("Call utha liya"); UltronAccessibilityService.instance?.speakerOnSoon() }
    }

    private fun rejectIncoming() {
        pending = Pending.NONE
        main.removeCallbacks(repeatCall); quietRing(false)
        if (callerIsWhatsApp) {
            UltronAccessibilityService.instance?.tapLabelsSoon(listOf("Decline", "Reject", "अस्वीकार करें"))
            callerIsWhatsApp = false
            return
        }
        val res = actions.endCall()
        if (res.startsWith("OK")) silentDone("Call kaat di") else speak("[sad] Call nahi kati.")
    }

    fun onNewMessage(app: String, title: String, text: String) {
        if (!initialized || !prefs.announce || !continuous || busy || speaker.speaking || pending != Pending.NONE) return
        speak("[calm] $title ka $app message: ${text.take(140)}")
    }

    // ======================= Calls =======================

    private fun doCall(who: String) {
        val res = actions.call(who)
        if (res.startsWith("OK")) {
            val name = actions.resolveNumber(who)?.first ?: who
            speak("[happy] $name ko call laga raha hoon.")
        } else speak("[sad] ${res.substringAfter(": ")}. Naam dobara boliye.")
    }

    // ======================= Messages =======================

    private fun startMessage(who: String, body: String) {
        msgText = body
        if (who.isEmpty()) { pending = Pending.MSG_WHO; speak("[calm] Kisko message bhejna hai?"); return }
        if (!setRecipient(who)) { pending = Pending.MSG_WHO; speak("[sad] '$who' naam ka contact nahi mila. Naam dobara boliye."); return }
        askForTextOrConfirm()
    }

    private fun setRecipient(who: String): Boolean {
        val digits = spokenDigits(who)
        if (digits.length >= 6) { msgNumber = digits; msgName = digits; return true }
        val c = actions.findContact(who) ?: return false
        msgNumber = c.number; msgName = c.name
        return true
    }

    private fun askForTextOrConfirm() {
        dictation.clear()
        if (msgText.isBlank()) {
            pending = Pending.MSG_TEXT
            speak("[happy] $msgName ko kya message bhejna hai? Boliye.")
        } else if (prefs.confirmBeforeSend) {
            pending = Pending.MSG_CONFIRM
            speak("[calm] $msgName ko ${if (msgApp == "sms") "SMS" else "WhatsApp"}: \"$msgText\". Bhej doon?")
        } else sendNow()
    }

    private val yesWords = arrayOf("haan", "han", "ha", "yes", "bhej do", "bhejo", "send", "ok", "okay", "theek hai", "kar do", "utha lo", "uthao",
        "हाँ", "हां", "हा", "भेज दो", "भेजो", "ठीक है", "ओके", "उठाओ", "उठा लो", "कर दो")
    private val noWords = arrayOf("nahi", "no", "nahin", "mat", "cancel", "rehne do", "chhodo", "chodo", "kaat do", "नहीं", "मत", "रहने दो", "छोड़ो", "कैंसल", "काट दो")

    private fun handlePending(text: String) {
        val n = norm(text)
        val words = n.split(" ").size
        if (has(n, text, "cancel", "rehne do", "chhodo", "chodo", "mat bhejo", "nahi bhejna", "रहने दो", "छोड़ो", "कैंसल", "मत भेजो") ||
            (pending != Pending.MSG_TEXT && pending != Pending.CALL_ANSWER && words <= 2 && has(n, text, *noWords))
        ) {
            pending = Pending.NONE; dictation.clear()
            speak("[calm] Theek hai, cancel kar diya."); return
        }
        when (pending) {
            Pending.CALL_ANSWER -> {
                if (has(n, text, *noWords)) rejectIncoming()
                else if (has(n, text, *yesWords)) answerIncoming()
                // anything else: keep waiting (it may be the ringtone)
            }
            Pending.CALL_WHO -> { pending = Pending.NONE; doCall(spokenDigits(text).ifEmpty { nameFrom(text).ifEmpty { text } }) }
            Pending.MSG_WHO -> {
                val who = spokenDigits(text).ifEmpty { nameFrom(text).ifEmpty { text } }
                if (setRecipient(who)) askForTextOrConfirm()
                else speak("[sad] '$who' bhi nahi mila. Ek baar aur boliye, ya cancel boliye.")
            }
            Pending.MSG_TEXT -> { msgText = text; askForTextOrConfirm() }
            Pending.MSG_CONFIRM -> when {
                has(n, text, "badlo", "change", "dobara", "edit", "बदलो", "दोबारा") -> {
                    pending = Pending.MSG_TEXT; dictation.clear(); speak("[calm] Theek hai, naya message boliye.")
                }
                has(n, text, *yesWords) -> sendNow()
                else -> speak("[calm] Haan bolo to bhej dunga, nahi bolo to cancel.")
            }
            Pending.NONE -> {}
        }
    }

    private fun sendNow() {
        pending = Pending.NONE
        val number = msgNumber ?: return speak("[sad] Number nahi mila.")
        val wa = msgApp == "whatsapp" && (actions.isInstalled("com.whatsapp") || actions.isInstalled("com.whatsapp.w4b"))
        if (wa) {
            if (actions.sendWhatsApp(number, msgText)) {
                if (UltronAccessibilityService.instance == null)
                    speak("[calm] WhatsApp mein message type kar diya. Accessibility on nahi hai, isliye Send aap dabaiye.")
                else status("WhatsApp par bhej raha hoon…")
            } else speak("[sad] WhatsApp nahi khul paaya.")
        } else {
            if (actions.sendSms(number, msgText)) speak("[happy] Ho gaya! $msgName ko SMS bhej diya.")
            else speak("[sad] SMS nahi ja paaya.")
        }
    }

    fun onWhatsAppSendFailed() = speak("[calm] WhatsApp mein message type kar diya hai, bas Send button daba dijiye.")
    fun onWhatsAppSent() = speak("[happy] Ho gaya! $msgName ko WhatsApp par message bhej diya.")

    // ======================= Tools for the AI brain =======================

    /** Runs on the brain's background thread. Phone actions are thread-safe; state changes hop to main. */
    private fun runTool(name: String, input: Map<String, Any?>): ToolOutcome {
        fun s(k: String) = input[k]?.toString()?.trim().orEmpty()
        fun i(k: String) = (input[k] as? Number)?.toInt() ?: input[k]?.toString()?.toIntOrNull()
        val acc = UltronAccessibilityService.instance
        val noAcc = ToolOutcome("ERROR: accessibility permission is off. Ask the user to turn on Ultron in Accessibility settings.")
        fun onMain(block: () -> Unit) = main.post(block)
        // Compact tools that group several actions
        if (name == "phone_info") return when (s("what")) {
            "recent_calls" -> runTool("recent_calls", input)
            "contact_number" -> runTool("contact_number", input)
            else -> runTool("read_notifications", mapOf("app" to input["name"]))
        }
        if (name == "open") {
            val q = s("query")
            return when (s("where")) {
                "youtube" -> runTool("play_youtube", mapOf("query" to q))
                "play_store" -> runTool("play_store", mapOf("query" to q))
                "maps" -> runTool("navigate", mapOf("destination" to q))
                "website" -> runTool("open_url", mapOf("url" to q))
                else -> runTool("google_search", mapOf("query" to q))
            }
        }
        return when (name) {
            "make_call" -> ToolOutcome(actions.call(s("contact")))
            "send_message" -> {
                val who = s("contact"); val text = s("text"); val appName = s("app")
                val hasTarget = who.count { it.isDigit() } >= 6 || actions.findContact(who) != null
                if (!hasTarget) return ToolOutcome("NOT_FOUND: no contact matching '$who'")
                onMain {
                    msgApp = if (appName == "sms" || appName == "whatsapp") appName else prefs.defaultMsgApp
                    msgText = text
                    setRecipient(who)
                    askForTextOrConfirm()
                }
                ToolOutcome("OK: the app is now handling this message by voice (asking for text / confirmation).", handoff = true, handoffSpeech = "")
            }
            "whatsapp_call" -> ToolOutcome(actions.whatsAppCall(s("contact"), input["video"] == true))
            "call_control" -> ToolOutcome(if (s("action") == "answer") actions.answerCall() else actions.endCall())
            "open_app" -> ToolOutcome(actions.openApp(s("name")))
            "phone_control" -> {
                val a = s("action"); val v = i("value")
                when (a) {
                    "torch_on", "torch_off" -> return ToolOutcome(actions.torch(a == "torch_on"))
                    "volume_up" -> return ToolOutcome(actions.volume(1))
                    "volume_down" -> return ToolOutcome(actions.volume(-1))
                    "volume_set" -> return ToolOutcome(actions.volumePercent(v ?: 50))
                    "mute" -> return ToolOutcome(actions.volume(0))
                    "brightness_set" -> return ToolOutcome(actions.brightness(v ?: 50))
                    "brightness_up" -> return ToolOutcome(actions.brightness(null, 25))
                    "brightness_down" -> return ToolOutcome(actions.brightness(null, -25))
                    "auto_brightness_on", "auto_brightness_off" -> return ToolOutcome(actions.autoBrightness(a.endsWith("on")))
                    "auto_rotate_on", "auto_rotate_off" -> return ToolOutcome(actions.autoRotate(a.endsWith("on")))
                    "silent", "vibrate", "ringer_normal" -> return ToolOutcome(actions.ringer(a.removePrefix("ringer_")))
                    "dnd_on", "dnd_off" -> return ToolOutcome(actions.dnd(a == "dnd_on"))
                    "media_play", "media_pause", "media_next", "media_previous" -> return ToolOutcome(actions.media(a.removePrefix("media_")))
                    "battery" -> return ToolOutcome(actions.battery())
                    "auto_scroll_start" -> { if (acc == null) return noAcc; val sec = (v ?: 10).coerceIn(3, 120); onMain { startAutoScroll(sec) }; return ToolOutcome("OK: auto scroll every $sec s") }
                    "auto_scroll_stop" -> { onMain { stopAutoScroll() }; return ToolOutcome("OK: auto scroll stopped") }
                }
                acc ?: return noAcc
                when (a) {
                    "scroll_next" -> acc.swipe(true)
                    "scroll_previous" -> acc.swipe(false)
                    "page_down" -> acc.swipeDir("up", long = false)
                    "page_up" -> acc.swipeDir("down", long = false)
                    "swipe_left" -> acc.swipeDir("left")
                    "swipe_right" -> acc.swipeDir("right")
                    "next_story" -> acc.tapAt(0.92f, 0.5f)
                    "previous_story" -> acc.tapAt(0.1f, 0.5f)
                    "like" -> acc.doubleTap()
                    "back" -> acc.back()
                    "home" -> acc.home()
                    "recents" -> acc.recents()
                    "notifications" -> acc.notifications()
                    "quick_settings" -> acc.quickSettings()
                    "lock_screen" -> acc.lockScreen()
                    "screenshot" -> acc.screenshot()
                    "power_menu" -> acc.powerDialog()
                    "split_screen" -> acc.splitScreen()
                    else -> return ToolOutcome("ERROR: unknown action $a")
                }
                ToolOutcome("OK: $a done")
            }
            "toggle" -> {
                val st = s("state")
                ToolOutcome(actions.toggle(s("setting"), if (st == "on") true else if (st == "off") false else null))
            }
            "open_settings" -> ToolOutcome(actions.openSettings(s("page")))
            "read_screen" -> {
                acc ?: return noAcc
                val t = acc.readScreen()
                ToolOutcome(if (t.isBlank()) "ERROR: screen empty" else "OK: screen text:\n$t")
            }
            "type_text" -> {
                acc ?: return noAcc
                ToolOutcome(if (acc.typeText(s("text"), input["press_enter"] == true)) "OK: typed" else "ERROR: no text box on screen")
            }
            "tap_text" -> {
                acc ?: return noAcc
                ToolOutcome(if (acc.clickText(s("label"))) "OK: tapped" else "NOT_FOUND: '${s("label")}' not on screen")
            }
            "read_notifications" -> {
                if (!UltronNotificationListener.connected) return ToolOutcome("ERROR: notification access is off – ask the user to allow it (Notifications button in the app)")
                val items = UltronNotificationListener.recent(s("app").ifEmpty { null }, 10)
                ToolOutcome("OK: " + if (items.isEmpty()) "no notifications" else items.joinToString("\n") { "${it.app} | ${it.title}: ${it.text.take(200)}" })
            }
            "recent_calls" -> ToolOutcome(actions.recentCalls())
            "contact_number" -> ToolOutcome(actions.contactNumber(s("name")))
            "add_contact" -> ToolOutcome(actions.addContact(s("name"), s("number")))
            "camera" -> ToolOutcome(actions.camera(input["selfie"] == true, input["take_photo"] == true))
            "set_alarm" -> {
                val t = i("timer_seconds")
                if (t != null && t > 0) ToolOutcome(actions.setTimer(t, s("label")))
                else {
                    val h = i("hour") ?: return ToolOutcome("ERROR: hour missing")
                    ToolOutcome(actions.setAlarm(h, i("minute") ?: 0, s("label")))
                }
            }
            "notes" -> {
                if (s("action") == "save") { val t = s("text"); onMain { saveNote(t) }; ToolOutcome("OK: saved") }
                else ToolOutcome("OK: notes:\n" + prefs.notes.ifBlank { "(none)" })
            }
            "play_youtube" -> ToolOutcome(actions.playYouTube(s("query")))
            "google_search" -> ToolOutcome(actions.googleSearch(s("query")))
            "play_store" -> ToolOutcome(actions.playStore(s("query")))
            "navigate" -> ToolOutcome(actions.navigate(s("destination")))
            "open_url" -> ToolOutcome(actions.openUrl(s("url")))
            "remember" -> {
                val f = s("fact")
                ToolOutcome(if (mind.remember(prefs.currentUser, f)) "OK: remembered" else "OK: already known")
            }
            "forget" -> {
                val n = mind.forget(prefs.currentUser, s("about"))
                ToolOutcome(if (n > 0) "OK: forgot $n fact(s)" else "NOT_FOUND: nothing about that in memory")
            }
            "switch_user" -> {
                val who = s("name")
                if (who.isBlank()) return ToolOutcome("ERROR: name missing")
                val isNew = switchUser(who)
                val facts = mind.facts(prefs.currentUser)
                ToolOutcome(
                    if (isNew) "OK: new person '$who', fresh empty mind created. Greet them and get to know them."
                    else "OK: switched to ${prefs.userName}'s mind. What you remember about them:\n" +
                        facts.joinToString("\n").ifBlank { "(nothing yet)" }
                )
            }
            else -> ToolOutcome("ERROR: unknown tool $name")
        }
    }

    /**
     * Switch to another person's mind (memories, saved chat and profile). Creates it if new.
     * Returns true if this person was new.
     */
    fun switchUser(name: String, knownId: String? = null): Boolean {
        val users = mind.users()
        // "Rahul" should open the existing "Rahul Sharma" mind, not a new one.
        val id = knownId ?: users.firstOrNull { it.first == Mind.idFor(name) }?.first
            ?: users.map { it to maxOf(TextNorm.similarity(name, it.second), TextNorm.similarity(name, it.second.split(" ").first())) }
                .filter { it.second >= 0.8 }.maxByOrNull { it.second }?.first?.first
            ?: Mind.idFor(name)
        val isNew = users.none { it.first == id }
        prefs.currentUser = id
        if (isNew && prefs.userName.isBlank()) prefs.userName = name.trim().replaceFirstChar { it.uppercase() }
        mind.ensure(id, prefs.userName)
        return isNew
    }

    /** Profile name changed in the Profile screen: keep the mind's display name in sync. */
    fun profileSaved() = mind.ensure(prefs.currentUser, prefs.userName)

    fun forgetEverything() { mind.forgetAll(prefs.currentUser); brain.reset() }

        fun refreshCaches() { if (initialized) actions.refreshCaches() }

    fun applySettings() {
        if (!initialized) return
        speaker.applyVoice(force = true)
        ensureListening()
    }
}
