package com.rifat.chatmsocial;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real publish / schedule engine (v3.1).
 *
 * Discovers publish, schedule and upload tools dynamically from the MCP
 * server's tools/list, maps composer fields (caption / title / description /
 * hashtags / platform / channel / media / time) onto the tool's actual
 * inputSchema, and only reports success when the MCP tool returns a
 * non-error result. If the server cannot accept a local media file
 * (no base64 arg and no presigned-upload flow), it throws
 * MediaUnsupportedException instead of faking success.
 *
 * Background thread only (network + file IO).
 */
public class PublishEngine {

    public static class MediaUnsupportedException extends Exception {
        public MediaUnsupportedException(String msg) { super(msg); }
    }

    public static class CancelledException extends Exception {
        public CancelledException() { super("Cancel"); }
    }

    public interface ProgressListener { void onProgress(int percent); }

    private ProgressListener progressListener;
    private volatile boolean cancelled = false;
    private volatile HttpURLConnection activeConn;
    private long mediaTotalBytes = 0;

    public void setProgressListener(ProgressListener l) { progressListener = l; }

    public void cancel() {
        cancelled = true;
        HttpURLConnection c = activeConn;
        if (c != null) { try { c.disconnect(); } catch (Exception ignored) {} }
    }

    public boolean isCancelled() { return cancelled; }

    private void checkCancelled() throws CancelledException {
        if (cancelled) throw new CancelledException();
    }

    private void report(int percent) {
        if (progressListener != null) {
            progressListener.onProgress(Math.max(0, Math.min(100, percent)));
        }
    }

    /** Media bytes map to 20..80% of overall publishing progress. */
    private void reportMedia(long done, long total) {
        if (total > 0) report(20 + (int) (60 * Math.min(done, total) / total));
    }

    private static final long MAX_BASE64_BYTES = 25L * 1024 * 1024; // 25 MB

    private final Context context;
    private final SharedPreferences prefs;
    private String resolvedProfileId = "";
    private String lastMediaError = "";
    private JSONArray resolvedAccounts = new JSONArray();

    public PublishEngine(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences("chatm", Context.MODE_PRIVATE);
    }

    // ---------- prefs / auth (mirrors MainActivity) ----------
    public String mcpUrl() {
        String u = prefs.getString("mcp_url", "https://mcp.rizamo.com/mcp");
        if (u == null || u.trim().isEmpty()) return "https://mcp.rizamo.com/mcp";
        return u.trim();
    }

    public boolean mcpConnected() {
        String manual = prefs.getString("mcp_manual_token", "");
        String access = prefs.getString("mcp_access_token", "");
        return (manual != null && !manual.trim().isEmpty())
                || (access != null && !access.trim().isEmpty());
    }

    private String ensureToken() throws Exception {
        String manual = prefs.getString("mcp_manual_token", "");
        if (manual != null && !manual.trim().isEmpty()) return manual.trim();
        String access = prefs.getString("mcp_access_token", "");
        long expiry = prefs.getLong("mcp_token_expiry", 0);
        String refresh = prefs.getString("mcp_refresh_token", "");
        if (access != null && !access.isEmpty()
                && System.currentTimeMillis() < expiry - 60000) {
            return access;
        }
        if (refresh != null && !refresh.isEmpty()) {
            McpAuth.Endpoints endpoints = null;
            if (mcpUrl().equals(prefs.getString("mcp_endpoints_url", ""))) {
                try {
                    String json = prefs.getString("mcp_endpoints_json", "");
                    if (json != null && !json.isEmpty()) {
                        endpoints = McpAuth.Endpoints.fromJson(new JSONObject(json));
                    }
                } catch (Exception ignored) {}
            }
            if (endpoints == null) {
                endpoints = McpAuth.discover(mcpUrl());
                prefs.edit()
                        .putString("mcp_endpoints_json", endpoints.toJson().toString())
                        .putString("mcp_endpoints_url", mcpUrl())
                        .apply();
            }
            JSONObject resp = McpAuth.refreshToken(endpoints,
                    prefs.getString("mcp_client_id", ""),
                    prefs.getString("mcp_client_secret", ""), refresh);
            SharedPreferences.Editor e = prefs.edit();
            String newAccess = resp.optString("access_token", "");
            if (!newAccess.isEmpty()) e.putString("mcp_access_token", newAccess);
            String newRefresh = resp.optString("refresh_token", "");
            if (!newRefresh.isEmpty()) e.putString("mcp_refresh_token", newRefresh);
            e.putLong("mcp_token_expiry",
                    System.currentTimeMillis() + resp.optLong("expires_in", 3600) * 1000L);
            e.apply();
            return prefs.getString("mcp_access_token", "");
        }
        return access == null ? "" : access;
    }

    private JSONArray cachedChannels() {
        try {
            String json = prefs.getString("mcp_channels_json", "");
            if (json != null && !json.isEmpty()) return new JSONArray(json);
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    private JSONObject channelForPlatform(String platform) {
        JSONArray channels = cachedChannels();
        for (int i = 0; i < channels.length(); i++) {
            JSONObject ch = channels.optJSONObject(i);
            if (ch != null && platform.equalsIgnoreCase(ch.optString("platform"))) return ch;
        }
        return null;
    }

    // ---------- tool discovery ----------
    private static JSONObject toolByName(JSONArray tools, String name) {
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t != null && name.equals(t.optString("name"))) return t;
        }
        return null;
    }

    private static JSONObject schemaProps(JSONObject tool) {
        if (tool == null) return null;
        JSONObject schema = tool.optJSONObject("inputSchema");
        if (schema == null) return null;
        return schema.optJSONObject("properties");
    }

