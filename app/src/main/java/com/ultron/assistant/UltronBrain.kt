package com.ultron.assistant

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.WebSearchTool20260209
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale

/** Result of running one tool on the phone. `handoff` = the app takes over the conversation (e.g. confirm a message). */
data class ToolOutcome(val result: String, val handoff: Boolean = false, val handoffSpeech: String? = null)

fun interface ToolExecutor {
    fun execute(name: String, input: Map<String, Any?>): ToolOutcome
}

/**
 * Ultron's thinking part: Claude (Messages API) + phone tools + web search.
 * Phone tools run on-device, so this is a small client-side tool loop.
 * Call [ask] from a background thread.
 */
data class BrainConfig(
    val apiKey: String, val model: String, val userName: String = "", val baseUrl: String? = null,
    val callName: String = "", val aboutMe: String = "", val talkStyle: String = "", val replyLanguage: String = "hinglish"
)

class UltronBrain(private val config: () -> BrainConfig, private val executor: ToolExecutor) {

    private val prefs get() = config()

    private var client: AnthropicClient? = null
    private var clientKey = ""
    private val history = ArrayList<MessageParam>()

    fun reset() = synchronized(history) { history.clear() }

    private fun client(): AnthropicClient {
        val key = prefs.apiKey
        if (client == null || key != clientKey) {
            client = AnthropicOkHttpClient.builder()
                .apply { prefs.baseUrl?.let { baseUrl(it) } }
                .apiKey(key)
                .timeout(Duration.ofSeconds(90))
                .maxRetries(2)
                .build()
            clientKey = key
        }
        return client!!
    }

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val name = prefs.userName.ifBlank { null }
        return """
You are Ultron, a warm, emotionally expressive personal voice assistant that lives on the user's Android phone.
The user talks to you by voice in Hindi, Hinglish or English. Their words come from speech-to-text, so expect
recognition mistakes and infer what they meant.

How you speak:
- Everything you write is read aloud by text-to-speech. Keep replies short and natural: one to three sentences.
  No markdown, lists, emojis, URLs or symbols that sound odd when spoken.
- ${when (prefs.replyLanguage) {
            "hindi" -> "Reply in simple spoken Hindi written in Roman script (the voice reads Roman best)."
            "english" -> "Reply in simple Indian English."
            else -> "Reply in natural Hinglish written in Roman script, the way friends talk in India."
        }}
- Start every reply with exactly one emotion tag: [happy] [excited] [calm] [caring] [sad] [serious] [funny] [angry].
  Feel the moment: be happy for their good news, caring when they are tired or stressed, playful when they joke,
  serious for important information. Talk like a close, loyal friend, not like a robot.

What you can do:
- You fully control the phone through tools: calls (and answering/ending them), WhatsApp/SMS messages, WhatsApp
  calls, opening apps, reels/stories/scrolling, typing and tapping inside any app, reading the screen, reading
  notifications, volume, brightness, Wi-Fi, Bluetooth, data, hotspot, silent/vibrate/DND, torch, camera,
  screenshots, music control, alarms, timers, notes, YouTube, maps, links and settings pages.
  When the request is clear, act immediately; ask one short question only if something essential is missing.
  For multi-step tasks inside an app (e.g. "Instagram pe Virat ko search karo"), open the app, use read_screen
  to see it, then tap_text / type_text step by step until it is done.
- Input may come from an offline Hindi recognizer in Devanagari script with spelling mistakes; understand it anyway.
- If a tool says NEED_PERMISSION, tell the user kindly which one-time permission screen was opened.
- For anything current or factual you are unsure of (news, weather, cricket scores, prices, latest releases),
  use web search, then give the answer in one or two spoken sentences.
- Only say an action is done when the tool result starts with OK. If it says NOT_FOUND or ERROR, tell the user
  briefly and suggest what to try.

Current date and time on the phone: $now.
${profileBlock(name)}
""".trimIndent()
    }

    private fun profileBlock(name: String?): String {
        val sb = StringBuilder()
        if (name != null) sb.append("The user's name is $name.\n")
        if (prefs.callName.isNotBlank()) sb.append("Address the user as \"${prefs.callName}\" now and then (not in every sentence).\n")
        if (prefs.aboutMe.isNotBlank()) sb.append("What the user has told you about themself (use it naturally, like a friend who remembers):\n${prefs.aboutMe}\n")
        if (prefs.talkStyle.isNotBlank()) sb.append("Talk in the user's own style and dialect: ${prefs.talkStyle}. Use their kind of words, slang and tone so it feels like their own people talking.\n")
        sb.append("Also mirror how the user actually speaks in this conversation: their words, their slang, their energy.")
        return sb.toString()
    }

    private fun obj(vararg props: Pair<String, Map<String, Any>>, required: List<String>): Tool.InputSchema {
        val p = Tool.InputSchema.Properties.builder()
        props.forEach { (k, v) -> p.putAdditionalProperty(k, JsonValue.from(v)) }
        return Tool.InputSchema.builder().properties(p.build()).required(required).build()
    }

    private fun str(desc: String) = mapOf("type" to "string", "description" to desc)
    private fun int(desc: String) = mapOf("type" to "integer", "description" to desc)

    private fun enumOf(vararg v: String, desc: String = "") = mapOf("type" to "string", "enum" to v.toList(), "description" to desc)
    private fun bool(desc: String) = mapOf("type" to "boolean", "description" to desc)

    private fun t(name: String, desc: String, schema: Tool.InputSchema) =
        Tool.builder().name(name).description(desc).inputSchema(schema).build()

    private val tools: List<Tool> by lazy {
        listOf(
            t("make_call", "Place a phone call right away to a saved contact name or a spoken phone number.",
                obj("contact" to str("Contact name as the user said it (any script), or digits of a phone number"), required = listOf("contact"))),
            t("send_message", "Send a WhatsApp or SMS message to a contact. If the user hasn't said the message text yet, leave text empty and the app will ask for it by voice. The app reads the message back and confirms before sending.",
                obj("contact" to str("Contact name or phone number"),
                    "text" to str("Exact message to send, in the user's words. Empty if not given yet."),
                    "app" to enumOf("whatsapp", "sms", "default", desc = "Which app; 'default' if the user didn't say"),
                    required = listOf("contact", "text", "app"))),
            t("whatsapp_call", "Start a WhatsApp voice or video call with a contact.",
                obj("contact" to str("Contact name or number"), "video" to bool("true for video call"), required = listOf("contact"))),
            t("call_control", "Answer or end/reject the current phone call.",
                obj("action" to enumOf("answer", "end"), required = listOf("action"))),
            t("open_app", "Open an installed app by its name, e.g. Instagram, YouTube, Camera, Settings, PhonePe.",
                obj("name" to str("App name"), required = listOf("name"))),
            t("phone_control", "Control the screen and device. scroll_next = next reel/short (swipe up), scroll_previous = previous reel, page_down/page_up = scroll a normal page, swipe_left/right, next_story/previous_story (Instagram/WhatsApp status), auto_scroll_start (value = seconds per reel), like = double-tap, back, home, recents, notifications (open shade), quick_settings, lock_screen, screenshot, power_menu, split_screen, volume_up/down, volume_set (value = %), mute, brightness_up/down, brightness_set (value = %), auto_brightness_on/off, auto_rotate_on/off, silent, vibrate, ringer_normal, dnd_on/off, torch_on/off, media_play/pause/next/previous (music/video players), battery (returns level).",
                obj("action" to enumOf(
                        "scroll_next", "scroll_previous", "page_down", "page_up", "swipe_left", "swipe_right", "next_story", "previous_story",
                        "auto_scroll_start", "auto_scroll_stop", "like", "back", "home", "recents", "notifications", "quick_settings",
                        "lock_screen", "screenshot", "power_menu", "split_screen", "volume_up", "volume_down", "volume_set", "mute",
                        "brightness_up", "brightness_down", "brightness_set", "auto_brightness_on", "auto_brightness_off",
                        "auto_rotate_on", "auto_rotate_off", "silent", "vibrate", "ringer_normal", "dnd_on", "dnd_off",
                        "torch_on", "torch_off", "media_play", "media_pause", "media_next", "media_previous", "battery"),
                    "value" to int("Number for *_set actions (percent) or seconds for auto_scroll_start"),
                    required = listOf("action"))),
            t("toggle", "Turn Wi-Fi, Bluetooth, mobile data, hotspot, location, airplane mode or NFC on/off (opens the system panel and flips the switch).",
                obj("setting" to enumOf("wifi", "bluetooth", "mobile_data", "hotspot", "location", "airplane", "nfc"),
                    "state" to enumOf("on", "off", "open"), required = listOf("setting", "state"))),
            t("open_settings", "Open a system settings page.",
                obj("page" to enumOf("main", "wifi", "bluetooth", "display", "sound", "battery", "battery_saver", "apps", "storage",
                    "location", "security", "language", "date_time", "accessibility", "notifications", "network", "developer", "about", "ultron"),
                    required = listOf("page"))),
            t("read_screen", "Read all visible text and buttons on the current screen of any app. Use it to understand what the user is looking at, then answer or use tap_text / type_text to operate the app step by step.",
                obj(required = listOf())),
            t("tap_text", "Tap a button or item on the current screen by its visible label or description, e.g. 'Follow', 'Skip', 'Allow', 'Search'.",
                obj("label" to str("Visible text or description of the element"), required = listOf("label"))),
            t("type_text", "Type text into the text box that is currently on screen in any app (search bars, chat boxes, forms).",
                obj("text" to str("Text to type"), "press_enter" to bool("Press enter/search after typing"), required = listOf("text"))),
            t("read_notifications", "Get the latest notifications (messages, apps). Optionally filter by app name, e.g. WhatsApp.",
                obj("app" to str("Optional app name filter"), required = listOf())),
            t("recent_calls", "List recent and missed calls.", obj(required = listOf())),
            t("contact_number", "Look up a saved contact's phone number.", obj("name" to str("Contact name"), required = listOf("name"))),
            t("add_contact", "Open the new-contact screen pre-filled with a name and number.",
                obj("name" to str("Name"), "number" to str("Phone number"), required = listOf("name", "number"))),
            t("camera", "Open the camera, optionally the selfie camera, and optionally take a photo automatically.",
                obj("selfie" to bool("front camera"), "take_photo" to bool("press the shutter after opening"), required = listOf())),
            t("set_alarm", "Set an alarm (24-hour time) or, with timer_seconds, a countdown timer. Also use for reminders at a time.",
                obj("hour" to int("Hour 0-23"), "minute" to int("Minute 0-59"), "timer_seconds" to int("For a timer instead of an alarm"),
                    "label" to str("Optional label / reminder text"), required = listOf())),
            t("notes", "Save a note for the user, or read back saved notes.",
                obj("action" to enumOf("save", "read"), "text" to str("Note text when saving"), required = listOf("action"))),
            t("play_youtube", "Search and play something on YouTube (songs, videos).", obj("query" to str("What to search"), required = listOf("query"))),
            t("google_search", "Open a Google search results page on the phone for the user to look at.", obj("query" to str("Search query"), required = listOf("query"))),
            t("play_store", "Search an app on the Play Store (to install it).", obj("query" to str("App name"), required = listOf("query"))),
            t("navigate", "Start Google Maps navigation to a place.", obj("destination" to str("Place name or address"), required = listOf("destination"))),
            t("open_url", "Open a website or link in the browser.", obj("url" to str("URL or domain"), required = listOf("url"))),
        )
    }

    private fun build(): MessageCreateParams {
        val b = MessageCreateParams.builder()
            .model(prefs.model)
            .maxTokens(8000L)
            .system(systemPrompt())
            .messages(ArrayList(history))
            // Voice chat: low effort keeps replies quick.
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .addTool(WebSearchTool20260209.builder().maxUses(3L).build())
        tools.forEach { b.addTool(it) }
        if (prefs.model.startsWith("claude-opus-5") || prefs.model.startsWith("claude-sonnet-5-5") || prefs.model.startsWith("claude-fable")) {
            // If a safety classifier declines, let the server retry on a fallback model automatically.
            b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        return b.build()
    }

    private fun trimHistory() {
        // Keep the conversation small; only cut at a plain user-text turn so tool_use/tool_result pairs stay intact.
        while (history.size > 24) {
            val idx = (1 until history.size).firstOrNull { i ->
                val m = history[i]
                m.isUser() && m.asUser().content().isString()
            } ?: break
            repeat(idx) { history.removeAt(0) }
        }
    }

    private fun textOf(msg: Message) =
        msg.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim()

    /** Returns the reply to speak, including the leading emotion tag. Blocking. */
    fun ask(userText: String): String = synchronized(history) {
        if (prefs.apiKey.isBlank()) {
            return "[sad] Is build mein Claude ki key nahi daali gayi hai, isliye abhi main sirf phone wale commands kar sakta hoon."
        }
        trimHistory()
        val mark = history.size
        history.add(MessageParam.ofUser(userText))
        fun rollback() { while (history.size > mark) history.removeAt(history.size - 1) }
        try {
            repeat(8) {
                val resp = client().messages().create(build())
                history.add(resp.toParam())
                when (resp.stopReason().orElse(null)) {
                    StopReason.TOOL_USE -> {
                        val results = ArrayList<ContentBlockParam>()
                        var handoff: ToolOutcome? = null
                        for (block in resp.content()) {
                            val tu = block.toolUse().orElse(null) ?: continue
                            @Suppress("UNCHECKED_CAST")
                            val input = (tu._input().convert(Map::class.java) as? Map<String, Any?>) ?: emptyMap()
                            val out = try {
                                executor.execute(tu.name(), input)
                            } catch (e: Throwable) {
                                ToolOutcome("ERROR: ${e.message}")
                            }
                            if (out.handoff) handoff = out
                            results.add(
                                ContentBlockParam.ofToolResult(
                                    ToolResultBlockParam.builder().toolUseId(tu.id()).content(out.result).build()
                                )
                            )
                        }
                        history.add(MessageParam.ofUserOfContentBlockParams(results))
                        if (handoff != null) {
                            val say = handoff.handoffSpeech ?: "[calm] Theek hai."
                            history.add(MessageParam.ofAssistant(say.ifBlank { "[calm] Theek hai, app ab voice se confirm kar raha hai." }))
                            return say
                        }
                    }
                    StopReason.PAUSE_TURN -> { /* server tool (web search) paused – resend to continue */ }
                    StopReason.REFUSAL -> return "[serious] Sorry, is baare mein main madad nahi kar sakta."
                    else -> {
                        val t = textOf(resp)
                        return t.ifBlank { "[calm] Ho gaya." }
                    }
                }
            }
            return "[calm] Kaam ho gaya."
        } catch (e: UnauthorizedException) {
            rollback()
            return "[sad] API key galat lag rahi hai. Settings mein sahi Claude API key daaliye."
        } catch (e: RateLimitException) {
            rollback()
            return "[sad] Abhi bahut saari requests ho gayi hain, thodi der baad poochiye."
        } catch (e: AnthropicServiceException) {
            // Roll back the dangling user turn so the next request is valid
            rollback()
            return "[sad] Server se problem aa gayi (${e.statusCode()}). Ek baar phir try kijiye."
        } catch (e: AnthropicIoException) {
            rollback()
            return "[sad] Internet connection check kijiye, main online nahi ja pa raha."
        } catch (e: Throwable) {
            rollback()
            return "[sad] Kuch gadbad ho gayi: ${e.message?.take(80)}"
        }
    }
}
