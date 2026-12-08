package com.ultron.assistant

import android.content.Context

/** Keys baked in at build time (secrets.properties). Nothing to type in the app. */
object Secrets {
    val groqKey: String get() = BuildConfig.GROQ_API_KEY
    val groqModel: String get() = BuildConfig.GROQ_MODEL.ifBlank { "openai/gpt-oss-120b" }
    val elevenKey: String get() = BuildConfig.ELEVENLABS_API_KEY
    val elevenVoiceId: String get() = BuildConfig.ELEVENLABS_VOICE_ID
    val hasClonedVoice get() = elevenKey.isNotBlank() && elevenVoiceId.isNotBlank()
}

/** User-facing settings stored in private SharedPreferences. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ultron", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    /** Id of the person currently talking to Ultron (selects their profile and Mind). */
    var currentUser: String
        get() = str("current_user", Mind.DEFAULT_ID)
        set(v) = put("current_user", v.ifBlank { Mind.DEFAULT_ID })

    // Profile values are stored per user. The first user also reads values saved before multi-user existed.
    private fun uk(k: String) = "$k@$currentUser"
    private fun ustr(k: String): String =
        sp.getString(uk(k), null) ?: if (currentUser == Mind.DEFAULT_ID) str(k, "") else ""
    private fun uput(k: String, v: String) = sp.edit().putString(uk(k), v).apply()

    /** "vosk" = offline, always-on, no beep. "google" = online recognizer (more accurate, may beep). */
    var sttEngine: String
        get() = str("stt_engine", "vosk")
        set(v) = put("stt_engine", v)

    /** Google recognizer language: en-IN = Hinglish (Roman), hi-IN = Hindi. */
    var speechLang: String
        get() = str("speech_lang", "en-IN")
        set(v) = put("speech_lang", v.trim().ifEmpty { "en-IN" })

    /** Name of the chosen Android TTS voice ("" = auto-pick a male voice). */
    var voiceName: String
        get() = str("voice_name", "")
        set(v) = put("voice_name", v)

    /** Base pitch – lower = heavier voice. */
    var voicePitch: Float
        get() = sp.getFloat("voice_pitch", 0.72f)
        set(v) = sp.edit().putFloat("voice_pitch", v).apply()

    var voiceRate: Float
        get() = sp.getFloat("voice_rate", 0.95f)
        set(v) = sp.edit().putFloat("voice_rate", v).apply()

    /** Use the ElevenLabs cloned voice when keys are built in. */
    var useClonedVoice: Boolean
        get() = sp.getBoolean("cloned_voice", true)
        set(v) = sp.edit().putBoolean("cloned_voice", v).apply()

    var wakeWord: String
        get() = str("wake_word_text", "ultron")
        set(v) = put("wake_word_text", v.trim().ifEmpty { "ultron" })

    var wakeWordRequired: Boolean
        get() = sp.getBoolean("wake_word", true)
        set(v) = sp.edit().putBoolean("wake_word", v).apply()

    var countryCode: String
        get() = str("country_code", "91")
        set(v) = put("country_code", v.filter { it.isDigit() }.ifEmpty { "91" })

    /** "sms" or "whatsapp" – used when the user doesn't say which app. */
    var defaultMsgApp: String
        get() = str("msg_app", "whatsapp")
        set(v) = put("msg_app", v)

    var confirmBeforeSend: Boolean
        get() = sp.getBoolean("confirm_send", true)
        set(v) = sp.edit().putBoolean("confirm_send", v).apply()

    /** Speak incoming calls / WhatsApp / SMS while hands-free is on. */
    var announce: Boolean
        get() = sp.getBoolean("announce", true)
        set(v) = sp.edit().putBoolean("announce", v).apply()

    var userName: String
        get() = ustr("user_name")
        set(v) = uput("user_name", v.trim())

    /** How Ultron should address the user: "Boss", "Rahul bhai", "Sir"… */
    var callName: String
        get() = ustr("call_name")
        set(v) = uput("call_name", v.trim())

    /** Free text the user writes about themself: city, work, family, likes… */
    var aboutMe: String
        get() = ustr("about_me")
        set(v) = uput("about_me", v.trim())

    /** How the user talks / wants Ultron to talk: "Haryanvi desi", "Mumbai tapori", "respectful"… */
    var talkStyle: String
        get() = ustr("talk_style")
        set(v) = uput("talk_style", v.trim())

    /** hinglish | hindi | english */
    var replyLanguage: String
        get() = ustr("reply_lang").ifBlank { "hinglish" }
        set(v) = uput("reply_lang", v)

    var profileAsked: Boolean
        get() = sp.getBoolean("profile_asked", false)
        set(v) = sp.edit().putBoolean("profile_asked", v).apply()

    var notes: String
        get() = str("notes", "")
        set(v) = put("notes", v)
}
