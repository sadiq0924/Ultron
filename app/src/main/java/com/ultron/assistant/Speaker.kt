package com.ultron.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class Emotion(val pitch: Float, val rate: Float, val emoji: String, val stability: Double, val style: Double) {
    HAPPY(1.08f, 1.04f, "😊", 0.40, 0.45),
    EXCITED(1.15f, 1.12f, "🤩", 0.28, 0.65),
    CALM(1.00f, 0.95f, "😌", 0.60, 0.20),
    CARING(1.03f, 0.90f, "🤗", 0.50, 0.40),
    SAD(0.92f, 0.85f, "😢", 0.45, 0.50),
    SERIOUS(0.94f, 0.95f, "🧐", 0.70, 0.15),
    FUNNY(1.12f, 1.07f, "😄", 0.35, 0.60),
    ANGRY(0.96f, 1.10f, "😠", 0.35, 0.60);

    companion object {
        fun from(tag: String?): Emotion =
            values().firstOrNull { it.name.equals(tag?.trim(), ignoreCase = true) } ?: CALM

        private val TAG = Regex("^\\s*\\[(\\w+)]\\s*")
        private val SOUND = Regex("\\[(laughs|chuckles|sighs|whispers|gasps)]", RegexOption.IGNORE_CASE)

        /**
         * "[happy] Arre wah! [laughs] Kamaal" -> (HAPPY, "Arre wah! [laughs] Kamaal"). Sound tags stay for the voice;
         * any other bracket word is removed so it is never read out.
         */
        fun split(reply: String): Pair<Emotion, String> {
            val m = TAG.find(reply)
            val isEmotion = m != null && values().any { it.name.equals(m.groupValues[1], true) }
            val emo = if (isEmotion) from(m!!.groupValues[1]) else CALM
            val body = if (isEmotion) reply.substring(m!!.range.last + 1) else reply
            val kept = Regex("\\[(\\w+)]").replace(body) { t -> if (SOUND.matches(t.value)) t.value.lowercase() else "" }
            return emo to kept.replace(Regex("\\s+"), " ").trim()
        }

        /** The words only, for the screen and the phone's own voice: "Arre wah! Kamaal". */
        fun plain(text: String) = SOUND.replace(text, " ").replace(Regex("\\s+"), " ").trim()
    }
}

/**
 * Ultron's voice: one fixed voice for everyone — the ElevenLabs voice chosen by the owner, made on the backend.
 * There is no voice choice in the app. Only if that voice can't be reached (no internet, server down, ElevenLabs
 * limit used up) a fixed heavy male phone voice speaks instead, so Ultron never goes silent. Main thread only.
 */
class Speaker(private val ctx: Context, private val prefs: Prefs) : TextToSpeech.OnInitListener {

