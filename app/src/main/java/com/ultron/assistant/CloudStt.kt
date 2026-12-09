package com.ultron.assistant

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Finds where speech starts and ends in a stream of 20 ms frames, using loudness against an adaptive
 * noise floor. A finished sentence is kept only if enough of it has a human voice's pitch, so knocks, claps,
 * fans, hiss and traffic are never sent to be "understood". Pure Kotlin so it can be unit tested.
 */
class Vad(
    private val startFrames: Int = 3,      // 60 ms of louder-than-the-room audio starts an utterance
    private val hangFrames: Int = 45,      // 900 ms of quiet ends it (room for "Ultron … Instagram kholo")
    private val preRollFrames: Int = 15,   // keep 300 ms before the start so the first syllable isn't cut
    private val maxFrames: Int = 750,      // 15 s at most per utterance
    private val minSpeechFrames: Int = 10, // under 200 ms of voice is a click/cough, not a command
    private val minVoicedFrames: Int = 5,  // at least 100 ms with a voice-like pitch …
    private val minVoicedShare: Double = 0.08 // … in a small part of it: only hiss, knocks and clicks have (almost) none
) {
    private var floor = 250.0
    private var loudRun = 0
    private var quietRun = 0
    private var speechFrames = 0
    private var voicedFrames = 0
    private var startVoiced = 0
    private val pre = ArrayDeque<ShortArray>()
    private val cur = ArrayList<ShortArray>()
    var inSpeech = false
        private set

    fun reset() {
        loudRun = 0; quietRun = 0; speechFrames = 0; voicedFrames = 0; startVoiced = 0; inSpeech = false
        pre.clear(); cur.clear()
    }

    /** Feed one frame; returns a finished utterance (all its samples) or null. */
    fun push(frame: ShortArray): ShortArray? {
        val rms = rms(frame)
        if (!inSpeech) {
            pre.addLast(frame); while (pre.size > preRollFrames) pre.removeFirst()
            if (rms > maxOf(floor * 3.0, 220.0)) { loudRun++; if (voiced(frame)) startVoiced++ } else {
                loudRun = 0; startVoiced = 0
                // Learn the room's background noise only while nobody is talking
                floor = (0.97 * floor + 0.03 * rms).coerceIn(60.0, 4000.0)
            }
            if (loudRun >= startFrames) {
                inSpeech = true; quietRun = 0; speechFrames = loudRun; voicedFrames = startVoiced
                cur.clear(); cur.addAll(pre); pre.clear()
            }
            return null
        }
        cur.add(frame)
        if (rms > maxOf(floor * 2.0, 150.0)) { quietRun = 0; speechFrames++; if (voiced(frame)) voicedFrames++ } else quietRun++
        if (quietRun >= hangFrames || cur.size >= maxFrames) {
            val enough = speechFrames >= minSpeechFrames &&
                voicedFrames >= minVoicedFrames && voicedFrames >= minVoicedShare * speechFrames
            val out = if (enough) concat(cur) else null
            inSpeech = false; loudRun = 0; startVoiced = 0; quietRun = 0; speechFrames = 0; voicedFrames = 0; cur.clear()
            return out
        }
        return null
    }

    companion object {
        /**
         * True if the frame repeats itself like a voice does: the best normalised autocorrelation for a pitch
         * between 80 and 400 Hz (lag 40–200 samples at 16 kHz) is high. Noise, hiss and knocks score low.
         */
        fun voiced(f: ShortArray, threshold: Double = 0.5): Boolean {
            val n = f.size
            if (n < 240) return false
            var mean = 0.0
            for (v in f) mean += v
            mean /= n
            val x = DoubleArray(n) { f[it] - mean }
            val maxLag = minOf(200, n - 80)
            for (lag in 40..maxLag) {
                var c = 0.0; var ea = 0.0; var eb = 0.0
                for (i in 0 until n - lag) { val a = x[i]; val b = x[i + lag]; c += a * b; ea += a * a; eb += b * b }
                if (ea > 0 && eb > 0 && c / sqrt(ea * eb) > threshold) return true
            }
            return false
        }

        fun rms(f: ShortArray): Double {
            var s = 0.0
            for (v in f) s += v * v.toDouble()
            return sqrt(s / f.size.coerceAtLeast(1))
        }

        fun concat(parts: List<ShortArray>): ShortArray {
            val out = ShortArray(parts.sumOf { it.size })
            var o = 0
            for (p in parts) { p.copyInto(out, o); o += p.size }
            return out
        }

        /** 16-bit mono PCM → WAV file bytes. */
        fun wav(pcm: ShortArray, rate: Int = 16000): ByteArray {
            val data = pcm.size * 2
            val b = ByteArrayOutputStream(44 + data)
            fun i32(v: Int) { b.write(v and 0xff); b.write(v shr 8 and 0xff); b.write(v shr 16 and 0xff); b.write(v shr 24 and 0xff) }
            fun i16(v: Int) { b.write(v and 0xff); b.write(v shr 8 and 0xff) }
            b.write("RIFF".toByteArray()); i32(36 + data); b.write("WAVE".toByteArray())
            b.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
            b.write("data".toByteArray()); i32(data)
            for (v in pcm) i16(v.toInt())
            return b.toByteArray()
        }
    }
}

