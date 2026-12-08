package com.ultron.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Result of running one tool on the phone. `handoff` = the app takes over the conversation (e.g. confirm a message). */
data class ToolOutcome(val result: String, val handoff: Boolean = false, val handoffSpeech: String? = null)

fun interface ToolExecutor {
    fun execute(name: String, input: Map<String, Any?>): ToolOutcome
}

/**
 * Settings for one request. [userId] selects whose Mind (memories + saved chat) is used,
 * [memories] are the facts Ultron remembers about that user.
 */
data class BrainConfig(
    val apiKey: String, val model: String, val userName: String = "", val baseUrl: String? = null,
    val callName: String = "", val aboutMe: String = "", val talkStyle: String = "", val replyLanguage: String = "hinglish",
    val userId: String = Mind.DEFAULT_ID, val memories: List<String> = emptyList()
)

/**
 * Ultron's thinking part: Groq (OpenAI-compatible chat completions) + phone tools + built-in browser search.
 * Phone tools run on-device, so this is a small client-side tool loop. Call [ask] from a background thread.
 */
class UltronBrain(
    private val config: () -> BrainConfig,
    private val store: TurnStore? = null,
    private val executor: ToolExecutor
) {
    constructor(config: () -> BrainConfig, executor: ToolExecutor) : this(config, null, executor)

    private var prefs = config()
    private val history = ArrayList<JSONObject>()
    private var historyUser: String? = null

    /** Forget the current conversation (memories stay). */
    fun reset() = synchronized(history) {
        history.clear()
        store?.clearTurns(prefs.userId)
        historyUser = prefs.userId
    }

    private class ApiError(val code: Int, val body: String, val retryAfterSec: Int = 0) : IOException("HTTP $code")

    /** Prompt tokens of the last request (for diagnostics). */
    @Volatile var lastPromptTokens = 0
        private set

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val name = prefs.userName.ifBlank { null }
        val lang = when (prefs.replyLanguage) {
            "hindi" -> "simple spoken Hindi in Roman script"
            "english" -> "simple Indian English"
            else -> "natural Hinglish in Roman script, like friends talk in India"
        }
        return """
You are Ultron, a warm, emotional, loyal voice assistant living on the user's Android phone. Input is speech-to-text
(Hindi/Hinglish/English, maybe Devanagari, with mistakes): infer what they meant.
Replies are spoken aloud: 1-3 short sentences in $lang, written only in Roman letters (never Devanagari).
No markdown, lists, emojis, links or citations. Temperatures only in Celsius, money in rupees. Start every reply with one tag: [happy] [excited] [calm] [caring] [sad] [serious] [funny] [angry],
matching the moment. Talk like a close friend, not a robot.
Phone: act with tools right away when the request is clear; ask one short question only if something essential is
missing. Opening an app needs only open_app. Songs/videos: open where=youtube unless they name another app. For multi-step work inside an app, open it, read_screen, then
tap_text/type_text step by step. Say something is done only if the tool result starts with OK; on NEED_PERMISSION
tell the user which permission screen opened. For news, weather, scores, prices or anything current, use browser search.
Mind: you have long-term memory of this user (below); use it naturally, never recite it. When they share something
worth keeping (family names, birthdays, likes, plans, job, city, habits) or say "yaad rakhna", call remember with one
short third-person fact, then reply. Use forget when asked. If a different person says they are talking now
("main Priya bol rahi hoon"), call switch_user and greet them by name.
Now: $now.
${profileBlock(name)}
${memoryBlock()}
""".trimIndent()
    }

    private fun profileBlock(name: String?): String {
        val sb = StringBuilder()
        if (name != null) sb.append("User's name: $name.\n")
        if (prefs.callName.isNotBlank()) sb.append("Sometimes call them \"${prefs.callName}\".\n")
        if (prefs.aboutMe.isNotBlank()) sb.append("About them: ${prefs.aboutMe}\n")
        if (prefs.talkStyle.isNotBlank()) sb.append("Talk in their style and dialect: ${prefs.talkStyle}.\n")
        sb.append("Mirror the words, slang and energy they use.")
        return sb.toString()
    }

    private fun memoryBlock(): String =
        if (prefs.memories.isEmpty()) "You don't remember anything about this user yet; learn as you talk."
        else "What you remember about this user:\n" + prefs.memories.joinToString("\n") { "- $it" }

    private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
    private fun int(desc: String) = mapOf("type" to "integer", "description" to desc)
    private fun enumOf(vararg v: String, desc: String = "") = mapOf("type" to "string", "enum" to v.toList(), "description" to desc)
    private fun bool(desc: String) = mapOf("type" to "boolean", "description" to desc)

    private fun obj(vararg props: Pair<String, Map<String, Any>>, required: List<String>): JSONObject =
        JSONObject().put("type", "object")
            .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, JSONObject(v)) } })
            .put("required", JSONArray(required))

    private fun t(name: String, desc: String, schema: JSONObject): JSONObject =
        JSONObject().put("type", "function").put("function",
            JSONObject().put("name", name).put("description", desc).put("parameters", schema))

    private val phoneTools: List<JSONObject> by lazy {
        listOf(
            t("make_call", "Phone call to a contact name or number.", obj("contact" to str("name or number"), required = listOf("contact"))),
            t("send_message", "WhatsApp/SMS message. Leave text empty if not said yet; the app asks and confirms by voice.",
                obj("contact" to str("name or number"), "text" to str("message, or empty"),
                    "app" to enumOf("whatsapp", "sms", "default"), required = listOf("contact", "text", "app"))),
            t("whatsapp_call", "WhatsApp voice/video call.", obj("contact" to str("name or number"), "video" to bool("video call"), required = listOf("contact"))),
            t("call_control", "Answer or end the current call.", obj("action" to enumOf("answer", "end"), required = listOf("action"))),
            t("open_app", "Open an installed app by name.", obj("name" to str("app name"), required = listOf("name"))),
            t("phone_control", "Screen/device control. scroll_next/previous = reels, like = double tap, *_set and auto_scroll_start use value (percent / seconds).",
                obj("action" to enumOf(
                        "scroll_next", "scroll_previous", "page_down", "page_up", "swipe_left", "swipe_right", "next_story", "previous_story",
                        "auto_scroll_start", "auto_scroll_stop", "like", "back", "home", "recents", "notifications", "quick_settings",
                        "lock_screen", "screenshot", "power_menu", "split_screen", "volume_up", "volume_down", "volume_set", "mute",
                        "brightness_up", "brightness_down", "brightness_set", "auto_brightness_on", "auto_brightness_off",
                        "auto_rotate_on", "auto_rotate_off", "silent", "vibrate", "ringer_normal", "dnd_on", "dnd_off",
                        "torch_on", "torch_off", "media_play", "media_pause", "media_next", "media_previous", "battery"),
                    "value" to int("number"), required = listOf("action"))),
            t("toggle", "Turn a radio/setting on or off.",
                obj("setting" to enumOf("wifi", "bluetooth", "mobile_data", "hotspot", "location", "airplane", "nfc"),
                    "state" to enumOf("on", "off", "open"), required = listOf("setting", "state"))),
            t("open_settings", "Open a settings page.",
                obj("page" to enumOf("main", "wifi", "bluetooth", "display", "sound", "battery", "battery_saver", "apps", "storage",
                    "location", "security", "language", "date_time", "accessibility", "notifications", "network", "developer", "about", "ultron"),
                    required = listOf("page"))),
            t("read_screen", "Read the text and buttons on the current screen.", obj(required = listOf())),
            t("tap_text", "Tap an element on screen by its visible label.", obj("label" to str("label"), required = listOf("label"))),
            t("type_text", "Type into the text box on screen.", obj("text" to str("text"), "press_enter" to bool("press enter after"), required = listOf("text"))),
            t("phone_info", "Read notifications (optional app filter), recent/missed calls, or a contact's number.",
                obj("what" to enumOf("notifications", "recent_calls", "contact_number"), "name" to str("app or contact name"), required = listOf("what"))),
            t("add_contact", "Open new-contact screen pre-filled.", obj("name" to str("name"), "number" to str("number"), required = listOf("name", "number"))),
            t("camera", "Open camera.", obj("selfie" to bool("front camera"), "take_photo" to bool("press shutter"), required = listOf())),
            t("set_alarm", "Alarm (24h time) or timer; also reminders.",
                obj("hour" to int("0-23"), "minute" to int("0-59"), "timer_seconds" to int("timer instead"), "label" to str("label"), required = listOf())),
            t("notes", "Save or read the user's notes.", obj("action" to enumOf("save", "read"), "text" to str("note"), required = listOf("action"))),
            t("open", "Play on YouTube, show Google results, find on Play Store, navigate in Maps, or open a website.",
                obj("where" to enumOf("youtube", "google", "play_store", "maps", "website"), "query" to str("search text, place or URL"),
                    required = listOf("where", "query"))),
            t("remember", "Save a fact about the current user to their Mind.", obj("fact" to str("short third-person fact"), required = listOf("fact"))),
            t("forget", "Remove facts about a topic from the user's Mind.", obj("about" to str("topic"), required = listOf("about"))),
            t("switch_user", "A different person is talking now: load their own Mind.", obj("name" to str("their name"), required = listOf("name"))),
        )
    }

    private fun toolsFor(model: String): JSONArray = JSONArray().apply {
        // Groq's built-in web search runs server-side on the gpt-oss models.
        if (model.startsWith("openai/gpt-oss")) put(JSONObject().put("type", "browser_search"))
        phoneTools.forEach { put(it) }
    }

    private fun post(model: String): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt()))
                history.forEach { put(it) }
            })
            .put("tools", toolsFor(model))
            .put("tool_choice", "auto")
            .put("temperature", 0.7)
            .put("max_completion_tokens", 700)
        if (model.startsWith("openai/gpt-oss")) body.put("reasoning_effort", "low")
        else body.put("reasoning_format", "hidden")
        val base = (prefs.baseUrl ?: "https://api.groq.com/openai/v1").trimEnd('/')
        val con = (URL("$base/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000; readTimeout = 60000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${prefs.apiKey}")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            con.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = con.responseCode
            val text = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val wait = con.getHeaderField("retry-after")?.toDoubleOrNull()?.let { Math.ceil(it).toInt() } ?: 0
                throw ApiError(code, text, wait)
            }
            return JSONObject(text).also { lastPromptTokens = it.optJSONObject("usage")?.optInt("prompt_tokens") ?: 0 }
        } finally {
            con.disconnect()
        }
    }

    /**
     * One completion. Each Groq model has its own per-minute token budget, so on a rate limit we move straight to
     * the next model instead of waiting. Broken tool-call JSON from a model is simply asked again.
     */
    private fun complete(): JSONObject {
        val models = listOf(prefs.model, "openai/gpt-oss-20b", "qwen/qwen3.8-27b").distinct()
        var last: ApiError? = null
        var shortestWait = Int.MAX_VALUE
        for (round in 0 until 2) {
            for (model in models) {
                for (attempt in 0 until 2) {
                    try {
                        return post(model)
                    } catch (e: ApiError) {
                        last = e
                        if (e.code == 401 || e.code == 403) throw e
                        if (e.code == 400 && e.body.contains("tool_use_failed")) continue // ask the same model again
                        if (e.code == 429) shortestWait = minOf(shortestWait, e.retryAfterSec.coerceAtLeast(1))
                        else if (e.code >= 500) Thread.sleep(400)
                        else if (e.code == 400 && !e.body.contains("model")) throw e
                        break // next model
                    }
                }
            }
            // Every model is rate limited: wait once for the soonest budget refill (only if it is short).
            if (last?.code != 429 || shortestWait > 12) break
            Thread.sleep(shortestWait * 1000L)
        }
        throw last ?: IOException("no response")
    }

    /** Old tool outputs (e.g. a whole screen of text) are not needed again: keep them short to save tokens. */
    private fun compactHistory() {
        for (m in history) {
            if (m.optString("role") == "tool") {
                val c = m.optString("content")
                if (c.length > 160) m.put("content", c.take(160) + "…")
            }
        }
    }

    private fun trimHistory() {
        // Keep the conversation small; only cut at a plain user turn so tool calls and their results stay together.
        while (history.size > 16) {
            val idx = (1 until history.size).firstOrNull { history[it].optString("role") == "user" } ?: break
            repeat(idx) { history.removeAt(0) }
        }
    }

    private fun parseArgs(s: String): Map<String, Any?> = try {
        val o = JSONObject(s.ifBlank { "{}" })
        o.keys().asSequence().associateWith { k -> o.opt(k).takeUnless { it == JSONObject.NULL } }
    } catch (_: Exception) { emptyMap() }

    /** Text-to-speech friendly: no citation marks, links or markdown. */
    private fun clean(s: String) = s
        .replace(Regex("(?s)<think>.*?</think>"), "")
        .replace(Regex("【[^】]*】"), "")
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[*#_`>|]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Returns the reply to speak, including the leading emotion tag. Blocking. */
    fun ask(userText: String): String = synchronized(history) {
        prefs = config()
        if (prefs.apiKey.isBlank()) {
            return "[sad] Is build mein Groq ki API key nahi daali gayi hai, isliye abhi main sirf phone wale commands kar sakta hoon."
        }
        val owner = prefs.userId
        if (historyUser != owner) {
            // New person (or app restart): load this user's saved conversation from their Mind.
            history.clear()
            store?.turns(owner)?.forEach { (role, text) ->
                if (text.isNotBlank()) history.add(JSONObject().put("role", role).put("content", text))
            }
            historyUser = owner
        }
        trimHistory()
        compactHistory()
        val mark = history.size
        history.add(JSONObject().put("role", "user").put("content", userText))
        fun rollback() { while (history.size > mark) history.removeAt(history.size - 1) }
        fun done(reply: String): String { store?.addTurn(owner, userText, reply); return reply }
        try {
            repeat(8) {
                val resp = complete()
                val msg = resp.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                val content = msg.optString("content", "").takeUnless { msg.isNull("content") }.orEmpty()
                val calls = msg.optJSONArray("tool_calls")
                if (calls == null || calls.length() == 0) {
                    val reply = clean(content).ifBlank { "[calm] Ho gaya." }
                    history.add(JSONObject().put("role", "assistant").put("content", reply))
                    return done(reply)
                }
                val asst = JSONObject().put("role", "assistant").put("tool_calls", calls)
                if (content.isNotBlank()) asst.put("content", content)
                history.add(asst)
                var handoff: ToolOutcome? = null
                for (i in 0 until calls.length()) {
                    val call = calls.getJSONObject(i)
                    val fn = call.getJSONObject("function")
                    val name = fn.optString("name")
                    val out = try {
                        executor.execute(name, parseArgs(fn.optString("arguments")))
                    } catch (e: Throwable) {
                        ToolOutcome("ERROR: ${e.message}")
                    }
                    if (out.handoff) handoff = out
                    history.add(JSONObject().put("role", "tool").put("tool_call_id", call.optString("id"))
                        .put("name", name).put("content", out.result))
                }
                if (handoff != null) {
                    val say = handoff.handoffSpeech ?: "[calm] Theek hai."
                    history.add(JSONObject().put("role", "assistant").put("content",
                        say.ifBlank { "[calm] Theek hai, app ab voice se confirm kar raha hai." }))
                    return done(say)
                }
                prefs = config() // a tool may have added memories or switched user
            }
            return done("[calm] Kaam ho gaya.")
        } catch (e: ApiError) {
            rollback()
            return when {
                e.code == 401 || e.code == 403 -> "[sad] Groq API key galat ya band lag rahi hai. Nayi key ke saath app dobara build karna padega."
                e.code == 429 -> "[sad] Groq ki free limit is minute ke liye poori ho gayi. Ek minute baad phir poochiye."
                else -> "[sad] Server se problem aa gayi (${e.code}). Ek baar phir try kijiye."
            }
        } catch (e: IOException) {
            rollback()
            return "[sad] Internet connection check kijiye, main online nahi ja pa raha."
        } catch (e: Throwable) {
            rollback()
            return "[sad] Kuch gadbad ho gayi: ${e.message?.take(80)}"
        }
    }
}