    private static String propType(JSONObject props, String key) {
        if (props == null) return "";
        JSONObject p = props.optJSONObject(key);
        if (p == null) return "";
        Object t = p.opt("type");
        if (t instanceof JSONArray) {
            JSONArray a = (JSONArray) t;
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i);
                if (!"null".equals(s)) return s;
            }
            return "";
        }
        return t == null ? "" : String.valueOf(t);
    }

    private static boolean hasAnyProp(JSONObject props, String... keys) {
        if (props == null) return false;
        for (String k : keys) if (props.has(k)) return true;
        return false;
    }

    private static final String[] TIME_PROPS = {
            "scheduled_at", "scheduledAt", "schedule_time", "scheduleTime",
            "publish_at", "publishAt", "scheduled_for", "scheduledFor",
            "scheduled_time", "scheduledTime", "run_at", "send_at"};
    private static final String[] MEDIA_URL_PROPS = {
            "media_url", "mediaUrl", "image_url", "imageUrl", "video_url",
            "videoUrl", "photo_url", "photoUrl", "file_url", "fileUrl",
            "media_urls", "mediaUrls", "image_urls", "video_urls",
            "images", "videos", "files", "media", "attachments", "url"};
    private static final String[] MEDIA_ID_PROPS = {
            "media_id", "mediaId", "file_id", "fileId", "upload_id",
            "uploadId", "media_ids", "file_ids", "upload_ids", "mediaIds"};
    private static final String[] BASE64_PROPS = {
            "media_base64", "file_base64", "image_base64", "video_base64",
            "content_base64", "base64", "file_data", "media_data", "data"};

    /**
     * Best publish/schedule tool for the mode. scheduleMode prefers tools
     * with "schedule" in the name or a time property; immediate mode
     * prefers publish/create/upload tools without schedule semantics.
     */
    private JSONObject findPublishTool(JSONArray tools, boolean scheduleMode,
                                       String platformHint) {
        JSONObject best = null;
        int bestScore = 0;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            String name = t.optString("name", "");
            String n = name.toLowerCase(Locale.US);
            if (Tools.isReadTool(name)) continue;
            if (containsAny(n, "delete", "remove", "comment", "reply",
                    "analytic", "insight", "like", "follow", "unfollow",
                    "webhook", "billing", "payment", "ad_", "ads_")) continue;
            boolean isUploadOnly = containsAny(n, "upload")
                    && !containsAny(n, "post", "publish", "video", "reel", "short");
            if (isUploadOnly) continue;
            String desc = t.optString("description", "").toLowerCase(Locale.US);
            int score = 0;
            if (n.contains("publish")) score += 12;
            if (n.contains("create_post") || n.contains("createpost")) score += 12;
            if (n.contains("schedule")) score += scheduleMode ? 14 : -4;
            if (n.contains("post")) score += 8;
            if (n.contains("upload_video") || n.contains("uploadvideo")) score += 10;
            if (n.contains("reel")) score += 6;
            if (n.contains("send")) score += 4;
            if (n.contains("create")) score += 4;
            if (desc.contains("publish")) score += 3;
            if (desc.contains("schedule")) score += scheduleMode ? 3 : 0;
            JSONObject props = schemaProps(t);
            if (hasAnyProp(props, TIME_PROPS)) score += scheduleMode ? 8 : 1;
            if (hasAnyProp(props, "caption", "content", "text", "message", "title")) score += 4;
            if (platformHint != null && n.contains(platformHint.toLowerCase(Locale.US))) score += 6;
            if (score > bestScore) { bestScore = score; best = t; }
        }
        return bestScore >= 8 ? best : null;
    }

    private java.util.List<JSONObject> findUploadTools(JSONArray tools) {
        java.util.List<JSONObject> scored = new ArrayList<JSONObject>();
        java.util.List<Integer> scores = new ArrayList<Integer>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            String name = t.optString("name", "");
            String n = name.toLowerCase(Locale.US);
            if (Tools.isReadTool(name)) continue;
            if (!containsAny(n, "upload", "media", "presign", "presigned")) continue;
            if (containsAny(n, "delete", "list", "get", "publish", "post")) continue;
            // create_upload returns a web page for a person, not an upload
            // endpoint: PUTting bytes there is what produced the 405.
            if (n.equals("create_upload") || n.contains("upload_link")
                    || n.contains("upload_page")) continue;
            int score = 0;
            if (n.equals("create_media")) score += 20;
            if (n.contains("upload")) score += 10;
            if (n.contains("presign")) score += 8;
            if (n.contains("media")) score += 5;
            JSONObject props = schemaProps(t);
            if (hasAnyProp(props, BASE64_PROPS)) score += 6;
            if (hasAnyProp(props, "filename", "file_name", "name", "content_type",
                    "mime_type", "file_type", "size", "file_size")) score += 4;
            if (score >= 10) { scored.add(t); scores.add(score); }
        }
        // sort desc by score (small list, bubble sort)
        for (int a = 0; a < scored.size(); a++) {
            for (int b = a + 1; b < scored.size(); b++) {
                if (scores.get(b) > scores.get(a)) {
                    JSONObject tt = scored.get(a); scored.set(a, scored.get(b)); scored.set(b, tt);
                    Integer ss = scores.get(a); scores.set(a, scores.get(b)); scores.set(b, ss);
                }
            }
        }
        return scored;
    }

    private static boolean containsAny(String s, String... parts) {
        for (String p : parts) if (s.contains(p)) return true;
        return false;
    }

    // ---------- media handling ----------
    private byte[] readMediaBytes(JSONObject post) throws Exception {
        String uriStr = post.optString("media_uri", "");
        if (uriStr.isEmpty()) return null;
        long size = post.optLong("media_size", 0);
        if (size > MAX_BASE64_BYTES) {
            throw new MediaUnsupportedException(
                    "ফাইলটা অনেক বড় (" + (size / (1024 * 1024)) + " MB) — "
                    + "MCP দিয়ে পাঠাতে 25 MB-এর নিচে রাখুন।");
        }
        InputStream in = context.getContentResolver().openInputStream(Uri.parse(uriStr));
        if (in == null) throw new Exception("মিডিয়া ফাইলটা পড়া গেল না");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) {
            checkCancelled();
            out.write(buf, 0, r);
            reportMedia(out.size(), size > 0 ? size : mediaTotalBytes);
            if (out.size() > MAX_BASE64_BYTES) {
                in.close();
                throw new MediaUnsupportedException(
                        "ফাইলটা অনেক বড় — MCP দিয়ে পাঠাতে 25 MB-এর নিচে রাখুন।");
            }
        }
        in.close();
        return out.toByteArray();
    }

    private String mediaMime(JSONObject post) {
        String mime = post.optString("media_mime", "");
        if (!mime.isEmpty()) return mime;
        try {
            String t = context.getContentResolver()
                    .getType(Uri.parse(post.optString("media_uri", "")));
            if (t != null && !t.isEmpty()) return t;
        } catch (Exception ignored) {}
        return "video".equals(post.optString("media_type")) ? "video/mp4" : "image/jpeg";
    }

    private String mediaFileName(JSONObject post) {
        String name = post.optString("media_name", "");
        if (!name.isEmpty()) return name;
        return "video".equals(post.optString("media_type")) ? "video.mp4" : "photo.jpg";
    }

    /** Finds first http(s) URL in a JSON payload (recursive). */
    private String findUrl(Object node, String... preferredKeys) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (String k : preferredKeys) {
                String v = o.optString(k, "");
                if (v.startsWith("http://") || v.startsWith("https://")) return v;
            }
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String found = findUrl(o.opt(keys.next()), preferredKeys);
                if (found != null) return found;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String found = findUrl(a.opt(i), preferredKeys);
                if (found != null) return found;
            }
        } else if (node instanceof String) {
            Matcher m = Pattern.compile("https?://[^\\s\"']+").matcher((String) node);
            if (m.find()) return m.group();
        }
        return null;
    }

    private String findId(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String[] keys = {"media_id", "file_id", "upload_id", "id"};
            for (String k : keys) {
                Object v = o.opt(k);
                if (v instanceof String && !((String) v).isEmpty()
                        && !((String) v).startsWith("http")) return (String) v;
                if (v instanceof Number) return String.valueOf(v);
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String found = findId(o.opt(it.next()));
                if (found != null) return found;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String found = findId(a.opt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private Object payloadOf(JSONObject mcpResult) {
        if (mcpResult == null) return null;
        JSONObject structured = mcpResult.optJSONObject("structuredContent");
        if (structured != null) return structured;
        JSONArray content = mcpResult.optJSONArray("content");
        if (content != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject part = content.optJSONObject(i);
                if (part != null) sb.append(part.optString("text", ""));
            }
            String text = sb.toString().trim();
            if (!text.isEmpty()) {
                try { return new JSONObject(text); } catch (Exception ignored) {}
                try { return new JSONArray(text); } catch (Exception ignored) {}
                return text;
            }
        }
        return mcpResult;
    }

    /** Short human message only: never raw JSON / requestId. */
    public static String humanError(String raw) {
        if (raw == null) return "Publish হয়নি, আবার চেষ্টা করুন";
        String m = raw;
        // pull "message":"..." out of embedded JSON if present
        java.util.regex.Matcher mm = Pattern.compile(
                "\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(m);
        if (mm.find()) m = mm.group(1).replace("\\\"", "\"");
        String low = m.toLowerCase(Locale.US);
        if (low.contains("profileid") || low.contains("targets")
                || low.contains("accountid") || low.contains("no account")
                || low.contains("not connected")) {
            return "Channel connect করা নেই — Rizamo-তে channel যোগ করুন";
        }
        if (low.contains("405") || low.contains("media upload")) {
            return "Media upload হয়নি — server ফাইলটা নেয়নি";
        }
        if (low.contains("unauthorized") || low.contains("401")
                || low.contains("403") || low.contains("token")) {
            return "MCP login মেয়াদ শেষ — Settings থেকে আবার Connect করুন";
        }
        // strip json braces / ids / tool prefixes
        m = m.replaceAll("\\{[^}]*\\}", " ").replaceAll("req_[A-Za-z0-9]+", " ")
             .replaceAll("^[A-Za-z_]+ error:\\s*", "").trim();
        if (m.length() > 140) m = m.substring(0, 140).trim() + "…";
        if (m.isEmpty() || m.startsWith("{") || m.startsWith("[")) {
            return "Publish হয়নি, আবার চেষ্টা করুন";
        }
        return m;
    }

    private void checkToolError(JSONObject result, String toolName) throws Exception {
        if (result != null && result.optBoolean("isError", false)) {
            Object payload = payloadOf(result);
            throw new Exception(humanError(payload == null ? "" : String.valueOf(payload)));
        }
    }

    // Nested lookup helpers (presign payloads are often wrapped).
    private String findNestedString(Object node, String... keys) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (String k : keys) {
                String v = o.optString(k, "");
                if (!v.isEmpty()) return v;
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String f = findNestedString(o.opt(it.next()), keys);
                if (f != null) return f;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String f = findNestedString(a.opt(i), keys);
                if (f != null) return f;
            }
        }
        return null;
    }

    private JSONObject findNestedObject(Object node, String... keys) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            for (String k : keys) {
                JSONObject v = o.optJSONObject(k);
                if (v != null) return v;
            }
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                JSONObject f = findNestedObject(o.opt(it.next()), keys);
                if (f != null) return f;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                JSONObject f = findNestedObject(a.opt(i), keys);
                if (f != null) return f;
            }
        }
        return null;
    }

    /**
     * Tries every upload tool / method variant (v3.3, 405 fix).
     * Order per tool: base64 arg -> presigned URL with server method,
     * on 405/400/403 retry alternate raw method, then POST multipart
     * (with server form fields if given). A failing tool never aborts:
     * next tool is tried, then caller falls back to inline base64 in
     * the publish tool, then caption-only. Returns {url,id} or null.
     */

    // ---------- Rizamo create_media exact flow (v3.5, docs.rizamo.com/media) ----------
    // POST create_media {contentType, size(exact bytes), profileId,
    // idempotencyKey} -> {media:{id,status:uploading}, upload:{parts:
    // [{url,method:PUT,headers:{"content-type":...},size}], complete,
    // expiresAt}}. PUT each part's exact bytes in order with its headers
    // and Content-Length (411 without, 415 wrong type, 413 over declared
    // size, 400 wrong part size). <=64MB one part, complete=null; larger
    // 64MB parts then POST complete.url. Only "ready" media can post.
    // Supported types only: jpeg/png/webp/mp4/quicktime/pdf, up to 4GB.
    private String sniffContentType(JSONObject post) throws Exception {
        String uriStr = post.optString("media_uri", "");
        byte[] head = new byte[16];
        int n = 0;
        InputStream in = context.getContentResolver().openInputStream(Uri.parse(uriStr));
        if (in == null) throw new Exception("মিডিয়া ফাইলটা পড়া গেল না");
        while (n < head.length) {
            int r = in.read(head, n, head.length - n);
            if (r <= 0) break;
            n += r;
        }
        in.close();
        if (n >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8)
            return "image/jpeg";
        if (n >= 8 && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N')
            return "image/png";
        if (n >= 12 && head[0] == 'R' && head[1] == 'I' && head[8] == 'W' && head[9] == 'E')
            return "image/webp";
        if (n >= 4 && head[0] == '%' && head[1] == 'P' && head[2] == 'D')
            return "application/pdf";
        if (n >= 12 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
            String brand = new String(head, 8, 4, "US-ASCII");
            if (brand.startsWith("qt")) return "video/quicktime";
            return "video/mp4";
        }
        String mime = mediaMime(post).toLowerCase(Locale.US);
        if (mime.equals("image/jpg") || mime.equals("image/pjpeg")) return "image/jpeg";
        if (mime.equals("image/jpeg") || mime.equals("image/png")
                || mime.equals("image/webp") || mime.equals("video/mp4")
                || mime.equals("video/quicktime") || mime.equals("application/pdf"))
            return mime;
        throw new MediaUnsupportedException(
                "এই ফাইল টাইপ (" + mime + ") Rizamo নেয় না — JPG/PNG/WebP ছবি বা MP4 ভিডিও দিন।");
    }

    private long exactMediaSize(JSONObject post) throws Exception {
        String uriStr = post.optString("media_uri", "");
        InputStream in = context.getContentResolver().openInputStream(Uri.parse(uriStr));
        if (in == null) throw new Exception("মিডিয়া ফাইলটা পড়া গেল না");
        long total = 0;
        byte[] buf = new byte[262144];
        int r;
        while ((r = in.read(buf)) > 0) { checkCancelled(); total += r; }
        in.close();
        mediaTotalBytes = total;
        return total;
    }

    /** PUT/POST one exact slice of the media file; returns response body. */
    private String uploadFileSlice(String url, String method, JSONObject post,
                                   long offset, long length,
                                   JSONObject headers) throws Exception {
        checkCancelled();
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        activeConn = conn;
        conn.setRequestMethod(method);
        conn.setDoOutput(true);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(600000);
        applyHeaders(conn, headers, false);
        conn.setFixedLengthStreamingMode(length);
        OutputStream os = conn.getOutputStream();
        if (length > 0) {
            InputStream in = context.getContentResolver().openInputStream(
                    Uri.parse(post.optString("media_uri", "")));
            if (in == null) throw new Exception("মিডিয়া ফাইলটা পড়া গেল না");
            long skipped = 0;
            while (skipped < offset) {
                long sk = in.skip(offset - skipped);
                if (sk <= 0) { if (in.read() < 0) break; sk = 1; }
                skipped += sk;
            }
            byte[] buf = new byte[262144];
            long remaining = length;
            while (remaining > 0) {
                checkCancelled();
                int r = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (r <= 0) break;
                os.write(buf, 0, r);
                remaining -= r;
                reportMedia(offset + (length - remaining), mediaTotalBytes);
            }
            in.close();
            if (remaining > 0)
                throw new Exception("ফাইলটা ছোট হয়ে গেছে — আবার বেছে নিন");
        }
        os.close();
        int code = conn.getResponseCode();
        String body = "";
        try {
            InputStream rs = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (rs != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192]; int rr;
                while ((rr = rs.read(b)) > 0 && bo.size() < 65536) bo.write(b, 0, rr);
                body = bo.toString("UTF-8");
                rs.close();
            }
        } catch (Exception ignored) {}
        conn.disconnect();
        if (activeConn == conn) activeConn = null;
        checkCancelled();
        DebugLog.log(context, method + " part offset=" + offset + " len=" + length
                + " -> HTTP " + code + " " + body);
        if (code >= 400)
            throw new Exception("Upload HTTP " + code + ": " + humanError(body));
        return body;
    }

    private String[] rizamoCreateMedia(McpClient client, JSONArray tools,
                                       JSONObject post) throws Exception {
        report(18);
        String contentType = sniffContentType(post);
        long size = exactMediaSize(post);
        if (size <= 0) throw new Exception("মিডিয়া ফাইলটা খালি");
        JSONObject args = new JSONObject();
        args.put("contentType", contentType);
        args.put("size", size);
        if (!resolvedProfileId.isEmpty()) args.put("profileId", resolvedProfileId);
        args.put("idempotencyKey", java.util.UUID.randomUUID().toString());
        DebugLog.log(context, "create_media args=" + args
                + " name=" + mediaFileName(post));
        JSONObject result = client.callTool("create_media", args);
        checkToolError(result, "create_media");
        Object payload = payloadOf(result);
        DebugLog.log(context, "create_media response=" + payload);
        JSONObject root = payload instanceof JSONObject ? (JSONObject) payload : null;
        JSONObject media = root == null ? null : root.optJSONObject("media");
        JSONObject upload = root == null ? null : root.optJSONObject("upload");
        String mediaId = media == null ? "" : media.optString("id", "");
        if (mediaId.isEmpty())
            throw new Exception("create_media media id দেয়নি");
        if (upload == null) {
            // Already ready (url import style) — verify below.
            DebugLog.log(context, "create_media upload=null status="
                    + (media == null ? "?" : media.optString("status")));
        } else {
            JSONArray parts = upload.optJSONArray("parts");
            if (parts == null || parts.length() == 0)
                throw new Exception("create_media upload parts দেয়নি");
            long offset = 0;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                String url = part.optString("url", "");
                String method = part.optString("method", "PUT")
                        .toUpperCase(Locale.US);
                long len = part.optLong("size", -1);
                if (len < 0) len = (parts.length() == 1) ? size : -1;
                if (url.isEmpty() || len < 0)
                    throw new Exception("Upload part " + (i + 1) + " অসম্পূর্ণ");
                uploadFileSlice(url, method, post, offset, len,
                        part.optJSONObject("headers"));
                offset += len;
            }
            if (offset != size)
                DebugLog.log(context, "WARN parts total " + offset + " != size " + size);
            JSONObject complete = upload.optJSONObject("complete");
            if (complete != null && !complete.optString("url", "").isEmpty()) {
                String cm = complete.optString("method", "POST")
                        .toUpperCase(Locale.US);
                uploadFileSlice(complete.optString("url"), cm, post, 0, 0,
                        complete.optJSONObject("headers"));
            }
        }
        // Verify ready via get_media when available.
        if (toolByName(tools, "get_media") != null) {
            for (int attempt = 0; attempt < 6; attempt++) {
                try {
                    JSONObject ga = new JSONObject();
                    ga.put("id", mediaId);
                    JSONObject gr = client.callTool("get_media", ga);
                    Object gp = payloadOf(gr);
                    DebugLog.log(context, "get_media " + mediaId + " -> " + gp);
                    String status = "";
                    if (gp instanceof JSONObject) {
                        JSONObject g = (JSONObject) gp;
                        JSONObject gm = g.optJSONObject("media");
                        status = gm != null ? gm.optString("status", "")
                                : g.optString("status", "");
                    }
                    if ("ready".equals(status)) break;
                    if ("failed".equals(status))
                        throw new Exception("Rizamo ফাইলটা পড়তে পারেনি (failed)");
                    if (attempt < 5) Thread.sleep(2000);
                } catch (Exception e) {
                    if (e.getMessage() != null && e.getMessage().contains("failed"))
                        throw e;
                    DebugLog.log(context, "get_media check error: " + e.getMessage());
                    break;
                }
            }
        }
        report(82);
        DebugLog.log(context, "media ready id=" + mediaId);
        return new String[]{null, mediaId};
    }

    private String[] tryUploadMedia(McpClient client, JSONArray tools,
                                    JSONObject post) throws Exception {
        lastMediaError = "";
        if (toolByName(tools, "create_media") != null) {
            try {
                return rizamoCreateMedia(client, tools, post);
            } catch (CancelledException e) {
                throw e;
            } catch (Exception e) {
                lastMediaError = e.getMessage() == null ? "" : e.getMessage();
                DebugLog.log(context, "create_media FAILED: " + lastMediaError);
                if (e instanceof MediaUnsupportedException) throw (MediaUnsupportedException) e;
            }
        }
        java.util.List<JSONObject> uploadTools = findUploadTools(tools);
        for (JSONObject uploadTool : uploadTools) {
            if ("create_media".equals(uploadTool.optString("name"))) continue;
            try {
                String[] r = tryOneUploadTool(client, uploadTool, post);
                if (r != null && (r[0] != null || r[1] != null)) return r;
            } catch (CancelledException e) {
                throw e;
            } catch (Exception e) {
                DebugLog.log(context, "upload tool " + uploadTool.optString("name")
                        + " FAILED: " + e.getMessage());
                if (lastMediaError.isEmpty() && e.getMessage() != null)
                    lastMediaError = e.getMessage();
            }
        }
        return null;
    }

    private String[] tryOneUploadTool(McpClient client, JSONObject uploadTool,
                                      JSONObject post) throws Exception {
        String toolName = uploadTool.optString("name");
        JSONObject props = schemaProps(uploadTool);
        String fileName = mediaFileName(post);
        String mime = mediaMime(post);
        boolean wantsBase64 = hasAnyProp(props, BASE64_PROPS);
        byte[] bytes = null;

        JSONObject args = new JSONObject();
        if (props == null || wantsBase64) {
            bytes = readMediaBytes(post);
            if (bytes == null) return null;
            String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
            if (props == null) {
                args.put("file_base64", b64);
            } else {
                for (String k : BASE64_PROPS) {
                    if (props.has(k)) { args.put(k, b64); break; }
                }
            }
        }
        putIfProp(args, props, fileName, "filename", "file_name", "name");
        putIfProp(args, props, mime, "contentType", "content_type", "mime_type", "file_type");
        long size = post.optLong("media_size", 0);
        if (size > 0 && props != null) {
            for (String k : new String[]{"size", "file_size", "content_length"}) {
                if (props.has(k)) args.put(k, size);
            }
        }
        putIfProp(args, props, "video".equals(post.optString("media_type"))
                ? "video" : "image", "media_type", "kind");
        // Some presign tools require an explicit method/purpose arg.
        putIfProp(args, props, "PUT", "method", "http_method");
        putIfProp(args, props, "post", "purpose", "usage", "folder");
        if (!resolvedProfileId.isEmpty()) {
            putIfProp(args, props, resolvedProfileId, "profileId", "profile_id");
        }
        if (props != null && props.has("idempotencyKey")) {
            args.put("idempotencyKey", "chatm-media-" + System.currentTimeMillis());
        }

        JSONObject result = client.callTool(toolName, args);
        checkToolError(result, toolName);
        Object payload = payloadOf(result);

        String uploadUrl = findUrl(payload, "upload_url", "uploadUrl",
                "presigned_url", "presignedUrl", "signed_url", "put_url",
                "post_url", "upload_endpoint");
        String publicUrl = findUrl(payload, "public_url", "publicUrl",
                "file_url", "fileUrl", "media_url", "mediaUrl", "cdn_url");
        // Presign-only tools often return just {"url": "..."} = upload URL.
        if (uploadUrl == null && !wantsBase64) {
            String any = findUrl(payload, "url");
            if (any != null) uploadUrl = any;
        }
        if (uploadUrl != null && !wantsBase64) {
            if (bytes == null) bytes = readMediaBytes(post);
            if (bytes == null) return null;
            String method = findNestedString(payload, "method", "http_method",
                    "upload_method");
            method = method == null ? "" : method.toUpperCase(Locale.US);
            JSONObject headers = findNestedObject(payload, "headers",
                    "upload_headers", "required_headers");
            JSONObject fields = findNestedObject(payload, "fields",
                    "form_fields", "formFields", "form_data", "post_fields");
            uploadBytesRobust(uploadUrl, method, bytes, mime, fileName,
                    headers, fields);
            if (publicUrl == null || publicUrl.equals(uploadUrl)) {
                String key = findNestedString(payload, "key", "object_key",
                        "path", "file_key");
                int q = uploadUrl.indexOf('?');
                publicUrl = q > 0 ? uploadUrl.substring(0, q) : uploadUrl;
                if (key != null && !publicUrl.endsWith(key)) {
                    // keep stripped presigned base; server id below preferred
                }
            }
        }
        // Rizamo create_media: {media:{id:med_...}, upload:{parts:[{url,
        // method,headers,...}], complete:{url,method}}} — PUT bytes to each
        // part in order, then POST complete. This replaces the old flow
        // that PUT to a create_upload page URL and got 405.
        JSONObject uploadObj = findNestedObject(payload, "upload");
        JSONArray parts = uploadObj == null ? null : uploadObj.optJSONArray("parts");
        if (parts != null && parts.length() > 0 && !wantsBase64) {
            if (bytes == null) bytes = readMediaBytes(post);
            if (bytes == null) return null;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part == null) continue;
                String partUrl = part.optString("url", "");
                if (partUrl.isEmpty()) continue;
                String partMethod = part.optString("method", "PUT")
                        .toUpperCase(Locale.US);
                JSONObject partHeaders = part.optJSONObject("headers");
                long off = part.optLong("offset", part.optLong("start", -1));
                long len = part.optLong("length", part.optLong("size", -1));
                byte[] chunk = bytes;
                if (off >= 0 && len > 0 && off < bytes.length) {
                    int end = (int) Math.min(bytes.length, off + len);
                    chunk = java.util.Arrays.copyOfRange(bytes, (int) off, end);
                } else if (parts.length() > 1 && len <= 0) {
                    int per = (int) Math.ceil(bytes.length / (double) parts.length());
                    int start = Math.min(bytes.length, i * per);
                    int end = Math.min(bytes.length, start + per);
                    chunk = java.util.Arrays.copyOfRange(bytes, start, end);
                }
                uploadBytesRobust(partUrl, partMethod, chunk, mime, fileName,
                        partHeaders, null);
            }
            JSONObject complete = uploadObj.optJSONObject("complete");
            if (complete != null && !complete.optString("url", "").isEmpty()) {
                String cm = complete.optString("method", "POST")
                        .toUpperCase(Locale.US);
                try {
                    uploadRaw(complete.optString("url"), cm, new byte[0],
                            "application/json", complete.optJSONObject("headers"));
                } catch (Exception e) {
                    // complete may want a JSON body; retry with {}
                    uploadRaw(complete.optString("url"), cm,
                            "{}".getBytes("UTF-8"), "application/json",
                            complete.optJSONObject("headers"));
                }
            }
        }
        String id = null;
        JSONObject mediaObj = findNestedObject(payload, "media");
        if (mediaObj != null && !mediaObj.optString("id", "").isEmpty()) {
            id = mediaObj.optString("id");
        }
        if (id == null) id = findId(payload);
        if (publicUrl == null && id == null) return null;
        return new String[]{publicUrl, id};
    }

    /**
     * Uploads bytes trying, in order: server-specified method, alternate
     * raw method (405 fix), POST multipart with form fields, POST raw.
     * Only throws if every variant is rejected.
     */
    private void uploadBytesRobust(String url, String method, byte[] bytes,
                                   String mime, String fileName,
                                   JSONObject headers, JSONObject fields)
            throws Exception {
        java.util.List<String> attempts = new ArrayList<String>();
        if ("POST".equals(method)) { attempts.add("POST_RAW"); attempts.add("PUT_RAW"); }
        else if ("PUT".equals(method)) { attempts.add("PUT_RAW"); attempts.add("POST_RAW"); }
        else { attempts.add("PUT_RAW"); attempts.add("POST_RAW"); }
        attempts.add("POST_MULTIPART");
        if (!attempts.contains("POST_RAW")) attempts.add("POST_RAW");
        Exception last = null;
        for (String attempt : attempts) {
            try {
                if ("POST_MULTIPART".equals(attempt)) {
                    uploadMultipart(url, bytes, mime, fileName, headers, fields);
                } else {
                    uploadRaw(url, attempt.startsWith("POST") ? "POST" : "PUT",
                            bytes, mime, headers);
                }
                return; // success
            } catch (CancelledException e) {
                throw e;
            } catch (Exception e) {
                last = e; // e.g. 405 -> try next method
            }
        }
        throw last != null ? last : new Exception("Media upload failed");
    }

    private void applyHeaders(HttpURLConnection conn, JSONObject headers,
                              boolean skipContentType) {
        if (headers == null) return;
        Iterator<String> keys = headers.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (skipContentType && "content-type".equalsIgnoreCase(k)) continue;
            if ("host".equalsIgnoreCase(k) || "content-length".equalsIgnoreCase(k)) continue;
            try { conn.setRequestProperty(k, headers.optString(k)); }
            catch (Exception ignored) {}
        }
    }

    private void uploadRaw(String url, String method, byte[] bytes,
                           String mime, JSONObject headers) throws Exception {
        checkCancelled();
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        activeConn = conn;
        conn.setRequestMethod(method);
        conn.setDoOutput(true);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(180000);
        conn.setRequestProperty("Content-Type", mime);
        applyHeaders(conn, headers, false);
        conn.setFixedLengthStreamingMode(bytes.length);
        OutputStream os = conn.getOutputStream();
        int written = 0;
        while (written < bytes.length) {
            checkCancelled();
            int n = Math.min(262144, bytes.length - written);
            os.write(bytes, written, n);
            written += n;
            reportMedia(written, bytes.length);
        }
        os.close();
        int code = conn.getResponseCode();
        String body = "";
        try {
            InputStream rs = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (rs != null) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192]; int rr;
                while ((rr = rs.read(b)) > 0 && bo.size() < 65536) bo.write(b, 0, rr);
                body = bo.toString("UTF-8");
                rs.close();
            }
        } catch (Exception ignored) {}
        conn.disconnect();
        if (activeConn == conn) activeConn = null;
        checkCancelled();
        DebugLog.log(context, method + " " + url + " -> HTTP " + code + " " + body);
        if (code >= 400)
            throw new Exception("Upload HTTP " + code + ": " + humanError(body));
    }

    private void uploadMultipart(String url, byte[] bytes, String mime,
                                 String fileName, JSONObject headers,
                                 JSONObject fields) throws Exception {
        checkCancelled();
        String boundary = "ChatM" + System.currentTimeMillis();
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        activeConn = conn;
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(180000);
        conn.setRequestProperty("Content-Type",
                "multipart/form-data; boundary=" + boundary);
        applyHeaders(conn, headers, true);
        OutputStream os = conn.getOutputStream();
        if (fields != null) {
            Iterator<String> keys = fields.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                        + k + "\"\r\n\r\n" + fields.optString(k) + "\r\n")
                        .getBytes("UTF-8"));
            }
        }
        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + fileName + "\"\r\nContent-Type: " + mime + "\r\n\r\n")
                .getBytes("UTF-8"));
        int written = 0;
        while (written < bytes.length) {
            checkCancelled();
            int n = Math.min(262144, bytes.length - written);
            os.write(bytes, written, n);
            written += n;
            reportMedia(written, bytes.length);
        }
        os.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));
        os.close();
        int code = conn.getResponseCode();
        conn.disconnect();
        if (activeConn == conn) activeConn = null;
        checkCancelled();
        if (code >= 400) throw new Exception("Media upload failed (" + code + ")");
    }

    private void putIfProp(JSONObject args, JSONObject props, String value,
                           String... keys) throws Exception {
        if (value == null || value.isEmpty()) return;
        if (props == null) { args.put(keys[0], value); return; }
        for (String k : keys) {
            if (props.has(k)) { args.put(k, value); return; }
        }
    }

    // ---------- arg mapping ----------
    private List<String> extractHashtags(String text) {
        List<String> tags = new ArrayList<String>();
        if (text == null) return tags;
        Matcher m = Pattern.compile("#[\\p{L}\\p{N}_]+").matcher(text);
        while (m.find()) tags.add(m.group());
        return tags;
    }

    private String isoTime(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(ms));
    }


    // ---------- profile / account discovery (Rizamo profileId+targets) ----------
    private static String normalizePlatformName(String raw) {
        if (raw == null) return null;
        String r = raw.trim().toLowerCase(Locale.US);
        if (r.contains("messenger")) return "Messenger";
        if (r.contains("facebook")) return "Facebook";
        if (r.contains("youtube")) return "YouTube";
        if (r.contains("instagram")) return "Instagram";
        if (r.contains("tiktok")) return "TikTok";
        if (r.contains("telegram")) return "Telegram";
        if (r.equals("x") || r.contains("twitter")) return "X";
        return null;
    }

    private void collectAccounts(Object node, String profileHint, JSONArray out) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectAccounts(a.opt(i), profileHint, out);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String id = "";
        for (String k : new String[]{"accountId", "id", "account_id",
                "channelId", "connectionId"}) {
            String v = o.optString(k, "");
            if (!v.isEmpty()) { id = v; break; }
        }
        String platform = null;
        for (String k : new String[]{"network", "platform", "provider",
                "type", "channel_type", "service", "kind"}) {
            platform = normalizePlatformName(o.optString(k, ""));
            if (platform != null) break;
        }
        String profileId = o.optString("profileId", o.optString("profile_id", ""));
        JSONObject profObj = o.optJSONObject("profile");
        if (profileId.isEmpty() && profObj != null) profileId = profObj.optString("id", "");
        if (profileId.isEmpty() && profileHint != null) profileId = profileHint;
        String name = "";
        for (String k : new String[]{"name", "handle", "username", "title",
                "displayName", "page_name", "channel_name"}) {
            String v = o.optString(k, "");
            if (!v.isEmpty()) { name = v; break; }
        }
        if (platform != null && !id.isEmpty()) {
            boolean dup = false;
            for (int i = 0; i < out.length(); i++) {
                if (id.equals(out.optJSONObject(i).optString("id"))) { dup = true; break; }
            }
            if (!dup) {
                try {
                    JSONObject ch = new JSONObject();
                    ch.put("platform", platform);
                    ch.put("name", name);
                    ch.put("id", id);
                    if (!profileId.isEmpty()) ch.put("profileId", profileId);
                    out.put(ch);
                } catch (Exception ignored) {}
            }
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            Object child = o.opt(keys.next());
            if (child instanceof JSONObject || child instanceof JSONArray) {
                collectAccounts(child, profileHint, out);
            }
        }
    }

    private JSONObject accountForPlatform(String platform) {
        for (int i = 0; i < resolvedAccounts.length(); i++) {
            JSONObject ch = resolvedAccounts.optJSONObject(i);
            if (ch != null && platform.equalsIgnoreCase(ch.optString("platform"))
                    && !ch.optString("id").isEmpty()) return ch;
        }
        JSONObject cached = channelForPlatform(platform);
        if (cached != null && !cached.optString("id").isEmpty()) return cached;
        return null;
    }

    /**
     * Finds profileId (prof_...) and account ids (acc_...) for the chosen
     * platforms via list_profiles + list_accounts, caches them. Called
     * before every publish/schedule so create_post never gets undefined
     * profileId/targets again.
     */
    private void discoverProfileAndAccounts(McpClient client, JSONArray tools,
                                            List<String> platforms) {
        resolvedProfileId = prefs.getString("rizamo_profile_id", "");
        resolvedAccounts = new JSONArray();
        try {
            List<String> profileIds = new ArrayList<String>();
            JSONObject listProfiles = toolByName(tools, "list_profiles");
            if (listProfiles == null) listProfiles = toolByName(tools, "get_profiles");
            if (listProfiles != null) {
                JSONObject res = client.callTool(listProfiles.optString("name"),
                        new JSONObject());
                Object payload = payloadOf(res);
                collectProfileIds(payload, profileIds);
            }
            if (!resolvedProfileId.isEmpty() && !profileIds.contains(resolvedProfileId)) {
                profileIds.add(0, resolvedProfileId);
            }
            JSONObject listAccounts = toolByName(tools, "list_accounts");
            if (listAccounts == null) listAccounts = toolByName(tools, "list_channels");
            if (listAccounts != null) {
                JSONObject aprops = schemaProps(listAccounts);
                if (profileIds.isEmpty() || aprops == null || !aprops.has("profileId")) {
                    JSONObject res = client.callTool(listAccounts.optString("name"),
                            new JSONObject());
                    collectAccounts(payloadOf(res), null, resolvedAccounts);
                } else {
                    for (String pid : profileIds) {
                        try {
                            JSONObject a = new JSONObject();
                            a.put("profileId", pid);
                            JSONObject res = client.callTool(
                                    listAccounts.optString("name"), a);
                            collectAccounts(payloadOf(res), pid, resolvedAccounts);
                        } catch (Exception ignored) {}
                    }
                }
            }
        } catch (Exception ignored) {}
        // Pick the profile that owns a matching account; else first profile.
        String chosen = "";
        for (String p : platforms) {
            JSONObject acc = accountForPlatform(p);
            if (acc != null && !acc.optString("profileId", "").isEmpty()) {
                chosen = acc.optString("profileId");
                break;
            }
        }
        if (chosen.isEmpty() && resolvedAccounts.length() > 0) {
            chosen = resolvedAccounts.optJSONObject(0).optString("profileId", "");
        }
        if (!chosen.isEmpty()) resolvedProfileId = chosen;
        if (resolvedAccounts.length() > 0) {
            prefs.edit()
                    .putString("mcp_channels_json", resolvedAccounts.toString())
                    .putString("rizamo_profile_id", resolvedProfileId)
                    .apply();
        } else if (!resolvedProfileId.isEmpty()) {
            prefs.edit().putString("rizamo_profile_id", resolvedProfileId).apply();
        }
    }

    private void collectProfileIds(Object node, List<String> out) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectProfileIds(a.opt(i), out);
            return;
        }
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String id = o.optString("id", "");
            if (id.startsWith("prof_") && !out.contains(id)) out.add(id);
            String pid = o.optString("profileId", "");
            if (pid.startsWith("prof_") && !out.contains(pid)) out.add(pid);
            Iterator<String> keys = o.keys();
            while (keys.hasNext()) collectProfileIds(o.opt(keys.next()), out);
        } else if (node instanceof String) {
            Matcher m = Pattern.compile("prof_[A-Za-z0-9_\\-]+").matcher((String) node);
            while (m.find()) if (!out.contains(m.group())) out.add(m.group());
        }
    }

    private JSONObject buildArgs(JSONObject tool, JSONObject post,
                                 List<String> platforms, boolean scheduleMode,
                                 String mediaUrl, String mediaId,
                                 byte[] inlineBase64) throws Exception {
        JSONObject props = schemaProps(tool);
        JSONObject args = new JSONObject();
        String caption = post.optString("caption", "").trim();
        String title = post.optString("title", "").trim();
        String description = post.optString("description", "").trim();
        boolean youtube = platforms.contains("YouTube");
        if (title.isEmpty() && youtube) {
            title = caption.split("\n")[0];
            if (title.length() > 100) title = title.substring(0, 100);
        }
        String fullText = caption;
        if (youtube && !description.isEmpty()) fullText = description;
        List<String> tags = extractHashtags(caption + "\n" + description);

        if (props == null) {
            // No schema: send a generous generic payload.
            args.put("caption", caption);
            args.put("content", fullText);
            args.put("text", fullText);
            args.put("message", fullText);
            if (!title.isEmpty()) args.put("title", title);
            if (!description.isEmpty()) args.put("description", description);
            JSONArray plats = new JSONArray();
            for (String p : platforms) plats.put(p.toLowerCase(Locale.US));
            args.put("platforms", plats);
            if (platforms.size() == 1) {
                args.put("platform", platforms.get(0).toLowerCase(Locale.US));
                JSONObject ch = channelForPlatform(platforms.get(0));
                if (ch != null && !ch.optString("id").isEmpty()) {
                    args.put("channel_id", ch.optString("id"));
                    args.put("account_id", ch.optString("id"));
                    args.put("connection_id", ch.optString("id"));
                }
            }
            if (mediaUrl != null) {
                args.put("media_url", mediaUrl);
                args.put("media_urls", new JSONArray().put(mediaUrl));
            }
            if (mediaId != null) args.put("media_id", mediaId);
            if (inlineBase64 != null) {
                String b64 = Base64.encodeToString(inlineBase64, Base64.NO_WRAP);
                args.put("media_base64", b64);
                args.put("file_base64", b64);
                args.put("filename", mediaFileName(post));
                args.put("content_type", mediaMime(post));
            }
            if (scheduleMode) args.put("scheduled_at", isoTime(post.optLong("time")));
            return args;
        }

        // Schema-aware mapping: only known properties.
        putIfProp(args, props, title, "title");
        putIfProp(args, props, description.isEmpty() ? caption : description,
                "description", "desc");
        // Caption-like fields: YouTube title is separate, description holds
        // hashtags; other platforms get caption (+hashtags already inside).
        putIfProp(args, props, caption, "caption");
        putIfProp(args, props, fullText, "content", "text", "message", "body", "post_text");
        if (!tags.isEmpty()) {
            for (String k : new String[]{"hashtags", "tags", "hash_tags"}) {
                if (!props.has(k)) continue;
                if ("array".equals(propType(props, k))) {
                    JSONArray a = new JSONArray();
                    for (String t : tags) a.put(t);
                    args.put(k, a);
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (String t : tags) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(t);
                    }
                    args.put(k, sb.toString());
                }
            }
        }
        // Rizamo create_post required: profileId + targets[{accountId,...}]
        if (props.has("profileId") && !resolvedProfileId.isEmpty()) {
            args.put("profileId", resolvedProfileId);
        }
        if (props.has("profile_id") && !resolvedProfileId.isEmpty()) {
            args.put("profile_id", resolvedProfileId);
        }
        if (props.has("targets")) {
            JSONObject targetsProp = props.optJSONObject("targets");
            JSONObject items = targetsProp == null ? null
                    : targetsProp.optJSONObject("items");
            JSONObject itemProps = items == null ? null
                    : items.optJSONObject("properties");
            String itemType = items == null ? "" : items.optString("type", "");
            JSONArray targets = new JSONArray();
            for (String p : platforms) {
                JSONObject acc = accountForPlatform(p);
                String accId = acc == null ? "" : acc.optString("id", "");
                if (accId.isEmpty()) continue;
                if ("string".equals(itemType)) { targets.put(accId); continue; }
                JSONObject target = new JSONObject();
                boolean placed = false;
                if (itemProps != null) {
                    for (String k : new String[]{"accountId", "account_id",
                            "channelId", "connectionId", "id", "profileId"}) {
                        if (itemProps.has(k)) { target.put(k, accId); placed = true; break; }
                    }
                }
                if (!placed) target.put("accountId", accId);
                // format (Facebook video = reel) only if schema allows it
                if (itemProps != null && itemProps.has("format")) {
                    String want = "video".equals(post.optString("media_type", ""))
                            ? ("Facebook".equals(p) || "Instagram".equals(p)
                                ? "reel" : "video")
                            : ("photo".equals(post.optString("media_type", "")) ? "feed" : "");
                    JSONObject fmt = itemProps.optJSONObject("format");
                    JSONArray en = fmt == null ? null : fmt.optJSONArray("enum");
                    if (!want.isEmpty() && en != null) {
                        for (int i = 0; i < en.length(); i++) {
                            if (want.equals(en.optString(i))) {
                                target.put("format", want);
                                break;
                            }
                        }
                    }
                }
                // YouTube title/description inside target options if defined
                if (itemProps != null && itemProps.has("options")
                        && "YouTube".equals(p) && !title.isEmpty()) {
                    JSONObject opts = new JSONObject();
                    JSONObject yt = new JSONObject();
                    yt.put("title", title);
                    if (!description.isEmpty()) yt.put("description", description);
                    opts.put("youtube", yt);
                    target.put("options", opts);
                }
                targets.put(target);
            }
            if (targets.length() > 0) args.put("targets", targets);
        }
        if (scheduleMode && props.has("status")) args.put("status", "scheduled");
        if (props.has("idempotencyKey")) {
            args.put("idempotencyKey", "chatm-post-" + post.optLong("id")
                    + "-" + System.currentTimeMillis());
        }
        // Platform / channel targeting.
        JSONArray lowerPlats = new JSONArray();
        for (String p : platforms) lowerPlats.put(p.toLowerCase(Locale.US));
        for (String k : new String[]{"platforms", "networks", "services"}) {
            if (props.has(k)) args.put(k, lowerPlats);
        }
        if (platforms.size() == 1) {
            putIfProp(args, props, platforms.get(0).toLowerCase(Locale.US),
                    "platform", "network", "service", "provider");
        }
        JSONArray accountIds = new JSONArray();
        for (String p : platforms) {
            JSONObject ch = channelForPlatform(p);
            if (ch != null && !ch.optString("id").isEmpty()) accountIds.put(ch.optString("id"));
        }
        if (accountIds.length() > 0) {
            for (String k : new String[]{"account_ids", "channel_ids",
                    "connection_ids", "profile_ids", "accounts", "channels"}) {
                if (props.has(k) && "array".equals(propType(props, k))) args.put(k, accountIds);
            }
            if (accountIds.length() == 1) {
                putIfProp(args, props, accountIds.optString(0),
                        "account_id", "channel_id", "connection_id",
                        "profile_id", "page_id", "accountId", "channelId");
            }
        }
        // Post type hints (Facebook video = Reels, etc.)
        String mediaType = post.optString("media_type", "");
        if (!mediaType.isEmpty()) {
            String typeVal = "video".equals(mediaType)
                    ? (platforms.contains("Facebook") ? "reel" : "video")
                    : "photo";
            putIfProp(args, props, typeVal, "post_type", "media_type", "type", "format");
            if (props.has("is_reel")) args.put("is_reel", "video".equals(mediaType));
            if (props.has("is_short")) args.put("is_short", "video".equals(mediaType));
        }
        // Media.
        if (mediaUrl != null) {
            for (String k : MEDIA_URL_PROPS) {
                if (!props.has(k)) continue;
                if ("array".equals(propType(props, k))) {
                    // media/attachments may want objects; try {url,type} there.
                    if (k.equals("media") || k.equals("attachments") || k.equals("files")) {
                        JSONObject item = new JSONObject();
                        item.put("url", mediaUrl);
                        if (!mediaType.isEmpty()) item.put("type", mediaType);
                        args.put(k, new JSONArray().put(item));
                    } else {
                        args.put(k, new JSONArray().put(mediaUrl));
                    }
                } else if (!"url".equals(k) || args.length() == 0
                        || !props.has("media_url")) {
                    args.put(k, mediaUrl);
                }
            }
        }
        if (mediaId != null) {
            for (String k : MEDIA_ID_PROPS) {
                if (!props.has(k)) continue;
                if ("array".equals(propType(props, k))) args.put(k, new JSONArray().put(mediaId));
                else args.put(k, mediaId);
            }
        }
        if (inlineBase64 != null) {
            String b64 = Base64.encodeToString(inlineBase64, Base64.NO_WRAP);
            for (String k : BASE64_PROPS) {
                if (props.has(k)) { args.put(k, b64); break; }
            }
            putIfProp(args, props, mediaFileName(post), "filename", "file_name");
            putIfProp(args, props, mediaMime(post), "content_type", "mime_type");
        }
        if (scheduleMode) {
            long when = post.optLong("time");
            for (String k : TIME_PROPS) {
                if (props.has(k)) { args.put(k, isoTime(when)); break; }
            }
        }
        if (props.has("privacy")) args.put("privacy", "public");
        if (props.has("visibility")) args.put("visibility", "public");
        return args;
    }

    private boolean toolAcceptsMedia(JSONObject tool) {
        JSONObject props = schemaProps(tool);
        if (props == null) return true; // unknown; try generic payload
        return hasAnyProp(props, MEDIA_URL_PROPS)
                || hasAnyProp(props, MEDIA_ID_PROPS)
                || hasAnyProp(props, BASE64_PROPS);
    }

    private boolean toolIsMultiPlatform(JSONObject tool) {
        JSONObject props = schemaProps(tool);
        if (props == null) return true;
        return hasAnyProp(props, "targets", "platforms", "networks", "services",
                "account_ids", "channel_ids", "connection_ids", "accounts", "channels");
    }

    // ---------- publish / schedule ----------
    /**
     * Publishes now (scheduleMode=false) or schedules on the MCP server
     * (scheduleMode=true). Returns a short summary. Throws
     * MediaUnsupportedException when media cannot be delivered, and a
     * plain Exception with the server's message on other failures.
     * scheduleMode returns null when the server has no schedule capability
     * (caller should fall back to a local alarm).
     */
    public String publish(JSONObject post, boolean scheduleMode) throws Exception {
        report(2);
        checkCancelled();
        if (!mcpConnected()) throw new Exception("MCP Connect নেই");
        List<String> platforms = new ArrayList<String>();
        JSONArray plats = post.optJSONArray("platforms");
        if (plats != null) {
            for (int i = 0; i < plats.length(); i++) platforms.add(plats.optString(i));
        }
        if (platforms.isEmpty()) throw new Exception("Platform বাছা হয়নি");
        boolean hasMedia = !post.optString("media_uri", "").isEmpty();

        if (hasMedia) mediaTotalBytes = post.optLong("media_size", 0);
        McpClient client = new McpClient(mcpUrl(), ensureToken());
        client.initialize();
        checkCancelled();
        report(8);
        JSONArray tools = client.listTools();
        checkCancelled();
        report(12);
        prefs.edit().putString("mcp_tools_json", tools.toString()).apply();

        String hint = platforms.size() == 1 ? platforms.get(0) : null;
        JSONObject tool = findPublishTool(tools, scheduleMode, hint);
        if (tool == null) {
            if (scheduleMode) return null;
            throw new Exception("MCP server-এ publish tool পাওয়া যায়নি");
        }
        if (scheduleMode) {
            JSONObject props = schemaProps(tool);
            boolean canSchedule = tool.optString("name", "")
                    .toLowerCase(Locale.US).contains("schedule")
                    || hasAnyProp(props, TIME_PROPS);
            if (!canSchedule) return null;
        }

        // Rizamo: profileId + account ids first (create_post requires them).
        discoverProfileAndAccounts(client, tools, platforms);
        checkCancelled();
        report(hasMedia ? 16 : 35);
        JSONObject toolProps = schemaProps(tool);
        if (toolProps != null && (toolProps.has("profileId")
                || toolProps.has("targets"))) {
            boolean anyAccount = false;
            for (String p : platforms) {
                if (accountForPlatform(p) != null) { anyAccount = true; break; }
            }
            if (resolvedProfileId.isEmpty() || !anyAccount) {
                throw new Exception(
                        "Channel connect করা নেই — Rizamo-তে channel যোগ করুন");
            }
        }

        // Resolve media delivery once.
        String mediaUrl = null, mediaId = null;
        byte[] inlineBase64 = null;
        if (hasMedia) {
            JSONObject props = schemaProps(tool);
            if (props != null && hasAnyProp(props, BASE64_PROPS)
                    && !hasAnyProp(props, MEDIA_URL_PROPS)) {
                inlineBase64 = readMediaBytes(post);
            } else {
                String[] uploaded = null;
                try { uploaded = tryUploadMedia(client, tools, post); }
                catch (CancelledException e) { throw e; }
                catch (Exception ignored) { uploaded = null; }
                if (uploaded != null) {
                    mediaUrl = uploaded[0];
                    mediaId = uploaded[1];
                }
                if (mediaUrl == null && mediaId == null) {
                    if (props == null || hasAnyProp(props, BASE64_PROPS)) {
                        // Last resort: base64 straight into publish tool.
                        try { inlineBase64 = readMediaBytes(post); }
                        catch (MediaUnsupportedException e) { throw e; }
                        catch (Exception ignored) { inlineBase64 = null; }
                    }
                    if (inlineBase64 == null) {
                        throw new MediaUnsupportedException(
                                "Media upload হয়নি — server ফাইলটা নেয়নি।"
                                + (lastMediaError.isEmpty() ? ""
                                        : " (" + lastMediaError + ")")
                                + " Settings-এ Upload debug log দেখুন।");
                    }
                }
            }
        }

        checkCancelled();
        report(85);
        String toolName = tool.optString("name");
        List<List<String>> batches = new ArrayList<List<String>>();
        if (platforms.size() == 1 || toolIsMultiPlatform(tool)) {
            batches.add(platforms);
        } else {
            for (String p : platforms) {
                List<String> one = new ArrayList<String>();
                one.add(p);
                batches.add(one);
            }
        }
        StringBuilder summary = new StringBuilder();
        List<String> failures = new ArrayList<String>();
        for (List<String> batch : batches) {
            try {
                JSONObject args = buildArgs(tool, post, batch, scheduleMode,
                        mediaUrl, mediaId, inlineBase64);
                // Validate required fields before calling (no undefined).
                JSONObject schema = tool.optJSONObject("inputSchema");
                JSONArray required = schema == null ? null
                        : schema.optJSONArray("required");
                if (required != null) {
                    for (int i = 0; i < required.length(); i++) {
                        String req = required.optString(i);
                        if (!args.has(req) || args.isNull(req)) {
                            throw new Exception("Channel connect করা নেই — "
                                    + "Rizamo-তে channel যোগ করুন");
                        }
                    }
                }
                checkCancelled();
                JSONObject result = client.callTool(toolName, args);
                checkCancelled();
                report(92);
                checkToolError(result, toolName);
                // Rizamo: create_post makes a draft; publish_post sends it.
                if (!scheduleMode && "create_post".equals(toolName)) {
                    JSONObject publishTool = toolByName(tools, "publish_post");
                    String createdId = findId(payloadOf(result));
                    if (publishTool != null && createdId != null) {
                        JSONObject pargs = new JSONObject();
                        pargs.put("id", createdId);
                        JSONObject pprops = schemaProps(publishTool);
                        if (pprops != null && pprops.has("idempotencyKey")) {
                            pargs.put("idempotencyKey", "chatm-publish-"
                                    + createdId + "-" + System.currentTimeMillis());
                        }
                        checkCancelled();
                        JSONObject presult = client.callTool("publish_post", pargs);
                        checkCancelled();
                        report(97);
                        checkToolError(presult, "publish_post");
                        result = presult;
                    }
                }
                Object payload = payloadOf(result);
                String link = findUrl(payload, "permalink", "post_url",
                        "url", "link", "permalink_url");
                String id = findId(payload);
                if (summary.length() > 0) summary.append("\n");
                summary.append(joinNames(batch)).append(": ✅");
                if (link != null) summary.append(" ").append(link);
                else if (id != null) summary.append(" (id: ").append(id).append(")");
            } catch (CancelledException e) {
                throw e;
            } catch (Exception e) {
                failures.add(joinNames(batch) + ": " + humanError(e.getMessage()));
            }
        }
        if (!failures.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String f : failures) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(f);
            }
            if (summary.length() == 0) throw new Exception(sb.toString());
            summary.append("\n❌ ").append(sb);
        }
        report(100);
        return summary.toString();
    }

    private String joinNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (String n : names) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(n);
        }
        return sb.toString();
    }

    // ---------- local scheduling (AlarmManager) ----------
    public static void scheduleAlarm(Context context, JSONObject post) {
        long id = post.optLong("id");
        long when = post.optLong("time");
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmPendingIntent(context, id);
        long trigger = Math.max(when, System.currentTimeMillis() + 5000);
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            } else if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, trigger, pi);
            }
        } catch (Exception e) {
            try { am.set(AlarmManager.RTC_WAKEUP, trigger, pi); }
            catch (Exception ignored) {}
        }
    }

    public static void cancelAlarm(Context context, long id) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmPendingIntent(context, id));
    }

    private static PendingIntent alarmPendingIntent(Context context, long id) {
        Intent intent = new Intent(context, ScheduleReceiver.class);
        intent.setAction("com.rifat.chatmsocial.PUBLISH_SCHEDULED");
        intent.putExtra("post_id", id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, (int) (id & 0x7fffffff),
                intent, flags);
    }

    /** Re-arms alarms for all future (or just-overdue) scheduled posts. */
    public static void rescheduleAll(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("chatm", Context.MODE_PRIVATE);
        try {
            String json = prefs.getString("local_posts_json", "");
            if (json == null || json.isEmpty()) return;
            JSONArray posts = new JSONArray(json);
            for (int i = 0; i < posts.length(); i++) {
                JSONObject post = posts.optJSONObject(i);
                if (post != null && "scheduled".equals(post.optString("status"))) {
                    scheduleAlarm(context, post);
                }
            }
        } catch (Exception ignored) {}
    }

    public static void notify(Context context, String title, String text) {
        NotificationManager nm = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String channelId = "chatm_publish";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(channelId,
                    "Post publish", NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(context, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(context, 7, open, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, channelId)
                : new Notification.Builder(context);
        Notification notification = builder
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), notification);
        } catch (Exception ignored) {}
    }
}
