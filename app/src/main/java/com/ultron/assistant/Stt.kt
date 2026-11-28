package com.ultron.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.math.log10
import kotlin.math.sqrt

/** A speech-to-text engine that keeps listening until stopped. Callbacks arrive on the main thread. */
interface Stt {
    interface Callback {
        fun onState(state: String) {}
        fun onPartial(text: String) {}
        fun onRms(level: Float) {}
        fun onResult(text: String)
        fun onFatal(message: String)
    }

    val running: Boolean
    fun start(cb: Callback)
    /** Stop hearing for a while (e.g. while Ultron is talking) without tearing anything down. */
    fun pause()
    fun resume()
    fun stop()
}

/**
 * Offline recognizer (Vosk, Hindi model bundled in the APK). Reads the microphone continuously:
 * no beeps, no on/off cycling, works without internet.
 */
class VoskStt(private val ctx: Context) : Stt {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var paused = false
    @Volatile private var wantRun = false
    @Volatile private var resetNeeded = false
    private var thread: Thread? = null
    override val running get() = wantRun

    companion object {
        @Volatile private var model: Model? = null
        private val lock = Any()

        /** Copies the bundled model out of the APK once, then loads it (takes a second or two). */
        fun loadModel(ctx: Context): Model {
            model?.let { return it }
            synchronized(lock) {
                model?.let { return it }
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                val dir = File(ctx.filesDir, "model-hi")
                val stamp = File(dir, ".ok-" + BuildConfig.VERSION_CODE)
                if (!stamp.exists()) {
                    dir.deleteRecursively()
                    val files = ctx.assets.open("model-hi.files").bufferedReader().readLines().filter { it.isNotBlank() }
                    for (f in files) {
                        val out = File(dir, f)
                        out.parentFile?.mkdirs()
                        ctx.assets.open("model-hi/$f").use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    }
                    stamp.createNewFile()
                }
                return Model(dir.absolutePath).also { model = it }
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(cb: Stt.Callback) {
        if (wantRun) return
        wantRun = true
        paused = false
        thread = Thread({ loop(cb) }, "ultron-vosk").also { it.start() }
    }

    private fun post(f: () -> Unit) = main.post(f)

    @SuppressLint("MissingPermission")
    private fun loop(cb: Stt.Callback) {
        val rate = 16000
        var rec: AudioRecord? = null
        var recognizer: Recognizer? = null
        try {
            if (model == null) post { cb.onState("Dimaag load ho raha hai…") }
            val m = loadModel(ctx)
            recognizer = Recognizer(m, rate.toFloat())
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, rate)
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                post { cb.onFatal("Mic nahi khul raha (koi aur app mic use kar raha hai?)") }
                wantRun = false
                return
            }
            // Reduce pick-up of the phone's own speaker (reels, music)
            try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.enabled = true } catch (_: Exception) {}
            try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.enabled = true } catch (_: Exception) {}
            rec.startRecording()
            post { cb.onState("ready") }

            val buf = ShortArray(1600) // 100 ms
            var lastPartial = ""
            var lastRmsPost = 0L
            while (wantRun) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (paused) {
                    resetNeeded = true
                    continue
                }
                if (resetNeeded) {
                    recognizer.reset(); resetNeeded = false; lastPartial = ""
                }
                val now = System.currentTimeMillis()
                if (now - lastRmsPost > 90) {
                    var sum = 0.0
                    for (i in 0 until n) sum += buf[i] * buf[i].toDouble()
                    val db = (20 * log10(sqrt(sum / n) + 1.0)).toFloat() // ~0..90
                    lastRmsPost = now
                    post { cb.onRms(((db - 35f) / 4f).coerceIn(0f, 12f)) }
                }
                if (recognizer.acceptWaveForm(buf, n)) {
                    val text = JSONObject(recognizer.result).optString("text").trim()
                    lastPartial = ""
                    if (text.isNotEmpty()) post { cb.onResult(text) }
                } else {
                    val p = JSONObject(recognizer.partialResult).optString("partial").trim()
                    if (p.isNotEmpty() && p != lastPartial) {
                        lastPartial = p
                        post { cb.onPartial(p) }
                    }
                }
            }
        } catch (t: Throwable) {
            wantRun = false
            post { cb.onFatal("Offline recognizer error: ${t.message}") }
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            rec?.release()
            recognizer?.close()
        }
    }

    override fun pause() { paused = true }
    override fun resume() { paused = false }

    override fun stop() {
        wantRun = false
        thread = null
    }
}

/**
 * Online Google recognizer. Restarts itself after each phrase, quietly: the start/stop beep
 * is muted and the UI is not told about the internal restarts.
 */
class GoogleStt(private val ctx: Context, private val langProvider: () -> String) : Stt {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var cb: Stt.Callback? = null
    private var wantRun = false
    private var paused = false
    private var errors = 0
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val muted = ArrayList<Int>()
    override val running get() = wantRun

    override fun start(cb: Stt.Callback) {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            cb.onFatal("Is phone mein Google speech recognition nahi hai"); return
        }
        this.cb = cb
        if (wantRun) return
        wantRun = true; paused = false
        cb.onState("ready")
        listenOnce()
    }

    private fun mute() {
        if (muted.isNotEmpty()) return
        val streams = mutableListOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
        if (!am.isMusicActive) streams.add(AudioManager.STREAM_MUSIC) // don't silence reels/music
        for (s in streams) try {
            am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0); muted.add(s)
        } catch (_: Exception) {}
    }

    private fun unmute() {
        for (s in muted) try { am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        muted.clear()
    }

    private fun listenOnce() {
        if (!wantRun || paused) return
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ctx.applicationContext).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { main.postDelayed({ unmute() }, 350) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { cb?.onRms(rmsdB.coerceIn(0f, 12f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { mute() } // the "done" beep plays right after this
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    recognizer?.destroy(); recognizer = null
                }
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    unmute(); wantRun = false; cb?.onFatal("Mic permission chahiye"); return
                }
                errors++
                main.postDelayed({ unmute(); listenOnce() }, if (errors > 5) 1200L else 150L)
            }
            override fun onResults(results: Bundle?) {
                errors = 0
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                main.postDelayed({ unmute() }, 400)
                if (text.isNotBlank()) cb?.onResult(text)
                main.post { listenOnce() }
            }
            override fun onPartialResults(partial: Bundle?) {
                partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { cb?.onPartial(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val lang = langProvider()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
        }
        mute()
        try { r.startListening(intent) } catch (e: Exception) { unmute(); main.postDelayed({ listenOnce() }, 1000) }
    }

    override fun pause() {
        paused = true
        try { recognizer?.cancel() } catch (_: Exception) {}
        unmute()
    }

    override fun resume() {
        if (!paused) return
        paused = false
        listenOnce()
    }

    override fun stop() {
        wantRun = false; paused = false
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy(); recognizer = null
        unmute()
    }
}
