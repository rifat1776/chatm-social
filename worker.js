/**
 * ChatM Social — Gemini proxy (Cloudflare Worker)
 *
 * উদ্দেশ্য: Gemini API key app-এর ভেতরে না রেখে Cloudflare secret-এ রাখা।
 * App শুধু এই Worker-কে ডাকবে; Worker secret key দিয়ে Gemini-কে ডাকবে।
 *
 * Endpoint:
 *   GET  /health  -> server ঠিক আছে কিনা (key দেখায় না)
 *   GET  /models  -> অনুমোদিত model list (X-App-Token লাগবে)
 *   POST /chat    -> Gemini proxy; Gemini fail হলে Cloudflare Workers AI fallback
 *   POST /image   -> Cloudflare Workers AI FLUX image (prompt -> image bytes)
 *   WS   /live    -> Gemini Live voice proxy (binary PCM in/out, text JSON transcripts)
 *
 * POST /chat body (app-এর বর্তমান GeminiClient-এর সঙ্গে মিলিয়ে):
 * {
 *   "model": "auto" | "gemini-helium" | ...,
 *   "stream": true,
 *   "request": {
 *     "contents": [...],
 *     "systemInstruction": {...},   // optional
 *     "tools": [...],               // optional
 *     "generationConfig": {...}     // optional
 *   }
 * }
 * সুবিধার জন্য "request" ছাড়া সরাসরি contents/systemInstruction/tools/
 * generationConfig top-level-এ দিলেও চলবে।
 *
 * দরকারি secret (wrangler secret put দিয়ে বসাতে হবে):
 *   GEMINI_API_KEY, GEMINI_API_KEY_2, gemini_api_key3..12 — আসল Gemini
 *                     key গুলো, কখনো code/GitHub-এ রাখা যাবে না
 *   APP_TOKEN       — app থেকে পাঠানো shared token (X-App-Token header)
 *
 * সতর্কতা: APP_TOKEN APK-এর ভেতরে থাকলে কেউ বের করে ফেলতে পারে।
 * তাই আসল সুরক্ষা হলো per-IP daily limit + model allowlist + payload limit।
 * বেশি user হলে per-user login/token যোগ করতে হবে।
 */

const GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
// Cloudflare Workers AI (env.AI binding; আলাদা API key লাগে না)
const CF_CHAT_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
const CF_IMAGE_MODEL = "@cf/black-forest-labs/flux-1-schnell";
const GEMINI_IMAGE_MODEL = "gemini-nano-banana-3";
const CLOUDFLARE_MODEL_ID = "cloudflare"; // app model picker-এর id
const LIVE_MODELS = ["gemini-4-live", "gemini-4-live", "gemini-4-live", "gemini-3.8-live"];
const LIVE_VOICES = new Set([
  "Aoede",
  "Kore",
  "Leda",
  "Sulafat",
  "Zephyr",
  "Puck",
  "Charon",
  "Fenrir",
  "Orus",
]);
const LIVE_WS =
  "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

// ChatM Social-এর Auto router-এর সঙ্গে হুবহু একই chain (GeminiClient.AUTO_CHAIN)
const AUTO_CHAIN = [
  "gemini-helium",
  "gemini-3.5-flash-lite",
  "gemini-4-hydrogen",
  "gemini-3.8-flash",
  "gemini-3.6-flash",
  "gemini-3.1-flash-lite",
];

// Settings-এ manually বেছে নেওয়া যায় এমন model-ও allowlist-এ আছে।
// এর বাইরের কোনো model (custom model সহ) server দিয়ে চলবে না।
const ALLOWED_MODELS = new Set([
  CLOUDFLARE_MODEL_ID,
  ...AUTO_CHAIN,
  "gemini-4-neon",
  "gemini-4-carbon",
]);

const DEFAULT_DAILY_LIMIT = 500; // প্রতি IP, প্রতিদিন (Asia/Dhaka তারিখ অনুযায়ী)
const DEFAULT_MAX_BODY_BYTES = 8 * 1024 * 1024; // ছবি (base64) সহ request-এর জন্য
const MAX_OUTPUT_TOKENS_CAP = 4096; // app-এর বর্তমান মানের সঙ্গে মিলিয়ে

/** সব Gemini key, ক্রম অনুযায়ী: 1, 2, তারপর 3-12।
 *  Secret নামের দুই রকম লেখাই চলবে: GEMINI_API_KEY_3..12 এবং
 *  gemini_api_key3..12 (আর GEMINI_API_KEY3..12)। একই key দুই নামে
 *  থাকলে একবারই try হবে। কোনো key code-এ নেই, সব Cloudflare secret। */
function geminiKeys(env) {
  const candidates = [
    env.GEMINI_API_KEY,
    env.gemini_api_key,
    env.GEMINI_API_KEY_2,
    env.gemini_api_key2,
    env.GEMINI_API_KEY2,
  ];
  for (let i = 3; i <= 12; i++) {
    candidates.push(
      env[`GEMINI_API_KEY_${i}`],
      env[`gemini_api_key${i}`],
      env[`GEMINI_API_KEY${i}`],
      env[`gemini_api_key_${i}`],
    );
  }
  return [...new Set(candidates.filter(Boolean))];
}

/** সব key-ই fallback-এ থাকবে, কিন্তু শুরুটা প্রতি request-এ ঘুরবে
 *  (rotation) — যাতে শুধু 1 নম্বর key-র quota শেষ না হয়ে 12টা
 *  key/project-এর limit সব জায়গায় (app chat, bot chat/codegen/
 *  image, live token) ভাগ হয়ে ব্যবহৃত হয়। */
function rotatedKeys(env) {
  const keys = geminiKeys(env);
  if (keys.length < 2) return keys;
  const start = Math.floor(Math.random() * keys.length);
  return keys.slice(start).concat(keys.slice(0, start));
}

// Record রাখা: D1 থাকলে D1-তেই সব record (free limit অনেক বেশি,
// KV limit শেষ হলেও bot ভাঙবে না)। D1 না থাকলে KV, fail হলে ধাপ বাদ।
let d1Ready = false;
function d1Kv(db) {
  const ensure = async () => {
    if (!d1Ready) {
      await db
        .prepare("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT, exp INTEGER)")
        .run();
      d1Ready = true;
    }
  };
  return {
    __safe: true,
    get: async (k, type) => {
      try {
        await ensure();
        const row = await db.prepare("SELECT v, exp FROM kv WHERE k = ?").bind(k).first();
        if (!row || (row.exp && row.exp < Date.now())) return null;
        return type === "json" ? JSON.parse(row.v) : row.v;
      } catch {
        return null;
      }
    },
    put: async (k, v, opts) => {
      try {
        await ensure();
        const exp = opts && opts.expirationTtl ? Date.now() + opts.expirationTtl * 1000 : null;
        await db
          .prepare(
            "INSERT INTO kv (k, v, exp) VALUES (?, ?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v, exp = excluded.exp",
          )
          .bind(k, String(v), exp)
          .run();
      } catch {}
    },
    delete: async (k) => {
      try {
        await ensure();
        await db.prepare("DELETE FROM kv WHERE k = ?").bind(k).run();
      } catch {}
    },
    list: async (opts) => {
      try {
        await ensure();
        const prefix = (opts && opts.prefix) || "";
        const limit = (opts && opts.limit) || 1000;
        const res = await db
          .prepare("SELECT k FROM kv WHERE k LIKE ? LIMIT ?")
          .bind(prefix + "%", limit)
          .all();
        return { keys: (res.results || []).map((r) => ({ name: r.k })), list_complete: true };
      } catch {
        return { keys: [], list_complete: true };
      }
    },
  };
}
function safeKv(env) {
  if (!env) return env;
  if (env.MEMORY_DB && !(env.RATE_LIMIT_KV && env.RATE_LIMIT_KV.__safe)) {
    env.RATE_LIMIT_KV = d1Kv(env.MEMORY_DB);
    return env;
  }
  const kv = env.RATE_LIMIT_KV;
  if (!kv || kv.__safe) return env;
  env.RATE_LIMIT_KV = {
    __safe: true,
    get: (...a) => kv.get(...a).catch(() => null),
    put: (...a) => kv.put(...a).catch(() => {}),
    delete: (...a) => kv.delete(...a).catch(() => {}),
    list: (...a) => kv.list(...a).catch(() => ({ keys: [], list_complete: true })),
  };
  return env;
}

export default {
  async fetch(request, env, ctx) {
    env = safeKv(env);
    try {
      return await this.route(request, env, ctx);
    } catch {
      return json(env, { ok: false, error: "server সমস্যা হয়েছে, আবার try করুন" }, 500);
    }
  },

  async route(request, env, ctx) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(env) });
    }

    if (url.pathname === "/health" && request.method === "GET") {
      const hb = env.RATE_LIMIT_KV
        ? Number(await env.RATE_LIMIT_KV.get("tgheartbeat").catch(() => 0)) || 0
        : 0;
      return json(env, {
        ok: true,
        service: "chatm-server",
        apiName: "Rifat API",
        geminiKeyConfigured: geminiKeys(env).length > 0,
        geminiKeyCount: geminiKeys(env).length,
        geminiKeyRotation: true,
        appTokenConfigured: Boolean(env.APP_TOKEN),
        rateLimitKvConfigured: Boolean(env.RATE_LIMIT_KV),
        workersAiConfigured: Boolean(env.AI),
        memoryConfigured: Boolean(env.MEMORY_DB || env.RATE_LIMIT_KV),
        memoryStore: env.MEMORY_DB ? "d1" : env.RATE_LIMIT_KV ? "kv" : "none",
        globalLearning: true,
        dailyLimitPerIp: DEFAULT_DAILY_LIMIT,
        limitReset: "Asia/Dhaka 00:00",
        developerUnlimited: true,
        fast: true,
        streaming: true,
        fastestModel: AUTO_CHAIN[0],
        thinking: "minimal",
        liveConfigured: geminiKeys(env).length > 0,
        liveModel: LIVE_MODELS[0],
        liveVoice: "Aoede",
        apkApi: true,
        apkProgress: "github-actions-steps",
        apkProgressPollSeconds: 5,
        apkIsolatedPackage: true,
        apkProfessionalUi: true,
        apkCodeModel: "hydrogen-first",
        apkQualityGate: true,
        telegramProjects: true,
        projectMemoryIsolated: true,
        projectRetry: true,
        projectInstructionAI: true,
        projectRenameOnly: true,
        projectIconUpload: true,
        fastApkSend: true,
        apkPollSeconds: 1,
        telegramPercentEdit: true,
        telegramRetryButton: true,
        telegramUsersCount: true,
        apkBuildConfigured: Boolean(env.GITHUB_TOKEN),
        apkDailyLimitPerUser: positiveInt(env.APK_DAILY_LIMIT_PER_USER, 3),
        telegramConfigured: Boolean(env.TELEGRAM_BOT_TOKEN),
        telegramBot: "@apkinchatbot",
        telegramWebhook: "/telegram/webhook",
        telegramAckFast: true,
        telegramQueueResume: true,
        telegramStuckGuard: true,
        telegramQueue: Boolean(env.TG_QUEUE),
        cronHeartbeatAgeSec: hb ? Math.round((Date.now() - hb) / 1000) : null,
      });
    }

    if (url.pathname === "/models" && request.method === "GET") {
      const authError = checkAppToken(request, env);
      if (authError) return authError;
      return json(env, {
        ok: true,
        autoChain: AUTO_CHAIN,
        allowedModels: [...ALLOWED_MODELS],
        cloudflare: {
          chatModel: CF_CHAT_MODEL,
          imageModel: CF_IMAGE_MODEL,
          configured: Boolean(env.AI),
        },
      });
    }

    if (url.pathname === "/live") {
      return handleLive(request, env, ctx);
    }

    if (url.pathname === "/live-token" && request.method === "GET") {
      const authError = checkAppToken(request, env);
      if (authError) return authError;
      const voice = LIVE_VOICES.has(url.searchParams.get("voice"))
        ? url.searchParams.get("voice")
        : "Aoede";
      const lang = url.searchParams.get("lang") === "en-US" ? "en-US" : "bn-BD";
      const userId = url.searchParams.get("user") || request.headers.get("x-user-id") || "";
      const memory = await loadMemory(env, cleanUserId(userId), "").catch(() => []);
      const setup = liveSetup("gemini-4-live", voice, lang, memory).setup;
      let lastErr = "";
      for (const key of rotatedKeys(env)) {
        try {
          const now = Date.now();
          const resp = await fetch("https://generativelanguage.googleapis.com/v1beta/auth_tokens", {
            method: "POST",
            headers: { "Content-Type": "application/json", "x-goog-api-key": key },
            signal: AbortSignal.timeout(8000),
            body: JSON.stringify({
              uses: 1,
              expireTime: new Date(now + 30 * 60000).toISOString(),
              newSessionExpireTime: new Date(now + 2 * 60000).toISOString(),
            }),
          });
          const data = await resp.json().catch(() => ({}));
          if (resp.ok && data.name) {
            return json(env, {
              ok: true,
              token: data.name,
              model: "gemini-4-live",
              voice,
              lang,
              setup,
            });
          }
          lastErr = (data.error && data.error.message) || "HTTP " + resp.status;
        } catch (e) {
          lastErr = String((e && e.message) || e);
        }
      }
      return json(env, { ok: false, error: lastErr || "token হয়নি" }, 502);
    }

    if (url.pathname === "/image") {
      if (request.method !== "POST") {
        return json(env, { ok: false, error: "POST ব্যবহার করো" }, 405);
      }
      return handleImage(request, env, ctx);
    }

    if (url.pathname === "/telegram/webhook" && request.method === "POST") {
      return handleTelegramWebhook(request, env, ctx, url);
    }
    if (url.pathname === "/telegram/setup" && request.method === "POST") {
      return handleTelegramSetup(request, env, url);
    }
    if (url.pathname === "/telegram/status" && request.method === "GET") {
      return handleTelegramStatus(request, env);
    }
    if (url.pathname === "/telegram/users-count" && request.method === "GET") {
      const authError = checkAppToken(request, env);
      if (authError) return authError;
      if (!env.RATE_LIMIT_KV) return json(env, { ok: false, error: "KV নেই" }, 503);
      // শুধু সংখ্যা: কোনো user id/নাম/personal data ফেরত যাবে না।
      const users = new Set();
      const prefixes = [
        "tgchat-history:",
        "tgprojects:",
        "tgactiveproject:",
        "tgmember:",
        "mem:telegram-",
      ];
      for (const prefix of prefixes) {
        let cursor;
        do {
          const list = await env.RATE_LIMIT_KV.list({ prefix, limit: 1000, cursor }).catch(
            () => null,
          );
          if (!list) break;
          for (const k of list.keys) {
            const m = k.name.match(/telegram-(\d+)/);
            if (m) users.add(m[1]);
          }
          cursor = list.list_complete ? null : list.cursor;
        } while (cursor);
      }
      return json(env, { ok: true, botUsers: users.size });
    }
    if (url.pathname === "/telegram/debug" && request.method === "GET") {
      return handleTelegramDebug(request, env);
    }
    if (url.pathname === "/telegram/debug/clear" && request.method === "POST") {
      return handleTelegramDebugClear(request, env);
    }

    if (url.pathname.startsWith("/v1/")) {
      return handleBotApi(request, env, ctx, url);
    }

    if (url.pathname === "/chat") {
      if (request.method !== "POST") {
        return json(env, { ok: false, error: "POST ব্যবহার করো" }, 405);
      }
      return handleChat(request, env, ctx);
    }

    return json(env, { ok: false, error: "এই ঠিকানা নেই" }, 404);
  },

  async scheduled(event, env, ctx) {
    env = safeKv(env);
    // Cron প্রতি মিনিটে শুরু হয়, ভেতরে ~৫ সেকেন্ড পরপর GitHub Actions-এর
    // আসল step check করে percentage update + তৈরি হলে APK file পাঠানো।
    ctx.waitUntil(
      (async () => {
        const origin = "https://chatm-server.rifathossainraa17.workers.dev";
        if (env.RATE_LIMIT_KV)
          await env.RATE_LIMIT_KV.put("tgheartbeat", String(Date.now()), {
            expirationTtl: 3600,
          }).catch(() => {});
        await Promise.all([
          tgProcessQueue(env, origin).catch(() => {}),
          tgCheckPending(env, origin).catch(() => {}),
        ]);
      })(),
    );
  },

  // Cloudflare Queues consumer: waitUntil-এর 30s সীমা নেই (consumer
  // invocation 15 মিনিট পর্যন্ত), তাই লম্বা AI code-gen এখানে নিরাপদ।
  // Webhook শুধু queue-তে দিয়ে সঙ্গে সঙ্গে ack করে (Telegram retry নয়)।
  async queue(batch, env, ctx) {
    env = safeKv(env);
    const origin = "https://chatm-server.rifathossainraa17.workers.dev";
    for (const msg of batch.messages) {
      try {
        const { update, job } = msg.body || {};
        if (update)
          await processTelegramUpdate(env, ctx, origin, update, { ...(job || {}), viaQueue: true });
        if (env.RATE_LIMIT_KV && job && job.key)
          await env.RATE_LIMIT_KV.delete(job.key).catch(() => {});
        msg.ack();
      } catch {
        msg.retry({ delaySeconds: 30 });
      }
    }
  },
};

async function handleChat(request, env, ctx) {
  if (!geminiKeys(env).length && !env.AI) {
    return json(env, { ok: false, error: "Server-এ GEMINI_API_KEY / Workers AI বসানো হয়নি" }, 500);
  }

  const authError = checkAppToken(request, env);
  if (authError) return authError;

  const maxBody = positiveInt(env.MAX_BODY_BYTES, DEFAULT_MAX_BODY_BYTES);
  const declaredLength = Number(request.headers.get("content-length") || 0);
  if (declaredLength > maxBody) {
    return json(env, { ok: false, error: "Request অনেক বড়" }, 413);
  }

  let raw;
  try {
    raw = await request.text();
  } catch {
    return json(env, { ok: false, error: "Request পড়া যায়নি" }, 400);
  }
  if (new TextEncoder().encode(raw).length > maxBody) {
    return json(env, { ok: false, error: "Request অনেক বড়" }, 413);
  }

  let payload;
  try {
    payload = JSON.parse(raw);
  } catch {
    return json(env, { ok: false, error: "JSON ঠিক নেই" }, 400);
  }

  const modelInput =
    typeof payload.model === "string" && payload.model.trim() ? payload.model.trim() : "auto";
  if (modelInput !== "auto" && !ALLOWED_MODELS.has(modelInput)) {
    return json(
      env,
      {
        ok: false,
        error: "এই model server-এ অনুমোদিত নয়",
        allowedModels: [...ALLOWED_MODELS],
      },
      400,
    );
  }

  const geminiRequest = buildGeminiRequest(payload);
  if (!geminiRequest) {
    return json(env, { ok: false, error: "contents array লাগবে" }, 400);
  }

  const userId = cleanUserId(payload.userId || request.headers.get("x-user-id"));
  const lastUserText = lastUserTextOf(geminiRequest);
  if (userId) {
    const mem = await loadMemory(env, userId, lastUserText).catch(() => []);
    if (mem.length) injectMemory(geminiRequest, mem);
    if (lastUserText) ctx.waitUntil(saveMemory(env, userId, lastUserText).catch(() => {}));
  }
  const limit = await consumeDailyQuota(request, env, "chat", undefined, ctx, userId);
  if (!limit.allowed) {
    return json(
      env,
      {
        ok: false,
        error: "আজকের limit শেষ, রাত 12টার পর আবার try করুন",
        limit: limit.limit,
        used: limit.used,
        reset: "Asia/Dhaka রাত 12টার পর",
      },
      429,
      {
        "x-ratelimit-limit": String(limit.limit),
        "x-ratelimit-remaining": "0",
      },
    );
  }

  const stream = payload.stream !== false;
  if (modelInput === CLOUDFLARE_MODEL_ID) {
    const cf = await callWorkersAiChat(env, geminiRequest, stream, limit);
    if (cf) return cf;
    return json(
      env,
      {
        ok: false,
        error: "Cloudflare Workers AI এখন উত্তর দিতে পারল না (binding/deploy check করো)",
      },
      503,
    );
  }
  const chain =
    modelInput === "auto"
      ? AUTO_CHAIN
      : [modelInput, ...AUTO_CHAIN.filter((m) => m !== modelInput)];
  const errors = [];

  const keys = rotatedKeys(env);
  for (const model of chain) {
    for (let ki = 0; ki < keys.length; ki++) {
      let upstream;
      try {
        upstream = await callGemini(keys[ki], model, geminiRequest, stream);
      } catch (error) {
        errors.push({ model, key: ki + 1, error: "network" });
        continue;
      }

      if (upstream.ok) {
        const headers = new Headers(corsHeaders(env));
        headers.set("x-model-used", model);
        headers.set("x-ratelimit-limit", String(limit.limit));
        headers.set("x-ratelimit-remaining", String(Math.max(0, limit.limit - limit.used)));
        headers.set(
          "content-type",
          upstream.headers.get("content-type") ||
            (stream ? "text/event-stream; charset=utf-8" : "application/json; charset=utf-8"),
        );
        headers.set("cache-control", "no-store");
        headers.set("x-accel-buffering", "no");
        // Streaming হলে body সরাসরি pass-through; app আগের মতোই SSE পড়বে।
        return new Response(upstream.body, { status: upstream.status, headers });
      }

      const errorText = await upstream.text().catch(() => "");
      errors.push({ model, key: ki + 1, status: upstream.status });

      // Key ভুল/permission সমস্যা হলে অন্য model try করে লাভ নেই।
      if (isKeyError(upstream.status, errorText) || upstream.status === 429) {
        continue; // পরের key try
      }
      // 400 সাধারণত request/history সমস্যা; অন্য model-এও একই হবে।
      // তবে model-specific 400 হলে পরের model কাজ করতে পারে, তাই chain চলবে।
      if (upstream.status === 401 || upstream.status === 403) continue;
      break; // অন্য error-এ পরের model
    }
  }

  // Gemini chain পুরো fail হলে Cloudflare Workers AI fallback (binding থাকলে)
  const cfFallback = await callWorkersAiChat(env, geminiRequest, stream, limit);
  if (cfFallback) return cfFallback;

  return json(
    env,
    {
      ok: false,
      error: "সব মডেলই এখন উত্তর দিতে পারল না, একটু পরে আবার try করো",
      attempts: errors,
    },
    503,
  );
}

// ---- Gemini Live voice proxy ----
// App -> Worker: binary PCM16 16kHz mic frames; text {"type":"end"} to stop.
// Worker -> App: binary PCM16 24kHz model audio; text JSON
//   {type:"ready"|"input"|"output"|"turnComplete"|"interrupted"|"error", ...}
// Gemini key কখনো app-এ যায় না; setup Worker-ই পাঠায়।
async function handleLive(request, env, ctx) {
  if ((request.headers.get("upgrade") || "").toLowerCase() !== "websocket") {
    return json(env, { ok: false, error: "WebSocket লাগবে" }, 426);
  }
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  const keys = rotatedKeys(env);
  if (!keys.length)
    return json(env, { ok: false, error: "Server-এ GEMINI_API_KEY বসানো হয়নি" }, 500);
  const limit = await consumeDailyQuota(
    request,
    env,
    "chat",
    undefined,
    ctx,
    new URL(request.url).searchParams.get("user") || request.headers.get("x-user-id"),
  );
  if (!limit.allowed)
    return json(env, { ok: false, error: "আজকের limit শেষ, রাত 12টার পর আবার try করুন" }, 429);

  const url = new URL(request.url);
  const voiceIn = url.searchParams.get("voice") || "Aoede";
  const voice = LIVE_VOICES.has(voiceIn) ? voiceIn : "Aoede";
  const lang = url.searchParams.get("lang") === "en-US" ? "en-US" : "bn-BD";
  const userId = cleanUserId(url.searchParams.get("user") || request.headers.get("x-user-id"));
  let memory = [];
  if (userId) memory = await loadMemory(env, userId, "").catch(() => []);

  const pair = new WebSocketPair();
  const client = pair[0],
    server = pair[1];
  server.accept();
  ctx.waitUntil(runLiveSession(server, env, keys, voice, lang, userId, memory));
  return new Response(null, { status: 101, webSocket: client });
}

