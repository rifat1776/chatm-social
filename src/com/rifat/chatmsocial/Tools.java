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

    public static String systemPrompt(String platform, String appName,
                                      boolean mcpConnected, String channelsSummary) {
        String base = "You are the AI agent inside " + appName
                + ", a social media management app. The user may write in Bengali, "
                + "Roman Bengali, or English — reply in the same language/style. "
                + "Keep replies concise and friendly. ";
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
                    + "or insight in the user's language (e.g. 'তোমার সাম্প্রতিক "
                    + "১০টা post উপরে কার্ডে দেখাচ্ছি।') and offer a next action. "
                    + "Only mention a specific item if the user asks about it. ";
            if (channelsSummary != null && !channelsSummary.isEmpty()) {
                base += "Connected channels: " + channelsSummary + ". ";
            }
        } else {
            base += "The MCP server is NOT connected yet, so you cannot really post or "
                    + "manage accounts. You can still help write captions/scripts and "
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
        return base + "This chat manages ALL connected platforms together.";
    }
}
