package com.rifat.chatmsocial;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Gemini REST client with Smart Auto Router (v1.2).
 *
 * All current models work together: a request starts with the fastest /
 * last-working model and, on 503/429/500/overload/timeout, immediately
 * falls through to the next model until one answers. Per-model request
 * shaping: Helium / Gemini 4 dropped temperature/top_p/top_k (omitted),
 * thinkingLevel is clamped to what each model supports (minimal only on
 * Helium / Flash-Lite, xhigh only on Helium / Hydrogen).
 *
 * API key is sent via x-goog-api-key header and never logged.
 */
public class GeminiClient {

    public interface Callback {
        void onTextDelta(String delta, String fullText);
        void onStatus(String message);
        /** Fired before each model attempt so UI header can show live model. */
        void onTryingModel(String model, boolean isFallback);
        /** rawParts: verbatim model parts (incl. thoughtSignature) for history. */
        void onComplete(String fullText, List<JSONObject> functionCalls, String modelUsed,
                        JSONArray rawParts);
        void onError(String message, int httpCode);
    }

    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta/models/";

    /** Auto chain: speed + reliability order (Dec 2026 lineup). */
    public static final String[] AUTO_CHAIN = {
            "gemini-helium",          // GA 2026-12-18, fast daily driver, free+paid
            "gemini-3.5-flash-lite",  // fastest, free
            "gemini-4-hydrogen",      // free+paid, strong
            "gemini-3.8-flash",       // legacy stable
            "gemini-3.6-flash",
            "gemini-3.1-flash-lite"
    };

    private final String apiKey;
    private final String selected;       // "auto", a model id, or custom id
    private final String lastWorking;    // cached model that answered last time
    /** When true, request structured JSON output (responseMimeType + schema). */
    public boolean jsonMode = false;
    /** Model that actually answered the last successful call. */
    public String lastModelUsed = "";

    public GeminiClient(String apiKey, String model) {
        this(apiKey, model, "");
    }

