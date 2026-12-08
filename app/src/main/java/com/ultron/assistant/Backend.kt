package com.ultron.assistant

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where Ultron's server lives. The app holds no API keys or voice ids: the brain (Groq) and the voice (ElevenLabs)
 * run on the backend. Its address is read from config/ultron.json in the GitHub repo, so it can change without
 * a new APK; the last address seen is cached on the phone.
 */
object Backend {
    @Volatile var url: String = ""
        private set
    @Volatile var voiceReady = false
        private set
    @Volatile private var voiceDownUntil = 0L
    @Volatile private var lastRefresh = 0L
    private var sp: SharedPreferences? = null

    /** Called (on a background thread) after a refresh, e.g. so listening can switch to the accurate engine. */
    @Volatile var onRefreshed: (() -> Unit)? = null

    val appToken: String get() = BuildConfig.ULTRON_APP_TOKEN

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("ultron_backend", Context.MODE_PRIVATE)
        sp = p
        url = p.getString("url", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.ULTRON_BACKEND_URL.trimEnd('/')
        voiceReady = p.getBoolean("voice", true) // assume Ultron's voice until the server says otherwise
        refreshAsync()
    }

    /** Re-reads the config at most every 10 minutes (or right away with force). */
    fun refreshAsync(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastRefresh < 10 * 60_000) return
        lastRefresh = System.currentTimeMillis()
        Thread { refresh() }.start()
    }

    /** Blocking: reads the backend address from GitHub, then asks the backend what it offers. */
    fun refresh() {
        lastRefresh = System.currentTimeMillis()
        try {
            val cfg = JSONObject(get(BuildConfig.ULTRON_CONFIG_URL))
            val u = cfg.optString("backend", "").trim().trimEnd('/')
            if (u.startsWith("https://")) { url = u; sp?.edit()?.putString("url", u)?.apply() }
        } catch (_: Exception) { /* offline or repo private: keep the cached / built-in address */ }
        if (url.isBlank()) return
        try {
            val h = JSONObject(get("$url/health"))
            voiceReady = h.optBoolean("voice", false)
            sp?.edit()?.putBoolean("voice", voiceReady)?.apply()
        } catch (_: Exception) {}
        onRefreshed?.invoke()
    }

    /** Use the backend voice unless it isn't set up or failed a moment ago. */
    fun voiceUsable() = url.isNotBlank() && voiceReady && System.currentTimeMillis() > voiceDownUntil

    fun voiceFailed() { voiceDownUntil = System.currentTimeMillis() + 5 * 60_000 }

    /** Opens a POST to the backend with the app token. */
    fun post(path: String, body: String, readTimeoutMs: Int = 60_000): HttpURLConnection =
        postBytes(path, body.toByteArray(Charsets.UTF_8), "application/json", readTimeoutMs)

    fun postBytes(path: String, body: ByteArray, contentType: String, readTimeoutMs: Int = 60_000): HttpURLConnection {
        val con = (URL("$url$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000; readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", contentType)
            if (appToken.isNotBlank()) setRequestProperty("X-App-Token", appToken)
            setFixedLengthStreamingMode(body.size)
        }
        con.outputStream.use { it.write(body) }
        return con
    }

    private fun get(u: String): String {
        val con = (URL(u).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 10_000
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            if (con.responseCode !in 200..299) throw java.io.IOException("HTTP ${con.responseCode}")
            return con.inputStream.bufferedReader().use { it.readText() }
        } finally { con.disconnect() }
    }
}
