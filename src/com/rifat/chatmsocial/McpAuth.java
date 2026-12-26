package com.rifat.chatmsocial;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * OAuth 2.0 authorization-code + PKCE for MCP servers, with generic
 * discovery per the MCP authorization spec:
 *   1. {origin}/.well-known/oauth-protected-resource[/path]
 *      -> authorization_servers, resource, scopes_supported
 *   2. {authServer}/.well-known/oauth-authorization-server
 *      (and /.well-known/openid-configuration)
 *      -> authorization/token/registration/revocation endpoints
 *   3. Dynamic client registration when offered.
 * Tokens are returned to the caller and never logged.
 */
public class McpAuth {

    public static final String REDIRECT_URI = "chatmsocial://oauth/callback";

    /** Discovered OAuth endpoints for one MCP server. */
    public static class Endpoints {
        public String authorize = "";
        public String token = "";
        public String register = "";
        public String revoke = "";
        public String resource = "";
        public String scope = "";

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("authorize", authorize);
                o.put("token", token);
                o.put("register", register);
                o.put("revoke", revoke);
                o.put("resource", resource);
                o.put("scope", scope);
            } catch (Exception ignored) {}
            return o;
        }

        public static Endpoints fromJson(JSONObject o) {
            if (o == null) return null;
            Endpoints e = new Endpoints();
            e.authorize = o.optString("authorize", "");
            e.token = o.optString("token", "");
            e.register = o.optString("register", "");
            e.revoke = o.optString("revoke", "");
            e.resource = o.optString("resource", "");
            e.scope = o.optString("scope", "");
            return (e.authorize.isEmpty() || e.token.isEmpty()) ? null : e;
        }
    }

    public static String originOf(String mcpUrl) throws Exception {
        URL u = new URL(mcpUrl.trim());
        String origin = u.getProtocol() + "://" + u.getHost();
        if (u.getPort() > 0) origin += ":" + u.getPort();
        return origin;
    }

    private static String pathOf(String mcpUrl) {
        try {
            String p = new URL(mcpUrl.trim()).getPath();
            if (p == null || "/".equals(p)) return "";
            return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Discovers OAuth endpoints for any MCP server. Background thread only.
     * Throws with a Bengali hint (use API key) when discovery finds nothing.
     */
    public static Endpoints discover(String mcpUrl) throws Exception {
        String origin = originOf(mcpUrl);
        String path = pathOf(mcpUrl);

        // 1) Protected-resource metadata -> authorization server(s).
        List<String> authServers = new ArrayList<String>();
        String resource = "";
        JSONArray protectedScopes = null;
        List<String> prUrls = new ArrayList<String>();
        if (!path.isEmpty()) prUrls.add(origin + "/.well-known/oauth-protected-resource" + path);
        prUrls.add(origin + "/.well-known/oauth-protected-resource");
        for (String url : prUrls) {
            JSONObject meta = getJsonQuiet(url);
            if (meta == null) continue;
            JSONArray servers = meta.optJSONArray("authorization_servers");
            if (servers != null) {
                for (int i = 0; i < servers.length(); i++) {
                    String s = servers.optString(i, "").trim();
                    if (!s.isEmpty()) authServers.add(s);
                }
            }
            resource = meta.optString("resource", "").trim();
            protectedScopes = meta.optJSONArray("scopes_supported");
            if (!authServers.isEmpty()) break;
        }
        if (authServers.isEmpty()) authServers.add(origin);

        // 2) Authorization-server metadata (RFC 8414 + OIDC discovery).
        for (String authServer : authServers) {
            for (String metaUrl : metadataUrls(authServer)) {
                JSONObject meta = getJsonQuiet(metaUrl);
                if (meta == null) continue;
                String authorize = meta.optString("authorization_endpoint", "").trim();
                String token = meta.optString("token_endpoint", "").trim();
                if (authorize.isEmpty() || token.isEmpty()) continue;
                Endpoints e = new Endpoints();
                e.authorize = authorize;
                e.token = token;
                e.register = meta.optString("registration_endpoint", "").trim();
                e.revoke = meta.optString("revocation_endpoint", "").trim();
                e.resource = !resource.isEmpty() ? resource : canonicalResource(mcpUrl);
                e.scope = chooseScope(protectedScopes,
                        meta.optJSONArray("scopes_supported"));
                return e;
            }
        }

        throw new Exception("এই MCP server-এর OAuth login খুঁজে পাওয়া গেল না। "
                + "নিচে API key / Bearer token paste করে connect করুন।");
    }

    /** RFC 8414 well-known insertion + plain append, OAuth then OIDC. */
    private static List<String> metadataUrls(String authServer) {
        List<String> urls = new ArrayList<String>();
        String base = authServer.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        try {
            URL u = new URL(base);
            String origin = u.getProtocol() + "://" + u.getHost()
                    + (u.getPort() > 0 ? ":" + u.getPort() : "");
            String path = u.getPath() == null ? "" : u.getPath();
            if (!path.isEmpty() && !"/".equals(path)) {
                urls.add(origin + "/.well-known/oauth-authorization-server" + path);
                urls.add(origin + "/.well-known/openid-configuration" + path);
            }
        } catch (Exception ignored) {}
        urls.add(base + "/.well-known/oauth-authorization-server");
        urls.add(base + "/.well-known/openid-configuration");
        return urls;
    }

    private static String canonicalResource(String mcpUrl) {
        String u = mcpUrl.trim();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    /**
     * Scope to request: protected-resource scopes first (MCP spec), else a
     * known-good subset of the server's scopes, always adding
     * offline_access when offered so refresh tokens work. Empty = omit.
     */
    private static String chooseScope(JSONArray protectedScopes, JSONArray serverScopes) {
        List<String> server = toList(serverScopes);
        List<String> chosen = new ArrayList<String>();
        for (String s : toList(protectedScopes)) {
            if (server.isEmpty() || server.contains(s)) chosen.add(s);
        }
        if (chosen.isEmpty() && !server.isEmpty()) {
            String[] preferred = {"accounts:read", "posts:read", "posts:write",
                    "offline_access", "openid", "profile", "email"};
            for (String p : preferred) if (server.contains(p)) chosen.add(p);
            // Unknown scope vocabulary: request what the server advertises
            // (capped), since omitting scope may grant nothing useful.
            if (chosen.isEmpty()) {
                for (String s : server) {
                    if (chosen.size() >= 12) break;
                    chosen.add(s);
                }
            }
        }
        if (server.contains("offline_access") && !chosen.contains("offline_access")) {
            chosen.add("offline_access");
        }
        StringBuilder sb = new StringBuilder();
        for (String s : chosen) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }

    private static List<String> toList(JSONArray arr) {
        List<String> out = new ArrayList<String>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty() && !out.contains(s)) out.add(s);
            }
        }
        return out;
    }

    public static String authorizeUrl(Endpoints e, String clientId, String state,
                                      String codeChallenge) throws Exception {
        StringBuilder url = new StringBuilder(e.authorize);
        url.append(e.authorize.contains("?") ? "&" : "?");
        url.append("response_type=code");
        url.append("&client_id=").append(enc(clientId));
        url.append("&redirect_uri=").append(enc(REDIRECT_URI));
        if (!e.scope.isEmpty()) url.append("&scope=").append(enc(e.scope));
        url.append("&state=").append(enc(state));
        url.append("&code_challenge=").append(enc(codeChallenge));
        url.append("&code_challenge_method=S256");
        if (!e.resource.isEmpty()) url.append("&resource=").append(enc(e.resource));
        return url.toString();
    }

    /**
     * Dynamic client registration. Returns {client_id, client_secret?}.
     * Throws a Bengali hint when the server offers no registration.
     */
    public static JSONObject registerClient(Endpoints e) throws Exception {
        if (e.register == null || e.register.isEmpty()) {
            throw new Exception("এই server-এ auto registration নেই। "
                    + "নিচে API key / Bearer token paste করে connect করুন।");
        }
        JSONObject body = new JSONObject();
        body.put("client_name", "ChatM Social");
        JSONArray redirects = new JSONArray();
        redirects.put(REDIRECT_URI);
        body.put("redirect_uris", redirects);
        JSONArray grants = new JSONArray();
        grants.put("authorization_code");
        grants.put("refresh_token");
        body.put("grant_types", grants);
        JSONArray responses = new JSONArray();
        responses.put("code");
        body.put("response_types", responses);
        body.put("token_endpoint_auth_method", "none");
        if (!e.scope.isEmpty()) body.put("scope", e.scope);
        JSONObject resp = postJson(e.register, body);
        if (resp.optString("client_id", "").isEmpty()) {
            throw new Exception("Registration-এ client_id আসেনি: " + resp);
        }
        return resp;
    }

    public static JSONObject exchangeCode(Endpoints e, String clientId,
                                          String clientSecret, String code,
                                          String codeVerifier) throws Exception {
        StringBuilder form = new StringBuilder("grant_type=authorization_code");
        form.append("&code=").append(enc(code));
        form.append("&redirect_uri=").append(enc(REDIRECT_URI));
        form.append("&client_id=").append(enc(clientId));
        if (clientSecret != null && !clientSecret.isEmpty()) {
            form.append("&client_secret=").append(enc(clientSecret));
        }
        form.append("&code_verifier=").append(enc(codeVerifier));
        if (!e.resource.isEmpty()) form.append("&resource=").append(enc(e.resource));
        return postForm(e.token, form.toString());
    }

    public static JSONObject refreshToken(Endpoints e, String clientId,
                                          String clientSecret,
                                          String refreshToken) throws Exception {
        StringBuilder form = new StringBuilder("grant_type=refresh_token");
        form.append("&refresh_token=").append(enc(refreshToken));
        form.append("&client_id=").append(enc(clientId));
        if (clientSecret != null && !clientSecret.isEmpty()) {
            form.append("&client_secret=").append(enc(clientSecret));
        }
        if (!e.resource.isEmpty()) form.append("&resource=").append(enc(e.resource));
        return postForm(e.token, form.toString());
    }

    public static void revoke(Endpoints e, String clientId, String clientSecret,
                              String token) {
        if (e == null || e.revoke == null || e.revoke.isEmpty()) return;
        try {
            StringBuilder form = new StringBuilder("token=").append(enc(token));
            form.append("&client_id=").append(enc(clientId));
            if (clientSecret != null && !clientSecret.isEmpty()) {
                form.append("&client_secret=").append(enc(clientSecret));
            }
            postForm(e.revoke, form.toString());
        } catch (Exception ignored) {}
    }

    // ---------- PKCE ----------
    public static String randomUrlSafe(int bytes) {
        byte[] buf = new byte[bytes];
        new SecureRandom().nextBytes(buf);
        return Base64.encodeToString(buf,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public static String codeChallenge(String verifier) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.encodeToString(hash,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    // ---------- HTTP ----------
    /** GET JSON, null on any failure (discovery probing). */
    private static JSONObject getJsonQuiet(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept", "application/json");
            int code = conn.getResponseCode();
            if (code >= 400) {
                readAll(conn.getErrorStream());
                return null;
            }
            String text = readAll(conn.getInputStream()).trim();
            return text.isEmpty() ? null : new JSONObject(text);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JSONObject postJson(String url, JSONObject body) throws Exception {
        return post(url, body.toString(), "application/json; charset=utf-8");
    }

    private static JSONObject postForm(String url, String form) throws Exception {
        return post(url, form, "application/x-www-form-urlencoded");
    }

    private static JSONObject post(String url, String payload, String contentType) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("Content-Type", contentType);
            conn.setRequestProperty("Accept", "application/json");
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bytes);
            os.close();
            int code = conn.getResponseCode();
            String text = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            if (code >= 400) {
                throw new Exception("OAuth error (" + code + "): " + snippet(text));
            }
            if (text.trim().isEmpty()) return new JSONObject();
            return new JSONObject(text.trim());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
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
