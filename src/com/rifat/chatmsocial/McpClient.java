package com.rifat.chatmsocial;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Minimal MCP client over Streamable HTTP (JSON-RPC 2.0).
 * Handles application/json and text/event-stream responses and the
 * Mcp-Session-Id header. Runs on the caller's thread.
 */
public class McpClient {

    public static final String PROTOCOL_VERSION = "2025-03-26";

    private final String endpoint;
    private final String bearerToken;
    private String sessionId;
    private int nextId = 1;
    private boolean initialized = false;
    public String serverInfo = "";

    public McpClient(String endpoint, String bearerToken) {
        this.endpoint = endpoint == null ? "" : endpoint.trim();
        this.bearerToken = bearerToken == null ? "" : bearerToken.trim();
    }

    public void initialize() throws Exception {
        if (initialized) return;
        JSONObject params = new JSONObject();
        params.put("protocolVersion", PROTOCOL_VERSION);
        params.put("capabilities", new JSONObject());
        JSONObject clientInfo = new JSONObject();
        clientInfo.put("name", "ChatM Social");
        clientInfo.put("version", "2.0");
        params.put("clientInfo", clientInfo);
        JSONObject result = rpc("initialize", params, false);
        if (result != null) {
            JSONObject info = result.optJSONObject("serverInfo");
            if (info != null) serverInfo = info.optString("name", "")
                    + " " + info.optString("version", "");
        }
        rpc("notifications/initialized", new JSONObject(), true);
        initialized = true;
    }

    /** All tools (follows pagination cursors). */
    public JSONArray listTools() throws Exception {
        initialize();
        JSONArray all = new JSONArray();
        String cursor = null;
        for (int page = 0; page < 10; page++) {
            JSONObject params = new JSONObject();
            if (cursor != null && !cursor.isEmpty()) params.put("cursor", cursor);
            JSONObject result = rpc("tools/list", params, false);
            if (result == null) break;
            JSONArray tools = result.optJSONArray("tools");
            if (tools != null) {
                for (int i = 0; i < tools.length(); i++) all.put(tools.optJSONObject(i));
            }
            cursor = result.optString("nextCursor", "");
            if (cursor.isEmpty()) break;
        }
        return all;
    }

    /** Calls a tool, returns the MCP result object {content, structuredContent, isError}. */
    public JSONObject callTool(String name, JSONObject arguments) throws Exception {
        initialize();
        JSONObject params = new JSONObject();
        params.put("name", name);
        params.put("arguments", arguments == null ? new JSONObject() : arguments);
        JSONObject result = rpc("tools/call", params, false);
        return result == null ? new JSONObject() : result;
    }

    private JSONObject rpc(String method, JSONObject params, boolean notification) throws Exception {
        JSONObject body = new JSONObject();
        body.put("jsonrpc", "2.0");
        int id = -1;
        if (!notification) {
            id = nextId++;
            body.put("id", id);
        }
        body.put("method", method);
        if (params != null) body.put("params", params);

        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(endpoint).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(120000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            conn.setRequestProperty("MCP-Protocol-Version", PROTOCOL_VERSION);
            if (!bearerToken.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }
            if (sessionId != null && !sessionId.isEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", sessionId);
            }
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.close();

            String newSession = conn.getHeaderField("Mcp-Session-Id");
            if (newSession != null && !newSession.isEmpty()) sessionId = newSession;

            int code = conn.getResponseCode();
            if (notification && (code == 202 || code == 200 || code == 204)) {
                readAll(conn.getInputStream());
                return null;
            }
            String contentType = conn.getContentType();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code == 401 || code == 403) {
                throw new Exception("MCP auth failed (" + code
                        + ") — Settings থেকে আবার Connect করুন। " + snippet(text));
            }
            if (code >= 400) {
                throw new Exception("MCP error (" + code + "): " + snippet(text));
            }
            JSONObject message = parseMessage(text, contentType, id);
            if (message == null) {
                if (notification) return null;
                throw new Exception("MCP থেকে খালি response এসেছে (" + method + ")");
            }
            JSONObject error = message.optJSONObject("error");
            if (error != null) {
                throw new Exception("MCP tool error: " + error.optString("message", error.toString()));
            }
            return message.optJSONObject("result");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Parses a JSON or SSE body and returns the JSON-RPC message matching id. */
    private JSONObject parseMessage(String text, String contentType, int id) {
        if (text == null || text.trim().isEmpty()) return null;
        boolean sse = (contentType != null && contentType.contains("text/event-stream"))
                || text.contains("\ndata:") || text.startsWith("data:") || text.startsWith("event:");
        if (!sse) {
            try { return new JSONObject(text.trim()); } catch (Exception e) { return null; }
        }
        JSONObject fallback = null;
        String[] lines = text.split("\n");
        for (String line : lines) {
            String t = line.trim();
            if (!t.startsWith("data:")) continue;
            String data = t.substring(5).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) continue;
            try {
                JSONObject obj = new JSONObject(data);
                if (obj.has("result") || obj.has("error")) {
                    if (id < 0 || obj.optInt("id", -999) == id) return obj;
                    fallback = obj;
                }
            } catch (Exception ignored) {}
        }
        return fallback;
    }

    private static String snippet(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