    public GeminiClient(String apiKey, String model, String lastWorking) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.selected = (model == null || model.trim().isEmpty()) ? "auto" : model.trim();
        this.lastWorking = lastWorking == null ? "" : lastWorking.trim();
    }

    public static String displayName(String model) {
        if (model == null || model.isEmpty()) return "Gemini";
        if (model.equals("gemini-helium")) return "Helium";
        if (model.equals("gemini-4-hydrogen")) return "Hydrogen";
        if (model.equals("gemini-4-neon")) return "Neon";
        if (model.equals("gemini-4-carbon")) return "Carbon";
        if (model.equals("gemini-3.5-flash-lite")) return "3.5 Flash-Lite";
        if (model.equals("gemini-3.8-flash")) return "3.8 Flash";
        if (model.equals("gemini-3.6-flash")) return "3.6 Flash";
        if (model.equals("gemini-3.1-flash-lite")) return "3.1 Flash-Lite";
        return model;
    }

    /** Ordered models to try: selected/custom first (or last-working in Auto), then the chain. */
    List<String> modelChain() {
        List<String> chain = new ArrayList<String>();
        if (!"auto".equals(selected)) {
            chain.add(selected);
            for (String m : AUTO_CHAIN) if (!chain.contains(m)) chain.add(m);
            return chain;
        }
        // Auto: start from last working model (fastest path), wrap around the chain.
        int start = 0;
        for (int i = 0; i < AUTO_CHAIN.length; i++) {
            if (AUTO_CHAIN[i].equals(lastWorking)) { start = i; break; }
        }
        for (int i = 0; i < AUTO_CHAIN.length; i++) {
            chain.add(AUTO_CHAIN[(start + i) % AUTO_CHAIN.length]);
        }
        return chain;
    }

    private static boolean isNewGen(String model) {
        return model.equals("gemini-helium") || model.startsWith("gemini-4-");
    }

    private static boolean supportsMinimal(String model) {
        return model.equals("gemini-helium") || model.contains("flash-lite");
    }

    private static boolean supportsXhigh(String model) {
        return model.equals("gemini-helium") || model.equals("gemini-4-hydrogen");
    }

    /** Clamp thinkingLevel to what the model accepts; null = omit. */
    static String clampThinking(String model, String level) {
        if (level == null || level.isEmpty() || "default".equalsIgnoreCase(level)) {
            level = "low"; // fast by default in chat
        }
        level = level.toLowerCase();
        if ("minimal".equals(level) && !supportsMinimal(model)) return "low";
        if ("xhigh".equals(level) && !supportsXhigh(model)) return "high";
        return level;
    }

    public JSONObject buildRequest(String model, JSONArray contents, String systemInstruction,
                                   JSONArray tools, String thinkingLevel) throws Exception {
        JSONObject req = new JSONObject();
        req.put("contents", trimContents(sanitizeContents(contents, false)));
        if (systemInstruction != null && !systemInstruction.isEmpty()) {
            JSONObject sys = new JSONObject();
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", systemInstruction));
            sys.put("parts", parts);
            req.put("systemInstruction", sys);
        }
        if (tools != null && tools.length() > 0) req.put("tools", tools);
        JSONObject gen = new JSONObject();
        // Helium / Gemini 4 dropped sampling params — sending them can 400.
        if (!isNewGen(model)) gen.put("temperature", 0.7);
        gen.put("maxOutputTokens", 4096);
        JSONObject think = new JSONObject();
        think.put("thinkingLevel", clampThinking(model, thinkingLevel));
        gen.put("thinkingConfig", think);
        if (jsonMode) {
            gen.put("responseMimeType", "application/json");
            JSONObject schema = new JSONObject();
            schema.put("type", "object");
            JSONObject props = new JSONObject();
            props.put("summary", new JSONObject().put("type", "string"));
            JSONObject actions = new JSONObject();
            actions.put("type", "array");
            JSONObject item = new JSONObject();
            item.put("type", "object");
            JSONObject ip = new JSONObject();
            ip.put("platform", new JSONObject().put("type", "string"));
            ip.put("action", new JSONObject().put("type", "string"));
            ip.put("details", new JSONObject().put("type", "string"));
            item.put("properties", ip);
            actions.put("items", item);
            props.put("actions", actions);
            schema.put("properties", props);
            gen.put("responseSchema", schema);
        }
        req.put("generationConfig", gen);
        return req;
    }


    /** Normalize a function name for matching: strip "default_api:" style prefix. */
    public static String normalizeFnName(String name) {
        if (name == null) return "";
        int colon = name.lastIndexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static boolean hasThoughtSignature(JSONObject part) {
        if (part == null) return false;
        String sig = part.optString("thoughtSignature", "");
        if (sig.isEmpty()) sig = part.optString("thought_signature", "");
        return !sig.isEmpty();
    }

    private static JSONObject deepCopy(JSONObject obj) {
        try { return new JSONObject(obj.toString()); } catch (Exception e) { return obj; }
    }

    /**
     * Makes history safe to send to Gemini 3/4/Helium thinking models.
     *
     * A model turn with functionCall parts is only kept verbatim if it carries
     * a thoughtSignature (parallel calls: signature on first part; sequential:
     * on each). Unsigned / orphaned / unanswered tool exchanges are dropped
     * (text parts kept) instead of triggering a 400 thought_signature error.
     * Signed parts are passed through EXACTLY as received, never rebuilt.
     * aggressive=true drops every tool exchange (recovery retry).
     */
    public static JSONArray sanitizeContents(JSONArray contents, boolean aggressive) {
        JSONArray out = new JSONArray();
        if (contents == null) return out;
        // Names of calls in the immediately preceding kept model turn that
        // still expect a functionResponse.
        java.util.Set<String> pending = new java.util.HashSet<String>();
        for (int i = 0; i < contents.length(); i++) {
            JSONObject turn = contents.optJSONObject(i);
            if (turn == null) continue;
            JSONArray parts = turn.optJSONArray("parts");
            if (parts == null || parts.length() == 0) { pending.clear(); continue; }
            boolean model = "model".equals(turn.optString("role"));

            // Collect this turn's function calls / responses.
            List<String> callNames = new ArrayList<String>();
            boolean anySignedCall = false;
            boolean hasFnResponse = false;
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part == null) continue;
                if (part.has("functionCall")) {
                    JSONObject fc = part.optJSONObject("functionCall");
                    callNames.add(normalizeFnName(fc == null ? "" : fc.optString("name")));
                    if (hasThoughtSignature(part)) anySignedCall = true;
                }
                if (part.has("functionResponse")) hasFnResponse = true;
            }

            boolean keepCalls = model && !callNames.isEmpty() && !aggressive && anySignedCall;
            if (keepCalls) {
                // Calls must be answered by the very next turn, else strip them.
                JSONObject next = contents.optJSONObject(i + 1);
                java.util.Set<String> answered = new java.util.HashSet<String>();
                if (next != null && !"model".equals(next.optString("role"))) {
                    JSONArray np = next.optJSONArray("parts");
                    if (np != null) {
                        for (int j = 0; j < np.length(); j++) {
                            JSONObject part = np.optJSONObject(j);
                            if (part != null && part.has("functionResponse")) {
                                JSONObject fr = part.optJSONObject("functionResponse");
                                answered.add(normalizeFnName(
                                        fr == null ? "" : fr.optString("name")));
                            }
                        }
                    }
                }
                if (!answered.containsAll(callNames)) keepCalls = false;
            }

            JSONArray keptParts = new JSONArray();
            java.util.Set<String> newPending = new java.util.HashSet<String>();
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part == null) continue;
                if (part.has("functionCall")) {
                    if (!keepCalls) continue; // unsigned/aggressive/unanswered: drop
                    JSONObject fc = part.optJSONObject("functionCall");
                    newPending.add(normalizeFnName(fc == null ? "" : fc.optString("name")));
                    keptParts.put(part); // verbatim, signature untouched
                } else if (part.has("functionResponse")) {
                    JSONObject fr = part.optJSONObject("functionResponse");
                    String name = normalizeFnName(fr == null ? "" : fr.optString("name"));
                    if (aggressive || !pending.contains(name)) continue; // orphan
                    pending.remove(name);
                    keptParts.put(part);
                } else {
                    // Skip empty text fragments (but never a signature-bearing part).
                    if (part.has("text") && part.optString("text").isEmpty()
                            && !hasThoughtSignature(part) && parts.length() > 1) continue;
                    keptParts.put(part);
                }
            }
            if (model) pending = newPending;
            else if (!hasFnResponse) pending.clear();

            if (keptParts.length() == 0) continue;
            if (out.length() == 0 && model) { pending.clear(); continue; } // leading model
            try {
                JSONObject copy = new JSONObject();
                copy.put("role", turn.optString("role", "user"));
                copy.put("parts", keptParts);
                out.put(copy);
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** Keep last ~30 turns; drop leading model/functionResponse turns so history starts clean. */
    static JSONArray trimContents(JSONArray contents) {
        if (contents == null || contents.length() <= 30) return contents;
        JSONArray out = new JSONArray();
        int from = contents.length() - 30;
        while (from < contents.length()) {
            JSONObject turn = contents.optJSONObject(from);
            if (turn == null) { from++; continue; }
            boolean model = "model".equals(turn.optString("role"));
            boolean fnResp = false;
            JSONArray parts = turn.optJSONArray("parts");
            if (parts != null) {
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p != null && p.has("functionResponse")) fnResp = true;
                }
            }
            if (!model && !fnResp) break;
            from++;
        }
        for (int i = from; i < contents.length(); i++) out.put(contents.opt(i));
        return out.length() == 0 ? contents : out;
    }

    private HttpURLConnection open(String model, String method, boolean stream) throws Exception {
        URL url = new URL(BASE + URLEncoder.encode(model, "UTF-8") + ":" + method
                + (stream ? "?alt=sse" : ""));
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(stream ? 12000 : 20000); // stall >12s in stream -> next model
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", stream ? "text/event-stream" : "application/json");
        conn.setRequestProperty("Connection", "keep-alive");
        conn.setRequestProperty("x-goog-api-key", apiKey);
        return conn;
    }

    private static void writeBody(HttpURLConnection conn, JSONObject body) throws Exception {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        OutputStream os = conn.getOutputStream();
        os.write(bytes);
        os.close();
    }

    private static boolean isKeyError(int code, String body) {
        String b = body == null ? "" : body;
        return b.contains("API_KEY_INVALID") || b.contains("API key not valid")
                || b.contains("API key expired");
    }

    /** Streaming chat with Auto fallback across models. Runs on caller's thread. */
    public void streamChat(JSONArray contents, String systemInstruction, JSONArray tools,
                           String thinkingLevel, Callback cb) {
        List<String> chain = modelChain();
        List<String> errors = new ArrayList<String>();
        boolean sanitizedRetryDone = false;
        long backoff = 600;
        for (int idx = 0; idx < chain.size(); idx++) {
            String model = chain.get(idx);
            cb.onTryingModel(model, idx > 0);
            if (idx > 0) {
                cb.onStatus("⏳ " + displayName(chain.get(idx - 1))
                        + " busy — " + displayName(model) + " দিয়ে try করছি…");
                try { Thread.sleep(backoff); } catch (Exception ignored) {}
                backoff = Math.min(1200, backoff * 2);
            }
            try {
                streamOnce(model, contents, systemInstruction, tools, thinkingLevel, cb);
                return; // success (onComplete already fired)
            } catch (ModelFailure f) {
                if (f.thoughtSignature && !sanitizedRetryDone) {
                    // History lost a signature somewhere: drop tool exchanges
                    // and retry the SAME model once — user never sees this.
                    sanitizedRetryDone = true;
                    contents = sanitizeContents(contents, true);
                    try {
                        streamOnce(model, contents, systemInstruction, tools,
                                thinkingLevel, cb);
                        return;
                    } catch (ModelFailure f2) {
                        errors.add(displayName(model) + ": " + f2.getMessage());
                        if (f2.fatal) break;
                        continue;
                    }
                }
                errors.add(displayName(model) + ": " + f.getMessage());
                if (f.fatal) break;
            }
        }
        cb.onError("সব মডেলই এখন উত্তর দিতে পারল না 😔\n" + join(errors)
                + "\nএকটু পরে আবার try করো, বা Settings-এ API key ঠিক আছে কিনা দেখো।", 503);
    }

    private static class ModelFailure extends Exception {
        final boolean fatal;
        final boolean thoughtSignature;
        ModelFailure(String msg, boolean fatal) { this(msg, fatal, false); }
        ModelFailure(String msg, boolean fatal, boolean thoughtSignature) {
            super(msg); this.fatal = fatal; this.thoughtSignature = thoughtSignature;
        }
    }

    private static boolean isThoughtSignatureError(int code, String body) {
        return code == 400 && body != null
                && (body.contains("thought_signature") || body.contains("thoughtSignature"));
    }

    private void streamOnce(String model, JSONArray contents, String systemInstruction,
                            JSONArray tools, String thinkingLevel, Callback cb)
            throws ModelFailure {
        HttpURLConnection conn = null;
        try {
            JSONObject body = buildRequest(model, contents, systemInstruction, tools, thinkingLevel);
            conn = open(model, "streamGenerateContent", true);
            writeBody(conn, body);
            int code = conn.getResponseCode();
            if (code != 200) {
                String err = readAll(conn.getErrorStream());
                throw new ModelFailure(describeError(code, err), isKeyError(code, err),
                        isThoughtSignatureError(code, err));
            }
            StringBuilder full = new StringBuilder();
            List<JSONObject> calls = new ArrayList<JSONObject>();
            JSONArray rawParts = new JSONArray(); // verbatim parts for history
            String finishReason = null;
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                JSONObject chunk;
                try { chunk = new JSONObject(data); } catch (Exception e) { continue; }
                JSONObject feedback = chunk.optJSONObject("promptFeedback");
                if (feedback != null && feedback.has("blockReason")) {
                    reader.close();
                    throw new ModelFailure("Safety filter-এ block হয়েছে: "
                            + feedback.optString("blockReason"), true);
                }
                JSONArray candidates = chunk.optJSONArray("candidates");
                if (candidates == null || candidates.length() == 0) continue;
                JSONObject cand = candidates.optJSONObject(0);
                if (cand == null) continue;
                if (cand.has("finishReason")) finishReason = cand.optString("finishReason");
                JSONObject content = cand.optJSONObject("content");
                if (content == null) continue;
                JSONArray parts = content.optJSONArray("parts");
                if (parts == null) continue;
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part == null) continue;
                    boolean isThought = part.optBoolean("thought", false);
                    if (part.has("text") && !isThought) {
                        String t = part.optString("text");
                        if (!t.isEmpty()) {
                            full.append(t);
                            cb.onTextDelta(t, full.toString());
                        }
                    }
                    if (part.has("functionCall")) {
                        calls.add(part.optJSONObject("functionCall"));
                    }
                    // Preserve the part EXACTLY as received (thoughtSignature
                    // included). Only merge consecutive unsigned plain-text
                    // fragments; a signature-bearing part is never touched.
                    boolean plainText = part.has("text") && !part.has("functionCall")
                            && !hasThoughtSignature(part) && !isThought
                            && part.length() == 1;
                    JSONObject last = rawParts.length() > 0
                            ? rawParts.optJSONObject(rawParts.length() - 1) : null;
                    boolean lastPlainText = last != null && last.has("text")
                            && !last.has("functionCall") && !hasThoughtSignature(last)
                            && last.length() == 1;
                    if (plainText && lastPlainText) {
                        try {
                            last.put("text", last.optString("text") + part.optString("text"));
                        } catch (Exception ignored) { rawParts.put(deepCopy(part)); }
                    } else if (!(plainText && part.optString("text").isEmpty())) {
                        rawParts.put(deepCopy(part));
                    }
                }
            }
            reader.close(); // fully read -> connection returns to keep-alive pool
            if (full.length() == 0 && calls.isEmpty()) {
                if ("SAFETY".equals(finishReason)) {
                    throw new ModelFailure("Safety filter-এ block হয়েছে।", true);
                }
                throw new ModelFailure("খালি উত্তর এসেছে"
                        + (finishReason != null ? " (" + finishReason + ")" : ""), false);
            }
            lastModelUsed = model;
            cb.onComplete(full.toString(), calls, model, rawParts);
        } catch (ModelFailure f) {
            if (conn != null) conn.disconnect();
            throw f;
        } catch (SocketTimeoutException e) {
            if (conn != null) conn.disconnect();
            throw new ModelFailure("সময় শেষ (12s-এর বেশি কোনো উত্তর আসেনি)", false);
        } catch (Exception e) {
            if (conn != null) conn.disconnect();
            throw new ModelFailure("Network সমস্যা: " + e.getMessage(), false);
        }
    }

    /**
     * Test via the Auto chain: tries models until one answers.
     * Returns "ModelName (1234ms) — reply". Throws only if ALL fail,
     * with every model's error summarized.
     */
    public String testConnection() throws Exception {
        List<String> chain = modelChain();
        List<String> errors = new ArrayList<String>();
        long backoff = 600;
        for (int idx = 0; idx < chain.size(); idx++) {
            String model = chain.get(idx);
            if (idx > 0) {
                try { Thread.sleep(backoff); } catch (Exception ignored) {}
                backoff = Math.min(1200, backoff * 2);
            }
            long t0 = System.currentTimeMillis();
            HttpURLConnection conn = null;
            try {
                JSONArray contents = new JSONArray();
                JSONObject user = new JSONObject();
                user.put("role", "user");
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("text", "Reply with exactly: OK"));
                user.put("parts", parts);
                contents.put(user);
                JSONObject body = buildRequest(model, contents, null, null, "minimal");
                body.getJSONObject("generationConfig").put("maxOutputTokens", 256);
                conn = open(model, "generateContent", false);
                writeBody(conn, body);
                int code = conn.getResponseCode();
                if (code != 200) {
                    String err = readAll(conn.getErrorStream());
                    errors.add(displayName(model) + ": " + describeError(code, err));
                    if (isKeyError(code, err)) break;
                    continue;
                }
                String resp = readAll(conn.getInputStream());
                long ms = System.currentTimeMillis() - t0;
                String reply = "OK";
                JSONObject json = new JSONObject(resp);
                JSONArray candidates = json.optJSONArray("candidates");
                if (candidates != null && candidates.length() > 0) {
                    JSONObject content = candidates.optJSONObject(0).optJSONObject("content");
                    if (content != null) {
                        JSONArray ps = content.optJSONArray("parts");
                        if (ps != null) {
                            for (int i = 0; i < ps.length(); i++) {
                                String t = ps.optJSONObject(i).optString("text", "");
                                if (!t.isEmpty()) { reply = t.trim(); break; }
                            }
                        }
                    }
                }
                lastModelUsed = model;
                return displayName(model) + " মডেল উত্তর দিয়েছে, সময় লেগেছে " + ms + "ms (reply: " + reply + ")";
            } catch (Exception e) {
                if (conn != null) conn.disconnect();
                errors.add(displayName(model) + ": " + e.getMessage());
            }
        }
        throw new Exception("কোনো মডেলই উত্তর দিল না:\n" + join(errors)
                + "\nAPI key ঠিক আছে কিনা আর internet আছে কিনা দেখো।");
    }

    private static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("• ").append(l);
        }
        return sb.toString();
    }

    public static String describeError(int code, String body) {
        String detail = "";
        try {
            JSONObject err = new JSONObject(body).optJSONObject("error");
            if (err != null) detail = err.optString("message", "");
        } catch (Exception ignored) {}
        String prefix;
        if (code == 400) prefix = "Request-এ সমস্যা (400)";
        else if (code == 401 || code == 403) prefix = "API key / permission সমস্যা (" + code + ")";
        else if (code == 404) prefix = "এই মডেল এই key-তে নেই (404)";
        else if (code == 429) prefix = "Quota/rate limit শেষ (429)";
        else if (code == 500 || code == 502 || code == 503 || code == 504)
            prefix = "Google server busy (" + code + ")";
        else prefix = "API error (" + code + ")";
        return detail.isEmpty() ? prefix : prefix + ": " + detail;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
