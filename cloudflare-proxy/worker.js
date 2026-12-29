/**
 * @deprecated CONSOLIDATED INTO `cloudflare-smart-gateway/` (Apex AI Smart Gateway v2.0.0).
 * All routes including `/v1/audio/speech` (multi-voice neural TTS + MeloTTS fallback) and
 * Workers AI Llama fallback are now served by `cloudflare-smart-gateway/src/index.ts`.
 * Keep this file only for historical reference; deploy from `cloudflare-smart-gateway/`.
 *
 * Legacy Cloudflare Worker Smart Proxy for SUPER MIXED MULTI MODEL ($0.00 Free Tier).
 * Powers:
 *   - LUMINA APEX-X  : POST /v1/images/generations (FLUX.1-Schnell -> FLUX.2-Klein-4B -> Leonardo Phoenix 1.0)
 *   - CHRONOS APEX-V : POST /v1/audio/speech       (@cf/myshell-ai/melotts free TTS boost)
 *   - Playground/LLM : POST /v1/chat/completions   (Multi-provider LLM router when upstream secrets are configured)
 *   - Health         : GET  /v1/health
 *
 * Security:
 *   - Requires `Authorization: Bearer <APP_CLIENT_TOKEN>` on all generation routes.
 *   - Zero hardcoded secrets. Configure via `npx wrangler secret put <NAME>`.
 */

const IMAGE_MODEL_CHAIN = [
  "@cf/black-forest-labs/flux-1-schnell",
  "@cf/black-forest-labs/flux-2-klein-4b",
  "@cf/leonardo/phoenix-1.0"
];

const TTS_MODEL = "@cf/myshell-ai/melotts";

function corsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Authorization, Content-Type",
    "Access-Control-Expose-Headers": "X-Gateway-Provider"
  };
}

function redactSecrets(message, env) {
  let out = String(message || "Upstream request failed.");
  out = out.replace(/Bearer\s+[A-Za-z0-9._\-]+/gi, "Bearer [REDACTED]");
  out = out.replace(/Basic\s+[A-Za-z0-9+/=]{6,}/gi, "Basic [REDACTED]");
  out = out.replace(/([?&](?:key|api_key|apiKey)=)[^&\s"'<>]+/gi, "$1[REDACTED]");
  out = out.replace(/\b(gsk_|sk-or-|sk-|nvapi-|csk-|AIza|ghp_)[A-Za-z0-9._\-]{6,}\b/g, "[REDACTED_KEY]");
  const secrets = env
    ? [env.APP_CLIENT_TOKEN, env.GATEWAY_CLIENT_TOKEN, env.GROQ_API_KEY, env.CEREBRAS_API_KEY, env.OPENROUTER_API_KEY]
    : [];
  for (const raw of secrets) {
    const s = typeof raw === "string" ? raw.trim() : "";
    if (s.length >= 6 && out.includes(s)) {
      out = out.split(s).join("[REDACTED]");
    }
  }
  return out.slice(0, 500);
}

function jsonResponse(payload, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...corsHeaders()
    }
  });
}

