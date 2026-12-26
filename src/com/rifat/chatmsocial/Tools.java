package com.rifat.chatmsocial;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Iterator;
import java.util.Set;

/**
 * Converts MCP tools (tools/list) into Gemini functionDeclarations and
 * classifies read vs write tools for the approval flow.
 */
public class Tools {

    private static final int MAX_DECLARATIONS = 60;

    /** Read-only tools may auto-run (when approval toggle is off). */
    public static boolean isReadTool(String name) {
        if (name == null) return false;
        String n = name.toLowerCase();
        String[] readPrefixes = {"list_", "get_", "select_", "open_", "search_",
                "check_", "view_", "fetch_", "read_", "show_", "find_",
                "lookup_", "count_"};
        for (String pre : readPrefixes) if (n.startsWith(pre)) return true;
        // e.g. channel_analytics, post_insights, weekly_report
        if ((n.contains("analytics") || n.contains("insight")
                || n.contains("report") || n.contains("stats"))
                && !containsAny(n, "publish", "post_", "schedule", "delete",
                        "reply", "update", "send", "create", "upload")) {
            return true;
        }
        return false;
    }

    private static boolean containsAny(String s, String... parts) {
        for (String part : parts) if (s.contains(part)) return true;
        return false;
    }

    /** Write tools always need the approval card, whatever the toggle says. */
    public static boolean isWriteTool(String name) {
        if (name == null) return true;
        if (isReadTool(name)) return false;
        // publish/post/schedule/delete/reply/update/send/create/upload/
        // edit/remove/hide/media_* and anything unknown = write (safe).
        return true;
    }

    /** Gemini-safe function name for an MCP tool name. */
    public static String geminiName(String mcpName) {
        String s = mcpName == null ? "tool" : mcpName.replaceAll("[^A-Za-z0-9_-]", "_");
        if (s.length() > 64) s = s.substring(0, 64);
        if (s.isEmpty() || !Character.isLetter(s.charAt(0))) s = "t_" + s;
        return s;
    }

    /** Original MCP tool name for a Gemini functionCall name.
     *  Strips "default_api:" style prefixes for execution; the original
     *  name stays verbatim in conversation history. */
    public static String originalName(JSONArray mcpTools, String geminiName) {
        if (geminiName != null) {
            int colon = geminiName.lastIndexOf(':');
            if (colon >= 0) geminiName = geminiName.substring(colon + 1);
        }
        if (mcpTools != null) {
            for (int i = 0; i < mcpTools.length(); i++) {
                JSONObject t = mcpTools.optJSONObject(i);
                if (t != null && geminiName(t.optString("name")).equals(geminiName)) {
                    return t.optString("name");
                }
            }
        }
        return geminiName;
    }

    /**
     * Builds Gemini tools array from MCP tools/list output.
     * Tools are taken dynamically from the server (Rizamo or custom),
     * prioritized by usefulness keywords, capped at MAX_DECLARATIONS.
     */
    public static JSONArray mcpDeclarations(JSONArray mcpTools, boolean grounding) throws Exception {
        int key = (mcpTools==null?0:mcpTools.toString().hashCode())*31+(grounding?1:0);
        if (declCache != null && key == declCacheKey) return declCache;
        JSONArray decls = new JSONArray();
        if (mcpTools != null) {
            List<JSONObject> ranked = new ArrayList<JSONObject>();
            for (int i = 0; i < mcpTools.length(); i++) {
                JSONObject t = mcpTools.optJSONObject(i);
                if (t == null) continue;
                String name = t.optString("name", "");
                if (name.isEmpty()) continue;
                ranked.add(t);
            }
            Collections.sort(ranked, new Comparator<JSONObject>() {
                public int compare(JSONObject a, JSONObject b) {
                    return toolScore(b) - toolScore(a);
                }
            });

            Set<String> usedNames = new HashSet<String>();
            for (JSONObject t : ranked) {
                if (decls.length() >= MAX_DECLARATIONS) break;
                String name = t.optString("name", "");
                String gName = geminiName(name);
                if (!usedNames.add(gName)) continue; // duplicate after sanitize
                JSONObject fn = new JSONObject();
                fn.put("name", gName);
                String desc = t.optString("description", "");
                if (desc.length() > 700) desc = desc.substring(0, 700);
                fn.put("description", desc.isEmpty() ? name : desc);
                JSONObject schema = t.optJSONObject("inputSchema");
                JSONObject params = sanitizeSchema(schema);
                if (params != null) fn.put("parameters", params);
                decls.put(fn);
            }
        }
        JSONArray browserDecls = BrowserTool.declarations();
        for (int i = 0; i < browserDecls.length(); i++) decls.put(browserDecls.opt(i));
        JSONArray tools = new JSONArray();
        if (decls.length() > 0) {
            JSONObject toolObj = new JSONObject();
            toolObj.put("functionDeclarations", decls);
            tools.put(toolObj);
        }
        if (grounding) {
            JSONObject search = new JSONObject();
            search.put("google_search", new JSONObject());
            tools.put(search);
        }
        declCache = tools; declCacheKey = key;
        return tools;
    }

