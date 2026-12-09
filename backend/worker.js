/**
 * Ultron backend (Cloudflare Worker).
 * All keys live here, never in the app:
 *   GROQ_API_KEY         – Groq key (required, the brain)
 *   ELEVENLABS_API_KEY   – ElevenLabs key (optional, Ultron's own voice)
 *   ELEVENLABS_VOICE_ID  – ElevenLabs voice id (optional, defaults to Ultron's voice)
 *   APP_TOKEN            – shared secret the app sends in X-App-Token (recommended)
 *   GROQ_MODELS          – optional comma list, tried in order when a model is rate limited
 *
 * Routes:
 *   GET  /health  -> {ok, brain, voice}
 *   POST /chat    -> {messages, tools}  => Groq chat-completion response
 *   POST /tts     -> {text, stability, style} => audio/mpeg
 *   POST /stt     -> WAV audio body => {text}   (Groq Whisper; hears "Ultron", Hinglish, app names)
 */

const DEFAULT_MODELS = "openai/gpt-oss-120b,openai/gpt-oss-20b,qwen/qwen3.8-27b";
const DEFAULT_VOICE = "AA997oQKgoifSmUaeVCr";
const GROQ_URL = "https://api.groq.com/openai/v1/chat/completions";

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json" } });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "GET" && (url.pathname === "/" || url.pathname === "/health")) {
      return json({
        ok: true,
        brain: !!env.GROQ_API_KEY,
        voice: !!env.ELEVENLABS_API_KEY,
      });
    }
    if (env.APP_TOKEN && request.headers.get("x-app-token") !== env.APP_TOKEN) {
      return json({ error: "unauthorized" }, 401);
    }
    try {
      if (request.method === "POST" && url.pathname === "/chat") return await chat(await request.json(), env);
      if (request.method === "POST" && url.pathname === "/tts") return await tts(await request.json(), env);
      if (request.method === "POST" && url.pathname === "/stt") return await stt(request, env);
    } catch (e) {
      return json({ error: "server_error", detail: String(e && e.message || e).slice(0, 200) }, 500);
    }
    return json({ error: "not_found" }, 404);
  },
};

// Who made Ultron. Kept on the server so it can be changed (env CREATOR_INFO) without a new APK.
const CREATOR_INFO = `About your maker: you, Ultron, were created by Sadiq Khan from Garhwa, Jharkhand, India. He runs the YouTube
channel "Blacky Series Chill" (BLACKYSERIESCHILL) and is on Instagram as sadiq_khan0921.
Whenever anyone asks who made, built, created or owns you (kisne banaya, tumhara malik/owner kaun hai), say it proudly
in your own words, e.g. "Mujhe Sadiq Khan ne banaya hai, Garhwa, Jharkhand se. Unka YouTube channel hai Blacky Series Chill."
When someone asks about "Sadiq Khan", "Sadiq", "Blacky Series Chill" or "tumhare creator/owner" (kaun hai, ke baare mein
batao) and does not clearly mean someone else (like "London ke mayor"), they mean your maker: answer only from this
note, warmly and with respect, and do NOT search the web. Example: "Sadiq kaun hai?" -> "Sadiq Khan mere creator hain!
Garhwa, Jharkhand se hain, YouTube pe Blacky Series Chill channel chalate hain, aur Instagram pe sadiq_khan0921." The internet
mostly shows other, famous people named Sadiq Khan (like the Mayor of London), who are not him.`;