    private val main = Handler(Looper.getMainLooper())
    private val tts = TextToSpeech(ctx.applicationContext, this)
    private var ready = false
    private var appliedVoice: String? = null
    private var player: MediaPlayer? = null
    private val pendingDone = HashMap<String, () -> Unit>()
    private var generation = 0
    var speaking = false
        private set

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (!ready) return
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = finish(id)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = finish(id)
            override fun onError(id: String?, errorCode: Int) = finish(id)
        })
        applyVoice(force = true)
    }

    private fun finish(id: String?) { main.post {
        speaking = false
        id?.let { pendingDone.remove(it)?.invoke() }
    } }

    // ---------------- Backup phone voice (fixed, not user-selectable) ----------------

    private val backupPitch = 0.72f
    private val backupRate = 0.95f

    /** Heuristic: Google's Indian male voices are the x-hic/x-hid... style ids; also anything tagged "male". */
    private fun maleScore(v: Voice): Int {
        val n = v.name.lowercase()
        var s = 0
        if (n.contains("female")) s -= 5 else if (n.contains("male")) s += 5
        if (v.features?.any { it.lowercase().contains("gender=male") || it.lowercase() == "male" } == true) s += 5
        if (listOf("hi-in-x-hie", "hi-in-x-hic", "en-in-x-enc", "en-in-x-end", "hi-in-x-hid").any { n.startsWith(it) }) s += 3
        if (v.locale.language == "hi") s += 1
        if (!v.isNetworkConnectionRequired) s += 1
        return s
    }

    fun applyVoice(force: Boolean = false) {
        if (!ready || (!force && appliedVoice != null)) return
        val all = try { tts.voices?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        val v = all.filter { (it.locale.language == "hi" || it.locale.language == "en") && it.locale.country == "IN" }
            .maxByOrNull { maleScore(it) }
        if (v != null) tts.voice = v else tts.language = Locale("hi", "IN")
        appliedVoice = v?.name ?: "hi-IN"
    }

    // ---------------- Speaking ----------------

    /** [expressive]: a conversation reply, voiced by the expressive model (real laughs, sighs, tone); else the fast one. */
    fun speak(text: String, emotion: Emotion, expressive: Boolean = false, onDone: () -> Unit) {
        stop()
        if (text.isBlank()) { main.post(onDone); return }
        speaking = true
        val gen = ++generation
        if (Backend.voiceUsable()) {
            Thread {
                val file = try { backendVoice(text, emotion, expressive) } catch (e: Exception) { Backend.voiceFailed(); null }
                main.post {
                    if (gen != generation) return@post
                    if (file != null) playFile(file, gen, onDone) else speakAndroid(text, emotion, onDone)
                }
            }.start()
        } else speakAndroid(text, emotion, onDone)
    }

    private fun speakAndroid(text: String, emotion: Emotion, onDone: () -> Unit) {
        if (!ready) { speaking = false; main.post(onDone); return }
        applyVoice()
        tts.setPitch((backupPitch * emotion.pitch).coerceIn(0.4f, 2f))
        tts.setSpeechRate((backupRate * emotion.rate).coerceIn(0.5f, 2f))
        val id = "u" + System.nanoTime()
        pendingDone[id] = onDone
        speaking = true
        tts.speak(Emotion.plain(text), TextToSpeech.QUEUE_FLUSH, Bundle(), id)
    }

    /**
     * Ultron's voice from the backend. Emotion changes the delivery. Short, common lines ("Haan Boss, boliye?",
     * "Ho gaya") are kept on the phone so they play instantly and don't use up the ElevenLabs limit again.
     */
    private fun backendVoice(text: String, emotion: Emotion, expressive: Boolean): File {
        val cacheable = text.length <= 80
        val dir = File(ctx.cacheDir, "voice").apply { mkdirs() }
        val key = java.security.MessageDigest.getInstance("SHA-1")
            .digest("v2|${Backend.url}|${emotion.name}|$expressive|${text.trim().lowercase()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cached = File(dir, "$key.mp3")
        if (cacheable && cached.length() > 0) { cached.setLastModified(System.currentTimeMillis()); return cached }

        val body = JSONObject().put("text", text).put("stability", emotion.stability).put("style", emotion.style)
            .put("emotion", emotion.name.lowercase()).put("expressive", expressive)
        val con = Backend.post("/tts", body.toString(), readTimeoutMs = if (expressive) 25_000 else 20_000)
        try {
            if (con.responseCode != 200) throw RuntimeException("voice ${con.responseCode}")
            val out = if (cacheable) File(dir, "$key.tmp") else File(ctx.cacheDir, "say.mp3")
            con.inputStream.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
            if (!cacheable) return out
            out.renameTo(cached)
            // keep the 300 most recently used lines
            dir.listFiles { f -> f.name.endsWith(".mp3") }?.sortedByDescending { it.lastModified() }?.drop(300)?.forEach { it.delete() }
            return cached
        } finally { con.disconnect() }
    }

    private fun playFile(f: File, gen: Int, onDone: () -> Unit) {
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener {
                it.release(); if (player === it) player = null
                if (gen == generation) { speaking = false; onDone() }
            }
            mp.setOnErrorListener { p, _, _ ->
                p.release(); if (player === p) player = null
                if (gen == generation) { speaking = false; onDone() }
                true
            }
            mp.prepare()
            player = mp
            mp.start()
        } catch (e: Exception) {
            speaking = false; onDone()
        }
    }

    fun stop() {
        generation++
        pendingDone.clear()
        if (ready) tts.stop()
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        speaking = false
    }
}
