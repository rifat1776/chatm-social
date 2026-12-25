# ChatM Server — Gemini API proxy

এই server-এর কাজ একটাই: **তোমার Gemini API key লুকিয়ে রাখা**, যাতে
ChatM Social-এর user-দের নিজে API key বসাতে না হয়।

```
ChatM app  ──(X-App-Token)──►  Cloudflare Worker  ──(GEMINI_API_KEY secret)──►  Gemini API
```

- Key থাকে Cloudflare-এর secret-এ, app-এর ভেতরে না, GitHub-এও না।
- App শুধু server-এর URL আর একটা app token জানে।
- Server-এ আছে: model allowlist (ChatM-এর Auto chain), প্রতি IP-তে
  প্রতিদিনের limit, বড় request আটকানো, আর Auto fallback
  (এক model busy হলে পরেরটা try করে)।

## যা লাগবে

1. একটা Cloudflare account (free) — https://dash.cloudflare.com/sign-up
2. তোমার Gemini API key (Google AI Studio থেকে নেওয়া)
3. Computer/Termux-এ Node.js থাকলে ভালো; না থাকলে dashboard দিয়েও deploy করা যায় (নিচে দুইভাবেই আছে)

## Deploy — উপায় ১: Wrangler (সহজ, সাজানো)

এই folder-এ এসে একে একে চালাও:

```bash
cd chatm-server
npm install -g wrangler      # একবারই লাগবে
wrangler login               # browser-এ Cloudflare approve করো

# 1) Daily limit-এর জন্য KV namespace বানাও
wrangler kv namespace create RATE_LIMIT_KV
#    output-এ একটা id আসবে। wrangler.toml খুলে নিচের [[kv_namespaces]]
#    অংশের comment তুলে সেই id বসাও।

# 2) Secret দুটো বসাও (টাইপ করার সময় screen-এ দেখাবে না, এটাই স্বাভাবিক)
wrangler secret put GEMINI_API_KEY
wrangler secret put APP_TOKEN

# 3) Deploy করো
wrangler deploy
```

Deploy শেষে একটা URL পাবে, যেমন:

```
https://chatm-server.<তোমার-subdomain>.workers.dev
```

এই URL-টাই app-এ server URL হিসেবে বসবে।

### APP_TOKEN কী বসাবে?

নিজে একটা লম্বা এলোমেলো লেখা বানাও, যেমন ৩২+ অক্ষরের।
Termux/computer-এ বানাতে পারো:

```bash
openssl rand -hex 32
```

যেটা বের হবে সেটাই `APP_TOKEN` secret-এ বসাও, আর app বানানোর সময়
একই token app-এ দিতে হবে। **Token কারো সঙ্গে share কোরো না,
GitHub-এ তুলো না।**

> সত্যি কথা: token app-এর ভেতরে থাকলে কেউ APK খুলে বের করে ফেলতে পারে।
> তাই আসল সুরক্ষা daily limit + model allowlist। User অনেক বেড়ে গেলে
> per-user login যোগ করতে হবে — তখন আমাকে বোলো।

## Deploy — উপায় ২: Cloudflare dashboard (computer ছাড়া)

1. https://dash.cloudflare.com → **Workers & Pages** → **Create** → **Worker** → নাম দাও `chatm-server` → **Deploy**
2. **Edit code**-এ গিয়ে পুরোনো code মুছে এই folder-এর `worker.js`-এর সবটা paste করে **Deploy** দাও
3. Worker-এর **Settings → Variables and Secrets**-এ গিয়ে দুটো **Secret** যোগ করো:
   `GEMINI_API_KEY` আর `APP_TOKEN`
4. **Storage & Databases → KV**-তে `RATE_LIMIT_KV` নামে namespace বানাও,
   তারপর Worker-এর **Settings → Bindings**-এ KV binding যোগ করো:
   variable name `RATE_LIMIT_KV`, namespace যেটা বানালে
5. চাইলে **Settings → Variables**-এ `DAILY_LIMIT_PER_IP` বদলে limit কম-বেশি করো (default 100)

## ঠিক আছে কিনা test করো