async function chat(body, env) {
  if (!env.GROQ_API_KEY) return json({ error: "brain_not_configured" }, 503);
  const messages = Array.isArray(body.messages) ? body.messages.slice() : [];
  const creator = env.CREATOR_INFO || CREATOR_INFO;
  if (messages[0] && messages[0].role === "system" && typeof messages[0].content === "string") {
    messages[0] = { ...messages[0], content: `${messages[0].content}\n${creator}` };
  } else messages.unshift({ role: "system", content: creator });
  const tools = Array.isArray(body.tools) ? body.tools : [];
  if (messages.length === 0) return json({ error: "no_messages" }, 400);

  const models = (env.GROQ_MODELS || DEFAULT_MODELS).split(",").map((m) => m.trim()).filter(Boolean);
  let last = null;
  let shortestWait = Infinity;

  for (let round = 0; round < 2; round++) {
    for (const model of models) {
      const gptOss = model.startsWith("openai/gpt-oss");
      const payload = {
        model,
        messages,
        // Groq's built-in web search only runs on the gpt-oss models.
        tools: gptOss ? tools : tools.filter((t) => t.type === "function"),
        tool_choice: "auto",
        temperature: 0.7,
        max_completion_tokens: 700,
      };
      if (gptOss) payload.reasoning_effort = "low";
      else payload.reasoning_format = "hidden";

      for (let attempt = 0; attempt < 2; attempt++) {
        const r = await fetch(GROQ_URL, {
          method: "POST",
          headers: { authorization: `Bearer ${env.GROQ_API_KEY}`, "content-type": "application/json" },
          body: JSON.stringify(payload),
        });
        const text = await r.text();
        if (r.ok) return new Response(text, { headers: { "content-type": "application/json", "x-ultron-model": model } });
        last = { status: r.status, text };
        if (r.status === 401 || r.status === 403) return json({ error: "brain_key_rejected" }, 502);
        if (r.status === 400 && text.includes("tool_use_failed")) continue; // model wrote a broken tool call: ask again
        if (r.status === 429) {
          const wait = Math.ceil(parseFloat(r.headers.get("retry-after") || "1")) || 1;
          shortestWait = Math.min(shortestWait, wait);
        } else if (r.status >= 500) {
          await sleep(300);
        } else if (r.status === 400 && !text.includes("model")) {
          return json({ error: "bad_request", detail: text.slice(0, 300) }, 400);
        }
        break; // next model (each model has its own per-minute budget)
      }
    }
    // Everything is rate limited: wait once for the soonest refill, if it is short.
    if (!last || last.status !== 429 || shortestWait > 10) break;
    await sleep(shortestWait * 1000);
  }
  if (last && last.status === 429) return json({ error: "rate_limited", retry_after: shortestWait }, 429);
  return json({ error: "upstream", status: last ? last.status : 0, detail: last ? last.text.slice(0, 300) : "" }, 502);
}

// Sounds the expressive model can make; the fast model can't, so they are removed for it.
const SOUND_TAGS = /\[(laughs|chuckles|sighs|whispers|gasps)\]/gi;
// How each emotion is delivered by the expressive model (eleven_v3 audio tags).
const EMOTION_TAG = {
  happy: "[cheerfully]", excited: "[excited]", calm: "[calmly]", caring: "[warmly]",
  sad: "[sadly]", serious: "[seriously]", funny: "[playfully]", angry: "[annoyed]",
};

async function speech(env, voice, model, text, settings) {
  return fetch(`https://api.elevenlabs.io/v1/text-to-speech/${voice}?output_format=mp3_44100_128`, {
    method: "POST",
    headers: { "xi-api-key": env.ELEVENLABS_API_KEY, "content-type": "application/json", accept: "audio/mpeg" },
    body: JSON.stringify({ text, model_id: model, voice_settings: settings }),
  });
}

async function tts(body, env) {
  if (!env.ELEVENLABS_API_KEY) return json({ error: "voice_not_configured" }, 503);
  const text = String(body.text || "").slice(0, 1500);
  if (!text.trim()) return json({ error: "no_text" }, 400);
  const clamp = (v, d) => (typeof v === "number" && v >= 0 && v <= 1 ? v : d);
  const voice = env.ELEVENLABS_VOICE_ID || DEFAULT_VOICE;
  const emotion = String(body.emotion || "calm").toLowerCase();
  const plain = text.replace(SOUND_TAGS, " ").replace(/\s+/g, " ").trim();

  // Conversation replies: the expressive model really laughs, sighs and changes its tone with the emotion.
  const expressiveModel = env.ELEVENLABS_EXPRESSIVE_MODEL || "eleven_v3";
  if (body.expressive === true && expressiveModel !== "off") {
    const tagged = `${EMOTION_TAG[emotion] || ""} ${text}`.trim();
    // eleven_v3 accepts only 0 (creative), 0.5 (natural) or 1 (robust) stability.
    const stability = emotion === "excited" || emotion === "funny" ? 0.0 : 0.5;
    const r = await speech(env, voice, expressiveModel, tagged, { stability, similarity_boost: 0.85, use_speaker_boost: true });
    if (r.ok) return new Response(r.body, { headers: { "content-type": "audio/mpeg", "x-voice-model": expressiveModel } });
    // otherwise fall through to the fast model
  }

  // Short confirmations ("Instagram khol raha hoon"): the fast model, emotion through stability/style.
  const fastModel = env.ELEVENLABS_MODEL || "eleven_turbo_v2_5";
  const r = await speech(env, voice, fastModel, plain || text, {
    stability: clamp(body.stability, 0.45),
    similarity_boost: 0.85,
    style: clamp(body.style, 0.3),
    use_speaker_boost: true,
  });
  if (!r.ok) return json({ error: "voice_failed", status: r.status, detail: (await r.text()).slice(0, 200) }, 502);
  return new Response(r.body, { headers: { "content-type": "audio/mpeg", "x-voice-model": fastModel } });
}

