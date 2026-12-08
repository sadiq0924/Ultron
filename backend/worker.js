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
    } catch (e) {
      return json({ error: "server_error", detail: String(e && e.message || e).slice(0, 200) }, 500);
    }
    return json({ error: "not_found" }, 404);
  },
};

async function chat(body, env) {
  if (!env.GROQ_API_KEY) return json({ error: "brain_not_configured" }, 503);
  const messages = Array.isArray(body.messages) ? body.messages : [];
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

async function tts(body, env) {
  if (!env.ELEVENLABS_API_KEY) return json({ error: "voice_not_configured" }, 503);
  const text = String(body.text || "").slice(0, 1500);
  if (!text.trim()) return json({ error: "no_text" }, 400);
  const clamp = (v, d) => (typeof v === "number" && v >= 0 && v <= 1 ? v : d);
  const voice = env.ELEVENLABS_VOICE_ID || DEFAULT_VOICE;
  const r = await fetch(`https://api.elevenlabs.io/v1/text-to-speech/${voice}?output_format=mp3_44100_128`, {
    method: "POST",
    headers: { "xi-api-key": env.ELEVENLABS_API_KEY, "content-type": "application/json", accept: "audio/mpeg" },
    body: JSON.stringify({
      text,
      model_id: env.ELEVENLABS_MODEL || "eleven_flash_v2_5",
      voice_settings: {
        stability: clamp(body.stability, 0.45),
        similarity_boost: 0.85,
        style: clamp(body.style, 0.3),
        use_speaker_boost: true,
      },
    }),
  });
  if (!r.ok) return json({ error: "voice_failed", status: r.status, detail: (await r.text()).slice(0, 200) }, 502);
  return new Response(r.body, { headers: { "content-type": "audio/mpeg" } });
}