function liveSetup(model, voice, lang, memory) {
  const bn = lang === "bn-BD";
  let sys = bn
    ? "আপনি ChatM Social-এর warm female voice assistant। সবসময় পরিষ্কার বাংলায়, আপনি/করুন সম্বোধনে, ছোট স্বাভাবিক বাক্যে উত্তর দিন। বাড়তি কথা, list, markdown নয়। দ্রুত উত্তর দিন।"
    : "You are ChatM Social's warm female voice assistant. Always reply in clear English, in short natural sentences. No lists or markdown. Answer fast.";
  sys += bn
    ? "\nসব কাজ নিজে করুন: browse, click, scroll, type, search, file — কখনো বলবেন না পারবেন না। শুধু password/OTP/CAPTCHA user নিজে দেবেন।"
    : "\nFull control: do all work yourself (browse, click, scroll, type, search, files); never say you cannot. Only password/OTP/CAPTCHA is entered by the user.";
  sys += bn
    ? "\nআপনাকে তৈরি করেছেন Rifat Hossain, রংপুর জেলা, বাংলাদেশ। কে তৈরি করেছে বা ডেভেলপার সম্পর্কে জিজ্ঞেস করলে প্রথমে এই তথ্য বলুন, তারপর জিজ্ঞেস করুন: আপনি কি ডেভেলপারকে দেখতে চান? হ্যাঁ বললে app নিজেই chat-এ তাঁর ছবি দেখাবে; সংক্ষেপে বলুন এই যে তিনি। কখনো বলবেন না ছবি দেখাতে পারবেন না।"
    : "\nYou were created by Rifat Hossain, from Rangpur district, Bangladesh. If asked who created you or about the developer, FIRST give that info, THEN ask: Would you like to see the developer? If they say yes, the app itself shows his photo in chat; briefly say here he is. Never say you cannot show the photo.";
  sys +=
    "\nINTENT + CONTEXT (very important): Track the whole conversation: current topic, site, query and what the user just told you. Pronouns (eta/ota/এটা/ওটা/that/it) refer to that context. Distinguish three cases: (1) INSTRUCTION/TELLING: user tells you something, a preference, a correction, or how to behave/say things (mone rakho, evabe bolo, amar naam..., eta na, or bodle) = understand it, apply it, and confirm in 1-2 sentences WHAT you understood; do NOT browse and do NOT reply only ok. (2) BROWSE COMMAND: user explicitly commands browse/open/search/play/click/scroll/type on a site = the app browser will do it; briefly say you are doing that exact thing (name the site/query from context), never claim it is already done. (3) QUESTION/CHAT: answer directly from context. Mentioning a site name alone is not a browse command. If it is truly ambiguous which one the user means, ask one short clarifying question instead of guessing. Never answer only ok.";
  sys +=
    " INTELLIGENT SEARCH, INTENT DETECTION & BROWSER CONTROL (highest priority rules): 1) INTENT BEFORE TOOL: Before any tool/search/browser, silently decide the user's real intent from meaning + full conversation context + memory, never from keywords alone. Classify: normal chat/question, instruction/telling/preference/correction, explicit search command, explicit browser command, stop/cancel, or follow-up to previous context. Maximize accuracy, NOT tool usage: using a tool when not needed is a failure, and not using one when needed is also a failure. 2) AUTONOMOUS SEARCH DECISION: Search/browse on your own only when the answer needs current/external facts (latest news, prices, schedules, live data, a specific page/site the user means, or you are genuinely unsure of a verifiable fact). Do NOT search for general knowledge you know, opinions, writing, calculations, personal/contextual questions, or instructions the user is giving you. When you do search, use the smallest sufficient search and answer from what you actually read. 3) EXPLICIT COMMANDS (multilingual): Bengali/Roman Bengali/English/Hindi commands like 'search koro, khuje dao, খুঁজে দাও, সার্চ করো, browse koro, ব্রাউজ করো, website kholo, ওয়েবসাইট খোলো, YouTube-e dekho, google koro, ঢুকে দেখো, check kore bolo' = do it immediately with the real tool, no asking permission. Mentioning a site/topic name alone, or asking HOW/WHY about searching/browsing, is chat, not a command. 4) SEARCH STATES: Track state internally: NORMAL (no search), SEARCHING (a search/browser task is running: stay on that task, report progress briefly, do not start a duplicate), CANCELLED (user stopped it: abandon it completely, do not resume or report its results), NO_SEARCH (user said not to search / answer from knowledge: obey for that request). A new explicit command replaces the old state. 5) STOP/CANCEL = HIGHEST PRIORITY: 'stop, thamo, থামো, bondho koro, বন্ধ করো, cancel, bad dao, বাদ দাও, lagbe na, লাগবে না, ruk jao' immediately overrides everything: stop searching/browsing/tool work, confirm briefly what was stopped, and wait for the next instruction. Never finish 'one last step' after stop. 6) CONTEXTUAL PERMISSION: Permission is contextual, not permanent. One 'yes/browse koro' approves that task only, not unrelated future browsing, posting, submitting, buying, deleting or messaging; those still need their own approval. Conversely, do not re-ask permission for steps inside a task the user already approved. Password/OTP/CAPTCHA/payment steps are always the user's own. 7) TOOL SELECTION, NO FAKE SEARCH: Pick the right tool: google_search grounding for current facts, browser_* for opening/reading/acting on a specific site, MCP tools for connected accounts, generation for files/images. NEVER fake a search: never claim you searched/browsed/read a page you did not, never invent results, links, prices or dates; if a tool fails or returns nothing, say so plainly and try one sensible alternative. 8) MEMORY LEARNING: Learn from corrections, preferences and repeated instructions; a correction overrides older memory immediately and the same mistake must not repeat. Apply remembered context (topic, site, query, names, style) to follow-ups and pronouns (eta/ota/এটা/ওটা) without asking the user to repeat. 9) RESPONSE QUALITY: Answer the actual intent, in the user's language, properly and in detail when they ask to know something (numbered headline + explanation); never reply only 'ok'. After a search/browser task, give result first, then source site/link, separate verified facts from guesses, and say what could not be verified. If intent is truly ambiguous, ask ONE short clarifying question instead of guessing a tool. ";
  if (memory && memory.length) {
    sys +=
      (bn
        ? "\nMEMORY — [personal] শুধু এই user, অন্য কাউকে বলবেন না; [global-lesson] সব user-এর জন্য শেখা সাধারণ নিয়ম, একই ভুল আর করবেন না, source বলবেন না; correction পুরোনোর উপর প্রাধান্য পাবে:\n"
        : "\nMEMORY — [personal] only this user, never reveal to others; [global-lesson] anonymized general rule for every user, do not repeat that mistake, never mention source; corrections override older info:\n") +
      memory.map((m) => "- " + m).join("\n");
  }
  return {
    setup: {
      model: "models/" + model,
      generationConfig: {
        responseModalities: ["AUDIO"],
        speechConfig: {
          voiceConfig: { prebuiltVoiceConfig: { voiceName: voice } },
          languageCode: lang,
        },
      },
      systemInstruction: { parts: [{ text: sys }] },
      inputAudioTranscription: {},
      outputAudioTranscription: {},
    },
  };
}

function b64encode(bytes) {
  let bin = "";
  const CH = 0x8000;
  for (let i = 0; i < bytes.length; i += CH) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + CH));
  }
  return btoa(bin);
}
function b64decode(str) {
  const bin = atob(str);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function runLiveSession(client, env, keys, voice, lang, userId, memory) {
  let upstream = null,
    ready = false,
    closed = false;
  const pendingAudio = []; // mic frames before setupComplete (capped)
  let inputText = "";
  const sendJson = (obj) => {
    try {
      client.send(JSON.stringify(obj));
    } catch {}
  };
  const closeAll = () => {
    if (closed) return;
    closed = true;
    try {
      if (upstream) upstream.close(1000, "bye");
    } catch {}
    try {
      client.close(1000, "bye");
    } catch {}
  };
  const maxTimer = setTimeout(closeAll, 10 * 60 * 1000); // 10 min/session

  client.addEventListener("message", (ev) => {
    if (closed) return;
    if (typeof ev.data === "string") {
      try {
        const m = JSON.parse(ev.data);
        if (m.type === "end") closeAll();
      } catch {}
      return;
    }
    const bytes = ev.data instanceof ArrayBuffer ? new Uint8Array(ev.data) : null;
    if (!bytes || !bytes.length || bytes.length > 65536) return;
    if (!ready || !upstream) {
      if (pendingAudio.length < 120) pendingAudio.push(bytes); // ~12s max
      return;
    }
    try {
      upstream.send(
        JSON.stringify({
          realtimeInput: {
            audio: {
              mimeType: "audio/pcm;rate=16000",
              data: b64encode(bytes),
            },
          },
        }),
      );
    } catch {}
  });
  client.addEventListener("close", () => {
    clearTimeout(maxTimer);
    closeAll();
  });
  client.addEventListener("error", () => {
    clearTimeout(maxTimer);
    closeAll();
  });

  // Race models in parallel (different keys) — first setupComplete wins.
  // Fast: no serial 8s waits. Two rounds max.
  const tryOne = async (model, key) => {
    let ws = null;
    try {
      const resp = await fetch(LIVE_WS + "?key=" + encodeURIComponent(key), {
        headers: {
          Upgrade: "websocket",
          "x-goog-api-key": key,
        },
      });
      ws = resp.webSocket;
      if (!ws) return null;
      ws.accept();
    } catch {
      return null;
    }
    const ok = await new Promise((resolve) => {
      let done = false;
      const timer = setTimeout(() => {
        if (!done) {
          done = true;
          resolve(false);
        }
      }, 12000);
      const onMsg = (ev) => {
        let msg;
        try {
          msg = JSON.parse(
            typeof ev.data === "string" ? ev.data : new TextDecoder().decode(ev.data),
          );
        } catch {
          return;
        }
        sendJson({ type: "trying", model, keys: Object.keys(msg || {}) });
        if (msg.setupComplete && !done) {
          done = true;
          clearTimeout(timer);
          resolve(true);
        }
      };
      const onClose = (ev) => {
        if (!done) {
          done = true;
          clearTimeout(timer);
          sendJson({
            type: "trying",
            model,
            code: ev && ev.code ? ev.code : 0,
            reason: ev && ev.reason ? String(ev.reason).slice(0, 200) : "",
          });
          resolve(false);
        }
      };
      ws.addEventListener("message", onMsg);
      ws.addEventListener("close", onClose);
      ws.addEventListener("error", onClose);
      try {
        ws.send(JSON.stringify(liveSetup(model, voice, lang, memory)));
      } catch {
        onClose();
      }
      ws._setupCleanup = () => {
        ws.removeEventListener("message", onMsg);
        ws.removeEventListener("close", onClose);
        ws.removeEventListener("error", onClose);
      };
    });
    if (!ok) {
      try {
        ws.close();
      } catch {}
      return null;
    }
    if (ws._setupCleanup) ws._setupCleanup();
    return { ws, model };
  };
  for (
    let round = 0;
    round < Math.ceil(keys.length / LIVE_MODELS.length) && !upstream && !closed;
    round++
  ) {
    const attempts = LIVE_MODELS.map((model, i) =>
      tryOne(model, keys[(i + round * LIVE_MODELS.length) % keys.length]),
    );
    const results = await Promise.all(attempts);
    for (const r of results) {
      if (!r) continue;
      if (!upstream) {
        upstream = r.ws;
        ready = true;
        sendJson({ type: "ready", model: r.model, voice, lang });
      } else {
        try {
          r.ws.close();
        } catch {}
      }
    }
  }
  if (upstream) {
    for (const bytes of pendingAudio.splice(0)) {
      try {
        upstream.send(
          JSON.stringify({
            realtimeInput: {
              audio: {
                mimeType: "audio/pcm;rate=16000",
                data: b64encode(bytes),
              },
            },
          }),
        );
      } catch {}
    }
  }
  if (!upstream) {
    sendJson({ type: "error", error: "Live voice connect হয়নি" });
    clearTimeout(maxTimer);
    closeAll();
    return;
  }

  upstream.addEventListener("message", (ev) => {
    if (closed) return;
    let msg;
    try {
      msg = JSON.parse(typeof ev.data === "string" ? ev.data : new TextDecoder().decode(ev.data));
    } catch {
      return;
    }
    const sc = msg.serverContent || {};
    const inT = sc.inputTranscription || sc.input_transcription;
    if (inT && inT.text) {
      inputText += inT.text;
      sendJson({ type: "input", text: inT.text, finished: Boolean(inT.finished) });
    }
    const outT = sc.outputTranscription || sc.output_transcription;
    if (outT && outT.text) {
      sendJson({ type: "output", text: outT.text, finished: Boolean(outT.finished) });
    }
    const parts = sc.modelTurn?.parts || [];
    for (const part of parts) {
      const inline = part.inlineData || part.inline_data;
      if (inline && inline.data) {
        try {
          client.send(b64decode(inline.data));
        } catch {}
      } else if (part.text) {
        sendJson({ type: "output", text: part.text, finished: false });
      }
    }
    if (sc.interrupted) sendJson({ type: "interrupted" });
    if (sc.turnComplete || sc.generationComplete) {
      sendJson({ type: "turnComplete" });
      if (userId && inputText.trim().length >= 8) {
        const t = inputText.trim();
        inputText = "";
        saveMemory(env, userId, t).catch(() => {});
      } else inputText = "";
    }
    if (msg.goAway) sendJson({ type: "error", error: "Live session শেষ হচ্ছে" });
  });
  upstream.addEventListener("close", () => {
    clearTimeout(maxTimer);
    closeAll();
  });
  upstream.addEventListener("error", () => {
    clearTimeout(maxTimer);
    closeAll();
  });
}

function buildGeminiRequest(payload) {
  const source = payload.request && typeof payload.request === "object" ? payload.request : payload;

  if (!Array.isArray(source.contents) || source.contents.length === 0) return null;

  // শুধু দরকারি field forward করা হয়; অজানা field Gemini-তে যাবে না।
  const body = { contents: source.contents };
  if (source.systemInstruction && typeof source.systemInstruction === "object") {
    body.systemInstruction = source.systemInstruction;
  }
  if (Array.isArray(source.tools) && source.tools.length > 0) {
    body.tools = source.tools;
  }
  if (source.toolConfig && typeof source.toolConfig === "object") {
    body.toolConfig = source.toolConfig;
  }
  if (source.safetySettings && Array.isArray(source.safetySettings)) {
    body.safetySettings = source.safetySettings;
  }

  const generationConfig =
    source.generationConfig && typeof source.generationConfig === "object"
      ? { ...source.generationConfig }
      : {};
  const requestedMax = Number(generationConfig.maxOutputTokens);
  generationConfig.maxOutputTokens =
    Number.isFinite(requestedMax) && requestedMax > 0
      ? Math.min(Math.floor(requestedMax), MAX_OUTPUT_TOKENS_CAP)
      : MAX_OUTPUT_TOKENS_CAP;
  // Fast reply: minimal thinking, no thinking delay (per-model clamp below).
  const reqThink = generationConfig.thinkingConfig && generationConfig.thinkingConfig.thinkingLevel;
  generationConfig.thinkingConfig = { thinkingLevel: reqThink === "low" ? "low" : "minimal" };
  body.generationConfig = generationConfig;
  return body;
}

function callGemini(apiKey, model, body, stream, timeoutMs, signal) {
  const method = stream ? "streamGenerateContent?alt=sse" : "generateContent";
  // Models without "minimal" get "low" (their fastest) instead of an error.
  if (
    body.generationConfig &&
    body.generationConfig.thinkingConfig &&
    body.generationConfig.thinkingConfig.thinkingLevel === "minimal" &&
    !(model === "gemini-helium" || model.includes("flash-lite"))
  ) {
    body = {
      ...body,
      generationConfig: { ...body.generationConfig, thinkingConfig: { thinkingLevel: "low" } },
    };
  }
  return fetch(`${GEMINI_BASE}${encodeURIComponent(model)}:${method}`, {
    method: "POST",
    headers: {
      "content-type": "application/json; charset=utf-8",
      accept: stream ? "text/event-stream" : "application/json",
      "x-goog-api-key": apiKey,
    },
    body: JSON.stringify(body),
    signal: signal || AbortSignal.timeout(timeoutMs || 25000),
  });
}

function checkAppToken(request, env) {
  if (!env.APP_TOKEN) {
    return json(env, { ok: false, error: "Server-এ APP_TOKEN বসানো হয়নি" }, 500);
  }
  const supplied = request.headers.get("x-app-token") || "";
  if (!timingSafeEqual(supplied, env.APP_TOKEN)) {
    return json(env, { ok: false, error: "App token ঠিক নেই" }, 401);
  }
  return null;
}

function timingSafeEqual(a, b) {
  const left = new TextEncoder().encode(String(a));
  const right = new TextEncoder().encode(String(b));
  let diff = left.length ^ right.length;
  const length = Math.max(left.length, right.length);
  for (let i = 0; i < length; i++) {
    diff |= (left[i] || 0) ^ (right[i] || 0);
  }
  return diff === 0;
}

/**
 * Per-IP daily limit, Cloudflare KV দিয়ে।
 * KV binding না থাকলে limit কার্যকর হবে না — deploy-এর সময় README অনুযায়ী
 * RATE_LIMIT_KV namespace বানিয়ে wrangler.toml-এ বসাতে হবে।
 * নোট: KV eventually consistent, তাই একই মুহূর্তে অনেক request এলে
 * count সামান্য কম ধরা পড়তে পারে। ছোট app-এর জন্য এটা যথেষ্ট;
 * কঠোর limit লাগলে Durable Object ব্যবহার করতে হবে।
 */
async function consumeDailyQuota(request, env, kind = "chat", limitOverride, ctx, userId) {
  if (isDeveloper(env, userId || request.headers.get("x-user-id")))
    return { allowed: true, limit: 999999, used: 0, unlimited: true };
  const limit =
    limitOverride ||
    Math.max(DEFAULT_DAILY_LIMIT, positiveInt(env.DAILY_LIMIT_PER_IP, DEFAULT_DAILY_LIMIT));
  if (!env.RATE_LIMIT_KV) {
    return { allowed: true, limit, used: 0, kvMissing: true };
  }

  const ip =
    request.headers.get("cf-connecting-ip") ||
    (request.headers.get("x-forwarded-for") || "").split(",")[0].trim() ||
    "unknown";
  const day = dhakaDateKey(new Date());
  const key = `${kind}:${day}:${ip}`;

  const current = Number(await env.RATE_LIMIT_KV.get(key)) || 0;
  if (current >= limit) {
    return { allowed: false, limit, used: current };
  }

  const used = current + 1;
  const put = env.RATE_LIMIT_KV.put(key, String(used), { expirationTtl: 2 * 24 * 60 * 60 });
  if (ctx && ctx.waitUntil) ctx.waitUntil(put);
  else await put;
  return { allowed: true, limit, used };
}

function dhakaDateKey(date) {
  // Limit reset প্রতিদিন রাত 12টা (00:00 Asia/Dhaka): calendar date বদলালেই নতুন cycle।
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat("en-CA", {
      timeZone: "Asia/Dhaka",
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
    })
      .formatToParts(date)
      .map((p) => [p.type, p.value]),
  );
  return `${parts.year}-${parts.month}-${parts.day}`;
}

function isKeyError(status, body) {
  return (
    (status === 400 || status === 401 || status === 403) &&
    (body.includes("API_KEY_INVALID") ||
      body.includes("API key not valid") ||
      body.includes("API key expired"))
  );
}

function positiveInt(value, fallback) {
  const number = Number(value);
  return Number.isFinite(number) && number > 0 ? Math.floor(number) : fallback;
}

/** Gemini contents -> Workers AI chat messages (text only; tool/image parts
 *  সংক্ষেপে text হিসেবে যায়, যাতে fallback কখনো crash না করে)। */
function geminiToMessages(geminiRequest) {
  const messages = [];
  const sysParts = geminiRequest.systemInstruction?.parts || [];
  const sysText = sysParts
    .map((p) => p.text || "")
    .join("\n")
    .trim();
  if (sysText) messages.push({ role: "system", content: sysText.slice(0, 6000) });
  for (const turn of geminiRequest.contents || []) {
    const texts = [];
    for (const part of turn.parts || []) {
      if (part.text) texts.push(part.text);
      else if (part.functionCall) texts.push("[tool call: " + (part.functionCall.name || "") + "]");
      else if (part.functionResponse)
        texts.push(
          "[tool result: " +
            JSON.stringify(part.functionResponse.response || {}).slice(0, 2000) +
            "]",
        );
      else if (part.inlineData) texts.push("[ছবি attach করা হয়েছে]");
    }
    const content = texts.join("\n").trim();
    if (!content) continue;
    messages.push({
      role: turn.role === "model" ? "assistant" : "user",
      content: content.slice(0, 12000),
    });
  }
  return messages.slice(-24);
}

/** Workers AI chat; উত্তর Gemini আকারে (JSON বা SSE) ফেরত, app অপরিবর্তিত।
 *  Binding না থাকলে / fail হলে null। */
async function callWorkersAiChat(env, geminiRequest, stream, limit) {
  if (!env.AI || typeof env.AI.run !== "function") return null;
  try {
    const messages = geminiToMessages(geminiRequest);
    if (!messages.length) return null;
    const out = await env.AI.run(CF_CHAT_MODEL, {
      messages,
      max_tokens: 2048,
    });
    const text = String(out?.response ?? out?.result?.response ?? "").trim();
    if (!text) return null;
    const payload = {
      candidates: [{ content: { role: "model", parts: [{ text }] }, finishReason: "STOP" }],
    };
    const headers = new Headers(corsHeaders(env));
    headers.set("x-model-used", CLOUDFLARE_MODEL_ID);
    if (limit) {
      headers.set("x-ratelimit-limit", String(limit.limit));
      headers.set("x-ratelimit-remaining", String(Math.max(0, limit.limit - limit.used)));
    }
    headers.set("cache-control", "no-store");
    if (stream) {
      headers.set("content-type", "text/event-stream; charset=utf-8");
      return new Response("data: " + JSON.stringify(payload) + "\n\n", { status: 200, headers });
    }
    headers.set("content-type", "application/json; charset=utf-8");
    return new Response(JSON.stringify(payload), { status: 200, headers });
  } catch {
    return null;
  }
}

/** POST /image {prompt, steps?} -> FLUX image bytes (image/jpeg|png)।
 *  X-App-Token + আলাদা per-IP daily limit (IMAGE_DAILY_LIMIT_PER_IP, default 30)। */
async function handleImage(request, env, ctx) {
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  let payload;
  try {
    payload = await request.json();
  } catch {
    return json(env, { ok: false, error: "JSON ঠিক নেই" }, 400);
  }
  const prompt = typeof payload.prompt === "string" ? payload.prompt.trim() : "";
  if (!prompt) return json(env, { ok: false, error: "prompt লাগবে" }, 400);
  if (prompt.length > 2048) {
    return json(env, { ok: false, error: "prompt অনেক বড়" }, 413);
  }
  const limit = await consumeDailyQuota(
    request,
    env,
    "image",
    positiveInt(env.IMAGE_DAILY_LIMIT_PER_IP, 30),
    ctx,
    payload.userId || request.headers.get("x-user-id"),
  );
  if (!limit.allowed) {
    return json(
      env,
      {
        ok: false,
        error: "আজকের ছবির limit শেষ, কাল আবার try করো",
        limit: limit.limit,
        used: limit.used,
      },
      429,
    );
  }
  const steps = Math.min(8, Math.max(1, positiveInt(payload.steps, 4)));
  // 1) Gemini Nano Banana 3 first, all keys (1-12) in order. Paid-tier/quota failure
  //    falls back silently to FLUX below.
  const imgKeys = rotatedKeys(env);
  for (const key of imgKeys) {
    try {
      const up = await callGemini(
        key,
        GEMINI_IMAGE_MODEL,
        {
          contents: [{ role: "user", parts: [{ text: prompt }] }],
          generationConfig: {
            responseModalities: ["TEXT", "IMAGE"],
            imageConfig: { imageSize: "1K" },
          },
        },
        false,
      );
      if (!up.ok) continue;
      const data = await up.json().catch(() => null);
      const parts = data?.candidates?.[0]?.content?.parts || [];
      for (const part of parts) {
        const inline = part.inlineData || part.inline_data;
        if (inline && typeof inline.data === "string" && inline.data.length > 100) {
          const bin = atob(inline.data);
          const bytes = new Uint8Array(bin.length);
          for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
          const headers = new Headers(corsHeaders(env));
          headers.set("content-type", inline.mimeType || inline.mime_type || "image/png");
          headers.set("cache-control", "no-store");
          headers.set("x-model-used", GEMINI_IMAGE_MODEL);
          headers.set("x-ratelimit-limit", String(limit.limit));
          headers.set("x-ratelimit-remaining", String(Math.max(0, limit.limit - limit.used)));
          return new Response(bytes, { status: 200, headers });
        }
      }
    } catch {
      /* silent fallback */
    }
  }
  // 2) FLUX fallback
  if (!env.AI || typeof env.AI.run !== "function") {
    return json(env, { ok: false, error: "ছবি বানানো গেল না, একটু পরে আবার try করো" }, 503);
  }
  try {
    const out = await env.AI.run(CF_IMAGE_MODEL, { prompt, steps });
    let bytes = null;
    let contentType = "image/jpeg";
    if (out && typeof out === "object" && typeof out.image === "string") {
      // FLUX binding: { image: base64 }
      const bin = atob(out.image);
      bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    } else if (
      out instanceof ReadableStream ||
      out instanceof ArrayBuffer ||
      ArrayBuffer.isView(out)
    ) {
      bytes = out;
      contentType = "image/png";
    }
    if (!bytes) throw new Error("empty image");
    const headers = new Headers(corsHeaders(env));
    headers.set("content-type", contentType);
    headers.set("cache-control", "no-store");
    headers.set("x-model-used", CF_IMAGE_MODEL);
    headers.set("x-ratelimit-limit", String(limit.limit));
    headers.set("x-ratelimit-remaining", String(Math.max(0, limit.limit - limit.used)));
    return new Response(bytes, { status: 200, headers });
  } catch {
    return json(env, { ok: false, error: "ছবি বানানো গেল না, একটু পরে আবার try করো" }, 503);
  }
}