Browser-এ খোলো:

```
https://chatm-server.<তোমার-subdomain>.workers.dev/health
```

এরকম দেখালে server তৈরি:

```json
{"ok":true,"service":"chatm-server","geminiKeyConfigured":true,"appTokenConfigured":true,"rateLimitKvConfigured":true}
```

তারপর আসল chat test (Termux/computer থেকে):

```bash
curl -X POST "https://chatm-server.<তোমার-subdomain>.workers.dev/chat" \
  -H "content-type: application/json" \
  -H "x-app-token: <তোমার-APP_TOKEN>" \
  -d '{"model":"auto","stream":false,"request":{"contents":[{"role":"user","parts":[{"text":"Reply with exactly: OK"}]}]}}'
```

Gemini-র JSON উত্তর এলে সব ঠিক আছে। কোন model উত্তর দিল সেটা
response header-এ `x-model-used`-এ পাওয়া যাবে।

## Endpoint

| Method | ঠিকানা | কাজ |
|---|---|---|
| GET | `/health` | server/key/token/KV বসানো আছে কিনা (key-র মান দেখায় না) |
| GET | `/models` | অনুমোদিত model list (token লাগবে) |
| POST | `/chat` | Gemini chat; `"stream": true` দিলে SSE streaming, app-এর বর্তমান parser-ই পড়তে পারবে |

`POST /chat`-এর body:

```json
{
  "model": "auto",
  "stream": true,
  "request": {
    "contents": [ ... ],
    "systemInstruction": { "parts": [{ "text": "..." }] },
    "tools": [ ... ],
    "generationConfig": { "thinkingConfig": { "thinkingLevel": "low" } }
  }
}
```

- `model: "auto"` হলে ChatM-এর Auto chain চলবে:
  Helium → 3.5 Flash-Lite → 4 Hydrogen → 3.8 Flash → 3.6 Flash → 3.1 Flash-Lite
- নির্দিষ্ট model দিলে সেটা আগে, ব্যর্থ হলে বাকি chain fallback
- Allowlist-এর বাইরের model (custom model সহ) server নেবে না
- `maxOutputTokens` সর্বোচ্চ 4096-এ আটকে দেওয়া হয়

## Limit আর খরচ

- **Cloudflare Workers free:** দিনে ১ লাখ request পর্যন্ত — ছোট app-এর জন্য যথেষ্টর বেশি
- **KV free:** limit count রাখার জন্য যথেষ্ট
- **Gemini খরচ:** তোমার key থেকে যাবে। তাই `DAILY_LIMIT_PER_IP`
  (default 100) নিজের হিসাবমতো বসাও। প্রথমে কম (যেমন 50) রেখে
  দেখো, দরকার হলে বাড়াও।
- Google AI Studio / Cloud console-এ key-র quota আর billing alert
  বসিয়ে রাখলে হঠাৎ বেশি খরচ হবে না।

## সমস্যা হলে

| দেখাচ্ছে | মানে |
|---|---|
| `Server-এ GEMINI_API_KEY বসানো হয়নি` | secret বসানো হয়নি; `wrangler secret put GEMINI_API_KEY` চালাও |
| `App token ঠিক নেই` | app-এর token আর server-এর `APP_TOKEN` মিলছে না |
| `আজকের limit শেষ` | ওই IP আজকের limit পার করেছে; Dhaka মধ্যরাতের পর আবার চলবে |
| `rateLimitKvConfigured: false` | KV binding হয়নি, limit কাজ করছে না; উপরের ধাপ ১/৪ করো |
| `সব মডেলই এখন উত্তর দিতে পারল না` | Gemini busy/quota শেষ; কিছুক্ষণ পরে try করো, key-র quota দেখো |

## File গুলো

- `worker.js` — server-এর পুরো code
- `wrangler.toml` — deploy setting (limit, KV binding-এর জায়গা)
- `APP-CHANGE-PLAN.md` — app-এ কী বদল লাগবে তার plan (app এখনো বদলানো হয়নি)
- `.dev.vars.example` — local test-এর জন্য secret-এর নমুনা (আসল key এখানে লিখবে না)
