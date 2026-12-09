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

// Words Whisper should expect; also makes it write Hinglish in Roman letters and hear "Ultron" well.
const STT_PROMPT = "Ultron, aaj mausam kaisa hai? Ultron, mummy ko call karo. YouTube pe gaana chalao, WhatsApp kholo, torch on kar do.";
// Things Whisper sometimes "hears" in silence or noise.
const HALLUCINATIONS = /^(thank you|thanks for watching|subscribe|subtitles by|you|bye|\.|धन्यवाद|शुक्रिया)[.!]*$/i;
// "Ultron" written in Devanagari or Urdu letters -> "Ultron", so the app always finds its name.
const ULTRON_DEVANAGARI = /[उअऑ]?[पब]?[ुू]?ल्?[टतठ]्?र(?:ाउ|ाऊ|ॉ|ो|ौ|ा|ॅ)?न/g;
const ULTRON_URDU = /ال[ٹت]ر[وا]?ن/g;
const WAKE = /\b(ultron|altron|ultran|altran|ultrone|alton)\b/i;

const norm = (t) => t.toLowerCase().replace(/[^a-z0-9\u0900-\u097f ]/g, " ").replace(/\s+/g, " ").trim();
const PROMPT_NORM = norm(STT_PROMPT);
const PROMPT_WORDS = new Set(PROMPT_NORM.split(" "));

/**
 * With only a fan, hiss or music, Whisper sometimes writes (part of) the prompt, e.g. "Ultron, Instagram kholo".
 * Text made only of prompt words is checked once more without the prompt: if "Ultron" isn't there then, it was
 * made up from the prompt.
 */
function looksLikePrompt(text) {
  const n = norm(text);
  if (!n || !WAKE.test(n)) return false;
  // mostly prompt words, or the start of one ("Ultron, Wha.")
  const words = n.split(" ");
  const fromPrompt = words.filter((w) => PROMPT_WORDS.has(w) || [...PROMPT_WORDS].some((p) => w.length >= 2 && p.startsWith(w)));
  return PROMPT_NORM.includes(n) || fromPrompt.length >= Math.max(2, Math.ceil(words.length * 0.6));
}

async function whisper(env, audio, model, prompt) {
  const form = new FormData();
  form.append("file", new Blob([audio], { type: "audio/wav" }), "speech.wav");
  form.append("model", model);
  if (prompt) form.append("prompt", prompt);
  form.append("temperature", "0");
  form.append("response_format", "verbose_json");
  return fetch("https://api.groq.com/openai/v1/audio/transcriptions", {
    method: "POST",
    headers: { authorization: `Bearer ${env.GROQ_API_KEY}` },
    body: form,
  });
}

function textOf(d) {
  const segs = Array.isArray(d.segments) ? d.segments : null;
  // Drop pieces that are probably not speech at all.
  let text = segs
    ? segs.filter((s) => !(s.no_speech_prob > 0.6 && s.avg_logprob < -0.7)).map((s) => s.text).join(" ")
    : d.text || "";
  text = text.replace(ULTRON_DEVANAGARI, "Ultron").replace(ULTRON_URDU, "Ultron").replace(/\s+/g, " ").trim();
  return HALLUCINATIONS.test(text) || text === STT_PROMPT ? "" : text;
}

async function stt(request, env) {
  if (!env.GROQ_API_KEY) return json({ error: "brain_not_configured" }, 503);
  const audio = await request.arrayBuffer();
  if (audio.byteLength < 3200) return json({ text: "" });          // under 0.1 s
  if (audio.byteLength > 4_000_000) return json({ error: "too_long" }, 413);
  const models = (env.STT_MODELS || "whisper-large-v3-turbo,whisper-large-v3").split(",").map((m) => m.trim()).filter(Boolean);
  let last = null;
  for (const model of models) {
    const r = await whisper(env, audio, model, STT_PROMPT);
    if (r.ok) {
      const text = textOf(await r.json());
      if (looksLikePrompt(text)) {
        const check = await whisper(env, audio, model, null);
        if (check.ok) {
          const plain = textOf(await check.json());
          // "Ultron" really said: keep the clearer prompted text, unless it added words that weren't spoken
          // (only "Ultron" said, but "Ultron, WhatsApp kholo" written).
          const count = (t) => norm(t).split(" ").filter(Boolean).length;
          const keepPrompted = WAKE.test(plain) && count(text) <= count(plain) + 1;
          return json({ text: keepPrompted ? text : plain, model, checked: true });
        }
      }
      return json({ text, model });
    }
    last = r.status;
    if (r.status === 401 || r.status === 403) return json({ error: "brain_key_rejected" }, 502);
    if (r.status !== 429 && r.status < 500) return json({ error: "stt_failed", status: r.status }, 502);
  }
  return json({ error: last === 429 ? "rate_limited" : "stt_failed" }, last === 429 ? 429 : 502);
}