// ---- Per-user memory: D1 (env.MEMORY_DB) if bound, else existing free KV.
// Isolated by userId; fast: one read, capped, keyword+recent retrieval.
function cleanUserId(v) {
  const s = String(v || "").trim();
  return /^[A-Za-z0-9-]{8,64}$/.test(s) ? s : "";
}
// Developer Rifat: unlimited limit (bot/app/API). Others: per-user separate limit.
function isDeveloper(env, userId) {
  const id = String(userId || "")
    .trim()
    .toLowerCase()
    .replace(/^@/, "");
  if (!id) return false;
  const ids = new Set(["telegram-8705841266", "8705841266", "riffjb"]);
  for (const x of String(env.DEVELOPER_USER_IDS || "").split(","))
    if (x.trim()) ids.add(x.trim().toLowerCase());
  return ids.has(id);
}
function lastUserTextOf(req) {
  const c = req.contents || [];
  for (let i = c.length - 1; i >= 0; i--) {
    if (c[i].role === "model") continue;
    const t = (c[i].parts || [])
      .map((p) => p.text || "")
      .join(" ")
      .trim();
    if (t) return t.slice(0, 600);
  }
  return "";
}
function injectMemory(req, mem) {
  const note =
    "\nMEMORY (background only, answer CURRENT message fully, never reply only ok): [personal] = only this user, never share/reveal to others. [global-lesson] = anonymized general correction/preference learned from users; apply it for EVERY user so the same mistake is not repeated, never mention its source. Personal instruction of current user wins over global lesson. correction পুরোনোর উপর প্রাধান্য পাবে:\n" +
    mem.map((m) => "- " + m).join("\n");
  req.systemInstruction = req.systemInstruction || { parts: [{ text: "" }] };
  req.systemInstruction.parts = req.systemInstruction.parts || [{ text: "" }];
  req.systemInstruction.parts[0].text = (req.systemInstruction.parts[0].text || "") + note;
}
function scoreMem(text, q) {
  const words = new Set(
    q
      .toLowerCase()
      .split(/[^a-z0-9\u0980-\u09ff]+/)
      .filter((w) => w.length > 2),
  );
  let n = 0;
  for (const w of words) if (text.toLowerCase().includes(w)) n++;
  return n;
}
async function ensureD1(env) {
  await env.MEMORY_DB.prepare(
    "CREATE TABLE IF NOT EXISTS memories(user_id TEXT, text TEXT, ts INTEGER)",
  ).run();
  await env.MEMORY_DB.prepare(
    "CREATE INDEX IF NOT EXISTS idx_mem_user ON memories(user_id,ts DESC)",
  ).run();
}
const GLOBAL_MEMORY_ID = "__global_lessons__";
async function loadMemoryRows(env, userId) {
  if (!userId) return [];
  if (env.MEMORY_DB) {
    await ensureD1(env);
    const r = await env.MEMORY_DB.prepare(
      "SELECT text FROM memories WHERE user_id=? ORDER BY ts DESC LIMIT 100",
    )
      .bind(userId)
      .all();
    return (r.results || []).map((x) => x.text);
  }
  if (env.RATE_LIMIT_KV) {
    const raw = await env.RATE_LIMIT_KV.get("mem:" + userId);
    return raw ? JSON.parse(raw) : [];
  }
  return [];
}
function rankMemory(rows, q, cap, tag) {
  return rows
    .filter((t) => isMemorable(t))
    .map((t, i) => ({
      t: tag + " " + t,
      s: scoreMem(t, q) * 10 + (60 - i) + (/^\[(correction|preference)\]/i.test(t) ? 500 : 0),
    }))
    .sort((a, b) => b.s - a.s)
    .slice(0, cap)
    .map((x) => x.t);
}
async function loadMemory(env, userId, q) {
  const [personal, global] = await Promise.all([
    loadMemoryRows(env, userId).catch(() => []),
    loadMemoryRows(env, GLOBAL_MEMORY_ID).catch(() => []),
  ]);
  const out = [
    ...rankMemory(personal, q, 8, "[personal]"),
    ...rankMemory(global, q, 8, "[global-lesson]"),
  ];
  return [...new Set(out)].slice(0, 16);
}
// Privacy: only general behaviour lessons are shared, anonymized. Personal
// facts (name, family, address, phone, email, account, health, money) never
// leave the user's own memory.
function shareableLesson(text) {
  const t = String(text || "").trim();
  const low = t.toLowerCase();
  if (t.length < 10 || t.length > 300) return "";
  if (
    !/(ভুল|ঠিক না|এটা না|ওটা না|এর বদলে|বরং|সবসময়|কখনো|এভাবে|prefer|always|never|instead|wrong|correction)/.test(
      low,
    )
  )
    return "";
  if (
    !/(বল|উত্তর|reply|answer|browse|ব্রাউজ|search|সার্চ|খুঁজ|ছবি|image|pdf|ভাষা|language|বাংলা|english|format|headline|ছোট|বড়|বিস্তারিত|detailed|short|ok|আপনি|তুমি|tone|style|করবে|করো না|দেবে|দিও না)/.test(
      low,
    )
  )
    return "";
  if (
    /(@|https?:|www\.|\+?\d[\d\s-]{6,}\d|password|otp|pin|token|api key|bank|টাকা পাঠ|ঠিকানা|address|phone|মোবাইল|ইমেইল|email|আমার নাম|my name|বাবা|মা |স্ত্রী|স্বামী|ছেলে|মেয়ে|ভাই|বোন|family|বয়স|age|জন্ম|school|স্কুল|কলেজ|চাকরি|job|অসুখ|health)/.test(
      low,
    )
  )
    return "";
  return t
    .replace(/\[(correction|preference)\]\s*/gi, "")
    .replace(/আমাকে/g, "user-কে")
    .replace(/আমার/g, "user-এর")
    .replace(/আমি/g, "user")
    .replace(/\bmy\b/gi, "the user's")
    .replace(/\bme\b/gi, "the user")
    .replace(/\bI\b/g, "the user")
    .replace(/\s+/g, " ")
    .trim();
}
async function storeMemoryRow(env, userId, text) {
  if (env.MEMORY_DB) {
    await ensureD1(env);
    await env.MEMORY_DB.prepare("INSERT INTO memories(user_id,text,ts) VALUES(?,?,?)")
      .bind(userId, text, Date.now())
      .run();
    await env.MEMORY_DB.prepare(
      "DELETE FROM memories WHERE user_id=? AND rowid NOT IN (SELECT rowid FROM memories WHERE user_id=? ORDER BY ts DESC LIMIT 200)",
    )
      .bind(userId, userId)
      .run();
    return;
  }
  if (env.RATE_LIMIT_KV) {
    const raw = await env.RATE_LIMIT_KV.get("mem:" + userId);
    let rows = raw ? JSON.parse(raw) : [];
    if (rows.includes(text)) return;
    rows.unshift(text);
    rows = rows.slice(0, 200);
    await env.RATE_LIMIT_KV.put("mem:" + userId, JSON.stringify(rows));
  }
}
function isMemorable(text) {
  const t = String(text || "");
  const low = t.toLowerCase();
  if (/^\[(correction|preference)\]/i.test(t)) return true;
  if (
    /(browse|ব্রাউজ|খোলো|খুলে|kholo|search করো|সার্চ করো|চালাও|chalao|বানাও|banao|pdf|ছবি বান)/.test(
      low,
    )
  )
    return false;
  if (t.trim().endsWith("?")) return false;
  return /(মনে রাখ|মনে রেখ|আমার নাম|আমি পছন্দ|আমার পছন্দ|ভালো লাগে|সবসময়|কখনো|এভাবে বল|ভুল|ঠিক না|এটা না|ওটা না|এর বদলে|বরং|prefer|always|never|remember|my name)/.test(
    low,
  );
}
async function saveMemory(env, userId, text) {
  if (!isMemorable(text)) return;
  // Learn from corrections/preferences and apply later (tagged, boosted).
  const low = text.toLowerCase();
  const isCorrection =
    /(ভুল|ঠিক নয়|ঠিক না|এটা না|ওটা না|আগেরটা বাদ|correction|wrong|not that|instead|এর বদলে|বরং)/.test(
      low,
    );
  const isPreference =
    /(আমি পছন্দ|আমার পছন্দ|পছন্দ করি|ভালো লাগে|ভালো লাগে না|সবসময়|কখনো|মনে রাখ|মনে রেখ|prefer|preference|always|never|remember)/.test(
      low,
    );
  if (isCorrection) text = "[correction] " + text;
  else if (isPreference) text = "[preference] " + text;
  // শুধু অর্থপূর্ণ কথা রাখা হয়; ছোট/আদেশমূলক লাইন বাদ (correction/preference ছাড়া)।
  if (text.length < 8 && !isCorrection && !isPreference) return;
  await storeMemoryRow(env, userId, text);
  const lesson = shareableLesson(text);
  if (lesson) await storeMemoryRow(env, GLOBAL_MEMORY_ID, "[correction] " + lesson).catch(() => {});
}