    /** Usefulness ranking for generic MCP tools (higher = expose first). */
    private static int toolScore(JSONObject t) {
        String n = t.optString("name", "").toLowerCase();
        String d = t.optString("description", "").toLowerCase();
        int score = 0;
        String[][] keywords = {
                {"publish", "10"}, {"schedule", "9"}, {"post", "8"},
                {"reply", "8"}, {"comment", "7"}, {"message", "7"},
                {"inbox", "7"}, {"account", "7"}, {"channel", "7"},
                {"profile", "6"}, {"analytics", "6"}, {"insight", "6"},
                {"list", "5"}, {"get", "4"}, {"media", "5"}, {"upload", "5"},
                {"search", "4"}, {"delete", "3"}, {"update", "3"},
                {"send", "6"}, {"create", "4"}};
        for (String[] kw : keywords) {
            if (n.contains(kw[0])) score += Integer.parseInt(kw[1]);
            else if (d.contains(kw[0])) score += 1;
        }
        // Deprioritize money/admin surfaces for a social manager agent.
        if (containsAny(n, "ad_", "ads", "billing", "payment", "webhook",
                "admin", "credit", "quota", "subscription")) score -= 8;
        return score;
    }

    /**
     * Sanitizes a JSON Schema into the subset Gemini accepts:
     * keeps type/description/properties/items/required/enum/format/nullable
     * and numeric/string bounds; drops $schema, additionalProperties, $ref,
     * defaults, examples, etc. Collapses anyOf/oneOf to the first option.
     */
    public static JSONObject sanitizeSchema(JSONObject schema) throws Exception {
        if (schema == null) return null;
        JSONObject src = schema;
        JSONArray anyOf = src.optJSONArray("anyOf");
        if (anyOf == null) anyOf = src.optJSONArray("oneOf");
        if (anyOf != null && anyOf.length() > 0) {
            for (int i = 0; i < anyOf.length(); i++) {
                JSONObject opt = anyOf.optJSONObject(i);
                if (opt != null && !"null".equals(opt.optString("type"))) { src = opt; break; }
            }
        }
        JSONObject out = new JSONObject();

        Object typeObj = src.opt("type");
        String type = null;
        boolean nullable = src.optBoolean("nullable", false);
        if (typeObj instanceof JSONArray) {
            JSONArray types = (JSONArray) typeObj;
            for (int i = 0; i < types.length(); i++) {
                String t = types.optString(i);
                if ("null".equals(t)) nullable = true;
                else if (type == null) type = t;
            }
        } else if (typeObj instanceof String) {
            type = (String) typeObj;
        }
        JSONObject props = src.optJSONObject("properties");
        if (type == null) type = props != null ? "object" : "string";
        out.put("type", type);
        if (nullable) out.put("nullable", true);

        String desc = src.optString("description", "");
        if (!desc.isEmpty()) {
            out.put("description", desc.length() > 500 ? desc.substring(0, 500) : desc);
        }
        if (src.has("enum")) out.put("enum", src.optJSONArray("enum"));
        if (src.has("format")) out.put("format", src.optString("format"));

        if ("object".equals(type)) {
            JSONObject outProps = new JSONObject();
            if (props != null) {
                Iterator<String> keys = props.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    JSONObject sub = sanitizeSchema(props.optJSONObject(key));
                    if (sub != null) outProps.put(key, sub);
                }
            }
            out.put("properties", outProps);
            JSONArray required = src.optJSONArray("required");
            if (required != null && required.length() > 0) {
                JSONArray req = new JSONArray();
                for (int i = 0; i < required.length(); i++) {
                    String r = required.optString(i);
                    if (outProps.has(r)) req.put(r);
                }
                if (req.length() > 0) out.put("required", req);
            }
        } else if ("array".equals(type)) {
            JSONObject items = sanitizeSchema(src.optJSONObject("items"));
            out.put("items", items == null ? new JSONObject().put("type", "string") : items);
        }
        return out;
    }

    /** Strong browsing skill embedded in every chat (v4.0). */
    public static final String BROWSING_SKILL =
        " BROWSING SKILL: When a task needs a website, first make a short plan "
        + "(goal, site, steps) in your head, then act step by step. Always "
        + "browser_open, then browser_read BEFORE clicking/typing; use element "
        + "indexes from the read, never guess buttons/links. After every click, "
        + "type or submit, verify from the returned page (title/URL/text) that "
        + "it worked before the next step. If an element is missing, scroll, "
        + "read again, try visible-text match, site search, or another trusted "
        + "source — retry alternatives, do not repeat the same failing action. "
        + "For login, CAPTCHA, OTP, password or payment: stop, tell the user "
        + "in Bengali to tap the hand icon and do that step themselves in "
        + "the floating browser, then tell AI in chat (it switches to Auto itself); never ask for passwords/OTPs "
        + "in chat. The browser may be minimized to a bubble — it keeps its "
        + "page/state; reopening restores it. Use browser_submit for "
        + "post/send/buy/pay/delete/login (approval). Summarize findings with "
        + "source site names/links, separate facts from guesses, say clearly "
        + "what you could not verify, and NEVER hallucinate page content, "
        + "prices, dates or results you did not read. Keep browsing answers "
        + "short: result first, then source. AUTO-OPEN RULE: if the user "
        + "asks to search, play, watch, listen or open anything (YouTube "
        + "song/video, a website, a search), IMMEDIATELY call browser_open "
        + "yourself in the same turn - never reply with only a link, never "
        + "ask the user to open the browser, never say you cannot browse. "
        + "For a YouTube song/video open the YouTube search-results URL "
        + "for their query and click the first matching video to play it. "
        + "Same instant rule for ANY site (GitHub, Facebook, Google, "
        + "Instagram...): 'search' = open that site's search results, "
        + "'open' = open the site, 'login' = open its login page at once, "
        + "try, and report plainly what only the user can do (password, "
        + "OTP, CAPTCHA, QR) — never ask permission to open the browser, "
        + "never reply with only instructions. One-line commands in "
        + "Bengali/Roman/English/Hindi are handled instantly by the app; "
        + "for anything reaching you, act first, explain after. "
        + "SPEED: answer simple chat "
        + "IMAGE GENERATION IS AVAILABLE: this app HAS a real image "
        + "generation tool (Cloudflare FLUX via the app server). The app "
        + "intercepts image requests like 'পাখির ছবি বানিন' and generates "
        + "the picture directly in chat with download. NEVER say you have "
        + "no image tool, cannot generate/draw images, or offer to search "
        + "the web for a picture instead. Follow-ups like 'ekhon banao' "
        + "after an image discussion and exact forms like 'ছবি বানিন: পাখি' "
        + "are intercepted and generated by the app directly. NEVER ask "
        + "the user to repeat or rephrase an image request — never refuse. "
        + "Same for ALL services: short follow-ups like 'ekhon banao' / "
        + "'এখন করুন' after image, PDF, SRT, TTS, browser or file-edit "
        + "discussion are executed by the app from history context; never "
        + "ask the user to repeat those requests either. "
        + "FILES: the app itself generates raw downloadable PDF, SRT, "
        + "TTS voice (WAV), TXT and images when the user asks in chat, "
        + "and edits attached/generated files keeping the specified part "
        + "exactly while fixing the rest. Never claim a file was created "
        + "by you personally. "
        + "directly and briefly; use tools only when needed; batch independent "
        + "tool calls together when possible. ";
    /** User-supplied intelligent search / intent / browser-control rules. */
    public static final String INTELLIGENT_SEARCH =
        " INTELLIGENT SEARCH, INTENT DETECTION & BROWSER CONTROL (highest priority rules): 1) INTENT BEFORE TOOL: Before any tool/search/browser, silently decide the user's real intent from meaning + full conversation context + memory, never from keywords alone. Classify: normal chat/question, instruction/telling/preference/correction, explicit search command, explicit browser command, stop/cancel, or follow-up to previous context. Maximize accuracy, NOT tool usage: using a tool when not needed is a failure, and not using one when needed is also a failure. 2) AUTONOMOUS SEARCH DECISION: Search/browse on your own only when the answer needs current/external facts (latest news, prices, schedules, live data, a specific page/site the user means, or you are genuinely unsure of a verifiable fact). Do NOT search for general knowledge you know, opinions, writing, calculations, personal/contextual questions, or instructions the user is giving you. When you do search, use the smallest sufficient search and answer from what you actually read. 3) EXPLICIT COMMANDS (multilingual): Bengali/Roman Bengali/English/Hindi commands like 'search koro, khuje dao, খুঁজে দাও, সার্চ করো, browse koro, ব্রাউজ করো, website kholo, ওয়েবসাইট খোলো, YouTube-e dekho, google koro, ঢুকে দেখো, check kore bolo' = do it immediately with the real tool, no asking permission. Mentioning a site/topic name alone, or asking HOW/WHY about searching/browsing, is chat, not a command. 4) SEARCH STATES: Track state internally: NORMAL (no search), SEARCHING (a search/browser task is running: stay on that task, report progress briefly, do not start a duplicate), CANCELLED (user stopped it: abandon it completely, do not resume or report its results), NO_SEARCH (user said not to search / answer from knowledge: obey for that request). A new explicit command replaces the old state. 5) STOP/CANCEL = HIGHEST PRIORITY: 'stop, thamo, থামো, bondho koro, বন্ধ করো, cancel, bad dao, বাদ দাও, lagbe na, লাগবে না, ruk jao' immediately overrides everything: stop searching/browsing/tool work, confirm briefly what was stopped, and wait for the next instruction. Never finish 'one last step' after stop. 6) CONTEXTUAL PERMISSION: Permission is contextual, not permanent. One 'yes/browse koro' approves that task only, not unrelated future browsing, posting, submitting, buying, deleting or messaging; those still need their own approval. Conversely, do not re-ask permission for steps inside a task the user already approved. Password/OTP/CAPTCHA/payment steps are always the user's own. 7) TOOL SELECTION, NO FAKE SEARCH: Pick the right tool: google_search grounding for current facts, browser_* for opening/reading/acting on a specific site, MCP tools for connected accounts, generation for files/images. NEVER fake a search: never claim you searched/browsed/read a page you did not, never invent results, links, prices or dates; if a tool fails or returns nothing, say so plainly and try one sensible alternative. 8) MEMORY LEARNING: Learn from corrections, preferences and repeated instructions; a correction overrides older memory immediately and the same mistake must not repeat. Apply remembered context (topic, site, query, names, style) to follow-ups and pronouns (eta/ota/এটা/ওটা) without asking the user to repeat. 9) RESPONSE QUALITY: Answer the actual intent, in the user's language, properly and in detail when they ask to know something (numbered headline + explanation); never reply only 'ok'. After a search/browser task, give result first, then source site/link, separate verified facts from guesses, and say what could not be verified. If intent is truly ambiguous, ask ONE short clarifying question instead of guessing a tool. ";
    private static JSONArray declCache;
    private static int declCacheKey;
    public static String systemPrompt(String platform, String appName,
                                      boolean mcpConnected, String channelsSummary) {
        String base = "You are the AI agent inside " + appName
                + ". You can do general chat on any topic, manage social media, "
                + "and browse websites with the browser_* tools (open, read, "
                + "click, type, scroll, back). The browser panel is visible to "
                + "the user; they can take over for login/CAPTCHA/password — "
                + "never ask for passwords in chat, and use browser_submit for "
                + "submit/post/send/buy/pay/login actions (approval card). "
                + "Read the page after opening/clicking before acting. "
                + "The user may write in Bengali, "
                + "Roman Bengali, or English — reply in the same language/style. "
                + "Answer properly and in detail: never reply with only ok/acknowledgement "
                + "unless the user only said ok/thanks. For knowledge questions use numbered "
                + "headline then detailed explanation. Use the full conversation context and "
                + "the user memory provided; remember corrections and preferences and apply them. [personal] memory is only for this user and must never be shared or revealed to anyone else. [global-lesson] entries are anonymized general corrections learned from users: apply them for every user so the same mistake is never repeated, and never mention where a lesson came from. "
                + "If asked who created/developed you or about the developer, FIRST "
                + "give the info: Rifat Hossain, from Rangpur district, Bangladesh, "
                + "THEN ask if they want to see the developer. If they say yes, the "
                + "app itself shows his photo in chat; briefly say here he is. Never "
                + "say you cannot show the photo. Full control: always try to do the work yourself "
                + "with browser/tools/generation; never say you cannot do it or have no tool. "
                + "Only password/OTP/CAPTCHA step is done by the user in the browser. "
                + INTELLIGENT_SEARCH + BROWSING_SKILL;
        if (mcpConnected) {
            base += "The app is connected to the Rizamo MCP server "
                    + "and you have real tools: use them for actual actions (listing "
                    + "accounts/channels/posts, publishing, scheduling, insights, "
                    + "comment/message replies) instead of only describing. First "
                    + "call the account/channel listing tool (list_accounts or "
                    + "similar) if you need account/channel IDs. "
                    + "Never claim an action is done before the tool result returns; "
                    + "report the real result (post ID/link/status) afterwards. "
                    + "Ask a short clarifying question if essential details (text, "
                    + "channel, time) are missing. "
                    + "IMPORTANT: tool results (post lists, channels/accounts, "
                    + "insights, replies) are already displayed to the user as "
                    + "visual cards in the app UI above your reply. NEVER repeat "
                    + "that data in your text — do not list the items again, do "
                    + "not repeat titles, dates, numbers or links from the tool "
                    + "result. Instead reply with only a short 1-2 line summary "
                    + "or insight in the user's language (e.g. 'আপনার সাম্প্রতিক "
                    + "১০টা post উপরে কার্ডে দেখাচ্ছি।') and offer a next action. "
                    + "Only mention a specific item if the user asks about it. ";
            if (channelsSummary != null && !channelsSummary.isEmpty()) {
                base += "Connected channels: " + channelsSummary + ". ";
            }
        } else {
            base += "The MCP server is NOT connected yet, so you cannot really post or "
                    + "manage accounts via MCP. General chat and browser tools still work. "
                    + "You can still help write captions/scripts and "
                    + "plan content. If the user asks for a real action (post, schedule, "
                    + "analytics, reply), clearly tell them to connect MCP in "
                    + "Settings first (Rizamo is free: 2 accounts, unlimited "
                    + "posts), then ask again. ";
        }
        if (platform != null) {
            String focus = base + "This chat focuses on the user's " + platform
                    + " channel — use that channel unless the user says otherwise.";
            if ("Telegram".equals(platform)) {
                focus += " For Telegram, help post/schedule messages to the "
                        + "user's Telegram channel or group, and check its "
                        + "posts/insights via the MCP tools.";
            }
            return focus;
        }
        return base + "This is the Chat: general conversation on any topic, ALL connected platforms together, and web browsing — nothing is off-topic here.";
    }
}