/**
 * Accurate listening: the phone finds each spoken sentence itself (no beeps, mic always on) and sends only
 * that bit of audio to Ultron's backend, where Whisper turns it into text. Understands Hinglish, English
 * words, app names and "Ultron" far better than the small offline model.
 */
class CloudStt : Stt {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var wantRun = false
    @Volatile private var paused = false
    @Volatile private var resetNeeded = false
    private var thread: Thread? = null
    private val sendTimes = ArrayDeque<Long>()

    /** Called when the backend can't transcribe right now (rate limit, server down) so the app can fall back. */
    var onTrouble: ((String) -> Unit)? = null

    override val running get() = wantRun

    override fun start(cb: Stt.Callback) {
        if (wantRun) return
        wantRun = true
        paused = false
        thread = Thread({ loop(cb) }, "ultron-cloud-stt").also { it.start() }
    }

    override fun pause() { paused = true }
    override fun resume() { paused = false }
    override fun stop() { wantRun = false; thread = null }

    private fun post(f: () -> Unit) = main.post(f)

    @SuppressLint("MissingPermission")
    private fun loop(cb: Stt.Callback) {
        val rate = 16000
        var rec: AudioRecord? = null
        val vad = Vad()
        val uploader = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate))
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                post { cb.onFatal("Mic nahi khul raha (koi aur app mic use kar raha hai?)") }
                wantRun = false
                return
            }
            try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true } catch (_: Exception) {}
            try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.enabled = true } catch (_: Exception) {}
            rec.startRecording()
            post { cb.onState("ready") }

            val frame = ShortArray(320) // 20 ms
            var lastRmsPost = 0L
            var wasSpeech = false
            while (wantRun) {
                var got = 0
                while (got < frame.size && wantRun) {
                    val n = rec.read(frame, got, frame.size - got)
                    if (n <= 0) break
                    got += n
                }
                if (got < frame.size) continue
                if (paused) { resetNeeded = true; continue }
                if (resetNeeded) { vad.reset(); resetNeeded = false; wasSpeech = false }

                val now = System.currentTimeMillis()
                if (now - lastRmsPost > 90) {
                    val db = (20 * log10(Vad.rms(frame) + 1.0)).toFloat()
                    lastRmsPost = now
                    post { cb.onRms(((db - 35f) / 4f).coerceIn(0f, 12f)) }
                }
                val utt = vad.push(frame.copyOf())
                if (vad.inSpeech && !wasSpeech) post { cb.onPartial("🎙") }
                wasSpeech = vad.inSpeech
                if (utt != null) {
                    if (!allowSend()) { post { cb.onState("ready") }; continue }
                    post { cb.onPartial("…") }
                    val wav = Vad.wav(utt, rate)
                    uploader.execute { transcribe(wav, cb) }
                }
            }
        } catch (t: Throwable) {
            wantRun = false
            post { cb.onFatal("Mic error: ${t.message}") }
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            rec?.release()
            uploader.shutdown()
        }
    }

    /** Free Groq allows ~20 transcriptions a minute; keep a little under it. */
    private fun allowSend(): Boolean {
        val now = System.currentTimeMillis()
        while (sendTimes.isNotEmpty() && now - sendTimes.first() > 60_000) sendTimes.removeFirst()
        if (sendTimes.size >= 18) return false
        sendTimes.addLast(now)
        return true
    }

    private fun transcribe(wav: ByteArray, cb: Stt.Callback) {
        try {
            val con = Backend.postBytes("/stt", wav, "audio/wav", readTimeoutMs = 20_000)
            try {
                val code = con.responseCode
                if (code != 200) {
                    post { cb.onState("ready") }
                    if (code == 429 || code >= 500 || code == 401 || code == 503) post { onTrouble?.invoke("stt $code") }
                    return
                }
                val text = JSONObject(con.inputStream.bufferedReader().use { it.readText() }).optString("text").trim()
                post { if (text.isNotEmpty()) cb.onResult(text) else cb.onState("ready") }
            } finally { con.disconnect() }
        } catch (e: Exception) {
            post { cb.onState("ready"); onTrouble?.invoke("stt ${e.message}") }
        }
    }
}