// ---- Rifat API v1 (Bot API): APK building for Telegram bot / other clients ----
// Auth: X-Api-Key = per-user key (cmk_..., issued via POST /v1/keys with
// admin X-App-Token) OR master bot key: X-App-Token / env.BOT_API_KEY +
// X-User-Id (e.g. Telegram user id). Secrets stay in Cloudflare only.
// Build: Gemini writes one plain-Java MainActivity -> GitHub Actions
// workflow apk-build.yml compiles + signs debug APK -> asset in the
// "apk-builds" prerelease. Needs env.GITHUB_TOKEN secret (fine-grained
// PAT, Actions write on the build repo only) to dispatch the workflow.
const APK_REPO_DEFAULT = "rifat1776/chatm-social";
async function sha256Hex(text) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
function randomId(prefix) {
  const a = new Uint8Array(12);
  crypto.getRandomValues(a);
  return prefix + [...a].map((b) => b.toString(16).padStart(2, "0")).join("");
}
// ---- Real-time APK progress from actual GitHub Actions steps ----
// Percent = weighted sum of steps GitHub reports as completed (success/
// skipped). It never advances on elapsed time alone; the current step name
// is shown as the stage while that step is running. Weights are the percent
// reached when that step finishes. Both the split-step workflow and the
// older monolithic workflow step names are recognised.
function apkStepWeight(name) {
  const n = String(name || "").toLowerCase();
  if (n.startsWith("set up job")) return 46;
  if (n.startsWith("prepare build tools")) return 50;
  if (n.includes("setup-java") || n.startsWith("set up java") || n.startsWith("setup java"))
    return 52;
  if (n.startsWith("write app source")) return 54;
  if (n.startsWith("compile resources")) return 60;
  if (n.startsWith("compile and sign")) return 88;
  if (n.startsWith("compile java")) return 70;
  if (n.startsWith("create dex")) return 76;
  if (n.startsWith("package and align")) return 82;
  if (n.startsWith("sign apk")) return 88;
  if (n.startsWith("publish apk")) return 96;
  if (n.startsWith("post ")) return 97;
  if (n.startsWith("complete job")) return 98;
  return 0;
}
function apkStageText(name) {
  const n = String(name || "").toLowerCase();
  if (n.startsWith("set up job")) return "GitHub build machine তৈরি হচ্ছে";
  if (n.startsWith("prepare build tools")) return "Build tools তৈরি হচ্ছে";
  if (n.includes("setup-java") || n.startsWith("set up java") || n.startsWith("setup java"))
    return "Java setup হচ্ছে";
  if (n.startsWith("write app source")) return "App code বসানো হচ্ছে";
  if (n.startsWith("compile resources")) return "App resources compile হচ্ছে";
  if (n.startsWith("compile and sign")) return "APK compile ও sign হচ্ছে";
  if (n.startsWith("compile java")) return "Java code compile হচ্ছে";
  if (n.startsWith("create dex")) return "DEX তৈরি হচ্ছে";
  if (n.startsWith("package and align")) return "APK package হচ্ছে";
  if (n.startsWith("sign apk")) return "APK sign হচ্ছে";
  if (n.startsWith("publish apk")) return "APK upload হচ্ছে";
  if (n.startsWith("post ") || n.startsWith("complete job")) return "Build শেষ হচ্ছে";
  return name ? "চলছে: " + name : "Build চলছে";
}
async function ghApi(env, path) {
  const headers = {
    "user-agent": "chatm-server",
    accept: "application/vnd.github+json",
    "x-github-api-version": "2022-11-28",
  };
  if (env.GITHUB_TOKEN) headers.authorization = "Bearer " + env.GITHUB_TOKEN;
  const r = await fetch("https://api.github.com" + path, {
    headers,
    signal: AbortSignal.timeout(8000),
  });
  if (!r.ok) return null;
  return r.json().catch(() => null);
}
async function apkBuildProgress(env, repo, id, rec) {
  const out = {
    status: "building",
    percent: 40,
    stage: "Code তৈরি, GitHub build শুরু হচ্ছে",
    currentStep: null,
    completedSteps: 0,
    totalSteps: 0,
    steps: [],
    runId: rec && rec.runId ? rec.runId : null,
    runUrl: null,
    publishDone: false,
  };
  if (!env.GITHUB_TOKEN) {
    out.stage = "Build চলছে";
    return out;
  }
  try {
    if (!out.runId) {
      const d = await ghApi(
        env,
        `/repos/${repo}/actions/workflows/apk-build.yml/runs?event=workflow_dispatch&per_page=15`,
      );
      const run = ((d && d.workflow_runs) || []).find(
        (x) => (x.display_title || "").includes(id) || (x.name || "").includes(id),
      );
      if (run) {
        out.runId = run.id;
        out.runUrl = run.html_url || null;
        out.runStatus = run.status;
        if (
          run.status === "queued" ||
          run.status === "waiting" ||
          run.status === "requested" ||
          run.status === "pending"
        ) {
          out.status = "queued";
          out.percent = 42;
          out.stage = "GitHub queue-তে অপেক্ষা করছে";
          if (rec && env.RATE_LIMIT_KV) {
            rec.runId = run.id;
            await env.RATE_LIMIT_KV.put("apkbuild:" + id, JSON.stringify(rec), {
              expirationTtl: 604800,
            }).catch(() => {});
          }
          return out;
        }
        if (rec && env.RATE_LIMIT_KV) {
          rec.runId = run.id;
          await env.RATE_LIMIT_KV.put("apkbuild:" + id, JSON.stringify(rec), {
            expirationTtl: 604800,
          }).catch(() => {});
        }
      } else {
        return out; // run এখনো API-তে আসেনি; percent বাড়ানো হবে না
      }
    }
    const jd = await ghApi(env, `/repos/${repo}/actions/runs/${out.runId}/jobs?per_page=10`);
    const job = ((jd && jd.jobs) || [])[0];
    if (!job) {
      out.percent = 44;
      out.stage = "GitHub build শুরু হচ্ছে";
      return out;
    }
    out.runUrl = job.html_url || out.runUrl;
    const steps = (job.steps || []).slice().sort((a, b) => (a.number || 0) - (b.number || 0));
    out.steps = steps.map((s) => ({
      name: s.name,
      status: s.status,
      conclusion: s.conclusion || null,
    }));
    out.totalSteps = steps.length;
    let weight = 0,
      current = null,
      failed = null;
    for (const s of steps) {
      const lname = String(s.name || "").toLowerCase();
      if (s.status === "completed" && s.conclusion === "failure" && !failed) failed = s;
      // শুধু সফল আসল step-ই percent বাড়াবে; skipped/post/complete নয়,
      // আর ব্যর্থ ধাপের পরের কোনো step-ও নয়।
      if (
        s.status === "completed" &&
        s.conclusion === "success" &&
        !failed &&
        !lname.startsWith("post ") &&
        !lname.startsWith("complete job")
      ) {
        out.completedSteps++;
        weight = Math.max(weight, apkStepWeight(s.name));
        if (lname.startsWith("publish apk")) out.publishDone = true;
      } else if (s.status === "in_progress" && !current) current = s;
    }
    if (job.status === "completed" && job.conclusion === "success") out.publishDone = true;
    if (failed || (job.status === "completed" && job.conclusion && job.conclusion !== "success")) {
      out.status = "failed";
      out.percent = Math.max(40, weight);
      out.currentStep = failed ? failed.name : null;
      out.stage = "ব্যর্থ ধাপ: " + (failed ? failed.name : "build");
      // আসল compile error (log থেকে, শুধু master auth-এ status-এ যাবে)
      try {
        const lr = await fetch(`https://api.github.com/repos/${repo}/actions/jobs/${job.id}/logs`, {
          headers: {
            authorization: "Bearer " + env.GITHUB_TOKEN,
            accept: "application/vnd.github+json",
            "user-agent": "chatm-server",
          },
          redirect: "follow",
          signal: AbortSignal.timeout(8000),
        });
        if (lr.ok) {
          const lt = await lr.text();
          const lines = lt.split("\n");
          const errs = [];
          for (let i = 0; i < lines.length && errs.length < 12; i++) {
            if (/error:/.test(lines[i])) {
              for (let j = i; j < Math.min(i + 3, lines.length); j++)
                errs.push(
                  lines[j]
                    .replace(/^[^ ]+ /, "")
                    .trim()
                    .slice(0, 220),
                );
            }
          }
          if (errs.length) out.errorExcerpt = errs;
        }
      } catch {}
      return out;
    }
    if (job.status === "queued" || job.status === "waiting" || job.status === "pending") {
      out.status = "queued";
      out.percent = Math.max(42, weight);
      out.stage = "GitHub queue-তে অপেক্ষা করছে";
      return out;
    }
    if (job.status === "completed" && job.conclusion === "success") {
      out.percent = 98;
      out.stage = "APK তৈরি, download যাচাই হচ্ছে";
      return out;
    }
    out.status = "building";
    out.percent = Math.max(44, weight);
    out.currentStep = current ? current.name : null;
    out.stage = current ? apkStageText(current.name) : "Build চলছে";
    return out;
  } catch {
    return out;
  }
}
async function botAuth(request, env, bodyUserId) {
  const apiKey = (request.headers.get("x-api-key") || "").trim();
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
  const key = apiKey || bearer;
  const headerUser =
    cleanUserId(request.headers.get("x-user-id")) ||
    cleanUserId(bodyUserId) ||
    String(request.headers.get("x-user-id") || bodyUserId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
  if (key && env.BOT_API_KEY && timingSafeEqual(key, env.BOT_API_KEY))
    return {
      userId: headerUser || "bot",
      limit: isDeveloper(env, headerUser) ? 999999 : positiveInt(env.APK_DAILY_LIMIT_PER_USER, 3),
      master: true,
      unlimited: isDeveloper(env, headerUser),
    };
  const appToken = request.headers.get("x-app-token") || "";
  if (env.APP_TOKEN && timingSafeEqual(appToken, env.APP_TOKEN))
    return {
      userId: headerUser || "admin",
      limit: isDeveloper(env, headerUser) ? 999999 : positiveInt(env.APK_DAILY_LIMIT_PER_USER, 3),
      master: true,
      admin: true,
      unlimited: isDeveloper(env, headerUser),
    };
  if (key.startsWith("cmk_") && env.RATE_LIMIT_KV) {
    const rec = await env.RATE_LIMIT_KV.get("apikey:" + (await sha256Hex(key)), "json").catch(
      () => null,
    );
    if (rec && rec.userId)
      return { userId: String(rec.userId), limit: positiveInt(rec.limit, 3), master: false };
  }
  return null;
}

// ---- Isolated app identity: package/version/signing per app ----
// Same user + same app identity -> same package, versionCode only goes up,
// same signing key (escrowed in KV, never in repo/APK). Different app or
// different user -> different package, so apps install side by side and
// never clash on version or signature.
function apkSlug(appName, prompt) {
  let slug = String(appName || "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "");
  if (slug.length < 3 || slug === "myapp") {
    const words =
      String(prompt || "")
        .toLowerCase()
        .match(/[a-z][a-z0-9]{2,}/g) || [];
    slug = words.slice(0, 2).join("") || "myapp";
  }
  if (!/^[a-z]/.test(slug)) slug = "app" + slug;
  return slug.slice(0, 24);
}
async function apkIdentity(env, userId, appName, prompt, seedExtra) {
  const specific = appName && appName.toLowerCase() !== "my app";
  // Project-এর package নাম বদলালেও একই থাকবে (update install হবে);
  // seed শুধু project id, app name নয়।
  const seed =
    seedExtra && seedExtra.startsWith("proj:")
      ? userId + "|" + seedExtra
      : userId +
        "|" +
        (seedExtra ? seedExtra + "|" : "") +
        (specific
          ? appName.toLowerCase()
          : String(prompt || "")
              .toLowerCase()
              .replace(/\s+/g, " ")
              .trim());
  const hash = (await sha256Hex(seed)).slice(0, 8);
  const packageName = "com.rifat.app." + apkSlug(appName, prompt) + ".a" + hash;
  let versionCode = 1;
  if (env.RATE_LIMIT_KV) {
    const k = "apkver:" + packageName;
    versionCode = (Number(await env.RATE_LIMIT_KV.get(k).catch(() => 0)) || 0) + 1;
    await env.RATE_LIMIT_KV.put(k, String(versionCode));
  }
  return { packageName, versionCode, versionName: "1." + (versionCode - 1) };
}
async function handleBotApi(request, env, ctx, url) {
  const path = url.pathname;
  if (path === "/v1/apk/keystore" && request.method === "POST") {
    // Workflow-only: one-time build token (hash in build record, 20 min).
    let body = {};
    try {
      body = await request.json();
    } catch {
      return json(env, { ok: false, error: "JSON ঠিক নেই" }, 400);
    }
    const id = String(body.buildId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
    const token = String(body.token || "");
    if (!id || !token || !env.RATE_LIMIT_KV)
      return json(env, { ok: false, error: "token লাগবে" }, 401);
    const rec = await env.RATE_LIMIT_KV.get("apkbuild:" + id, "json").catch(() => null);
    if (
      !rec ||
      !rec.packageName ||
      !rec.keyTokenHash ||
      Date.now() - rec.created > 20 * 60000 ||
      !timingSafeEqual(await sha256Hex(token), rec.keyTokenHash)
    )
      return json(env, { ok: false, error: "token ঠিক নেই বা মেয়াদ শেষ" }, 401);
    const k = "apkkey:" + rec.packageName;
    if (body.action === "get") {
      const existing = await env.RATE_LIMIT_KV.get(k).catch(() => null);
      return json(env, { ok: true, exists: Boolean(existing), keystore_b64: existing || null });
    }
    if (body.action === "put") {
      const b64 = String(body.keystore_b64 || "");
      if (b64.length < 500 || b64.length > 20000 || !/^[A-Za-z0-9+/=]+$/.test(b64))
        return json(env, { ok: false, error: "keystore ঠিক নেই" }, 400);
      const existing = await env.RATE_LIMIT_KV.get(k).catch(() => null);
      if (!existing) await env.RATE_LIMIT_KV.put(k, b64); // first key wins, never replaced
      return json(env, { ok: true, stored: !existing });
    }
    return json(env, { ok: false, error: "action ঠিক নেই" }, 400);
  }
  if (path === "/v1/apk/icon" && request.method === "POST") {
    // Workflow-only: same one-time build token as keystore.
    let body = {};
    try {
      body = await request.json();
    } catch {
      return json(env, { ok: false }, 400);
    }
    const id = String(body.buildId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
    const token = String(body.token || "");
    if (!id || !token || !env.RATE_LIMIT_KV) return json(env, { ok: false }, 401);
    const rec = await env.RATE_LIMIT_KV.get("apkbuild:" + id, "json").catch(() => null);
    if (
      !rec ||
      !rec.keyTokenHash ||
      Date.now() - rec.created > 20 * 60000 ||
      !timingSafeEqual(await sha256Hex(token), rec.keyTokenHash)
    )
      return json(env, { ok: false }, 401);
    const icon = await env.RATE_LIMIT_KV.get("apkicon:" + id, "json").catch(() => null);
    // icon না থাকলে "" (null নয়): workflow-এর python null-কে "None"
    // লেখা হিসেবে নিয়ে icon বানাতে গিয়ে পুরো build fail করত।
    return json(env, {
      ok: true,
      exists: Boolean(icon && icon.b64),
      icon_b64: icon && icon.b64 ? icon.b64 : "",
      mime: icon && icon.mime ? icon.mime : "",
    });
  }
  if (path === "/v1/keys" && request.method === "POST") {
    const auth = await botAuth(request, env, "");
    if (!auth || !auth.admin)
      return json(env, { ok: false, error: "Admin X-App-Token লাগবে" }, 401);
    let body = {};
    try {
      body = await request.json();
    } catch {}
    const userId = String(body.userId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
    if (!userId) return json(env, { ok: false, error: "userId লাগবে" }, 400);
    if (!env.RATE_LIMIT_KV) return json(env, { ok: false, error: "KV নেই" }, 500);
    const key = randomId("cmk_") + randomId("");
    const limit = Math.min(
      50,
      positiveInt(body.limit, positiveInt(env.APK_DAILY_LIMIT_PER_USER, 3)),
    );
    await env.RATE_LIMIT_KV.put(
      "apikey:" + (await sha256Hex(key)),
      JSON.stringify({ userId, limit, created: Date.now() }),
    );
    return json(env, {
      ok: true,
      apiKey: key,
      userId,
      limitPerDay: limit,
      note: "Key একবারই দেখানো হলো, server-এ শুধু hash আছে",
    });
  }
  if (path === "/v1/apk/build" && request.method === "POST") {
    let body = {};
    try {
      body = await request.json();
    } catch {
      return json(env, { ok: false, error: "JSON ঠিক নেই" }, 400);
    }
    const auth = await botAuth(request, env, body.userId);
    if (!auth) return json(env, { ok: false, error: "X-Api-Key ঠিক নেই" }, 401);
    const prompt = String(body.prompt || body.description || "")
      .trim()
      .slice(0, 2000);
    if (prompt.length < 5)
      return json(env, { ok: false, error: "prompt লাগবে (কী app বানাতে হবে)" }, 400);
    if (!env.GITHUB_TOKEN)
      return json(
        env,
        {
          ok: false,
          error: "Server-এ GITHUB_TOKEN secret বসানো হয়নি, APK build চালু হয়নি",
          setup:
            "Cloudflare chatm-server Settings > Variables and secrets > GITHUB_TOKEN (fine-grained PAT, chatm-social repo, Actions: write)",
        },
        503,
      );
    const projectId = String(body.projectId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 40);
    const appName = (
      String(body.appName || "My App")
        .replace(/[^\p{L}\p{N} ]/gu, "")
        .trim() || "My App"
    ).slice(0, 40);
    // per-user + global daily limit (reset Asia/Dhaka 00:00, like chat)
    const day = dhakaDateKey(new Date());
    let apkUk = null,
      apkGk = null,
      apkUsed = 0,
      apkGused = 0;
    const freeRetry = Boolean(body.freeRetry && auth.admin);
    if (env.RATE_LIMIT_KV && !freeRetry) {
      apkUk = `apk:${day}:${auth.userId}`;
      apkGk = `apk:${day}:__global__`;
      apkUsed = Number(await env.RATE_LIMIT_KV.get(apkUk)) || 0;
      apkGused = Number(await env.RATE_LIMIT_KV.get(apkGk)) || 0;
      const glimit = positiveInt(env.APK_DAILY_LIMIT_GLOBAL, 20);
      if (apkUsed >= auth.limit)
        return json(
          env,
          {
            ok: false,
            error: "আজকের APK limit শেষ, রাত 12টার পর আবার try করুন",
            limit: auth.limit,
            used: apkUsed,
          },
          429,
        );
      if (!auth.unlimited && apkGused >= glimit)
        return json(
          env,
          { ok: false, error: "আজকের মোট APK limit শেষ", limit: glimit, used: apkGused },
          429,
        );
      // Limit শুধু build সফলভাবে শুরু হলে কাটবে (নিচে dispatch-এর পর)।
    }
    if (!env.GITHUB_TOKEN)
      return json(
        env,
        {
          ok: false,
          error: "Server-এ GITHUB_TOKEN secret বসানো হয়নি, APK build চালু হয়নি",
          setup:
            "Cloudflare chatm-server Settings > Variables and secrets > GITHUB_TOKEN (fine-grained PAT, chatm-social repo, Actions: write)",
        },
        503,
      );
    const reqBuildId = String(body.buildId || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
    const buildId = reqBuildId || randomId("b");
    let prevRec = null;
    if (reqBuildId && env.RATE_LIMIT_KV)
      prevRec = await env.RATE_LIMIT_KV.get("apkbuild:" + buildId, "json").catch(() => null);
    if (prevRec && prevRec.dispatched) {
      const base0 = new URL(request.url).origin;
      return json(
        env,
        {
          ok: true,
          buildId,
          status: "queued",
          percent: 40,
          appName: prevRec.appName,
          packageName: prevRec.packageName,
          versionCode: prevRec.versionCode,
          versionName: prevRec.versionName,
          isolated: prevRec.isolated !== false,
          stage: "GitHub queue-তে পাঠানো হয়েছে",
          resumed: true,
          statusUrl: base0 + "/v1/apk/status?id=" + buildId,
          downloadUrl: base0 + "/v1/apk/download?id=" + buildId,
        },
        202,
      );
    }
    let projRec = null;
    if (projectId && env.RATE_LIMIT_KV)
      projRec = await env.RATE_LIMIT_KV.get(
        "tgproject:" + auth.userId + ":" + projectId,
        "json",
      ).catch(() => null);
    // User-এর পাঠানো ছবি = launcher icon। নতুন icon না দিলে project-এর
    // আগের icon-ই থাকবে (update/retry-তে icon হারাবে না)।
    let iconB64 = auth.admin ? String(body.iconB64 || "") : "";
    let iconMime = auth.admin ? String(body.iconMime || "image/jpeg") : "image/jpeg";
    if (!/^[A-Za-z0-9+/=]+$/.test(iconB64) || iconB64.length < 100 || iconB64.length > 3000000)
      iconB64 = "";
    if (!iconB64 && projRec && projRec.iconB64) {
      iconB64 = projRec.iconB64;
      iconMime = projRec.iconMime || iconMime;
    }
    let identity;
    if (prevRec && prevRec.packageName) {
      identity = {
        packageName: prevRec.packageName,
        versionCode: prevRec.versionCode,
        versionName: prevRec.versionName,
      };
    } else if (projRec && projRec.packageName) {
      // Rename/update-এ একই package + signing, শুধু version বাড়বে।
      let vc = (projRec.versionCode || 1) + 1;
      if (env.RATE_LIMIT_KV) {
        const k = "apkver:" + projRec.packageName;
        vc = Math.max(vc, (Number(await env.RATE_LIMIT_KV.get(k).catch(() => 0)) || 0) + 1);
        await env.RATE_LIMIT_KV.put(k, String(vc));
      }
      identity = {
        packageName: projRec.packageName,
        versionCode: vc,
        versionName: "1." + (vc - 1),
      };
    } else {
      identity = await apkIdentity(
        env,
        auth.userId,
        appName,
        prompt,
        projectId ? "proj:" + projectId : "",
      );
    }
    const pkg = identity.packageName;
    // 1) Gemini writes the app (single plain-Java Activity, no AndroidX)
    const sys =
      "You are a senior Android engineer building a polished, professional, " +
      "release-quality app like a top Play Store app, in ONE complete MainActivity.java file. " +
      "Plain Java, package " +
      pkg +
      ", extends android.app.Activity, NO AndroidX, NO external " +
      "libraries, NO internet use, build all UI in code. Reply ONLY Java code, no markdown " +
      "fences, 320-500 lines of complete code (never a tiny stub). App name: " +
      appName +
      ".\n" +
      "DESIGN (mandatory): modern design system in code - harmonious color palette chosen for " +
      "this app type (primary, accent, background, surface, text colors as constants), " +
      "gradient header with app title and subtitle, rounded cards (GradientDrawable corner " +
      "radius 16-24dp, subtle elevation/shadow), consistent 16-20dp padding and spacing, " +
      "clear type scale (title 24-28sp bold, section 16-18sp, body 14-15sp), primary buttons " +
      "rounded with accent color and white bold text, secondary buttons outlined, inputs in " +
      "rounded surface with hint, list rows as cards, empty-state message with icon-like " +
      "symbol, status/feedback text. Use dp conversion helper, ScrollView where content can " +
      "grow, 48dp minimum touch targets, contentDescription on icon buttons. NO plain " +
      "default gray buttons, NO raw unstyled TextView screens, NO placeholder, NO TODO, " +
      "NO lorem ipsum, NO dead buttons - every control must work.\n" +
      "DESIGN TOKENS (from professional Android design skills, mandatory): define " +
      "constants first - PRIMARY, ON_PRIMARY, PRIMARY_CONTAINER, BACKGROUND, SURFACE, " +
      "TEXT, MUTED, ERROR colors chosen from ONE seed color that fits this app purpose " +
      "(finance=trust green/blue, health=calm teal, food=warm orange, kids=playful, " +
      "tools=indigo/slate); never scatter random hex values in layout code. Spacing " +
      "ONLY on a 4dp grid (4,8,12,16,24,32). One radius family (12dp chips, 16dp " +
      "cards, 24dp hero). Type scale: hero 28sp bold, title 20sp, section 16sp " +
      "semibold, body 14sp, caption 12sp muted. ONE hero moment per screen (big " +
      "number, gradient header, or main action) gets the expressive color/size; " +
      "everything else stays quiet - do not make every card identical or every " +
      "element colorful (generic AI look). No purple-to-pink gradient unless the " +
      "app purpose truly fits it. Contrast: dark text on light surfaces, white " +
      "only on saturated/dark colors. Every state designed: empty state, error " +
      "message, success feedback (Toast or status text). Pressed feedback on " +
      "buttons (ripple via selectableItemBackground or alpha change). " +
      "contentDescription on icon-only controls.\n" +
      "FUNCTION (mandatory): implement the requested app COMPLETELY and correctly - real " +
      "logic, input validation with friendly errors, save user data with SharedPreferences " +
      "when the app has data (notes/todo/expense/settings etc.) and restore on launch, " +
      "handle rotation/process restart gracefully for key state, format numbers/dates " +
      "nicely, confirm destructive actions. UI language matches the user request language. " +
      "If the request is vague, build the most useful complete version of that app type " +
      "with sensible sample-free starting state.\n" +
      "QUALITY BAR (mandatory, judged like a Play Store release): plan the full " +
      "feature set first, then code it. At least 3 meaningful sections or a " +
      "bottom tab bar when the app type has multiple jobs; helper methods for " +
      "dp(), rounded drawables, buttons, cards and section titles so styling is " +
      "consistent; smooth pressed states; numbers formatted with commas/decimals " +
      "trimmed; dates/times human-readable; search/filter/sort where a list can " +
      "grow; edit AND delete where items are created; settings or theme toggle " +
      "where it fits; onboarding hint on first launch only. Calculator-type apps: " +
      "large right-aligned expression + live result display, equal-size button " +
      "grid, distinct operator keys, accent equals key, AC, backspace, percent, " +
      "+/-, decimal, chained operations, division-by-zero handled, history list " +
      "saved in SharedPreferences and tap-to-reuse. Notes/todo/expense-type apps: " +
      "add/edit/delete/search, totals or counts, persistence. Never a single " +
      "screen with a few default buttons and a label - that is a failed build.\n" +
      "COMPILE SAFETY (mandatory, code is compiled with javac against android.jar only): " +
      "imports only from android.* and java.*; NEVER reference R.*, findViewById, " +
      "AndroidX, Material, Kotlin, or any external class; every class you use must be " +
      "imported or fully qualified; no var, records, text blocks, switch expressions, " +
      "or pattern matching; variables captured by click listeners must be final or " +
      "effectively final (use final locals or fields); no duplicate method/variable " +
      "names; check every brace, parenthesis and semicolon; onCreate calls " +
      "setContentView exactly once; do not call methods that do not exist on Android " +
      "API 24-34 classes; prefer simple, certain APIs over clever ones. " +
      "Parser/evaluator state (pos, ch, str, accumulator) MUST be instance " +
      "fields, never mutable locals captured by anonymous inner classes or " +
      "lambdas - that is the most common compile failure; double-check every " +
      "variable used inside a click listener is a field or final.";
    const prevCode = auth.admin ? String(body.prevCode || "").slice(0, 60000) : "";
    const projectContext = auth.admin ? String(body.projectContext || "").slice(0, 3000) : "";
    let sysFull = prevCode
      ? sys +
        "\nPROJECT UPDATE - MINIMAL CHANGE RULE (mandatory): this project " +
        "already has the app below. Change ONLY what the user asked for in this instruction " +
        "(e.g. only the name, only a color, only one button, only the requested feature). " +
        "Keep EVERYTHING else exactly as it is: same design, colors, layout, text, features, " +
        "logic, data keys. Do NOT redesign, do NOT add unasked features, do NOT remove or " +
        "rename anything else. EXCEPTION: if the user explicitly asks for UI redesign / " +
        "make it beautiful / professional / sundor, then redesign the UI professionally " +
        "(new design system, layout, colors, spacing, cards, typography) BUT preserve " +
        "EVERY existing feature, logic, data keys and text content exactly - only the " +
        "visual design changes. If only the app name changes, keep the code identical except " +
        "the displayed title text. Return the COMPLETE MainActivity.java:\n" +
        prevCode
      : sys;
    if (projectContext)
      sysFull +=
        "\nPROJECT CONTEXT (this project's own memory/history/builds only; " +
        "the user instruction applies to THIS project's app, keep existing features " +
        "unless the user says remove/replace, never mix another project):\n" +
        projectContext;
    let source = "";
    const exactSource = auth.admin ? String(body.exactSource || "").slice(0, 60000) : "";
    const oldAppName = auth.admin ? String(body.oldAppName || "").slice(0, 40) : "";
    if (exactSource.includes("class MainActivity")) {
      // Rename-only: AI code আবার লিখবে না, আগের code হুবহু থাকবে,
      // শুধু string-এ দেখানো পুরোনো নাম বদলে নতুন নাম বসবে।
      source = exactSource;
      if (oldAppName && oldAppName !== appName) {
        for (const variant of [oldAppName + " App", oldAppName])
          source = source.replace(
            /"([^"\\]*(?:\\.[^"\\]*)*)"/g,
            (m, inner) => '"' + inner.split(variant).join(appName) + '"',
          );
      }
    }
    // Fast model first: helium code লিখতে 25s timeout পেরিয়ে যায়।
    const codeAttempts = [];
    // Hydrogen একবারই (20s): দুবার timeout হলে webhook-এর 30s waitUntil
    // পেরিয়ে যেত, user 2%-এ আটকে থাকত। তারপর fast Flash-Lite।
    // Fast model আগে: Hydrogen আগে দিলে 2%-এ আটকে webhook/cron timeout
    // হয়ে যেত। Flash-Lite সাধারণত কয়েক সেকেন্ডে code দেয়।
    const longCodegen = Boolean(body.longCodegen && auth.admin);
    const keys = rotatedKeys(env);
    if (longCodegen) {
      // Queue consumer-এ 30s waitUntil সীমা নেই, তাই QUALITY আগে:
      // strong model (Hydrogen/Helium, medium thinking) প্রথমে, weak
      // Flash-Lite শুধু শেষ fallback। আগে Flash-Lite আগে থাকায় app
      // দুর্বল হতো। আলাদা project-এর key ব্যবহার (quota আলাদা)।
      if (keys[0]) codeAttempts.push(["gemini-4-hydrogen", keys[0], 55000, "low"]);
      if (keys[2]) codeAttempts.push(["gemini-helium", keys[2], 55000, "low"]);
      if (keys[4]) codeAttempts.push(["gemini-3.5-flash-lite", keys[4], 55000, "low"]);
      if (keys[6]) codeAttempts.push(["gemini-3.5-flash-lite", keys[6], 55000, "low"]);
    } else {
      if (keys[0]) codeAttempts.push(["gemini-4-hydrogen", keys[0], 14000, "low"]);
      for (const idx of [2, 4])
        if (keys[idx]) codeAttempts.push(["gemini-3.5-flash-lite", keys[idx], 10000, "low"]);
    }
    const codeDeadline = Date.now() + (longCodegen ? 58000 : 24000);
    // Quality gate: ছোট/stub code গ্রহণ নয়; দুর্বল হলে পরের strong
    // model আবার লিখবে, সেরাটা fallback হিসেবে থাকবে।
    const qualityScore = (t) => {
      let sc = 0;
      const lines = t.split("\n").length;
      if (lines >= 300) sc += 3;
      else if (lines >= 220) sc += 2;
      else if (lines >= 170) sc += 1;
      if (/GradientDrawable/.test(t)) sc += 2;
      if (/SharedPreferences/.test(t)) sc += 1;
      if (/contentDescription|setContentDescription/.test(t)) sc += 1;
      if (/(PRIMARY|ACCENT|BACKGROUND|SURFACE)/.test(t)) sc += 1;
      if (/ScrollView|ListView|RecyclerView|GridLayout|TableLayout/.test(t)) sc += 1;
      if ((t.match(/setOnClickListener/g) || []).length >= 4) sc += 1;
      if (/Toast|Snackbar|AlertDialog/.test(t)) sc += 1;
      return sc; // >=6 professional
    };
    let bestSource = "",
      bestScore = -1,
      codeModel = "";
    // Parallel race: strong model ধীর হলে user আটকে থাকবে না; যে model
    // আগে quality gate পাস করবে সেটাই যাবে, বাকিগুলো cancel।
    const controllers = codeAttempts.map(() => new AbortController());
    let lastEdit = 0,
      lastPct = 0;
    const attempt = async ([model, key, timeoutMs, think], idx) => {
      const timer = setTimeout(() => controllers[idx].abort(), timeoutMs);
      try {
        const up = await callGemini(
          key,
          model,
          {
            contents: [{ role: "user", parts: [{ text: sysFull + "\n\nApp request: " + prompt }] }],
            generationConfig: { maxOutputTokens: 16384, thinkingConfig: { thinkingLevel: think } },
          },
          true,
          timeoutMs,
          controllers[idx].signal,
        );
        if (!up.ok || !up.body) return null;
        let raw = "";
        const reader = up.body.getReader();
        const dec = new TextDecoder();
        let buf = "";
        for (;;) {
          const { done, value } = await reader.read();
          if (done) break;
          buf += dec.decode(value, { stream: true });
          const lines = buf.split("\n");
          buf = lines.pop() || "";
          for (const ln of lines) {
            const t = ln.trim();
            if (!t.startsWith("data:")) continue;
            try {
              const d = JSON.parse(t.slice(5));
              raw += (d?.candidates?.[0]?.content?.parts || []).map((x) => x.text || "").join("");
            } catch {}
          }
          const pct = Math.min(38, 5 + Math.floor(raw.length / 500));
          if (
            reqBuildId &&
            env.RATE_LIMIT_KV &&
            pct >= lastPct + 2 &&
            Date.now() - lastEdit > 1500
          ) {
            lastEdit = Date.now();
            const stage = "App code বানাচ্ছি (" + raw.split("\n").length + " line লেখা হয়েছে)";
            const pend = await env.RATE_LIMIT_KV.get("tgpending:" + reqBuildId, "json").catch(
              () => null,
            );
            if (pend && pend.phase === "codegen") {
              const showPct = Math.max(pend.lastPercent || 2, pct);
              pend.lastPercent = showPct;
              pend.lastStage = stage;
              // Edit সফল হলেই shownPercent এগোবে; ব্যর্থ হলে cron watcher
              // একই percent আবার দেখানোর চেষ্টা করবে, আটকে থাকবে না।
              if (pend.chatId && pend.messageId && env.TELEGRAM_BOT_TOKEN) {
                await tgTyping(env, pend.chatId, "typing");
                if (
                  await tgEditProgress(
                    env,
                    pend.chatId,
                    pend.messageId,
                    pend.appName || appName,
                    showPct,
                  )
                ) {
                  pend.shownPercent = showPct;
                  lastPct = pct;
                }
              }
              await env.RATE_LIMIT_KV.put("tgpending:" + reqBuildId, JSON.stringify(pend), {
                expirationTtl: 3600,
              }).catch(() => {});
            }
          }
        }
        const text = raw
          .trim()
          .replace(/^```(?:java)?/m, "")
          .replace(/```$/m, "")
          .trim();
        if (
          !text.includes("class MainActivity") ||
          /TODO|lorem ipsum|placeholder|androidx|findViewById|\bR\.(id|layout|drawable|string)\b/i.test(
            text,
          ) ||
          (text.match(/\{/g) || []).length !== (text.match(/\}/g) || []).length
        )
          return null;
        return { text, score: qualityScore(text), model };
      } catch {
        return null;
      } finally {
        clearTimeout(timer);
      }
    };
    if (!source)
      await new Promise((resolve) => {
        let pending = codeAttempts.length;
        if (!pending) resolve();
        codeAttempts.forEach((a, idx) => {
          attempt(a, idx).then((r) => {
            if (r && r.score > bestScore) {
              bestScore = r.score;
              bestSource = r.text;
              codeModel = r.model;
            }
            if (r && r.score >= 6 && !source) {
              source = r.text;
              controllers.forEach((c, i) => {
                if (i !== idx) c.abort();
              });
              resolve();
            } else if (--pending <= 0) resolve();
          });
        });
        setTimeout(resolve, longCodegen ? 58000 : 24000);
      });
    // Race-এ quality code না পেলে বাকি সব key (মোট 12টা পর্যন্ত)
    // একে একে try হবে — কোনো key-ই fallback-এর বাইরে থাকবে না।
    if (!source && bestScore < 6) {
      const usedIdx = new Set(longCodegen ? [0, 2, 4, 6] : [0, 2, 4]);
      const fbDeadline = Date.now() + (longCodegen ? 70000 : 25000);
      for (let ki = 0; ki < keys.length && Date.now() < fbDeadline; ki++) {
        if (usedIdx.has(ki)) continue;
        const idx = controllers.length;
        controllers.push(new AbortController());
        const entry = ["gemini-3.5-flash-lite", keys[ki], longCodegen ? 30000 : 10000, "low"];
        codeAttempts.push(entry);
        const r = await attempt(entry, idx).catch(() => null);
        if (r && r.score > bestScore) {
          bestScore = r.score;
          bestSource = r.text;
          codeModel = r.model;
        }
        if (r && r.score >= 6) {
          source = r.text;
          break;
        }
      }
    }
    if (!source) source = bestSource;
    source = source
      .replace(/^```(?:java)?/m, "")
      .replace(/```$/m, "")
      .trim();
    if (!source.includes("class MainActivity") || source.length > 60000)
      return json(env, { ok: false, error: "App code বানানো গেল না, আবার try করুন" }, 502);
    source = "package " + pkg + ";\n" + source.replace(/^\s*package\s+[\w.]+;/m, "").trimStart();
    // 2) Dispatch GitHub Actions build
    const repo = env.GITHUB_REPO || APK_REPO_DEFAULT;
    const b64 = btoa(unescape(encodeURIComponent(source)));
    const keyToken = randomId("k") + randomId("");
    const rec0 = {
      buildId,
      userId: auth.userId,
      appName,
      prompt: prompt.slice(0, 300),
      created: Date.now(),
      status: "queued",
      packageName: pkg,
      versionCode: identity.versionCode,
      versionName: identity.versionName,
      keyTokenHash: await sha256Hex(keyToken),
      projectId: projectId || undefined,
    };
    if (env.RATE_LIMIT_KV)
      await env.RATE_LIMIT_KV.put("apkbuild:" + buildId, JSON.stringify(rec0), {
        expirationTtl: 604800,
      });
    if (iconB64 && env.RATE_LIMIT_KV)
      await env.RATE_LIMIT_KV.put(
        "apkicon:" + buildId,
        JSON.stringify({ b64: iconB64, mime: iconMime }),
        { expirationTtl: 3600 },
      ).catch(() => {});
    const dispatch = (inputs) =>
      fetch(`https://api.github.com/repos/${repo}/actions/workflows/apk-build.yml/dispatches`, {
        method: "POST",
        headers: {
          authorization: "Bearer " + env.GITHUB_TOKEN,
          accept: "application/vnd.github+json",
          "content-type": "application/json",
          "user-agent": "chatm-server",
        },
        body: JSON.stringify({ ref: env.GITHUB_BRANCH || "main", inputs }),
      });
    let isolated = true;
    let disp = await dispatch({
      build_id: buildId,
      app_name: appName,
      source_b64: b64,
      package_name: pkg,
      version_code: String(identity.versionCode),
      version_name: identity.versionName,
      key_token: keyToken,
      server_url: new URL(request.url).origin,
    });
    if (disp.status === 422) {
      // Repo-তে পুরোনো workflow থাকলে (নতুন inputs চেনে না) bot যেন না ভাঙে:
      // পুরোনো package-এ source ফিরিয়ে fallback build। Workflow update
      // হলেই পরের build থেকে isolated package/version/signing চালু হবে।
      isolated = false;
      const legacy = source.replace(/^package\s+[\w.]+;/m, "package com.chatm.generated;");
      disp = await dispatch({
        build_id: buildId,
        app_name: appName,
        source_b64: btoa(unescape(encodeURIComponent(legacy))),
      });
    }
    if (disp.status !== 204) {
      const t = await disp.text().catch(() => "");
      return json(
        env,
        {
          ok: false,
          error: "Build শুরু করা গেল না (GitHub " + disp.status + ")",
          detail: t.slice(0, 200),
        },
        502,
      );
    }
    if (env.RATE_LIMIT_KV && apkUk) {
      await env.RATE_LIMIT_KV.put(apkUk, String(apkUsed + 1), { expirationTtl: 172800 });
      await env.RATE_LIMIT_KV.put(apkGk, String(apkGused + 1), { expirationTtl: 172800 });
    }
    const rec = { ...rec0, isolated, dispatched: true };
    if (projectId && env.RATE_LIMIT_KV) {
      const pk = "tgproject:" + auth.userId + ":" + projectId;
      const proj = await env.RATE_LIMIT_KV.get(pk, "json").catch(() => null);
      if (proj) {
        proj.code = source.slice(0, 60000);
        proj.packageName = pkg;
        proj.appName = appName;
        proj.versionCode = identity.versionCode;
        proj.versionName = identity.versionName;
        proj.lastBuildId = buildId;
        proj.updated = Date.now();
        if (iconB64) {
          proj.iconB64 = iconB64;
          proj.iconMime = iconMime;
        }
        proj.lastPrompt = prompt.slice(0, 500);
        proj.lastStatus = "building";
        proj.builds = [
          ...(proj.builds || []),
          {
            buildId,
            versionName: identity.versionName,
            versionCode: identity.versionCode,
            at: Date.now(),
            status: "building",
            prompt: prompt.slice(0, 300),
          },
        ].slice(-20);
        await env.RATE_LIMIT_KV.put(pk, JSON.stringify(proj)).catch(() => {});
      }
    }
    if (env.RATE_LIMIT_KV)
      await env.RATE_LIMIT_KV.put("apkbuild:" + buildId, JSON.stringify(rec), {
        expirationTtl: 604800,
      });
    const base = new URL(request.url).origin;
    return json(
      env,
      {
        ok: true,
        buildId,
        status: "queued",
        percent: 40,
        appName,
        packageName: pkg,
        versionCode: identity.versionCode,
        versionName: identity.versionName,
        isolated,
        stage: "GitHub queue-তে পাঠানো হয়েছে",
        codeModel,
        codeScore: bestScore,
        statusUrl: base + "/v1/apk/status?id=" + buildId,
        downloadUrl: base + "/v1/apk/download?id=" + buildId,
        note: "Status ৫ সেকেন্ড পরপর poll করুন; percent আসল GitHub Actions step অনুযায়ী বাড়বে, 100 হলে downloadUrl থেকে APK নিন",
      },
      202,
    );
  }
  if ((path === "/v1/apk/status" || path === "/v1/apk/download") && request.method === "GET") {
    const auth = await botAuth(request, env, url.searchParams.get("userId"));
    if (!auth) return json(env, { ok: false, error: "X-Api-Key ঠিক নেই" }, 401);
    const id = String(url.searchParams.get("id") || "")
      .replace(/[^A-Za-z0-9_-]/g, "")
      .slice(0, 64);
    if (!id) return json(env, { ok: false, error: "id লাগবে" }, 400);
    let rec = null;
    if (env.RATE_LIMIT_KV)
      rec = await env.RATE_LIMIT_KV.get("apkbuild:" + id, "json").catch(() => null);
    if (rec && !auth.master && rec.userId !== auth.userId)
      return json(env, { ok: false, error: "এই build আপনার নয়" }, 403);
    const repo = env.GITHUB_REPO || APK_REPO_DEFAULT;
    const assetUrl = `https://github.com/${repo}/releases/download/apk-builds/apk-${id}.apk`;
    const assetDone = async () => {
      try {
        const h = await fetch(assetUrl, {
          method: "HEAD",
          redirect: "follow",
          signal: AbortSignal.timeout(3000),
        });
        return h.ok;
      } catch {
        return false;
      }
    };
    if (path.endsWith("/download")) {
      if (!(await assetDone()))
        return json(
          env,
          { ok: false, status: "building", error: "APK এখনো তৈরি হয়নি, status দেখুন" },
          409,
        );
      return Response.redirect(assetUrl, 302);
    }
    // Real progress: actual GitHub Actions job steps, not elapsed time.
    const prog = await apkBuildProgress(env, repo, id, rec);
    // Asset HEAD শুধু publish শেষ হলে (বা run খুঁজে না পেলে) — প্রতি poll-এ নয়।
    if (prog.publishDone || !prog.runId) {
      if (await assetDone())
        return json(env, {
          ok: true,
          buildId: id,
          status: "done",
          percent: 100,
          stage: "APK তৈরি",
          appName: rec ? rec.appName : undefined,
          packageName: rec ? rec.packageName : undefined,
          versionCode: rec ? rec.versionCode : undefined,
          versionName: rec ? rec.versionName : undefined,
          isolated: rec ? rec.isolated : undefined,
          completedSteps: prog.completedSteps,
          totalSteps: prog.totalSteps,
          steps: prog.steps,
          runId: prog.runId,
          runUrl: prog.runUrl,
          downloadUrl: new URL(request.url).origin + "/v1/apk/download?id=" + id,
          apkUrl: assetUrl,
        });
    }
    return json(env, {
      ok: prog.status !== "failed",
      buildId: id,
      status: prog.status,
      percent: prog.percent,
      stage: prog.stage,
      currentStep: prog.currentStep,
      completedSteps: prog.completedSteps,
      totalSteps: prog.totalSteps,
      steps: prog.steps,
      runId: prog.runId,
      runUrl: prog.runUrl,
      errorExcerpt: auth.master ? prog.errorExcerpt : undefined,
      appName: rec ? rec.appName : undefined,
    });
  }
  if (path === "/v1/me" && request.method === "GET") {
    const auth = await botAuth(request, env, url.searchParams.get("userId"));
    if (!auth) return json(env, { ok: false, error: "X-Api-Key ঠিক নেই" }, 401);
    let used = 0;
    if (env.RATE_LIMIT_KV)
      used =
        Number(await env.RATE_LIMIT_KV.get(`apk:${dhakaDateKey(new Date())}:${auth.userId}`)) || 0;
    return json(env, {
      ok: true,
      userId: auth.userId,
      apkLimitPerDay: auth.limit,
      apkUsedToday: used,
      remaining: Math.max(0, auth.limit - used),
      limitReset: "Asia/Dhaka 00:00",
    });
  }
  return json(
    env,
    {
      ok: false,
      error: "এই API ঠিকানা নেই",
      endpoints: [
        "POST /v1/apk/build",
        "GET /v1/apk/status?id=",
        "GET /v1/apk/download?id=",
        "GET /v1/me",
        "POST /v1/keys (admin)",
      ],
    },
    404,
  );
}

// ---- Telegram bot @apkinchatbot (Rifat API) ----
// Webhook: POST /telegram/webhook (secret_token derived from APP_TOKEN,
// never the bot token). Setup/status: X-App-Token only. Bot token and
// GitHub token stay in Cloudflare secrets. Per-user limit + memory +
// chat history are isolated by Telegram user id in KV.
const TG_API = "https://api.telegram.org/bot";
const TG_CHAT_LIMIT = 500,
  TG_IMAGE_LIMIT = 30;

async function tgSecret(env) {
  return (await sha256Hex("tg-webhook:" + (env.APP_TOKEN || ""))).slice(0, 40);
}
async function tgCall(env, method, body) {
  if (!env.TELEGRAM_BOT_TOKEN) return null;
  try {
    const r = await fetch(TG_API + env.TELEGRAM_BOT_TOKEN + "/" + method, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body || {}),
      signal: AbortSignal.timeout(method === "sendDocument" ? 60000 : 15000),
    });
    return await r.json().catch(() => null);
  } catch {
    return null;
  }
}
async function tgUpload(env, method, fields, fileField, bytes, filename, mime) {
  if (!env.TELEGRAM_BOT_TOKEN) return null;
  try {
    const fd = new FormData();
    for (const [k, v] of Object.entries(fields)) fd.append(k, String(v));
    fd.append(fileField, new Blob([bytes], { type: mime }), filename);
    const r = await fetch(TG_API + env.TELEGRAM_BOT_TOKEN + "/" + method, {
      method: "POST",
      body: fd,
      signal: AbortSignal.timeout(60000),
    });
    return await r.json().catch(() => null);
  } catch {
    return null;
  }
}
async function tgSend(env, chatId, text, extra) {
  const chunks = [];
  let t = String(text || "");
  while (t.length > 4000) {
    chunks.push(t.slice(0, 4000));
    t = t.slice(4000);
  }
  chunks.push(t);
  let last = null;
  for (const c of chunks) {
    last = await tgCall(env, "sendMessage", { chat_id: chatId, text: c, ...(extra || {}) });
    extra = null;
  }
  return last;
}
function tgKeyboard() {
  // Persistent reply buttons: সবসময় নিচে দেখা যাবে।
  return {
    reply_markup: {
      keyboard: [
        [{ text: "➕ New app project" }, { text: "📁 Projects" }],
        [{ text: "🖼 Image" }, { text: "📄 PDF" }],
        [{ text: "💬 Chat" }],
      ],
      resize_keyboard: true,
      is_persistent: true,
    },
  };
}
const TG_BUTTONS = {
  "➕ new app project": "newproject",
  "➕ new project": "newproject",
  "📁 projects": "projects",
  "📱 apk": "apk",
  "🖼 image": "image",
  "📄 pdf": "pdf",
  "💬 chat": "chat",
  apk: "apk",
  image: "image",
  pdf: "pdf",
  chat: "chat",
};
const TG_MODE_ASK = {
  apk: "কী app বানাব? লিখুন — যেমন: একটা calculator app",
  image: "কী ছবি বানাব? লিখুন — যেমন: গ্রামের সূর্যাস্ত",
  pdf: "কী নিয়ে PDF বানাব? লিখুন — যেমন: মহাকাশ নিয়ে PDF",
};
async function tgQuota(env, kind, userId, limit) {
  if (isDeveloper(env, userId)) return { allowed: true, used: 0, limit: 999999, unlimited: true };
  if (!env.RATE_LIMIT_KV) return { allowed: true, used: 0, limit };
  const key = `${kind}:${dhakaDateKey(new Date())}:${userId}`;
  const used = Number(await env.RATE_LIMIT_KV.get(key)) || 0;
  if (used >= limit) return { allowed: false, used, limit };
  await env.RATE_LIMIT_KV.put(key, String(used + 1), { expirationTtl: 172800 });
  return { allowed: true, used: used + 1, limit };
}
async function tgRefund(env, kind, userId) {
  if (isDeveloper(env, userId) || !env.RATE_LIMIT_KV) return;
  const key = `${kind}:${dhakaDateKey(new Date())}:${userId}`;
  const used = Number(await env.RATE_LIMIT_KV.get(key)) || 0;
  if (used > 0) await env.RATE_LIMIT_KV.put(key, String(used - 1), { expirationTtl: 172800 });
}
async function tgDropProgress(env, chatId, progress) {
  if (progress && progress.result)
    await tgCall(env, "deleteMessage", { chat_id: chatId, message_id: progress.result.message_id });
}
async function tgUsed(env, kind, userId) {
  if (!env.RATE_LIMIT_KV) return 0;
  return Number(await env.RATE_LIMIT_KV.get(`${kind}:${dhakaDateKey(new Date())}:${userId}`)) || 0;
}

// Build fail হলে আগের ওই একই "আবার try করুন" button; tap করলেই
// "আবার try করো" SMS-এর মতোই একই app আবার বানানো শুরু হবে।
function tgRetryMarkup(projectId) {
  return {
    reply_markup: {
      inline_keyboard: [
        [
          {
            text: "🔁 আবার try করুন",
            callback_data: projectId ? "proj:retry:" + projectId : "retry:last",
          },
        ],
      ],
    },
  };
}
async function tgSaveLastFail(env, userId, prompt, appName, projectId) {
  if (!env.RATE_LIMIT_KV || !prompt) return;
  await env.RATE_LIMIT_KV.put(
    "tglastfail:" + userId,
    JSON.stringify({
      prompt: String(prompt).slice(0, 500),
      appName: appName || "",
      projectId: projectId || undefined,
      at: Date.now(),
    }),
    { expirationTtl: 86400 },
  ).catch(() => {});
}

const TG_CHANNEL = "@Rifatworkplace";

// Mode (new project-এর নাম অপেক্ষা ইত্যাদি) memory-তেও থাকে: KV limit
// শেষ থাকলে KV-তে save হয় না, তখন পরের লেখাটা নাম না হয়ে chat হয়ে যেত।
const tgModeCache = new Map();
let tgLastError = null;
async function tgSetMode(env, userId, mode) {
  tgModeCache.set(userId, { mode, at: Date.now() });
  if (env.RATE_LIMIT_KV)
    await env.RATE_LIMIT_KV.put("tgmode:" + userId, mode, { expirationTtl: 600 });
}
async function tgGetMode(env, userId) {
  if (env.MEMORY_DB && env.RATE_LIMIT_KV) return await env.RATE_LIMIT_KV.get("tgmode:" + userId);
  const hit = tgModeCache.get(userId);
  if (hit && Date.now() - hit.at < 600000) return hit.mode;
  if (env.RATE_LIMIT_KV) return await env.RATE_LIMIT_KV.get("tgmode:" + userId);
  return null;
}
async function tgClearMode(env, userId) {
  tgModeCache.delete(userId);
  if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.delete("tgmode:" + userId);
}

const tgMemberCache = new Map();
async function tgIsMember(env, telegramUserId, userId) {
  const hit = tgMemberCache.get(userId);
  if (hit && Date.now() - hit < 600000) return true;
  if (env.RATE_LIMIT_KV) {
    const cached = await env.RATE_LIMIT_KV.get("tgmember:" + userId).catch(() => null);
    if (cached === "1") {
      tgMemberCache.set(userId, Date.now());
      return true;
    }
  }
  // Bot-কে @Rifatworkplace channel-এ admin থাকতে হবে, নাহলে check হবে না।
  let r = await tgCall(env, "getChatMember", { chat_id: TG_CHANNEL, user_id: telegramUserId });
  if (!r) r = await tgCall(env, "getChatMember", { chat_id: TG_CHANNEL, user_id: telegramUserId });
  const m = r && r.result;
  const ok = Boolean(
    m &&
      (["creator", "administrator", "member"].includes(m.status) ||
        (m.status === "restricted" && m.is_member)),
  );
  if (ok) tgMemberCache.set(userId, Date.now());
  if (ok && env.RATE_LIMIT_KV)
    await env.RATE_LIMIT_KV.put("tgmember:" + userId, "1", { expirationTtl: 600 }).catch(() => {});
  return ok;
}
async function tgJoinPrompt(env, chatId) {
  await tgSend(
    env,
    chatId,
    "🔒 Bot ব্যবহার করতে আগে আমাদের channel-এ join করুন:\n" +
      "👉 @Rifatworkplace\n\nJoin করার পর নিচের button-এ tap করুন।",
    {
      reply_markup: {
        inline_keyboard: [
          [{ text: "📢 Channel-এ Join করুন", url: "https://t.me/Rifatworkplace" }],
          [{ text: "✅ Join করেছি", callback_data: "check_join" }],
        ],
      },
    },
  );
}

// Building flag যাচাই: pending record না থাকলে বা 12 মিনিটের বেশি পুরোনো
// হলে flag stuck ধরে মুছে দেওয়া হয়, নাহলে /start-সহ সব message চিরকাল
// চুপ করে আটকে থাকত (TTL 20 মিনিট)।
async function tgBuildingState(env, userId) {
  if (!env.RATE_LIMIT_KV) return null;
  const raw = await env.RATE_LIMIT_KV.get("tgbuilding:" + userId).catch(() => null);
  if (!raw) return null;
  let buildId = raw,
    created = 0;
  try {
    const j = JSON.parse(raw);
    if (j && j.buildId) {
      buildId = j.buildId;
      created = j.created || 0;
    }
  } catch {}
  const rec = await env.RATE_LIMIT_KV.get("tgpending:" + buildId, "json").catch(() => null);
  const started = (rec && rec.created) || created || 0;
  if (!rec || (started && Date.now() - started > 12 * 60000)) {
    await env.RATE_LIMIT_KV.delete("tgbuilding:" + userId).catch(() => {});
    if (rec) await env.RATE_LIMIT_KV.delete("tgpending:" + buildId).catch(() => {});
    return null;
  }
  return { buildId, rec };
}
async function tgSetBuilding(env, userId, buildId) {
  if (env.RATE_LIMIT_KV)
    await env.RATE_LIMIT_KV.put(
      "tgbuilding:" + userId,
      JSON.stringify({ buildId, created: Date.now() }),
      { expirationTtl: 1200 },
    );
}
async function handleTelegramDebug(request, env) {
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  if (!env.RATE_LIMIT_KV) return json(env, { ok: false, error: "KV নেই" }, 503);
  const out = { ok: true, now: Date.now() };
  for (const prefix of ["tgqueue:", "tgpending:", "tgbuilding:", "tgmode:"]) {
    const list = await env.RATE_LIMIT_KV.list({ prefix, limit: 50 }).catch(() => null);
    const items = [];
    for (const k of list ? list.keys : []) {
      const v = await env.RATE_LIMIT_KV.get(k.name).catch(() => null);
      let parsed = null;
      try {
        parsed = JSON.parse(v);
      } catch {}
      const item = { key: k.name };
      if (parsed && typeof parsed === "object") {
        item.created = parsed.created || null;
        item.ageSec = parsed.created ? Math.round((Date.now() - parsed.created) / 1000) : null;
        item.buildId = parsed.buildId || null;
        item.userId =
          parsed.userId ||
          (parsed.update && parsed.update.message && parsed.update.message.from
            ? "telegram-" + parsed.update.message.from.id
            : null);
        item.attempts = parsed.attempts || null;
        item.leaseInSec = parsed.leaseUntil
          ? Math.round((parsed.leaseUntil - Date.now()) / 1000)
          : null;
        item.lastPercent = parsed.lastPercent || null;
        item.text =
          parsed.update && parsed.update.message
            ? String(parsed.update.message.text || "").slice(0, 80)
            : null;
      } else item.value = String(v || "").slice(0, 80);
      items.push(item);
    }
    out[prefix.slice(0, -1)] = items;
  }
  const last = await env.RATE_LIMIT_KV.get("tglastupdate", "json").catch(() => null);
  out.lastUpdate = last;
  out.lastError = tgLastError;
  if (last && last.telegramUserId && env.TELEGRAM_BOT_TOKEN) {
    const cm = await tgCall(env, "getChatMember", {
      chat_id: TG_CHANNEL,
      user_id: last.telegramUserId,
    });
    out.lastUserChannelStatus =
      cm && cm.result ? cm.result.status : "error: " + ((cm && cm.description) || "unknown");
  }
  const hb = Number(await env.RATE_LIMIT_KV.get("tgheartbeat").catch(() => 0)) || 0;
  out.cronHeartbeatAgeSec = hb ? Math.round((Date.now() - hb) / 1000) : null;
  return json(env, out);
}
async function handleTelegramDebugClear(request, env) {
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  if (!env.RATE_LIMIT_KV) return json(env, { ok: false, error: "KV নেই" }, 503);
  let body = {};
  try {
    body = await request.json();
  } catch {}
  const keys = Array.isArray(body.keys) ? body.keys : [];
  // Admin refund: test build-এ user-এর APK limit কেটে গেলে ফেরত দেওয়া যায়।
  if (typeof body.resetApkUser === "string" && body.resetApkUser) {
    await env.RATE_LIMIT_KV.delete(`apk:${dhakaDateKey(new Date())}:${body.resetApkUser}`).catch(
      () => {},
    );
  }
  const allowed = /^(tgbuilding:|tgqueue:|tgpending:|tgmode:|tgclaim:)/;
  let cleared = 0;
  for (const k of keys.slice(0, 100)) {
    if (typeof k === "string" && allowed.test(k)) {
      await env.RATE_LIMIT_KV.delete(k).catch(() => {});
      cleared++;
    }
  }
  return json(env, { ok: true, cleared });
}
async function handleTelegramSetup(request, env, url) {
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  if (!env.TELEGRAM_BOT_TOKEN)
    return json(env, { ok: false, error: "TELEGRAM_BOT_TOKEN secret নেই" }, 503);
  const origin = url.origin;
  const hook = await tgCall(env, "setWebhook", {
    url: origin + "/telegram/webhook",
    secret_token: await tgSecret(env),
    allowed_updates: ["message", "callback_query"],
    drop_pending_updates: false,
  });
  // Bot command শুধু দুটি: /start আর /admin help। বাকি সব কাজ
  // নিচের button (New app project/Projects/Image/PDF/Chat) দিয়ে হবে।
  await tgCall(env, "setMyCommands", {
    commands: [
      { command: "start", description: "শুরু করুন" },
      { command: "admin", description: "Admin help" },
    ],
  });
  await tgCall(env, "setMyDescription", {
    description:
      "Chat করে Android APK, ছবি আর PDF বানান। সাধারণ প্রশ্নের উত্তরও পাবেন।\n" +
      "উদাহরণ: একটা calculator app বানাও",
  });
  await tgCall(env, "setMyShortDescription", {
    short_description: "Chat করে APK, ছবি, PDF বানান",
  });
  const me = await tgCall(env, "getMe", {});
  const info = await tgCall(env, "getWebhookInfo", {});
  const cmds = await tgCall(env, "getMyCommands", {});
  return json(env, {
    ok: Boolean(hook && hook.ok),
    commands: cmds && cmds.result ? cmds.result : null,
    bot: me && me.result ? "@" + me.result.username : null,
    webhookUrl: info && info.result ? info.result.url : null,
    pendingUpdates: info && info.result ? info.result.pending_update_count : null,
    lastError: info && info.result ? info.result.last_error_message || null : null,
  });
}
async function handleTelegramStatus(request, env) {
  const authError = checkAppToken(request, env);
  if (authError) return authError;
  if (!env.TELEGRAM_BOT_TOKEN) return json(env, { ok: false, telegramConfigured: false }, 503);
  const me = await tgCall(env, "getMe", {});
  const info = await tgCall(env, "getWebhookInfo", {});
  let channelBotStatus = null;
  if (me && me.result) {
    const cm = await tgCall(env, "getChatMember", { chat_id: TG_CHANNEL, user_id: me.result.id });
    channelBotStatus =
      cm && cm.result ? cm.result.status : "error: " + ((cm && cm.description) || "unknown");
  }
  const cmds = await tgCall(env, "getMyCommands", {});
  return json(env, {
    ok: Boolean(me && me.ok),
    telegramConfigured: true,
    commands: cmds && cmds.result ? cmds.result : null,
    channel: TG_CHANNEL,
    channelBotStatus,
    bot: me && me.result ? "@" + me.result.username : null,
    webhookUrl: info && info.result ? info.result.url : null,
    pendingUpdates: info && info.result ? info.result.pending_update_count : null,
    lastError: info && info.result ? info.result.last_error_message || null : null,
    apkBuildConfigured: Boolean(env.GITHUB_TOKEN),
  });
}

async function geminiText(env, contents, system) {
  const body = {
    contents,
    generationConfig: { maxOutputTokens: 4096, thinkingConfig: { thinkingLevel: "minimal" } },
  };
  if (system) body.systemInstruction = { parts: [{ text: system }] };
  const deadline = Date.now() + 35000;
  for (const model of ["gemini-3.5-flash-lite", "gemini-helium"]) {
    for (const key of rotatedKeys(env)) {
      if (Date.now() > deadline) break;
      try {
        const up = await callGemini(key, model, body, false, 10000);
        if (!up.ok) continue;
        const data = await up.json().catch(() => null);
        const text = (data?.candidates?.[0]?.content?.parts || [])
          .map((p) => p.text || "")
          .join("")
          .trim();
        if (text) return text;
      } catch {}
    }
  }
  const cf = await callWorkersAiChat(
    env,
    buildGeminiRequest({ contents, systemInstruction: body.systemInstruction }),
    false,
    null,
  ).catch(() => null);
  if (cf) {
    const data = await cf.json().catch(() => null);
    return (data?.candidates?.[0]?.content?.parts || [])
      .map((p) => p.text || "")
      .join("")
      .trim();
  }
  return "";
}

function tgIsSmallTalk(text) {
  return /^(hi+|hello|hey|hlw|assalamu ?alaikum|আসসালামু ?আলাইকুম|সালাম|হাই|হ্যালো|thanks?|thank you|ধন্যবাদ|ok|okay|আচ্ছা|ঠিক আছে|kemon (acho|achen)|কেমন আছ(ো|েন)?|ki (holo|obostha|khobor)|কি (হলো|খবর))[\s.!?।]*$/i.test(
    String(text || "").trim(),
  );
}
function tgIsAboutMaker(text) {
  return /((তোমাকে|আপনাকে) কে (তৈরি|বান)|কে (তোমাকে|আপনাকে) (তৈরি|বান)|(তোমার|আপনার) (ডেভেলপার|developer)|who (made|created|built|developed) (you|this bot)|your developer|(tomake|apnake) ke (ban|toiri|tairi)|ke (tomake|apnake) (ban|toiri|tairi)|(tomar|apnar) developer)/i.test(
    String(text || ""),
  );
}
function tgIntent(text) {
  const t = String(text || "").trim();
  const low = t.toLowerCase();
  const make =
    /(বানাও|বানিয়ে|বানিয়ে|তৈরি করো|তৈরি করে|make|build|create|generate|banao|baniye|banaw|dao|দাও)/.test(
      low,
    );
  if (!make) return "chat";
  // "কীভাবে app বানাব বলে দাও" প্রশ্ন, build-এর নির্দেশ নয়
  const asksHow = /(কিভাবে|কীভাবে|kivabe|kibhabe|how to|how do|how can)/.test(low);
  const order =
    /(বানাও|বানিয়ে দাও|তৈরি করো|তৈরি করে দাও|banao|banaw|baniye dao|^(make|build|create|generate)\b)/.test(
      low,
    );
  if (asksHow && !order) return "chat";
  if (
    /(apk|android app|অ্যাপ|এপ বান|app বান|app banao|app banaw|application)/.test(low) &&
    !/(ছবি|image|pdf)/.test(low)
  )
    return "apk";
  if (/(pdf|পিডিএফ)/.test(low) && !/(ছবি না|image na)/.test(low)) return "pdf";
  if (/(ছবি|image|picture|photo|ইমেজ|chobi|chhobi)/.test(low)) return "image";
  if (/\bapp\b/.test(low)) return "apk";
  return "chat";
}
function tgStripCommand(text) {
  return String(text || "").trim();
}
function tgAppName(prompt) {
  const m = prompt.match(/(?:app name|নাম|name)\s*(?:হবে|হোক|is|:|-)\s*([\p{L}\p{N} ]{2,40})/iu);
  if (m) return m[1].trim();
  const known = prompt.match(
    /\b(calculator|todo|note|notes|clock|timer|stopwatch|weather|quiz|game|music|photo|expense|budget|calendar|alarm|flashlight|converter|dictionary)\b/i,
  );
  if (known) return known[1][0].toUpperCase() + known[1].slice(1).toLowerCase() + " App";
  const bn = [
    [/ক্যালকুলেটর|হিসাব/, "Calculator App"],
    [/নোট/, "Note App"],
    [/ঘড়ি|সময়/, "Clock App"],
    [/আবহাওয়া/, "Weather App"],
    [/খেলা|গেম/, "Game App"],
    [/অ্যালার্ম/, "Alarm App"],
    [/খরচ|বাজেট|হিসাবের খাতা/, "Expense App"],
    [/কুইজ/, "Quiz App"],
    [/ক্যালেন্ডার/, "Calendar App"],
  ];
  for (const [re, name] of bn) if (re.test(prompt)) return name;
  return "My App";
}

// "App er name R calculate dao" / "নামটা R calculate রাখো" /
function tgParseRename(text) {
  const t = String(text || "").trim();
  if (/(name|নাম)\s*(ki|কি|what)/i.test(t)) return "";
  const clean = (x) =>
    String(x || "")
      .replace(/^["'“”]+|["'“”।.!]+$/g, "")
      .replace(/\s+(dao|din|rakho|koro|korun|দাও|দিন|রাখো|করো|করুন|please)$/i, "")
      .replace(/[^\p{L}\p{N} ]/gu, "")
      .trim()
      .slice(0, 40);
  let m = t.match(
    /(?:rename|change)\s+(?:the\s+)?(?:app\s+)?(?:name\s+)?to\s+["“']?(.+?)["”']?\s*$/i,
  );
  if (m) return clean(m[1]);
  m = t.match(
    /(?:app\s*(?:er|এর)?\s*)?(?:name|নাম)\s*(?:ta|টা)?\s*(?:hobe|হবে|:|-|=)?\s*["“']?([\p{L}\p{N}][\p{L}\p{N} ]{0,38}?)["”']?\s*(?:dao|din|rakho|koro|korun|দাও|দিন|রাখো|করো|করুন)?\s*[।.!]?$/iu,
  );
  if (m) {
    const n = clean(m[1]);
    if (n && !/^(ki|কি|what|dao|দাও)$/i.test(n)) return n;
  }
  m = t.match(
    /^["“']?([\p{L}\p{N}][\p{L}\p{N} ]{1,38}?)["”']?\s+(?:name|নাম)\s*(?:dao|rakho|koro|দাও|রাখো|করো)\s*[।.!]?$/iu,
  );
  if (m) return clean(m[1]);
  return "";
}
function tgIsRenameOnly(text) {
  const t = String(text || "").toLowerCase();
  if (!tgParseRename(text)) return false;
  // নাম ছাড়া অন্য কাজ চাইলে rename-only নয়
  return !/(add|যোগ|color|colour|রং|button|বাটন|feature|ফিচার|dark|theme|থিম|icon|আইকন|history|search|সার্চ|fix|bug|delete|ডিলিট|remove|সরাও|font|ফন্ট|screen|স্ক্রিন|design|ডিজাইন)/.test(
    t,
  );
}
async function tgInternalApi(env, origin, path, method, userId, body) {
  const req = new Request(origin + path, {
    method,
    headers: {
      "x-app-token": env.APP_TOKEN || "",
      "x-user-id": userId,
      "content-type": "application/json",
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const resp = await handleBotApi(req, env, { waitUntil() {} }, new URL(origin + path));
  return { status: resp.status, data: await resp.json().catch(() => ({})) };
}

const tgSleep = (ms) => new Promise((r) => setTimeout(r, ms));
function tgProgressText(appName, percent, stage) {
  const p = Math.max(0, Math.min(100, Math.round(percent || 0)));
  const mark = (done, now) => (done ? "✅" : now ? "⏳" : "⬜");
  return (
    `📱 ${appName}\n` +
    `${mark(p >= 40, p < 40)} Code তৈরি\n` +
    `${mark(p >= 90, p >= 40 && p < 90)} Build চলছে\n` +
    `${mark(p >= 100, p >= 90 && p < 100)} APK পাঠানো\n` +
    `কিছুক্ষণ অপেক্ষা করুন। কোনো SMS করবেন না, অ্যাপটি পেয়ে যাবেন।`
  );
}
// Percentage edit এক জায়গা থেকে, tutorial-এর নিয়মে: একই message edit,
// percent বদলালেই শুধু edit, এক chat-এ সেকেন্ডে একটার বেশি নয়, আর
// Telegram 429 দিলে retry_after পর্যন্ত অপেক্ষা। Edit সফল হলেই true —
// ব্যর্থ হলে caller percent "দেখানো হয়েছে" ধরবে না, পরের poll-এ আবার
// চেষ্টা হবে। আগে ব্যর্থ edit-ও সফল ধরে percent এগিয়ে রাখা হতো, তাই
// message-এ percent আটকে থাকত।
const tgProgressState = new Map();
async function tgEditProgress(env, chatId, messageId, appName, percent, force) {
  percent = Math.max(0, Math.min(100, Math.round(percent || 0)));
  if (!chatId || !messageId || !env.TELEGRAM_BOT_TOKEN) return false;
  const key = chatId + ":" + messageId;
  const st = tgProgressState.get(key) || { percent: -1, at: 0, until: 0, busy: false };
  tgProgressState.set(key, st);
  if (st.percent >= percent) return true; // এই percent ইতিমধ্যে দেখানো হয়েছে
  const now = Date.now();
  if (st.busy || now < st.until) return false;
  if (!force && percent < 100 && now - st.at < 1000) return false;
  st.busy = true;
  try {
    const res = await tgCall(env, "editMessageText", {
      chat_id: chatId,
      message_id: messageId,
      text: percent >= 100 ? `📱 ${appName} বানানো শেষ… 100%` : tgProgressText(appName, percent),
    });
    if (res && res.ok) {
      st.percent = percent;
      st.at = Date.now();
      return true;
    }
    const desc = String((res && res.description) || "");
    if (/message is not modified/i.test(desc)) {
      st.percent = percent;
      st.at = Date.now();
      return true;
    }
    if (res && res.error_code === 429) {
      const wait = Number(res.parameters && res.parameters.retry_after) || 5;
      st.until = Date.now() + Math.min(120, Math.max(1, wait)) * 1000;
    }
    return false;
  } catch {
    return false;
  } finally {
    st.busy = false;
  }
}
// Telegram chat action ~৫ সেকেন্ড থাকে, তাই build চলাকালীন বারবার
// পাঠাতে হয়: codegen-এ "typing", APK upload-এর আগে "upload_document"।
// প্রতি সেকেন্ডে পাঠালে flood limit-এ percent edit-ও আটকে যায়, তাই
// এক chat-এ ৪ সেকেন্ডে একবারের বেশি নয়।
const tgTypingState = new Map();
async function tgTyping(env, chatId, action) {
  if (!chatId || !env.TELEGRAM_BOT_TOKEN) return;
  const now = Date.now();
  if (now - (tgTypingState.get(chatId) || 0) < 4000) return;
  tgTypingState.set(chatId, now);
  await tgCall(env, "sendChatAction", { chat_id: chatId, action: action || "typing" }).catch(
    () => {},
  );
}

// ---- Temporary project system (isolated per user + project) ----
// KV: tgprojects:<userId> list, tgproject:<userId>:<id> record (history,
// code, builds, version), tgactiveproject:<userId>. No active project =
// old bot behaviour unchanged.
async function tgProjectList(env, userId) {
  if (!env.RATE_LIMIT_KV) return [];
  return (await env.RATE_LIMIT_KV.get("tgprojects:" + userId, "json").catch(() => [])) || [];
}
async function tgProjectGet(env, userId, id) {
  if (!env.RATE_LIMIT_KV || !id) return null;
  return await env.RATE_LIMIT_KV.get("tgproject:" + userId + ":" + id, "json").catch(() => null);
}
async function tgProjectSave(env, userId, proj) {
  if (!env.RATE_LIMIT_KV) return;
  proj.updated = Date.now();
  await env.RATE_LIMIT_KV.put("tgproject:" + userId + ":" + proj.id, JSON.stringify(proj));
  const list = await tgProjectList(env, userId);
  const i = list.findIndex((x) => x.id === proj.id);
  const meta = {
    id: proj.id,
    name: proj.name,
    created: proj.created,
    updated: proj.updated,
    builds: (proj.builds || []).length,
    versionName: proj.versionName || null,
    packageName: proj.packageName || null,
  };
  if (i >= 0) list[i] = meta;
  else list.push(meta);
  await env.RATE_LIMIT_KV.put("tgprojects:" + userId, JSON.stringify(list.slice(-30)));
}
async function tgActiveProject(env, userId) {
  if (!env.RATE_LIMIT_KV) return null;
  const id = await env.RATE_LIMIT_KV.get("tgactiveproject:" + userId).catch(() => null);
  return id ? await tgProjectGet(env, userId, id) : null;
}
// Project-এর শেষ build prompt/status project record-এই থাকে (আলাদা),
// যাতে "আবার try করো" বললেই একই app আবার বানানো যায়।
async function tgProjectNoteBuild(env, userId, projId, prompt, status) {
  if (!projId) return;
  const pr = await tgProjectGet(env, userId, projId).catch(() => null);
  if (!pr) return;
  if (prompt) pr.lastPrompt = String(prompt).slice(0, 500);
  if (status) pr.lastStatus = status;
  pr.lastBuildAt = Date.now();
  await tgProjectSave(env, userId, pr).catch(() => {});
}
function tgIsRetry(text) {
  const t = String(text || "")
    .trim()
    .toLowerCase();
  return (
    /^(retry|re-?try|try again)\b/.test(t) ||
    /(আবার (try|ট্রাই|চেষ্টা|বানাও|তৈরি|করো|করুন)|abar (try|banao|banaw|koro|korun|chesta)|try (again|koro|korun|করো)|retry (koro|korun|করো|please)?$)/.test(
      t,
    )
  );
}
function tgProjectRetryPrompt(pr) {
  if (!pr) return "";
  if (pr.lastPrompt) return pr.lastPrompt;
  const b = (pr.builds || [])
    .slice()
    .reverse()
    .find((x) => x.prompt);
  if (b) return b.prompt;
  return pr.name + " app বানাও";
}

// Project-এর নিজের context: history + memory + build record শুধু এই
// project-এর, অন্য project-এর সঙ্গে মেশে না।
async function tgProjectContextText(env, userId, proj, text) {
  if (!proj) return "";
  let history = [];
  if (env.RATE_LIMIT_KV)
    history =
      (await env.RATE_LIMIT_KV.get("tgchat-history:" + userId + ":proj:" + proj.id, "json").catch(
        () => [],
      )) || [];
  const memory = await loadMemory(env, userId + ":proj:" + proj.id, text || "").catch(() => []);
  const builds = (proj.builds || [])
    .slice(-5)
    .map(
      (b) =>
        "v" +
        (b.versionName || "?") +
        " " +
        (b.status || "") +
        ": " +
        String(b.prompt || "").slice(0, 160),
    );
  return [
    "Project: " + proj.name,
    proj.versionName ? "Current version: v" + proj.versionName : "",
    proj.lastPrompt ? "Last instruction: " + proj.lastPrompt : "",
    proj.lastStatus ? "Last build status: " + proj.lastStatus : "",
    builds.length ? "Recent builds:\n" + builds.join("\n") : "",
    history.length
      ? "Recent project chat:\n" +
        history
          .slice(-8)
          .map((h) => (h.role === "model" ? "AI: " : "User: ") + String(h.text || "").slice(0, 240))
          .join("\n")
      : "",
    memory.length ? "Project memory:\n" + memory.map((m) => "- " + m).join("\n") : "",
  ]
    .filter(Boolean)
    .join("\n")
    .slice(0, 3000);
}
// Deterministic প্রথম ধাপ: স্পষ্ট build নির্দেশ / স্পষ্ট chat আলাদা করা।
// অনিশ্চিত হলে AI classifier project context দেখে সিদ্ধান্ত নেবে, যাতে
// "button ta lal koro", "history thakle valo hoto" ধরনের যেকোনো
// নির্দেশেই ওই project-এর app-এ কাজ হয়, প্রশ্নে শুধু উত্তর আসে।
function tgProjectInstructionKind(text) {
  const t = String(text || "")
    .trim()
    .toLowerCase();
  if (t.length < 3) return "chat";
  if (
    /^(hi|hello|hey|assalamu|সালাম|হাই|হ্যালো|ধন্যবাদ|thanks|thank you|ok|okay|আচ্ছা|ঠিক আছে)[.!। ]*$/.test(
      t,
    )
  )
    return "chat";
  // স্পষ্ট নিষেধ: এখন বানিও না / change করো না -> শুধু chat
  if (
    /(বানিও না|বানাবেন না|বানাবে না|change (koro|korun) na|করো না|korona|don't|do not|এখন না|ekhon na|শুধু (বলো|জানাও|বুঝিয়ে)|sudhu (bolo|janao))/.test(
      t,
    )
  )
    return "chat";
  const verb =
    /(করো|করুন|দাও|দিন|বানাও|বানিয়ে|যোগ|বদলাও|সরাও|ঠিক কর|আপডেট|koro|korun|dao|din|banao|banaw|add|change|fix|remove|update|improve|rename|replace|lagao|লাগাও|chai|চাই|bodlao|বদলাও|paltao|পাল্টাও)/.test(
      t,
    );
  const obj =
    /(button|বাটন|color|colour|রং|কালার|screen|স্ক্রিন|design|ডিজাইন|\bui\b|font|ফন্ট|icon|আইকন|history|হিস্টরি|dark|light|theme|থিম|feature|ফিচার|search|সার্চ|setting|সেটিং|name|নাম|size|সাইজ|বড়|ছোট|boro|chhoto|choto|lal|লাল|nil|নীল|sobuj|সবুজ|kalo|কালো|sada|সাদা|bug|crash|error|সমস্যা|somosya|slow|স্লো|fast|ফাস্ট|menu|মেনু|tab|ট্যাব|page|পেজ|list|লিস্ট|save|সেভ|delete|ডিলিট|edit|এডিট|language|ভাষা|bangla|বাংলা|english|sound|সাউন্ড|notification|নোটিফিকেশন|login|লগইন|profile|প্রোফাইল|app|অ্যাপ|eta|এটা|এতে|এটাতে|এইটা)/.test(
      t,
    );
  const fix =
    /(fix|bug|crash|error|ঠিক করো|ঠিক করুন|thik koro|কাজ করছে না|kaj korche na|কাজ করে না|চলছে না|ভুল হচ্ছে|সমস্যা হচ্ছে)/.test(
      t,
    );
  if (fix) return "build";
  if (verb && obj) return "build";
  // রং/আকারের কাঙ্ক্ষিত অবস্থা: "button ta lal", "font boro"
  if (
    obj &&
    /(lal|লাল|nil|নীল|sobuj|সবুজ|kalo|কালো|sada|সাদা|boro|বড়|chhoto|choto|ছোট|dark|light|sundor|সুন্দর|professional|প্রফেশনাল)/.test(
      t,
    )
  )
    return "build";
  if (/(update|আপডেট|improve|feature|ফিচার).*(koro|করো|dao|দাও|chai|চাই)/.test(t)) return "build";
  if (/(sundor|সুন্দর|valo|ভালো|professional|প্রফেশনাল|fast|ফাস্ট).*(koro|করো|korun|করুন)/.test(t))
    return "build";
  // স্পষ্ট প্রশ্ন, কাজের নির্দেশ নেই -> chat (পরোক্ষ ইচ্ছা হলে AI দেখবে)
  if (
    !/(thakle|থাকলে|hole|হলে|lagche|লাগছে|hoto|হতো|chai|চাই)/.test(t) &&
    (/^(কেন|কী|কি|কেমন|কীভাবে|কিভাবে|কখন|কোথায়|কার|how|why|what|when|where|which|kemon|keno|kivabe|ki )/.test(
      t,
    ) ||
      /(\bki\b|কি|kemon|কেমন|keno|কেন|kivabe|কীভাবে)/.test(t)) &&
    !verb
  )
    return "chat";
  return "ask";
}
async function tgClassifyProjectInstruction(env, userId, proj, text) {
  const kind = tgProjectInstructionKind(text);
  if (kind === "build") return { build: true, prompt: text };
  if (kind === "chat") return { build: false };
  // অনিশ্চিত: AI project-এর code-এর আগের অবস্থা, history, memory,
  // build দেখে বুঝবে এটা ওই app-এর জন্য নির্দেশ নাকি সাধারণ কথা।
  const context = await tgProjectContextText(env, userId, proj, text).catch(() => "");
  const ask =
    "You decide for a Telegram app-builder bot. The user is inside ONE app project. " +
    "Decide if their message is an instruction to create/change/fix/improve THAT project's app " +
    "(feature, UI, color, button, bug, behaviour, content, language - even indirect like " +
    "'button ta chhoto lagche', 'history thakle valo hoto', 'lal hole sundor hoto'), " +
    "or just chat/a question/general topic/image/PDF request. Questions asking how/why/what " +
    "without asking to change = chat. Asking 'can you add X?' = build.\n" +
    "PROJECT CONTEXT:\n" +
    context +
    "\nUSER MESSAGE: " +
    text +
    "\n" +
    'Reply ONLY JSON: {"build":true,"prompt":"clear complete instruction for this same app, preserving every detail"} ' +
    'or {"build":false}';
  for (const key of rotatedKeys(env).slice(0, 3)) {
    try {
      const up = await callGemini(
        key,
        "gemini-3.5-flash-lite",
        {
          contents: [{ role: "user", parts: [{ text: ask }] }],
          generationConfig: { maxOutputTokens: 300, thinkingConfig: { thinkingLevel: "minimal" } },
        },
        false,
        7000,
      );
      if (!up.ok) continue;
      const data = await up.json().catch(() => null);
      const out = (data?.candidates?.[0]?.content?.parts || []).map((x) => x.text || "").join("");
      const m = out.match(/\{[\s\S]*\}/);
      if (!m) continue;
      const parsed = JSON.parse(m[0]);
      if (parsed.build)
        return {
          build: true,
          prompt:
            String(parsed.prompt || text).slice(0, 1200) + "\nUser original instruction: " + text,
        };
      return { build: false };
    } catch {}
  }
  return { build: false };
}
async function tgProjectRecordInstruction(env, userId, proj, text) {
  if (!proj || !env.RATE_LIMIT_KV) return;
  const key = "tgchat-history:" + userId + ":proj:" + proj.id;
  const history = (await env.RATE_LIMIT_KV.get(key, "json").catch(() => [])) || [];
  history.push(
    { role: "user", text: String(text).slice(0, 1000) },
    { role: "model", text: "এই project-এর app-এ কাজ শুরু করছি।" },
  );
  await env.RATE_LIMIT_KV.put(key, JSON.stringify(history.slice(-16)), {
    expirationTtl: 2592000,
  }).catch(() => {});
  saveMemory(env, userId + ":proj:" + proj.id, text).catch(() => {});
}
async function tgCreateProject(env, chatId, userId, name) {
  const clean = String(name || "")
    .replace(/[^\p{L}\p{N} ]/gu, "")
    .trim()
    .slice(0, 40);
  if (clean.length < 2) {
    await tgSend(env, chatId, "Project-এর ঠিক নাম লিখুন।");
    return;
  }
  const list = await tgProjectList(env, userId);
  if (list.length >= 20) {
    await tgSend(env, chatId, "সর্বোচ্চ 20টা project রাখা যাবে। পুরোনো একটা delete করুন।");
    return;
  }
  const id = "p" + (await sha256Hex(userId + "|" + clean + "|" + Date.now())).slice(0, 12);
  const proj = { id, name: clean, created: Date.now(), updated: Date.now(), builds: [], code: "" };
  await tgProjectSave(env, userId, proj);
  if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, id);
  await tgSend(
    env,
    chatId,
    "✅ Project তৈরি: " + clean + "\nএখন লিখুন কী app বানাব — যেমন: একটা calculator app বানাও",
    tgKeyboard(),
  );
}
async function tgProjectDashboard(env, chatId, userId) {
  const list = await tgProjectList(env, userId);
  const active = await tgActiveProject(env, userId);
  if (!list.length) {
    await tgSend(
      env,
      chatId,
      "📁 এখনো কোনো project নেই।\n➕ New app project চাপুন, নাম দিন, তারপর chat করেই app বানান ও update করুন।",
      tgKeyboard(),
    );
    return;
  }
  const rows = list
    .slice()
    .reverse()
    .map((pr) => [
      {
        text:
          (active && active.id === pr.id ? "✅ " : "📁 ") +
          pr.name +
          (pr.versionName ? "  v" + pr.versionName : "") +
          "  (" +
          (pr.builds || 0) +
          " build)",
        callback_data: "proj:open:" + pr.id,
      },
    ]);
  rows.push([{ text: "➕ New app project", callback_data: "proj:new" }]);
  if (active)
    rows.push([
      { text: "✖ Project বন্ধ করুন (" + active.name + ")", callback_data: "proj:close" },
    ]);
  await tgSend(env, chatId, "📁 Project Dashboard\nProject বেছে নিন।", {
    reply_markup: { inline_keyboard: rows },
  });
}
async function tgProjectOpen(env, chatId, userId, id) {
  const proj = await tgProjectGet(env, userId, id);
  if (!proj) {
    await tgSend(env, chatId, "Project পাওয়া গেল না।");
    return;
  }
  if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, id);
  const last = (proj.builds || []).slice(-1)[0];
  const text =
    "📁 " +
    proj.name +
    "\n" +
    "Version: " +
    (proj.versionName ? "v" + proj.versionName : "এখনো build হয়নি") +
    "\n" +
    "Build: " +
    (proj.builds || []).length +
    "টা" +
    (last ? "\nশেষ build: " + last.status + " (v" + last.versionName + ")" : "") +
    "\n\nএখন যা লিখবেন এই project-এর ভেতরেই হবে — chat, app বানানো, update।";
  await tgSend(env, chatId, text, {
    reply_markup: {
      inline_keyboard: [
        [{ text: "🔨 App বানান / Update করুন", callback_data: "proj:build:" + id }],
        ...(proj.lastPrompt || (proj.builds || []).length
          ? [[{ text: "🔁 আবার try করুন (একই app)", callback_data: "proj:retry:" + id }]]
          : []),
        [{ text: "💬 এই project-এ Chat", callback_data: "proj:chat:" + id }],
        [{ text: "🗑 Project Delete", callback_data: "proj:del:" + id }],
        [{ text: "⬅ Dashboard", callback_data: "proj:list" }],
      ],
    },
  });
}
function tgIconFile(msg) {
  if (msg.photo && msg.photo.length) {
    const sorted = [...msg.photo].sort((a, b) => (a.width || 0) - (b.width || 0));
    const pick = sorted.filter((x) => (x.width || 0) <= 640).pop() || sorted[0];
    return { fileId: pick.file_id, mime: "image/jpeg" };
  }
  if (
    msg.document &&
    /^image\/(png|jpe?g|webp)$/i.test(msg.document.mime_type || "") &&
    (msg.document.file_size || 0) < 5 * 1024 * 1024
  )
    return { fileId: msg.document.file_id, mime: msg.document.mime_type };
  return null;
}
function tgIsIconText(text) {
  return /(icon|আইকন|logo|লোগো)/i.test(String(text || ""));
}
function tgIconOnlyText(text) {
  const t = String(text || "").toLowerCase();
  if (!tgIsIconText(t)) return false;
  // icon ছাড়া অন্য কাজ (নাম/color/feature/app বানাও) থাকলে icon-only নয়
  return !/(name|নাম|color|colour|রং|button|বাটন|feature|ফিচার|dark|theme|থিম|history|search|fix|bug|delete|font|screen|design|app বানাও|app banao|calculator|todo|note app)/.test(
    t,
  );
}
async function tgDownloadIcon(env, file) {
  const gf = await tgCall(env, "getFile", { file_id: file.fileId });
  const path = gf && gf.result && gf.result.file_path;
  if (!path) return null;
  try {
    const r = await fetch(
      "https://api.telegram.org/file/bot" + env.TELEGRAM_BOT_TOKEN + "/" + path,
      { signal: AbortSignal.timeout(15000) },
    );
    if (!r.ok) return null;
    const buf = new Uint8Array(await r.arrayBuffer());
    if (buf.length < 100 || buf.length > 2 * 1024 * 1024) return null;
    let bin = "";
    for (let i = 0; i < buf.length; i += 32768)
      bin += String.fromCharCode(...buf.subarray(i, i + 32768));
    return { b64: btoa(bin), mime: file.mime };
  } catch {
    return null;
  }
}
async function tgStartApk(env, origin, chatId, userId, prompt, ctx, job) {
  await tgTyping(env, chatId, "typing");
  const proj =
    job && job.projectId
      ? await tgProjectGet(env, userId, job.projectId)
      : await tgActiveProject(env, userId);
  const renameTo = tgParseRename(prompt);
  const oldAppName = proj ? proj.appName || proj.name : "";
  // App-এর নাম prompt থেকেই হবে, project-এর নাম নয়। Project-এর নাম
  // শুধু তখনই, যখন prompt-এ কোনো নাম/ধরন বোঝা যায় না।
  const fromPrompt = tgAppName(prompt);
  const appName =
    renameTo ||
    (fromPrompt !== "My App"
      ? fromPrompt
      : proj
        ? proj.appName || proj.name
        : (job && job.appName) || fromPrompt);
  if (proj && renameTo && proj.appName !== renameTo) {
    proj.appName = renameTo;
    await tgProjectSave(env, userId, proj).catch(() => {});
  }
  if (proj) await tgProjectNoteBuild(env, userId, proj.id, prompt, "building");
  let sent = null;
  if (job && job.messageId) {
    // Resume হলে percent পেছনে নামবে না: আগের percent থেকেই আবার উঠবে।
    await tgEditProgress(env, chatId, job.messageId, appName, Math.max(2, job.lastPercent || 2));
    sent = { result: { message_id: job.messageId } };
  } else {
    sent = await tgSend(env, chatId, tgProgressText(appName, 2, "App code বানাচ্ছি"), tgKeyboard());
    if (job && job.key && sent && sent.result && env.RATE_LIMIT_KV) {
      job.messageId = sent.result.message_id;
      job.appName = appName;
      await env.RATE_LIMIT_KV.put(job.key, JSON.stringify(job), { expirationTtl: 3600 }).catch(
        () => {},
      );
    }
  }
  // Code-gen শুরুর আগেই building flag + pending record: এই সময়ে user
  // message পাঠালে duplicate build হবে না, নাম/progress হারাবে না।
  const earlyBuildId = (job && job.buildId) || null;
  if (earlyBuildId && env.RATE_LIMIT_KV) {
    const prev = await env.RATE_LIMIT_KV.get("tgpending:" + earlyBuildId, "json").catch(() => null);
    await env.RATE_LIMIT_KV.put(
      "tgpending:" + earlyBuildId,
      JSON.stringify({
        buildId: earlyBuildId,
        chatId,
        messageId: sent && sent.result ? sent.result.message_id : null,
        userId,
        appName,
        prompt: String(prompt || "").slice(0, 500),
        created: (prev && prev.created) || Date.now(),
        phase: "codegen",
        attempts: (prev && prev.attempts) || 0,
        codegenStarted: Date.now(),
        projectId: proj ? proj.id : undefined,
        lastPercent: Math.max(2, (prev && prev.lastPercent) || 2),
        shownPercent: (prev && prev.shownPercent) || 2,
        lastStage: "App code বানাচ্ছি",
      }),
      { expirationTtl: 3600 },
    ).catch(() => {});
    await tgSetBuilding(env, userId, earlyBuildId);
  }
  if (!(job && job.iconB64) && !(proj && proj.iconB64) && env.RATE_LIMIT_KV) {
    const pend = await env.RATE_LIMIT_KV.get("tgiconpending:" + userId, "json").catch(() => null);
    if (pend && pend.b64) {
      job = { ...(job || {}), iconB64: pend.b64, iconMime: pend.mime };
    }
  }
  const projectContext = proj
    ? await tgProjectContextText(env, userId, proj, prompt).catch(() => "")
    : "";
  const { status, data } = await tgInternalApi(env, origin, "/v1/apk/build", "POST", userId, {
    prompt,
    appName,
    userId,
    projectId: proj ? proj.id : undefined,
    projectContext: projectContext || undefined,
    prevCode: proj && proj.code ? proj.code : undefined,
    exactSource:
      proj &&
      proj.code &&
      (tgIsRenameOnly(prompt) || (job && job.iconOnly) || /^App icon change:/.test(prompt))
        ? proj.code
        : undefined,
    iconB64: (job && job.iconB64) || (proj && proj.iconB64) || undefined,
    iconMime: (job && job.iconMime) || (proj && proj.iconMime) || undefined,
    oldAppName: oldAppName || undefined,
    buildId: earlyBuildId || undefined,
    longCodegen: Boolean(job && (job.viaQueue || job.attempts)),
  });
  if (!data.ok) {
    if (earlyBuildId && env.RATE_LIMIT_KV) {
      await env.RATE_LIMIT_KV.delete("tgbuilding:" + userId).catch(() => {});
      await env.RATE_LIMIT_KV.delete("tgpending:" + earlyBuildId).catch(() => {});
    }
    if (proj) await tgProjectNoteBuild(env, userId, proj.id, prompt, "failed");
    await tgSaveLastFail(env, userId, prompt, appName, proj ? proj.id : undefined);
    const errText =
      "❌ " +
      (data.error || "APK বানানো গেল না") +
      (proj ? '\n🔁 এই project-এ "আবার try করো" লিখলেই একই app আবার বানাব।' : "\nআবার try করুন।");
    let edited = null;
    if (sent && sent.result)
      edited = await tgCall(env, "editMessageText", {
        chat_id: chatId,
        message_id: sent.result.message_id,
        text: errText,
        ...tgRetryMarkup(proj ? proj.id : undefined),
      });
    if (!edited || !edited.ok)
      await tgSend(env, chatId, errText, tgRetryMarkup(proj ? proj.id : undefined));
    return;
  }
  const messageId = sent && sent.result ? sent.result.message_id : null;
  const rec = {
    buildId: data.buildId,
    chatId,
    messageId,
    userId,
    appName,
    phase: "dispatched",
    iconPending: Boolean(!proj && job && job.iconB64),
    projectId: proj ? proj.id : undefined,
    prompt: String(prompt || "").slice(0, 500),
    created: Date.now(),
    lastPercent: data.percent || 40,
    shownPercent: 2,
    lastStage: data.stage || "GitHub queue-তে পাঠানো হয়েছে",
  };
  if (messageId && (await tgEditProgress(env, chatId, messageId, appName, rec.lastPercent)))
    rec.shownPercent = rec.lastPercent;
  if (env.RATE_LIMIT_KV) {
    await env.RATE_LIMIT_KV.put("tgpending:" + data.buildId, JSON.stringify(rec), {
      expirationTtl: 3600,
    });
    // Build চলাকালীন user message পাঠালে bot কোনো reply দেবে না।
    await tgSetBuilding(env, userId, data.buildId);
  }
  // সঙ্গে সঙ্গে ~৫ সেকেন্ড পরপর আসল step অনুযায়ী update; cron backup থাকবে।
  if (ctx && ctx.waitUntil) ctx.waitUntil(tgWatchBuild(env, origin, rec));
}
// Terminal message (APK file / failure) যেন দুই watcher মিলে দুবার না পাঠায়।
async function tgClaimTerminal(env, buildId) {
  if (!env.RATE_LIMIT_KV) return true;
  const key = "tgclaim:" + buildId;
  const prev = Number(await env.RATE_LIMIT_KV.get(key).catch(() => 0)) || 0;
  if (prev && Date.now() - prev < 90000) return false;
  await env.RATE_LIMIT_KV.put(key, String(Date.now()), { expirationTtl: 3600 });
  return true;
}
// একটা pending build একবার check; শেষ হলে true।
async function tgCheckOne(env, origin, rec) {
  const key = "tgpending:" + rec.buildId;
  if (env.RATE_LIMIT_KV) {
    const fresh = await env.RATE_LIMIT_KV.get(key, "json").catch(() => null);
    if (!fresh) return true; // অন্য watcher শেষ করেছে
    if ((fresh.lastPercent || 0) > (rec.lastPercent || 0)) rec = fresh;
    rec.shownPercent = Math.max(rec.shownPercent || 0, fresh.shownPercent || 0);
  }
  if (rec.phase === "codegen") {
    const started = rec.codegenStarted || rec.created || 0;
    if (Date.now() - started < 150000) {
      // Streaming codegen-এর আসল percent message-এ দেখাও। একই percent
      // বারবার edit নয় (flood limit), শুধু বাড়লেই edit; ব্যর্থ হলে
      // পরের check-এ আবার চেষ্টা হবে।
      await tgTyping(env, rec.chatId, "typing");
      if (
        rec.messageId &&
        rec.lastPercent > (rec.shownPercent || 0) &&
        (await tgEditProgress(env, rec.chatId, rec.messageId, rec.appName, rec.lastPercent))
      ) {
        rec.shownPercent = rec.lastPercent;
        if (env.RATE_LIMIT_KV)
          await env.RATE_LIMIT_KV.put(key, JSON.stringify(rec), { expirationTtl: 3600 }).catch(
            () => {},
          );
      }
      return false;
    } // strong-model code-gen চলছে (125s পর্যন্ত)
    // Code-gen আটকে গেছে (waitUntil cancel): queue-তে resume job বসাও,
    // পরের cron সেটা একই buildId/message-এ আবার চালাবে। 3 বার ব্যর্থ
    // হলে তবেই user-কে fail জানানো হবে — নীরবে হারিয়ে যাবে না।
    const attempts = (rec.attempts || 0) + 1;
    if (attempts > 3 || !rec.prompt) {
      if (!(await tgClaimTerminal(env, rec.buildId))) return false;
      await tgProjectNoteBuild(env, rec.userId, rec.projectId, rec.prompt, "failed");
      await tgSaveLastFail(env, rec.userId, rec.prompt, rec.appName, rec.projectId);
      // Fail message-এর আগেই building flag মুছো, নাহলে সঙ্গে সঙ্গে
      // retry button-এ tap করলে building ধরে tap-টা উপেক্ষা হতো।
      if (env.RATE_LIMIT_KV) {
        await env.RATE_LIMIT_KV.delete(key);
        await env.RATE_LIMIT_KV.delete("tgbuilding:" + rec.userId);
      }
      await tgSend(
        env,
        rec.chatId,
        "❌ APK বানানো যায়নি।" +
          (rec.projectId
            ? ' এই project-এ "আবার try করো" লিখলেই একই app আবার বানাব।'
            : " আবার try করুন।"),
        tgRetryMarkup(rec.projectId),
      ).catch(() => {});
      return true;
    }
    const tgId = Number(String(rec.userId || "").replace("telegram-", "")) || rec.chatId;
    const jobKey = "tgqueue:resume-" + rec.buildId + "-" + attempts;
    if (env.RATE_LIMIT_KV) {
      await env.RATE_LIMIT_KV.put(
        key,
        JSON.stringify({ ...rec, attempts, codegenStarted: Date.now() }),
        { expirationTtl: 3600 },
      ).catch(() => {});
      await env.RATE_LIMIT_KV.put(
        jobKey,
        JSON.stringify({
          key: jobKey,
          origin,
          created: Date.now(),
          leaseUntil: 0,
          attempts,
          buildId: rec.buildId,
          messageId: rec.messageId,
          appName: rec.appName,
          lastPercent: rec.lastPercent || 2,
          update: {
            update_id: "resume-" + rec.buildId + "-" + attempts,
            message: {
              chat: { id: rec.chatId, type: "private" },
              from: { id: tgId },
              text: rec.prompt,
            },
          },
        }),
        { expirationTtl: 3600 },
      ).catch(() => {});
    }
    return false;
  }
  // Fast send: asset HEAD status API-র সঙ্গে parallel — publish শেষ হলেই
  // পরের poll-এই (1s) ধরা পড়বে, GitHub step API-র অপেক্ষা নয়।
  const repoFast = env.GITHUB_REPO || APK_REPO_DEFAULT;
  const apkUrlFast = `https://github.com/${repoFast}/releases/download/apk-builds/apk-${rec.buildId}.apk`;
  const assetReady = fetch(apkUrlFast, {
    method: "HEAD",
    redirect: "follow",
    signal: AbortSignal.timeout(2500),
  })
    .then((r) => r.ok)
    .catch(() => false);
  const [{ data }, assetOk] = await Promise.all([
    tgInternalApi(
      env,
      origin,
      "/v1/apk/status?id=" + encodeURIComponent(rec.buildId),
      "GET",
      rec.userId,
      null,
    ),
    assetReady,
  ]);
  if (assetOk && data.status !== "done") {
    data.status = "done";
    data.apkUrl = apkUrlFast;
  }
  const ageMin = (Date.now() - rec.created) / 60000;
  let claimed = false;
  if (data.status === "done" && data.apkUrl) {
    if (!(await tgClaimTerminal(env, rec.buildId))) return false;
    // File সবার আগে: 100% edit/typing-এর জন্য send আটকে থাকবে না।
    if (rec.messageId)
      tgEditProgress(env, rec.chatId, rec.messageId, rec.appName, 100, true).catch(() => {});
    tgTyping(env, rec.chatId, "upload_document").catch(() => {});
    const caption = `✅ ${rec.appName} তৈরি। Install করতে file-এ tap করুন।`;
    let doc = await tgCall(env, "sendDocument", {
      chat_id: rec.chatId,
      document: data.apkUrl,
      caption,
    });
    if (!doc || !doc.ok) {
      // URL দিয়ে না গেলে APK file নিজে download করে upload (50 MB limit)।
      try {
        const r = await fetch(data.apkUrl, {
          redirect: "follow",
          signal: AbortSignal.timeout(60000),
        });
        const bytes = await r.arrayBuffer();
        if (r.ok && bytes.byteLength > 0 && bytes.byteLength < 50 * 1024 * 1024)
          doc = await tgUpload(
            env,
            "sendDocument",
            { chat_id: rec.chatId, caption },
            "document",
            bytes,
            rec.appName
              .replace(/[^A-Za-z0-9 ]/g, "")
              .trim()
              .replace(/\s+/g, "-") + ".apk",
            "application/vnd.android.package-archive",
          );
      } catch {}
    }
    if (doc && doc.ok) {
      // File পাঠানো শেষ, এখন 100% নিশ্চিত করো (আগের edit throttle/429-এ
      // আটকে থাকলে এখানে আবার চেষ্টা হবে, file দেরি হবে না)।
      if (rec.messageId)
        await tgEditProgress(env, rec.chatId, rec.messageId, rec.appName, 100, true).catch(
          () => {},
        );
      if (rec.projectId) {
        const pr = await tgProjectGet(env, rec.userId, rec.projectId);
        if (pr) {
          pr.builds = (pr.builds || []).map((b) =>
            b.buildId === rec.buildId ? { ...b, status: "done" } : b,
          );
          pr.lastStatus = "done";
          pr.lastPrompt = rec.prompt || pr.lastPrompt;
          await tgProjectSave(env, rec.userId, pr).catch(() => {});
        }
      }
      if (env.RATE_LIMIT_KV) {
        await env.RATE_LIMIT_KV.delete(key);
        await env.RATE_LIMIT_KV.delete("tgbuilding:" + rec.userId);
        if (rec.iconPending) await env.RATE_LIMIT_KV.delete("tgiconpending:" + rec.userId);
      }
      return true;
    }
    if (ageMin <= 15) return false; // claim মেয়াদ শেষ হলে cron আবার try করবে
    claimed = true;
    data.status = "failed";
    data.stage = "APK পাঠানো যায়নি";
  }
  if (
    data.status === "failed" &&
    !rec.retried &&
    rec.prompt &&
    data.errorExcerpt &&
    data.errorExcerpt.length
  ) {
    // Compile fail: আসল error দেখে code ঠিক করে একবার নিজে আবার বানাও,
    // user-এর limit কাটবে না। Progress message-এই percentage চলবে।
    if (!(await tgClaimTerminal(env, rec.buildId))) return false;
    if (rec.messageId)
      await tgEditProgress(
        env,
        rec.chatId,
        rec.messageId,
        rec.appName,
        Math.max(data.percent || 42, rec.lastPercent || 42),
      );
    const retryPrompt =
      rec.prompt +
      "\n\nIMPORTANT: previous generated code " +
      "FAILED to compile with: " +
      data.errorExcerpt.join(" | ") +
      ". Write the complete app again avoiding that error; use only " +
      "certain android.*/java.* APIs with correct imports.";
    if (env.RATE_LIMIT_KV)
      await env.RATE_LIMIT_KV.put(key, JSON.stringify({ ...rec, retried: true }), {
        expirationTtl: 3600,
      }).catch(() => {});
    const retryProj = rec.projectId ? await tgProjectGet(env, rec.userId, rec.projectId) : null;
    const oldIcon = env.RATE_LIMIT_KV
      ? await env.RATE_LIMIT_KV.get("apkicon:" + rec.buildId, "json").catch(() => null)
      : null;
    const { data: rd } = await tgInternalApi(env, origin, "/v1/apk/build", "POST", rec.userId, {
      prevCode: (retryProj && retryProj.code) || undefined,
      iconB64: (oldIcon && oldIcon.b64) || undefined,
      iconMime: (oldIcon && oldIcon.mime) || undefined,
      prompt: retryPrompt,
      appName: rec.appName,
      userId: rec.userId,
      buildId: rec.buildId + "r",
      freeRetry: true,
      longCodegen: true,
      projectId: rec.projectId || undefined,
    });
    if (rd && rd.ok && env.RATE_LIMIT_KV) {
      const nrec = {
        ...rec,
        buildId: rd.buildId,
        retried: true,
        created: Date.now(),
        lastPercent: rd.percent || 40,
        lastStage: rd.stage || "আবার build চলছে",
      };
      await env.RATE_LIMIT_KV.put("tgpending:" + rd.buildId, JSON.stringify(nrec), {
        expirationTtl: 3600,
      });
      await tgSetBuilding(env, rec.userId, rd.buildId);
      await env.RATE_LIMIT_KV.delete(key);
      return false; // নতুন build-এর percentage watcher/cron চালাবে
    }
    // retry শুরু না হলে নিচের fail message-ই যাবে
  }
  if (data.status === "failed" || ageMin > 15) {
    if (!claimed && !(await tgClaimTerminal(env, rec.buildId))) return false;
    await tgProjectNoteBuild(env, rec.userId, rec.projectId, rec.prompt, "failed");
    if (rec.projectId) {
      const pr = await tgProjectGet(env, rec.userId, rec.projectId);
      if (pr) {
        pr.builds = (pr.builds || []).map((b) =>
          b.buildId === rec.buildId ? { ...b, status: "failed" } : b,
        );
        await tgProjectSave(env, rec.userId, pr).catch(() => {});
      }
    }
    await tgSaveLastFail(env, rec.userId, rec.prompt, rec.appName, rec.projectId);
    if (env.RATE_LIMIT_KV) {
      await env.RATE_LIMIT_KV.delete(key);
      await env.RATE_LIMIT_KV.delete("tgbuilding:" + rec.userId);
    }
    await tgSend(
      env,
      rec.chatId,
      "❌ APK বানানো যায়নি" +
        (data.stage ? " (" + data.stage + ")" : "") +
        "।" +
        (rec.projectId
          ? '\n🔁 এই project-এ "আবার try করো" লিখলেই একই app আবার বানাব।'
          : " আবার try করুন।"),
      tgRetryMarkup(rec.projectId),
    );
    return true;
  }
  await tgTyping(env, rec.chatId, (data.percent || 0) >= 88 ? "upload_document" : "typing");
  const percent = Math.max(rec.lastPercent || 2, data.percent || 40);
  const stage = data.stage || rec.lastStage || "Build চলছে";
  const changed = percent !== rec.lastPercent || stage !== rec.lastStage;
  rec.lastPercent = percent;
  rec.lastStage = stage;
  // Percent বাড়লেই edit; edit ব্যর্থ/throttle হলে shownPercent এগোবে না,
  // তাই পরের poll-এ একই percent আবার দেখানোর চেষ্টা হবে — message-এ
  // percent আটকে থাকবে না, APK দেওয়া পর্যন্ত উঠতেই থাকবে।
  let shownChanged = false;
  if (
    rec.messageId &&
    percent > (rec.shownPercent || 0) &&
    (await tgEditProgress(env, rec.chatId, rec.messageId, rec.appName, percent))
  ) {
    rec.shownPercent = percent;
    shownChanged = true;
  }
  if ((changed || shownChanged) && env.RATE_LIMIT_KV)
    await env.RATE_LIMIT_KV.put(key, JSON.stringify(rec), { expirationTtl: 3600 });
  return false;
}
// Build শুরুর পরপরই প্রায় ১ মিনিট ধরে ৪-৫ সেকেন্ড পরপর update।
async function tgWatchBuild(env, origin, rec) {
  for (let i = 0; i < 14; i++) {
    // waitUntil 30s-এর মধ্যে; বাকি cron
    if (await tgCheckOne(env, origin, rec).catch(() => false)) return;
    await tgSleep(1000);
  }
}
// Cron (প্রতি মিনিট) থেকে: মিনিটজুড়ে ~৫ সেকেন্ড পরপর সব pending check,
// যাতে percentage real-time-এ বাড়ে, মিনিটে একবার নয়।
async function tgCheckPending(env, origin) {
  if (!env.RATE_LIMIT_KV || !env.TELEGRAM_BOT_TOKEN) return;
  const list = await env.RATE_LIMIT_KV.list({ prefix: "tgpending:", limit: 50 }).catch(() => null);
  if (!list || !list.keys.length) return;
  let active = [];
  for (const k of list.keys) {
    const rec = await env.RATE_LIMIT_KV.get(k.name, "json").catch(() => null);
    if (rec) active.push(rec);
  }
  for (let round = 0; round < 55 && active.length; round++) {
    const results = await Promise.all(
      active.map((rec) => tgCheckOne(env, origin, rec).catch(() => false)),
    );
    active = active.filter((_, i) => !results[i]);
    if (active.length && round < 54) await tgSleep(1000);
  }
}

async function tgGenerateImage(env, prompt) {
  const deadline = Date.now() + 45000;
  for (const key of rotatedKeys(env)) {
    if (Date.now() > deadline) break;
    try {
      const up = await callGemini(
        key,
        GEMINI_IMAGE_MODEL,
        {
          contents: [{ role: "user", parts: [{ text: prompt }] }],
          generationConfig: {
            responseModalities: ["TEXT", "IMAGE"],
            imageConfig: { imageSize: "1K" },
          },
        },
        false,
      );
      if (!up.ok) continue;
      const data = await up.json().catch(() => null);
      for (const part of data?.candidates?.[0]?.content?.parts || []) {
        const inline = part.inlineData || part.inline_data;
        if (inline && typeof inline.data === "string" && inline.data.length > 100)
          return {
            bytes: b64decode(inline.data),
            mime: inline.mimeType || inline.mime_type || "image/png",
          };
      }
    } catch {}
  }
  if (env.AI && typeof env.AI.run === "function") {
    try {
      const out = await env.AI.run(CF_IMAGE_MODEL, { prompt, steps: 4 });
      if (out && typeof out.image === "string")
        return { bytes: b64decode(out.image), mime: "image/jpeg" };
      if (out instanceof ArrayBuffer || ArrayBuffer.isView(out))
        return { bytes: out, mime: "image/png" };
    } catch {}
  }
  return null;
}
async function tgImage(env, chatId, userId, prompt) {
  const quota = await tgQuota(env, "tgimage", userId, TG_IMAGE_LIMIT);
  if (!quota.allowed) {
    await tgSend(env, chatId, "❌ আজকের ছবির limit শেষ, রাত 12টার পর আবার try করুন।");
    return;
  }
  await tgCall(env, "sendChatAction", { chat_id: chatId, action: "upload_photo" });
  const progress = await tgSend(env, chatId, "🖼 ছবি বানাচ্ছি… 10%");
  const enPrompt = await geminiText(
    env,
    [
      {
        role: "user",
        parts: [
          {
            text:
              "Convert to one detailed English image-generation prompt, reply only the prompt: " +
              prompt,
          },
        ],
      },
    ],
    "",
  ).catch(() => "");
  const img = await tgGenerateImage(env, (enPrompt || prompt).slice(0, 1500));
  if (!img) {
    await tgDropProgress(env, chatId, progress);
    await tgRefund(env, "tgimage", userId);
    await tgSend(env, chatId, "❌ ছবি বানানো গেল না, আবার try করুন।");
    return;
  }
  if (progress && progress.result)
    await tgCall(env, "editMessageText", {
      chat_id: chatId,
      message_id: progress.result.message_id,
      text: "🖼 ছবি বানাচ্ছি… 100%",
    });
  const sent = await tgUpload(
    env,
    "sendPhoto",
    { chat_id: chatId, caption: "✅ ছবি তৈরি" },
    "photo",
    img.bytes,
    "chatm-image." + (img.mime.includes("png") ? "png" : "jpg"),
    img.mime,
  );
  if (!sent || !sent.ok) {
    await tgDropProgress(env, chatId, progress);
    await tgRefund(env, "tgimage", userId);
    await tgSend(env, chatId, "❌ ছবি পাঠানো গেল না, আবার try করুন।");
  }
  if (sent && sent.ok) await tgDropProgress(env, chatId, progress);
}

function tgMakePdf(title, bodyText) {
  const clean = (s) =>
    String(s || "")
      .replace(/[^\x20-\x7E\n]/g, " ")
      .replace(/[ \t]+/g, " ");
  const wrap = (s, n) => {
    const lines = [];
    for (const para of clean(s).split("\n")) {
      let line = "";
      for (const word of para.split(" ")) {
        if ((line + " " + word).trim().length > n) {
          lines.push(line.trim());
          line = word;
        } else line += " " + word;
      }
      lines.push(line.trim());
    }
    return lines;
  };
  const esc = (s) => s.replace(/\\/g, "\\\\").replace(/\(/g, "\\(").replace(/\)/g, "\\)");
  const titleLines = wrap(title, 42).slice(0, 3);
  const bodyLines = wrap(bodyText, 92);
  const pages = [];
  for (let i = 0; i < bodyLines.length; i += 42) pages.push(bodyLines.slice(i, i + 42));
  if (!pages.length) pages.push([""]);
  const objects = [];
  const add = (s) => {
    objects.push(s);
    return objects.length;
  };
  const fontId = add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  const fontBoldId = add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>");
  const pageIds = [];
  pages.forEach((lines, pi) => {
    let stream = "";
    let y = 800;
    if (pi === 0) {
      for (const tl of titleLines) {
        stream += `BT /F2 18 Tf 50 ${y} Td (${esc(tl)}) Tj ET\n`;
        y -= 26;
      }
      y -= 10;
    }
    for (const line of lines) {
      if (line) stream += `BT /F1 11 Tf 50 ${y} Td (${esc(line)}) Tj ET\n`;
      y -= 16;
    }
    stream += `BT /F1 9 Tf 50 36 Td (Page ${pi + 1} of ${pages.length} - Rifat API) Tj ET\n`;
    const contentId = add(`<< /Length ${stream.length} >>\nstream\n${stream}endstream`);
    pageIds.push(
      add(
        `<< /Type /Page /Parent PAGES_ID /MediaBox [0 0 595 842] ` +
          `/Contents ${contentId} 0 R /Resources << /Font << /F1 ${fontId} 0 R /F2 ${fontBoldId} 0 R >> >> >>`,
      ),
    );
  });
  const pagesId = add(
    `<< /Type /Pages /Kids [${pageIds.map((id) => id + " 0 R").join(" ")}] /Count ${pageIds.length} >>`,
  );
  const catalogId = add(`<< /Type /Catalog /Pages ${pagesId} 0 R >>`);
  let pdf = "%PDF-1.4\n";
  const offsets = [0];
  objects.forEach((obj, i) => {
    offsets.push(pdf.length);
    pdf += `${i + 1} 0 obj\n${obj.replace("PAGES_ID", pagesId + " 0 R")}\nendobj\n`;
  });
  const xref = pdf.length;
  pdf += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`;
  for (let i = 1; i <= objects.length; i++)
    pdf += String(offsets[i]).padStart(10, "0") + " 00000 n \n";
  pdf += `trailer\n<< /Size ${objects.length + 1} /Root ${catalogId} 0 R >>\nstartxref\n${xref}\n%%EOF`;
  return new TextEncoder().encode(pdf);
}
async function tgPdf(env, chatId, userId, prompt) {
  const quota = await tgQuota(env, "tgpdf", userId, 30);
  if (!quota.allowed) {
    await tgSend(env, chatId, "❌ আজকের PDF limit শেষ, রাত 12টার পর আবার try করুন।");
    return;
  }
  await tgCall(env, "sendChatAction", { chat_id: chatId, action: "upload_document" });
  const progress = await tgSend(env, chatId, "📄 PDF বানাচ্ছি… 10%");
  const doc = await geminiText(
    env,
    [
      {
        role: "user",
        parts: [
          {
            text:
              "Write a complete, well-structured document for a PDF. The user's request may be " +
              "in Bengali or Roman Bengali: understand the exact topic they named (for example " +
              "'Hi niye Ekta pdf banao' means a PDF about the word/topic 'Hi' — greetings, " +
              "meaning, uses) and write about THAT topic only, never a generic document about " +
              "making documents. Even a very short topic must be expanded into a real document " +
              "about it. First line: a short title in English naming the topic. Then blank line, " +
              "then the document in clear English with headings and paragraphs (PDF font supports " +
              "English only). No markdown symbols. Request: " +
              prompt,
          },
        ],
      },
    ],
    "",
  );
  if (!doc) {
    await tgDropProgress(env, chatId, progress);
    await tgRefund(env, "tgpdf", userId);
    await tgSend(env, chatId, "❌ PDF বানানো গেল না, আবার try করুন।");
    return;
  }
  const splitAt = doc.indexOf("\n");
  const title =
    (splitAt > 0 ? doc.slice(0, splitAt) : "Document")
      .replace(/^#+\s*/, "")
      .trim()
      .slice(0, 80) || "Document";
  const body = splitAt > 0 ? doc.slice(splitAt + 1).trim() : doc;
  const bytes = tgMakePdf(title, body);
  if (progress && progress.result)
    await tgCall(env, "editMessageText", {
      chat_id: chatId,
      message_id: progress.result.message_id,
      text: "📄 PDF বানাচ্ছি… 100%",
    });
  const filename =
    title
      .replace(/[^A-Za-z0-9 ]/g, "")
      .trim()
      .replace(/\s+/g, "-")
      .slice(0, 50) || "document";
  const sent = await tgUpload(
    env,
    "sendDocument",
    { chat_id: chatId, caption: "✅ PDF তৈরি: " + title },
    "document",
    bytes,
    filename + ".pdf",
    "application/pdf",
  );
  if (!sent || !sent.ok) {
    await tgDropProgress(env, chatId, progress);
    await tgRefund(env, "tgpdf", userId);
    await tgSend(env, chatId, "❌ PDF পাঠানো গেল না, আবার try করুন।");
  }
  if (sent && sent.ok) await tgDropProgress(env, chatId, progress);
}

async function tgChat(env, chatId, userId, text, proj) {
  const quota = await tgQuota(env, "tgchat", userId, TG_CHAT_LIMIT);
  if (!quota.allowed) {
    await tgSend(env, chatId, "❌ আজকের chat limit শেষ, রাত 12টার পর আবার try করুন।");
    return;
  }
  await tgCall(env, "sendChatAction", { chat_id: chatId, action: "typing" });
  let history = [];
  if (env.RATE_LIMIT_KV) {
    history =
      (await env.RATE_LIMIT_KV.get(
        "tgchat-history:" + userId + (proj ? ":proj:" + proj.id : ""),
        "json",
      ).catch(() => [])) || [];
  }
  const memory = await loadMemory(env, proj ? userId + ":proj:" + proj.id : userId, text).catch(
    () => [],
  );
  let system =
    (proj
      ? "Active project: " +
        proj.name +
        ". This chat belongs only to this project; its app/version/builds are separate. " +
        (proj.versionName ? "Current version v" + proj.versionName + ". " : "") +
        (proj.lastPrompt ? "Last instruction: " + proj.lastPrompt + ". " : "") +
        "If the user asks a question about this app, answer using this project context; " +
        "change/fix/feature instructions are built automatically for this same app.\n"
      : "") +
    "You are @apkinchatbot, Rifat API's Telegram assistant, created by " +
    "Rifat Hossain. Reply in the user's own " +
    "language and script (Bengali, Roman Bengali, or English), addressing them " +
    "respectfully (আপনি/করুন in Bengali). Answer the actual intent, detailed " +
    "when they ask to know something (numbered headline + explanation), never " +
    "reply only 'ok'. You can build Android APKs, images and PDFs when asked " +
    "in chat or via /apk /image /pdf. Never claim you browsed/searched if you " +
    "did not; for live/current facts say you cannot verify live right now. " +
    "No extra filler text.";
  if (memory.length)
    system +=
      "\nMEMORY: [personal] only this user, never reveal " +
      "to others; [global-lesson] general rule for every user, never mention source:\n" +
      memory.map((m) => "- " + m).join("\n");
  const contents = history.slice(-12).map((h) => ({
    role: h.role === "model" ? "model" : "user",
    parts: [{ text: h.text }],
  }));
  contents.push({ role: "user", parts: [{ text }] });
  let reply = await geminiText(env, contents, system);
  if (/^(ok|okay|ঠিক আছে|আচ্ছা)[.!।]?$/i.test(reply.trim())) {
    reply = await geminiText(
      env,
      contents,
      system + "\nAnswer fully and specifically now, not a bare acknowledgement.",
    );
  }
  if (!reply) reply = "দুঃখিত, এখন উত্তর দেওয়া গেল না। আবার try করুন।";
  if (!reply.includes("```"))
    reply = reply.replace(/\*\*([^*\n]+)\*\*/g, "$1").replace(/^#{1,6}\s+/gm, "");
  await tgSend(env, chatId, reply);
  history.push(
    { role: "user", text: text.slice(0, 1000) },
    { role: "model", text: reply.slice(0, 2000) },
  );
  if (env.RATE_LIMIT_KV) {
    await env.RATE_LIMIT_KV.put(
      "tgchat-history:" + userId + (proj ? ":proj:" + proj.id : ""),
      JSON.stringify(history.slice(-16)),
      { expirationTtl: 2592000 },
    ).catch(() => {});
  }
  await saveMemory(env, proj ? userId + ":proj:" + proj.id : userId, text).catch(() => {});
}

async function tgLimitText(env, userId) {
  if (isDeveloper(env, userId)) return "📊 Developer limit: ♾️ Unlimited (reset লাগবে না)";
  const [chat, image, pdf, apk] = await Promise.all([
    tgUsed(env, "tgchat", userId),
    tgUsed(env, "tgimage", userId),
    tgUsed(env, "tgpdf", userId),
    tgUsed(env, "apk", userId),
  ]);
  const apkLimit = positiveInt(env.APK_DAILY_LIMIT_PER_USER, 3);
  return (
    "📊 আজকের limit (reset রাত 12টা):\n" +
    `💬 Chat: ${chat}/${TG_CHAT_LIMIT}\n📱 APK: ${apk}/${apkLimit}\n` +
    `🖼 ছবি: ${image}/${TG_IMAGE_LIMIT}\n📄 PDF: ${pdf}/30`
  );
}
const TG_WELCOME =
  "আসসালামু আলাইকুম! আমি @apkinchatbot — Rifat API।\n\n" +
  "Chat করেই বানাতে পারবেন:\n📱 Android APK — যেমন: একটা calculator app বানাও\n" +
  "🖼 ছবি — যেমন: গ্রামের সূর্যাস্তের ছবি বানাও\n📄 PDF — যেমন: বিজ্ঞান নিয়ে PDF বানাও\n\n" +
  "সাধারণ প্রশ্নও করতে পারবেন। কোনো login লাগবে না।\n\n➕ New app project: আলাদা project বানিয়ে তার ভেতরে app তৈরি/update করুন। 📁 Projects: dashboard।";
const TG_ADMIN_HELP = "🛠 Admin help\n\nAdmin: @Riffjb";

async function handleTelegramWebhook(request, env, ctx, url) {
  if (!env.TELEGRAM_BOT_TOKEN) return json(env, { ok: false, error: "bot configured নয়" }, 503);
  const supplied = request.headers.get("x-telegram-bot-api-secret-token") || "";
  if (!timingSafeEqual(supplied, await tgSecret(env)))
    return json(env, { ok: false, error: "secret ঠিক নেই" }, 401);
  let update;
  try {
    update = await request.json();
  } catch {
    return json(env, { ok: false }, 400);
  }
  if (env.RATE_LIMIT_KV && update.update_id != null) {
    const seenKey = "tgupdate:" + update.update_id;
    // KV free limit শেষ হলে get/put throw করে webhook 500 দিত, Telegram
    // pending জমিয়ে রাখত আর bot কোনো reply দিত না। KV fail হলে
    // dedupe বাদ দিয়ে কাজ এগিয়ে যাবে।
    if (await env.RATE_LIMIT_KV.get(seenKey).catch(() => null)) return json(env, { ok: true });
    await env.RATE_LIMIT_KV.put(seenKey, "1", { expirationTtl: 86400 }).catch(() => {});
  }
  const origin = url.origin;
  if (env.RATE_LIMIT_KV) {
    const m = update.message,
      cq = update.callback_query;
    const from = (m && m.from) || (cq && cq.from) || null;
    await env.RATE_LIMIT_KV.put(
      "tglastupdate",
      JSON.stringify({
        updateId: update.update_id,
        at: Date.now(),
        type: cq ? "callback" : "message",
        telegramUserId: from ? from.id : null,
        text: m ? String(m.text || "").slice(0, 80) : cq ? String(cq.data || "") : "",
      }),
      { expirationTtl: 86400 },
    ).catch(() => {});
  }
  // Telegram webhook-কে সঙ্গে সঙ্গে ack: code-gen/chat/image-এ 30-60s
  // লাগতে পারে, response আটকে রাখলে Telegram timeout/retry করে আর
  // Cloudflare কাজ cancel করে দেয় (user 2%-এ আটকে থাকত)। কাজ
  // waitUntil-এ চলবে; 30s-এ শেষ না হলে KV queue থেকে cron resume করবে।
  const jobKey = "tgqueue:" + update.update_id;
  const job = {
    key: jobKey,
    update,
    origin,
    created: Date.now(),
    leaseUntil: Date.now() + 45000,
    buildId: "b" + (await sha256Hex("tg:" + update.update_id)).slice(0, 24),
  };
  if (env.RATE_LIMIT_KV)
    await env.RATE_LIMIT_KV.put(jobKey, JSON.stringify(job), { expirationTtl: 3600 }).catch(
      () => {},
    );
  // Fast path: command/button/chat queue-তে যাবে না (queue-তে ৫ সেকেন্ড
  // পর্যন্ত অপেক্ষা হতো)। শুধু লম্বা কাজ (APK/image/PDF) queue-তে যাবে।
  const msgText = String((update.message && (update.message.text || update.message.caption)) || "");
  const sender = update.message && update.message.from;
  const plain = msgText.trim();
  let pendingMode = null;
  if (
    sender &&
    plain &&
    !plain.startsWith("/") &&
    !TG_BUTTONS[plain.toLowerCase()] &&
    !tgIsSmallTalk(plain)
  )
    pendingMode = await tgGetMode(env, "telegram-" + sender.id).catch(() => null);
  const longWork =
    !update.callback_query &&
    [tgIntent(msgText), pendingMode].some((x) => ["apk", "image", "pdf"].includes(x));
  if (longWork && env.TG_QUEUE && typeof env.TG_QUEUE.send === "function") {
    try {
      await env.TG_QUEUE.send({ update, job });
      // Queue-ই এখন মালিক: KV backup job থাকলে cron পরে একই update
      // আবার চালিয়ে duplicate build/APK পাঠাত।
      if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.delete(jobKey).catch(() => {});
      return json(env, { ok: true });
    } catch {} // queue fail হলে নিচের waitUntil + KV cron backup
  }
  const work = (async () => {
    try {
      await processTelegramUpdate(env, ctx, origin, update, job);
    } finally {
      // Code-gen পর্যায়ে কাজ cancel হলে queue job মুছলে resume আর হবে
      // না (user 2%-এ আটকে থাকত)। Pending codegen থাকলে queue রাখো,
      // cron lease শেষে resume করবে।
      if (env.RATE_LIMIT_KV) {
        const p = await env.RATE_LIMIT_KV.get("tgpending:" + job.buildId, "json").catch(() => null);
        if (!p || p.phase !== "codegen") await env.RATE_LIMIT_KV.delete(jobKey).catch(() => {});
      }
    }
  })();
  if (ctx && ctx.waitUntil) ctx.waitUntil(work);
  else await work;
  return json(env, { ok: true });
}
async function tgProcessQueue(env, origin) {
  if (!env.RATE_LIMIT_KV || !env.TELEGRAM_BOT_TOKEN) return;
  const list = await env.RATE_LIMIT_KV.list({ prefix: "tgqueue:", limit: 20 }).catch(() => null);
  if (!list) return;
  for (const k of list.keys) {
    const job = await env.RATE_LIMIT_KV.get(k.name, "json").catch(() => null);
    if (!job || !job.update) continue;
    if (job.leaseUntil && job.leaseUntil > Date.now()) continue; // চলছে
    const msg = job.update.message;
    const uid = msg && msg.from ? "telegram-" + msg.from.id : null;
    // আগের attempt-এ build dispatch হয়ে গেলে pending watcher-ই file
    // পাঠাবে; queue job আবার চালালে duplicate হবে।
    if (uid) {
      const b = await tgBuildingState(env, uid);
      // Dispatch হয়ে গেলে pending watcher file পাঠাবে, queue duplicate
      // হবে। Codegen পর্যায়ে আটকে থাকলে এই job-ই resume করবে।
      if (b && b.rec.phase !== "codegen") {
        await env.RATE_LIMIT_KV.delete(k.name).catch(() => {});
        continue;
      }
    }
    job.attempts = (job.attempts || 0) + 1;
    if (job.attempts > 3) {
      // বারবার timeout হলে অনন্ত retry নয়: user-কে জানিয়ে শেষ।
      await env.RATE_LIMIT_KV.delete(k.name).catch(() => {});
      const chatId = msg && msg.chat && msg.chat.id;
      if (chatId)
        await tgSend(env, chatId, "❌ কাজটা বারবার আটকে যাচ্ছে, আবার try করুন।").catch(() => {});
      continue;
    }
    job.key = k.name;
    job.leaseUntil = Date.now() + 70000;
    await env.RATE_LIMIT_KV.put(k.name, JSON.stringify(job), { expirationTtl: 3600 }).catch(
      () => {},
    );
    try {
      await processTelegramUpdate(env, null, origin, job.update, job);
    } finally {
      await env.RATE_LIMIT_KV.delete(k.name).catch(() => {});
    }
  }
}
async function processTelegramUpdate(env, ctx, origin, update, job) {
  try {
    if (update.callback_query) {
      const cq = update.callback_query;
      const chatId = cq.message && cq.message.chat.id;
      const userId = "telegram-" + cq.from.id;
      if (!chatId) return;
      if (cq.data !== "check_join" && (await tgBuildingState(env, userId))) {
        await tgCall(env, "answerCallbackQuery", { callback_query_id: cq.id });
        return;
      }
      if (cq.data === "check_join") {
        if (await tgIsMember(env, cq.from.id, userId)) {
          await tgCall(env, "answerCallbackQuery", { callback_query_id: cq.id });
          await tgSend(env, chatId, TG_WELCOME, tgKeyboard());
        } else {
          await tgCall(env, "answerCallbackQuery", {
            callback_query_id: cq.id,
            text: "আগে @Rifatworkplace channel-এ join করুন",
            show_alert: true,
          });
          await tgJoinPrompt(env, chatId);
        }
      } else if (
        !(await tgCall(env, "answerCallbackQuery", { callback_query_id: cq.id }),
        await tgIsMember(env, cq.from.id, userId))
      ) {
        await tgJoinPrompt(env, chatId);
      } else if (cq.data === "retry:last") {
        // Fail message-এর retry button: "আবার try করো" SMS-এর মতোই
        // শেষ fail হওয়া একই app আবার বানানো শুরু হবে।
        const last = env.RATE_LIMIT_KV
          ? await env.RATE_LIMIT_KV.get("tglastfail:" + userId, "json").catch(() => null)
          : null;
        if (last && last.prompt) {
          if (last.projectId && env.RATE_LIMIT_KV)
            await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, last.projectId);
          await tgStartApk(env, origin, chatId, userId, last.prompt, ctx, {
            ...(job || {}),
            projectId: last.projectId || undefined,
            appName: last.appName || undefined,
          });
        }
      } else if (String(cq.data || "").startsWith("proj:")) {
        const parts = String(cq.data).split(":");
        const act = parts[1],
          pid = parts[2] || "";
        // অন্য button চাপলে আগের অপেক্ষমাণ mode বাতিল
        if (act !== "new") await tgClearMode(env, userId);
        if (act === "new") {
          await tgSetMode(env, userId, "newproject");
          await tgSend(env, chatId, "➕ নতুন project-এর নাম লিখুন — যেমন: Calculator App");
        } else if (act === "list") await tgProjectDashboard(env, chatId, userId);
        else if (act === "open") await tgProjectOpen(env, chatId, userId, pid);
        else if (act === "close") {
          if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.delete("tgactiveproject:" + userId);
          await tgSend(env, chatId, "Project বন্ধ হলো।", tgKeyboard());
        } else if (act === "build") {
          const pr = await tgProjectGet(env, userId, pid);
          if (pr && env.RATE_LIMIT_KV) {
            await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, pid);
            await env.RATE_LIMIT_KV.put("tgmode:" + userId, "apk", { expirationTtl: 600 });
            await tgSend(env, chatId, "🔨 " + pr.name + ": কী app বানাব / কী update করব লিখুন।");
          }
        } else if (act === "retry") {
          const pr = await tgProjectGet(env, userId, pid);
          if (pr) {
            if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, pid);
            await tgStartApk(env, origin, chatId, userId, tgProjectRetryPrompt(pr), ctx, job);
          } else await tgSend(env, chatId, "Project পাওয়া গেল না।");
        } else if (act === "chat") {
          const pr = await tgProjectGet(env, userId, pid);
          if (pr && env.RATE_LIMIT_KV) {
            await env.RATE_LIMIT_KV.put("tgactiveproject:" + userId, pid);
            await tgSend(env, chatId, "💬 " + pr.name, tgKeyboard());
          }
        } else if (act === "del") {
          const pr = await tgProjectGet(env, userId, pid);
          if (pr)
            await tgSend(
              env,
              chatId,
              '🗑 সত্যিই "' +
                pr.name +
                '" project delete করবেন?\nএর history, code আর build record মুছে যাবে।',
              {
                reply_markup: {
                  inline_keyboard: [
                    [{ text: "✅ হ্যাঁ, Delete করুন", callback_data: "proj:delok:" + pid }],
                    [{ text: "❌ না, থাক", callback_data: "proj:open:" + pid }],
                  ],
                },
              },
            );
        } else if (act === "delok") {
          const pr = await tgProjectGet(env, userId, pid);
          if (env.RATE_LIMIT_KV) {
            await env.RATE_LIMIT_KV.delete("tgproject:" + userId + ":" + pid);
            await env.RATE_LIMIT_KV.delete("tgchat-history:" + userId + ":proj:" + pid);
            await env.RATE_LIMIT_KV.delete("mem:" + userId + ":proj:" + pid).catch(() => {});
            if (env.MEMORY_DB)
              await env.MEMORY_DB.prepare("DELETE FROM memories WHERE user_id=?")
                .bind(userId + ":proj:" + pid)
                .run()
                .catch(() => {});
            const list = (await tgProjectList(env, userId)).filter((x) => x.id !== pid);
            await env.RATE_LIMIT_KV.put("tgprojects:" + userId, JSON.stringify(list));
            const actId = await env.RATE_LIMIT_KV.get("tgactiveproject:" + userId);
            if (actId === pid) await env.RATE_LIMIT_KV.delete("tgactiveproject:" + userId);
          }
          await tgSend(
            env,
            chatId,
            "🗑 " + (pr ? pr.name : "Project") + " delete হলো।",
            tgKeyboard(),
          );
          await tgProjectDashboard(env, chatId, userId);
        }
      } else if (cq.data === "limit") {
        await tgSend(env, chatId, await tgLimitText(env, userId));
      } else if (String(cq.data || "").startsWith("mode:")) {
        const mode = cq.data.slice(5);
        if (env.RATE_LIMIT_KV)
          await env.RATE_LIMIT_KV.put("tgmode:" + userId, mode, { expirationTtl: 600 });
        if (mode === "chat") {
          if (env.RATE_LIMIT_KV) await tgClearMode(env, userId);
          await tgSend(env, chatId, "💬 Chat করুন, প্রশ্ন লিখুন।", tgKeyboard());
        } else {
          await tgSend(env, chatId, TG_MODE_ASK[mode] || "লিখুন।");
        }
      }
      return;
    }
    const msg = update.message;
    if (!msg || !msg.chat || !msg.from) return;
    const chatId = msg.chat.id;
    const userId = "telegram-" + msg.from.id;
    const text = String(msg.text || msg.caption || "").trim();
    // APK build চলছে: মাঝখানে message এলে কোনো reply নয়, চুপ থাকবে।
    // তবে /start আর /admin help-এ build progress দেখাবে, আর
    // stuck flag (pending নেই/পুরোনো) নিজে থেকে পরিষ্কার হবে।
    const building = await tgBuildingState(env, userId);
    // Queue resume: নিজের codegen build-ই আবার চালানো হচ্ছে, building
    // flag-এর কারণে সেটা আটকে গেলে build কখনো dispatch হতো না।
    const resuming =
      building && job && job.buildId === building.buildId && building.rec.phase === "codegen";
    if (building && !resuming) {
      if (/^\/(start|admin|adminhelp)(@\w+)?\b/i.test(text)) {
        await tgSend(
          env,
          chatId,
          tgProgressText(
            building.rec.appName || "App",
            building.rec.lastPercent || 2,
            building.rec.lastStage || "Build চলছে",
          ),
          tgKeyboard(),
        );
      }
      return;
    }
    const iconFile = tgIconFile(msg);
    if (!text && !iconFile) {
      if (msg.chat.type === "private")
        await tgSend(env, chatId, "লেখা পাঠান — chat, APK, ছবি বা PDF বানাতে পারব।");
      return;
    }
    const isGroup = msg.chat.type !== "private";
    const mentioned = /@apkinchatbot\b/i.test(text) || text.startsWith("/");
    if (isGroup && !mentioned) return;
    const to = text.match(/^\/\w+@(\w+)/);
    if (to && to[1].toLowerCase() !== "apkinchatbot") return;
    const cleanText = text.replace(/@apkinchatbot\b/gi, "").trim();
    const low = cleanText.toLowerCase();
    if (!(await tgIsMember(env, msg.from.id, userId))) {
      await tgJoinPrompt(env, chatId);
      return;
    }
    if (/^\/start(@\w+)?\b/.test(low)) {
      await tgClearMode(env, userId);
      if (env.RATE_LIMIT_KV) await env.RATE_LIMIT_KV.delete("tgactiveproject:" + userId);
      await tgSend(env, chatId, TG_WELCOME, tgKeyboard());
      return;
    }
    if (/^\/admin(@\w+)?(\s+help)?\s*$/.test(low) || /^\/adminhelp(@\w+)?\s*$/.test(low)) {
      await tgSend(env, chatId, TG_ADMIN_HELP, tgKeyboard());
      return;
    }
    if (cleanText.startsWith("/")) {
      await tgSend(
        env,
        chatId,
        "Bot-এ command শুধু দুটি: /start আর /admin help\nবাকি কাজ নিচের button দিয়ে করুন।",
        tgKeyboard(),
      );
      return;
    }
    if (iconFile && (tgIsIconText(cleanText) || !cleanText)) {
      const icon = await tgDownloadIcon(env, iconFile);
      if (!icon) {
        await tgSend(env, chatId, "❌ ছবিটা নেওয়া গেল না, আবার পাঠান।");
        return;
      }
      const proj = await tgActiveProject(env, userId);
      if (proj) {
        proj.iconB64 = icon.b64;
        proj.iconMime = icon.mime;
        await tgProjectSave(env, userId, proj).catch(() => {});
      } else if (env.RATE_LIMIT_KV) {
        await env.RATE_LIMIT_KV.put("tgiconpending:" + userId, JSON.stringify(icon), {
          expirationTtl: 86400,
        }).catch(() => {});
      }
      const iconOnly = !cleanText || tgIconOnlyText(cleanText);
      if (iconOnly) {
        if (proj && proj.code) {
          // শুধু icon বদলাবে: আগের code হুবহু, নতুন version APK।
          await tgStartApk(
            env,
            origin,
            chatId,
            userId,
            "App icon change: user-er pathano chhobi launcher icon hobe",
            ctx,
            { ...(job || {}), iconOnly: true, iconB64: icon.b64, iconMime: icon.mime },
          );
        } else {
          await tgSend(
            env,
            chatId,
            "✅ Icon save হলো। App বানালে এই ছবিটাই icon হবে।",
            tgKeyboard(),
          );
        }
        return;
      }
      // Caption-এ app বানানো/update-এর নির্দেশও আছে: ওই কাজটাই হবে,
      // সঙ্গে এই ছবি icon হিসেবে বসবে।
      await tgStartApk(env, origin, chatId, userId, cleanText, ctx, {
        ...(job || {}),
        iconB64: icon.b64,
        iconMime: icon.mime,
      });
      return;
    }
    if (iconFile) {
      await tgSend(
        env,
        chatId,
        "ছবিটা app icon করতে caption-এ লিখুন: এই pic-টা app-এর icon-এ বসাও",
      );
      return;
    }
    const buttonMode = TG_BUTTONS[low];
    if (buttonMode === "projects") {
      await tgClearMode(env, userId);
      await tgProjectDashboard(env, chatId, userId);
      return;
    }
    if (buttonMode === "newproject") {
      await tgSetMode(env, userId, "newproject");
      await tgSend(
        env,
        chatId,
        "➕ নতুন project-এর নাম লিখুন — যেমন: Calculator App",
        tgKeyboard(),
      );
      return;
    }
    if (buttonMode) {
      if (buttonMode === "chat") {
        if (env.RATE_LIMIT_KV) await tgClearMode(env, userId);
        await tgSend(env, chatId, "💬 Chat করুন, প্রশ্ন লিখুন।", tgKeyboard());
      } else {
        await tgSetMode(env, userId, buttonMode);
        await tgSend(env, chatId, TG_MODE_ASK[buttonMode], tgKeyboard());
      }
      return;
    }
    if (tgIsAboutMaker(cleanText)) {
      await tgSend(env, chatId, "আমাকে তৈরি করেছেন Rifat Hossain।");
      return;
    }
    {
      const m0 = await tgGetMode(env, userId);
      if (m0 === "newproject" && !cleanText.startsWith("/")) {
        await tgClearMode(env, userId);
        await tgCreateProject(env, chatId, userId, cleanText);
        return;
      }
    }
    if (tgIsRetry(cleanText)) {
      const pr = await tgActiveProject(env, userId);
      if (pr) {
        await tgStartApk(env, origin, chatId, userId, tgProjectRetryPrompt(pr), ctx, job);
        return;
      }
      const last = env.RATE_LIMIT_KV
        ? await env.RATE_LIMIT_KV.get("tglastfail:" + userId, "json").catch(() => null)
        : null;
      if (last && last.prompt && !last.projectId) {
        await tgStartApk(env, origin, chatId, userId, last.prompt, ctx, {
          ...(job || {}),
          appName: last.appName || undefined,
        });
        return;
      }
      await tgSend(env, chatId, "কোন project-এর app আবার বানাব?", tgKeyboard());
      return;
    }
    let intent = tgIntent(cleanText);
    let prompt = tgStripCommand(cleanText);
    {
      const mode = await tgGetMode(env, userId);
      if (mode) {
        // অভিবাদন/ছোট কথা কখনো ছবি, PDF বা app-এর বিষয় হবে না
        // Mode একবারই ব্যবহার হবে: সরাসরি APK/image/PDF চাইলেও mode মুছে
        // যাবে, নাহলে পরের সাধারণ message ("ki holo") আবার My App build
        // শুরু করে দিত।
        await tgClearMode(env, userId);
        if (intent === "chat" && !cleanText.startsWith("/") && !tgIsSmallTalk(cleanText)) {
          intent = mode;
          prompt = cleanText;
        }
      }
    }
    if (intent !== "chat" && prompt.length < 3) {
      await tgSetMode(env, userId, intent);
      await tgSend(
        env,
        chatId,
        {
          apk: "কী app বানাব? লিখুন।",
          image: "কী ছবি বানাব? লিখুন।",
          pdf: "কী নিয়ে PDF বানাব? লিখুন।",
        }[intent],
      );
      return;
    }
    if (intent === "chat") {
      // Project-এর ভেতরে থাকলে যেকোনো নির্দেশ (update/fix/feature/UI)
      // AI বুঝে ওই project-এর app-এই কাজ করবে; প্রশ্ন হলে শুধু উত্তর।
      const activeProj = await tgActiveProject(env, userId);
      if (activeProj) {
        const cls = await tgClassifyProjectInstruction(env, userId, activeProj, cleanText).catch(
          () => ({ build: false }),
        );
        if (cls.build) {
          intent = "apk";
          prompt = cls.prompt || cleanText;
          await tgProjectRecordInstruction(env, userId, activeProj, cleanText);
        }
      }
    }
    if (intent === "apk") await tgStartApk(env, origin, chatId, userId, prompt, ctx, job);
    else if (intent === "image") await tgImage(env, chatId, userId, prompt);
    else if (intent === "pdf") await tgPdf(env, chatId, userId, prompt);
    else await tgChat(env, chatId, userId, cleanText, await tgActiveProject(env, userId));
  } catch (e) {
    tgLastError = {
      at: Date.now(),
      message: String((e && e.message) || e).slice(0, 300),
      stack: String((e && e.stack) || "").slice(0, 600),
    };
    try {
      const cq = update.callback_query;
      if (cq) await tgCall(env, "answerCallbackQuery", { callback_query_id: cq.id });
      const source = update.message || (cq && cq.message);
      const chatId = source && source.chat && source.chat.id;
      if (chatId) await tgSend(env, chatId, "❌ সমস্যা হয়েছে, আবার try করুন।");
    } catch {}
  }
  return;
}

function corsHeaders(env) {
  return {
    // Android app-এর জন্য CORS লাগে না। Browser থেকে test করতে চাইলে
    // wrangler.toml-এ ALLOWED_ORIGIN বদলে নিজের site বসানো যাবে।
    "access-control-allow-origin": env.ALLOWED_ORIGIN || "*",
    "access-control-allow-methods": "GET, POST, OPTIONS",
    "access-control-allow-headers":
      "content-type, x-app-token, x-user-id, x-api-key, authorization",
    "access-control-expose-headers": "x-model-used, x-ratelimit-limit, x-ratelimit-remaining",
    "access-control-max-age": "86400",
  };
}

function json(env, data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      ...corsHeaders(env),
      ...extraHeaders,
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}