function constantTimeEqual(a, b) {
  const enc = new TextEncoder();
  const ba = enc.encode(a);
  const bb = enc.encode(b);
  let diff = ba.length ^ bb.length;
  const max = Math.max(ba.length, bb.length);
  for (let i = 0; i < max; i++) {
    diff |= (ba[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

function requireBearerAuth(request, env) {
  const expectedToken = (env.APP_CLIENT_TOKEN || env.GATEWAY_CLIENT_TOKEN || "").trim();
  if (!expectedToken) {
    return jsonResponse(
      { error: { message: "APP_CLIENT_TOKEN secret is not configured on this Worker." } },
      503
    );
  }
  const authHeader = request.headers.get("Authorization") || "";
  const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (!match || !constantTimeEqual(match[1].trim(), expectedToken)) {
    return jsonResponse({ error: { message: "Unauthorized" } }, 401);
  }
  return null;
}

function toBase64(data) {
  if (typeof data === "string" && data.trim().length > 0) return data.trim();
  if (data && typeof data === "object" && typeof data.image === "string") return data.image.trim();
  if (data && typeof data === "object" && typeof data.audio === "string") return data.audio.trim();
  if (data instanceof Uint8Array || data instanceof ArrayBuffer) {
    const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
    let bin = "";
    const chunk = 0x8000;
    for (let i = 0; i < bytes.byteLength; i += chunk) {
      bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
  }
  return null;
}

async function handleImageGeneration(request, env) {
  const authError = requireBearerAuth(request, env);
  if (authError) return authError;

  const contentType = (request.headers.get("Content-Type") || "").toLowerCase();
  let prompt = "";
  let width = 1024;
  let height = 1024;
  let guidance = 3.5;
  let seed = undefined;
  let steps = 4;
  let negativePrompt = "";
  let refImageB64 = null;
  let refImageBlob = null;
  let preferred = "";

  if (contentType.includes("multipart/form-data")) {
    try {
      const form = await request.formData();
      prompt = String(form.get("prompt") || "").trim();
      width = Number(form.get("width")) || 1024;
      height = Number(form.get("height")) || 1024;
      if (form.has("guidance")) guidance = Number(form.get("guidance")) || 3.5;
      if (form.has("seed") && form.get("seed") !== "") seed = Number(form.get("seed"));
      if (form.has("negative_prompt")) negativePrompt = String(form.get("negative_prompt") || "").trim();
      if (form.has("model")) {
        const m = String(form.get("model") || "").trim();
        if (m.startsWith("@cf/")) preferred = m;
      }
      const imgFile = form.get("input_image_0");
      if (imgFile && typeof imgFile === "object" && typeof imgFile.arrayBuffer === "function") {
        refImageBlob = imgFile;
      }
    } catch {
      return jsonResponse({ error: { message: "Invalid multipart/form-data body." } }, 400);
    }
  } else {
    let body;
    try {
      body = await request.json();
    } catch {
      return jsonResponse({ error: { message: "Invalid JSON body." } }, 400);
    }
    prompt = String(body.prompt || "").trim();
    steps = Math.max(4, Math.min(Number(body.steps) || 4, 8));
    width = Number(body.width) || 1024;
    height = Number(body.height) || 1024;
    if (body.guidance !== undefined) guidance = Number(body.guidance) || 3.5;
    if (body.seed !== undefined && body.seed !== null) seed = Number(body.seed);
    negativePrompt = typeof body.negative_prompt === "string" ? body.negative_prompt.trim() : "";
    refImageB64 = typeof body.image === "string" && body.image.trim().length > 0 ? body.image.trim() : null;
    preferred = typeof body.model === "string" && body.model.startsWith("@cf/") ? body.model.trim() : "";
  }

  if (!prompt) {
    return jsonResponse({ error: { message: "prompt is required." } }, 400);
  }

  if (!env.AI || typeof env.AI.run !== "function") {
    return jsonResponse({ error: { message: "Missing [ai] binding in wrangler.toml." } }, 503);
  }

  width = Math.max(256, Math.min(width, 1920));
  height = Math.max(256, Math.min(height, 1920));

  // Prefer flux-2-klein-4b first if user attached a reference image
  const orderedChain = (refImageB64 || refImageBlob)
    ? [preferred, "@cf/black-forest-labs/flux-2-klein-4b", "@cf/black-forest-labs/flux-2-klein-9b", ...IMAGE_MODEL_CHAIN]
    : [preferred, ...IMAGE_MODEL_CHAIN];
  const chain = orderedChain.filter((v, i, a) => v && a.indexOf(v) === i);

  let lastErr = "All image models failed.";
  for (const model of chain) {
    try {
      let result;
      if (model.includes("flux-2-klein")) {
        const fd = new FormData();
        fd.append("prompt", prompt);
        fd.append("width", String(width));
        fd.append("height", String(height));
        fd.append("guidance", String(guidance));
        if (seed !== undefined && Number.isFinite(seed)) fd.append("seed", String(Math.floor(seed)));
        if (refImageBlob) {
          fd.append("input_image_0", refImageBlob, "reference.png");
        }
        const serialized = new Response(fd);
        result = await env.AI.run(model, {
          multipart: {
            body: serialized.body,
            contentType: serialized.headers.get("content-type")
          }
        });
      } else {
        const inputs = model.includes("flux-1-schnell")
          ? {
              prompt: prompt.slice(0, 2048),
              num_steps: Math.max(1, Math.min(steps, 8))
            }
          : {
              prompt,
              width: Math.min(width, 1280),
              height: Math.min(height, 1280),
              num_steps: Math.min(steps * 3, 25),
              ...(negativePrompt ? { negative_prompt: negativePrompt } : {})
            };
        result = await env.AI.run(model, inputs);
      }
      const b64 = toBase64(result);
      if (b64) {
        return jsonResponse({
          created: Math.floor(Date.now() / 1000),
          engine: "LUMINA APEX-X",
          backend_model: model,
          model_used: model,
          data: [{ b64_json: b64 }]
        });
      }
    } catch (err) {
      lastErr = redactSecrets(err && err.message ? err.message : String(err), env);
    }
  }
  return jsonResponse({ error: { message: redactSecrets(lastErr, env) } }, 502);
}

async function handleSpeechSynthesis(request, env) {
  const authError = requireBearerAuth(request, env);
  if (authError) return authError;

  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: { message: "Invalid JSON body." } }, 400);
  }

  const text = String(body.input || body.text || "").trim();
  if (!text) {
    return jsonResponse({ error: { message: "input text is required." } }, 400);
  }

  if (!env.AI || typeof env.AI.run !== "function") {
    return jsonResponse({ error: { message: "Missing [ai] binding in wrangler.toml." } }, 503);
  }

  const langRaw = String(body.lang || body.language || "EN").toUpperCase();
  const allowedLang = ["EN", "ES", "FR", "ZH", "JP", "KR"].includes(langRaw) ? langRaw : "EN";

  try {
    const result = await env.AI.run(TTS_MODEL, {
      prompt: text.slice(0, 600),
      lang: allowedLang
    });
    const b64 = toBase64(result);
    if (!b64) {
      return jsonResponse({ error: { message: "TTS returned empty audio payload." } }, 502);
    }
    return jsonResponse({
      created: Math.floor(Date.now() / 1000),
      engine: "CHRONOS APEX-V",
      backend_model: TTS_MODEL,
      audio_b64: b64,
      format: "mp3"
    });
  } catch (err) {
    const msg = redactSecrets(err && err.message ? err.message : String(err), env);
    return jsonResponse({ error: { message: msg } }, 502);
  }
}

async function handleChatCompletions(request, env) {
  const authError = requireBearerAuth(request, env);
  if (authError) return authError;

  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ error: { message: "Invalid JSON body." } }, 400);
  }

  const messages = Array.isArray(body.messages) ? body.messages : [];
  if (messages.length === 0) {
    return jsonResponse({ error: { message: "messages array is required." } }, 400);
  }

  const requestedModel = typeof body.model === "string" ? body.model.trim() : "";
  if (requestedModel.includes("/") && requestedModel !== "openrouter/free" && !requestedModel.endsWith(":free")) {
    return jsonResponse(
      { error: { message: `Rejected non-free model '${requestedModel}'. Slug must end with ':free'.` } },
      403
    );
  }
  const safeMaxTokens = Number.isFinite(Number(body.max_tokens)) && Number(body.max_tokens) > 0
    ? Math.min(Math.floor(Number(body.max_tokens)), 32768)
    : undefined;
  const { timeout_ms: _t, fast_chat: _f, ...forwardBody } = body;
  if (safeMaxTokens !== undefined) {
    forwardBody.max_tokens = safeMaxTokens;
  }

  // Optional upstream OpenAI-compatible router chain (Groq -> Cerebras -> OpenRouter -> Workers AI Llama)
  const upstreams = [
    env.GROQ_API_KEY
      ? {
          name: "groq",
          url: "https://api.groq.com/openai/v1/chat/completions",
          key: env.GROQ_API_KEY,
          model: requestedModel && requestedModel !== "auto" && !requestedModel.endsWith(":free")
            ? requestedModel
            : "llama-3.3-70b-versatile"
        }
      : null,
    env.CEREBRAS_API_KEY
      ? {
          name: "cerebras",
          url: "https://api.cerebras.ai/v1/chat/completions",
          key: env.CEREBRAS_API_KEY,
          model: "llama-3.3-70b"
        }
      : null,
    env.OPENROUTER_API_KEY
      ? {
          name: "openrouter",
          url: "https://openrouter.ai/api/v1/chat/completions",
          key: env.OPENROUTER_API_KEY,
          model: requestedModel.endsWith(":free") || requestedModel === "openrouter/free"
            ? requestedModel
            : "meta-llama/llama-3.3-70b-instruct:free"
        }
      : null
  ].filter(Boolean);

  const isFastRequest = Boolean(body.fast_chat) || (!safeMaxTokens || safeMaxTokens <= 2048);
  const upstreamTimeoutMs = Number(body.timeout_ms) > 0
    ? Math.min(Math.max(Number(body.timeout_ms), 5000), 45000)
    : (isFastRequest ? 12000 : 30000);

  for (const upstream of upstreams) {
    const controller = new AbortController();
    const timeoutId = setTimeout(() => controller.abort("upstream_timeout"), upstreamTimeoutMs);
    try {
      const resp = await fetch(upstream.url, {
        method: "POST",
        headers: {
          "Authorization": `Bearer ${upstream.key}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ ...forwardBody, model: upstream.model }),
        signal: controller.signal
      });
      clearTimeout(timeoutId);
      if (resp.ok) {
        const outHeaders = new Headers();
        const ct = resp.headers.get("Content-Type");
        if (ct) outHeaders.set("Content-Type", ct);
        Object.entries(corsHeaders()).forEach(([k, v]) => outHeaders.set(k, v));
        const isSse = Boolean(body.stream) || (ct || "").toLowerCase().includes("text/event-stream");
        if (isSse) {
          outHeaders.set("Content-Type", "text/event-stream; charset=utf-8");
          outHeaders.set("Cache-Control", "no-cache, no-transform");
          outHeaders.set("Connection", "keep-alive");
          outHeaders.set("X-Accel-Buffering", "no");
        }
        outHeaders.set("X-Gateway-Provider", upstream.name);
        return new Response(resp.body, { status: resp.status, headers: outHeaders });
      }
      await resp.body?.cancel().catch(() => {});
    } catch {
      clearTimeout(timeoutId);
      // Try next upstream silently
    }
  }

  // Final $0.00 fallback via Cloudflare Workers AI Llama
  if (env.AI && typeof env.AI.run === "function") {
    try {
      const cfResp = await env.AI.run("@cf/meta/llama-3.3-70b-instruct-fp8-fast", {
        messages,
        max_tokens: Math.min(safeMaxTokens || 1024, 4096)
      });
      const text = typeof cfResp === "string" ? cfResp : (cfResp && cfResp.response ? cfResp.response : "");
      return jsonResponse({
        id: `cf_${Date.now()}`,
        object: "chat.completion",
        created: Math.floor(Date.now() / 1000),
        model: "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
        choices: [{ index: 0, message: { role: "assistant", content: text }, finish_reason: "stop" }]
      });
    } catch (err) {
      return jsonResponse({ error: { message: redactSecrets(err && err.message ? err.message : String(err), env) } }, 502);
    }
  }

  return jsonResponse({ error: { message: "No chat upstream configured." } }, 503);
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      const path = url.pathname.replace(/\/+$/, "") || "/";
      const method = request.method.toUpperCase();

      if (method === "OPTIONS") {
        return new Response(null, { status: 204, headers: corsHeaders() });
      }

      if (method === "GET" && path === "/v1/health") {
        return jsonResponse({
          status: "ok",
          service: "super-mixed-cloudflare-proxy",
          engines: ["SUPER MIXED MULTI MODEL", "LUMINA APEX-X", "CHRONOS APEX-V"],
          image_fallback_chain: IMAGE_MODEL_CHAIN,
          tts_model: TTS_MODEL,
          ai_binding_ready: Boolean(env.AI && typeof env.AI.run === "function"),
          free_tier_only: true
        });
      }

      if (method === "POST" && path === "/v1/images/generations") {
        return await handleImageGeneration(request, env);
      }

      if (method === "POST" && path === "/v1/audio/speech") {
        return await handleSpeechSynthesis(request, env);
      }

      if (method === "POST" && path === "/v1/chat/completions") {
        return await handleChatCompletions(request, env);
      }

      return jsonResponse({ error: { message: `Route not found: ${method} ${path}` } }, 404);
    } catch (err) {
      return jsonResponse(
        { error: { message: redactSecrets(err && err.message ? err.message : "Internal proxy error.", env) } },
        500
      );
    }
  }
};
