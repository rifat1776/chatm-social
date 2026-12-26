package com.rifat.chatmsocial;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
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
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.Environment;
import java.util.ArrayList;
import java.util.List;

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
    public interface CloseListener { void onBrowserClosedByUser(); }
    public interface LoginListener { void onLoginState(String site, String state, String url); }
    private int loginToken;
    private CloseListener closeListener;
    private int generation; // bumped on close: stale AI callbacks die
    private boolean browserOpen;
    private final Runnable reattachTick = new Runnable() {
        public void run() {
            if (!browserOpen) return;
            reattach();
            handler.postDelayed(this, 5000);
        }
    };
    public void setCloseListener(CloseListener l) { closeListener = l; }
    /** setContentView() on screen change detaches the overlay and Chromium
     *  pauses media in a detached WebView — put it back on top. */
    public void reattach() {
        if (overlay == null || !browserOpen) return;
        try {
            ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
            if (content == null) return;
            if (overlay.getParent() != content) {
                if (overlay.getParent() instanceof ViewGroup)
                    ((ViewGroup) overlay.getParent()).removeView(overlay);
                content.addView(overlay, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
            // Already attached: touch NOTHING. bringToFront/onResume every
            // second made Chromium flip page visibility -> YouTube
            // pause/resume stutter while minimized.
            if (overlay.getVisibility() != View.VISIBLE)
                overlay.setVisibility(View.VISIBLE);
        } catch (Exception ignored) {}
    }

    private static final int BG = 0xFF120E2A;
    private static final int CARD = 0xFF262052;
    private static final int ALT = 0xFF1B1740;
    private static final int STROKE = 0xFF4C3F8F;
    private static final int LIGHT = 0xFFF1EFFF;
    private static final int HINT = 0xFF9A92C4;


    /** WebView that never reports itself hidden while browser is open:
     *  Chromium pauses media on window/visibility hide; swallowing those
     *  events keeps music playing minimized/background at full speed. */
    class KeepAliveWebView extends WebView {
        KeepAliveWebView(Context c) { super(c); }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            if (visibility != View.VISIBLE && browserOpen) return;
            super.onWindowVisibilityChanged(visibility);
        }
        @Override public void dispatchWindowVisibilityChanged(int visibility) {
            if (visibility != View.VISIBLE && browserOpen) return;
            super.dispatchWindowVisibilityChanged(visibility);
        }
        @Override protected void onVisibilityChanged(View changed, int visibility) {
            if (visibility != View.VISIBLE && browserOpen) return;
            super.onVisibilityChanged(changed, visibility);
        }
        @Override public void dispatchWindowFocusChanged(boolean hasFocus) {
            if (!hasFocus && browserOpen) return;
            super.dispatchWindowFocusChanged(hasFocus);
        }
        @Override public void onWindowFocusChanged(boolean hasFocus) {
            if (!hasFocus && browserOpen) return;
            super.onWindowFocusChanged(hasFocus);
        }
        // Maximal: WebView.onPause()/pauseTimers() pause media+JS - while
        // the browser is open they are swallowed entirely.
        @Override public void onPause() { if (!browserOpen) super.onPause(); }
        @Override public void pauseTimers() { if (!browserOpen) super.pauseTimers(); }
    }
    public boolean isOpenForPip() { return browserOpen && !minimized; }
    /** Wire notification/lock-screen media controls to this browser. */
    private void wireServiceActions() {
        BrowserService.setActions(
            new Runnable() { public void run() { handler.post(new Runnable() {
                public void run() {
                    for (WebView w : tabs) { try { w.evaluateJavascript(
                        "window.__chatmAllowPause=false;window.__chatmWasPlaying=true;"
                        +"document.querySelectorAll('video,audio').forEach(function(v){"
                        +"var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});});'ok'",
                        null); } catch (Exception ignored) {} }
                }}); } },
            new Runnable() { public void run() { handler.post(new Runnable() {
                public void run() {
                    for (WebView w : tabs) { try { w.evaluateJavascript(
                        "window.__chatmAllowPause=true;window.__chatmWasPlaying=false;"
                        +"document.querySelectorAll('video,audio').forEach(function(v){v.pause();});'ok'",
                        null); } catch (Exception ignored) {} }
                }}); } },
            new Runnable() { public void run() { handler.post(new Runnable() {
                public void run() { closePanel(); } }); } });
    }
    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout overlay;
    private WebView web;
    private EditText urlView;
    private FrameLayout webWrap;
    private LinearLayout tabBar;
    private final List<WebView> tabs=new ArrayList<WebView>();
    private int activeTab=0;
    private boolean desktopMode;
    private Button desktopBtn;
    private final List<String> visited=new ArrayList<String>();
    private TextView statusView;
    private ProgressBar progress;
    private Callback pendingLoad;
    private int loadToken;
    private boolean pageLoading;
    private boolean mediaTask; // playing media = website task running
    private LinearLayout panel;
    private FrameLayout panelWrap;
    private Button modeBtn;
    private Button fullBtn;
    private boolean userControl; // false=Auto (AI), true=user manual
    private boolean fullscreen;
    private TextView bubble;
    private FrameLayout bubbleWrap;
    private TextView closeZone;
    private boolean minimized;
    private boolean appPaused;
    private boolean pendingAutoplay;
    private int savedW, savedH, savedX, savedY;
    public boolean isUserControl(){return userControl;}

    public BrowserTool(Activity activity) { this.activity = activity; }

    private int dp(int v) {
        return (int) (v * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    public boolean isVisible() {
        return overlay != null && overlay.getVisibility() == View.VISIBLE && !minimized;
    }
    public boolean isMinimized(){ return minimized; }

    /** Hide panel (keep page). Returns true if it was visible. */
    public boolean hideIfVisible() {
        if (!isVisible()) return false;
        minimize();
        return true;
    }
    public void minimize(){
        ensurePanel();
        browserOpen=true;
        minimized=true;
        // Keep panel full-size + VISIBLE so geometry/IntersectionObserver
        // still see the player, and KeepAliveWebView swallows visibility
        // events so Chromium never pauses media. Alpha 0 (not 0.01): a
        // full-screen video surface composited at 1% alpha behind the chat
        // every frame was a major minimize-stutter source on low-end GPUs;
        // alpha does not affect visibility/IO, so playback stays smooth.
        panelWrap.setVisibility(View.VISIBLE);
        panelWrap.setAlpha(0f);
        panelWrap.setScaleX(1f); panelWrap.setScaleY(1f);
        panelWrap.setClickable(false);
        if (bubbleWrap != null) bubbleWrap.setVisibility(View.VISIBLE);
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
        if (bubbleWrap != null) bubbleWrap.bringToFront();
        applyStateAll();
        wireServiceActions();
        BrowserService.start(activity);
        handler.removeCallbacks(reattachTick);
        handler.postDelayed(reattachTick, 5000);
    }
    /** Single JS injection per tab (was 3 evaluateJavascript calls per
     *  state change): installs event-driven keep-alive once, sets flags
     *  from native state, one scan for already-playing media. No timers. */
    private void applyState(WebView w){
        boolean bg = minimized || appPaused || w != web;
        try{ w.evaluateJavascript(KEEP_ALIVE_JS
            +";window.__chatmKeepAlive=true;window.__chatmBackground="+bg+";"
            +"try{var vs=document.querySelectorAll('video,audio');"
            +"for(var i=0;i<vs.length;i++)if(!vs[i].paused&&!vs[i].ended)"
            +"window.__chatmWasPlaying=true;}catch(e){}'ok'",null);
        }catch(Exception ignored){}
    }
    private void applyStateAll(){ for(WebView w: tabs) applyState(w); }
    public void onAppPause(){
        // App backgrounded: same treatment as minimize — never pause media.
        if (!browserOpen) return;
        appPaused = true;
        applyStateAll();
        BrowserService.start(activity);
    }
    public void restore(){
        ensurePanel();
        browserOpen=true;
        minimized=false;
        if (bubbleWrap != null) bubbleWrap.setVisibility(View.GONE);
        panelWrap.setVisibility(View.VISIBLE);
        panelWrap.setAlpha(1f);
        panelWrap.setScaleX(1f); panelWrap.setScaleY(1f);
        panelWrap.setClickable(true);
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
        applyStateAll();
        fitPageSettled();
    }
    public void onAppResume(){
        appPaused = false;
        reattach();
        if (browserOpen) applyStateAll();
    }
    private final Runnable fitTick = new Runnable() {
        public void run() { fitPage(); }
    };
    private long lastFitMs;
    private boolean resizing;
    private float lastScale=-1f;
    private void fitPageSoon() {
        // Throttle, don't debounce-cancel: page must track the drag live.
        long now = System.currentTimeMillis();
        if (now - lastFitMs >= 16) { fitPage(); return; }
        handler.removeCallbacks(fitTick);
        handler.postDelayed(fitTick, 17);
    }
    /** Re-apply after layout settles (resize end / fullscreen / restore). */
    private void fitPageSettled() {
        fitPage();
        handler.postDelayed(fitTick, 120);
        handler.postDelayed(fitTick, 350);
    }
    /** Whole page fits ANY resized window, strongest method: native view
     *  transform, not CSS. CSS zoom/meta initial-scale proved unreliable
     *  (YouTube resets/ignores them -> page stayed screen-width and the
     *  small window showed a cropped part). Now every tab WebView stays
     *  laid out at full phone-screen width (exactly like fullscreen) and
     *  is scaled down with setScaleX/Y to the panel size, pivot top-left,
     *  clipped by webWrap. Deterministic at every size, touch coordinates
     *  are transformed by Android automatically. */
    private void fitPage(){
        if(web==null || panelWrap==null || webWrap==null) return;
        lastFitMs = System.currentTimeMillis();
        try{
            int screenPx = activity.getResources().getDisplayMetrics().widthPixels;
            ViewGroup.LayoutParams lp = panelWrap.getLayoutParams();
            // Exact measured web area (layout listener refits after every
            // resize frame) so visual size == window size: no crop, no gap.
            int panelPx = webWrap.getWidth() > 0 ? webWrap.getWidth()
                    : ((lp != null && lp.width > 0) ? lp.width - dp(16) : screenPx - dp(16));
            int layoutW0 = desktopMode ? Math.max(screenPx, dp(980)) : screenPx;
            float scale = Math.max(0.08f, Math.min(1f, (float) panelPx / layoutW0));
            int webAreaH = webWrap.getHeight() > 0 ? webWrap.getHeight()
                    : Math.max(dp(120), ((lp != null && lp.height > 0) ? lp.height : panelWrap.getHeight()) - dp(205));
            int layoutW = layoutW0;
            int layoutH = Math.round(webAreaH / scale);
            for (WebView w : tabs) {
                ViewGroup.LayoutParams wlp = w.getLayoutParams();
                if (wlp == null) continue;
                if (wlp.width != layoutW || wlp.height != layoutH) {
                    wlp.width = layoutW; wlp.height = layoutH;
                    w.setLayoutParams(wlp);
                }
                w.setPivotX(0f); w.setPivotY(0f);
                w.setScaleX(scale); w.setScaleY(scale);
            }
            webWrap.setClipChildren(true);
            // CSS zoom must stay 1 now (native transform does the fitting);
            // keep viewport sane + no horizontal overflow.
            String js = "(function(){try{"
                +"var m=document.querySelector('meta[name=viewport]');"
                +"if(!m){m=document.createElement('meta');m.name='viewport';"
                +"(document.head||document.documentElement).appendChild(m);}"
                +"var want='width=device-width, initial-scale=1, maximum-scale=5, user-scalable=yes';"
                +"if(m.getAttribute('content')!==want)m.setAttribute('content',want);"
                +"var de=document.documentElement;"
                +"if(de.style.zoom&&de.style.zoom!=='1')de.style.zoom='1';"
                +"var st=document.getElementById('__chatm_fit');"
                +"if(!st){st=document.createElement('style');st.id='__chatm_fit';"
                +"(document.head||document.documentElement).appendChild(st);"
                +"st.textContent='html,body{max-width:100%!important;overflow-x:hidden!important}"
                +"img,video,iframe{max-width:100%!important}';}"
                +"if(window.__chatmFitTimer){clearInterval(window.__chatmFitTimer);"
                +"window.__chatmFitTimer=null;}"
                +"}catch(e){}return 'ok';})()";
            if (!resizing && Math.abs(scale-lastScale)>0.001f) web.evaluateJavascript(js, null);
            lastScale=scale;
        }catch(Exception ignored){}
    }
    // Event-driven only: NO setInterval polling. The old 500ms timer
    // (querySelectorAll + play() + playbackRate writes) fought YouTube's
    // player and caused heavy minimize stutter. Pause is blocked at the
    // prototype and resumed instantly in the pause event if it slips by.
    private static final String KEEP_ALIVE_JS =
        "(function(){if(window.__chatmKA2)return 'ok';window.__chatmKA2=true;"
        +"try{Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});"
        +"Object.defineProperty(document,'webkitHidden',{configurable:true,get:function(){return false;}});"
        +"Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});"
        +"Object.defineProperty(document,'webkitVisibilityState',{configurable:true,get:function(){return 'visible';}});"
        +"document.hasFocus=function(){return true;};}catch(e){}"
        +"['visibilitychange','webkitvisibilitychange','freeze','pagehide'].forEach(function(n){"
        +"document.addEventListener(n,function(e){e.stopImmediatePropagation();},true);});"
        // Fake IntersectionObserver: player always 'intersecting' even minimized.
        +"try{var OIO=window.IntersectionObserver;"
        +"window.IntersectionObserver=function(cb,opts){"
        +"var io=new OIO(function(entries){entries.forEach(function(en){"
        +"try{Object.defineProperty(en,'isIntersecting',{get:function(){return true;}});"
        +"Object.defineProperty(en,'intersectionRatio',{get:function(){return 1;}});}catch(x){}});"
        +"cb(entries,io);},opts);return io;};"
        +"window.IntersectionObserver.prototype=OIO.prototype;}catch(e){}"
        +"try{if(navigator.mediaSession)navigator.mediaSession.playbackState='playing';}catch(e){}"
        +"document.addEventListener('playing',function(e){window.__chatmWasPlaying=true;},true);"
        +"document.addEventListener('ended',function(e){window.__chatmWasPlaying=false;},true);"
        +"document.addEventListener('pause',function(e){"
        +"if(window.__chatmKeepAlive&&window.__chatmBackground&&window.__chatmWasPlaying&&!window.__chatmAllowPause){"
        +"var v=e.target;try{var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}catch(x){}}},true);"
        +"try{var op=HTMLMediaElement.prototype.pause;"
        +"HTMLMediaElement.prototype.pause=function(){"
        +"if(window.__chatmKeepAlive&&window.__chatmBackground&&window.__chatmWasPlaying&&!window.__chatmAllowPause)return;"
        +"return op.apply(this,arguments);};}catch(e){}"
        +"return 'ok';})()";
    // Autoplay helper: on YouTube results click first video, on watch page
    // press play. Polls briefly only until playback starts, then stops.
    private static final String AUTOPLAY_JS =
        "(function(){if(window.__chatmAutoplay)return 'ok';window.__chatmAutoplay=true;"
        +"var tries=0;var t=setInterval(function(){tries++;"
        +"if(tries>40){clearInterval(t);return;}"
        +"try{"
        +"if(location.pathname.indexOf('/results')===0||location.pathname.indexOf('/search')>=0||location.search.indexOf('search_query')>=0){"
        +"var a=document.querySelector('a[href*=\"/watch?v=\"],a[href*=\"/video/\"],a[href*=\"/reel/\"]');"
        +"var v0=document.querySelector('video');"
        +"if(v0&&!v0.paused){clearInterval(t);return;}"
        +"if(a&&location.hostname.indexOf('youtube')>=0){clearInterval(t);window.__chatmAutoplay=false;a.click();return;}"
        +"if(v0){var p0=v0.play();if(p0&&p0.catch)p0.catch(function(){});return;}}"
        +"if(location.hostname.indexOf('youtube')>=0&&location.pathname==='/'){"
        +"var h=document.querySelector('a[href*=\"/watch?v=\"]');"
        +"if(h){clearInterval(t);window.__chatmAutoplay=false;h.click();}return;}"
        +"var v=document.querySelector('video');"
        +"if(v){if(!v.paused){clearInterval(t);return;}"
        +"var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});"
        +"var b=document.querySelector('.ytp-play-button,button[aria-label*=Play]');"
        +"if(b&&v.paused)b.click();}"
        +"}catch(e){}},250);return 'ok';})()";
    private void maybeAutoplay(WebView v, String url){
        if(!pendingAutoplay || v != web || url == null) return;
        try{ v.evaluateJavascript(AUTOPLAY_JS,null); }catch(Exception ignored){}
        if(url.contains("/watch") || url.contains("youtu.be/"))
            pendingAutoplay = false;
    }
    public String currentUrl(){ return web == null ? "" : (web.getUrl() == null ? "" : web.getUrl()); }
    /** Instant open from a one-line chat command: no AI round-trip. */
    /** One website task running -> new tab; idle -> reuse current tab. */
    private void prepareTabForTask(){
        ensurePanel();
        if(pageLoading || pendingLoad!=null || mediaTask || pendingAutoplay){
            newTab(null); // previous task keeps running in its tab
        }
    }
    public void openInstant(String url, boolean play, String status){
        prepareTabForTask();
        showPanel();
        mediaTask=play;
        setUserControl(false);
        pendingAutoplay = play;
        if(statusView != null && status != null) statusView.setText(ui(status));
        pageLoading = true;
        web.loadUrl(normalizeUrl(url));
    }
    /** Play whatever is already open (first result / current video). */
    public void playCurrent(){
        showPanel();
        setUserControl(false);
        pendingAutoplay = true;
        if(statusView != null) statusView.setText(ui("▶ চালাচ্ছি…"));
        try{ web.evaluateJavascript(AUTOPLAY_JS,null); }catch(Exception ignored){}
    }
    public void pauseCurrent(){
        mediaTask=false; pendingAutoplay=false;
        try{ web.evaluateJavascript(
            "window.__chatmAllowPause=true;window.__chatmWasPlaying=false;"
            +"document.querySelectorAll('video,audio').forEach(function(v){v.pause();});'ok'",
            null); }catch(Exception ignored){}
        if(statusView != null) statusView.setText(ui("⏸️ থামানো হয়েছে"));
    }
    /** Open a login page and try: user gets touch control at once (only
     *  they can type password/OTP/CAPTCHA); probe reports the real state:
     *  logged_in / password / captcha / qr / unknown. */
    public void openLogin(final String site, String url, final LoginListener listener){
        prepareTabForTask();
        showPanel();
        pendingAutoplay = false;
        pageLoading = true;
        web.loadUrl(normalizeUrl(url));
        setUserControl(true);
        if(statusView != null) statusView.setText(ui("🔐 " + site + " login — password আপনি নিজে দিন"));
        final int token = ++loginToken;
        final int[] tries = {0};
        final Runnable[] probe = new Runnable[1];
        probe[0] = new Runnable(){ public void run(){
            if(token != loginToken || listener == null) return;
            tries[0]++;
            final String js = "(function(){try{"
                +"var t=(document.body?document.body.innerText:'').toLowerCase();"
                +"var pw=document.querySelector('input[type=password]');"
                +"var cap=document.querySelector('iframe[src*=recaptcha],iframe[src*=hcaptcha],.g-recaptcha')"
                +"||t.indexOf('verify you are human')>=0||t.indexOf('i am not a robot')>=0;"
                +"var qr=t.indexOf('scan the qr')>=0||t.indexOf('scan qr')>=0||t.indexOf('qr code')>=0&&t.indexOf('whatsapp')>=0;"
                +"var meta=document.querySelector('meta[name=user-login]');"
                +"var out=t.indexOf('sign out')>=0||t.indexOf('log out')>=0||t.indexOf('logout')>=0;"
                +"var u=location.href.toLowerCase();"
                +"var loginUrl=u.indexOf('login')>=0||u.indexOf('signin')>=0||u.indexOf('sign_in')>=0||u.indexOf('/auth')>=0;"
                +"if(cap)return 'captcha'; if(qr)return 'qr';"
                +"if((meta&&meta.content)||out)return 'logged_in';"
                +"if(pw)return 'password';"
                +"var si=t.indexOf('sign in')>=0||t.indexOf('log in')>=0||t.indexOf('login')>=0;"
                +"if(si&&document.readyState==='complete')return 'password';"
                +"if(!loginUrl&&document.readyState==='complete')return 'logged_in';"
                +"return 'loading';}catch(e){return 'loading';}})()";
            try{ web.evaluateJavascript(js, new ValueCallback<String>(){
                public void onReceiveValue(String value){
                    if(token != loginToken) return;
                    String state = value == null ? "loading"
                        : value.replace("\"","");
                    if("loading".equals(state) && tries[0] < 7){
                        handler.postDelayed(probe[0], 1500); return;
                    }
                    if("loading".equals(state)) state = "unknown";
                    listener.onLoginState(site, state, currentUrl());
                }}); }catch(Exception e){
                if(tries[0] < 7) handler.postDelayed(probe[0], 1500);
                else listener.onLoginState(site, "unknown", currentUrl());
            }
        }};
        handler.postDelayed(probe[0], 1800);
    }
    /** Auto-open YouTube search (or home) and optionally play first result.
     *  Called directly from chat intent detection - no manual step. */
    public void openYouTube(String query, boolean play){
        prepareTabForTask();
        showPanel();
        mediaTask=play;
        setUserControl(false);
        pendingAutoplay = play;
        String url;
        if(query == null || query.trim().isEmpty()) url = "https://www.youtube.com/";
        else {
            try{ url = "https://www.youtube.com/results?search_query="
                    + java.net.URLEncoder.encode(query.trim(), "UTF-8"); }
            catch(Exception e){ url = "https://www.youtube.com/"; }
        }
        if(statusView != null) statusView.setText(ui("▶ YouTube খুলছে…"));
        pageLoading = true;
        web.loadUrl(url);
    }
    /** Auto-open any URL/search from chat intent detection. */
    public void openAutoUrl(String url){
        prepareTabForTask();
        showPanel();
        setUserControl(false);
        pendingAutoplay = url != null && url.contains("youtube.com/watch");
        pageLoading = true;
        web.loadUrl(normalizeUrl(url));
    }
    public void showPanel() {
        ensurePanel();
        browserOpen=true;
        minimized=false;
        if(bubbleWrap!=null) bubbleWrap.setVisibility(View.GONE);
        if(panelWrap!=null){ panelWrap.setVisibility(View.VISIBLE);
            panelWrap.setAlpha(1f); panelWrap.setScaleX(1f); panelWrap.setScaleY(1f); }
        BrowserService.start(activity);
        reattach();
        handler.removeCallbacks(reattachTick);
        handler.postDelayed(reattachTick, 5000);
        applyStateAll();
        fitPageSoon();
        if (web.getUrl() == null) {
            web.loadDataWithBaseURL(null,
                    "<html><body style='background:#120E2A;color:#F1EFFF;"
                    + "font-family:sans-serif;padding:24px'>"
                    + "<h3>🌐 " + ui("Browser") + "</h3>"
                    + "</body></html>", "text/html", "UTF-8", null);
        }
    }

    private String ui(String s) {
        boolean en = !"bn".equals(activity.getSharedPreferences("chatm", android.content.Context.MODE_PRIVATE)
                .getString("app_language", "en"));
        return Lang.ui(s, en);
    }
    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(activity);
        t.setText(ui(s)); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button smallBtn(String s) {
        Button b = new Button(activity);
        b.setText(ui(s)); b.setTextColor(Color.WHITE); b.setTextSize(14);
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

    // Small side icons (manual/fullscreen/minimize/close): compact, no clutter.
    private Button tinyBtn(String s) {
        Button b = smallBtn(s);
        b.setTextSize(12);
        b.setPadding(dp(2), dp(1), dp(2), dp(1));
        b.setAlpha(0.9f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(32), dp(32));
        lp.setMargins(dp(1), 0, dp(1), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void ensurePanel() {
        if (overlay != null) return;
        overlay = new FrameLayout(activity);
        overlay.setBackgroundColor(0x00000000);
        overlay.setClickable(false); overlay.setFocusable(false);
        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(BG); pbg.setCornerRadius(dp(18)); pbg.setStroke(dp(1), STROKE);
        panel.setBackground(pbg);
        panel.setPadding(dp(8), dp(8), dp(8), dp(8));
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        int sh = activity.getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                (int)(sw*0.82f), (int)(sh*0.55f), Gravity.TOP|Gravity.END);
        plp.setMargins(dp(8), dp(64), dp(8), dp(8));
        panel.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("🌐 Browser", 15, LIGHT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        makeDraggable(head);
        modeBtn = tinyBtn("✋");
        modeBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ setUserControl(!userControl); }});
        head.addView(modeBtn);
        fullBtn = tinyBtn("⛶");
        fullBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ toggleFullscreen(); }});
        head.addView(fullBtn);
        Button hide = tinyBtn("—");
        hide.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { minimize(); }
        });
        head.addView(hide);
        Button close = tinyBtn("✕");
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closePanel(); }
        });
        head.addView(close);
        panel.addView(head);

        urlView = new EditText(activity);
        urlView.setTextSize(12); urlView.setTextColor(LIGHT); urlView.setHintTextColor(HINT);
        urlView.setHint(ui("URL বা search লিখুন…")); urlView.setSingleLine(true);
        urlView.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        GradientDrawable abg=new GradientDrawable(); abg.setColor(ALT); abg.setCornerRadius(dp(14)); abg.setStroke(dp(1),STROKE);
        urlView.setBackground(abg); urlView.setPadding(dp(10),dp(6),dp(10),dp(6));
        urlView.setOnEditorActionListener(new TextView.OnEditorActionListener(){
            public boolean onEditorAction(TextView v,int id,android.view.KeyEvent e){
                String q=v.getText().toString().trim(); if(q.isEmpty()) return true;
                setUserControl(false);
                if(q.contains(".") && !q.contains(" ")) web.loadUrl(normalizeUrl(q));
                else { try{ web.loadUrl("https://www.google.com/search?q="+java.net.URLEncoder.encode(q,"UTF-8")); }catch(Exception ex){} }
                return true; }});
        panel.addView(urlView);
        LinearLayout tools=new LinearLayout(activity); tools.setOrientation(LinearLayout.HORIZONTAL);
        Button back=smallBtn("←"); back.setOnClickListener(new View.OnClickListener(){public void onClick(View v){if(web.canGoBack())web.goBack();}}); tools.addView(back);
        Button fwd=smallBtn("→"); fwd.setOnClickListener(new View.OnClickListener(){public void onClick(View v){if(web.canGoForward())web.goForward();}}); tools.addView(fwd);
        Button reload=smallBtn("↻"); reload.setOnClickListener(new View.OnClickListener(){public void onClick(View v){web.reload();}}); tools.addView(reload);
        Button find=smallBtn("🔍"); find.setOnClickListener(new View.OnClickListener(){public void onClick(View v){findInPage();}}); tools.addView(find);
        desktopBtn=smallBtn("🖥"); desktopBtn.setOnClickListener(new View.OnClickListener(){public void onClick(View v){toggleDesktop();}}); tools.addView(desktopBtn);
        Button hist=smallBtn("🕘"); hist.setOnClickListener(new View.OnClickListener(){public void onClick(View v){showVisited();}}); tools.addView(hist);
        Button shot=smallBtn("📷"); shot.setOnClickListener(new View.OnClickListener(){public void onClick(View v){screenshot();}}); tools.addView(shot);
        Button zin=smallBtn("＋"); zin.setOnClickListener(new View.OnClickListener(){public void onClick(View v){web.zoomIn();}}); tools.addView(zin);
        Button zout=smallBtn("－"); zout.setOnClickListener(new View.OnClickListener(){public void onClick(View v){web.zoomOut();}}); tools.addView(zout);
        Button batt=smallBtn("🔋"); batt.setOnClickListener(new View.OnClickListener(){public void onClick(View v){requestBatteryExemption();}}); tools.addView(batt);
        HorizontalScrollView tscroll=new HorizontalScrollView(activity); tscroll.addView(tools); panel.addView(tscroll);
        tabBar=new LinearLayout(activity); tabBar.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView tabScroll=new HorizontalScrollView(activity); tabScroll.addView(tabBar); panel.addView(tabScroll);

        progress = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        panel.addView(progress);

        web = new KeepAliveWebView(activity);
        web.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        web.setInitialScale(0);
        if (Build.VERSION.SDK_INT >= 26)
            web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setLoadsImagesAutomatically(true);
        ws.setBlockNetworkImage(false);
        ws.setBlockNetworkLoads(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUserAgentString(browserUA());
        ws.setOffscreenPreRaster(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setSupportMultipleWindows(false);
        ws.setTextZoom(100);
        ws.setLoadWithOverviewMode(false);
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        ws.setSaveFormData(false);
        ws.setGeolocationEnabled(false);
        web.setKeepScreenOn(true);
        if (Build.VERSION.SDK_INT >= 26) ws.setSafeBrowsingEnabled(true);
        if (Build.VERSION.SDK_INT >= 26)
            web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setDownloadListener(new android.webkit.DownloadListener() {
            public void onDownloadStart(String url, String ua, String cd, String mime, long len) { startDownload(url, ua, cd, mime); }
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
                applyState(v); // earliest injection, before site scripts settle
                pageLoading = true;
                urlView.setText(url == null ? "" : url);
            }
            public void doUpdateVisitedHistory(WebView v, String url, boolean isReload) {
                // SPA navigation (YouTube): re-apply native flags + autoplay
                // + fit, event-driven instead of timers.
                applyState(v); maybeAutoplay(v,url);
                if(v==web && !minimized) fitPageSoon();
            }
            public void onPageFinished(WebView v, String url) {
                pageLoading = false;
                if(url!=null && url.startsWith("http") && !visited.contains(url)){ visited.add(0,url); if(visited.size()>50) visited.remove(visited.size()-1); }
                refreshTabBar();
                urlView.setText(url == null ? "" : url);
                applyState(v); maybeAutoplay(v,url);
                if(v==web && !minimized) fitPageSoon();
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
        web.setOnTouchListener(new View.OnTouchListener(){
            public boolean onTouch(View v, MotionEvent e){ return minimized ? false : !userControl; }});
        webWrap=new FrameLayout(activity);
        webWrap.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
        web.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
        webWrap.addView(web); panel.addView(webWrap);
        tabs.add(web); activeTab=0; refreshTabBar();

        statusView = label("", 12, HINT, false);
        statusView.setSingleLine(true);
        statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView.setPadding(dp(4), dp(5), dp(4), 0);
        panel.addView(statusView);

        panelWrap = new FrameLayout(activity) {
            // Minimized panel is alpha 0.01 but still laid out: swallow its
            // touches so invisible buttons/WebView never steal chat taps.
            @Override public boolean onInterceptTouchEvent(MotionEvent e) { return minimized; }
            @Override public boolean onTouchEvent(MotionEvent e) { return minimized; }
        };
        panelWrap.setLayoutParams(plp);
        panelWrap.setElevation(dp(12));
        // Exact fit on every real layout change (resize/fullscreen/rotate):
        // whole page scaled into the window, never cropped.
        panelWrap.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int bo,
                    int ol, int ot, int orr, int ob) {
                if (!minimized && browserOpen
                        && (r - l != orr - ol || bo - t != ob - ot))
                    fitPageSoon();
            }
        });
        panelWrap.addView(panel);
        // Corner-drag grips (bottom-right + bottom-left), small professional.
        for (int corner = 0; corner < 2; corner++) {
            TextView grip = label("⤡", 16, LIGHT, true);
            grip.setGravity(Gravity.CENTER);
            if (corner == 1) grip.setScaleX(-1f);
            GradientDrawable gbg = new GradientDrawable();
            gbg.setColor(0xE64C1D95); gbg.setCornerRadius(dp(12));
            gbg.setStroke(dp(1), STROKE);
            grip.setBackground(gbg); grip.setElevation(dp(6));
            FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(38), dp(38),
                    Gravity.BOTTOM | (corner == 0 ? Gravity.END : Gravity.START));
            glp.setMargins(dp(4), dp(4), dp(4), dp(4));
            grip.setLayoutParams(glp);
            makeResizable(grip, corner == 1);
            panelWrap.addView(grip);
        }
        // Small +/- resize card, proportional step, no extra text.
        LinearLayout step = new LinearLayout(activity);
        step.setOrientation(LinearLayout.HORIZONTAL);
        step.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0xE6262052); sbg.setCornerRadius(dp(16));
        sbg.setStroke(dp(1), STROKE);
        step.setBackground(sbg); step.setElevation(dp(6));
        step.setPadding(dp(2), dp(1), dp(2), dp(1));
        for (int i = 0; i < 2; i++) {
            final float f = i == 0 ? 0.85f : 1.18f;
            TextView b = label(i == 0 ? "−" : "＋", 15, Color.WHITE, true);
            b.setGravity(Gravity.CENTER);
            b.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(28)));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { stepResize(f); }
            });
            step.addView(b);
        }
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        slp.setMargins(dp(4), dp(4), dp(4), dp(6));
        step.setLayoutParams(slp);
        panelWrap.addView(step);
        overlay.addView(panelWrap);
        bubble = label("🌐", 24, LIGHT, true);
        bubble.setGravity(Gravity.CENTER);
        GradientDrawable bbg=new GradientDrawable();
        bbg.setShape(GradientDrawable.OVAL); bbg.setColor(0xFF7C3AED);
        bbg.setStroke(dp(2), STROKE);
        bubble.setBackground(bbg);
        bubbleWrap = new FrameLayout(activity);
        bubbleWrap.setElevation(dp(14));
        FrameLayout.LayoutParams blp=new FrameLayout.LayoutParams(dp(62),dp(62),
                Gravity.END|Gravity.CENTER_VERTICAL);
        blp.setMargins(dp(6),dp(6),dp(6),dp(6));
        bubbleWrap.setLayoutParams(blp);
        bubble.setLayoutParams(new FrameLayout.LayoutParams(dp(54),dp(54),
                Gravity.BOTTOM|Gravity.START));
        bubbleWrap.addView(bubble);
        TextView bubbleClose = label("✕", 12, Color.WHITE, true);
        bubbleClose.setGravity(Gravity.CENTER);
        GradientDrawable bcbg=new GradientDrawable();
        bcbg.setShape(GradientDrawable.OVAL); bcbg.setColor(0xFFDC2626);
        bcbg.setStroke(dp(1), 0xFFFFFFFF);
        bubbleClose.setBackground(bcbg);
        bubbleClose.setLayoutParams(new FrameLayout.LayoutParams(dp(22),dp(22),
                Gravity.TOP|Gravity.END));
        bubbleClose.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){
                closePanel();
                Toast.makeText(activity,"Browser বন্ধ হয়েছে",Toast.LENGTH_SHORT).show();
            }});
        bubbleWrap.addView(bubbleClose);
        bubbleWrap.setVisibility(View.GONE);
        makeBubbleDraggable(bubbleWrap);
        overlay.addView(bubbleWrap);
        closeZone = label("✕", 18, LIGHT, true);
        closeZone.setGravity(Gravity.CENTER);
        GradientDrawable czbg=new GradientDrawable();
        czbg.setColor(0xCCDC2626); czbg.setCornerRadius(dp(28)); czbg.setStroke(dp(2),0xFFFFFFFF);
        closeZone.setBackground(czbg); closeZone.setElevation(dp(13));
        FrameLayout.LayoutParams czlp=new FrameLayout.LayoutParams(dp(170),dp(56),
                Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        czlp.setMargins(dp(8),dp(8),dp(8),dp(28));
        closeZone.setLayoutParams(czlp); closeZone.setVisibility(View.GONE);
        overlay.addView(closeZone);
        ViewGroup content = (ViewGroup) activity.findViewById(android.R.id.content);
        content.addView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }


    private void refreshTabBar(){
        if(tabBar==null) return; tabBar.removeAllViews();
        tabBar.setPadding(dp(4),dp(3),dp(4),dp(3));
        for(int i=0;i<tabs.size();i++){
            final int idx=i; WebView w=tabs.get(i);
            String t=w.getTitle(); if(t==null||t.isEmpty()) t="Tab "+(i+1);
            if(t.length()>10) t=t.substring(0,10)+"…";
            LinearLayout chip=new LinearLayout(activity);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable cbg=new GradientDrawable();
            cbg.setColor(i==activeTab?0xFF4C1D95:0xFF262052);
            cbg.setCornerRadius(dp(14)); cbg.setStroke(dp(1),0xFF5B4CAD);
            chip.setBackground(cbg); chip.setElevation(dp(2));
            chip.setPadding(dp(8),dp(2),dp(3),dp(2));
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,dp(30));
            clp.setMargins(dp(2),0,dp(2),0); chip.setLayoutParams(clp);
            android.widget.TextView b=new android.widget.TextView(activity);
            b.setText((i==activeTab?"● ":"")+t);
            b.setTextColor(Color.WHITE); b.setTextSize(12);
            b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){switchTab(idx);}});
            chip.addView(b);
            android.widget.TextView x=new android.widget.TextView(activity);
            x.setText("−"); x.setTextColor(0xFFFCA5A5); x.setTextSize(15);
            x.setGravity(Gravity.CENTER);
            x.setLayoutParams(new LinearLayout.LayoutParams(dp(24),dp(24)));
            x.setOnClickListener(new View.OnClickListener(){
                public void onClick(View v){ closeTab(idx); }});
            chip.addView(x);
            tabBar.addView(chip);
        }
        android.widget.TextView add=new android.widget.TextView(activity);
        add.setText("＋"); add.setTextColor(Color.WHITE); add.setTextSize(15);
        add.setGravity(Gravity.CENTER);
        GradientDrawable abg=new GradientDrawable(); abg.setShape(GradientDrawable.OVAL);
        abg.setColor(0xFF7C3AED); abg.setStroke(dp(1),0xFF5B4CAD);
        add.setBackground(abg); add.setElevation(dp(2));
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(dp(30),dp(30));
        alp.setMargins(dp(3),0,dp(3),0); add.setLayoutParams(alp);
        add.setOnClickListener(new View.OnClickListener(){public void onClick(View v){newTab(null);}});
        tabBar.addView(add);
    }
    private WebView makeWebView(){
        // Clone settings/clients by creating via ensurePanel's web as template is complex;
        // new tabs reuse same configuration code path below.
        WebView w=new KeepAliveWebView(activity);
        w.setLayerType(View.LAYER_TYPE_HARDWARE,null);
        w.setInitialScale(0);
        if (Build.VERSION.SDK_INT >= 26)
            w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        WebSettings ws=w.getSettings();
        ws.setJavaScriptEnabled(true); ws.setDomStorageEnabled(true); ws.setDatabaseEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT); ws.setLoadsImagesAutomatically(true);
        ws.setBlockNetworkImage(false); ws.setBlockNetworkLoads(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUserAgentString(browserUA()); ws.setOffscreenPreRaster(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true); ws.setTextZoom(100);
        if (Build.VERSION.SDK_INT >= 26) ws.setSafeBrowsingEnabled(true);
        ws.setLoadWithOverviewMode(false); ws.setUseWideViewPort(true);
        ws.setSupportZoom(true); ws.setBuiltInZoomControls(true); ws.setDisplayZoomControls(false);
        ws.setAllowFileAccess(false); ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        ws.setSaveFormData(false);
        if(desktopMode) ws.setUserAgentString(desktopUA());
        CookieManager.getInstance().setAcceptThirdPartyCookies(w,true);
        w.setDownloadListener(new android.webkit.DownloadListener(){
            public void onDownloadStart(String u,String ua,String cd,String mime,long len){startDownload(u,ua,cd,mime);}});
        w.setWebChromeClient(new WebChromeClient(){
            public void onProgressChanged(WebView v,int pr){ if(v==web){progress.setProgress(pr); progress.setVisibility(pr>=100?View.GONE:View.VISIBLE);} }
            public void onReceivedTitle(WebView v,String t){ refreshTabBar(); if(v==web&&t!=null) statusView.setText(t); }
        });
        w.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                String u=req.getUrl().toString();
                if(u.startsWith("http://")||u.startsWith("https://")) return false;
                Toast.makeText(activity,"⚠️ এই link app-এ খুলবে না",Toast.LENGTH_SHORT).show(); return true; }
            public void onPageStarted(WebView v,String url,android.graphics.Bitmap f){ applyState(v); if(v==web){pageLoading=true; urlView.setText(url==null?"":url);} }
            public void doUpdateVisitedHistory(WebView v,String url,boolean r){ applyState(v); maybeAutoplay(v,url); if(v==web&&!minimized) fitPageSoon(); }
            public void onPageFinished(WebView v,String url){
                if(url!=null&&url.startsWith("http")&&!visited.contains(url)){visited.add(0,url); if(visited.size()>50)visited.remove(visited.size()-1);}
                refreshTabBar();
                applyState(v); maybeAutoplay(v,url);
                if(v==web && !minimized) fitPageSoon();
                if(v==web){pageLoading=false; urlView.setText(url==null?"":url); finishLoad();} }
            public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){ if(v==web&&req.isForMainFrame()){pageLoading=false; finishLoad();} }
            public void onReceivedSslError(WebView v,SslErrorHandler h,SslError e){ h.cancel(); if(v==web){pageLoading=false; finishLoad();} }
        });
        w.setOnTouchListener(new View.OnTouchListener(){public boolean onTouch(View v,MotionEvent e){return minimized?false:!userControl;}});
        return w;
    }
    public void newTab(String url){
        ensurePanel();
        WebView w=makeWebView(); tabs.add(w); switchTab(tabs.size()-1);
        if(url!=null&&!url.isEmpty()){ pageLoading=true; w.loadUrl(normalizeUrl(url)); }
        else w.loadDataWithBaseURL(null,"<html><body style='background:#120E2A;color:#F1EFFF;font-family:sans-serif;padding:24px'><h3>🌐 নতুন Tab</h3><p>উপরে URL/search লিখুন, বা AI-কে বলুন।</p></body></html>","text/html","UTF-8",null);
    }
    private void switchTab(int idx){
        if(idx<0||idx>=tabs.size()) return;
        activeTab=idx; web=tabs.get(idx);
        for(WebView w: tabs){
            if(w.getParent()==null){
                w.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
                webWrap.addView(w);
            }
            // Background tabs stay VISIBLE (alpha 0, no compositing cost)
            // + background flag so music/video keeps playing smoothly.
            w.setVisibility(View.VISIBLE);
            w.setAlpha(w==web && !minimized ? 1f : 0f);
            applyState(w);
        }
        web.bringToFront();
        fitPageSoon();
        if(urlView!=null) urlView.setText(web.getUrl()==null?"":web.getUrl());
        refreshTabBar();
    }
    /** Voice/chat command: switch tab automatically (next/prev/number/title). */
    public String switchTabByCommand(String cmd){
        ensurePanel(); showPanel();
        if(tabs.isEmpty()) return "Browser-এ কোনো tab নেই।";
        String m=cmd==null?"":cmd.toLowerCase(java.util.Locale.US);
        int target=-1;
        if(m.contains("next")||m.contains("পরের")||m.contains("porer")||m.contains("change")||m.contains("বদল")||m.contains("bodla")||m.contains("switch"))
            target=(activeTab+1)%tabs.size();
        if(m.contains("previous")||m.contains("prev")||m.contains("আগের")||m.contains("ager")||m.contains("back tab"))
            target=(activeTab-1+tabs.size())%tabs.size();
        // number: tab 2 / ২ নম্বর / second tab
        String digits=m.replaceAll("[^0-9]"," ").trim();
        if(!digits.isEmpty()){
            try{ int n=Integer.parseInt(digits.split("\\s+")[0]);
                 if(n>=1&&n<=tabs.size()) target=n-1; }catch(Exception ignored){}
        }
        String[] bnNum={"১","২","৩","৪","৫","৬","৭","৮","৯"};
        for(int i=0;i<bnNum.length&&i<tabs.size();i++)
            if(m.contains(bnNum[i])) target=i;
        String[] words={"first","second","third","fourth","fifth"};
        for(int i=0;i<words.length&&i<tabs.size();i++)
            if(m.contains(words[i])) target=i;
        // title/url keyword match wins (e.g. "youtube tab-e jao")
        for(int i=0;i<tabs.size();i++){
            String t=tabs.get(i).getTitle(); String u=tabs.get(i).getUrl();
            String hay=((t==null?"":t)+" "+(u==null?"":u)).toLowerCase(java.util.Locale.US);
            for(String tok:m.split("\\s+")){
                if(tok.length()>=4 && hay.contains(tok)
                   && !tok.equals("tab") && !tok.contains("ট্যাব")) target=i;
            }
        }
        if(target<0) target=(activeTab+1)%tabs.size();
        switchTab(target);
        String t=tabs.get(target).getTitle();
        return "🌐 Tab "+(target+1)+"/"+tabs.size()
            +(t==null||t.isEmpty()?"":" — "+t);
    }
    private void closeTab(int idx){
        if(tabs.size()<=1){ closePanel(); return; }
        WebView w=tabs.remove(idx);
        try{ w.evaluateJavascript("window.__chatmAllowPause=true;"
            +"document.querySelectorAll('video,audio').forEach(function(v){v.pause();});'ok'",null);
        }catch(Exception ignored){}
        w.stopLoading(); w.loadUrl("about:blank"); w.destroy();
        if (idx < activeTab) activeTab--;
        switchTab(Math.max(0,Math.min(activeTab,tabs.size()-1)));
        Toast.makeText(activity,"Tab বন্ধ হয়েছে",Toast.LENGTH_SHORT).show();
    }
    /** Default UA without the "; wv" WebView marker: sites (YouTube)
     *  detect WebView from it and enforce background-pause. */
    private String browserUA(){
        try {
            String ua = WebSettings.getDefaultUserAgent(activity);
            return ua == null ? null : ua.replace("; wv", "");
        } catch (Exception e) { return null; }
    }
    private String desktopUA(){ return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"; }
    private void toggleDesktop(){
        desktopMode=!desktopMode;
        for(WebView w:tabs) w.getSettings().setUserAgentString(desktopMode?desktopUA():browserUA());
        if(desktopBtn!=null) desktopBtn.setText(desktopMode?"📱":"🖥");
        Toast.makeText(activity,desktopMode?"Desktop mode":"Mobile mode",Toast.LENGTH_SHORT).show();
        web.reload();
    }
    private void findInPage(){
        final EditText in=new EditText(activity); in.setHint(ui("খুঁজো…"));
        new AlertDialog.Builder(activity).setTitle("🔍 Page-এ খুঁজো").setView(in)
          .setPositiveButton(ui("খুঁজো"),new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){
              web.setFindListener(new WebView.FindListener(){public void onFindResultReceived(int active,int total,boolean done){
                  if(done) Toast.makeText(activity,total+"টা পাওয়া গেছে",Toast.LENGTH_SHORT).show(); }});
              web.findAllAsync(in.getText().toString()); }})
          .setNeutralButton(ui("পরেরটা"),new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){web.findNext(true);}})
          .setNegativeButton(ui("বন্ধ"),null).show();
    }
    private void showVisited(){
        if(visited.isEmpty()){ Toast.makeText(activity,"History নেই",Toast.LENGTH_SHORT).show(); return; }
        final String[] items=visited.toArray(new String[0]);
        new AlertDialog.Builder(activity).setTitle("🕘 History")
          .setItems(items,new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){ setUserControl(false); web.loadUrl(items[w]); }})
          .setNegativeButton(ui("বন্ধ"),null).show();
    }
    private void startDownload(String url,String ua,String cd,String mime){
        try{
            DownloadManager.Request r=new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime); r.addRequestHeader("User-Agent",ua);
            String cookie=CookieManager.getInstance().getCookie(url);
            if(cookie!=null) r.addRequestHeader("Cookie",cookie);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            String name=android.webkit.URLUtil.guessFileName(url,cd,mime);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name);
            DownloadManager dm=(DownloadManager)activity.getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(r);
            Toast.makeText(activity,"⬇️ Download হচ্ছে: "+name,Toast.LENGTH_LONG).show();
        }catch(Exception e){ Toast.makeText(activity,"Download হলো না",Toast.LENGTH_SHORT).show(); }
    }
    private void screenshot(){
        try{
            android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(
                Math.max(1,web.getWidth()),Math.max(1,web.getHeight()),android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c=new android.graphics.Canvas(bmp); web.draw(c);
            String name="chatm-"+System.currentTimeMillis()+".png";
            if(Build.VERSION.SDK_INT>=29){
                android.content.ContentValues cv=new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,name);
                cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");
                cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,Environment.DIRECTORY_PICTURES+"/ChatM");
                Uri uri=activity.getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,cv);
                java.io.OutputStream out=activity.getContentResolver().openOutputStream(uri);
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out); out.close();
            } else {
                java.io.File dir=new java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),"ChatM");
                dir.mkdirs(); java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(dir,name));
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out); out.close();
            }
            Toast.makeText(activity,"📷 Screenshot save হয়েছে (Pictures/ChatM)",Toast.LENGTH_LONG).show();
        }catch(Exception e){ Toast.makeText(activity,"Screenshot হলো না",Toast.LENGTH_SHORT).show(); }
    }
    /** Ask Android to exempt the app from battery optimization so
     *  background playback is not killed by Doze/OEM savers. */
    public void requestBatteryExemption(){
        try{
            android.os.PowerManager pm=(android.os.PowerManager)
                activity.getSystemService(Context.POWER_SERVICE);
            if(pm!=null && pm.isIgnoringBatteryOptimizations(activity.getPackageName())){
                Toast.makeText(activity,"✅ Battery optimization already off for this app",
                        Toast.LENGTH_SHORT).show(); return;
            }
            android.content.Intent i=new android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:"+activity.getPackageName()));
            activity.startActivity(i);
        }catch(Exception e){
            try{ activity.startActivity(new android.content.Intent(
                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }catch(Exception ignored){}
        }
    }
    private void setUserControl(boolean user){
        userControl=user;
        if(modeBtn!=null) modeBtn.setText(user?"🤖":"✋");
        if(statusView!=null) statusView.setText(ui(""));
    }
    private void toggleFullscreen(){
        if(panelWrap==null) return;
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panelWrap.getLayoutParams();
        if(!fullscreen){
            savedW=lp.width; savedH=lp.height; savedX=lp.leftMargin; savedY=lp.topMargin;
            lp.width=ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height=ViewGroup.LayoutParams.MATCH_PARENT;
            lp.gravity=Gravity.TOP|Gravity.START;
            lp.setMargins(0,0,0,0); fullscreen=true;
            if(fullBtn!=null) fullBtn.setText("🗗");
        } else {
            lp.width=savedW>0?savedW:dp(320); lp.height=savedH>0?savedH:dp(420);
            lp.gravity=Gravity.TOP|Gravity.START;
            lp.setMargins(savedX,savedY,dp(8),dp(8)); fullscreen=false;
            if(fullBtn!=null) fullBtn.setText("⛶");
        }
        panelWrap.setLayoutParams(lp);
        fitPageSettled();
    }
    private void makeDraggable(View handle){
        handle.setOnTouchListener(new View.OnTouchListener(){
            float dx,dy; int startX,startY;
            public boolean onTouch(View v, MotionEvent e){
                if(fullscreen||panelWrap==null) return false;
                FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panelWrap.getLayoutParams();
                if(e.getAction()==MotionEvent.ACTION_DOWN){
                    dx=e.getRawX(); dy=e.getRawY();
                    // convert END gravity to START for free movement
                    lp.gravity=Gravity.TOP|Gravity.START;
                    startX=panelWrap.getLeft(); startY=panelWrap.getTop();
                    lp.leftMargin=startX; lp.topMargin=startY; lp.rightMargin=0;
                    panelWrap.setLayoutParams(lp); return true;
                } else if(e.getAction()==MotionEvent.ACTION_MOVE){
                    int sw=activity.getResources().getDisplayMetrics().widthPixels;
                    int sh=activity.getResources().getDisplayMetrics().heightPixels;
                    lp.leftMargin=Math.max(0,Math.min(sw-dp(80),startX+(int)(e.getRawX()-dx)));
                    lp.topMargin=Math.max(0,Math.min(sh-dp(80),startY+(int)(e.getRawY()-dy)));
                    panelWrap.setLayoutParams(lp); return true;
                }
                return true;
            }});
    }
    private void stepResize(float f){
        if(fullscreen||panelWrap==null) return;
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panelWrap.getLayoutParams();
        int sw=activity.getResources().getDisplayMetrics().widthPixels;
        int sh=activity.getResources().getDisplayMetrics().heightPixels;
        lp.gravity=Gravity.TOP|Gravity.START;
        lp.leftMargin=panelWrap.getLeft(); lp.topMargin=panelWrap.getTop(); lp.rightMargin=0;
        lp.width=Math.max(dp(180),Math.min(sw-lp.leftMargin,Math.round(panelWrap.getWidth()*f)));
        lp.height=Math.max(dp(200),Math.min(sh-lp.topMargin,Math.round(panelWrap.getHeight()*f)));
        panelWrap.setLayoutParams(lp); fitPageSettled();
    }
    private void makeResizable(View grip, final boolean leftCorner){
        grip.setOnTouchListener(new View.OnTouchListener(){
            float dx,dy; int startW,startH,startX;
            public boolean onTouch(View v, MotionEvent e){
                if(fullscreen||panelWrap==null) return false;
                FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panelWrap.getLayoutParams();
                if(e.getAction()==MotionEvent.ACTION_DOWN){
                    resizing=true;
                    dx=e.getRawX(); dy=e.getRawY(); startW=panelWrap.getWidth(); startH=panelWrap.getHeight();
                    lp.gravity=Gravity.TOP|Gravity.START;
                    startX=panelWrap.getLeft();
                    lp.leftMargin=startX; lp.topMargin=panelWrap.getTop(); lp.rightMargin=0;
                    panelWrap.setLayoutParams(lp); return true;
                } else if(e.getAction()==MotionEvent.ACTION_MOVE){
                    int sw=activity.getResources().getDisplayMetrics().widthPixels;
                    int sh=activity.getResources().getDisplayMetrics().heightPixels;
                    int ddx=(int)(e.getRawX()-dx);
                    if(leftCorner){
                        int w=Math.max(dp(180),Math.min(startX+startW,startW-ddx));
                        lp.width=w; lp.leftMargin=startX+startW-w;
                    } else {
                        lp.width=Math.max(dp(180),Math.min(sw-lp.leftMargin,startW+ddx));
                    }
                    lp.height=Math.max(dp(200),Math.min(sh-lp.topMargin,startH+(int)(e.getRawY()-dy)));
                    panelWrap.setLayoutParams(lp); fitPageSoon(); return true;
                } else if(e.getAction()==MotionEvent.ACTION_UP
                        || e.getAction()==MotionEvent.ACTION_CANCEL){
                    resizing=false; lastScale=-1f; fitPageSettled(); return true;
                }
                return true;
            }});
    }
    private void makeBubbleDraggable(final View b){
        b.setOnTouchListener(new View.OnTouchListener(){
            float dx,dy; int startX,startY; boolean moved;
            public boolean onTouch(View v, MotionEvent e){
                FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)b.getLayoutParams();
                if(e.getAction()==MotionEvent.ACTION_DOWN){
                    dx=e.getRawX(); dy=e.getRawY(); moved=false;
                    startX=b.getLeft(); startY=b.getTop();
                    lp.gravity=Gravity.TOP|Gravity.START;
                    lp.leftMargin=startX; lp.topMargin=startY; lp.rightMargin=0;
                    b.setLayoutParams(lp); return true;
                } else if(e.getAction()==MotionEvent.ACTION_MOVE){
                    float mx=e.getRawX()-dx, my=e.getRawY()-dy;
                    if(Math.abs(mx)>dp(8)||Math.abs(my)>dp(8)) moved=true;
                    if(moved){
                        int sw=activity.getResources().getDisplayMetrics().widthPixels;
                        int sh=activity.getResources().getDisplayMetrics().heightPixels;
                        lp.leftMargin=Math.max(0,Math.min(sw-b.getWidth(),startX+(int)mx));
                        lp.topMargin=Math.max(dp(40),Math.min(sh-b.getHeight()-dp(6),startY+(int)my));
                        if(closeZone!=null){ closeZone.setVisibility(lp.topMargin>sh*0.55f?View.VISIBLE:View.GONE); closeZone.setScaleX(lp.topMargin>sh-dp(150)?1.15f:1f); closeZone.setScaleY(lp.topMargin>sh-dp(150)?1.15f:1f); }
                        b.setLayoutParams(lp);
                    }
                    return true;
                } else if(e.getAction()==MotionEvent.ACTION_UP || e.getAction()==MotionEvent.ACTION_CANCEL){
                    int sh2=activity.getResources().getDisplayMetrics().heightPixels;
                    if(closeZone!=null) closeZone.setVisibility(View.GONE);
                    if(moved && lp.topMargin>sh2-dp(150)){ closePanel(); Toast.makeText(activity,"Browser বন্ধ হয়েছে",Toast.LENGTH_SHORT).show(); }
                    else if(!moved){ restore(); }
                    else {
                        // snap to nearest side edge
                        int sw=activity.getResources().getDisplayMetrics().widthPixels;
                        lp.leftMargin = (lp.leftMargin + b.getWidth()/2 < sw/2)
                                ? dp(6) : sw - b.getWidth() - dp(6);
                        b.setLayoutParams(lp);
                    }
                    return true;
                }
                return true;
            }});
    }
    public void closePanel() { closePanel(true); }
    /** Close/remove browser. User close also stops AI browser work:
     *  generation bump kills stale callbacks, pending load is answered
     *  as closed, and MainActivity is told to stop its agent loop. */
    public void closePanel(boolean byUser) {
        generation++;
        pendingAutoplay=false;
        browserOpen=false;
        minimized=false;
        fullscreen=false;
        handler.removeCallbacks(reattachTick);
        handler.removeCallbacks(fitTick);
        if(panelWrap!=null){ panelWrap.setAlpha(1f); panelWrap.setScaleX(1f);
            panelWrap.setScaleY(1f); panelWrap.setClickable(true); }
        if (bubbleWrap != null) bubbleWrap.setVisibility(View.GONE);
        if (closeZone != null) closeZone.setVisibility(View.GONE);
        if (overlay != null) overlay.setVisibility(View.GONE);
        // Stop media + loading in every tab, drop extra tabs, clear state.
        for (int i = tabs.size() - 1; i >= 0; i--) {
            WebView w = tabs.get(i);
            try{ w.evaluateJavascript("window.__chatmAllowPause=true;"
                +"window.__chatmKeepAlive=false;window.__chatmBackground=false;"
                +"window.__chatmWasPlaying=false;"
                +"document.querySelectorAll('video,audio').forEach(function(v){v.pause();});'ok'",null);
            }catch(Exception ignored){}
            try{ w.stopLoading(); w.loadUrl("about:blank"); }catch(Exception ignored){}
            if (i > 0) { tabs.remove(i); try{ w.destroy(); }catch(Exception ignored){} }
        }
        if (!tabs.isEmpty()) { web = tabs.get(0); activeTab = 0; }
        visited.clear();
        pageLoading = false;
        userControl = false;
        BrowserService.stop(activity);
        Callback cb = pendingLoad;
        pendingLoad = null;
        loadToken++;
        if (cb != null) {
            try {
                JSONObject o = new JSONObject();
                o.put("status", "closed_by_user");
                o.put("error", "User closed the browser. Stop browser work.");
                cb.done(o);
            } catch (Exception ignored) {}
        }
        refreshTabBar();
        if (byUser && closeListener != null) closeListener.onBrowserClosedByUser();
    }

    private void finishLoad() {
        final Callback cb = pendingLoad;
        if (cb == null) return;
        pendingLoad = null;
        loadToken++;
        handler.postDelayed(new Runnable() {
            public void run() { snapshot(cb); }
        }, 250);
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
                closePanel(false);
                JSONObject o = new JSONObject();
                o.put("status", "success"); o.put("closed", true);
                cb.done(o); return;
            }
            showPanel();
            if (userControl) {
                // User asked AI in chat to act/search: switch back to Auto
                // and do it, instead of refusing while in manual control.
                setUserControl(false);
                statusView.setText(ui(""));
            }
            if ("browser_switch_tab".equals(name)) {
                String r=switchTabByCommand(args.optString("command","next tab"));
                JSONObject o=new JSONObject(); o.put("status","success"); o.put("tab",r);
                cb.done(o);
            } else if ("browser_new_tab".equals(name)) {
                newTab(args.optString("url",""));
                waitLoadThen(cb, 15000);
            } else if ("browser_forward".equals(name)) {
                if (web.canGoForward()) { pageLoading=true; web.goForward(); waitLoadThen(cb,10000); }
                else snapshot(cb);
            } else if ("browser_open".equals(name)) {
                prepareTabForTask();
                String url = normalizeUrl(args.optString("url", ""));
                if (!(url.startsWith("https://") || url.startsWith("http://"))) {
                    cb.done(err("শুধু http/https link খোলা যাবে")); return;
                }
                statusView.setText(ui("খুলছে…"));
                pendingAutoplay = url.contains("youtube.com/watch")
                        || url.contains("youtu.be/");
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
        final int gen = generation;
        web.evaluateJavascript(js, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                if (gen != generation) return;
                JSONObject r = parseJs(value);
                if (r != null && r.optBoolean("needsUser", false)) {
                    setUserControl(true); statusView.setText(ui("⚠️ আপনি নিজে করুন — login / CAPTCHA / password"));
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
                }, 400);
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
        final int gen = generation;
        if (web == null) { cb.done(err("Browser খোলা নেই")); return; }
        web.evaluateJavascript(SNAPSHOT_JS, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                if (gen != generation) return;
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
            + "if(!el) return JSON.stringify({status:'error',error:'Element পাওয়া যায়নি — browser_read দিয়ে index দেখুন'});"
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
            + "if(!el) return JSON.stringify({status:'error',error:'Input পাওয়া যায়নি — browser_read দিয়ে index দেখুন'});"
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
        + "for(var i=0;i<all.length&&items.length<50;i++){var e=all[i];"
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
        + "text:bodyText.replace(/\\n{3,}/g,'\\n\\n').slice(0,5000),elements:items});"
        + "}catch(err){return JSON.stringify({status:'error',error:''+err});}})()";

    /** Gemini function declarations for browser tools. */
    public static JSONArray declarations() throws Exception {
        JSONArray d = new JSONArray();
        d.put(decl("browser_open",
            "Open a website in the in-app browser panel (user can see it). MUST call this immediately whenever the user asks to search, play, watch, listen or open anything (e.g. a YouTube song/video) - never just give a link or ask the user to open it. For YouTube search open https://www.youtube.com/results?search_query=QUERY then click the first video if they asked to play. Returns page title, text and clickable elements with indexes.",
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
        d.put(decl("browser_new_tab", "Open a new browser tab, optionally with URL. Tabs are visible to user; long-press tab chip closes it.",
            props(new String[][]{{"url", "string", "Optional URL"}}, new String[]{})));
        d.put(decl("browser_switch_tab", "Switch to another browser tab automatically when user asks by voice/chat: next, previous, tab number, or site name.",
            props(new String[][]{{"command", "string", "e.g. next tab, previous tab, tab 2, youtube tab"}}, new String[]{})));
        d.put(decl("browser_forward", "Go forward in browser history, then read page.",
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
