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
import java.net.HttpURLConnection
import java.net.URL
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

        /** "[happy] Arre wah!" -> (HAPPY, "Arre wah!") */
        fun split(reply: String): Pair<Emotion, String> {
            val m = TAG.find(reply) ?: return CALM to reply.trim()
            return from(m.groupValues[1]) to reply.substring(m.range.last + 1).replace(Regex("\\[\\w+]"), "").trim()
        }
    }
}

/**
 * Ultron's voice. Uses the user's cloned voice (ElevenLabs) when keys are built in,
 * otherwise a male Android voice with a lowered (heavier) pitch. Main thread only.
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

    // ---------------- Android voices ----------------

    /** Indian Hindi/English voices installed on the phone, likely-male ones first. */
    fun indianVoices(): List<Voice> {
        if (!ready) return emptyList()
        val all = try { tts.voices?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        return all.filter { (it.locale.language == "hi" || it.locale.language == "en") && it.locale.country == "IN" }
            .sortedWith(compareByDescending<Voice> { maleScore(it) }.thenBy { it.isNetworkConnectionRequired }.thenBy { it.name })
    }

    /** Heuristic: Google's Indian male voices are the x-hic/x-hid... style ids; also anything tagged "male". */
    private fun maleScore(v: Voice): Int {
        val n = v.name.lowercase()
        var s = 0
        if (n.contains("female")) s -= 5 else if (n.contains("male")) s += 5
        if (v.features?.any { it.lowercase().contains("gender=male") || it.lowercase() == "male" } == true) s += 5
        if (listOf("hi-in-x-hie", "hi-in-x-hic", "en-in-x-enc", "en-in-x-end", "hi-in-x-hid").any { n.startsWith(it) }) s += 3
        if (v.locale.language == "hi") s += 1
        return s
    }

    fun applyVoice(force: Boolean = false) {
        if (!ready) return
        val wanted = prefs.voiceName
        if (!force && wanted == appliedVoice) return
        val voices = indianVoices()
        val v = voices.firstOrNull { it.name == wanted } ?: voices.firstOrNull()
        if (v != null) {
            tts.voice = v
        } else {
            tts.language = Locale("hi", "IN")
        }
        appliedVoice = wanted
    }

    // ---------------- Speaking ----------------

    fun speak(text: String, emotion: Emotion, onDone: () -> Unit) {
        stop()
        if (text.isBlank()) { main.post(onDone); return }
        speaking = true
        val gen = ++generation
        if (Secrets.hasClonedVoice && prefs.useClonedVoice) {
            Thread {
                val file = try { elevenLabs(text, emotion) } catch (e: Exception) { null }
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
        tts.setPitch((prefs.voicePitch * emotion.pitch).coerceIn(0.4f, 2f))
        tts.setSpeechRate((prefs.voiceRate * emotion.rate).coerceIn(0.5f, 2f))
        val id = "u" + System.nanoTime()
        pendingDone[id] = onDone
        speaking = true
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
    }

    /** ElevenLabs text-to-speech with the user's cloned voice. Emotion changes the delivery. */
    private fun elevenLabs(text: String, emotion: Emotion): File {
        val url = URL("https://api.elevenlabs.io/v1/text-to-speech/${Secrets.elevenVoiceId}?output_format=mp3_44100_128")
        val con = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000; readTimeout = 20000
            doOutput = true
            setRequestProperty("xi-api-key", Secrets.elevenKey)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "audio/mpeg")
        }
        val body = JSONObject()
            .put("text", text)
            .put("model_id", "eleven_flash_v2_5")
            .put("voice_settings", JSONObject()
                .put("stability", emotion.stability)
                .put("similarity_boost", 0.85)
                .put("style", emotion.style)
                .put("use_speaker_boost", true))
        con.outputStream.use { it.write(body.toString().toByteArray()) }
        if (con.responseCode != 200) {
            val err = con.errorStream?.bufferedReader()?.readText()?.take(200)
            con.disconnect()
            throw RuntimeException("ElevenLabs ${con.responseCode}: $err")
        }
        val out = File(ctx.cacheDir, "say.mp3")
        con.inputStream.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        con.disconnect()
        return out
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

    fun preview(voiceName: String) {
        if (!ready) return
        stop()
        val v = indianVoices().firstOrNull { it.name == voiceName } ?: return
        tts.voice = v
        appliedVoice = null // re-apply the saved one next time
        tts.setPitch(prefs.voicePitch); tts.setSpeechRate(prefs.voiceRate)
        tts.speak("Namaste, main Ultron hoon. Aapka har hukum mere liye zaroori hai.", TextToSpeech.QUEUE_FLUSH, Bundle(), "preview")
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