// No prompt on purpose: with a prompt like "Ultron, Instagram kholo", Whisper writes that very sentence when it
// hears only a fan, hiss or music, and Ultron would wake up and act on its own.
// Things Whisper writes for noise, breathing or silence.
const HALLUCINATIONS = /^(thank you|thanks for watching|subscribe|subtitles by|you|bye|so|oh|uh|um|hmm+|ah|i'm sorry|\.+|धन्यवाद|शुक्रिया)[.!?]*$/i;
// "Ultron" written in Devanagari (उल्ट्रॉन, अल्ट्रोन, उल्त्रोन …) -> "Ultron", so the app always finds its name.
const ULTRON_DEVANAGARI = /[उअऑ]?[पब]?[ुू]?ल्?[टतठ]्?र(?:ाउ|ाऊ|ॉ|ो|ौ|ा|ॅ)?न/g;
// …and in Urdu letters (Whisper sometimes writes Hindi speech in Urdu script): الٹرون, الٹران, الترون
const ULTRON_URDU = /ال[ٹت]ر[وا]?ن/g;
const ARABIC_SCRIPT = /[\u0600-\u06FF]/;

const WAKE = /\b(ultron|altron|ultran|altran|ultrone|alton)\b/i;

async function commandPass(env, audio) {
  try {
    const r = await whisper(env, audio, env.STT_COMMAND_MODEL || "whisper-large-v3", "hi");
    if (!r.ok) return null;
    const d = await r.json();
    let t = (d.text || "").replace(ULTRON_DEVANAGARI, "Ultron").replace(/\s+/g, " ").trim();
    if (!t || HALLUCINATIONS.test(t)) return null;
    if (WAKE.test(t)) return t;
    // The name came out garbled ("अल्टर ऑन", "Oldron", "अल्ट्रा"): put it back.
    const words = t.split(" ");
    if (/^(अल|उल|ऑल|ओल|पुल|old|alt|ult|ol)/i.test(words[0])) words.shift();
    const rest = words.join(" ").replace(/^[,.!?।\s]+/, "");
    return rest ? `Ultron, ${rest}` : null;
  } catch (_) {
    return null;
  }
}

async function whisper(env, audio, model, language) {
  const form = new FormData();
  form.append("file", new Blob([audio], { type: "audio/wav" }), "speech.wav");
  form.append("model", model);
  form.append("temperature", "0");
  form.append("response_format", "verbose_json");
  if (language) form.append("language", language);
  return fetch("https://api.groq.com/openai/v1/audio/transcriptions", {
    method: "POST",
    headers: { authorization: `Bearer ${env.GROQ_API_KEY}` },
    body: form,
  });
}

async function stt(request, env) {
  if (!env.GROQ_API_KEY) return json({ error: "brain_not_configured" }, 503);
  const audio = await request.arrayBuffer();
  if (audio.byteLength < 3200) return json({ text: "" });          // under 0.1 s
  if (audio.byteLength > 4_000_000) return json({ error: "too_long" }, 413);
  const models = (env.STT_MODELS || "whisper-large-v3-turbo,whisper-large-v3").split(",").map((m) => m.trim()).filter(Boolean);
  let last = null;
  for (const model of models) {
    let r = await whisper(env, audio, model, null);
    if (r.ok) {
      let d = await r.json();
      // Hindi speech written in Urdu letters can't be read by the app: ask again for Hindi (Devanagari).
      if (ARABIC_SCRIPT.test(d.text || "")) {
        const again = await whisper(env, audio, model, "hi");
        if (again.ok) d = await again.json();
      }
      const segs = Array.isArray(d.segments) ? d.segments : null;
      // Drop only pieces that are clearly not speech; ordinary Hinglish often has low-ish confidence.
      let text = segs
        ? segs.filter((s) => !((s.no_speech_prob > 0.6 && s.avg_logprob < -0.7) || s.avg_logprob < -1.6 || s.compression_ratio > 2.6))
            .map((s) => s.text).join(" ")
        : d.text || "";
      text = text.replace(ULTRON_DEVANAGARI, "Ultron").replace(ULTRON_URDU, "Ultron").replace(/\s+/g, " ").trim();
      if (HALLUCINATIONS.test(text)) text = "";
      // "Ultron" was said together with a command: listen to the command again with the bigger model in Hindi,
      // which gets Hinglish verbs right ("kholo", "call karo", "kar do") far more often. Only done after the name
      // was heard, so noise can't make it up.
      if (WAKE.test(text) && text.split(" ").length > 1) {
        const better = await commandPass(env, audio);
        if (better) return json({ text: better, model, pass: 2 });
      }
      return json({ text, model });
    }
    last = r.status;
    if (r.status === 401 || r.status === 403) return json({ error: "brain_key_rejected" }, 502);
    if (r.status !== 429 && r.status < 500) return json({ error: "stt_failed", status: r.status }, 502);
  }
  return json({ error: last === 429 ? "rate_limited" : "stt_failed" }, last === 429 ? 429 : 502);
}
