package com.rifat.chatmsocial;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * In-app browser the AI can drive via Gemini function calling (v3.9).
 * Panel overlays the chat; user sees everything, can touch/take over
 * (login, CAPTCHA), hide or close it. No password autofill: AI typing
 * into password fields is refused in JS; user types those manually.
 */
public class BrowserTool {

    public interface Callback { void done(JSONObject result); }

    private static final int BG = 0xFF120E2A;
    private static final int CARD = 0xFF262052;
    private static final int ALT = 0xFF1B1740;
    private static final int STROKE = 0xFF4C3F8F;
    private static final int LIGHT = 0xFFF1EFFF;
    private static final int HINT = 0xFF9A92C4;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout overlay;
    private WebView web;
    private TextView urlView;
    private TextView statusView;
    private ProgressBar progress;
    private Callback pendingLoad;
    private int loadToken;
    private boolean pageLoading;

    public BrowserTool(Activity activity) { this.activity = activity; }

    private int dp(int v) {
        return (int) (v * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    public boolean isVisible() {
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    /** Hide panel (keep page). Returns true if it was visible. */
    public boolean hideIfVisible() {
        if (!isVisible()) return false;
        overlay.setVisibility(View.GONE);
        return true;
    }

    public void showPanel() {
        ensurePanel();
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
        if (web.getUrl() == null) {
            web.loadDataWithBaseURL(null,
                    "<html><body style='background:#120E2A;color:#F1EFFF;"
                    + "font-family:sans-serif;padding:24px'>"
                    + "<h3>🌐 Browser</h3><p>AI-কে বলো কোন website খুলতে হবে।</p>"
                    + "</body></html>", "text/html", "UTF-8", null);
        }
    }

    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button smallBtn(String s) {
        Button b = new Button(activity);
        b.setText(s); b.setTextColor(Color.WHITE); b.setTextSize(14);
        b.setAllCaps(false); b.setMinHeight(0); b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ALT); bg.setCornerRadius(dp(12)); bg.setStroke(dp(1), STROKE);
        b.setBackground(bg);
        b.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void ensurePanel() {
        if (overlay != null) return;
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(0xB3000000);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(BG); pbg.setCornerRadius(dp(18)); pbg.setStroke(dp(1), STROKE);
        panel.setBackground(pbg);
        panel.setPadding(dp(8), dp(8), dp(8), dp(8));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.setMargins(dp(6), dp(28), dp(6), dp(6));
        panel.setLayoutParams(plp);

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("🌐 Browser", 15, LIGHT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        Button back = smallBtn("←");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (web.canGoBack()) web.goBack(); }
        });
        head.addView(back);
        Button reload = smallBtn("↻");
        reload.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { web.reload(); }
        });
        head.addView(reload);
        Button hide = smallBtn("লুকাও");
        hide.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { overlay.setVisibility(View.GONE); }
        });
        head.addView(hide);
        Button close = smallBtn("✕");
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closePanel(); }
        });
        head.addView(close);
        panel.addView(head);

        urlView = label("", 11, HINT, false);
        urlView.setSingleLine(true);
        urlView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        urlView.setPadding(dp(4), dp(4), dp(4), dp(4));
        panel.addView(urlView);

        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        panel.addView(progress);

        web = new WebView(activity);
        web.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        ws.setSaveFormData(false);
        if (Build.VERSION.SDK_INT >= 26) ws.setSafeBrowsingEnabled(true);
        if (Build.VERSION.SDK_INT >= 26)
            web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setDownloadListener(new android.webkit.DownloadListener() {
            public void onDownloadStart(String url, String ua, String cd,
                                        String mime, long len) {
                Toast.makeText(activity, "⚠️ Download বন্ধ রাখা হয়েছে",
                        Toast.LENGTH_SHORT).show();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            public void onProgressChanged(WebView v, int p) {
                progress.setProgress(p);
                progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
            }
            public void onReceivedTitle(WebView v, String t) {
                if (t != null) statusView.setText(t);
            }
        });
        web.setWebViewClient(new WebViewClient() {
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String u = req.getUrl().toString();
                if (u.startsWith("http://") || u.startsWith("https://")) return false;
                Toast.makeText(activity, "⚠️ এই link app-এ খুলবে না",
                        Toast.LENGTH_SHORT).show();
                return true;
            }
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap f) {
                pageLoading = true;
                urlView.setText(url == null ? "" : url);
            }
            public void onPageFinished(WebView v, String url) {
                pageLoading = false;
                urlView.setText(url == null ? "" : url);
                finishLoad();
            }
            public void onReceivedError(WebView v, WebResourceRequest req,
                                        WebResourceError err) {
                if (req.isForMainFrame()) {
                    pageLoading = false;
                    finishLoad();
                }
            }
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
                h.cancel();
                Toast.makeText(activity, "⚠️ নিরাপত্তা সমস্যা — page বন্ধ করা হয়েছে",
                        Toast.LENGTH_LONG).show();
                pageLoading = false;
                finishLoad();
            }
        });
        panel.addView(web);

        statusView = label("তুমি নিজে ছুঁয়ে login / CAPTCHA করতে পারো", 12, HINT, false);
        statusView.setSingleLine(true);
        statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView.setPadding(dp(4), dp(5), dp(4), 0);
        panel.addView(statusView);

        overlay.addView(panel);
        ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
        content.addView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void closePanel() {
        if (overlay != null) overlay.setVisibility(View.GONE);
        if (web != null) { web.stopLoading(); web.loadUrl("about:blank"); }
        pageLoading = false;
    }

    private void finishLoad() {
        final Callback cb = pendingLoad;
        if (cb == null) return;
        pendingLoad = null;
        loadToken++;
        handler.postDelayed(new Runnable() {
            public void run() { snapshot(cb); }
        }, 600);
    }

    private void waitLoadThen(final Callback cb, int timeoutMs) {
        pendingLoad = cb;
        final int token = ++loadToken;
        handler.postDelayed(new Runnable() {
            public void run() {
                if (token == loadToken && pendingLoad == cb) {
                    pendingLoad = null;
                    snapshot(cb);
                }
            }
        }, timeoutMs);
        if (!pageLoading) finishLoad();
    }

    private JSONObject err(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("status", "error"); o.put("error", msg);
            return o;
        } catch (Exception e) { return new JSONObject(); }
    }

    private String normalizeUrl(String url) {
        if (url == null) return "";
        url = url.trim();
        if (url.isEmpty()) return "";
        if (!url.contains("://")) url = "https://" + url;
        return url;
    }

    /** Entry point from MainActivity tool resolution. Runs on UI thread. */
    public void execute(String name, JSONObject args, final Callback cb) {
        if (args == null) args = new JSONObject();
        try {
            if ("browser_close".equals(name)) {
                closePanel();
                JSONObject o = new JSONObject();
                o.put("status", "success"); o.put("closed", true);
                cb.done(o); return;
            }
            showPanel();
            if ("browser_open".equals(name)) {
                String url = normalizeUrl(args.optString("url", ""));
                if (!(url.startsWith("https://") || url.startsWith("http://"))) {
                    cb.done(err("শুধু http/https link খোলা যাবে")); return;
                }
                statusView.setText("খুলছে…");
                pageLoading = true;
                web.loadUrl(url);
                waitLoadThen(cb, 15000);
            } else if ("browser_read".equals(name)) {
                snapshot(cb);
            } else if ("browser_back".equals(name)) {
                if (web.canGoBack()) { pageLoading = true; web.goBack(); waitLoadThen(cb, 10000); }
                else snapshot(cb);
            } else if ("browser_scroll".equals(name)) {
                String dir = args.optString("direction", "down");
                int amt = args.optInt("amount", 700);
                if ("up".equals(dir)) amt = -amt;
                web.evaluateJavascript(
                        "window.scrollBy(0," + amt + ");'ok'", null);
                handler.postDelayed(new Runnable() {
                    public void run() { snapshot(cb); }
                }, 500);
            } else if ("browser_click".equals(name) || "browser_submit".equals(name)) {
                evalAction(clickJs(args, "browser_submit".equals(name)), cb);
            } else if ("browser_type".equals(name)) {
                evalAction(typeJs(args), cb);
            } else {
                cb.done(err("Unknown browser tool: " + name));
            }
        } catch (Exception e) {
            cb.done(err(String.valueOf(e.getMessage())));
        }
    }

    private void evalAction(String js, final Callback cb) {
        web.evaluateJavascript(js, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                JSONObject r = parseJs(value);
                if (r != null && r.optBoolean("needsUser", false)) {
                    statusView.setText("⚠️ তুমি নিজে করো — login / CAPTCHA / password");
                    r = wrap(r);
                    cb.done(r); return;
                }
                if (r != null && "error".equals(r.optString("status"))) {
                    cb.done(r); return;
                }
                // Click/type may navigate; give it a moment then snapshot.
                handler.postDelayed(new Runnable() {
                    public void run() {
                        if (pageLoading) waitLoadThen(cb, 12000);
                        else snapshot(cb);
                    }
                }, 900);
            }
        });
    }

    private JSONObject wrap(JSONObject inner) {
        try {
            JSONObject o = new JSONObject();
            o.put("status", "needs_user");
            o.put("message", inner.optString("message",
                    "User must do this step manually in the browser panel."));
            o.put("url", web.getUrl() == null ? "" : web.getUrl());
            o.put("title", web.getTitle() == null ? "" : web.getTitle());
            return o;
        } catch (Exception e) { return inner; }
    }

    private JSONObject parseJs(String value) {
        if (value == null || "null".equals(value)) return null;
        try {
            Object v = new JSONTokener(value).nextValue();
            if (v instanceof String) return new JSONObject((String) v);
            if (v instanceof JSONObject) return (JSONObject) v;
        } catch (Exception ignored) {}
        return null;
    }

    private void snapshot(final Callback cb) {
        if (web == null) { cb.done(err("Browser খোলা নেই")); return; }
        web.evaluateJavascript(SNAPSHOT_JS, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                JSONObject r = parseJs(value);
                if (r == null) {
                    r = new JSONObject();
                    try {
                        r.put("status", "success");
                        r.put("url", web.getUrl() == null ? "" : web.getUrl());
                        r.put("title", web.getTitle() == null ? "" : web.getTitle());
                        r.put("text", "");
                    } catch (Exception ignored) {}
                }
                cb.done(r);
            }
        });
    }

    private String jsStr(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    private String clickJs(JSONObject args, boolean submit) {
        int index = args.has("index") ? args.optInt("index", -1) : -1;
        String text = args.optString("text", "");
        return "(function(){"
            + "var els=window.__chatmEls||[];"
            + "var el=null;"
            + "if(" + index + ">=0 && els[" + index + "]) el=els[" + index + "];"
            + "if(!el && " + jsStr(text) + "){var q=" + jsStr(text.toLowerCase()) + ";"
            + "var all=document.querySelectorAll('a,button,input[type=submit],input[type=button],[role=button]');"
            + "for(var i=0;i<all.length;i++){var t=((all[i].innerText||all[i].value||all[i].getAttribute('aria-label')||'')+'').trim().toLowerCase();"
            + "if(t===q){el=all[i];break;}}"
            + "if(!el)for(var i=0;i<all.length;i++){var t=((all[i].innerText||all[i].value||all[i].getAttribute('aria-label')||'')+'').trim().toLowerCase();"
            + "if(t.indexOf(q)>=0){el=all[i];break;}}}"
            + "if(!el) return JSON.stringify({status:'error',error:'Element পাওয়া যায়নি — browser_read দিয়ে index দেখো'});"
            + "el.scrollIntoView({block:'center'});"
            + (submit
                ? "var f=el.closest?el.closest('form'):null;"
                  + "if(f&&f.requestSubmit){f.requestSubmit(el.tagName==='BUTTON'||el.type==='submit'?el:undefined);}"
                  + "else el.click();"
                : "el.click();")
            + "return JSON.stringify({status:'success',clicked:((el.innerText||el.value||'')+'').trim().slice(0,120)});"
            + "})()";
    }

    private String typeJs(JSONObject args) {
        int index = args.has("index") ? args.optInt("index", -1) : -1;
        String text = args.optString("text", "");
        String field = args.optString("field", "");
        boolean submit = args.optBoolean("submit", false);
        return "(function(){"
            + "var els=window.__chatmEls||[];var el=null;"
            + "if(" + index + ">=0 && els[" + index + "]) el=els[" + index + "];"
            + "if(!el){var q=" + jsStr(field.toLowerCase()) + ";"
            + "var all=document.querySelectorAll('input,textarea,[contenteditable=true]');"
            + "for(var i=0;i<all.length;i++){var a=all[i];"
            + "var hint=((a.placeholder||'')+' '+(a.name||'')+' '+(a.id||'')+' '+(a.getAttribute('aria-label')||'')).toLowerCase();"
            + "if(!q||hint.indexOf(q)>=0){el=a;break;}}}"
            + "if(!el) return JSON.stringify({status:'error',error:'Input পাওয়া যায়নি — browser_read দিয়ে index দেখো'});"
            + "if((el.type||'').toLowerCase()==='password')"
            + "return JSON.stringify({needsUser:true,message:'Password field: user must type it manually in the browser panel. Never ask for the password in chat.'});"
            + "el.scrollIntoView({block:'center'});el.focus();"
            + "var val=" + jsStr(text) + ";"
            + "if(el.isContentEditable){document.execCommand('selectAll',false,null);document.execCommand('insertText',false,val);}"
            + "else{var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
            + "var setter=Object.getOwnPropertyDescriptor(proto,'value');"
            + "if(setter&&setter.set)setter.set.call(el,val);else el.value=val;"
            + "el.dispatchEvent(new Event('input',{bubbles:true}));"
            + "el.dispatchEvent(new Event('change',{bubbles:true}));}"
            + (submit
                ? "var f=el.closest?el.closest('form'):null;"
                  + "if(f&&f.requestSubmit)f.requestSubmit();"
                  + "else el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}));"
                : "")
            + "return JSON.stringify({status:'success',typed:true});"
            + "})()";
    }

    private static final String SNAPSHOT_JS =
        "(function(){try{"
        + "var sel='a,button,input,textarea,select,[role=button],[contenteditable=true]';"
        + "var all=document.querySelectorAll(sel);var els=[];var items=[];"
        + "for(var i=0;i<all.length&&items.length<80;i++){var e=all[i];"
        + "var r=e.getBoundingClientRect();"
        + "if(r.width===0&&r.height===0)continue;"
        + "var tag=e.tagName.toLowerCase();"
        + "var type=(e.type||'').toLowerCase();"
        + "if(type==='hidden')continue;"
        + "var txt=((e.innerText||e.value||e.placeholder||e.getAttribute('aria-label')||e.name||'')+'').replace(/\\s+/g,' ').trim().slice(0,100);"
        + "var idx=els.length;els.push(e);"
        + "var it={index:idx,tag:tag,text:txt};"
        + "if(type)it.type=type;"
        + "if(e.placeholder)it.placeholder=e.placeholder;"
        + "if(e.href)it.href=(''+e.href).slice(0,200);"
        + "items.push(it);}"
        + "window.__chatmEls=els;"
        + "var bodyText=(document.body?document.body.innerText:'')||'';"
        + "return JSON.stringify({status:'success',url:location.href,title:document.title,"
        + "text:bodyText.replace(/\\n{3,}/g,'\\n\\n').slice(0,8000),elements:items});"
        + "}catch(err){return JSON.stringify({status:'error',error:''+err});}})()";

    /** Gemini function declarations for browser tools. */
    public static JSONArray declarations() throws Exception {
        JSONArray d = new JSONArray();
        d.put(decl("browser_open",
            "Open a website in the in-app browser panel (user can see it). Returns page title, text and clickable elements with indexes.",
            props(new String[][]{{"url", "string", "Full URL or domain, e.g. https://example.com"}}, new String[]{"url"})));
        d.put(decl("browser_read",
            "Read current browser page: title, URL, visible text, and elements (links/buttons/inputs) with indexes for click/type.",
            props(new String[][]{}, new String[]{})));
        d.put(decl("browser_click",
            "Click a link/button by element index (from browser_read) or visible text. For submit/post/buy/login buttons use browser_submit instead (needs user approval).",
            props(new String[][]{{"index", "integer", "Element index"}, {"text", "string", "Visible text"}}, new String[]{})));
        d.put(decl("browser_type",
            "Type text into an input by element index or field hint (placeholder/name). Never type passwords — user does that manually. Set submit=true only after approval-worthy submit is intended.",
            props(new String[][]{{"index", "integer", "Element index"}, {"field", "string", "Placeholder/name hint"}, {"text", "string", "Text to type"}, {"submit", "boolean", "Submit form after typing"}}, new String[]{"text"})));
        d.put(decl("browser_submit",
            "Submit a form / click a post, publish, send, buy, pay or login button. Requires user approval card first.",
            props(new String[][]{{"index", "integer", "Element index"}, {"text", "string", "Visible text"}}, new String[]{})));
        d.put(decl("browser_scroll",
            "Scroll the browser page up or down, then read it.",
            props(new String[][]{{"direction", "string", "down or up"}, {"amount", "integer", "Pixels, default 700"}}, new String[]{})));
        d.put(decl("browser_back", "Go back in the browser, then read the page.",
            props(new String[][]{}, new String[]{})));
        d.put(decl("browser_close", "Close/hide the browser panel.",
            props(new String[][]{}, new String[]{})));
        return d;
    }

    private static JSONObject decl(String name, String desc, JSONObject params) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", name); o.put("description", desc); o.put("parameters", params);
        return o;
    }

    private static JSONObject props(String[][] fields, String[] required) throws Exception {
        JSONObject p = new JSONObject();
        p.put("type", "object");
        JSONObject pr = new JSONObject();
        for (String[] f : fields) {
            JSONObject s = new JSONObject();
            s.put("type", f[1]); s.put("description", f[2]);
            pr.put(f[0], s);
        }
        p.put("properties", pr);
        if (required.length > 0) {
            JSONArray r = new JSONArray();
            for (String s : required) r.put(s);
            p.put("required", r);
        }
        return p;
    }

    public static boolean isBrowserTool(String name) {
        return name != null && name.startsWith("browser_");
    }

    /** Tools that always need the approval card. */
    public static boolean needsApproval(String name, JSONObject args) {
        if ("browser_submit".equals(name)) return true;
        String flat = args == null ? "" : args.toString().toLowerCase();
        if ("browser_type".equals(name) && args != null && args.optBoolean("submit", false))
            return true;
        if ("browser_click".equals(name) || "browser_type".equals(name)) {
            String[] sensitive = {"submit", "post", "publish", "send", "buy", "pay",
                    "checkout", "login", "sign in", "delete", "confirm", "order",
                    "পোস্ট", "পাঠাও", "কিন", "লগইন"};
            for (String s : sensitive) if (flat.contains(s)) return true;
        }
        return false;
    }
}
