package com.rifat.chatmsocial;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.widget.DatePicker;
import android.widget.TimePicker;
import android.widget.HorizontalScrollView;
import android.widget.CompoundButton;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.database.Cursor;
import android.graphics.pdf.PdfDocument;
import android.os.Environment;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.graphics.Outline;
import android.media.MediaMetadataRetriever;
import android.provider.OpenableColumns;
import android.provider.MediaStore;
import android.content.ContentValues;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import android.view.ViewOutlineProvider;
import android.util.Base64;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ProgressBar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.text.SimpleDateFormat;

public class MainActivity extends Activity {

    private static final int REQ_PROFILE_PIC = 101;
    private static final int REQ_CHAT_IMAGE = 102;
    private static final int REQ_AUDIO = 103;
    private static final int REQ_VOICE_INTENT = 104;
    private static final int REQ_MEDIA = 105;
    private static final int REQ_NOTIF = 106;
    private static final int REQ_CHAT_FILE = 107;

    private static final String[] PLATFORMS = {"Facebook", "Messenger", "YouTube", "Instagram", "TikTok", "X", "Telegram"};
    private static final String[] PLATFORM_ICONS = {"f", "💬", "▶", "◎", "♪", "𝕏", "✈"};
    private static final int[] PLATFORM_COLORS = {0xFF1877F2, 0xFF0084FF, 0xFFFF0000, 0xFFE1306C, 0xFF000000, 0xFF000000, 0xFF229ED9};

    // MCP server presets (Settings chips)
    private static final String[] MCP_PRESET_KEYS = {"rizamo", "custom"};
    private static final String[] MCP_PRESET_LABELS = {"Rizamo (free)", "Custom"};
    private static final String[] MCP_PRESET_URLS = {
            "https://mcp.rizamo.com/mcp", ""};

    // Auto সবার উপরে + default; তারপর Cloudflare, তারপর Gemini models
    private static final String[] MODEL_IDS = {
            "auto", "cloudflare", "gemini-helium", "gemini-4-hydrogen", "gemini-4-neon",
            "gemini-4-carbon", "gemini-3.5-flash-lite", "gemini-3.8-flash",
            "gemini-3.6-flash", "gemini-3.1-flash-lite"};
    private static final String[] MODEL_LABELS = {
            "⚡ Auto (সব মডেল একসঙ্গে)", "☁️ Cloudflare (chat + ছবি)", "Gemini Helium", "Gemini 4 Hydrogen",
            "Gemini 4 Neon (paid)", "Gemini 4 Carbon (paid)",
            "Gemini 3.5 Flash-Lite (fastest)", "Gemini 3.8 Flash",
            "Gemini 3.6 Flash", "Gemini 3.1 Flash-Lite"};
    // Dark indigo theme (v3.3): no white surfaces anywhere.
    private static final int BG_DEEP = 0xFF120E2A;      // deep dark indigo
    private static final int CARD_COLOR = 0xFF262052;   // dark purple glass card
    private static final int CARD_ALT = 0xFF1B1740;     // darker input/button surface
    private static final int CARD_STROKE = 0xFF4C3F8F;  // violet border
    private static final int LIGHT_TEXT = 0xFFF1EFFF;   // soft lavender-white text
    private static final int HINT_TEXT = 0xFF9A92C4;    // muted lavender hint

    private SharedPreferences prefs;
    private JSONArray mcpToolsCache; // last tools/list from MCP server
    private final Map<String, JSONArray> histories = new HashMap<String, JSONArray>();
    private final Map<String, Bitmap> thumbCache = new HashMap<String, Bitmap>();

    // Chat screen state
    private String currentPlatform; // null = Chat (all)
    private JSONArray conversations; // [{id,platform,title,updated,turns}]
    private String currentConvId = "";
    private String lastUserMsg = "";
    private int ackRetryCount = 0; // bare "ok" reply auto-retry guard
    private FrameLayout chatDrawer;
    private BrowserTool browserTool;
    private LinearLayout chatList;
    private ScrollView chatScroll;
    private EditText chatInput;
    private TextView attachLabel;
    private byte[] pendingImage;
    private String pendingImageMime;
    private String pendingFileName = "";
    private String pendingFileText = null;
    private String pendingFileMime = "";
    private byte[] pendingFileBytes = null;
    private TextToSpeech tts;
    private boolean ttsReady;
    private String queuedTtsText, queuedTtsName, queuedTtsCaption, queuedTtsHistKey;
    private boolean pendingJsonMode;
    private SpeechRecognizer recognizer;
    private Button micButton;
    private boolean voiceListening;      // toggle ON: keep listening until user taps off
    private int voiceLocaleIndex;
    private int voiceRestartToken;       // only the latest restart timer may fire
    private int voiceClientErrorStreak;  // ERROR_CLIENT loop guard
    private int voiceNetworkErrorStreak; // network retry cap
    private View chipScrollView;         // quick chips (first visit only)
    // Links/titles of tool-result cards currently shown, for dedupe guard
    private final List<String> lastCardLinks = new ArrayList<String>();
    private final List<String> lastCardTitles = new ArrayList<String>();
    private int voiceGeneration;
    private String voiceCommittedText = "";
    private ObjectAnimator micPulse;
    // Chat header model pill + live status (v1.4, professional AI style)
    private TextView modelPill;
    private TextView headerStatus;
    private TextView statusDot;
    private ObjectAnimator statusPulse;
    private String lastAnsweredModel = "";
    private String headerModelId = "";
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** One chat bubble/card and the history turn it belongs to (-1 = none). */
    private static class BubbleRef {
        View view;
        TextView textView;
        int historyIndex = -1;
        boolean mine;
        String rawText = "";
        boolean actionCard;
        boolean decided;
        boolean inProgress;
    }
    private final List<BubbleRef> bubbleRefs = new ArrayList<BubbleRef>();
    private int chatGeneration; // bumped on edit-truncate to ignore stale replies
    private String currentScreen = "home"; // welcome|home|calendar|inbox|analytics|profile|settings|chat|composer|drafts|history
    private String historyFilter = "all";
    private String historyReturn = "profile";
    private long calSelectedDay = 0;
    private String analyticsPlatform = "YouTube";
    private String inboxFilter = "All";
    // Composer media state (v3.1)
    private String composerMediaUri = "";
    private String composerMediaType = ""; // image | video
    private String composerMediaName = "";
    private String composerMediaMime = "";
    private long composerMediaSize = 0;
    private ImageView composerMediaPreview;
    private TextView composerMediaLabel;
    private LinearLayout composerMediaBox;
    private TextView composerFbNote;
    private long lastHomeBackAt = 0;
    private static final String[] VOICE_LOCALES = {"bn-BD", "bn-IN", ""};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setNavigationBarColor(BG_DEEP);
        getWindow().setStatusBarColor(0xFF1B1240);
        prefs = getSharedPreferences("chatm", MODE_PRIVATE);
        String _uid = prefs.getString("user_id", "");
        if (_uid.isEmpty()) { _uid = java.util.UUID.randomUUID().toString(); prefs.edit().putString("user_id", _uid).apply(); }
        GeminiClient.userId = _uid;
        if (!prefs.getBoolean("v12_migrated", false)) {
            prefs.edit().putString("gemini_model", "auto")
                    .putBoolean("v12_migrated", true).apply();
        }
        if (!prefs.getBoolean("v38_migrated", false)) {
            // v3.8: AI runs via server, no API key in app. Forget saved key.
            String saved = prefs.getString("gemini_model", "auto");
            android.content.SharedPreferences.Editor ed = prefs.edit()
                    .remove("gemini_key").putBoolean("v38_migrated", true);
            if (!isKnownModel(saved)) ed.putString("gemini_model", "auto");
            ed.apply();
        }
        prefs.edit().remove("mcp_manual_token").apply(); // keys live in app/server, never typed
        if (!prefs.getBoolean("default_en_v48", false)) {
            prefs.edit().putBoolean("default_en_v48", true).putString("app_language", "en").apply();
        }
        loadConversations();
        loadMcpToolsCache();
        // Pre-warm MCP tools cache in background so first chat is fast.
        if (mcpConnected() && (mcpToolsCache == null || mcpToolsCache.length() == 0
                || System.currentTimeMillis() - prefs.getLong("mcp_tools_time",0) > 6L*3600*1000)) {
            new Thread(new Runnable(){ public void run(){
                try{ refreshMcpData(); }catch(Exception ignored){}
            }}).start();
        }
        registerBackCallback();
        if (handleOAuthIntent(getIntent())) return;
        if (!prefs.getBoolean("welcome_seen", false)) showWelcome();
        else showHome();
        // Fast startup: ads/schedule work after first frame, not blocking UI.
        mainHandler.postDelayed(new Runnable(){public void run(){
            try{ PublishEngine.rescheduleAll(MainActivity.this); }catch(Exception ignored){}
            try{ AdManager.get(MainActivity.this).prepare(); }catch(Exception ignored){}
        }},1200);
    }


    // ---------- System back button / gesture (v1.8) ----------
    // Single-activity app with manual screen switching: without this the
    // phone back button/gesture does nothing useful (targetSdk 34 uses
    // predictive back, so onBackPressed alone is never called).
    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    new OnBackInvokedCallback() {
                        public void onBackInvoked() { handleBack(); }
                    });
        }
    }

    @Override
    public void onBackPressed() { handleBack(); }

    private void handleBack() {
        if (chatDrawer != null && chatDrawer.getVisibility() == View.VISIBLE) {
            hideChatDrawer();
        } else if (browserTool != null && browserTool.hideIfVisible()) {
            return;
        } else if ("chat".equals(currentScreen)) {
            stopVoice();
            showHome();
        } else if ("composer".equals(currentScreen)) {
            showCalendar();
        } else if ("history".equals(currentScreen)) {
            if ("home".equals(historyReturn)) showHome();
            else if ("calendar".equals(historyReturn)) showCalendar();
            else showProfile();
        } else if ("settings".equals(currentScreen) || "drafts".equals(currentScreen)) {
            showProfile();
        } else if ("profile".equals(currentScreen) || "calendar".equals(currentScreen)
                || "inbox".equals(currentScreen) || "analytics".equals(currentScreen)) {
            showHome();
        } else if ("welcome".equals(currentScreen)) {
            finish();
        } else { // home: double-press to exit
            long now = System.currentTimeMillis();
            if (now - lastHomeBackAt < 2000) {
                finish();
            } else {
                lastHomeBackAt = now;
                Toast.makeText(this,ui( "আবার back চাপ দিলে app বন্ধ হবে"),
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOAuthIntent(intent);
    }

    // ---------- UI helpers ----------
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable gradient(int c1, int c2, float radius) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(radius);
        return g;
    }

    private LinearLayout rootLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(gradient(0xFF241447, BG_DEEP, 0));
        root.setPadding(dp(14), dp(12), dp(14), dp(10));
        return root;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(ui(s));
        int compactSp = sp >= 30 ? sp - 8 : sp >= 22 ? sp - 4 : sp >= 17 ? sp - 2 : sp;
        t.setTextSize(compactSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_COLOR);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), CARD_STROKE);
        c.setBackground(bg);
        c.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(3), 0, dp(3));
        c.setLayoutParams(lp);
        return c;
    }

    private Button primaryButton(String label) {
        Button b = new Button(this);
        b.setText(ui(label));
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(gradient(0xFF7C3AED, 0xFFDB2777, dp(14)));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        return b;
    }

    /** Dark input field: light lavender text so typing is always visible. */
    private EditText styleInput(EditText et) {
        et.setTextColor(LIGHT_TEXT);
        et.setHintTextColor(HINT_TEXT);
        et.setHighlightColor(0xFF5B21B6);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_ALT);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFF5B4CAD);
        et.setBackground(bg);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (et.getTextSize() < 15) et.setTextSize(15);
        return et;
    }

    private Spinner styleSpinner(Spinner sp, final String[] labelsIn) {
        final String[] labels = new String[labelsIn.length];
        for (int i = 0; i < labelsIn.length; i++) labels[i] = ui(labelsIn[i]);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, labels) {
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView tv = (TextView) super.getView(pos, convert, parent);
                tv.setTextColor(LIGHT_TEXT);
                tv.setTextSize(14);
                tv.setPadding(dp(8), dp(5), dp(8), dp(5));
                return tv;
            }
            public View getDropDownView(int pos, View convert, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(pos, convert, parent);
                tv.setTextColor(LIGHT_TEXT);
                tv.setBackgroundColor(CARD_COLOR);
                tv.setTextSize(14);
                tv.setPadding(dp(10), dp(7), dp(10), dp(7));
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_ALT);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFF5B4CAD);
        sp.setBackground(bg);
        sp.setPadding(dp(6), dp(4), dp(6), dp(4));
        sp.setPopupBackgroundDrawable(new android.graphics.drawable.ColorDrawable(CARD_COLOR));
        return sp;
    }

    private Switch styleSwitch(Switch sw) {
        sw.setTextColor(LIGHT_TEXT);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFC4B5FD));
        sw.setTrackTintList(android.content.res.ColorStateList.valueOf(0xFF4C3F8F));
        sw.setTextSize(14);
        sw.setPadding(0, dp(2), 0, dp(2));
        return sw;
    }

    private Button lightButton(String label, int textColor) {
        Button b = new Button(this);
        b.setText(ui(label));
        b.setTextColor(textColor);
        b.setTextSize(14);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_ALT);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), CARD_STROKE);
        b.setBackground(bg);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        return b;
    }

    // ---------- Compact Settings helpers (v2.2) ----------
    private LinearLayout compactCard() {
        LinearLayout c = card();
        GradientDrawable bg = new GradientDrawable();
        bg.setColors(new int[]{0xFF2E2160, 0xFF262052, 0xFF33184F});
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        bg.setStroke(dp(1), 0xFF6D5BD0);
        bg.setCornerRadius(dp(22));
        c.setBackground(bg);
        c.setElevation(dp(4));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        c.setLayoutParams(lp);
        return c;
    }

    private Button compactButton(Button b) {
        b.setTextSize(14);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        return b;
    }

    private EditText compactInput(EditText et) {
        styleInput(et);
        et.setTextSize(13);
        et.setPadding(dp(9), dp(6), dp(9), dp(6));
        return et;
    }

    private TextView compactLabel(String label) {
        TextView t = text(label, 13, 0xFFD8D2F5, true);
        t.setPadding(0, dp(8), 0, dp(3));
        return t;
    }

    private boolean isEn(){return !"bn".equals(prefs.getString("app_language","en"));}
    private String tr(String bn,String en){return isEn()?en:bn;}
    private String ui(String s){return Lang.ui(s,isEn());}
    private Locale dateLocale(){return isEn()?Locale.US:new Locale("bn","BD");}
    private boolean forceGrounding=false;
    private boolean liveCall=false;
    // v4.8 floating call panel (no page/dialog): small draggable tab over app
    private LinearLayout callPanel;
    private TextView callStatusView, callTimerView, callVoiceView, callMuteBtn;
    private View[] callWaveBars;
    private boolean callMuted=false, callMinimized=false;
    private long callStartMs=0;
    private Runnable callTick;
    private TextView callLiveBubble;   // partial speech shown instantly in chat
    private GeminiLiveClient geminiLive;
    private TextView liveUserBubble, liveModelBubble;
    private final StringBuilder liveUserText = new StringBuilder();
    private final StringBuilder liveModelText = new StringBuilder();
    private boolean liveActionHandled=false;
    private SpeechRecognizer liveRecognizer;
    private boolean liveModelSpeaking=false;
    private int liveRecErrors=0;
    private String liveBrowserWorkPending="";
    private boolean developerPhotoPending=false; // asked "want to see developer?"
    private boolean livePendingPermission = false;
    private int callSpokenLen=0;       // streamed reply chars already spoken
    private int callUtterPending=0;
    private boolean callReplyDone=false;
    private String appDisplayName() {
        String n = prefs.getString("custom_name", "");
        return (n == null || n.trim().isEmpty()) ? "ChatM Social" : n.trim();
    }

    private Bitmap loadBitmap(Uri uri, int maxDim) {
        try {
            InputStream in = getContentResolver().openInputStream(uri);
            Bitmap bmp = BitmapFactory.decodeStream(in);
            if (in != null) in.close();
            if (bmp == null) return null;
            int w = bmp.getWidth(), h = bmp.getHeight();
            float scale = Math.min(1f, (float) maxDim / Math.max(w, h));
            if (scale < 1f) bmp = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)), true);
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    /** Default profile icon: gradient circle with a person silhouette,
     *  shown until the user picks their own photo. */
    private Bitmap defaultAvatarBitmap() {
        int size = 256;
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new LinearGradient(0, 0, size, size,
                0xFF7C3AED, 0xFFDB2777, Shader.TileMode.CLAMP));
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        paint.setShader(null);
        paint.setColor(0xE6EDE9FF);
        // head
        canvas.drawCircle(size / 2f, size * 0.40f, size * 0.17f, paint);
        // shoulders
        RectF shoulders = new RectF(size * 0.20f, size * 0.62f, size * 0.80f, size * 1.05f);
        canvas.drawOval(shoulders, paint);
        return bmp;
    }

    private ImageView avatarView(int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF7C3AED);
        bg.setStroke(dp(2), 0xB3C4B5FD);
        iv.setBackground(bg);
        // clip photo/icon into a circle
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        Bitmap bmp = null;
        String uri = prefs.getString("profile_uri", "");
        if (uri != null && !uri.isEmpty()) {
            bmp = loadBitmap(Uri.parse(uri), 256);
        }
        iv.setImageBitmap(bmp != null ? bmp : defaultAvatarBitmap());
        return iv;
    }

    // ---------- Bottom navigation (Home | Calendar | Inbox | Analytics | Profile) ----------
    private LinearLayout bottomNav(String active) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF161033);
        bar.setPadding(dp(4), dp(5), dp(4), dp(6));
        bar.addView(navTab("🏠", "Home", "home".equals(active), new Runnable() {
            public void run() { showHome(); }
        }));
        bar.addView(navTab("🗓", "Calendar", "calendar".equals(active), new Runnable() {
            public void run() { showCalendar(); }
        }));
        bar.addView(navTab("📥", "Inbox", "inbox".equals(active), new Runnable() {
            public void run() { showInbox(); }
        }));
        bar.addView(navTab("📊", "Analytics", "analytics".equals(active), new Runnable() {
            public void run() { showAnalytics(); }
        }));
        bar.addView(navTab("👤", tr("প্রোফাইল","Profile"), "profile".equals(active) || "settings".equals(active), new Runnable() {
            public void run() { showProfile(); }
        }));
        return bar;
    }

    private TextView navTab(String icon, String labelIn, boolean active, final Runnable action) {
        final String label = ui(labelIn);
        TextView t = text(icon + "\n" + label, 10, active ? LIGHT_TEXT : 0xB3C4BEE6, active);
        // Standard bottom-nav icon size (~24dp glyph), label stays small.
        android.text.SpannableString span =
                new android.text.SpannableString(icon + "\n" + label);
        span.setSpan(new android.text.style.AbsoluteSizeSpan(dp(22)),
                0, icon.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new android.text.style.AbsoluteSizeSpan(dp(10)),
                icon.length() + 1, span.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setText(span);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(4), dp(4), dp(4));
        if (active) {
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0xFF7C3AED);
            pill.setCornerRadius(dp(18));
            t.setBackground(pill);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        t.setLayoutParams(lp);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        return t;
    }

    /** Scrollable tab screen with the bottom navigation bar fixed below. */
    private void setTabContent(ScrollView scroll, String activeTab) {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG_DEEP);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        outer.addView(scroll);
        outer.addView(bottomNav(activeTab));
        setContentView(outer);
    }

    // ---------- Welcome ----------
    private void showWelcome() {
        currentScreen = "welcome";
        LinearLayout root = rootLayout();
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView icons = text("f   ▶   ◎   ♪   𝕏   in", 30, 0xCCC4BEE6, true);
        icons.setGravity(Gravity.CENTER);
        icons.setPadding(0, dp(28), 0, dp(6));
        root.addView(icons);

        TextView bubble = text("💬", 72, LIGHT_TEXT, false);
        bubble.setGravity(Gravity.CENTER);
        root.addView(bubble);

        TextView title = text("Welcome to\nChatM Social", 36, LIGHT_TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(16), 0, dp(10));
        root.addView(title);

        TextView sub = text("সব সোশ্যাল মিডিয়া এক জায়গায় —\nchat করে manage করুন, লিখে বা voice দিয়ে।",
                17, 0xE6EDE9FF, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        root.addView(spacer);

        Button start = primaryButton("Start  ▶");
        start.setTextSize(20);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(10), 0, dp(10), dp(30));
        start.setLayoutParams(lp);
        start.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putBoolean("welcome_seen", true).apply();
                showHome();
            }
        });
        root.addView(start);
        setContentView(root);
    }

    // ---------- Home ----------
    private void showHome() {
        currentScreen = "home";
        stopVoice();
        if (statusPulse != null) { statusPulse.cancel(); statusPulse = null; }
        modelPill = null; headerStatus = null; statusDot = null;
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(appDisplayName(), 28, LIGHT_TEXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(title);
        ImageView avatar = avatarView(64);
        avatar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showProfile(); }
        });
        header.addView(avatar);
        root.addView(header);

        TextView sub = text(tr("কোন প্ল্যাটফর্ম manage করবে? চাপ দিলেই chat খুলবে।","Which platform will you manage? Tap to open chat."),
                15, 0xE6EDE9FF, false);
        sub.setPadding(0, dp(6), 0, dp(12));
        root.addView(sub);
        root.addView(dashboardStats());
        root.addView(quickActions());

        root.addView(telegramJoinCard());
        // Chat card (v4.0): compact like platform cards, all kinds of chat.
        LinearLayout all = card();
        LinearLayout allRow = new LinearLayout(this);
        allRow.setOrientation(LinearLayout.HORIZONTAL);
        allRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView allIcon = text("💬", 20, LIGHT_TEXT, true);
        allIcon.setGravity(Gravity.CENTER);
        GradientDrawable allIconBg = new GradientDrawable();
        allIconBg.setShape(GradientDrawable.OVAL);
        allIconBg.setColors(new int[]{0xFF7C3AED, 0xFFDB2777});
        allIconBg.setOrientation(GradientDrawable.Orientation.TL_BR);
        allIcon.setBackground(allIconBg);
        allIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        allRow.addView(allIcon);
        LinearLayout allMid = new LinearLayout(this);
        allMid.setOrientation(LinearLayout.VERTICAL);
        allMid.setPadding(dp(14), 0, dp(8), 0);
        allMid.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        allMid.addView(text("Chat", 20, LIGHT_TEXT, true));
        allMid.addView(text("Image · PDF · Browser · SRT · TTS", 14, 0xFFB8B2D9, true));
        allMid.addView(text(tr("ছবি, PDF, browse করুন — আরও অনেক কিছু","Image, PDF, browse — and much more"), 13, 0xFFB8B2D9, false));
        allRow.addView(allMid);
        all.addView(allRow);
        all.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                // v4.3: one small/capped ad on Chat entry, chat opens anyway.
                AdManager.get(MainActivity.this).onChatOpened();
                showChat(null);
            }
        });
        root.addView(all);

        // Small MCP status line (Settings lives in the bottom tab, not in this list)
        boolean mcpOn = mcpConnected();
        TextView mcpStatus = text(mcpOn ? "✅ Connect হয়েছে" : "○ Disconnect হয়েছে",
                13, mcpOn ? 0xFF86EFAC : 0xFFFDE68A, true);
        mcpStatus.setPadding(dp(4), 0, dp(4), dp(8));
        root.addView(mcpStatus);

        for (int i = 0; i < PLATFORMS.length; i++) {
            root.addView(platformCard(i));
        }

        setTabContent(scroll, "home");
    }

    private View platformCard(final int index) {
        final String name = PLATFORMS[index];
        LinearLayout c = card();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView icon = text(PLATFORM_ICONS[index], 22, LIGHT_TEXT, true);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColor(PLATFORM_COLORS[index]);
        iconBg.setStroke(dp(1), 0x805B4CAD);
        icon.setBackground(iconBg);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        row.addView(icon);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(14), 0, dp(8), 0);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mid.addView(text(name, 20, LIGHT_TEXT, true));
        String status;
        int statusColor;
        if (mcpConnected() && channelForPlatform(name) != null) {
            status = tr("✅ Connect হয়েছে","✅ Connected");
            statusColor = 0xFF4ADE80;
        } else {
            status = tr("○ Disconnect হয়েছে","○ Disconnected");
            statusColor = 0xFFB8B2D9;
        }
        mid.addView(text(status, 14, statusColor, false));
        row.addView(mid);
        c.addView(row);
        c.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showChat(name); }
        });
        return c;
    }

    // ---------- Profile ----------
    private void showProfile() {
        currentScreen = "profile";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text(tr("প্রোফাইল","Profile"), 28, LIGHT_TEXT, true));

        LinearLayout c = card();
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView avatar = avatarView(136);
        c.addView(avatar);
        // Read-only nameplate (standard profile pattern): tapping the name
        // or avatar does NOT edit. Editing lives behind Edit profile.
        String plate = prefs.getString("custom_name", "");
        TextView namePlate = text(plate == null || plate.trim().isEmpty()
                ? "ChatM Social" : plate.trim(), 26, LIGHT_TEXT, true);
        namePlate.setGravity(Gravity.CENTER);
        namePlate.setPadding(0, dp(14), 0, dp(2));
        c.addView(namePlate);
        TextView plateSub = text("Name plate — অ্যাপের হেডারে এই নামই দেখাবে",
                13, 0xFFB8B2D9, false);
        plateSub.setGravity(Gravity.CENTER);
        plateSub.setPadding(0, 0, 0, dp(14));
        c.addView(plateSub);
        Button editProfile = primaryButton("✏️  Edit profile");
        editProfile.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showEditProfileDialog(); }
        });
        c.addView(editProfile);
        root.addView(c);
        root.addView(profileChannelsCard());
        root.addView(profileMenuCard());
        setTabContent(scroll, "profile");
    }

    /** Separate edit flow: name field + photo, Cancel/Save. After Save the
     *  profile returns to the fixed read-only nameplate (no Save option). */
    private void showEditProfileDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(10), dp(18), dp(4));
        box.addView(compactLabel("Name plate"));
        final EditText nameInput = new EditText(this);
        nameInput.setHint("যেমন: Rifat");
        nameInput.setText(prefs.getString("custom_name", ""));
        nameInput.setTextSize(18);
        box.addView(styleInput(nameInput));
        Button picBtn = compactButton(lightButton("📷  প্রোফাইল পিক বদলাও", LIGHT_TEXT));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.setMargins(0, dp(12), 0, 0);
        picBtn.setLayoutParams(pp);
        box.addView(picBtn);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("✏️ Edit profile")
                .setView(box)
                .setNegativeButton("বাতিল", null)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        prefs.edit().putString("custom_name",
                                nameInput.getText().toString().trim()).apply();
                        Toast.makeText(MainActivity.this,ui( "Save হয়েছে ✅"),
                                Toast.LENGTH_SHORT).show();
                        showProfile();
                    }
                }).create();
        picBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                // Save the typed name first so the picker round-trip
                // (which redraws the profile) does not lose it.
                prefs.edit().putString("custom_name",
                        nameInput.getText().toString().trim()).apply();
                dialog.dismiss();
                pickImage(REQ_PROFILE_PIC);
            }
        });
        dialog.show();
    }

    private Button backButton() {
        Button b = new Button(this);
        b.setText(ui("←  Back"));
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setGravity(Gravity.START);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showHome(); }
        });
        return b;
    }

    private void pickImage(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, requestCode);
    }

    // Telegram channel join card (Home + Settings): prominent, attractive.
    private View telegramJoinCard() {
        LinearLayout c = card();
        GradientDrawable bg = new GradientDrawable();
        bg.setColors(new int[]{0xFF0E7CC4, 0xFF229ED9, 0xFF37B6F2});
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        bg.setCornerRadius(dp(22));
        bg.setStroke(dp(1), 0xFF7DD3FC);
        c.setBackground(bg);
        c.setElevation(dp(6));
        c.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text("✈", 20, 0xFF0E7CC4, true);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColor(0xFFFFFFFF);
        icon.setBackground(iconBg);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(icon);
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(14), 0, dp(8), 0);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mid.addView(text(tr("📣 Telegram Channel-এ Join করুন!","📣 Join our Telegram Channel!"), 16, Color.WHITE, true));
        mid.addView(text(tr("App-এর বিস্তারিত, tutorial আর নতুন update সবার আগে পাও","Get app details, tutorials and updates first"), 12, 0xFFE0F2FE, false));
        mid.addView(text("@chatmsocial", 14, Color.WHITE, true));
        row.addView(mid);
        c.addView(row);
        Button join = new Button(this);
        join.setText(ui(tr("✈  এখনই Join করুন","✈  Join now")));
        join.setTextColor(0xFF0E7CC4);
        join.setTextSize(14);
        join.setTypeface(Typeface.DEFAULT_BOLD);
        join.setAllCaps(false);
        GradientDrawable jbg = new GradientDrawable();
        jbg.setColor(0xFFFFFFFF);
        jbg.setCornerRadius(dp(16));
        join.setBackground(jbg);
        join.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams jlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jlp.setMargins(0, dp(8), 0, 0);
        join.setLayoutParams(jlp);
        View.OnClickListener open = new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://t.me/chatmsocial")));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this,ui( tr("Telegram খোলা গেল না","Could not open Telegram")),
                            Toast.LENGTH_SHORT).show();
                }
            }
        };
        join.setOnClickListener(open);
        c.addView(join);
        c.setOnClickListener(open);
        return c;
    }

    // ---------- Settings ----------
    private void showSettings() {
        currentScreen = "settings";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("⚙️ Settings", 27, LIGHT_TEXT, true));
        root.addView(sectionHeader(tr("Update","Update")));
        root.addView(updateCard());
        root.addView(settingsProfileCard());
        root.addView(telegramJoinCard());
        root.addView(sectionHeader("AI"));
        LinearLayout c = compactCard();
        c.addView(text("🤖 AI", 19, LIGHT_TEXT, true));
        c.addView(compactLabel("Model"));
        final Spinner modelSpinner = styleSpinner(new Spinner(this), MODEL_LABELS);
        String savedModel = prefs.getString("gemini_model", "auto");
        for (int i = 0; i < MODEL_IDS.length; i++) {
            if (MODEL_IDS[i].equals(savedModel)) modelSpinner.setSelection(i);
        }
        c.addView(modelSpinner);

        c.addView(compactLabel("Thinking level"));
        final String[] thinkLevels = {"minimal", "low", "medium", "high", "xhigh"};
        final Spinner thinkSpinner = styleSpinner(new Spinner(this),
                new String[]{"minimal (সবচেয়ে দ্রুত)", "low (দ্রুত, recommended)",
                        "medium", "high (গভীর ভাবনা)", "xhigh (সবচেয়ে গভীর)"});
        String savedThink = prefs.getString("thinking", "minimal");
        if ("default".equals(savedThink) || "low".equals(savedThink)) savedThink = "minimal";
        for (int i = 0; i < thinkLevels.length; i++) {
            if (thinkLevels[i].equals(savedThink)) thinkSpinner.setSelection(i);
        }
        c.addView(thinkSpinner);

        final Switch grounding = new Switch(this);
        grounding.setText(ui("Google Search grounding"));
        grounding.setChecked(prefs.getBoolean("grounding", false));
        grounding.setPadding(0, dp(6), 0, dp(2));
        c.addView(styleSwitch(grounding));

        final Switch approval = new Switch(this);
        approval.setText(ui("Action-এর আগে approval চাইবে"));
        approval.setChecked(prefs.getBoolean("require_approval", true));
        c.addView(styleSwitch(approval));

        // Settings auto-save on change; the only button is AI Testing.
        android.widget.AdapterView.OnItemSelectedListener autoSave =
            new android.widget.AdapterView.OnItemSelectedListener() {
                public void onItemSelected(android.widget.AdapterView<?> a,
                        View v, int pos, long id) {
                    saveSettings(modelSpinner, thinkSpinner, thinkLevels,
                            grounding, approval);
                }
                public void onNothingSelected(android.widget.AdapterView<?> a) {}
            };
        modelSpinner.setOnItemSelectedListener(autoSave);
        thinkSpinner.setOnItemSelectedListener(autoSave);
        CompoundButton.OnCheckedChangeListener autoSaveSw =
            new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton b, boolean c) {
                    saveSettings(modelSpinner, thinkSpinner, thinkLevels,
                            grounding, approval);
                }
            };
        grounding.setOnCheckedChangeListener(autoSaveSw);
        approval.setOnCheckedChangeListener(autoSaveSw);

        final TextView status = text("", 13, 0xFFD8D2F5, true);
        status.setPadding(0, dp(8), 0, dp(4));
        c.addView(status);

        Button test = compactButton(primaryButton("🧪  AI Testing"));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.setMargins(0, dp(6), 0, 0);
        test.setLayoutParams(tLp);
        test.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                saveSettings(modelSpinner, thinkSpinner,
                        thinkLevels, grounding, approval);
                final String model = prefs.getString("gemini_model", "auto");
                status.setText(ui("কাজ চলছে"));
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            GeminiClient client = new GeminiClient(model,
                                    prefs.getString("last_working_model", ""));
                            String reply = client.testConnection();
                            prefs.edit().putString("last_working_model",
                                    client.lastModelUsed).apply();
                            final String msg = "কাজ চলছে";
                            runOnUiThread(new Runnable() {
                                public void run() { status.setText(ui(msg)); }
                            });
                        } catch (final Exception e) {
                            runOnUiThread(new Runnable() {
                                public void run() { status.setText(ui("কাজ চলছে না")); }
                            });
                        }
                    }
                }).start();
            }
        });
        c.addView(test);
        root.addView(c);

        // ----- MCP configuration (Rizamo free / Custom) -----
        root.addView(sectionHeader("MCP Connection"));
        LinearLayout m = compactCard();
        m.addView(text("🔌 MCP Configuration — Rizamo", 19, LIGHT_TEXT, true));
        final TextView mcpNote = text("", 12, 0xFFB8B2D9, false);
        mcpNote.setPadding(0, dp(2), 0, 0);
        m.addView(mcpNote);

        final EditText mcpUrlInput = new EditText(this);
        mcpUrlInput.setHint("https://mcp.rizamo.com/mcp");
        mcpUrlInput.setText(mcpUrl());
        mcpUrlInput.setTextSize(14);

        final TextView mcpStatus = text(mcpStatusText(), 13,
                mcpConnected() ? 0xFF4ADE80 : 0xFFFBBF24, true);
        mcpStatus.setPadding(0, dp(8), 0, dp(4));

        final Button connectBtn = compactButton(primaryButton(""));

        // Preset chips: one tap fills the server URL + labels.
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setPadding(0, dp(8), 0, dp(2));
        final Button[] presetBtns = new Button[MCP_PRESET_KEYS.length];
        for (int i = 0; i < MCP_PRESET_KEYS.length; i++) {
            final int idx = i;
            Button chip = new Button(this);
            chip.setText(ui(MCP_PRESET_LABELS[i]));
            chip.setTextSize(13);
            chip.setMinHeight(0);
            chip.setMinimumHeight(0);
            chip.setAllCaps(false);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMargins(dp(3), 0, dp(3), 0);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String url = MCP_PRESET_URLS[idx];
                    if (!url.isEmpty()) mcpUrlInput.setText(url);
                    saveMcpUrl(mcpUrlInput);
                    prefs.edit().putString("mcp_preset", MCP_PRESET_KEYS[idx]).apply();
                    applyMcpPresetLabels(presetBtns, MCP_PRESET_KEYS[idx],
                            mcpNote, connectBtn);
                    mcpStatus.setText(ui(mcpStatusText()));
                }
            });
            presetBtns[i] = chip;
            presetRow.addView(chip);
        }
        m.addView(presetRow);
        applyMcpPresetLabels(presetBtns, mcpPreset(), mcpNote, connectBtn);

        m.addView(compactLabel("MCP Server URL"));
        m.addView(compactInput(mcpUrlInput));
        m.addView(mcpStatus);

        connectBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                saveMcpUrl(mcpUrlInput);
                mcpStatus.setText(ui("Connect হচ্ছে…"));
                startMcpConnect(mcpStatus);
            }
        });
        m.addView(connectBtn);



        if (mcpConnected()) {
            Button disconnectBtn = compactButton(lightButton("MCP Disconnect", 0xFFFCA5A5));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.setMargins(0, dp(6), 0, 0);
            disconnectBtn.setLayoutParams(dLp);
            disconnectBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { disconnectMcp(mcpStatus); }
            });
            m.addView(disconnectBtn);
        }

        root.addView(m);
        root.addView(sectionHeader("Notifications"));
        root.addView(notificationsCard());
        root.addView(sectionHeader("Appearance"));
        root.addView(appearanceCard());
        root.addView(sectionHeader("Privacy"));
        root.addView(privacyCard());
        root.addView(sectionHeader("Background Play"));
        root.addView(backgroundPlayCard());
        root.addView(sectionHeader("About"));
        LinearLayout about = compactCard();
        about.addView(text("ChatM Social  v4.8", 16, LIGHT_TEXT, true));
        about.addView(text(mcpConnected() ? "✅ Connect হয়েছে" : "○ Disconnect হয়েছে",
                13, 0xFFB8B2D9, false));
        root.addView(about);
        setTabContent(scroll, "profile");
    }

    // ---------- Background play / battery card ----------
    private View backgroundPlayCard() {
        LinearLayout c = compactCard();
        c.addView(text("🔋 Background Play", 16, LIGHT_TEXT, true));
        boolean exempt = false;
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(Context.POWER_SERVICE);
            exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception ignored) {}
        c.addView(text(exempt
                ? "✅ Battery optimization off — গান minimize/background-এ চলবে।"
                : "গান minimize করলে বন্ধ হলে battery optimization off করুন — "
                  + "phone app-কে background-এ থামিয়ে দেয়।",
                13, 0xFFB8B2D9, false));
        Button btn = compactButton(primaryButton(exempt
                ? "✅ Battery optimization off আছে"
                : "🔋 Battery optimization off করুন"));
        btn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { browser().requestBatteryExemption(); }
        });
        c.addView(btn);
        return c;
    }

    // ---------- Update check card (v4.3, beautiful gradient) ----------
    private View updateCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColors(new int[]{0xFF3B1470, 0xFF262052, 0xFF4A1042});
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0xFF7C3AED);
        c.setBackground(bg);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        c.setLayoutParams(lp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text("🚀", 22, LIGHT_TEXT, true);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColors(new int[]{0xFF7C3AED, 0xFFDB2777});
        iconBg.setOrientation(GradientDrawable.Orientation.TL_BR);
        icon.setBackground(iconBg);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        row.addView(icon);
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(12), 0, 0, 0);
        mid.addView(text("App Update", 17, LIGHT_TEXT, true));
        mid.addView(text("এখন v" + UpdateChecker.currentVersion(this)
                + " · GitHub থেকে latest check", 13, 0xFFB8B2D9, false));
        row.addView(mid);
        c.addView(row);

        final TextView status = text("", 13, 0xFFD8D2F5, true);
        status.setPadding(0, dp(8), 0, dp(4));
        c.addView(status);

        final ProgressBar dlBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        dlBar.setMax(100);
        dlBar.setProgress(0);
        dlBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        dlLp.setMargins(0, dp(2), 0, dp(8));
        dlBar.setLayoutParams(dlLp);
        c.addView(dlBar);

        final Button btn = compactButton(primaryButton("🔄  Checking for update"));
        btn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final String[] pendingUrl = {""};
        final String[] pendingVer = {""};
        final UpdateChecker.Callback cb = new UpdateChecker.Callback() {
            public void onProgress(int percent, long downloaded, long total) {
                dlBar.setVisibility(View.VISIBLE);
                dlBar.setProgress(percent);
                status.setText(ui("⬇️ Download হচ্ছে… " + percent + "%"));
                btn.setText(ui("⬇️  Downloading… " + percent + "%"));
                btn.setEnabled(false);
            }
            public void onResult(boolean updateAvailable, String latest,
                                 String apkUrl, String message) {
                status.setText(ui(message));
                if (updateAvailable && apkUrl != null && !apkUrl.isEmpty()
                        && message.startsWith("🎉")) {
                    dlBar.setVisibility(View.GONE);
                    pendingUrl[0] = apkUrl;
                    pendingVer[0] = latest;
                    btn.setText(ui("⬇️  Update download করুন (v" + latest + ")"));
                    btn.setEnabled(true);
                } else if (message.startsWith("⬇️")) {
                    dlBar.setVisibility(View.VISIBLE);
                    btn.setText(ui("⬇️  Downloading… 0%"));
                    btn.setEnabled(false);
                } else if (message.startsWith("📦")) {
                    dlBar.setProgress(100);
                    dlBar.setVisibility(View.VISIBLE);
                    pendingUrl[0] = "";
                    btn.setText(ui("🔄  Checking for update"));
                    btn.setEnabled(true);
                } else {
                    dlBar.setVisibility(View.GONE);
                    dlBar.setProgress(0);
                    btn.setText(ui("🔄  Checking for update"));
                    btn.setEnabled(true);
                }
            }
        };
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!pendingUrl[0].isEmpty()) {
                    btn.setEnabled(false);
                    UpdateChecker.downloadAndInstall(MainActivity.this,
                            pendingUrl[0], pendingVer[0], cb);
                } else {
                    btn.setEnabled(false);
                    status.setText(ui("Checking…"));
                    UpdateChecker.check(MainActivity.this, cb);
                }
            }
        });
        c.addView(btn);
        // Quiet auto-check when Settings opens (status text only).
        UpdateChecker.check(this, cb);
        return c;
    }

    private boolean isKnownModel(String m) {
        for (String k : MODEL_IDS) if (k.equals(m)) return true;
        return false;
    }

    private void saveSettings(Spinner modelSpinner,
                              Spinner thinkSpinner, String[] thinkLevels,
                              Switch grounding, Switch approval) {
        String model = MODEL_IDS[modelSpinner.getSelectedItemPosition()];
        prefs.edit()
                .putString("gemini_model", model)
                .putString("thinking", thinkLevels[thinkSpinner.getSelectedItemPosition()])
                .putBoolean("grounding", grounding.isChecked())
                .putBoolean("require_approval", approval.isChecked())
                .apply();
    }

    // ---------- MCP (Rizamo / any server) ----------
    private String mcpUrl() {
        String u = prefs.getString("mcp_url", "https://mcp.rizamo.com/mcp");
        if (u == null || u.trim().isEmpty()) return "https://mcp.rizamo.com/mcp";
        u = u.trim();
        // One-time migration: any previously saved non-Rizamo preset from
        // older versions is forgotten; Rizamo is the server now. Custom
        // URLs the user typed themselves are kept.
        if (!"custom".equals(prefs.getString("mcp_preset", ""))
                && !u.toLowerCase().contains("rizamo.com")) {
            prefs.edit().putString("mcp_url", "https://mcp.rizamo.com/mcp")
                    .putString("mcp_preset", "rizamo")
                    .remove("mcp_client_id").remove("mcp_client_secret")
                    .remove("mcp_endpoints_json").remove("mcp_endpoints_url")
                    .remove("mcp_access_token").remove("mcp_refresh_token")
                    .remove("mcp_token_expiry").remove("mcp_manual_token")
                    .remove("mcp_tools_json").remove("mcp_channels_json")
                    .apply();
            mcpToolsCache = null;
            return "https://mcp.rizamo.com/mcp";
        }
        return u;
    }

    /** Which preset the current URL belongs to. */
    private String mcpPreset() {
        String url = mcpUrl().toLowerCase();
        if (url.contains("rizamo.com")) return "rizamo";
        String saved = prefs.getString("mcp_preset", "");
        return "custom".equals(saved) ? "custom" : "custom";
    }

    private String mcpServerName() {
        String preset = mcpPreset();
        if ("rizamo".equals(preset)) return "Rizamo";
        try {
            String host = new URL(mcpUrl()).getHost();
            return host == null || host.isEmpty() ? "MCP" : host;
        } catch (Exception e) {
            return "MCP";
        }
    }

    /** Updates preset chip highlight + note/connect/token labels in place. */
    private void applyMcpPresetLabels(Button[] presetBtns, String preset,
                                      TextView note, Button connectBtn) {
        for (int i = 0; i < presetBtns.length; i++) {
            boolean selected = MCP_PRESET_KEYS[i].equals(preset);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            if (selected) {
                bg.setColor(0xFF7C3AED);
                presetBtns[i].setTextColor(Color.WHITE);
            } else {
                bg.setColor(CARD_ALT);
                bg.setStroke(dp(1), CARD_STROKE);
                presetBtns[i].setTextColor(LIGHT_TEXT);
            }
            presetBtns[i].setBackground(bg);
            presetBtns[i].setPadding(dp(8), dp(6), dp(8), dp(6));
        }
        if ("rizamo".equals(preset)) {
            note.setText(ui("Free: ২টা account, unlimited post · API key লাগবে না"));
        } else {
            note.setText(ui("যেকোনো MCP server URL দিন · Connect-এ login হবে, API key লাগবে না"));
        }
        connectBtn.setText(ui(mcpConnected() ? "🔄  আবার Connect" : "🔌  MCP Connect"));
    }

    private void saveMcpUrl(EditText input) {
        String u = input.getText().toString().trim();
        if (u.isEmpty()) return;
        if (!u.equals(mcpUrl())) {
            // Different server: old registration, tokens and caches
            // belong to the previous server — clear them.
            prefs.edit().putString("mcp_url", u)
                    .remove("mcp_client_id").remove("mcp_client_secret")
                    .remove("mcp_endpoints_json").remove("mcp_endpoints_url")
                    .remove("mcp_access_token").remove("mcp_refresh_token")
                    .remove("mcp_token_expiry").remove("mcp_manual_token")
                    .remove("mcp_tools_json").remove("mcp_channels_json")
                    .apply();
            mcpToolsCache = null;
        } else {
            prefs.edit().putString("mcp_url", u).apply();
        }
    }

    /** Cached discovered endpoints for the current URL, or null. */
    private McpAuth.Endpoints cachedEndpoints() {
        if (!mcpUrl().equals(prefs.getString("mcp_endpoints_url", ""))) return null;
        try {
            String json = prefs.getString("mcp_endpoints_json", "");
            if (json == null || json.isEmpty()) return null;
            return McpAuth.Endpoints.fromJson(new JSONObject(json));
        } catch (Exception e) {
            return null;
        }
    }

    /** Discovered endpoints (cached or fresh discovery). Background thread only. */
    private McpAuth.Endpoints ensureEndpoints() throws Exception {
        McpAuth.Endpoints e = cachedEndpoints();
        if (e != null) return e;
        e = McpAuth.discover(mcpUrl());
        prefs.edit()
                .putString("mcp_endpoints_json", e.toJson().toString())
                .putString("mcp_endpoints_url", mcpUrl())
                .apply();
        return e;
    }

    private boolean mcpConnected() {
        String manual = prefs.getString("mcp_manual_token", "");
        String access = prefs.getString("mcp_access_token", "");
        return (manual != null && !manual.trim().isEmpty())
                || (access != null && !access.trim().isEmpty());
    }

    private String mcpStatusText() {
        return mcpConnected() ? "✅ Connect হয়েছে" : "○ Disconnect হয়েছে";
    }

    private void loadMcpToolsCache() {
        try {
            String json = prefs.getString("mcp_tools_json", "");
            if (json != null && !json.isEmpty()) mcpToolsCache = new JSONArray(json);
        } catch (Exception ignored) {}
    }

    /** Effective bearer token; refreshes OAuth token first if near expiry. Background thread only. */
    private String ensureMcpToken() throws Exception {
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
            JSONObject resp = McpAuth.refreshToken(ensureEndpoints(),
                    prefs.getString("mcp_client_id", ""),
                    prefs.getString("mcp_client_secret", ""), refresh);
            saveTokens(resp);
            return prefs.getString("mcp_access_token", "");
        }
        return access == null ? "" : access;
    }

    private void saveTokens(JSONObject resp) {
        SharedPreferences.Editor e = prefs.edit();
        String access = resp.optString("access_token", "");
        if (!access.isEmpty()) e.putString("mcp_access_token", access);
        String refresh = resp.optString("refresh_token", "");
        if (!refresh.isEmpty()) e.putString("mcp_refresh_token", refresh);
        long expiresIn = resp.optLong("expires_in", 3600);
        e.putLong("mcp_token_expiry", System.currentTimeMillis() + expiresIn * 1000L);
        e.apply();
    }

    /** OAuth 2.0 + PKCE: register client if needed, then open authorize page. */
    private void startMcpConnect(final TextView status) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    McpAuth.Endpoints endpoints = ensureEndpoints();
                    String clientId = prefs.getString("mcp_client_id", "");
                    if (clientId == null || clientId.isEmpty()) {
                        JSONObject reg = McpAuth.registerClient(endpoints);
                        clientId = reg.optString("client_id", "");
                        prefs.edit()
                                .putString("mcp_client_id", clientId)
                                .putString("mcp_client_secret",
                                        reg.optString("client_secret", ""))
                                .apply();
                    }
                    String verifier = McpAuth.randomUrlSafe(48);
                    String state = McpAuth.randomUrlSafe(24);
                    prefs.edit()
                            .putString("oauth_verifier", verifier)
                            .putString("oauth_state", state)
                            .apply();
                    final String url = McpAuth.authorizeUrl(endpoints, clientId, state,
                            McpAuth.codeChallenge(verifier));
                    runOnUiThread(new Runnable() {
                        public void run() {
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                                if (status != null) status.setText(ui("Connect হচ্ছে…"));
                            } catch (Exception e) {
                                if (status != null) status.setText(ui("❌ ব্যর্থ"));
                            }
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (status != null) status.setText(ui("❌ ব্যর্থ"));
                        }
                    });
                }
            }
        }).start();
    }

    /** Handles chatmsocial://oauth/callback?code=…&state=… deep link. */
    private boolean handleOAuthIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        if (!"chatmsocial".equals(data.getScheme())) return false;
        String error = data.getQueryParameter("error");
        final String code = data.getQueryParameter("code");
        String state = data.getQueryParameter("state");
        if (error != null) {
            Toast.makeText(this,ui( "❌ ব্যর্থ"), Toast.LENGTH_SHORT).show();
            showSettings();
            return true;
        }
        if (code == null || code.isEmpty()) return false;
        String savedState = prefs.getString("oauth_state", "");
        if (savedState != null && !savedState.isEmpty() && !savedState.equals(state)) {
            Toast.makeText(this,ui( "❌ ব্যর্থ"), Toast.LENGTH_SHORT).show();
            showSettings();
            return true;
        }
        Toast.makeText(this,ui( "Connect হচ্ছে…"), Toast.LENGTH_SHORT).show();
        showSettings();
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject resp = McpAuth.exchangeCode(ensureEndpoints(),
                            prefs.getString("mcp_client_id", ""),
                            prefs.getString("mcp_client_secret", ""), code,
                            prefs.getString("oauth_verifier", ""));
                    saveTokens(resp);
                    prefs.edit().remove("oauth_verifier").remove("oauth_state").apply();
                    String info = refreshMcpData();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(MainActivity.this,ui(
                                    "✅ Connect হয়েছে"), Toast.LENGTH_SHORT).show();
                            showHome();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(MainActivity.this,ui(
                                    "❌ ব্যর্থ"), Toast.LENGTH_SHORT).show();
                            showSettings();
                        }
                    });
                }
            }
        }).start();
        return true;
    }

    private void disconnectMcp(final TextView status) {
        final String access = prefs.getString("mcp_access_token", "");
        final String clientId = prefs.getString("mcp_client_id", "");
        final String clientSecret = prefs.getString("mcp_client_secret", "");
        final McpAuth.Endpoints endpoints = cachedEndpoints();
        new Thread(new Runnable() {
            public void run() {
                if (access != null && !access.isEmpty()) {
                    McpAuth.revoke(endpoints, clientId, clientSecret, access);
                }
                prefs.edit()
                        .remove("mcp_access_token").remove("mcp_refresh_token")
                        .remove("mcp_token_expiry").remove("mcp_manual_token")
                        .remove("mcp_client_id").remove("mcp_client_secret")
                        .remove("mcp_tools_json").remove("mcp_channels_json")
                        .apply();
                mcpToolsCache = null;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (status != null) status.setText(ui(mcpStatusText()));
                        Toast.makeText(MainActivity.this,ui( "Disconnect হয়েছে"),
                                Toast.LENGTH_SHORT).show();
                        showSettings();
                    }
                });
            }
        }).start();
    }

    private void testMcpConnection(final TextView status) {
        if (!mcpConnected()) {
            status.setText(ui("○ Disconnect হয়েছে"));
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    String info = refreshMcpData();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            status.setText(ui("✅ সফল"));
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() { status.setText(ui("❌ ব্যর্থ")); }
                    });
                }
            }
        }).start();
    }

    /**
     * initialize + tools/list (+ list_accounts when available); caches tools
     * and channels. Returns a short human summary. Background thread only.
     */
    private String refreshMcpData() throws Exception {
        McpClient client = new McpClient(mcpUrl(), ensureMcpToken());
        client.initialize();
        JSONArray tools = client.listTools();
        mcpToolsCache = tools;
        prefs.edit().putString("mcp_tools_json", tools.toString())
                .putLong("mcp_tools_time", System.currentTimeMillis()).apply();
        StringBuilder info = new StringBuilder();
        info.append(tools.length()).append(" tools পাওয়া গেছে");
        if (!client.serverInfo.trim().isEmpty()) {
            info.append(" (").append(client.serverInfo.trim()).append(")");
        }
        String accountTool = findAccountTool(tools);
        if (accountTool != null) {
            try {
                JSONObject result = client.callTool(accountTool, new JSONObject());
                JSONArray channels = parseChannels(result);
                prefs.edit().putString("mcp_channels_json", channels.toString()).apply();
                if (channels.length() > 0) {
                    info.append(", ").append(channels.length()).append(" channel");
                }
            } catch (Exception ignored) {}
        }
        return info.toString();
    }

    /**
     * Finds the tool that lists connected accounts/channels on any MCP
     * server (list_accounts, list_channels, get_profiles, ...), or null.
     */
    private String findAccountTool(JSONArray tools) {
        String best = null;
        int bestScore = 0;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            String name = t.optString("name", "");
            String n = name.toLowerCase();
            if (!Tools.isReadTool(name)) continue;
            int score = 0;
            if (n.contains("account")) score += 4;
            if (n.contains("channel")) score += 4;
            if (n.contains("profile")) score += 3;
            if (n.contains("connection") || n.contains("social")) score += 2;
            if (n.startsWith("list_") || n.startsWith("get_")) score += 2;
            if (n.contains("post") || n.contains("comment") || n.contains("message")) score -= 6;
            if (score > bestScore) { bestScore = score; best = name; }
        }
        return bestScore >= 5 ? best : null;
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

    private String channelsSummary() {
        JSONArray channels = cachedChannels();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < channels.length(); i++) {
            JSONObject ch = channels.optJSONObject(i);
            if (ch == null) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(ch.optString("platform"));
            String name = ch.optString("name", "");
            if (!name.isEmpty()) sb.append(" \"").append(name).append("\"");
            String id = ch.optString("id", "");
            if (!id.isEmpty()) sb.append(" (id: ").append(id).append(")");
        }
        return sb.toString();
    }

    /** Extracts [{platform,name,id}] from a list_accounts MCP result, heuristically. */
    private JSONArray parseChannels(JSONObject mcpResult) {
        JSONArray out = new JSONArray();
        Object payload = extractPayload(mcpResult);
        walkForChannels(payload, null, out);
        if (out.length() == 0 && payload != null) {
            String raw = payload.toString().toLowerCase();
            for (String platform : PLATFORMS) {
                if (raw.contains(platform.toLowerCase())) {
                    try {
                        JSONObject ch = new JSONObject();
                        ch.put("platform", platform);
                        ch.put("name", "");
                        ch.put("id", "");
                        out.put(ch);
                    } catch (Exception ignored) {}
                }
            }
        }
        return out;
    }

    /** structuredContent if present, else JSON-parsed text content, else raw text. */
    private Object extractPayload(JSONObject mcpResult) {
        if (mcpResult == null) return null;
        JSONObject structured = mcpResult.optJSONObject("structuredContent");
        if (structured != null) return structured;
        JSONArray content = mcpResult.optJSONArray("content");
        if (content != null) {
            for (int i = 0; i < content.length(); i++) {
                JSONObject part = content.optJSONObject(i);
                if (part == null) continue;
                String text = part.optString("text", "");
                if (text.isEmpty()) continue;
                try { return new JSONObject(text); } catch (Exception ignored) {}
                try { return new JSONArray(text); } catch (Exception ignored) {}
                return text;
            }
        }
        return mcpResult;
    }

    private void walkForChannels(Object node, String keyHint, JSONArray out) {
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) walkForChannels(arr.opt(i), keyHint, out);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) node;
        String platformRaw = firstNonEmpty(obj, "platform", "provider", "type",
                "channel_type", "channel", "network", "service",
                "platform_type", "social_network", "kind");
        String platform = normalizePlatform(platformRaw);
        if (platform == null) platform = normalizePlatform(keyHint);
        String name = firstNonEmpty(obj, "name", "title", "handle", "username",
                "channel_name", "page_name", "display_name", "account_name",
                "profile_name", "pageName", "channelName", "displayName");
        String id = firstNonEmpty(obj, "id", "connection_id", "channel_id", "account_id",
                "accountId", "connectionId", "channelId", "profile_id", "profileId");
        if (platform != null && (!name.isEmpty() || !id.isEmpty())) {
            boolean dup = false;
            for (int i = 0; i < out.length(); i++) {
                JSONObject ch = out.optJSONObject(i);
                if (ch != null && platform.equals(ch.optString("platform"))
                        && name.equals(ch.optString("name"))
                        && id.equals(ch.optString("id"))) { dup = true; break; }
            }
            if (!dup) {
                try {
                    JSONObject ch = new JSONObject();
                    ch.put("platform", platform);
                    ch.put("name", name);
                    ch.put("id", id);
                    out.put(ch);
                } catch (Exception ignored) {}
            }
        }
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object child = obj.opt(key);
            if (child instanceof JSONObject || child instanceof JSONArray) {
                walkForChannels(child, key, out);
            }
        }
    }

    private String firstNonEmpty(JSONObject obj, String... keys) {
        for (String key : keys) {
            Object v = obj.opt(key);
            if (v instanceof String && !((String) v).trim().isEmpty()) return ((String) v).trim();
            if (v instanceof Number) return String.valueOf(v);
        }
        return "";
    }

    private String normalizePlatform(String raw) {
        if (raw == null) return null;
        String r = raw.trim().toLowerCase();
        if (r.contains("messenger")) return "Messenger";
        if (r.contains("facebook")) return "Facebook";
        if (r.contains("youtube")) return "YouTube";
        if (r.contains("instagram")) return "Instagram";
        if (r.contains("tiktok")) return "TikTok";
        if (r.contains("telegram")) return "Telegram";
        if (r.equals("x") || r.contains("twitter")) return "X";
        return null;
    }


    // ---------- v3.0 professional structure ----------
    private interface AiCallback { void done(String text); }

    private TextView sectionHeader(String label) {
        TextView t = text(label, 14, 0xE6EDE9FF, true);
        t.setPadding(dp(4), dp(14), dp(4), dp(2));
        return t;
    }

    private String fmtNum(long v) {
        if (v < 0) return "—";
        if (v >= 1000000) return String.format(Locale.US, "%.1fM", v / 1000000.0);
        if (v >= 1000) return String.format(Locale.US, "%.1fK", v / 1000.0);
        return String.valueOf(v);
    }

    private String fmtDate(long ms) {
        return new SimpleDateFormat("d MMM, h:mm a", dateLocale()).format(new Date(ms));
    }

    // ----- local posts (draft / scheduled) -----
    private JSONArray loadLocalPosts() {
        try {
            String j = prefs.getString("local_posts_json", "");
            if (j != null && !j.isEmpty()) return new JSONArray(j);
        } catch (Exception ignored) {}
        return new JSONArray();
    }
    private void saveLocalPosts(JSONArray a) {
        prefs.edit().putString("local_posts_json", a.toString()).apply();
    }
    private JSONObject findLocalPost(long id) {
        JSONArray a = loadLocalPosts();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") == id) return o;
        }
        return null;
    }
    private void upsertLocalPost(JSONObject post) {
        JSONArray a = loadLocalPosts();
        JSONArray out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") == post.optLong("id")) { out.put(post); replaced = true; }
            else if (o != null) out.put(o);
        }
        if (!replaced) out.put(post);
        saveLocalPosts(out);
    }
    private void deleteLocalPost(long id) {
        PublishEngine.cancelAlarm(this, id);
        JSONArray a = loadLocalPosts(); JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") != id) out.put(o);
        }
        saveLocalPosts(out);
    }
    private String postPlatformsText(JSONObject post) {
        JSONArray arr = post.optJSONArray("platforms");
        StringBuilder sb = new StringBuilder();
        if (arr != null) for (int i = 0; i < arr.length(); i++) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(arr.optString(i));
        }
        return sb.toString();
    }

    // ----- analytics snapshots (only real fetched data) -----
    private JSONObject loadSnapshots() {
        try {
            String j = prefs.getString("analytics_snapshots_json", "");
            if (j != null && !j.isEmpty()) return new JSONObject(j);
        } catch (Exception ignored) {}
        return new JSONObject();
    }
    private JSONArray snapshotsFor(String platform) {
        JSONArray a = loadSnapshots().optJSONArray(platform);
        return a == null ? new JSONArray() : a;
    }
    private JSONObject latestSnapshot(String platform) {
        JSONArray a = snapshotsFor(platform);
        return a.length() == 0 ? null : a.optJSONObject(a.length() - 1);
    }
    private void saveSnapshot(String platform, long followers, long views, long engagement, String topTitle) {
        try {
            JSONObject all = loadSnapshots();
            JSONArray a = all.optJSONArray(platform);
            if (a == null) a = new JSONArray();
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            JSONObject snap = new JSONObject();
            snap.put("t", System.currentTimeMillis()); snap.put("day", today);
            snap.put("followers", followers); snap.put("views", views);
            snap.put("engagement", engagement); snap.put("top", topTitle == null ? "" : topTitle);
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !today.equals(o.optString("day"))) out.put(o);
            }
            out.put(snap);
            while (out.length() > 90) out.remove(0);
            all.put(platform, out);
            prefs.edit().putString("analytics_snapshots_json", all.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ----- Home dashboard pieces -----
    private View dashboardStats() {
        long followers = -1, views = -1, engagement = -1;
        for (String platform : PLATFORMS) {
            JSONObject snap = latestSnapshot(platform);
            if (snap == null) continue;
            if (snap.optLong("followers", -1) >= 0) followers = (followers < 0 ? 0 : followers) + snap.optLong("followers");
            if (snap.optLong("views", -1) >= 0) views = (views < 0 ? 0 : views) + snap.optLong("views");
            if (snap.optLong("engagement", -1) >= 0) engagement = (engagement < 0 ? 0 : engagement) + snap.optLong("engagement");
        }
        int scheduled = 0, drafts = 0;
        JSONArray posts = loadLocalPosts();
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o == null) continue;
            if ("scheduled".equals(o.optString("status"))) scheduled++;
            else if ("draft".equals(o.optString("status"))) drafts++;
        }
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        String greet = "আসসালামু আলাইকুম, " + appDisplayName();
        wrap.addView(text(greet, 16, LIGHT_TEXT, true));
        wrap.addView(text(new SimpleDateFormat("EEEE, d MMMM", dateLocale()).format(new Date())
                + (followers < 0 ? "  ·  data পেতে Analytics-এ Refresh করুন" : "  ·  MCP data"),
                12, 0xCCC4BEE6, false));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(statCard(fmtNum(followers), "Followers"));
        row.addView(statCard(String.valueOf(scheduled + drafts), "Draft/Scheduled"));
        row.addView(statCard(fmtNum(engagement >= 0 ? engagement : views),
                engagement >= 0 ? "Engagement" : "Views"));
        wrap.addView(row);
        return wrap;
    }
    private View statCard(String value, String label) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x66262052); bg.setCornerRadius(dp(16)); bg.setStroke(dp(1), 0x805B4CAD);
        c.setBackground(bg);
        c.setPadding(dp(8), dp(12), dp(8), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(10), dp(4), dp(10));
        c.setLayoutParams(lp);
        c.addView(text(value, 20, LIGHT_TEXT, true));
        c.addView(text(label, 11, 0xCCC4BEE6, false));
        return c;
    }
    private View quickActions() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(quickBtn("＋ Post", new Runnable() { public void run() { showComposer(0); } }));
        row.addView(quickBtn("🗓 Calendar", new Runnable() { public void run() { showCalendar(); } }));
        row.addView(quickBtn("📥 Inbox", new Runnable() { public void run() { showInbox(); } }));
        row.addView(quickBtn("📊 Analytics", new Runnable() { public void run() { showAnalytics(); } }));
        row.addView(quickBtn("🕘 History", new Runnable() { public void run() { historyReturn = "home"; showHistory(); } }));
        return row;
    }
    private Button quickBtn(String label, final Runnable action) {
        Button b = new Button(this);
        b.setText(ui(label)); b.setTextSize(12); b.setAllCaps(false);
        b.setTextColor(LIGHT_TEXT); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(0); b.setMinimumHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_COLOR); bg.setStroke(dp(1), CARD_STROKE); bg.setCornerRadius(dp(18));
        b.setBackground(bg);
        b.setPadding(dp(4), dp(9), dp(4), dp(9));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(2), dp(4), dp(12));
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        return b;
    }

    // ----- Gemini one-shot (caption / hashtag / reply) -----
    private void askGemini(final String prompt, final TextView status, final AiCallback cb) {
        if (status != null) status.setText(ui("AI লিখছে…"));
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray contents = new JSONArray();
                    JSONObject turn = new JSONObject(); turn.put("role", "user");
                    JSONArray parts = new JSONArray();
                    parts.put(new JSONObject().put("text", prompt));
                    turn.put("parts", parts); contents.put(turn);
                    GeminiClient client = new GeminiClient(
                            prefs.getString("gemini_model", "auto"),
                            prefs.getString("last_working_model", ""));
                    client.streamChat(contents,
                            "আপনি social media assistant. শুধু চাওয়া লেখাটাই দিন, বাড়তি কথা নয়।",
                            null, "low", new GeminiClient.Callback() {
                        public void onTextDelta(String d, String full) {}
                        public void onStatus(String m) {}
                        public void onTryingModel(String m, boolean f) {}
                        public void onComplete(final String full, List<JSONObject> calls,
                                               String modelUsed, JSONArray raw) {
                            prefs.edit().putString("last_working_model", modelUsed).apply();
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (status != null) status.setText(ui("✅ হয়ে গেছে"));
                                    cb.done(full == null ? "" : full.trim());
                                }
                            });
                        }
                        public void onError(String message, int code) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    if (status != null) status.setText(ui("❌ ব্যর্থ"));
                                }
                            });
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() { if (status != null) status.setText(ui("❌ ব্যর্থ")); }
                    });
                }
            }
        }).start();
    }

    // ----- MCP tool discovery for data screens -----
    private String findMcpTool(String[] mustAny, String[] exclude, boolean write) {
        if (mcpToolsCache == null) return null;
        String best = null; int bestScore = 0;
        for (int i = 0; i < mcpToolsCache.length(); i++) {
            JSONObject t = mcpToolsCache.optJSONObject(i);
            if (t == null) continue;
            String name = t.optString("name", "");
            String n = name.toLowerCase(Locale.US);
            if (write == Tools.isReadTool(name)) continue;
            boolean bad = false;
            for (String ex : exclude) if (n.contains(ex)) { bad = true; break; }
            if (bad) continue;
            int score = 0;
            for (String k : mustAny) if (n.contains(k)) score += 3;
            if (score > bestScore) { bestScore = score; best = name; }
        }
        return bestScore >= 3 ? best : null;
    }
    /** Background thread only. Tries platform args, then empty args. */
    private JSONObject callMcpToolSmart(String tool, String platform) throws Exception {
        McpClient client = new McpClient(mcpUrl(), ensureMcpToken());
        client.initialize();
        JSONObject args = new JSONObject();
        if (platform != null) {
            args.put("platform", platform.toLowerCase(Locale.US));
            JSONObject ch = channelForPlatform(platform);
            if (ch != null && !ch.optString("id").isEmpty()) {
                args.put("channel_id", ch.optString("id"));
                args.put("account_id", ch.optString("id"));
                args.put("connection_id", ch.optString("id"));
            }
        }
        try {
            return client.callTool(tool, args);
        } catch (Exception e) {
            if (args.length() == 0) throw e;
            return client.callTool(tool, new JSONObject());
        }
    }
    private long jsonLong(Object v) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try { return (long) Double.parseDouble(((String) v).replaceAll("[^0-9.]", "")); }
            catch (Exception ignored) {}
        }
        return -1;
    }
    private void collectMetrics(Object node, long[] m, String[] top) {
        // m: followers, views, likes, comments, shares, engagement, topViews
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectMetrics(a.opt(i), m, top);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String title = firstNonEmpty(o, "title", "caption", "text", "name");
        long thisViews = -1;
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next(); String lk = k.toLowerCase(Locale.US);
            Object v = o.opt(k);
            long num = jsonLong(v);
            if (num >= 0) {
                if (lk.contains("follower") || lk.contains("subscriber")) m[0] = Math.max(m[0], num);
                else if (lk.contains("view") || lk.contains("impression") || lk.contains("reach")) {
                    m[1] = Math.max(m[1], num); thisViews = Math.max(thisViews, num);
                }
                else if (lk.contains("like")) m[2] = Math.max(m[2], num);
                else if (lk.contains("comment")) m[3] = Math.max(m[3], num);
                else if (lk.contains("share")) m[4] = Math.max(m[4], num);
                else if (lk.contains("engagement") || lk.contains("interaction")) m[5] = Math.max(m[5], num);
            }
            if (v instanceof JSONObject || v instanceof JSONArray) collectMetrics(v, m, top);
        }
        if (!title.isEmpty() && thisViews > m[6]) { m[6] = thisViews; top[0] = title; }
    }
    private void refreshAnalytics(final String platform, final TextView status) {
        if (!mcpConnected()) { status.setText(ui("আগে MCP Connect করুন (Profile → Settings)")); return; }
        status.setText(ui("Data আনা হচ্ছে…"));
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (mcpToolsCache == null || mcpToolsCache.length() == 0) refreshMcpData();
                    String tool = findMcpTool(
                            new String[]{"analytic", "insight", "stats", "statistic", "report", "overview", "channel", "account"},
                            new String[]{"post", "comment", "message", "inbox"}, false);
                    if (tool == null) throw new Exception("no tool");
                    JSONObject result = callMcpToolSmart(tool, platform);
                    long[] m = {-1, -1, -1, -1, -1, -1, -1};
                    String[] top = {""};
                    collectMetrics(extractPayload(result), m, top);
                    long engagement = m[5];
                    long sum = (m[2] < 0 ? 0 : m[2]) + (m[3] < 0 ? 0 : m[3]) + (m[4] < 0 ? 0 : m[4]);
                    if (sum > 0) engagement = Math.max(engagement, sum);
                    if (m[0] < 0 && m[1] < 0 && engagement < 0) throw new Exception("no data");
                    saveSnapshot(platform, m[0], m[1], engagement, top[0]);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(MainActivity.this,ui( "✅ Data আপডেট হয়েছে"), Toast.LENGTH_SHORT).show();
                            if ("analytics".equals(currentScreen)) showAnalytics();
                            else if ("home".equals(currentScreen)) showHome();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() { status.setText(ui("❌ Data পাওয়া যায়নি — MCP channel connect আছে কিনা দেখুন")); }
                    });
                }
            }
        }).start();
    }

    // ----- Calendar -----
    private long startOfDay(long ms) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
    private void showCalendar() {
        currentScreen = "calendar";
        stopVoice();
        if (calSelectedDay == 0) calSelectedDay = startOfDay(System.currentTimeMillis());
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("Calendar", 26, LIGHT_TEXT, true));
        root.addView(text("Scheduled ও draft post — দিন বেছে দেখুন", 14, 0xE6EDE9FF, false));

        // week strip: today-3 .. today+3
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        long today = startOfDay(System.currentTimeMillis());
        for (int i = -3; i <= 3; i++) {
            final long day = today + i * 86400000L;
            Calendar c = Calendar.getInstance(); c.setTimeInMillis(day);
            String label = new SimpleDateFormat("EEE", dateLocale()).format(new Date(day))
                    + "\n" + c.get(Calendar.DAY_OF_MONTH);
            boolean sel = day == calSelectedDay;
            TextView t = text(label, 13, sel ? Color.WHITE : LIGHT_TEXT, sel);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(4), dp(10), dp(4), dp(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(16));
            bg.setColor(sel ? 0xFF7C3AED : 0x66262052);
            bg.setStroke(dp(1), sel ? 0xFFDB2777 : 0x805B4CAD);
            t.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(12), dp(3), dp(6));
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { calSelectedDay = day; showCalendar(); }
            });
            strip.addView(t);
        }
        root.addView(strip);

        // best-time suggestion
        LinearLayout best = card();
        best.addView(text("⭐ Best time", 16, LIGHT_TEXT, true));
        best.addView(text(bestTimeText(), 14, 0xFFD8D2F5, false));
        root.addView(best);

        Button create = primaryButton("＋  নতুন Post");
        create.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showComposer(0); }
        });
        root.addView(create);
        Button histBtn = compactButton(lightButton("🕘  History — সব post", LIGHT_TEXT));
        LinearLayout.LayoutParams histLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        histLp.setMargins(0, dp(6), 0, 0);
        histBtn.setLayoutParams(histLp);
        histBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { historyReturn = "calendar"; showHistory(); }
        });
        root.addView(histBtn);

        root.addView(sectionHeader(new SimpleDateFormat("EEEE, d MMMM", dateLocale())
                .format(new Date(calSelectedDay))));
        JSONArray posts = loadLocalPosts();
        int shown = 0;
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o == null) continue;
            if (startOfDay(o.optLong("time")) == calSelectedDay) {
                root.addView(localPostCard(o)); shown++;
            }
        }
        if (shown == 0) {
            LinearLayout empty = card();
            empty.addView(text("এই দিনে কোনো post নেই। ＋ নতুন Post চাপ দিন।", 14, 0xFFB8B2D9, false));
            root.addView(empty);
        }
        root.addView(sectionHeader("সব Draft / Scheduled"));
        int all = 0;
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o == null) continue;
            root.addView(localPostCard(o)); all++;
        }
        if (all == 0) {
            LinearLayout empty = card();
            empty.addView(text("এখনো কিছু নেই।", 14, 0xFFB8B2D9, false));
            root.addView(empty);
        }
        setTabContent(scroll, "calendar");
    }
    private String bestTimeText() {
        int[] hours = new int[24]; int total = 0;
        JSONArray posts = loadLocalPosts();
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o == null || !"scheduled".equals(o.optString("status"))) continue;
            Calendar c = Calendar.getInstance(); c.setTimeInMillis(o.optLong("time"));
            hours[c.get(Calendar.HOUR_OF_DAY)]++; total++;
        }
        if (total == 0) return "সাধারণত রাত ৮টা ভালো সময় — নিজের data জমলে এখানে সেটাই দেখাবে।";
        int bestH = 20;
        for (int h = 0; h < 24; h++) if (hours[h] > hours[bestH]) bestH = h;
        Calendar c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, bestH); c.set(Calendar.MINUTE, 0);
        return "আপনার scheduled post অনুযায়ী: "
                + new SimpleDateFormat("h:mm a", dateLocale()).format(c.getTime());
    }
    private View localPostCard(final JSONObject post) {
        LinearLayout c = card();
        String status = post.optString("status", "draft");
        String statusLabel = "scheduled".equals(status) ? "🗓 Scheduled"
                : "published".equals(status) ? "✅ Published"
                : "failed".equals(status) ? "❌ Publish হয়নি" : "✏️ Draft";
        c.addView(text(statusLabel + "  ·  " + fmtDate(post.optLong("time")), 13,
                "scheduled".equals(status) || "published".equals(status)
                        ? 0xFF4ADE80 : 0xFFFBBF24, true));
        String title = post.optString("title", "");
        if (!title.isEmpty()) c.addView(text(title, 15, LIGHT_TEXT, true));
        String caption = post.optString("caption", "");
        c.addView(text(caption.length() > 140 ? caption.substring(0, 140) + "…" : caption,
                15, LIGHT_TEXT, false));
        String mediaName = post.optString("media_name", "");
        if (!mediaName.isEmpty()) {
            c.addView(text(("video".equals(post.optString("media_type")) ? "🎬 " : "🖼️ ")
                    + mediaName, 13, 0xFFB8B2D9, false));
        }
        c.addView(text(postPlatformsText(post), 13, 0xFFB8B2D9, false));
        String err = post.optString("publish_error", "");
        if (!err.isEmpty()) c.addView(text(err, 12, 0xFFFCA5A5, false));
        String res = post.optString("publish_result", "");
        if (!res.isEmpty()) c.addView(text(res, 12, 0xFF4ADE80, false));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button edit = compactButton(lightButton("Edit", LIGHT_TEXT));
        edit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showComposer(post.optLong("id")); }
        });
        Button del = compactButton(lightButton("Delete", 0xFFFCA5A5));
        del.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                deleteLocalPost(post.optLong("id"));
                Toast.makeText(MainActivity.this,ui( "Delete হয়েছে"), Toast.LENGTH_SHORT).show();
                if ("drafts".equals(currentScreen)) showDrafts(); else showCalendar();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(8), dp(4), 0);
        edit.setLayoutParams(lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.setMargins(dp(4), dp(8), dp(4), 0);
        del.setLayoutParams(lp2);
        row.addView(edit); row.addView(del);
        c.addView(row);
        return c;
    }
    private void showDrafts() {
        currentScreen = "drafts";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("Drafts", 26, LIGHT_TEXT, true));
        JSONArray posts = loadLocalPosts();
        if (posts.length() == 0) {
            LinearLayout empty = card();
            empty.addView(text("কোনো draft নেই।", 14, 0xFFB8B2D9, false));
            root.addView(empty);
        }
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o != null) root.addView(localPostCard(o));
        }
        setTabContent(scroll, "profile");
    }


    // ----- History (v3.6: professional post cards) -----
    private void showHistory() {
        currentScreen = "history";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("History", 26, LIGHT_TEXT, true));
        root.addView(text("Published, scheduled ও draft — সব post এক জায়গায়",
                13, 0xFFB8B2D9, false));

        // Filter chips
        String[][] filters = {{"all", "সব"}, {"published", "Published"},
                {"scheduled", "Scheduled"}, {"draft", "Draft"}};
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < filters.length; i++) {
            final String key = filters[i][0];
            boolean on = key.equals(historyFilter);
            TextView chip = text(filters[i][1], 12, on ? Color.WHITE : LIGHT_TEXT, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(6), dp(7), dp(6), dp(7));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(18));
            bg.setColor(on ? 0xFF7C3AED : CARD_ALT);
            bg.setStroke(dp(1), on ? 0xFFDB2777 : CARD_STROKE);
            chip.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(10), dp(3), dp(8));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { historyFilter = key; showHistory(); }
            });
            chips.addView(chip);
        }
        root.addView(chips);

        // Newest first
        JSONArray posts = loadLocalPosts();
        java.util.List<JSONObject> list = new ArrayList<JSONObject>();
        for (int i = 0; i < posts.length(); i++) {
            JSONObject o = posts.optJSONObject(i);
            if (o == null) continue;
            String st = o.optString("status", "draft");
            if (!"all".equals(historyFilter) && !historyFilter.equals(st)) continue;
            list.add(o);
        }
        java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
            public int compare(JSONObject a, JSONObject b) {
                long ta = a.optLong("time"), tb = b.optLong("time");
                return ta < tb ? 1 : (ta > tb ? -1 : 0);
            }
        });
        if (list.isEmpty()) {
            LinearLayout empty = card();
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.addView(text("🕘", 34, LIGHT_TEXT, false));
            TextView msg = text("all".equals(historyFilter)
                    ? "এখনো কোনো post নেই।\n＋ Post চাপ দিয়ে প্রথম post বানিন।"
                    : "এই ধরনের কোনো post নেই।", 14, 0xFFB8B2D9, false);
            msg.setGravity(Gravity.CENTER);
            msg.setPadding(0, dp(6), 0, dp(4));
            empty.addView(msg);
            root.addView(empty);
        } else {
            for (JSONObject o : list) root.addView(historyCard(o));
        }
        setTabContent(scroll, "home".equals(historyReturn) ? "home"
                : "calendar".equals(historyReturn) ? "calendar" : "profile");
    }

    private int platformIndex(String name) {
        for (int i = 0; i < PLATFORMS.length; i++)
            if (PLATFORMS[i].equalsIgnoreCase(name)) return i;
        return -1;
    }

    private Bitmap historyThumbBitmap(JSONObject post) {
        String uri = post.optString("media_uri", "");
        if (uri.isEmpty()) return null;
        String key = "local:" + uri;
        Bitmap cached = thumbCache.get(key);
        if (cached != null) return cached;
        Bitmap bmp = null;
        try {
            if ("video".equals(post.optString("media_type"))) {
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(this, Uri.parse(uri));
                    bmp = r.getFrameAtTime(1000000);
                } finally { try { r.release(); } catch (Exception ignored) {} }
            } else {
                bmp = loadBitmap(Uri.parse(uri), 320);
            }
        } catch (Exception ignored) {}
        if (bmp != null) {
            if (thumbCache.size() > 24) thumbCache.clear();
            thumbCache.put(key, bmp);
        }
        return bmp;
    }

    private View historyThumb(JSONObject post) {
        FrameLayout frame = new FrameLayout(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(54), dp(54));
        lp.setMargins(0, 0, dp(8), 0);
        frame.setLayoutParams(lp);
        Bitmap bmp = historyThumbBitmap(post);
        if (bmp != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            iv.setClipToOutline(true);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
                }
            });
            frame.addView(iv);
            if ("video".equals(post.optString("media_type"))) {
                TextView play = text("▶", 13, Color.WHITE, true);
                play.setGravity(Gravity.CENTER);
                play.setBackgroundColor(0x66000000);
                play.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                frame.addView(play);
            }
        } else {
            // Platform-gradient placeholder with first platform icon
            JSONArray arr = post.optJSONArray("platforms");
            String first = (arr != null && arr.length() > 0) ? arr.optString(0) : "";
            int idx = platformIndex(first);
            int c1 = idx >= 0 ? PLATFORM_COLORS[idx] : 0xFF7C3AED;
            TextView ph = text(idx >= 0 ? PLATFORM_ICONS[idx] : "✏️", 19, Color.WHITE, true);
            ph.setGravity(Gravity.CENTER);
            ph.setBackground(gradient(c1, 0xFFDB2777, dp(12)));
            ph.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            frame.addView(ph);
        }
        return frame;
    }

    private TextView statusPill(String status) {
        String label; int fg, bgc;
        if ("published".equals(status)) { label = "Published"; fg = 0xFF86EFAC; bgc = 0xFF14532D; }
        else if ("scheduled".equals(status)) { label = "Scheduled"; fg = 0xFFFDE68A; bgc = 0xFF713F12; }
        else if ("failed".equals(status)) { label = "Failed"; fg = 0xFFFCA5A5; bgc = 0xFF7F1D1D; }
        else { label = "Draft"; fg = 0xFFD8D2F5; bgc = 0xFF3B3566; }
        TextView pill = text(label, 10, fg, true);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(7), dp(2), dp(7), dp(2));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgc); bg.setCornerRadius(dp(12)); bg.setStroke(dp(1), fg);
        pill.setBackground(bg);
        return pill;
    }

    private View historyCard(final JSONObject post) {
        LinearLayout c = card();
        c.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(3), 0, dp(3));
        c.setLayoutParams(clp);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(historyThumb(post));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String title = post.optString("title", "").trim();
        String caption = post.optString("caption", "").trim();
        String headline = !title.isEmpty() ? title
                : (!caption.isEmpty() ? caption : "(caption নেই)");
        TextView head = text(headline, 14, LIGHT_TEXT, true);
        head.setMaxLines(2);
        head.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(head);
        if (!title.isEmpty() && !caption.isEmpty()) {
            TextView cap = text(caption, 11, 0xFFC4BEE6, false);
            cap.setMaxLines(1);
            cap.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(cap);
        }

        // Platform icons + names
        LinearLayout plats = new LinearLayout(this);
        plats.setOrientation(LinearLayout.HORIZONTAL);
        plats.setGravity(Gravity.CENTER_VERTICAL);
        plats.setPadding(0, dp(3), 0, 0);
        JSONArray arr = post.optJSONArray("platforms");
        if (arr != null) for (int i = 0; i < arr.length(); i++) {
            int idx = platformIndex(arr.optString(i));
            if (idx < 0) continue;
            TextView icon = text(PLATFORM_ICONS[idx], 11, Color.WHITE, true);
            icon.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(PLATFORM_COLORS[idx]);
            bg.setStroke(dp(1), 0x805B4CAD);
            icon.setBackground(bg);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(17), dp(17));
            ilp.setMargins(0, 0, dp(4), 0);
            icon.setLayoutParams(ilp);
            plats.addView(icon);
        }
        TextView platNames = text(postPlatformsText(post), 11, 0xFFB8B2D9, false);
        platNames.setMaxLines(1);
        platNames.setEllipsize(TextUtils.TruncateAt.END);
        plats.addView(platNames);
        mid.addView(plats);

        // Date + views/likes when known
        String meta = "🕘 " + fmtDate(post.optLong("time"));
        long views = post.optLong("views", post.optLong("view_count", -1));
        long likes = post.optLong("likes", post.optLong("like_count", -1));
        if (views >= 0) meta += "   👁 " + fmtNum(views);
        if (likes >= 0) meta += "   ♥ " + fmtNum(likes);
        TextView metaTv = text(meta, 11, HINT_TEXT, false);
        metaTv.setPadding(0, dp(2), 0, 0);
        mid.addView(metaTv);

        row.addView(mid);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        right.addView(statusPill(post.optString("status", "draft")));
        row.addView(right);
        c.addView(row);

        c.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showHistoryDetail(post); }
        });
        c.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { confirmDeleteHistory(post); return true; }
        });
        return c;
    }

    private void showHistoryDetail(final JSONObject post) {
        StringBuilder sb = new StringBuilder();
        sb.append(postSummaryText(post));
        sb.append("\n\nStatus: ").append(post.optString("status", "draft"));
        sb.append("\n🕘 ").append(fmtDate(post.optLong("time")));
        long views = post.optLong("views", post.optLong("view_count", -1));
        long likes = post.optLong("likes", post.optLong("like_count", -1));
        if (views >= 0) sb.append("\n👁 Views: ").append(fmtNum(views));
        if (likes >= 0) sb.append("\n♥ Likes: ").append(fmtNum(likes));
        String res = post.optString("publish_result", "");
        if (!res.isEmpty()) sb.append("\n\n").append(res);
        String err = post.optString("publish_error", "");
        if (!err.isEmpty()) sb.append("\n\n❌ ").append(err);
        String headline = post.optString("title", "").trim();
        if (headline.isEmpty()) headline = post.optString("caption", "").trim();
        if (headline.length() > 60) headline = headline.substring(0, 60) + "…";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(headline.isEmpty() ? "Post" : headline)
                .setMessage(sb.toString())
                .setNegativeButton("বন্ধ করুন", null)
                .setNeutralButton("Delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { confirmDeleteHistory(post); }
                });
        // Published post edit করা যায় না; বাকিগুলো composer-এ edit হবে।
        if (!"published".equals(post.optString("status"))) {
            b.setPositiveButton(ui("✏️ Edit"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { showComposer(post.optLong("id")); }
            });
        }
        b.show();
    }

    private void confirmDeleteHistory(final JSONObject post) {
        new AlertDialog.Builder(this)
                .setTitle("Delete করবে?")
                .setMessage("এই post-টা History থেকে মুছে যাবে।")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        deleteLocalPost(post.optLong("id"));
                        Toast.makeText(MainActivity.this,ui( "Delete হয়েছে"),
                                Toast.LENGTH_SHORT).show();
                        showHistory();
                    }
                })
                .setNegativeButton("বাতিল", null)
                .show();
    }

    // ----- Create post composer (v3.1: media + platform fields) -----
    private boolean[] composerSelected;

    private void showComposer(final long editId) {
        currentScreen = "composer";
        stopVoice();
        final JSONObject existing = editId == 0 ? null : findLocalPost(editId);
        final boolean[] selected = new boolean[PLATFORMS.length];
        composerSelected = selected;
        final long[] when = {existing != null ? existing.optLong("time")
                : System.currentTimeMillis() + 3600000L};
        if (existing != null) {
            JSONArray arr = existing.optJSONArray("platforms");
            if (arr != null) for (int i = 0; i < PLATFORMS.length; i++)
                for (int j = 0; j < arr.length(); j++)
                    if (PLATFORMS[i].equals(arr.optString(j))) selected[i] = true;
            composerMediaUri = existing.optString("media_uri", "");
            composerMediaType = existing.optString("media_type", "");
            composerMediaName = existing.optString("media_name", "");
            composerMediaMime = existing.optString("media_mime", "");
            composerMediaSize = existing.optLong("media_size", 0);
        } else {
            composerMediaUri = ""; composerMediaType = "";
            composerMediaName = ""; composerMediaMime = ""; composerMediaSize = 0;
        }
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text(existing == null ? "নতুন Post" : "Post Edit", 26, LIGHT_TEXT, true));

        LinearLayout c = card();

        // Platform-specific containers (created before chips so toggles can use them)
        composerFbNote = text("", 13, 0xFF93C5FD, true);
        composerFbNote.setPadding(0, dp(6), 0, 0);
        final LinearLayout ytSection = new LinearLayout(this);
        ytSection.setOrientation(LinearLayout.VERTICAL);
        ytSection.addView(compactLabel("▶ YouTube Title"));
        final EditText ytTitle = new EditText(this);
        ytTitle.setHint("ভিডিওর title");
        ytTitle.setSingleLine(false);
        ytTitle.setMinLines(1);
        if (existing != null) ytTitle.setText(existing.optString("title", ""));
        ytSection.addView(styleInput(ytTitle));
        ytSection.addView(compactLabel("▶ YouTube Description (hashtag এখানে)"));
        final EditText ytDesc = new EditText(this);
        ytDesc.setHint("Description লেখো… hashtag এখানেই যাবে");
        ytDesc.setMinLines(2);
        ytDesc.setGravity(Gravity.TOP);
        if (existing != null) ytDesc.setText(existing.optString("description", ""));
        ytSection.addView(styleInput(ytDesc));

        c.addView(compactLabel("কোন platform-এ যাবে?"));
        LinearLayout chips1 = new LinearLayout(this); chips1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout chips2 = new LinearLayout(this); chips2.setOrientation(LinearLayout.HORIZONTAL);
        final Button[] chipBtns = new Button[PLATFORMS.length];
        for (int i = 0; i < PLATFORMS.length; i++) {
            final int idx = i;
            Button chip = new Button(this);
            chip.setText(ui(PLATFORMS[i])); chip.setTextSize(12); chip.setAllCaps(false);
            chip.setMinHeight(0); chip.setMinimumHeight(0);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    selected[idx] = !selected[idx];
                    stylePlatformChip(chipBtns[idx], selected[idx]);
                    updateComposerPlatformFields(selected, ytSection);
                }
            });
            chipBtns[i] = chip;
            stylePlatformChip(chip, selected[i]);
            (i < 4 ? chips1 : chips2).addView(chip);
        }
        c.addView(chips1); c.addView(chips2);
        c.addView(composerFbNote);

        // Media picker
        c.addView(compactLabel("Photo / Video (ফোন থেকে)"));
        LinearLayout mediaRow = new LinearLayout(this);
        mediaRow.setOrientation(LinearLayout.HORIZONTAL);
        Button photoBtn = compactButton(lightButton("🖼️ Photo যোগ করুন", LIGHT_TEXT));
        photoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickMedia("image"); }
        });
        Button videoBtn = compactButton(lightButton("🎬 Video যোগ করুন", LIGHT_TEXT));
        videoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickMedia("video"); }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.setMargins(dp(4), dp(4), dp(4), 0); photoBtn.setLayoutParams(mlp);
        LinearLayout.LayoutParams mlp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp2.setMargins(dp(4), dp(4), dp(4), 0); videoBtn.setLayoutParams(mlp2);
        mediaRow.addView(photoBtn); mediaRow.addView(videoBtn);
        c.addView(mediaRow);

        composerMediaBox = new LinearLayout(this);
        composerMediaBox.setOrientation(LinearLayout.VERTICAL);
        composerMediaPreview = new ImageView(this);
        composerMediaPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams plpImg = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(120));
        plpImg.setMargins(dp(4), dp(8), dp(4), 0);
        composerMediaPreview.setLayoutParams(plpImg);
        FrameLayout mediaFrame = new FrameLayout(this);
        mediaFrame.addView(composerMediaPreview);
        Button removeMedia = new Button(this);
        removeMedia.setText(ui("✕ Remove"));
        removeMedia.setTextSize(12);
        removeMedia.setAllCaps(false);
        removeMedia.setTypeface(Typeface.DEFAULT_BOLD);
        removeMedia.setTextColor(Color.WHITE);
        removeMedia.setMinHeight(0);
        removeMedia.setMinimumHeight(0);
        removeMedia.setMinWidth(0);
        removeMedia.setMinimumWidth(0);
        removeMedia.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable rmBg = new GradientDrawable();
        rmBg.setColor(0xCC7F1D1D);
        rmBg.setCornerRadius(dp(16));
        rmBg.setStroke(dp(1), 0xFFFCA5A5);
        removeMedia.setBackground(rmBg);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.TOP | Gravity.END;
        rlp.setMargins(0, dp(14), dp(10), 0);
        removeMedia.setLayoutParams(rlp);
        removeMedia.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                composerMediaUri = ""; composerMediaType = "";
                composerMediaName = ""; composerMediaMime = ""; composerMediaSize = 0;
                refreshComposerMedia();
            }
        });
        mediaFrame.addView(removeMedia);
        composerMediaBox.addView(mediaFrame);
        composerMediaLabel = text("", 13, 0xFFD8D2F5, true);
        composerMediaLabel.setPadding(dp(4), dp(6), dp(4), 0);
        composerMediaBox.addView(composerMediaLabel);
        c.addView(composerMediaBox);

        c.addView(compactLabel("Caption"));
        final EditText caption = new EditText(this);
        caption.setHint("কী নিয়ে post? এখানে লেখো, বা AI দিয়ে লেখাও…");
        caption.setMinLines(3);
        caption.setGravity(Gravity.TOP);
        if (existing != null) caption.setText(existing.optString("caption", ""));
        c.addView(styleInput(caption));
        c.addView(ytSection);

        final TextView status = text("", 13, 0xFFD8D2F5, true);
        status.setPadding(0, dp(8), 0, dp(4));

        LinearLayout aiRow = new LinearLayout(this); aiRow.setOrientation(LinearLayout.HORIZONTAL);
        Button aiCaption = compactButton(primaryButton("✨ AI Caption"));
        aiCaption.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String topic = caption.getText().toString().trim();
                if (topic.isEmpty()) { status.setText(ui("আগে বিষয়টা এক লাইনে লেখো")); return; }
                boolean yt = isSelected(selected, "YouTube");
                askGemini("এই বিষয়ে social media caption লেখো বাংলায়, আকর্ষণীয়, ২-৩ লাইন"
                        + (yt ? ", hashtag ছাড়া (hashtag description-এ যাবে): "
                              : ", শেষে ৩টা hashtag: ") + topic,
                        status, new AiCallback() {
                    public void done(String text) { if (!text.isEmpty()) caption.setText(text); }
                });
            }
        });
        Button aiTags = compactButton(lightButton("# Hashtag", LIGHT_TEXT));
        aiTags.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String topic = caption.getText().toString().trim();
                if (topic.isEmpty()) topic = ytTitle.getText().toString().trim();
                if (topic.isEmpty()) { status.setText(ui("আগে caption লেখো")); return; }
                final boolean yt = isSelected(selected, "YouTube");
                askGemini("এই caption-এর জন্য শুধু ৫টা hashtag দিন, এক লাইনে: " + topic,
                        status, new AiCallback() {
                    public void done(String text) {
                        if (text.isEmpty()) return;
                        if (yt) {
                            String old = ytDesc.getText().toString().trim();
                            ytDesc.setText(old.isEmpty() ? text : old + "\n" + text);
                            status.setText(ui("✅ Hashtag description-এ যোগ হয়েছে"));
                        } else {
                            caption.setText(caption.getText().toString().trim() + "\n" + text);
                        }
                    }
                });
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        alp.setMargins(dp(4), dp(8), dp(4), 0); aiCaption.setLayoutParams(alp);
        LinearLayout.LayoutParams alp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        alp2.setMargins(dp(4), dp(8), dp(4), 0); aiTags.setLayoutParams(alp2);
        aiRow.addView(aiCaption); aiRow.addView(aiTags);
        c.addView(aiRow);

        c.addView(compactLabel("Schedule সময়"));
        final Button whenBtn = compactButton(lightButton(fmtDate(when[0]), LIGHT_TEXT));
        whenBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final Calendar cal = Calendar.getInstance(); cal.setTimeInMillis(when[0]);
                new DatePickerDialog(MainActivity.this, new DatePickerDialog.OnDateSetListener() {
                    public void onDateSet(DatePicker view, int y, int m, int d) {
                        cal.set(y, m, d);
                        new TimePickerDialog(MainActivity.this, new TimePickerDialog.OnTimeSetListener() {
                            public void onTimeSet(TimePicker view, int h, int min) {
                                cal.set(Calendar.HOUR_OF_DAY, h);
                                cal.set(Calendar.MINUTE, min);
                                cal.set(Calendar.SECOND, 0);
                                when[0] = cal.getTimeInMillis();
                                whenBtn.setText(ui(fmtDate(when[0])));
                            }
                        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), false).show();
                    }
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH),
                        cal.get(Calendar.DAY_OF_MONTH)).show();
            }
        });
        c.addView(whenBtn);
        c.addView(status);

        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        Button draftBtn = compactButton(lightButton("Draft Save", LIGHT_TEXT));
        draftBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                JSONObject post = buildComposerPost(editId, caption, ytTitle, ytDesc,
                        selected, when[0], "draft", status, false);
                if (post == null) return;
                PublishEngine.cancelAlarm(MainActivity.this, post.optLong("id"));
                upsertLocalPost(post);
                Toast.makeText(MainActivity.this,ui( "✅ Draft save হয়েছে"),
                        Toast.LENGTH_SHORT).show();
                showCalendar();
            }
        });
        Button schedBtn = compactButton(primaryButton("🗓 Schedule"));
        schedBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (when[0] <= System.currentTimeMillis() + 30000) {
                    status.setText(ui("Schedule-এর সময় ভবিষ্যতে দিন"));
                    return;
                }
                JSONObject post = buildComposerPost(editId, caption, ytTitle, ytDesc,
                        selected, when[0], "scheduled", status, true);
                if (post == null) return;
                scheduleComposerPost(post, status);
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.setMargins(dp(4), dp(6), dp(4), 0); draftBtn.setLayoutParams(blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp2.setMargins(dp(4), dp(6), dp(4), 0); schedBtn.setLayoutParams(blp2);
        row.addView(draftBtn); row.addView(schedBtn);
        c.addView(row);

        Button publishBtn = compactButton(primaryButton("🚀 এখন Publish করুন"));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(dp(4), dp(8), dp(4), 0);
        publishBtn.setLayoutParams(plp);
        publishBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                JSONObject post = buildComposerPost(editId, caption, ytTitle, ytDesc,
                        selected, System.currentTimeMillis(), "draft", status, true);
                if (post == null) return;
                confirmPublish(post, status);
            }
        });
        c.addView(publishBtn);
        root.addView(c);
        updateComposerPlatformFields(selected, ytSection);
        refreshComposerMedia();
        setTabContent(scroll, "calendar");
    }

    private boolean isSelected(boolean[] selected, String platform) {
        for (int i = 0; i < PLATFORMS.length; i++) {
            if (PLATFORMS[i].equals(platform)) return selected[i];
        }
        return false;
    }

    private void updateComposerPlatformFields(boolean[] selected, LinearLayout ytSection) {
        ytSection.setVisibility(isSelected(selected, "YouTube")
                ? View.VISIBLE : View.GONE);
        refreshComposerFbNote();
    }

    private void refreshComposerFbNote() {
        if (composerFbNote == null || composerSelected == null) return;
        if (!isSelected(composerSelected, "Facebook")) {
            composerFbNote.setText(ui(""));
            composerFbNote.setVisibility(View.GONE);
            return;
        }
        composerFbNote.setVisibility(View.VISIBLE);
        if ("video".equals(composerMediaType)) {
            composerFbNote.setText(ui("📘 Facebook-এ video = Reels হিসেবে যাবে"));
        } else if ("image".equals(composerMediaType)) {
            composerFbNote.setText(ui("📘 Facebook-এ photo post হিসেবে যাবে"));
        } else {
            composerFbNote.setText(ui("📘 Facebook: photo দিলে photo post, video দিলে Reels"));
        }
    }

    private void pickMedia(String type) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("video".equals(type) ? "video/*" : "image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQ_MEDIA);
    }

    private String fmtSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        }
        return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
    }

    private void refreshComposerMedia() {
        if (composerMediaBox == null) return;
        if (composerMediaUri == null || composerMediaUri.isEmpty()) {
            composerMediaBox.setVisibility(View.GONE);
            refreshComposerFbNote();
            return;
        }
        composerMediaBox.setVisibility(View.VISIBLE);
        Bitmap bmp = null;
        Uri uri = Uri.parse(composerMediaUri);
        if ("video".equals(composerMediaType)) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(this, uri);
                bmp = retriever.getFrameAtTime(1000000);
            } catch (Exception ignored) {
            } finally {
                try { retriever.release(); } catch (Exception ignored) {}
            }
        } else {
            bmp = loadBitmap(uri, 720);
        }
        if (bmp != null) {
            composerMediaPreview.setVisibility(View.VISIBLE);
            composerMediaPreview.setImageBitmap(bmp);
        } else {
            composerMediaPreview.setVisibility(View.GONE);
        }
        composerMediaLabel.setText(ui(("video".equals(composerMediaType) ? "🎬 " : "🖼️ ")
                + composerMediaName
                + (composerMediaSize > 0 ? "  ·  " + fmtSize(composerMediaSize) : "")));
        refreshComposerFbNote();
    }

    private JSONObject buildComposerPost(long editId, EditText caption, EditText ytTitle,
                                         EditText ytDesc, boolean[] selected, long when,
                                         String statusName, TextView status,
                                         boolean strict) {
        String text = caption.getText().toString().trim();
        JSONArray plats = selectedPlatforms(selected);
        if (plats.length() == 0) {
            status.setText(ui("আগে platform বাছো"));
            return null;
        }
        if (text.isEmpty() && composerMediaUri.isEmpty()
                && ytTitle.getText().toString().trim().isEmpty()) {
            status.setText(ui("Caption বা photo/video দিন"));
            return null;
        }
        if (strict && isSelected(selected, "YouTube")
                && ytTitle.getText().toString().trim().isEmpty()) {
            status.setText(ui("YouTube-এর জন্য Title দিন"));
            return null;
        }
        try {
            JSONObject post = new JSONObject();
            post.put("id", editId == 0 ? System.currentTimeMillis() : editId);
            post.put("caption", text);
            post.put("title", ytTitle.getText().toString().trim());
            post.put("description", ytDesc.getText().toString().trim());
            post.put("platforms", plats);
            post.put("status", statusName);
            post.put("time", when);
            post.put("media_uri", composerMediaUri);
            post.put("media_type", composerMediaType);
            post.put("media_name", composerMediaName);
            post.put("media_mime", composerMediaMime);
            post.put("media_size", composerMediaSize);
            return post;
        } catch (Exception e) {
            status.setText(ui("❌ ব্যর্থ"));
            return null;
        }
    }

    private void stylePlatformChip(Button chip, boolean on) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        if (on) { bg.setColor(0xFF7C3AED); chip.setTextColor(Color.WHITE); }
        else { bg.setColor(CARD_ALT); bg.setStroke(dp(1), CARD_STROKE); chip.setTextColor(LIGHT_TEXT); }
        chip.setBackground(bg);
        chip.setPadding(dp(6), dp(8), dp(6), dp(8));
    }
    private JSONArray selectedPlatforms(boolean[] selected) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < PLATFORMS.length; i++) if (selected[i]) arr.put(PLATFORMS[i]);
        return arr;
    }

    private String postSummaryText(JSONObject post) {
        StringBuilder sb = new StringBuilder();
        sb.append(postPlatformsText(post));
        if (!post.optString("media_name").isEmpty()) {
            sb.append("\n").append("video".equals(post.optString("media_type"))
                    ? "🎬 " : "🖼️ ").append(post.optString("media_name"));
            JSONArray plats = post.optJSONArray("platforms");
            boolean fb = false;
            if (plats != null) for (int i = 0; i < plats.length(); i++) {
                if ("Facebook".equals(plats.optString(i))) fb = true;
            }
            if (fb && "video".equals(post.optString("media_type"))) {
                sb.append(" (Facebook Reels)");
            } else if (fb) {
                sb.append(" (Facebook photo post)");
            }
        }
        if (!post.optString("title").isEmpty()) {
            sb.append("\nTitle: ").append(post.optString("title"));
        }
        if (!post.optString("caption").isEmpty()) {
            sb.append("\n\n").append(post.optString("caption"));
        }
        if (!post.optString("description").isEmpty()) {
            sb.append("\n\nDescription: ").append(post.optString("description"));
        }
        return sb.toString();
    }

    // v3.7: animated publishing progress, short text, small Cancel only.
    private static class PublishProgress {
        AlertDialog dialog;
        TextView label;
        ProgressBar bar;
        int shown = 0;
    }

    private PublishProgress showPublishProgress(final PublishEngine engine,
                                                final Thread[] worker) {
        final PublishProgress pp = new PublishProgress();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(10));
        pp.label = text("Publishing… 0%", 15, LIGHT_TEXT, true);
        box.addView(pp.label);
        pp.bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pp.bar.setMax(100);
        pp.bar.setProgress(0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        blp.setMargins(0, dp(12), 0, dp(6));
        pp.bar.setLayoutParams(blp);
        box.addView(pp.bar);
        Button cancel = new Button(this);
        cancel.setText(ui("Cancel"));
        cancel.setTextSize(13);
        cancel.setAllCaps(false);
        cancel.setMinHeight(0);
        cancel.setMinimumHeight(0);
        cancel.setMinWidth(0);
        cancel.setMinimumWidth(0);
        cancel.setPadding(dp(14), dp(5), dp(14), dp(5));
        cancel.setTextColor(0xFFFCA5A5);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(CARD_ALT);
        cbg.setCornerRadius(dp(16));
        cbg.setStroke(dp(1), CARD_STROKE);
        cancel.setBackground(cbg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.END;
        cancel.setLayoutParams(clp);
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                engine.cancel();
                if (worker[0] != null) worker[0].interrupt();
                if (pp.dialog != null) pp.dialog.dismiss();
            }
        });
        box.addView(cancel);
        pp.dialog = new AlertDialog.Builder(this).setView(box).create();
        pp.dialog.setCancelable(false);
        pp.dialog.setCanceledOnTouchOutside(false);
        engine.setProgressListener(new PublishEngine.ProgressListener() {
            public void onProgress(final int percent) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        int target = Math.max(pp.shown, percent);
                        pp.shown = target;
                        pp.label.setText(ui("Publishing… " + target + "%"));
                        if (Build.VERSION.SDK_INT >= 24) pp.bar.setProgress(target, true);
                        else pp.bar.setProgress(target);
                    }
                });
            }
        });
        pp.dialog.show();
        return pp;
    }

    private void dismissProgress(final PublishProgress pp) {
        runOnUiThread(new Runnable() {
            public void run() {
                if (pp != null && pp.dialog != null && pp.dialog.isShowing()) {
                    pp.dialog.dismiss();
                }
            }
        });
    }

    private void confirmPublish(final JSONObject post, final TextView status) {
        new AlertDialog.Builder(this)
                .setTitle("Publish করবে?")
                .setMessage(postSummaryText(post))
                .setPositiveButton("✅ Publish", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        publishComposerPost(post, status, false);
                    }
                })
                .setNegativeButton("বাতিল", null)
                .show();
    }

    /** Real publish through MCP. captionOnly strips media (user-approved fallback). */
    private void publishComposerPost(final JSONObject post, final TextView status,
                                     final boolean captionOnly) {
        if (!mcpConnected()) {
            status.setText(ui("MCP Connect নেই — Profile → Settings থেকে Connect করুন, "
                    + "অথবা Schedule করে রাখুন"));
            return;
        }
        status.setText(ui("Publishing… 0%"));
        final PublishEngine engine = new PublishEngine(MainActivity.this);
        final Thread[] worker = new Thread[1];
        final PublishProgress pp = showPublishProgress(engine, worker);
        worker[0] = new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject toSend = new JSONObject(post.toString());
                    if (captionOnly) {
                        toSend.put("media_uri", ""); toSend.put("media_type", "");
                        toSend.put("media_name", ""); toSend.put("media_size", 0);
                    }
                    final String summary = engine.publish(toSend, false);
                    dismissProgress(pp);
                    post.put("status", "published");
                    post.put("publish_result", summary);
                    post.remove("publish_error");
                    upsertLocalPost(post);
                    PublishEngine.cancelAlarm(MainActivity.this, post.optLong("id"));
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(MainActivity.this,ui( "✅ Publish হয়েছে"),
                                    Toast.LENGTH_LONG).show();
                            showCalendar();
                        }
                    });
                } catch (final PublishEngine.CancelledException e) {
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() { status.setText(ui("Cancel হয়েছে")); }
                    });
                } catch (final PublishEngine.MediaUnsupportedException e) {
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            status.setText(ui("❌ " + e.getMessage()));
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Media পাঠানো যাচ্ছে না")
                                    .setMessage(e.getMessage()
                                            + "\n\nCaption-only publish করবে? "
                                            + "Photo/video যাবে না।")
                                    .setPositiveButton("Caption-only Publish",
                                            new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int w) {
                                            publishComposerPost(post, status, true);
                                        }
                                    })
                                    .setNegativeButton("বাতিল", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            status.setText(ui(engine.isCancelled()
                                    ? "Cancel হয়েছে"
                                    : "❌ Publish হয়নি: " + e.getMessage()));
                        }
                    });
                }
            }
        });
        worker[0].start();
    }

    /**
     * Schedule: MCP schedule tool if the server has one, otherwise a local
     * AlarmManager alarm that publishes via MCP at the chosen time.
     */
    private void scheduleComposerPost(final JSONObject post, final TextView status) {
        upsertLocalPost(post);
        requestNotificationPermission();
        if (!mcpConnected()) {
            PublishEngine.scheduleAlarm(this, post);
            Toast.makeText(this,ui( "🗓 Schedule হয়েছে (ফোন থেকে publish হবে — "
                    + "MCP Connect থাকতে হবে)"), Toast.LENGTH_LONG).show();
            showCalendar();
            return;
        }
        status.setText(ui("Publishing… 0%"));
        final PublishEngine engine = new PublishEngine(MainActivity.this);
        final Thread[] worker = new Thread[1];
        final PublishProgress pp = showPublishProgress(engine, worker);
        worker[0] = new Thread(new Runnable() {
            public void run() {
                try {
                    final String summary = engine.publish(post, true);
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (summary != null) {
                                try {
                                    post.put("server_scheduled", true);
                                    post.put("publish_result", summary);
                                } catch (Exception ignored) {}
                                upsertLocalPost(post);
                                PublishEngine.cancelAlarm(MainActivity.this,
                                        post.optLong("id"));
                                Toast.makeText(MainActivity.this,ui(
                                        "🗓 MCP-তে Schedule হয়েছে"),
                                        Toast.LENGTH_LONG).show();
                            } else {
                                PublishEngine.scheduleAlarm(MainActivity.this, post);
                                Toast.makeText(MainActivity.this,ui(
                                        "🗓 Schedule হয়েছে (সময় হলে ফোন থেকে publish হবে)"),
                                        Toast.LENGTH_LONG).show();
                            }
                            showCalendar();
                        }
                    });
                } catch (final PublishEngine.CancelledException e) {
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() { status.setText(ui("Cancel হয়েছে")); }
                    });
                } catch (final PublishEngine.MediaUnsupportedException e) {
                    dismissProgress(pp);
                    runOnUiThread(new Runnable() {
                        public void run() {
                            status.setText(ui("❌ " + e.getMessage()));
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Media পাঠানো যাচ্ছে না")
                                    .setMessage(e.getMessage()
                                            + "\n\nকী করবে?")
                                    .setPositiveButton("Caption-only Schedule",
                                            new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int w) {
                                            try {
                                                post.put("media_uri", "");
                                                post.put("media_type", "");
                                                post.put("media_name", "");
                                                post.put("media_size", 0);
                                            } catch (Exception ignored) {}
                                            composerMediaUri = ""; composerMediaType = "";
                                            composerMediaName = ""; composerMediaSize = 0;
                                            scheduleComposerPost(post, status);
                                        }
                                    })
                                    .setNeutralButton("ফোনে Schedule রাখুন",
                                            new DialogInterface.OnClickListener() {
                                        public void onClick(DialogInterface d, int w) {
                                            PublishEngine.scheduleAlarm(
                                                    MainActivity.this, post);
                                            Toast.makeText(MainActivity.this,ui(
                                                    "🗓 Schedule রাখা হয়েছে — সময় হলে "
                                                    + "আবার চেষ্টা হবে"),
                                                    Toast.LENGTH_LONG).show();
                                            showCalendar();
                                        }
                                    })
                                    .setNegativeButton("বাতিল", null)
                                    .show();
                        }
                    });
                } catch (final Exception e) {
                    dismissProgress(pp);
                    if (engine.isCancelled()) {
                        runOnUiThread(new Runnable() {
                            public void run() { status.setText(ui("Cancel হয়েছে")); }
                        });
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        public void run() {
                            // Server schedule failed: keep local alarm as backup.
                            PublishEngine.scheduleAlarm(MainActivity.this, post);
                            status.setText(ui("MCP schedule হয়নি (" + e.getMessage()
                                    + ") — ফোনে Schedule রাখা হয়েছে"));
                            Toast.makeText(MainActivity.this,ui(
                                    "🗓 Schedule রাখা হয়েছে (ফোন থেকে)"),
                                    Toast.LENGTH_LONG).show();
                            showCalendar();
                        }
                    });
                }
            }
        });
        worker[0].start();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIF);
        }
    }

    // ----- Inbox -----
    private JSONArray loadInboxCache() {
        try {
            String j = prefs.getString("inbox_cache_json", "");
            if (j != null && !j.isEmpty()) return new JSONArray(j);
        } catch (Exception ignored) {}
        return new JSONArray();
    }
    private void collectInbox(Object node, JSONArray out) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectInbox(a.opt(i), out);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String text = firstNonEmpty(o, "message", "comment", "text", "body", "content");
        String author = firstNonEmpty(o, "author", "from", "name", "username", "sender", "commenter");
        if (!text.isEmpty() && text.length() > 1 && out.length() < 50) {
            boolean dup = false;
            for (int i = 0; i < out.length(); i++) {
                JSONObject x = out.optJSONObject(i);
                if (x != null && text.equals(x.optString("text"))) { dup = true; break; }
            }
            if (!dup) {
                try {
                    JSONObject item = new JSONObject();
                    item.put("text", text);
                    item.put("author", author.isEmpty() ? "কেউ একজন" : author);
                    String platform = normalizePlatform(firstNonEmpty(o, "platform", "provider", "channel", "network"));
                    item.put("platform", platform == null ? "" : platform);
                    String kind = firstNonEmpty(o, "type", "kind");
                    item.put("kind", kind.toLowerCase(Locale.US).contains("comment") ? "Comments" : "Messages");
                    out.put(item);
                } catch (Exception ignored) {}
            }
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            Object child = o.opt(keys.next());
            if (child instanceof JSONObject || child instanceof JSONArray) collectInbox(child, out);
        }
    }
    private void showInbox() {
        currentScreen = "inbox";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("Inbox", 26, LIGHT_TEXT, true));
        root.addView(text("সব platform-এর comment ও message এক জায়গায়", 14, 0xE6EDE9FF, false));

        LinearLayout chips = new LinearLayout(this); chips.setOrientation(LinearLayout.HORIZONTAL);
        final String[] filters = {"All", "Comments", "Messages"};
        for (final String f : filters) {
            Button chip = new Button(this);
            chip.setText(ui(f)); chip.setTextSize(13); chip.setAllCaps(false);
            chip.setMinHeight(0); chip.setMinimumHeight(0);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(12), dp(3), dp(6));
            chip.setLayoutParams(lp);
            stylePlatformChip(chip, f.equals(inboxFilter));
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { inboxFilter = f; showInbox(); }
            });
            chips.addView(chip);
        }
        root.addView(chips);

        final TextView status = text("", 13, 0xE6EDE9FF, true);
        Button refresh = primaryButton("🔄  Refresh");
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshInbox(status); }
        });
        root.addView(refresh);
        root.addView(status);

        JSONArray items = loadInboxCache();
        int shown = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            if (!"All".equals(inboxFilter) && !inboxFilter.equals(item.optString("kind"))) continue;
            root.addView(inboxCard(item)); shown++;
        }
        if (shown == 0) {
            LinearLayout empty = card();
            empty.addView(text(mcpConnected()
                    ? "এখনো কিছু আসেনি। Refresh চাপ দিন।"
                    : "আগে MCP Connect করুন (Profile → Settings), তারপর Refresh।",
                    14, 0xFFB8B2D9, false));
            root.addView(empty);
        }
        setTabContent(scroll, "inbox");
    }
    private View inboxCard(final JSONObject item) {
        LinearLayout c = card();
        String meta = item.optString("author");
        if (!item.optString("platform").isEmpty()) meta += "  ·  " + item.optString("platform");
        c.addView(text(meta, 14, LIGHT_TEXT, true));
        c.addView(text(item.optString("text"), 15, 0xFFD8D2F5, false));
        final TextView reply = text("", 14, 0xFFC4B5FD, false);
        reply.setPadding(0, dp(8), 0, 0);
        reply.setVisibility(View.GONE);
        final TextView status = text("", 12, 0xFFB8B2D9, false);
        Button ai = compactButton(lightButton("✨ AI Reply", LIGHT_TEXT));
        ai.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                askGemini("এই message/comment-এর ভদ্র, ছোট reply লেখো (একই ভাষায়): \""
                                + item.optString("text") + "\"",
                        status, new AiCallback() {
                    public void done(String text) {
                        reply.setText(ui("💬 " + text));
                        reply.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
        c.addView(ai);
        c.addView(status);
        c.addView(reply);
        return c;
    }
    private void refreshInbox(final TextView status) {
        if (!mcpConnected()) { status.setText(ui("আগে MCP Connect করুন (Profile → Settings)")); return; }
        status.setText(ui("আনা হচ্ছে…"));
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (mcpToolsCache == null || mcpToolsCache.length() == 0) refreshMcpData();
                    String tool = findMcpTool(
                            new String[]{"inbox", "comment", "message", "mention", "notification"},
                            new String[]{"reply", "send", "delete", "hide", "publish"}, false);
                    if (tool == null) throw new Exception("no tool");
                    JSONObject result = callMcpToolSmart(tool, null);
                    JSONArray out = new JSONArray();
                    collectInbox(extractPayload(result), out);
                    prefs.edit().putString("inbox_cache_json", out.toString()).apply();
                    runOnUiThread(new Runnable() {
                        public void run() {
                            Toast.makeText(MainActivity.this,ui(
                                    out.length() == 0 ? "নতুন কিছু নেই" : "✅ Inbox আপডেট হয়েছে"),
                                    Toast.LENGTH_SHORT).show();
                            if ("inbox".equals(currentScreen)) showInbox();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() { status.setText(ui("❌ আনা যায়নি — MCP channel connect আছে কিনা দেখুন")); }
                    });
                }
            }
        }).start();
    }

    // ----- Analytics -----
    private class ChartView extends View {
        private final List<Double> values = new ArrayList<Double>();
        ChartView(JSONArray snaps, String field) {
            super(MainActivity.this);
            for (int i = 0; i < snaps.length(); i++) {
                JSONObject o = snaps.optJSONObject(i);
                if (o != null && o.optLong(field, -1) >= 0) values.add((double) o.optLong(field));
            }
            setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));
        }
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            float w = getWidth(), h = getHeight(), pad = dp(14);
            paint.setColor(0xFF3D3473); paint.setStrokeWidth(dp(1));
            for (int i = 0; i <= 3; i++) {
                float y = pad + (h - 2 * pad) * i / 3f;
                canvas.drawLine(pad, y, w - pad, y, paint);
            }
            if (values.size() < 2) return;
            double min = values.get(0), max = values.get(0);
            for (double v : values) { min = Math.min(min, v); max = Math.max(max, v); }
            if (max == min) max = min + 1;
            android.graphics.Path path = new android.graphics.Path();
            for (int i = 0; i < values.size(); i++) {
                float x = pad + (w - 2 * pad) * i / (values.size() - 1);
                float y = (float) (h - pad - (h - 2 * pad) * (values.get(i) - min) / (max - min));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFFA78BFA); paint.setStrokeWidth(dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < values.size(); i++) {
                float x = pad + (w - 2 * pad) * i / (values.size() - 1);
                float y = (float) (h - pad - (h - 2 * pad) * (values.get(i) - min) / (max - min));
                canvas.drawCircle(x, y, dp(4), paint);
            }
        }
    }
    private class HeatmapView extends View {
        HeatmapView() {
            super(MainActivity.this);
            setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(80)));
        }
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int[] hours = new int[24]; int max = 0;
            JSONArray posts = loadLocalPosts();
            for (int i = 0; i < posts.length(); i++) {
                JSONObject o = posts.optJSONObject(i);
                if (o == null) continue;
                Calendar c = Calendar.getInstance(); c.setTimeInMillis(o.optLong("time"));
                int hr = c.get(Calendar.HOUR_OF_DAY);
                hours[hr]++; if (hours[hr] > max) max = hours[hr];
            }
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            float cellW = (getWidth() - dp(8)) / 12f, cellH = dp(34);
            for (int row = 0; row < 2; row++) {
                for (int col = 0; col < 12; col++) {
                    int hr = row * 12 + col;
                    float x = dp(4) + col * cellW, y = dp(6) + row * (cellH + dp(8));
                    if (max == 0) paint.setColor(0xFF2E2766);
                    else {
                        int alpha = 40 + (int) (215f * hours[hr] / max);
                        paint.setColor(Color.argb(alpha, 124, 58, 237));
                    }
                    canvas.drawRoundRect(new RectF(x, y, x + cellW - dp(4), y + cellH),
                            dp(8), dp(8), paint);
                    paint.setColor(hours[hr] > 0 && max > 0 ? Color.WHITE : 0xFFB8B2D9);
                    paint.setTextSize(dp(10)); paint.setTextAlign(Paint.Align.CENTER);
                    canvas.drawText(String.valueOf(hr), x + (cellW - dp(4)) / 2,
                            y + cellH / 2 + dp(4), paint);
                }
            }
        }
    }
    private void showAnalytics() {
        currentScreen = "analytics";
        stopVoice();
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = rootLayout();
        scroll.addView(root);
        root.addView(text("Analytics", 26, LIGHT_TEXT, true));
        root.addView(text("প্রতিটা channel-এর growth আলাদা করে", 14, 0xE6EDE9FF, false));

        String[] order = {"YouTube", "Facebook", "TikTok", "Instagram", "X", "Telegram", "Messenger"};
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this); chips.setOrientation(LinearLayout.HORIZONTAL);
        for (final String platform : order) {
            Button chip = new Button(this);
            chip.setText(ui(platform)); chip.setTextSize(13); chip.setAllCaps(false);
            chip.setMinHeight(0); chip.setMinimumHeight(0);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), dp(12), dp(3), dp(6));
            chip.setLayoutParams(lp);
            stylePlatformChip(chip, platform.equals(analyticsPlatform));
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { analyticsPlatform = platform; showAnalytics(); }
            });
            chips.addView(chip);
        }
        hs.addView(chips);
        root.addView(hs);

        final TextView status = text("", 13, 0xE6EDE9FF, true);
        Button refresh = primaryButton("🔄  " + analyticsPlatform + " data Refresh");
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshAnalytics(analyticsPlatform, status); }
        });
        root.addView(refresh);
        root.addView(status);

        JSONObject snap = latestSnapshot(analyticsPlatform);
        JSONArray snaps = snapshotsFor(analyticsPlatform);
        if (snap == null) {
            LinearLayout empty = card();
            empty.addView(text(mcpConnected()
                    ? analyticsPlatform + "-এর data এখনো আসেনি। Refresh চাপ দিন।"
                    : "আগে MCP Connect করুন (Profile → Settings), তারপর Refresh।",
                    14, 0xFFB8B2D9, false));
            root.addView(empty);
        } else {
            LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(statCard(fmtNum(snap.optLong("followers", -1)), "Followers"));
            row.addView(statCard(fmtNum(snap.optLong("views", -1)), "Views"));
            row.addView(statCard(fmtNum(snap.optLong("engagement", -1)), "Engagement"));
            root.addView(row);
            if (snaps.length() >= 2) {
                JSONObject first = snaps.optJSONObject(0);
                long diff = snap.optLong("followers", 0) - (first == null ? 0 : first.optLong("followers", 0));
                root.addView(text("Follower growth: " + (diff >= 0 ? "+" : "") + fmtNum(Math.abs(diff))
                        + (diff < 0 ? " (কমেছে)" : ""), 14, LIGHT_TEXT, true));
            }
        }

        LinearLayout chartCard = card();
        chartCard.addView(text("📈 Follower growth — " + analyticsPlatform, 16, LIGHT_TEXT, true));
        if (snaps.length() < 2) {
            chartCard.addView(text("Chart-এর জন্য অন্তত ২ দিনের data লাগবে। প্রতিদিন Refresh করলে growth জমবে।",
                    13, 0xFFB8B2D9, false));
        }
        chartCard.addView(new ChartView(snaps, "followers"));
        root.addView(chartCard);

        if (snap != null && !snap.optString("top").isEmpty()) {
            LinearLayout top = card();
            top.addView(text("🏆 Top post", 16, LIGHT_TEXT, true));
            top.addView(text(snap.optString("top"), 14, 0xFFD8D2F5, false));
            root.addView(top);
        }

        LinearLayout heat = card();
        heat.addView(text("⭐ Best time heatmap", 16, LIGHT_TEXT, true));
        heat.addView(text(bestTimeText(), 13, 0xFFB8B2D9, false));
        heat.addView(new HeatmapView());
        root.addView(heat);
        setTabContent(scroll, "analytics");
    }

    // ----- Profile / Settings extras -----
    private View profileChannelsCard() {
        LinearLayout c = card();
        c.addView(text("Connected channels", 16, LIGHT_TEXT, true));
        boolean any = false;
        for (String platform : PLATFORMS) {
            JSONObject ch = channelForPlatform(platform);
            if (ch == null) continue;
            any = true;
            JSONObject snap = latestSnapshot(platform);
            String line = "✅ " + platform;
            if (!ch.optString("name").isEmpty()) line += " · " + ch.optString("name");
            if (snap != null && snap.optLong("followers", -1) >= 0)
                line += " · " + fmtNum(snap.optLong("followers")) + " followers";
            TextView t = text(line, 14, 0xFFD8D2F5, false);
            t.setPadding(0, dp(6), 0, 0);
            c.addView(t);
        }
        if (!any) c.addView(text(mcpConnected()
                ? "Channel list এখনো আসেনি — Settings-এ MCP Connect করুন।"
                : "○ Disconnect হয়েছে — Settings থেকে MCP Connect করুন।",
                14, 0xFFB8B2D9, false));
        return c;
    }
    private View menuRow(String label, final Runnable action) {
        TextView t = text(label + "   ›", 16, LIGHT_TEXT, false);
        t.setPadding(dp(4), dp(14), dp(4), dp(14));
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        return t;
    }
    private View profileMenuCard() {
        LinearLayout c = card();
        c.addView(menuRow(tr("🔄  Check for Update","🔄  Check for Update"), new Runnable() { public void run() { showSettings(); } }));
        c.addView(menuRow("⚙️  Settings", new Runnable() { public void run() { showSettings(); } }));
        c.addView(menuRow("🕘  History", new Runnable() { public void run() { historyReturn = "profile"; showHistory(); } }));
        c.addView(menuRow("✏️  Drafts", new Runnable() { public void run() { showDrafts(); } }));
        c.addView(menuRow("🗓  Calendar", new Runnable() { public void run() { showCalendar(); } }));
        c.addView(menuRow("🌐  ভাষা: " + ("en".equals(prefs.getString("app_language", "en")) ? "English" : "বাংলা"),
                new Runnable() { public void run() { chooseLanguage(); } }));
        c.addView(menuRow("❓  Help", new Runnable() { public void run() { showHelp(); } }));
        return c;
    }
    private void chooseLanguage() {
        new AlertDialog.Builder(this)
                .setTitle("ভাষা / Language")
                .setItems(new CharSequence[]{"বাংলা", "English"}, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        prefs.edit().putString("app_language", which == 1 ? "en" : "bn").apply();
                        Toast.makeText(MainActivity.this,ui( which==1?"✅ Language: English":"✅ ভাষা: বাংলা"), Toast.LENGTH_SHORT).show();
                        showProfile();
                    }
                }).show();
    }
    private void showHelp() {
        new AlertDialog.Builder(this)
                .setTitle("Help")
                .setMessage("১. AI ready আছে, কোনো API key লাগবে না।\n"
                        + "২. MCP Connect করে channel যোগ করুন।\n"
                        + "৩. Home থেকে platform chat, Calendar থেকে post schedule, "
                        + "Inbox-এ comment/message, Analytics-এ growth দেখুন।")
                .setPositiveButton("ঠিক আছে", null)
                .show();
    }
    private View settingsProfileCard() {
        LinearLayout c = compactCard();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(avatarView(64));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setPadding(dp(12), 0, 0, 0);
        mid.addView(text(appDisplayName(), 17, LIGHT_TEXT, true));
        mid.addView(text(mcpConnected() ? "✅ Connect হয়েছে" : "○ Disconnect হয়েছে",
                13, 0xFFB8B2D9, false));
        row.addView(mid);
        c.addView(row);
        c.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showProfile(); }
        });
        return c;
    }
    private View notificationsCard() {
        LinearLayout c = compactCard();
        c.addView(notifSwitch("Post publish হলে জানাবে", "notif_posts", true));
        c.addView(notifSwitch("নতুন comment/message এলে জানাবে", "notif_comments", true));
        c.addView(notifSwitch("সাপ্তাহিক analytics summary", "notif_analytics", false));
        return c;
    }
    private Switch notifSwitch(String label, final String key, boolean def) {
        Switch sw = new Switch(this);
        sw.setText(ui(label));
        sw.setChecked(prefs.getBoolean(key, def));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                prefs.edit().putBoolean(key, checked).apply();
            }
        });
        return styleSwitch(sw);
    }
    private View appearanceCard() {
        LinearLayout c = compactCard();
        c.addView(compactLabel("Theme"));
        final Spinner theme = styleSpinner(new Spinner(this),
                new String[]{"Purple (default)", "System"});
        theme.setSelection("system".equals(prefs.getString("app_theme", "purple")) ? 1 : 0);
        theme.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                prefs.edit().putString("app_theme", pos == 1 ? "system" : "purple").apply();
            }
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        c.addView(theme);
        c.addView(compactLabel("ভাষা / Language"));
        final Spinner lang = styleSpinner(new Spinner(this), new String[]{"বাংলা", "English"});
        lang.setSelection("en".equals(prefs.getString("app_language", "en")) ? 1 : 0);
        lang.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                String old=prefs.getString("app_language","en");
                String nw=pos == 1 ? "en" : "bn";
                prefs.edit().putString("app_language", nw).apply();
                if(!nw.equals(old)) showSettings();
            }
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        c.addView(lang);
        return c;
    }
    private View privacyCard() {
        LinearLayout c = compactCard();
        c.addView(text("AI server দিয়ে চলে, কোনো API key লাগে না — key app/server-এর ভেতরেই আছে। Draft, inbox cache আর analytics history-ও ফোনেই save হয়।",
                13, 0xFFD8D2F5, false));
        Button clear = compactButton(lightButton("Local data মুছে ফেলো", 0xFFFCA5A5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(10), 0, 0);
        clear.setLayoutParams(lp);
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Local data মুছবে?")
                        .setMessage("Draft, scheduled post, inbox cache আর analytics history মুছে যাবে।")
                        .setPositiveButton("মুছে ফেলো", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                prefs.edit().remove("local_posts_json")
                                        .remove("inbox_cache_json")
                                        .remove("analytics_snapshots_json").apply();
                                Toast.makeText(MainActivity.this,ui( "✅ মুছে গেছে"), Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("বাতিল", null)
                        .show();
            }
        });
        c.addView(clear);
        Button debugBtn = compactButton(lightButton("Upload debug log", 0xFFD8D2F5));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(8), 0, 0);
        debugBtn.setLayoutParams(dlp);
        debugBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showUploadDebugLog(); }
        });
        c.addView(debugBtn);
        return c;
    }

    private void showUploadDebugLog() {
        final String log = DebugLog.read(this);
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(log.isEmpty() ? "এখনো কোনো upload log নেই।" : log);
        tv.setTextSize(11);
        tv.setTextColor(0xFF1E1B4B);
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("Upload debug log")
                .setView(sv)
                .setPositiveButton("Copy", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager)
                                getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(
                                ClipData.newPlainText("upload-debug", log));
                        Toast.makeText(MainActivity.this,ui( "✅ Copy হয়েছে"),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("Clear", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        DebugLog.clear(MainActivity.this);
                        Toast.makeText(MainActivity.this,ui( "✅ Clear হয়েছে"),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("বন্ধ", null)
                .show();
    }

    // ---------- Chat ----------
    private void showChat(String platform) {
        currentScreen = "chat";
        stopVoice();
        bubbleRefs.clear();
        currentPlatform = platform;
        ensureConversation(platform);
        pendingImage = null;
        pendingJsonMode = false;
        LinearLayout root = rootLayout();
        root.setPadding(dp(14), dp(18), dp(14), dp(12));

        lastAnsweredModel = prefs.getString("last_working_model", "");
        headerModelId = "";
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable headerBg = new GradientDrawable();
        headerBg.setColor(0x66262052);
        headerBg.setCornerRadius(dp(20));
        headerBg.setStroke(dp(1), 0x805B4CAD);
        header.setBackground(headerBg);
        header.setPadding(dp(8), dp(8), dp(12), dp(10));
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.setMargins(0, 0, 0, dp(4));
        header.setLayoutParams(headerLp);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        Button histBtn = new Button(this);
        histBtn.setText(ui("☰")); histBtn.setTextSize(20); histBtn.setTextColor(Color.WHITE);
        histBtn.setBackgroundColor(Color.TRANSPARENT); histBtn.setPadding(dp(6),0,dp(6),0);
        histBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ showChatDrawer(); }});
        topRow.addView(histBtn);
        TextView title = text(platform == null ? "💬 Chat" : platform + " Chat",
                22, LIGHT_TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(title);
        Button newBtn = new Button(this);
        newBtn.setText(ui("✎")); newBtn.setTextSize(18); newBtn.setTextColor(Color.WHITE);
        newBtn.setBackgroundColor(Color.TRANSPARENT); newBtn.setPadding(dp(6),0,dp(6),0);
        newBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ newChat(); }});
        topRow.addView(newBtn);
        Button browserBtn = new Button(this);
        browserBtn.setText(ui("🌐"));
        browserBtn.setTextSize(16);
        browserBtn.setBackgroundColor(Color.TRANSPARENT);
        browserBtn.setPadding(dp(6), 0, dp(6), 0);
        browserBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { browser().showPanel(); }
        });
        topRow.addView(browserBtn);
        TextView callBtn = text("\u260E", 17, Color.WHITE, true);
        if (platform != null) callBtn.setVisibility(View.GONE); // call only in Chat
        callBtn.setGravity(Gravity.CENTER);
        GradientDrawable callBg = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR, new int[]{0xFF7C3AED,0xFF0EA5A4});
        callBg.setShape(GradientDrawable.OVAL);
        callBtn.setBackground(callBg);
        callBtn.setElevation(dp(3));
        LinearLayout.LayoutParams callLp = new LinearLayout.LayoutParams(dp(38),dp(38));
        callLp.setMargins(dp(4),0,dp(4),0);
        callBtn.setLayoutParams(callLp);
        callBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ showLiveCall(); }});
        topRow.addView(callBtn);
        if (mcpConnected()) {
            TextView mcpPill = text("● MCP", 13, 0xFF4ADE80, true);
            GradientDrawable mcpBg = new GradientDrawable();
            mcpBg.setColor(CARD_ALT); mcpBg.setStroke(dp(1), CARD_STROKE);
            mcpBg.setCornerRadius(dp(20));
            mcpPill.setBackground(mcpBg);
            mcpPill.setPadding(dp(12), dp(5), dp(12), dp(5));
            topRow.addView(mcpPill);
        }
        header.addView(topRow);

        LinearLayout modelRow = new LinearLayout(this);
        modelRow.setOrientation(LinearLayout.HORIZONTAL);
        modelRow.setGravity(Gravity.CENTER_VERTICAL);
        modelRow.setPadding(dp(10), dp(6), 0, 0);
        statusDot = text("●", 12, 0xFF4ADE80, true);
        statusDot.setPadding(0, 0, dp(7), 0);
        modelRow.addView(statusDot);
        modelPill = text("", 14, LIGHT_TEXT, true);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(CARD_ALT);
        pillBg.setCornerRadius(dp(20));
        pillBg.setStroke(dp(1), 0xFF5B4CAD);
        modelPill.setBackground(pillBg);
        modelPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        modelPill.setSingleLine(true);
        modelRow.addView(modelPill);
        headerStatus = text("", 13, 0xE6EDE9FF, false);
        headerStatus.setSingleLine(true);
        headerStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headerStatus.setPadding(dp(10), 0, 0, 0);
        headerStatus.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        modelRow.addView(headerStatus);
        header.addView(modelRow);
        root.addView(header);
        refreshModelPill();
        if (platform == null) {
            // v4.3: small banner only inside Chat (never on entry/home).
            try { root.addView(AdManager.get(this).createChatBanner()); }
            catch (Exception ignored) { }
        }

        // Quick chips
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String[] chipLabels = platform == null
                ? new String[]{"যেকোনো chat", "সবখানে post করুন", "🌐 Website খুলুন", "Weekly report"}
                : "Messenger".equals(platform)
                ? new String[]{"Message দেখাও", "Message-এর reply দিন", "Unread message"}
                : new String[]{"Post করুন", "Analytics দেখাও", "Comment reply", "Profile বদলাও"};
        for (final String label : chipLabels) {
            Button chip = new Button(this);
            chip.setText(ui(label));
            chip.setTextSize(13);
            chip.setAllCaps(false);
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setColor(0x66262052); chipBg.setStroke(dp(1), 0x805B4CAD);
            chipBg.setCornerRadius(dp(18));
            chip.setBackground(chipBg);
            chip.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(dp(3), dp(8), dp(3), dp(8));
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onChip(label); }
            });
            chips.addView(chip);
        }
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(this);
        chipScroll.addView(chips);
        chipScrollView = chipScroll;
        // Quick chips only on the very first visit; after the first message
        // they hide permanently so the chat stays clean.
        if (!prefs.getBoolean("chips_done", false)) root.addView(chipScroll);

        chatScroll = new ScrollView(this);
        chatScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(dp(4), dp(8), dp(4), dp(8));
        chatScroll.addView(chatList);
        root.addView(chatScroll);

        attachLabel = text("", 14, 0xFFFDE68A, false);
        root.addView(attachLabel);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);

        Button attach = roundButton("＋");
        attach.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickChatFile(); }
        });
        inputRow.addView(attach);

        chatInput = new EditText(this);
        chatInput.setHint(tr("লিখুন বা voice দিন…","Type or use voice…"));
        chatInput.setTextSize(17);
        chatInput.setTextColor(LIGHT_TEXT);
        chatInput.setHintTextColor(HINT_TEXT);
        chatInput.setHighlightColor(0xFF5B21B6);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(CARD_ALT);
        inputBg.setCornerRadius(dp(24));
        inputBg.setStroke(dp(1), 0xFF5B4CAD);
        chatInput.setBackground(inputBg);
        chatInput.setPadding(dp(16), dp(12), dp(16), dp(12));
        chatInput.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inputRow.addView(chatInput);

        micButton = roundButton("🎤");
        micButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (voiceListening) stopVoice();
                else startVoice();
            }
        });
        inputRow.addView(micButton);

        Button send = roundButton("➤");
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String msg = chatInput.getText().toString().trim();
                if (msg.isEmpty() && pendingImage == null && pendingFileText == null) return;
                chatInput.setText("");
                clearVoiceDraft();
                sendMessage(msg);
            }
        });
        inputRow.addView(send);
        root.addView(inputRow);

        setContentView(root);
        renderHistory();
        if (chatList.getChildCount() == 0) {
            addBubble("আসসালামু আলাইকুম! আমি আপনার AI agent। "
                    + (platform == null
                        ? "যেকোনো chat, সব প্ল্যাটফর্ম manage, বা browser-এ website — কী করতে চাও বলুন।"
                        : platform + " নিয়ে কী করতে চাও বলুন।")
                    + "\n\n💡 যেকোনো message-এ long-press করলে কপি / এডিট / ডিলিট পাবে। 🎤 একবার চাপ দিলে voice চলতেই থাকবে, আবার চাপ দিলে বন্ধ।"
                    + (mcpConnected()
                        ? "\n\n🔌 MCP connected — আসল post/manage এখান থেকেই হবে।"
                        : "\n\n⚠️ MCP connect করা নেই — আসল post করতে Settings থেকে "
                          + "MCP connect করুন (Rizamo free)।"),
                    false);
        }
    }

    // ---------- Header model pill / live status (v1.4) ----------
    private String modelPillLabel() {
        String selected = prefs.getString("gemini_model", "auto");
        if (selected == null || selected.trim().isEmpty()) selected = "auto";
        if ("auto".equals(selected)) {
            String current = !headerModelId.isEmpty() ? headerModelId : lastAnsweredModel;
            return current == null || current.isEmpty()
                    ? "⚡ Auto"
                    : "⚡ Auto · " + GeminiClient.displayName(current);
        }
        return "✦ " + GeminiClient.displayName(selected);
    }

    private void refreshModelPill() {
        if (modelPill != null) modelPill.setText(ui(modelPillLabel()));
    }

    /** Live header status; busy=true pulses the dot. Chat bubbles stay clean. */
    private void setHeaderStatus(String msg, boolean busy) {
        if (headerStatus != null) headerStatus.setText(ui(msg == null ? "" : msg));
        if (statusDot == null) return;
        statusDot.setTextColor(busy ? 0xFFFBBF24 : 0xFF4ADE80);
        if (statusPulse != null) { statusPulse.cancel(); statusPulse = null; }
        statusDot.setAlpha(1f);
        if (busy) {
            statusPulse = ObjectAnimator.ofFloat(statusDot, "alpha", 1f, 0.25f);
            statusPulse.setDuration(500);
            statusPulse.setRepeatMode(ValueAnimator.REVERSE);
            statusPulse.setRepeatCount(ValueAnimator.INFINITE);
            statusPulse.start();
        }
    }

    private Button roundButton(String label) {
        Button b = new Button(this);
        b.setText(ui(label));
        b.setTextSize(18);
        b.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF7C3AED);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(42), dp(42));
        lp.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void onChip(String label) {
        if (label.contains("JSON")) {
            pendingJsonMode = true;
            chatInput.setText("আমার সব প্ল্যাটফর্মের জন্য এই সপ্তাহের action plan JSON আকারে দিন");
            return;
        }
        String prompt;
        if (label.contains("যেকোনো")) prompt = "";
        else if (label.contains("Website")) prompt = "Browser-এ এই website খুলুন: ";
        else if (label.contains("সবখানে")) prompt = "একটা post সব প্ল্যাটফর্মে দিতে চাই, text টা হলো: ";
        else if (label.contains("Weekly")) prompt = "সব প্ল্যাটফর্মের weekly report দিন";
        else if (label.contains("Best time")) prompt = "কোন প্ল্যাটফর্মে কখন post করলে best হবে?";
        else if (label.contains("Post")) prompt = "একটা post করতে চাই, text টা হলো: ";
        else if (label.contains("Analytics")) prompt = "আমার analytics/insights দেখাও";
        else if (label.contains("Comment")) prompt = "সর্বশেষ comment-এর reply দিতে চাই: ";
        else prompt = "আমার profile বদলাতে চাই: ";
        chatInput.setText(prompt);
        chatInput.setSelection(prompt.length());
    }


    // ---------- Chat history (v4.0, ChatGPT/Gemini style) ----------
    private String platformKey(String platform){ return platform==null?"__ALL__":platform; }
    private void loadConversations(){
        conversations = new JSONArray();
        try{
            String raw = prefs.getString("conversations_v4","");
            if(raw!=null && !raw.isEmpty()) conversations = new JSONArray(raw);
        }catch(Exception ignored){ conversations = new JSONArray(); }
        for(int i=0;i<conversations.length();i++){
            JSONObject c=conversations.optJSONObject(i);
            if(c==null) continue;
            JSONArray turns=c.optJSONArray("turns");
            histories.put(c.optString("id"), turns==null?new JSONArray():turns);
        }
    }
    private void saveConversations(){
        if(conversations==null) return;
        try{
            for(int i=0;i<conversations.length();i++){
                JSONObject c=conversations.optJSONObject(i);
                if(c==null) continue;
                JSONArray h=histories.get(c.optString("id"));
                if(h!=null) c.put("turns", h);
            }
            // prune empty old conversations (keep current)
            JSONArray keep=new JSONArray();
            for(int i=0;i<conversations.length();i++){
                JSONObject c=conversations.optJSONObject(i);
                JSONArray t=c==null?null:c.optJSONArray("turns");
                if(c!=null && (c.optString("id").equals(currentConvId)
                        || (t!=null && t.length()>0))) keep.put(c);
            }
            conversations=keep;
            prefs.edit().putString("conversations_v4", conversations.toString()).apply();
        }catch(Exception ignored){}
    }
    private JSONObject convById(String id){
        for(int i=0;i<conversations.length();i++){
            JSONObject c=conversations.optJSONObject(i);
            if(c!=null && id.equals(c.optString("id"))) return c;
        }
        return null;
    }
    private JSONObject createConversation(String platform){
        JSONObject c=new JSONObject();
        String id="c"+System.currentTimeMillis()+"_"+(int)(Math.random()*100000);
        try{
            c.put("id",id); c.put("platform",platformKey(platform));
            c.put("title","নতুন chat"); c.put("updated",System.currentTimeMillis());
            c.put("turns",new JSONArray());
        }catch(Exception ignored){}
        conversations.put(c);
        histories.put(id,new JSONArray());
        return c;
    }
    private void ensureConversation(String platform){
        if(conversations==null) loadConversations();
        String key=platformKey(platform);
        // reopen most recent conversation for this platform/Chat
        JSONObject best=null;
        for(int i=0;i<conversations.length();i++){
            JSONObject c=conversations.optJSONObject(i);
            if(c!=null && key.equals(c.optString("platform"))){
                if(best==null || c.optLong("updated")>best.optLong("updated")) best=c;
            }
        }
        if(best==null) best=createConversation(platform);
        currentConvId=best.optString("id");
        if(!histories.containsKey(currentConvId)){
            JSONArray t=best.optJSONArray("turns");
            histories.put(currentConvId, t==null?new JSONArray():t);
        }
    }
    private void touchConversation(String firstMsg){
        JSONObject c=convById(currentConvId);
        if(c!=null){
            try{
                c.put("updated",System.currentTimeMillis());
                if("নতুন chat".equals(c.optString("title")) && firstMsg!=null
                        && !firstMsg.trim().isEmpty()){
                    String t=firstMsg.trim().replaceAll("\\s+"," ");
                    if(t.length()>42) t=t.substring(0,42)+"…";
                    c.put("title",t);
                }
            }catch(Exception ignored){}
        }
        saveConversations();
    }
    private void newChat(){
        saveConversations();
        JSONObject c=createConversation(currentPlatform);
        currentConvId=c.optString("id");
        chatGeneration++;
        showChat(currentPlatform);
        // showChat re-ensures latest; force the fresh one
        currentConvId=c.optString("id");
    }
    private void switchConversation(JSONObject c){
        saveConversations();
        String plat=c.optString("platform","__ALL__");
        currentPlatform="__ALL__".equals(plat)?null:plat;
        currentConvId=c.optString("id");
        chatGeneration++;
        hideChatDrawer();
        showChat(currentPlatform);
        currentConvId=c.optString("id");
        // re-render chosen conversation (showChat may have picked latest)
        bubbleRefs.clear();
        if(chatList!=null){ chatList.removeAllViews(); renderHistory(); }
    }
    private void confirmDeleteConversation(final JSONObject c){
        new AlertDialog.Builder(this)
            .setTitle("Chat মুছবে?")
            .setMessage(c.optString("title","নতুন chat"))
            .setPositiveButton("মুছো", new DialogInterface.OnClickListener(){
                public void onClick(DialogInterface d,int w){
                    JSONArray keep=new JSONArray();
                    for(int i=0;i<conversations.length();i++){
                        JSONObject o=conversations.optJSONObject(i);
                        if(o!=null && !o.optString("id").equals(c.optString("id"))) keep.put(o);
                    }
                    conversations=keep;
                    histories.remove(c.optString("id"));
                    if(c.optString("id").equals(currentConvId)){
                        currentConvId="";
                        ensureConversation(currentPlatform);
                    }
                    saveConversations();
                    hideChatDrawer();
                    showChat(currentPlatform);
                }})
            .setNegativeButton("না", null).show();
    }
    private void hideChatDrawer(){
        if(chatDrawer!=null) chatDrawer.setVisibility(View.GONE);
    }
    private void showChatDrawer(){
        saveConversations();
        if(chatDrawer!=null && chatDrawer.getParent()!=null)
            ((ViewGroup)chatDrawer.getParent()).removeView(chatDrawer);
        chatDrawer=new FrameLayout(this);
        chatDrawer.setBackgroundColor(0x99000000);
        chatDrawer.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ hideChatDrawer(); }});
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(BG_DEEP); bg.setCornerRadius(dp(18)); bg.setStroke(dp(1),CARD_STROKE);
        panel.setBackground(bg);
        panel.setPadding(dp(12),dp(12),dp(12),dp(12));
        int sw=getResources().getDisplayMetrics().widthPixels;
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(
            (int)(sw*0.84f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
        panel.setLayoutParams(lp);
        panel.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){}});
        LinearLayout head=new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t=text("Chat history",18,LIGHT_TEXT,true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT,1f));
        head.addView(t);
        Button nb=new Button(this);
        nb.setText(ui("＋ নতুন")); nb.setTextSize(13); nb.setAllCaps(false);
        nb.setTextColor(Color.WHITE);
        GradientDrawable nbg=new GradientDrawable();
        nbg.setColor(0xFF7C3AED); nbg.setCornerRadius(dp(14));
        nb.setBackground(nbg); nb.setPadding(dp(12),dp(6),dp(12),dp(6));
        nb.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ hideChatDrawer(); newChat(); }});
        head.addView(nb);
        panel.addView(head);
        ScrollView sv=new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,0,1f));
        LinearLayout list=new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0,dp(10),0,dp(10));
        // sort by updated desc (simple selection)
        java.util.List<JSONObject> items=new ArrayList<JSONObject>();
        for(int i=0;i<conversations.length();i++){
            JSONObject c=conversations.optJSONObject(i);
            if(c!=null) items.add(c);
        }
        java.util.Collections.sort(items,new java.util.Comparator<JSONObject>(){
            public int compare(JSONObject a,JSONObject b){
                long d=b.optLong("updated")-a.optLong("updated");
                return d>0?1:d<0?-1:0;
            }});
        if(items.isEmpty())
            list.addView(text("এখনো কোনো chat নেই",14,HINT_TEXT,false));
        for(final JSONObject c: items){
            boolean cur=c.optString("id").equals(currentConvId);
            LinearLayout row=new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable rbg=new GradientDrawable();
            rbg.setColor(cur?CARD_COLOR:CARD_ALT);
            rbg.setCornerRadius(dp(14));
            if(cur) rbg.setStroke(dp(1),0xFF7C3AED);
            row.setBackground(rbg);
            row.setPadding(dp(12),dp(9),dp(12),dp(9));
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0,dp(3),0,dp(3));
            row.setLayoutParams(rlp);
            TextView title=text(c.optString("title","নতুন chat"),15,LIGHT_TEXT,cur);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title);
            String plat=c.optString("platform","__ALL__");
            String when=new SimpleDateFormat("d MMM, h:mm a",dateLocale())
                .format(new Date(c.optLong("updated")));
            row.addView(text(("__ALL__".equals(plat)?"💬 Chat":plat)+" · "+when,
                12,HINT_TEXT,false));
            row.setOnClickListener(new View.OnClickListener(){
                public void onClick(View v){ switchConversation(c); }});
            row.setOnLongClickListener(new View.OnLongClickListener(){
                public boolean onLongClick(View v){
                    confirmDeleteConversation(c); return true; }});
            list.addView(row);
        }
        list.addView(text("মুছতে chat-এ long-press করুন",12,HINT_TEXT,false));
        sv.addView(list);
        panel.addView(sv);
        chatDrawer.addView(panel);
        ViewGroup content=(ViewGroup)findViewById(android.R.id.content);
        content.addView(chatDrawer,new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private String historyKey() { return currentConvId; }

    private JSONArray history() { return historyFor(historyKey()); }

    private JSONArray historyFor(String key) {
        JSONArray h = histories.get(key);
        if (h == null) {
            h = new JSONArray();
            histories.put(key, h);
        }
        return h;
    }

    private BubbleRef refFor(View view) {
        for (BubbleRef r : bubbleRefs) if (r.view == view) return r;
        return null;
    }

    private void renderHistory() {
        JSONArray h = history();
        for (int i = 0; i < h.length(); i++) {
            JSONObject turn = h.optJSONObject(i);
            if (turn == null) continue;
            String role = turn.optString("role");
            JSONArray parts = turn.optJSONArray("parts");
            if (parts == null) continue;
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < parts.length(); j++) {
                JSONObject p = parts.optJSONObject(j);
                if (p == null) continue;
                if (p.has("text")) sb.append(p.optString("text"));
                else if (p.has("functionCall")) {
                    JSONObject fc = p.optJSONObject("functionCall");
                    if (sb.length()>0) sb.append("\n");
                    sb.append("🔧 ").append(fc==null?"action":fc.optString("name","action"));
                } else if (p.has("inlineData")) {
                    if (sb.length()>0) sb.append("\n");
                    sb.append("🖼️ (ছবি)");
                }
                // functionResponse parts are tool results — not shown as bubbles
            }
            String txt = sb.toString();
            if (txt.startsWith("[[chatm-file:")) {
                int end = txt.indexOf("]]");
                if (end > 13) {
                    String inside = txt.substring(13, end);
                    String fn = inside.contains("|")
                            ? inside.substring(0, inside.indexOf('|')) : inside;
                    String cap = txt.substring(end + 2).trim();
                    File f = new File(genDir(), fn);
                    if (f.exists()) { addFileBubble(f, cap); continue; }
                    if (!cap.isEmpty()) addBubble(cap, false, i);
                    continue;
                }
            }
            if (txt.startsWith("[[chatm-img:")) {
                int end = txt.indexOf("]]");
                if (end > 12) {
                    String fn = txt.substring(12, end);
                    String cap = txt.substring(end + 2).trim();
                    try {
                        File f = new File(new File(getFilesDir(), "gen-images"), fn);
                        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
                        if (b != null) { addImageBubble(b, cap, f); continue; }
                    } catch (Exception ignored) {}
                    if (!cap.isEmpty()) addBubble(cap, false, i);
                    continue;
                }
            }
            if (sb.length() > 0) addBubble(txt, "user".equals(role), i);
        }
    }

    private TextView addBubble(String msg, boolean mine) {
        return addBubble(msg, mine, -1);
    }

    private TextView addBubble(String msg, boolean mine, int historyIndex) {
        TextView bubble = text(mine ? msg : ui(msg), 16, mine ? Color.WHITE : LIGHT_TEXT, false);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(mine ? 0xFF7C3AED : CARD_COLOR);
        bg.setCornerRadius(dp(18));
        bubble.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = mine ? Gravity.END : Gravity.START;
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        bubble.setLayoutParams(lp);
        bubble.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.82));
        Linkify.addLinks(bubble, Linkify.WEB_URLS);
        bubble.setMovementMethod(LinkMovementMethod.getInstance());
        final BubbleRef ref = new BubbleRef();
        ref.view = bubble;
        ref.textView = bubble;
        ref.historyIndex = historyIndex;
        ref.mine = mine;
        ref.rawText = msg;
        bubbleRefs.add(ref);
        bubble.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showMessageMenu(ref);
                return true;
            }
        });
        chatList.addView(bubble);
        scrollChatToBottom();
        return bubble;
    }

    private String bubbleText(BubbleRef ref) {
        if (ref.rawText != null && !ref.rawText.isEmpty()) return ref.rawText;
        return ref.textView == null ? "" : ref.textView.getText().toString();
    }

    private void showMessageMenu(final BubbleRef ref) {
        final String[] options = {"📋  কপি", "✏️  এডিট", "🗑️  ডিলিট"};
        new AlertDialog.Builder(this)
                .setTitle(ref.mine ? "আমার message" : "Message")
                .setItems(options, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) copyMessage(ref);
                        else if (which == 1) editMessage(ref);
                        else deleteMessage(ref);
                    }
                })
                .show();
    }

    private void copyMessage(BubbleRef ref) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ChatM Social", bubbleText(ref)));
        }
        Toast.makeText(this,ui( "কপি হয়েছে ✅"), Toast.LENGTH_SHORT).show();
    }

    /** Replaces the text part of a history turn, preserving image/function parts. */
    private void setTurnText(JSONObject turn, String newText, boolean textFirst) {
        try {
            JSONArray old = turn.optJSONArray("parts");
            JSONArray parts = new JSONArray();
            if (textFirst) parts.put(new JSONObject().put("text", newText));
            if (old != null) {
                for (int i = 0; i < old.length(); i++) {
                    JSONObject part = old.optJSONObject(i);
                    if (part != null && !part.has("text")) parts.put(part);
                }
            }
            if (!textFirst) parts.put(new JSONObject().put("text", newText));
            turn.put("parts", parts);
        } catch (Exception ignored) {}
    }

    private void editMessage(final BubbleRef ref) {
        if (ref.actionCard && !ref.decided) {
            Toast.makeText(this,ui( "আগে Approve / বাতিল চাপ দিন"), Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean regenerate = ref.mine && ref.historyIndex >= 0;
        final EditText input = new EditText(this);
        input.setText(bubbleText(ref));
        input.setSelection(input.getText().length());
        input.setMinLines(3);
        styleInput(input);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("✏️ Message এডিট করুন")
                .setView(input)
                .setNegativeButton("বাতিল", null)
                .setPositiveButton(regenerate ? "Save ও আবার পাঠান" : "Save",
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                String newText = input.getText().toString().trim();
                                if (newText.isEmpty()) {
                                    Toast.makeText(MainActivity.this,ui(
                                            "খালি message হবে না"), Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                applyEdit(ref, newText, regenerate);
                            }
                        });
        if (regenerate) {
            b.setMessage(ui("এই message-এর পরের সব message মুছে যাবে, AI নতুন করে উত্তর দেবে।"));
        }
        b.show();
    }

    private void applyEdit(BubbleRef ref, String newText, boolean regenerate) {
        ref.rawText = newText;
        if (ref.textView != null) ref.textView.setText(newText);
        if (ref.historyIndex < 0) return;
        JSONArray h = history();
        JSONObject turn = h.optJSONObject(ref.historyIndex);
        if (turn != null) setTurnText(turn, newText, !ref.mine);
        if (!regenerate) {
            Toast.makeText(this,ui( "এডিট হয়েছে ✅"), Toast.LENGTH_SHORT).show();
            return;
        }
        // Truncate history after this turn and remove later bubbles, then regenerate.
        JSONArray kept = new JSONArray();
        for (int i = 0; i <= ref.historyIndex && i < h.length(); i++) kept.put(h.opt(i));
        histories.put(historyKey(), kept);
        saveConversations();
        int childIdx = chatList.indexOfChild(ref.view);
        if (childIdx >= 0) {
            for (int i = chatList.getChildCount() - 1; i > childIdx; i--) {
                chatList.removeViewAt(i);
            }
            for (int i = bubbleRefs.size() - 1; i >= 0; i--) {
                if (chatList.indexOfChild(bubbleRefs.get(i).view) < 0) bubbleRefs.remove(i);
            }
        }
        chatGeneration++; // ignore any in-flight reply to the old text
        callGemini(0);
    }

    private void deleteMessage(final BubbleRef ref) {
        if (ref.actionCard && !ref.decided) {
            Toast.makeText(this,ui( "আগে Approve / বাতিল চাপ দিন"), Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("🗑️ ডিলিট করবে?")
                .setMessage("এই message-টা মুছে যাবে।")
                .setNegativeButton("বাতিল", null)
                .setPositiveButton("ডিলিট", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (ref.inProgress) chatGeneration++;
                        if (chatList != null) chatList.removeView(ref.view);
                        bubbleRefs.remove(ref);
                        if (ref.historyIndex >= 0) {
                            JSONArray h = history();
                            JSONArray kept = new JSONArray();
                            for (int i = 0; i < h.length(); i++) {
                                if (i != ref.historyIndex) kept.put(h.opt(i));
                            }
                            histories.put(historyKey(), kept);
        saveConversations();
                            for (BubbleRef r : bubbleRefs) {
                                if (r.historyIndex > ref.historyIndex) r.historyIndex--;
                            }
                        }
                        Toast.makeText(MainActivity.this,ui( "ডিলিট হয়েছে 🗑️"),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    /**
     * Snapshot for Gemini after edits/deletes: drop empty turns, orphan
     * functionResponses and leading model turns so context stays valid.
     */
    /** Bare acknowledgement ("ok", "ঠিক আছে") with no real answer. */
    static boolean isBareAck(String t) {
        if (t == null) return true;
        String m = t.trim().toLowerCase(Locale.US)
                .replaceAll("[।.!?\u2026]+$", "").trim();
        return m.isEmpty() || m.equals("ok") || m.equals("okay") || m.equals("oke")
                || m.equals("ঠিক আছে") || m.equals("আচ্ছা") || m.equals("হুম")
                || m.equals("হ্যাঁ") || m.equals("yes") || m.equals("done")
                || m.equals("বুঝেছি") || m.equals("বুঝলাম") || m.equals("got it");
    }
    private boolean userOnlyAck() {
        String m = lastUserMsg == null ? "" : lastUserMsg.trim();
        return isBareAck(m) || m.equalsIgnoreCase("thanks")
                || m.equals("ধন্যবাদ") || m.equalsIgnoreCase("thank you");
    }
    /**
     * Instruction TO the assistant (remember / say it this way / correction /
     * preference) is chat, NOT a browse command — even if it mentions a site.
     * Only an explicit browse/open/search/play imperative overrides it.
     */
    private boolean isAssistantInstruction(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US);
        boolean instruct = containsAny(m,
                "মনে রাখো","মনে রাখুন","মনে রেখো","mone rakho","mone rakhun",
                "শিখে নাও","শিখে রাখো","এভাবে বলো","এভাবে বলুন","evabe bolo",
                "এভাবে উত্তর","আমার নাম","amar naam","amar nam","আমি পছন্দ",
                "আমার পছন্দ","ভালো লাগে","ভালো লাগে না","সবসময়","সব সময়",
                "কখনো","বুঝলে","বুঝলেন","bujhla","ঠিক করে নাও","ভুল বললে",
                "এটা না","ওটা না","এর বদলে","বরং","তুমি বলবে","আপনি বলবেন",
                "remember that","from now","always say","never say");
        if (!instruct) return false;
        boolean explicitBrowse = containsAny(m,
                "browse koro","browse করুন","ব্রাউজ করো","ব্রাউজ করুন",
                "খুলে দাও","খুলে দিন","khule dao","open koro","search koro",
                "সার্চ করো","সার্চ করুন","চালাও","চালান","chalao","play koro");
        return !explicitBrowse;
    }
    /** Live-call intent: 0=chat/instruction, 1=browse/open/search/play, 2=browser work. */
    private int classifyLiveIntent(String msg) {
        if (msg == null || msg.trim().isEmpty()) return 0;
        String low0 = msg.toLowerCase(Locale.US);
        if (containsAny(low0,"stop","thamo","থামো","থামাও","cancel","bondho",
                "বন্ধ করো","বাদ দাও","bad dao","লাগবে না","lagbe na"))
            return containsAny(low0,"browser","ব্রাউজার","browse","ব্রাউজ",
                    "search","সার্চ","গান","song","video","ভিডিও") ? 1 : 0;
        if (isAssistantInstruction(msg)) return 0;
        String m = msg.toLowerCase(Locale.US).trim();
        // Question about a thing/site is chat unless it also commands browse.
        boolean question = m.endsWith("?") || containsAny(m,
                "কি ","কী ","কেন","কিভাবে","কীভাবে","কেমন","কখন","কোথায়",
                "ki ","keno","kivabe","kemon","kokhon","kothay","what ","why ",
                "how ","when ","where ","which ");
        boolean browseCmd = containsAny(m,
                "browse","ব্রাউজ","খোলো","খুলো","খুলে","kholo","khule","open",
                "search","সার্চ","খোঁজ","খুঁজ","chalao","চালাও","চালু","play",
                "শোনাও","দেখাও","jao","যাও","ঢোকো","login","লগইন","visit");
        if (question && !containsAny(m,"browse koro","ব্রাউজ করো","ব্রাউজ করুন",
                "খুলে দাও","খুলে দিন","search koro","সার্চ করো","চালাও","chalao"))
            return 0;
        if (isBrowserWork(msg) && browseCmd) return 2;
        if (browseCmd) return 1;
        if (isBrowserWork(msg)) return 2;
        return 0;
    }
    private JSONArray sanitizedSnapshot(JSONArray h) {
        // Drop bare-"ok" model turns: once stored, the model mimics them and
        // keeps answering only "ok". Also drops unsigned/orphan tool
        // exchanges, keeps signed functionCall parts verbatim.
        JSONArray clean = new JSONArray();
        if (h != null) for (int i = 0; i < h.length(); i++) {
            JSONObject turn = h.optJSONObject(i);
            if (turn == null) continue;
            if ("model".equals(turn.optString("role"))) {
                JSONArray parts = turn.optJSONArray("parts");
                StringBuilder sb = new StringBuilder(); boolean hasCall = false;
                if (parts != null) for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.optJSONObject(j);
                    if (part == null) continue;
                    if (part.has("functionCall")) hasCall = true;
                    sb.append(part.optString("text", ""));
                }
                if (!hasCall && isBareAck(sb.toString())) continue;
            }
            clean.put(turn);
        }
        return GeminiClient.sanitizeContents(clean, false);
    }
    /** Recent chat turns as plain text, given to the live call for context. */
    private String recentContextText() {
        StringBuilder sb = new StringBuilder();
        try {
            JSONArray h = history();
            int from = Math.max(0, h.length() - 12);
            for (int i = from; i < h.length(); i++) {
                JSONObject turn = h.optJSONObject(i);
                if (turn == null) continue;
                JSONArray parts = turn.optJSONArray("parts");
                StringBuilder t = new StringBuilder();
                if (parts != null) for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.optJSONObject(j);
                    if (part != null) t.append(part.optString("text", ""));
                }
                String txt = t.toString().trim();
                if (txt.isEmpty() || isBareAck(txt)) continue;
                if (txt.length() > 300) txt = txt.substring(0, 300);
                sb.append("model".equals(turn.optString("role")) ? "Assistant: " : "User: ")
                  .append(txt).append("\n");
            }
        } catch (Exception ignored) {}
        try {
            String url = browserTool == null ? "" : browserTool.currentUrl();
            if (url != null && !url.isEmpty())
                sb.append("Browser currently open: ").append(url).append("\n");
        } catch (Exception ignored) {}
        return sb.toString();
    }

    private void scrollChatToBottom() {
        if (chatScroll == null) return;
        chatScroll.post(new Runnable() {
            public void run() { chatScroll.fullScroll(View.FOCUS_DOWN); }
        });
    }

    // ---------- Developer info + photo ----------
    // Asked about the developer -> first info (Rifat Hossain, Rangpur,
    // Bangladesh) + "do you want to see the developer?"; yes -> his
    // embedded photo shows in chat (works in live call too).
    private boolean isDeveloperQuery(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.isEmpty()) return false;
        boolean devWord = containsAny(m, "developer", "devoloper",
                "ডেভেলপার", "ডেভলপার", "নির্মাতা");
        if (devWord && (m.split("\\s+").length <= 4 || containsAny(m,
                "কে", "ke ", "name", "নাম", "সম্পর্কে", "about", "who",
                "কার", "কোথায়", "where", "জানতে", "info", "তথ্য", "ছবি",
                "chobi", "photo", "pic", "দেখাও", "dekhao", "show",
                "দেখতে", "dekhte", "বানিয়েছে", "baniyeche", "তৈরি")))
            return true;
        return containsAny(m,
                "who made you", "who created you", "who developed you",
                "who built you", "your creator", "your maker",
                "tomake ke baniyeche", "tomake ke toiri", "apnake ke toiri",
                "ke baniyeche tomake", "ke toiri koreche",
                "তোমাকে কে বানিয়েছে", "তোমাকে কে তৈরি", "আপনাকে কে তৈরি",
                "আপনাকে কে বানিয়েছে", "কে বানিয়েছে তোমাকে",
                "কে তৈরি করেছে", "app ta ke baniyeche",
                "অ্যাপটা কে বানিয়েছে", "chatm ke baniyeche");
    }
    private boolean isDeveloperPhotoRequest(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        boolean who = containsAny(m, "developer", "devoloper", "ডেভেলপার",
                "ডেভলপার", "rifat", "রিফাত");
        boolean see = containsAny(m, "ছবি", "chobi", "photo", "pic",
                "দেখাও", "dekhao", "দেখতে চাই", "dekhte chai", "show");
        return who && see;
    }
    private boolean isYesReply(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim()
                .replaceAll("[.!?।]+$", "").trim();
        if (containsAny(m, "দেখতে চাই", "dekhte chai", "show me",
                "show him", "অবশ্যই", "obosshoi")) return true;
        String[] yes = {"হ্যাঁ","হ্যা","ha","hya","yes","yeah","দেখাও",
                "dekhao","চাই","chai","ok","okay","ঠিক আছে","ha dekhao",
                "হ্যাঁ দেখাও","yes please","ha chai","হ্যাঁ চাই"};
        for (String y : yes) if (m.equals(y)) return true;
        return false;
    }
    private boolean isNoReply(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.split("\\s+").length > 4) return false;
        return m.equals("না") || m.equals("na") || m.equals("no")
                || containsAny(m, "লাগবে না", "lagbe na", "দরকার নাই",
                "dorkar nai", "থাক", "thak", "no thanks");
    }
    private String developerInfoText() {
        return tr("আমাকে তৈরি করেছেন Rifat Hossain। তিনি রংপুর জেলা, "
                + "বাংলাদেশের ডেভেলপার।\n\nআপনি কি ডেভেলপারকে দেখতে চান?",
                "I was created by Rifat Hossain, a developer from Rangpur "
                + "district, Bangladesh.\n\nWould you like to see the developer?");
    }
    private void showDeveloperPhoto() {
        Bitmap bmp = BitmapFactory.decodeResource(getResources(),
                R.drawable.developer_photo);
        if (bmp == null) return;
        String caption = tr("Rifat Hossain — রংপুর, বাংলাদেশ",
                "Rifat Hossain — Rangpur, Bangladesh");
        File dir = new File(getFilesDir(), "gen-images");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, "developer-rifat.jpg");
        if (!f.exists()) {
            try {
                FileOutputStream out = new FileOutputStream(f);
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out);
                out.close();
            } catch (Exception ignored) {}
        }
        addImageBubble(bmp, caption, f.exists() ? f : null);
        appendModelHistory(historyKey(),
                "[[chatm-img:developer-rifat.jpg]] " + caption);
        if (callPanel != null) callPanel.bringToFront();
    }
    /** Chat: developer question / yes / no. Returns true when handled. */
    private boolean tryDeveloperInfo(String msg) {
        if (msg == null || msg.trim().isEmpty()) return false;
        if (developerPhotoPending) {
            if (isYesReply(msg) || isDeveloperPhotoRequest(msg)) {
                developerPhotoPending = false;
                clearPendingFile();
                showDeveloperPhoto();
                return true;
            }
            if (isNoReply(msg)) {
                developerPhotoPending = false;
                clearPendingFile();
                String r = tr("ঠিক আছে।", "Okay.");
                addBubble(r, false);
                appendModelHistory(historyKey(), r);
                return true;
            }
            developerPhotoPending = false; // new topic: normal routing
        }
        if (isDeveloperPhotoRequest(msg)) {
            clearPendingFile();
            showDeveloperPhoto();
            return true;
        }
        if (isDeveloperQuery(msg)) {
            clearPendingFile();
            developerPhotoPending = true;
            String r = developerInfoText();
            addBubble(r, false);
            appendModelHistory(historyKey(), r);
            return true;
        }
        return false;
    }
    /** Live call: same flow; the model speaks info+ask (system context),
     *  the app shows the photo on yes. True = no browser routing. */
    private boolean handleLiveDeveloper(String msg) {
        if (msg == null || msg.trim().isEmpty()) return false;
        if (developerPhotoPending) {
            if (isYesReply(msg) || isDeveloperPhotoRequest(msg)) {
                developerPhotoPending = false;
                showDeveloperPhoto();
                return true;
            }
            if (isNoReply(msg)) { developerPhotoPending = false; return true; }
            developerPhotoPending = false;
            return false;
        }
        if (isDeveloperPhotoRequest(msg)) { showDeveloperPhoto(); return true; }
        if (isDeveloperQuery(msg)) { developerPhotoPending = true; return true; }
        return false;
    }

    private void sendMessage(String msg) {
        voiceCommittedText = "";
        if(liveCall){ callSpokenLen=0; callReplyDone=false; }
        if (chatInput != null) chatInput.setText("");
        lastUserMsg = msg == null ? "" : msg;
        ackRetryCount = 0;
        if (!prefs.getBoolean("chips_done", false)) {
            prefs.edit().putBoolean("chips_done", true).apply();
            if (chipScrollView != null) chipScrollView.setVisibility(View.GONE);
        }
        lastCardLinks.clear();
        lastCardTitles.clear();
        addBubble(msg.isEmpty() ? (pendingFileText != null ? "📎 " + pendingFileName : "🖼️ (ছবি পাঠানো হয়েছে)") : msg, true, history().length());
        try {
            JSONObject userTurn = new JSONObject();
            userTurn.put("role", "user");
            JSONArray parts = new JSONArray();
            if (pendingImage != null) {
                JSONObject inline = new JSONObject();
                inline.put("mimeType", pendingImageMime == null ? "image/jpeg" : pendingImageMime);
                inline.put("data", Base64.encodeToString(pendingImage, Base64.NO_WRAP));
                parts.put(new JSONObject().put("inlineData", inline));
                pendingImage = null;
                attachLabel.setText(ui(""));
            }
            if (pendingFileBytes != null && pendingFileMime != null
                    && (pendingFileMime.startsWith("audio/") || pendingFileMime.startsWith("video/")
                        || "application/pdf".equals(pendingFileMime))) {
                JSONObject inline = new JSONObject();
                inline.put("mimeType", pendingFileMime);
                inline.put("data", Base64.encodeToString(pendingFileBytes, Base64.NO_WRAP));
                parts.put(new JSONObject().put("inlineData", inline));
            }
            pendingFileBytes = null;
            String histText = msg.isEmpty() ? "এই ছবিটা দেখুন" : msg;
            if (pendingFileText != null && !pendingFileText.trim().isEmpty()) {
                String cap = pendingFileText.length() > 30000
                        ? pendingFileText.substring(0, 30000) : pendingFileText;
                histText = histText + "\n\n[Attached file: " + pendingFileName
                        + "]\n```\n" + cap + "\n```";
            }
            parts.put(new JSONObject().put("text", histText));
            userTurn.put("parts", parts);
            history().put(userTurn);
            touchConversation(msg);
        } catch (Exception e) {
            addBubble("❌ " + e.getMessage(), false);
            return;
        }
        if (tryDeveloperInfo(msg)) return;
        if (tryBrowserTabCommand(msg)) return;
        if (tryVoiceChoice(msg)) return;
        if (tryParallelTasks(msg)) return;
        if (pendingFileText != null && tryGenerateOrEditFile(msg)) return;
        if (tryExplicitGenerate(msg)) return;
        if (tryFollowUpAction(msg)) return;
        if (tryGenerateImage(msg)) return;
        if (tryAutoBrowse(msg)) return;
        if (tryGenerateOrEditFile(msg)) return;
        clearPendingFile();
        // Parallel: new message never stops a running task; each reply
        // runs on its own thread with snapshot up to its own message.
        callGemini(0, history().length());
    }


    // ---------- Generate anything: PDF / SRT / TTS / TXT + file edit ----------
    // Every generated thing is a RAW file in files/gen-files with
    // Download (Downloads/ChatM) + Share + Open buttons in chat, and it
    // stays in history. Attached/generated file can be edited in chat:
    // keep the specified part exactly, fix the rest.

    private File genDir() {
        File d = new File(getFilesDir(), "gen-files");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private String mimeForExt(String ext) {
        if ("pdf".equals(ext)) return "application/pdf";
        if ("srt".equals(ext)) return "application/x-subrip";
        if ("wav".equals(ext)) return "audio/wav";
        if ("mp3".equals(ext)) return "audio/mpeg";
        if ("jpg".equals(ext) || "jpeg".equals(ext)) return "image/jpeg";
        if ("png".equals(ext)) return "image/png";
        if ("md".equals(ext)) return "text/markdown";
        if ("csv".equals(ext)) return "text/csv";
        if ("json".equals(ext)) return "application/json";
        return "text/plain";
    }

    private String extOf(String name) {
        if (name == null) return "txt";
        int i = name.lastIndexOf('.');
        return i >= 0 ? name.substring(i + 1).toLowerCase(Locale.US) : "txt";
    }

    private void rememberGenerated(File f, String contentText) {
        prefs.edit().putString("last_gen_name", f.getName()).apply();
        if (contentText != null) {
            try {
                FileOutputStream out = new FileOutputStream(
                        new File(genDir(), f.getName() + ".content.txt"));
                out.write(contentText.getBytes("UTF-8")); out.close();
            } catch (Exception ignored) {}
        }
    }

    private String lastGeneratedText() {
        String name = prefs.getString("last_gen_name", "");
        if (name.isEmpty()) return null;
        try {
            File side = new File(genDir(), name + ".content.txt");
            File src = side.exists() ? side : new File(genDir(), name);
            if (!src.exists() || src.length() > 512000) return null;
            return readFileText(src);
        } catch (Exception e) { return null; }
    }

    private String readFileText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), "UTF-8");
    }


    /** Animated generation percent on a bubble until view removed/text changed. */
    private void animatePercent(final TextView tv, final String label) {
        final int[] pct = {0};
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.post(new Runnable() { public void run() {
            if (tv.getParent() == null) return;
            String cur = tv.getText() == null ? "" : tv.getText().toString();
            if (cur.startsWith("❌") || cur.startsWith("✅")) return;
            pct[0] = Math.min(95, pct[0] + (pct[0] < 60 ? 7 : pct[0] < 85 ? 3 : 1));
            tv.setText(label + " " + pct[0] + "%");
            setHeaderStatus(label + " " + pct[0] + "%", true);
            h.postDelayed(this, 450);
        }});
    }

    /**
     * Short follow-up ("ekhon banao", "এখন করুন", "ha koro") after any
     * service discussion — image / PDF / SRT / TTS / browser / file edit —
     * re-runs the most recent such request from history. Never asks repeat.
     */

    private boolean explicitImage(String m){
        return containsAny(m,"ছবি","ইমেজ","chobi","chhobi","image","photo","picture","ফটো","পিকচার","drawing","painting","পেইন্টিং","ওয়ালপেপার","wallpaper","পোস্টার","poster","লোগো","logo","থাম্বনেইল","thumbnail","tasveer","तस्वीर","illustration","artwork","স্কেচ","sketch","আঁকো","draw");
    }
    private boolean explicitPdf(String m){ return containsAny(m,"pdf","পিডিএফ"); }
    // Explicit type wins over history/follow-up: "ইমেজ বানিন" must never
    // become PDF from an earlier PDF request, and vice versa. Negation
    // ("PDF না, ছবি বানিন" / "ছবি না, PDF বানিন") picks the affirmed type.
    private boolean tryExplicitGenerate(String msg){
        if(msg==null) return false;
        String m=msg.toLowerCase(Locale.US).trim();
        boolean img=explicitImage(m), pdf=explicitPdf(m);
        if(!img && !pdf) return false;
        boolean make=containsAny(m,"বানাও","বানিয়ে","বানান","তৈরি","আঁকো","জেনারেট","generate","create","make","draw","দাও","চাই","দেখাও","banao","banaw","dao","chai","बनाओ","दिखाओ");
        if(!make && m.split("\\s+").length>6) return false;
        if(img && pdf){
            boolean pdfNo=containsAny(m,"pdf না","পিডিএফ না","pdf নয়","pdf na","no pdf","not pdf");
            boolean imgNo=containsAny(m,"ছবি না","ইমেজ না","image না","ছবি নয়","chobi na","no image","not image");
            if(pdfNo && !imgNo) return tryGenerateImage(msg);
            if(imgNo && !pdfNo) return tryGenerateOrEditFile(msg);
            // Both named, no negation: type closest to the make-word wins,
            // e.g. "পাখির ছবি দিয়ে PDF বানিন"=PDF, "PDF এর জন্য ছবি বানিন"=image.
            int imgPos=Math.max(m.lastIndexOf("ছবি"),Math.max(m.lastIndexOf("ইমেজ"),m.lastIndexOf("image")));
            int pdfPos=Math.max(m.lastIndexOf("pdf"),m.lastIndexOf("পিডিএফ"));
            return imgPos>pdfPos ? tryGenerateImage(msg) : tryGenerateOrEditFile(msg);
        }
        return img ? tryGenerateImage(msg) : tryGenerateOrEditFile(msg);
    }


    // ---------- v4.8: parallel tasks, live voice ----------
    private boolean tryParallelTasks(final String msg){
        if(msg==null) return false;
        String m=msg.toLowerCase(Locale.US);
        if(!containsAny(m," এবং "," আর "," and ",";","একসাথে","eksathe","সাথে ")) return false;
        int kinds=0;
        if(explicitImage(m)) kinds++;
        if(explicitPdf(m)) kinds++;
        if(containsAny(m,"srt","সাবটাইটেল")) kinds++;
        if(containsAny(m,"tts","voiceover","ভয়েসওভার")) kinds++;
        if(containsAny(m,"post","পোস্ট","caption","ক্যাপশন")) kinds++;
        if(kinds<2) return false;
        addBubble(tr("⚡ একসাথে "+kinds+"টা কাজ শুরু করলাম…","⚡ Started "+kinds+" tasks together…"),false);
        final String[] parts=msg.split("(?i)\\s+(?:এবং|আর|and)\\s+|;");
        for(final String part:parts){
            final String sub=part.trim(); if(sub.isEmpty()) continue;
            String low=sub.toLowerCase(Locale.US);
            if(explicitImage(low) && !explicitPdf(low)){ tryGenerateImage(sub.contains("বানাও")||low.contains("make")?sub:"ছবি বানিন "+sub); }
            else if(explicitPdf(low)){ generateFile(sub,"pdf",null,""); }
            else if(containsAny(low,"srt","সাবটাইটেল")){ generateFile(sub,"srt",null,""); }
            else if(containsAny(low,"tts","voiceover","ভয়েসওভার")){ generateFile(sub,"wav",null,""); }
            else if(containsAny(low,"post","পোস্ট","caption","ক্যাপশন")){
                final TextView t=addBubble("📝 Post caption বানাচ্ছি… 0%",false); animatePercent(t,"📝 Post caption বানাচ্ছি…");
                new Thread(new Runnable(){public void run(){try{
                    String cap=new GeminiClient(prefs.getString("gemini_model","auto"),prefs.getString("last_working_model",""))
                      .generateText("Write a social post caption+hashtags for: "+sub+" Reply in "+(isEn()?"English":"Bengali"),"You write social captions.");
                    final String out="📝 "+cap.trim()+"\n\n"+tr("(Publish করতে বললেই approval নিয়ে post করব)","(Say publish and I will ask approval first)");
                    runOnUiThread(new Runnable(){public void run(){t.setText(out);}});
                    appendModelHistory(historyKey(),out);
                }catch(final Exception e){runOnUiThread(new Runnable(){public void run(){t.setText("❌ "+e.getMessage());}});}}}).start();
            } else {
                final TextView t=addBubble("💬 …",false);
                new Thread(new Runnable(){public void run(){try{
                    String ans=new GeminiClient(prefs.getString("gemini_model","auto"),prefs.getString("last_working_model",""))
                      .generateText(sub,"Reply in "+(isEn()?"English":"Bengali"));
                    runOnUiThread(new Runnable(){public void run(){t.setText(ans.trim());}});
                }catch(final Exception e){runOnUiThread(new Runnable(){public void run(){t.setText("❌ "+e.getMessage());}});}}}).start();
            }
        }
        return true;
    }
    // Voice/chat: "next tab", "ট্যাব বদলাও", "tab 2", "youtube tab-e jao"
    // switches the browser tab itself, automatically.
    private boolean tryBrowserTabCommand(String msg){
        if(msg==null) return false;
        String m=msg.toLowerCase(Locale.US);
        boolean tabWord=containsAny(m,"tab","ট্যাব","tabe","ট্যাবে");
        boolean switchWord=containsAny(m,"next","previous","prev","change","switch",
            "বদল","পরের","আগের","porer","ager","bodla","jao","যাও","খোলো","kholo","open");
        if(!tabWord || !switchWord) return false;
        if(containsAny(m,"new tab","নতুন ট্যাব","notun tab")) return false; // new tab: normal path
        String r=browser().switchTabByCommand(msg);
        addBubble(r,false);
        if(liveCall) speakLive(r.replace("🌐","").trim());
        return true;
    }
    private boolean tryVoiceChoice(String msg){
        if(msg==null) return false;
        String m=msg.toLowerCase(Locale.US);
        String[] voices={"charon","kore","puck","aoede","fenrir","zephyr","leda","orus","sulafat"};
        for(String v:voices){ if(m.contains(v) && containsAny(m,"voice","ভয়েস","কণ্ঠ","call","কল")){
            prefs.edit().putString("live_voice",v.substring(0,1).toUpperCase(Locale.US)+v.substring(1)).putBoolean("live_voice_explicit",true).apply();
            addBubble(tr("🎙️ Voice বদলে ","🎙️ Voice changed to ")+prefs.getString("live_voice","Charon")+tr(" করা হয়েছে। 📞 চাপ দিয়ে live call শুরু করুন।",". Tap 📞 to start live call."),false);
            return true;
        }}
        if(containsAny(m,"live call","ভয়েস কল","voice call","কল করুন","call koro")){ showLiveCall(); return true; }
        return false;
    }
    // Small floating call card: only minimize + end-call. Minimize hides
    // everything (call keeps running); tapping the Chat header call icon
    // brings the card back. Speech shows instantly as a chat bubble.
    private void showLiveCall(){
        if(callPanel!=null){ setCallMinimized(false); callPanel.bringToFront(); return; }
        liveCall=true; callMuted=false; callMinimized=false;
        callSpokenLen=0; callUtterPending=0; callReplyDone=false;
        // Warm female Gemini Live voice by default (Aoede).
        if(!prefs.getBoolean("live_voice_explicit",false)){
            prefs.edit().putString("live_voice","Aoede").apply();
        }
        callStartMs=System.currentTimeMillis();
        final LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xF22E2160,0xF21B1240});
        bg.setCornerRadius(dp(22)); bg.setStroke(dp(1),0xFF6D5BD0);
        panel.setBackground(bg); panel.setElevation(dp(14));
        panel.setPadding(dp(12),dp(8),dp(12),dp(10));
        // drag handle
        View handle=new View(this);
        GradientDrawable hg=new GradientDrawable();
        hg.setColor(0xFF8B7FD8); hg.setCornerRadius(dp(2));
        handle.setBackground(hg);
        LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(dp(36),dp(4));
        hlp.setMargins(0,0,0,dp(8)); handle.setLayoutParams(hlp);
        panel.addView(handle);
        // timer + tiny waveform
        callTimerView=text("00:00",13,0xFF4ADE80,true);
        callTimerView.setGravity(Gravity.CENTER);
        panel.addView(callTimerView);
        LinearLayout wave=new LinearLayout(this);
        wave.setOrientation(LinearLayout.HORIZONTAL); wave.setGravity(Gravity.CENTER);
        wave.setPadding(0,dp(3),0,dp(8));
        callWaveBars=new View[7];
        for(int i=0;i<7;i++){
            View bar=new View(this);
            GradientDrawable bb=new GradientDrawable();
            bb.setColor(i%2==0?0xFF22D3EE:0xFFA78BFA); bb.setCornerRadius(dp(3));
            bar.setBackground(bb);
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(dp(4),dp(12));
            blp.setMargins(dp(2),0,dp(2),0); bar.setLayoutParams(blp);
            callWaveBars[i]=bar; wave.addView(bar);
        }
        panel.addView(wave);
        // only three options: mute/unmute | minimize | end call
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER);
        final TextView muteBtn=callControl("\uD83C\uDFA4",0xFF3B2E7A);
        muteBtn.setTextSize(15);
        muteBtn.setOnClickListener(new View.OnClickListener(){public void onClick(View v){
            callMuted = !callMuted;
            if (geminiLive != null) geminiLive.setMuted(callMuted);
            muteBtn.setText(callMuted ? "\uD83D\uDD07" : "\uD83C\uDFA4");
            GradientDrawable g=new GradientDrawable(); g.setShape(GradientDrawable.OVAL);
            g.setColor(callMuted ? 0xFFDC2626 : 0xFF3B2E7A);
            g.setStroke(dp(1),0xFF6D5BD0); muteBtn.setBackground(g);
        }});
        row.addView(muteBtn);
        TextView minBtn=callControl("\u2013",0xFF3B2E7A);
        minBtn.setOnClickListener(new View.OnClickListener(){public void onClick(View v){ setCallMinimized(true); }});
        row.addView(minBtn);
        TextView endBtn=callControl("\u260E",0xFFDC2626);
        endBtn.setRotation(135f);
        endBtn.setOnClickListener(new View.OnClickListener(){public void onClick(View v){ endLiveCall(); }});
        row.addView(endBtn);
        panel.addView(row);
        callPanel=panel;
        makeDraggable(panel);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(216),ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity=Gravity.TOP|Gravity.END;
        lp.setMargins(dp(12),dp(84),dp(12),dp(12));
        ((ViewGroup)getWindow().getDecorView()).addView(panel,lp);
        startCallTick();
        startGeminiLive();
    }
    // Real Gemini Live: server WebSocket proxy, native audio in/out,
    // transcripts shown instantly as chat bubbles.
    private void startGeminiLive(){
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            livePendingPermission = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        stopVoice(); if (tts != null) tts.stop();
        liveUserText.setLength(0); liveModelText.setLength(0); liveActionHandled=false;
        liveUserBubble = null; liveModelBubble = null;
        String voice = prefs.getString("live_voice", "Aoede");
        String lang = isEn() ? "en-US" : "bn-BD";
        geminiLive = new GeminiLiveClient(this, new GeminiLiveClient.Listener() {
            public void onReady(String model) {}
            public void onInputText(final String text, boolean finished) {
                runOnUiThread(new Runnable(){ public void run(){
                    if (!liveCall || text == null || text.isEmpty()) return;
                    liveUserText.append(text);
                    String shown = liveUserText.toString().trim();
                    if (shown.isEmpty()) return;
                    if (liveUserBubble == null || liveUserBubble.getParent() != chatList) {
                        liveUserBubble = addBubble(shown, true);
                    } else { liveUserBubble.setText(shown); scrollChatToBottom(); }
                    // Live call must run the same intent routing as chat:
                    // spoken "browse koro / YouTube kholo" opens the browser
                    // immediately, not just a spoken reply.
                    if (finished && !liveActionHandled && handleLiveDeveloper(shown)) {
                        liveActionHandled = true;
                        if (callPanel != null) callPanel.bringToFront();
                    } else if (finished && !liveActionHandled) {
                        int intent = classifyLiveIntent(shown);
                        if (intent == 1 && (tryBrowserTabCommand(shown) || tryAutoBrowse(shown))) {
                            liveActionHandled = true;
                            if (callPanel != null) callPanel.bringToFront();
                        } else if (intent == 2) {
                            // Full browser work (click/scroll/type/read/submit):
                            // run the tool loop after this live turn.
                            liveBrowserWorkPending = shown;
                            liveActionHandled = true;
                        }
                    }
                }});
            }
            public void onOutputText(final String text, boolean finished) { liveModelSpeaking=true;
                runOnUiThread(new Runnable(){ public void run(){
                    if (!liveCall || text == null || text.isEmpty()) return;
                    liveModelText.append(text);
                    String shown = liveModelText.toString().trim();
                    if (shown.isEmpty()) return;
                    if (liveModelBubble == null || liveModelBubble.getParent() != chatList) {
                        liveModelBubble = addBubble(shown, false);
                    } else { liveModelBubble.setText(shown); scrollChatToBottom(); }
                }});
            }
            public void onTurnComplete() {
                runOnUiThread(new Runnable(){ public void run(){ finishLiveTurn(); }});
            }
            public void onInterrupted() {}
            public void onModelAudio() {
                // AI started speaking: stop the phone recognizer so it
                // neither hears the AI nor breaks hardware echo cancel
                // as a second microphone consumer.
                runOnUiThread(new Runnable(){ public void run(){
                    liveModelSpeaking = true;
                    pauseLiveInstantTranscript();
                }});
            }
            public void onError(final String message) {
                runOnUiThread(new Runnable(){ public void run(){
                    if (liveCall) addBubble("❌ " + ui(message), false);
                }});
            }
            public void onClosed() {}
        });
        geminiLive.setMuted(callMuted);
        // Background: microphone foreground service keeps the call alive
        // after leaving the app (notification tap returns, End stops).
        LiveCallService.endAction = new Runnable() { public void run() {
            runOnUiThread(new Runnable() { public void run() { endLiveCall(); } });
        } };
        LiveCallService.start(this);
        geminiLive.start(voice, lang, GeminiClient.userId, recentContextText()
            + "\nDEVELOPER: If asked who created/developed you or about the developer, FIRST say: "
            + "Rifat Hossain, from Rangpur district, Bangladesh. THEN ask: "
            + (isEn() ? "Would you like to see the developer?"
                      : "আপনি কি ডেভেলপারকে দেখতে চান?")
            + " If the user says yes, the app itself shows his photo in chat; "
            + "briefly say here he is. Never say you cannot show the photo.\n");
        startLiveInstantTranscript();
    }

    // Instant transcript: phone recognizer partials show words in chat
    // immediately while speaking; Gemini transcript (authoritative)
    // replaces them when it arrives. If the recognizer fails on this
    // phone, it disables itself and Gemini transcript still shows.
    private void startLiveInstantTranscript(){
        if(!liveCall || callMuted || liveModelSpeaking || liveRecErrors>=3) return;
        if(!SpeechRecognizer.isRecognitionAvailable(this)) return;
        try{
            if(liveRecognizer==null)
                liveRecognizer=SpeechRecognizer.createSpeechRecognizer(this);
            liveRecognizer.setRecognitionListener(new RecognitionListener(){
                public void onReadyForSpeech(Bundle p){}
                public void onBeginningOfSpeech(){}
                public void onRmsChanged(float v){}
                public void onBufferReceived(byte[] b){}
                public void onEndOfSpeech(){}
                public void onError(int e){
                    if(!liveCall || liveModelSpeaking) return;
                    liveRecErrors++;
                    if(liveRecErrors<3) mainHandler.postDelayed(new Runnable(){
                        public void run(){ startLiveInstantTranscript(); }},600);
                }
                public void onResults(Bundle r){
                    if(!liveCall || liveModelSpeaking) return;
                    liveRecErrors=0;
                    ArrayList<String> m=r==null?null:r.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION);
                    if(m!=null && !m.isEmpty() && !liveModelSpeaking)
                        showInstantLiveText(m.get(0), true);
                    mainHandler.postDelayed(new Runnable(){
                        public void run(){ startLiveInstantTranscript(); }},350);
                }
                public void onPartialResults(Bundle r){
                    if(!liveCall || liveModelSpeaking) return;
                    ArrayList<String> m=r==null?null:r.getStringArrayList(
                        SpeechRecognizer.RESULTS_RECOGNITION);
                    if(m!=null && !m.isEmpty()) showInstantLiveText(m.get(0), false);
                }
                public void onEvent(int t, Bundle p){}
            });
            Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            String loc=isEn()?"en-US":"bn-BD";
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE,loc);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE,loc);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,true);
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,700L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,700L);
            i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE,getPackageName());
            liveRecognizer.startListening(i);
        }catch(Exception e){ liveRecErrors++; }
    }
    private void showInstantLiveText(String t, boolean finished){
        if(t==null) return;
        final String shown=t.trim();
        if(shown.isEmpty()) return;
        // Gemini transcript already arrived: it wins, don't overwrite.
        if(liveUserText.length()>0) return;
        if(liveUserBubble==null || liveUserBubble.getParent()!=chatList)
            liveUserBubble=addBubble(shown,true);
        else { liveUserBubble.setText(shown); scrollChatToBottom(); }
        if(finished && !liveActionHandled && handleLiveDeveloper(shown)){
            liveActionHandled=true;
            if(callPanel!=null) callPanel.bringToFront();
        } else if(finished && !liveActionHandled && classifyLiveIntent(shown) == 1
                && (tryBrowserTabCommand(shown) || tryAutoBrowse(shown))){
            liveActionHandled=true;
            if(callPanel!=null) callPanel.bringToFront();
        }
    }
    private void pauseLiveInstantTranscript(){
        try{ if(liveRecognizer!=null) liveRecognizer.cancel(); }catch(Exception ignored){}
        try{ if(liveRecognizer!=null) liveRecognizer.destroy(); }catch(Exception ignored){}
        liveRecognizer=null;
    }
    private void stopLiveInstantTranscript(){
        try{ if(liveRecognizer!=null) liveRecognizer.cancel(); }catch(Exception ignored){}
        try{ if(liveRecognizer!=null) liveRecognizer.destroy(); }catch(Exception ignored){}
        liveRecognizer=null; liveRecErrors=0; liveModelSpeaking=false;
    }
    private void finishLiveTurn(){
        String user = punctuate(liveUserText.toString().trim());
        String model = liveModelText.toString().trim();
        if (!user.isEmpty()) {
            if (liveUserBubble != null) liveUserBubble.setText(user);
            try {
                JSONObject turn = new JSONObject();
                turn.put("role", "user");
                turn.put("parts", new JSONArray().put(new JSONObject().put("text", user)));
                history().put(turn); touchConversation(user);
            } catch (Exception ignored) {}
        }
        int liveIntent = classifyLiveIntent(user);
        if (!liveActionHandled && !user.isEmpty() && liveIntent == 1
                && (tryBrowserTabCommand(user) || tryAutoBrowse(user))) {
            liveActionHandled = true;
            if (callPanel != null) callPanel.bringToFront();
        }
        if (!liveActionHandled && !user.isEmpty() && liveIntent == 2) {
            liveBrowserWorkPending = user; liveActionHandled = true;
        }
        if (developerPhotoPending && isDeveloperQuery(user)
                && !containsAny(model.toLowerCase(Locale.US),
                    "দেখতে চান","want to see","dekhte chan","দেখবেন")) {
            addBubble(tr("আপনি কি ডেভেলপারকে দেখতে চান?",
                    "Would you like to see the developer?"), false);
        }
        if (!model.isEmpty()) appendModelHistory(historyKey(), model);
        if (!user.isEmpty() || !model.isEmpty()) saveConversations();
        liveUserText.setLength(0); liveModelText.setLength(0); liveActionHandled=false; liveModelSpeaking=false;
        liveUserBubble = null; liveModelBubble = null;
        // Restart instant transcript once the speaker tail is gone.
        mainHandler.postDelayed(new Runnable(){ public void run(){
            if (liveCall && !liveModelSpeaking) startLiveInstantTranscript();
        }}, 900);
        if (!liveBrowserWorkPending.isEmpty()) {
            liveBrowserWorkPending = "";
            lastUserMsg = user; ackRetryCount = 0;
            if (callPanel != null) callPanel.bringToFront();
            callGemini(0, history().length()); // browser_* tool loop, full work
        }
    }
    private boolean isBrowserWork(String msg){
        if(msg==null) return false;
        String m=msg.toLowerCase(Locale.US);
        return containsAny(m,"click","scroll","type","write in","fill","submit",
            "read the page","page poro","পেজ পড়","ক্লিক","স্ক্রল","লিখে দাও","লিখুন",
            "ফর্ম","back jao","পেছনে যাও","browser e","ব্রাউজারে","website e giye",
            "ওয়েবসাইটে গিয়ে","browse kore","ব্রাউজ করে","check kore dekho",
            "দেখে বলো","dekhe bolo","download koro","ডাউনলোড করো");
    }
    private TextView callControl(String glyph,int color){
        TextView b=text(glyph,17,Color.WHITE,true); b.setGravity(Gravity.CENTER);
        GradientDrawable g=new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(color);
        g.setStroke(dp(1),0xFF6D5BD0); b.setBackground(g); b.setElevation(dp(3));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(46),dp(46));
        lp.setMargins(dp(8),0,dp(8),0); b.setLayoutParams(lp);
        return b;
    }
    private void setCallStatus(String s,int color){ /* small card: no status text */ }
    private void setCallMinimized(boolean min){
        if(callPanel==null) return;
        callMinimized=min;
        // Minimize = nothing visible at all; call keeps running.
        // Tapping the Chat header call icon shows the card again.
        callPanel.setVisibility(min?View.GONE:View.VISIBLE);
    }
    private void clearCallLiveBubble(){
        if(callLiveBubble!=null && callLiveBubble.getParent()!=null)
            ((ViewGroup)callLiveBubble.getParent()).removeView(callLiveBubble);
        callLiveBubble=null;
    }
    private void showCallLiveText(String partial){
        if(chatList==null || partial==null || partial.trim().isEmpty()) return;
        if(callLiveBubble==null || callLiveBubble.getParent()!=chatList){
            clearCallLiveBubble();
            callLiveBubble=addBubble(partial.trim(),true);
            callLiveBubble.setAlpha(0.75f);
        } else {
            callLiveBubble.setText(partial.trim());
        }
        scrollChatToBottom();
    }
    private void endLiveCall(){
        liveCall=false; callMuted=false; callMinimized=false;
        LiveCallService.stop(this);
        clearCallLiveBubble();
        if (geminiLive != null) { geminiLive.stop(); geminiLive = null; }
        stopLiveInstantTranscript();
        liveUserBubble = null; liveModelBubble = null;
        liveUserText.setLength(0); liveModelText.setLength(0);
        stopVoice(); if(tts!=null) tts.stop();
        callUtterPending=0;
        if(callTick!=null) mainHandler.removeCallbacks(callTick);
        if(callPanel!=null && callPanel.getParent()!=null)
            ((ViewGroup)callPanel.getParent()).removeView(callPanel);
        callPanel=null; callTimerView=null; callWaveBars=null;
    }
    private void startCallTick(){
        if(callTick!=null) mainHandler.removeCallbacks(callTick);
        callTick=new Runnable(){ public void run(){
            if(callPanel==null) return;
            long sec=(System.currentTimeMillis()-callStartMs)/1000;
            if(callTimerView!=null) callTimerView.setText(
                String.format(Locale.US,"%02d:%02d",sec/60,sec%60));
            if(callWaveBars!=null && !callMinimized){
                for(int i=0;i<callWaveBars.length;i++){
                    float ph=(float)Math.abs(Math.sin((System.currentTimeMillis()/180.0)+i*0.9));
                    View bar=callWaveBars[i];
                    LinearLayout.LayoutParams blp=(LinearLayout.LayoutParams)bar.getLayoutParams();
                    blp.height=dp(6)+(int)(dp(16)*ph);
                    bar.setLayoutParams(blp);
                }
            }
            mainHandler.postDelayed(this,180);
        }};
        mainHandler.post(callTick);
    }
    private void makeDraggable(final View panel){
        panel.setOnTouchListener(new View.OnTouchListener(){
            float downX,downY,startX,startY;
            public boolean onTouch(View v,MotionEvent e){
                ViewGroup parent=(ViewGroup)v.getParent();
                if(parent==null) return false;
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        downX=e.getRawX(); downY=e.getRawY();
                        startX=v.getX(); startY=v.getY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        float nx=startX+(e.getRawX()-downX), ny=startY+(e.getRawY()-downY);
                        nx=Math.max(0,Math.min(nx,parent.getWidth()-v.getWidth()));
                        ny=Math.max(0,Math.min(ny,parent.getHeight()-v.getHeight()));
                        v.setX(nx); v.setY(ny); return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float targetX=(v.getX()+v.getWidth()/2f<parent.getWidth()/2f)
                            ? dp(10) : parent.getWidth()-v.getWidth()-dp(10);
                        v.animate().x(targetX).setDuration(180).start();
                        return true;
                }
                return false;
            }
        });
    }
    // Warm female Bengali voice: pick phone TTS female bn voice if present,
    // gentle pitch/rate. (Exact Muse voice cannot be copied into the app.)
    private void applyWarmVoice(){
        if(tts==null) return;
        Locale loc=isEn()?Locale.US:new Locale("bn","BD");
        tts.setLanguage(loc);
        try{
            Voice best=null; int bestScore=-1;
            if(tts.getVoices()!=null) for(Voice v:tts.getVoices()){
                if(v.getLocale()==null) continue;
                String lang=v.getLocale().getLanguage();
                if(!lang.equals(loc.getLanguage())) continue;
                String info=(v.getName()+" "+v.getFeatures()).toLowerCase(Locale.US);
                int score=0;
                if(info.contains("female")||info.contains("woman")) score+=4;
                if(v.getLocale().getCountry().equals(loc.getCountry())) score+=2;
                if(!v.isNetworkConnectionRequired()) score+=1;
                if(score>bestScore){bestScore=score;best=v;}
            }
            if(best!=null) tts.setVoice(best);
        }catch(Exception ignored){}
        String v=prefs.getString("live_voice","Kore");
        float pitch=1.12f,rate=0.98f; // warm female default (Kore/Aoede/Leda)
        if("Charon".equals(v)||"Fenrir".equals(v)||"Orus".equals(v)){pitch=0.8f;rate=1f;}
        else if("Puck".equals(v)){pitch=1.05f;rate=1.05f;}
        else if("Aoede".equals(v)){pitch=1.2f;}
        tts.setPitch(pitch); tts.setSpeechRate(rate);
    }
    private void resumeCallListening(){
        // Real Gemini Live call: mic is owned by GeminiLiveClient.
        // Never start chat voice dictation during a call.
    }
    // Speak streamed reply sentence-by-sentence for fast first audio.
    private void speakLiveStream(String full, boolean done){
        if (geminiLive != null) return; // Live audio comes from Gemini, not TTS
        if(full==null) full="";
        if(done) callReplyDone=true;
        String rest=full.substring(Math.min(callSpokenLen,full.length()));
        while(true){
            int cut=-1;
            for(int i=0;i<rest.length();i++){
                char c=rest.charAt(i);
                if((c=='\u0964'||c=='.'||c=='!'||c=='?'||c=='\n') && i>=8){cut=i+1;break;}
            }
            if(cut<0) break;
            String sentence=rest.substring(0,cut).trim();
            callSpokenLen+=cut; rest=rest.substring(cut);
            if(!sentence.isEmpty()) speakLiveChunk(sentence);
        }
        if(done){
            String tail=rest.trim();
            callSpokenLen=full.length();
            if(!tail.isEmpty()) speakLiveChunk(tail);
            else resumeCallListening();
        }
    }
    private void speakLive(final String text){ speakLiveStream(text,true); }
    private void speakLiveChunk(final String raw){
        if (geminiLive != null) return;
        final String clean=raw.replaceAll("[#*_`>]","").trim();
        if(clean.isEmpty()){ resumeCallListening(); return; }
        if(tts==null){ tts=new TextToSpeech(this,new TextToSpeech.OnInitListener(){
            public void onInit(int st){ttsReady=st==TextToSpeech.SUCCESS; if(ttsReady)speakLiveChunk(clean);}}); return; }
        if(!ttsReady){ mainHandler.postDelayed(new Runnable(){public void run(){
            if(liveCall) speakLiveChunk(clean);}},300); return; }
        applyWarmVoice();
        stopVoice(); // don't hear own voice
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            public void onStart(String id){}
            public void onDone(String id){runOnUiThread(new Runnable(){public void run(){
                callUtterPending=Math.max(0,callUtterPending-1);
                if(callReplyDone) resumeCallListening();}});}
            public void onError(String id){runOnUiThread(new Runnable(){public void run(){
                callUtterPending=Math.max(0,callUtterPending-1);
                if(callReplyDone) resumeCallListening();}});}
        });
        callUtterPending++;
        tts.speak(clean.length()>900?clean.substring(0,900):clean,
            TextToSpeech.QUEUE_ADD,null,"live-"+System.nanoTime());
    }

    private boolean tryFollowUpAction(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.isEmpty() || m.split("\\s+").length > 5) return false;
        boolean doWord = containsAny(m, "banao","banaw","বানাও","koro","করো",
                "korো","karo","dao","দাও","chalao","চালাও","chalu","চালু",
                "start","শুরু","make","create","generate","do it","ekhon","এখন","abhi","अभी","करो","बनाओ");
        if (!doWord) return false;
        // Specific request already: normal paths handle it.
        if (containsAny(m,"ছবি","ইমেজ","chobi","image","photo","picture","pdf","srt","tts","পিডিএফ",
                "youtube","github","গান","song","browser","ব্রাউজার")) return false;
        try {
            JSONArray h = history();
            for (int i = h.length() - 2; i >= 0 && i >= h.length() - 14; i--) {
                JSONObject turn = h.optJSONObject(i);
                if (turn == null || !"user".equals(turn.optString("role")))
                    continue;
                JSONArray parts = turn.optJSONArray("parts");
                if (parts == null) continue;
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject p = parts.optJSONObject(j);
                    if (p != null) sb.append(p.optString("text","")).append(' ');
                }
                String t = sb.toString().trim();
                String low = t.toLowerCase(Locale.US);
                if (t.isEmpty() || t.length() > 600) continue;
                // Skip earlier bare follow-ups themselves.
                if (t.split("\\s+").length <= 5 && !containsAny(low,
                        "ছবি","chobi","image","pdf","srt","tts","youtube",
                        "github","গান","file","ফাইল")) continue;
                boolean img = containsAny(low,"ছবি","chobi","chhobi","image",
                        "photo","picture","ফটো","ওয়ালপেপার","wallpaper",
                        "পোস্টার","poster","লোগো","logo","thumbnail");
                boolean file = containsAny(low,"pdf","পিডিএফ","srt","subtitle",
                        "সাবটাইটেল","tts","voiceover","ভয়েসওভার","mp3","wav",
                        "text file","টেক্সট ফাইল",".txt",".md",".csv",".json");
                boolean edit = containsAny(low,"edit","fix","ঠিক করুন","ঠিক করে",
                        "রেখে","rekhe","বদলাও","পরিবর্তন","thik koro")
                        && containsAny(low,"file","ফাইল","এটা","eta","আগের",
                        "ager","ওই","srt","pdf","txt","অংশ");
                boolean browse = findBrowserSite(low) != null
                        || containsAny(low,"browser","ব্রাউজার","search","সার্চ",
                        "login","লগইন","খোলো","kholo","গান","song","website");
                if (edit && lastGeneratedText() != null) {
                    String name = prefs.getString("last_gen_name","file.txt");
                    String out = extOf(name);
                    if ("wav".equals(out) || "mp3".equals(out)) out = "txt";
                    editFileWithAi(t, lastGeneratedText(), name, out);
                    return true;
                }
                if (img && tryGenerateImage(t)) return true;
                if (file && tryGenerateOrEditFile(t)) return true;
                if (browse && tryAutoBrowse(t)) return true;
                if (img || file || browse || edit) return false;
            }
            // Image discussed only in model text (e.g. suggestion/refusal).
            String subj = recentImageSubject();
            if (subj != null) return tryGenerateImage("ছবি বানিন: " + subj);
        } catch (Exception ignored) {}
        return false;
    }

    private boolean tryGenerateOrEditFile(final String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.isEmpty()) return false;
        boolean edit = containsAny(m, "edit", "fix", "ঠিক করুন", "ঠিক করে",
                "পরিবর্তন", "বদলাও", "বদলে", "রেখে", "rekhe", "keep", "change",
                "সংশোধন", "edit koro", "thik koro");
        boolean make = containsAny(m, "বানাও", "বানিয়ে", "তৈরি", "generate",
                "create", "make", "banaw", "banao", "convert", "রূপান্তর",
                "দাও", "dao", "চাই", "koro", "করো", "korো", "ekhon", "এখন");
        if (explicitImage(m) && !explicitPdf(m)) return false;
        String type = null;
        if (containsAny(m, "pdf", "পিডিএফ")) type = "pdf";
        else if (containsAny(m, "srt", "subtitle", "সাবটাইটেল", "সাব টাইটেল")) type = "srt";
        else if (containsAny(m, "tts", "text to speech", "voiceover", "voice over",
                "ভয়েসওভার", "অডিও বানিন", "audio banaw", "mp3", "wav",
                "কণ্ঠে পড়ো", "পড়ে শোনিন", "voice banaw")) type = "wav";
        else if (containsAny(m, ".txt", "text file", "টেক্সট ফাইল")) type = "txt";
        else if (containsAny(m, ".md", "markdown file")) type = "md";
        else if (containsAny(m, ".csv", "csv file")) type = "csv";
        else if (containsAny(m, ".json", "json file")) type = "json";

        final boolean hasPending = pendingFileText != null
                && !pendingFileText.trim().isEmpty();
        if (edit && (hasPending || lastGeneratedText() != null)
                && (hasPending || containsAny(m, "file", "ফাইল", "এটা", "eta",
                        "srt", "pdf", "txt", "আগের", "ager", "ওই", "oi"))) {
            final String original = hasPending ? pendingFileText : lastGeneratedText();
            final String origName = hasPending ? pendingFileName
                    : prefs.getString("last_gen_name", "file.txt");
            String outType = type != null ? type : extOf(origName);
            if ("wav".equals(outType) || "mp3".equals(outType)) outType = "txt";
            clearPendingFile();
            editFileWithAi(msg, original, origName, outType);
            return true;
        }
        if (edit && containsAny(m, "file", "ফাইল") && !hasPending
                && lastGeneratedText() == null) {
            addBubble("📎 আগে file-টা attach করুন (＋ বাটন), তারপর বলুন কোন অংশটা রেখে বাকিটা ঠিক করব।", false);
            return true;
        }
        if (type == null || !make) return false;
        // Content: attached file text wins; else text after ':' / quotes.
        final String attached = hasPending ? pendingFileText : null;
        final String attachedName = pendingFileName;
        clearPendingFile();
        generateFile(msg, type, attached, attachedName);
        return true;
    }

    private void clearPendingFile() {
        pendingFileText = null; pendingFileName = ""; pendingFileMime = "";
        if (attachLabel != null && pendingImage == null) attachLabel.setText(ui(""));
    }

    private String inlineContent(String msg) {
        int colon = msg.indexOf(':');
        if (colon >= 0 && msg.length() - colon > 25)
            return msg.substring(colon + 1).trim();
        int q1 = msg.indexOf('"'), q2 = msg.lastIndexOf('"');
        if (q1 >= 0 && q2 > q1 + 20) return msg.substring(q1 + 1, q2).trim();
        return null;
    }

    private void generateFile(final String msg, final String type,
                              final String attached, final String attachedName) {
        final String histKey = historyKey();
        final TextView typing = addBubble("🛠️ " + type.toUpperCase(Locale.US)
                + " বানাচ্ছি… 0%", false);
        animatePercent(typing, "🛠️ " + type.toUpperCase(Locale.US) + " বানাচ্ছি…");
        setHeaderStatus("🛠️ File বানাচ্ছে…", true);
        new Thread(new Runnable() { public void run() {
            try {
                String content = attached != null ? attached : inlineContent(msg);
                boolean direct = content != null && content.trim().length() > 25;
                if (!direct) {
                    String what = "pdf".equals(type)
                        ? "Write the complete document content (title on first line, then headings and paragraphs, plain text, no markdown tables, no code fence)."
                        : "srt".equals(type)
                        ? "Write only the narration/subtitle lines, one short line per subtitle cue, no numbering, no timestamps, no explanation."
                        : "wav".equals(type)
                        ? "Write only the exact spoken script text, natural for voiceover, no headings, no explanation."
                        : "Write only the complete file content, no explanation, no code fence.";
                    content = new GeminiClient(prefs.getString("gemini_model", "auto"),
                            prefs.getString("last_working_model", ""))
                        .generateText("User request: " + msg + "\n" + what
                            + " Use the user's language (Bengali if they wrote Bengali).",
                            "You generate file content inside ChatM Social. Output only the content.");
                }
                final String finalContent = content.trim();
                if ("wav".equals(type)) {
                    runOnUiThread(new Runnable() { public void run() {
                        if (chatList != null && typing.getParent() == chatList)
                            chatList.removeView(typing);
                        synthesizeTts(finalContent, histKey);
                    }});
                    return;
                }
                File f = writeGeneratedFile(type, finalContent, msg);
                rememberGenerated(f, finalContent);
                showGeneratedFile(f, type, histKey, typing,
                        "✅ " + type.toUpperCase(Locale.US) + " তৈরি — raw file, Download করুন");
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    typing.setText(ui("❌ File বানানো গেল না: " + e.getMessage()));
                    setHeaderStatus("File হয়নি", false);
                }});
            }
        }}).start();
    }

    private void editFileWithAi(final String msg, final String original,
                                final String origName, final String outType) {
        final String histKey = historyKey();
        final TextView typing = addBubble("✏️ File edit করছি… 0%", false);
        animatePercent(typing, "✏️ File edit করছি…");
        setHeaderStatus("✏️ File edit হচ্ছে…", true);
        new Thread(new Runnable() { public void run() {
            try {
                String capped = original.length() > 60000
                        ? original.substring(0, 60000) : original;
                String edited = new GeminiClient(prefs.getString("gemini_model", "auto"),
                        prefs.getString("last_working_model", ""))
                    .generateText("Edit this file (" + origName + ").\n"
                        + "USER INSTRUCTION: " + msg + "\n"
                        + "RULES: Keep the part the user said to keep EXACTLY "
                        + "unchanged (word for word; for SRT keep its timing too). "
                        + "Fix/improve only the rest as instructed. Preserve the "
                        + "file format. Return ONLY the complete corrected file "
                        + "content — no explanation, no code fence.\n\n"
                        + "----- ORIGINAL FILE -----\n" + capped,
                        "You are a precise file editor. Output only the full corrected file.");
                edited = stripCodeFence(edited);
                File f = writeGeneratedFile(outType, edited, msg);
                rememberGenerated(f, edited);
                showGeneratedFile(f, outType, histKey, typing,
                        "✏️ Edit হয়েছে — রাখা অংশ হুবহু আছে, বাকিটা ঠিক করা। Raw file Download করুন");
            } catch (final Exception e) {
                runOnUiThread(new Runnable() { public void run() {
                    typing.setText(ui("❌ Edit হয়নি: " + e.getMessage()));
                    setHeaderStatus("Edit হয়নি", false);
                }});
            }
        }}).start();
    }

    private String stripCodeFence(String t) {
        String s = t.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl > 0) s = s.substring(nl + 1);
            if (s.endsWith("```")) s = s.substring(0, s.length() - 3);
        }
        return s.trim();
    }

    private File writeGeneratedFile(String type, String content, String msg)
            throws Exception {
        String name = "ChatM-" + type + "-" + System.currentTimeMillis() + "." + type;
        File f = new File(genDir(), name);
        if ("pdf".equals(type)) {
            writePdf(f, content);
        } else if ("srt".equals(type)) {
            String srt = content.contains("-->") ? content : makeSrt(content, msg);
            FileOutputStream out = new FileOutputStream(f);
            out.write(srt.getBytes("UTF-8")); out.close();
        } else {
            FileOutputStream out = new FileOutputStream(f);
            out.write(content.getBytes("UTF-8")); out.close();
        }
        return f;
    }

    private String makeSrt(String script, String msg) {
        java.util.List<String> cues = new ArrayList<String>();
        for (String line : script.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            // Split long lines into sentence cues.
            for (String part : t.split("(?<=[।.!?])\\s+")) {
                String c = part.trim();
                while (c.length() > 90) {
                    int cut = c.lastIndexOf(' ', 90);
                    if (cut < 30) cut = 90;
                    cues.add(c.substring(0, cut).trim());
                    c = c.substring(cut).trim();
                }
                if (!c.isEmpty()) cues.add(c);
            }
        }
        if (cues.isEmpty()) cues.add(script.trim());
        double totalSec = 0;
        java.util.regex.Matcher mm = java.util.regex.Pattern
                .compile("(\\d+)\\s*(second|sec|সেকেন্ড)").matcher(
                        msg.toLowerCase(Locale.US));
        if (mm.find()) totalSec = Integer.parseInt(mm.group(1));
        mm = java.util.regex.Pattern.compile("(\\d+)\\s*(minute|min|মিনিট)")
                .matcher(msg.toLowerCase(Locale.US));
        if (mm.find()) totalSec = Integer.parseInt(mm.group(1)) * 60;
        StringBuilder sb = new StringBuilder();
        double t = 0;
        for (int i = 0; i < cues.size(); i++) {
            String cue = cues.get(i);
            double dur = totalSec > 0 ? totalSec / cues.size()
                    : Math.max(1.6, Math.min(6.0, cue.length() / 14.0));
            sb.append(i + 1).append('\n')
              .append(srtTime(t)).append(" --> ").append(srtTime(t + dur))
              .append('\n').append(cue).append("\n\n");
            t += dur;
        }
        return sb.toString();
    }

    private String srtTime(double sec) {
        long ms = Math.round(sec * 1000);
        return String.format(Locale.US, "%02d:%02d:%02d,%03d",
                ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60, ms % 1000);
    }

    private void writePdf(File f, String content) throws Exception {
        PdfDocument doc = new PdfDocument();
        int pageW = 595, pageH = 842, margin = 48;
        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setTextSize(19); titlePaint.setFakeBoldText(true);
        titlePaint.setColor(Color.BLACK);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(13); paint.setColor(Color.BLACK);
        String[] paras = content.split("\n");
        PdfDocument.Page page = null;
        Canvas canvas = null;
        float y = 0; int pageNo = 0;
        for (int pi = 0; pi < paras.length; pi++) {
            String para = paras[pi].trim();
            Paint use = (pi == 0 && para.length() < 90) ? titlePaint : paint;
            float lineH = use.getTextSize() * 1.55f;
            java.util.List<String> lines = new ArrayList<String>();
            if (para.isEmpty()) lines.add("");
            else {
                String rest = para;
                while (!rest.isEmpty()) {
                    int n = use.breakText(rest, true, pageW - margin * 2, null);
                    if (n <= 0) n = 1;
                    int cut = n;
                    if (n < rest.length()) {
                        int sp = rest.lastIndexOf(' ', n);
                        if (sp > n / 2) cut = sp;
                    }
                    lines.add(rest.substring(0, cut).trim());
                    rest = rest.substring(cut).trim();
                }
            }
            for (String line : lines) {
                if (page == null || y + lineH > pageH - margin) {
                    if (page != null) {
                        paint.setTextSize(10);
                        canvas.drawText(String.valueOf(pageNo),
                                pageW / 2f, pageH - 28, paint);
                        paint.setTextSize(13);
                        doc.finishPage(page);
                    }
                    pageNo++;
                    page = doc.startPage(new PdfDocument.PageInfo.Builder(
                            pageW, pageH, pageNo).create());
                    canvas = page.getCanvas();
                    canvas.drawColor(Color.WHITE);
                    y = margin + lineH;
                }
                if (!line.isEmpty()) canvas.drawText(line, margin, y, use);
                y += lineH;
            }
            y += lineH * 0.35f;
        }
        if (page != null) {
            paint.setTextSize(10);
            canvas.drawText(String.valueOf(pageNo), pageW / 2f, pageH - 28, paint);
            doc.finishPage(page);
        }
        FileOutputStream out = new FileOutputStream(f);
        doc.writeTo(out); out.close(); doc.close();
    }

    // Android TTS -> raw .wav file (synthesizeToFile), downloadable.
    private void synthesizeTts(final String text, final String histKey) {
        final TextView typing = addBubble("🔊 Voice বানাচ্ছি (TTS)… 0%", false);
        animatePercent(typing, "🔊 Voice বানাচ্ছি (TTS)…");
        setHeaderStatus("🔊 TTS হচ্ছে…", true);
        if (tts == null) {
            queuedTtsText = text; queuedTtsHistKey = histKey;
            tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
                public void onInit(int status) {
                    ttsReady = status == TextToSpeech.SUCCESS;
                    if (ttsReady && queuedTtsText != null) {
                        String t = queuedTtsText, h = queuedTtsHistKey;
                        queuedTtsText = null;
                        runTts(t, h, typing);
                    } else if (!ttsReady) {
                        typing.setText(ui("❌ এই ফোনে TTS engine নেই — voice file বানানো গেল না। Script-টা TXT হিসেবে বানিয়ে দিতে বলুন।"));
                        setHeaderStatus("TTS নেই", false);
                    }
                }
            });
        } else if (ttsReady) {
            runTts(text, histKey, typing);
        } else {
            typing.setText(ui("❌ TTS ready নয়, আবার চেষ্টা করুন।"));
        }
    }

    private void runTts(final String text, final String histKey,
                        final TextView typing) {
        Locale loc = text.matches("(?s).*[\\u0980-\\u09FF].*")
                ? new Locale("bn", "BD")
                : text.matches("(?s).*[\\u0900-\\u097F].*")
                ? new Locale("hi", "IN") : Locale.US;
        int avail = tts.setLanguage(loc);
        if (avail == TextToSpeech.LANG_MISSING_DATA
                || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
            int alt = tts.setLanguage(new Locale("bn", "IN"));
            if (alt == TextToSpeech.LANG_MISSING_DATA
                    || alt == TextToSpeech.LANG_NOT_SUPPORTED) {
                typing.setText(ui("❌ এই ফোনে " + loc.getDisplayLanguage()
                        + " voice নেই — Settings > Text-to-speech থেকে voice download করুন, তারপর আবার বলুন।"));
                setHeaderStatus("Voice নেই", false);
                return;
            }
        }
        final File f = new File(genDir(),
                "ChatM-tts-" + System.currentTimeMillis() + ".wav");
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            public void onStart(String id) {}
            public void onDone(String id) {
                rememberGenerated(f, text);
                showGeneratedFile(f, "wav", histKey, typing,
                        "🔊 Voice তৈরি — raw WAV file, Download করুন");
            }
            public void onError(String id) {
                runOnUiThread(new Runnable() { public void run() {
                    typing.setText(ui("❌ Voice file বানানো গেল না।"));
                    setHeaderStatus("TTS হয়নি", false);
                }});
            }
        });
        int r = tts.synthesizeToFile(text, null, f, "chatm-tts");
        if (r != TextToSpeech.SUCCESS) {
            typing.setText(ui("❌ Voice file বানানো গেল না।"));
            setHeaderStatus("TTS হয়নি", false);
        }
    }

    private void showGeneratedFile(final File f, final String type,
                                   final String histKey, final TextView typing,
                                   final String caption) {
        runOnUiThread(new Runnable() { public void run() {
            if (chatList != null && typing != null
                    && typing.getParent() == chatList) chatList.removeView(typing);
            if (histKey.equals(historyKey())) addFileBubble(f, caption);
            setHeaderStatus("✅ File তৈরি", false);
            appendModelHistory(histKey, "[[chatm-file:" + f.getName() + "|"
                    + mimeForExt(type) + "]] " + caption);
        }});
    }

    private String fileIcon(String ext) {
        if ("pdf".equals(ext)) return "📕";
        if ("srt".equals(ext)) return "🎬";
        if ("wav".equals(ext) || "mp3".equals(ext)) return "🔊";
        if ("jpg".equals(ext) || "png".equals(ext)) return "🖼️";
        return "📄";
    }

    private void addFileBubble(final File f, final String caption) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColors(new int[]{0xFF2E2160, 0xFF262052});
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0xFF6D5BD0);
        box.setBackground(bg);
        String ext = extOf(f.getName());
        long kb = Math.max(1, f.length() / 1024);
        box.addView(text(fileIcon(ext) + "  " + f.getName(), 15, LIGHT_TEXT, true));
        box.addView(text(caption + "\n" + ext.toUpperCase(Locale.US)
                + " · " + kb + " KB · raw file", 13, 0xFFB8B2D9, false));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button dl = compactButton(primaryButton("⬇️ Download"));
        dl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { downloadRawFile(f); }});
        Button open = compactButton(lightButton("▶ Open", LIGHT_TEXT));
        open.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openRawFile(f, false); }});
        Button sh = compactButton(lightButton("↗ Share", LIGHT_TEXT));
        sh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openRawFile(f, true); }});
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bp.setMargins(dp(3), dp(8), dp(3), 0);
        row.addView(dl, bp); row.addView(open, bp); row.addView(sh, bp);
        box.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.86),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.START;
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        box.setLayoutParams(lp);
        if (chatList != null) chatList.addView(box);
        scrollChatToBottom();
    }

    /** Raw bytes -> Downloads/ChatM (no recompression/conversion). */
    private void downloadRawFile(final File f) {
        new Thread(new Runnable() { public void run() {
            boolean ok = false;
            try {
                byte[] bytes = new byte[(int) f.length()];
                FileInputStream in = new FileInputStream(f);
                int off = 0, n;
                while ((n = in.read(bytes, off, bytes.length - off)) > 0) off += n;
                in.close();
                String mime = mimeForExt(extOf(f.getName()));
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, f.getName());
                    cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/ChatM");
                    cv.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        OutputStream out = getContentResolver().openOutputStream(uri);
                        out.write(bytes); out.close();
                        cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0);
                        getContentResolver().update(uri, cv, null, null);
                        ok = true;
                    }
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), "ChatM");
                    if (!dir.exists()) dir.mkdirs();
                    FileOutputStream out = new FileOutputStream(new File(dir, f.getName()));
                    out.write(bytes); out.close();
                    ok = true;
                }
            } catch (Exception ignored) {}
            final boolean done = ok;
            runOnUiThread(new Runnable() { public void run() {
                Toast.makeText(MainActivity.this,ui( done
                        ? "✅ Download হয়েছে (Downloads/ChatM/" + f.getName() + ")"
                        : "❌ Download হয়নি, আবার চেষ্টা করুন"),
                        Toast.LENGTH_LONG).show();
            }});
        }}).start();
    }

    private void openRawFile(File f, boolean share) {
        try {
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    this, "com.rifat.chatmsocial.fileprovider", f);
            Intent intent = new Intent(share ? Intent.ACTION_SEND
                    : Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mimeForExt(extOf(f.getName())));
            if (share) intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent,
                    share ? "File share করুন" : "File খুলুন"));
        } catch (Exception e) {
            Toast.makeText(this,ui( "❌ এই file খোলার app পাওয়া গেল না — Download করে নিন"),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void pickChatFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*"); // all file types, no menu
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQ_CHAT_FILE);
    }


    /** Crude text extraction from simple PDFs (Flate streams + Tj/TJ). */
    private String extractPdfText(byte[] bytes) {
        try {
            String raw = new String(bytes, "ISO-8859-1");
            StringBuilder out = new StringBuilder();
            int idx = 0;
            while (true) {
                int st = raw.indexOf("stream", idx);
                if (st < 0) break;
                int dataStart = st + 6;
                if (dataStart < raw.length() && raw.charAt(dataStart) == '\r') dataStart++;
                if (dataStart < raw.length() && raw.charAt(dataStart) == '\n') dataStart++;
                int en = raw.indexOf("endstream", dataStart);
                if (en < 0) break;
                byte[] chunk = new byte[en - dataStart];
                System.arraycopy(bytes, dataStart, chunk, 0, chunk.length);
                String content = null;
                try {
                    java.util.zip.Inflater inf = new java.util.zip.Inflater();
                    inf.setInput(chunk);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = inf.inflate(buf)) > 0) bos.write(buf, 0, n);
                    inf.end();
                    content = new String(bos.toByteArray(), "ISO-8859-1");
                } catch (Exception e) {
                    content = new String(chunk, "ISO-8859-1");
                }
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\\((?:\\\\.|[^\\\\()])*\\)\\s*Tj")
                        .matcher(content);
                while (m.find()) {
                    String t = m.group();
                    out.append(t.substring(1, t.lastIndexOf(')'))
                            .replace("\\(", "(").replace("\\)", ")")
                            .replace("\\\\", "\\")).append(' ');
                }
                idx = en + 9;
            }
            return out.toString().trim();
        } catch (Exception e) { return ""; }
    }

    /** Subject from recent image discussion, for "ekhon banao" follow-ups. */
    private String recentImageSubject() {
        try {
            JSONArray h = history();
            // Last entry is the current message; scan earlier turns.
            for (int i = h.length() - 2; i >= 0 && i >= h.length() - 12; i--) {
                JSONObject turn = h.optJSONObject(i);
                if (turn == null) continue;
                JSONArray parts = turn.optJSONArray("parts");
                if (parts == null) continue;
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject p = parts.optJSONObject(j);
                    if (p != null) sb.append(p.optString("text", "")).append(' ');
                }
                String t = sb.toString().trim();
                String low = t.toLowerCase(Locale.US);
                if (low.isEmpty()) continue;
                boolean img = containsAny(low, "ছবি","chobi","image","photo",
                        "picture","ফটো","পেইন্টিং","drawing","ওয়ালপেপার","wallpaper");
                if (!img) {
                    // A nearer non-image generation topic wins: not image.
                    if (containsAny(low,"pdf","srt","tts","পিডিএফ")) return null;
                    continue;
                }
                java.util.regex.Matcher cm = java.util.regex.Pattern
                        .compile("(?:ছবি বানিন|chobi banao|image)[:：]\\s*([^\\n।.!?]+)")
                        .matcher(low);
                if (cm.find()) {
                    String s = cleanImagePrompt(cm.group(1));
                    if (!s.isEmpty()) return s;
                }
                String cleaned = cleanImagePrompt(t);
                // Refusal/discussion text is long; pull known subject out.
                String[][] subj = {{"পাখি","পাখি"},{"bird","bird"},
                    {"বিড়াল","বিড়াল"},{"cat","cat"},{"কুকুর","কুকুর"},
                    {"ফুল","ফুল"},{"প্রজাপতি","প্রজাপতি"},{"রকেট","রকেট"},
                    {"নদী","নদী"},{"পাহাড়","পাহাড়"},{"গ্রাম","গ্রাম"}};
                if (cleaned.length() > 60) {
                    for (String[] s : subj) if (low.contains(s[0])) return s[1];
                    continue;
                }
                if (!cleaned.isEmpty()) return cleaned;
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** "ছবি বানিন ..." -> server FLUX image, chat-এই দেখায়। */
    private boolean tryGenerateImage(final String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.isEmpty() || m.length() > 500) return false;
        if (containsAny(m,"কিভাবে","কীভাবে","how to","how do","কেন ","why ","कैसे","क्यों")) return false;
        // Posting an existing image is not generation.
        if (containsAny(m,"post koro","post karo","publish","পোস্ট করুন","পোস্ট করে","upload koro","আপলোড করুন")
                && !containsAny(m,"বানাও","বানিয়ে","তৈরি","generate","create","আঁকো")) return false;
        boolean imageWord = containsAny(m, "ছবি","ইমেজ","chobi","chhobi","image","photo","picture","ফটো","পিকচার","drawing","painting","পেইন্টিং","আঁকা","ওয়ালপেপার","wallpaper","পোস্টার","poster","লোগো","logo","থাম্বনেইল","thumbnail","tasveer","तस्वीर","ফটোগ্রাফ","illustration","artwork","স্কেচ","sketch");
        boolean makeWord = containsAny(m, "বানাও","বানিয়ে","বানান","বানাতে","তৈরি","তৈরী","আঁকো","আঁকতে","এঁকে","জেনারেট","generate","create","make","draw","paint","দাও","চাই","দেখাও","লাগবে","দরকার","করে দিন","banao","banaw","baniye","banate","dao","chai","dekhao","lagbe","बनाओ","बनाकर","दिखाओ","चाहिए","तैयार");
        boolean drawOnly = containsAny(m,"আঁকো","আঁকতে","এঁকে দিন","draw ","draw a","draw an","paint ");
        boolean bareImage = imageWord && m.split("\\s+").length <= 6
                && !containsAny(m,"দেখেছ","দেখছ","কি ","কী ","?","ভালো","খারাপ");
        // Follow-up like "ekhon banao" / "এখন বানিন" after an image
        // discussion: generate the discussed subject, never ask to repeat.
        String followSubject = null;
        if (!imageWord && makeWord && m.split("\\s+").length <= 5
                && !containsAny(m,"pdf","srt","tts","পিডিএফ","ভিডিও","video","গান","song")) {
            followSubject = recentImageSubject();
        }
        if (!((imageWord && makeWord) || drawOnly || bareImage
                || followSubject != null)) return false;
        String prompt = followSubject != null ? followSubject
                : cleanImagePrompt(msg);
        if (prompt.isEmpty() || prompt.equals(":") ) prompt = "beautiful picture";
        final String finalPrompt = prompt;
        final TextView typing = addBubble("🎨 ছবি বানাচ্ছি… 0%", false);
        animatePercent(typing, "🎨 ছবি বানাচ্ছি…");
        setHeaderStatus("🎨 Cloudflare ছবি বানাচ্ছে…", true);
        final String histKey = historyKey();
        new Thread(new Runnable() {
            public void run() {
                try {
                    String fluxPrompt;
                    try {
                        fluxPrompt = new GeminiClient(prefs.getString("gemini_model","auto"),
                                prefs.getString("last_working_model",""))
                            .generateText("Convert this image request subject into ONE detailed English image-generation prompt. Preserve the EXACT subject, count, colors, place and action the user asked for; do not change or replace the subject. Add only photographic detail (lighting, background, sharpness). Output only the prompt, no explanation. Subject: " + finalPrompt,
                                "You write precise English prompts for an image model.");
                        fluxPrompt = stripCodeFence(fluxPrompt);
                        if (fluxPrompt.length() < 8 || fluxPrompt.length() > 900)
                            fluxPrompt = enhanceImagePrompt(finalPrompt);
                    } catch (Exception te) { fluxPrompt = enhanceImagePrompt(finalPrompt); }
                    final byte[] bytes = GeminiClient.generateImage(fluxPrompt);
                    final String savedName = saveGeneratedImage(bytes);
                    final Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bmp == null) throw new Exception("ছবি পড়া গেল না");
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (chatList != null && typing.getParent() == chatList) {
                                chatList.removeView(typing);
                            }
                            addImageBubble(bmp, "🎨 " + finalPrompt,
                                    new File(new File(getFilesDir(), "gen-images"), savedName));
                            setHeaderStatus("☁️ Cloudflare ছবি তৈরি", false);
                            try {
                                JSONObject modelTurn = new JSONObject();
                                modelTurn.put("role", "model");
                                JSONArray parts = new JSONArray();
                                parts.put(new JSONObject().put("text",
                                        "[[chatm-img:" + savedName + "]] 🎨 " + finalPrompt));
                                modelTurn.put("parts", parts);
                                historyFor(histKey).put(modelTurn);
                                saveConversations();
                            } catch (Exception ignored) {}
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            typing.setText(ui("❌ ছবি বানানো গেল না: " + e.getMessage()));
                            setHeaderStatus("ছবি হয়নি", false);
                        }
                    });
                }
            }
        }).start();
        return true;
    }

    private String cleanImagePrompt(String msg) {
        String q = " " + msg.replace(':', ' ').replace('：', ' ') + " ";
        String[] strip = {"ছবি","image","photo","picture","ফটো","পিকচার","বানাও",
            "বানিয়ে দিন","বানিয়ে","তৈরি করুন","তৈরি","আঁকো","এঁকে দিন","draw",
            "generate","create","make","chobi","chhobi","banao","banaw","জেনারেট","দেখাও","লাগবে","একটা","একটি","আমাকে","আমার জন্য","please",
            "করে দিন","করো","দাও","চাই","of","a","an","the","ইমেজ","pdf","পিডিএফ","এর","র","টা","টি","খানা","খানি","একখানা","সুন্দর করে","ভালো করে"};
        for (String w : strip) {
            q = q.replaceAll("(?i)(^|\\s)" + java.util.regex.Pattern.quote(w)
                    + "(?=\\s|$|[।,.!?])", " ");
        }
        return q.replaceAll("[।,.!?]+", " ").replaceAll("\\s+", " ").trim();
    }

    private String enhanceImagePrompt(String prompt) {
        String q = prompt;
        String[][] map = {{"পাখির","bird"},{"পাখি","bird"},{"বিড়াল","cat"},{"কুকুর","dog"},{"ফুল","flower"},
            {"গাছ","tree"},{"নদী","river"},{"পাহাড়","mountain"},{"সমুদ্র","sea"},{"আকাশ","sky"},
            {"চাঁদ","moon"},{"সূর্য","sun"},{"মহাকাশ","space"},{"রকেট","rocket"},{"গ্রাম","village"},
            {"শহর","city"},{"বৃষ্টি","rain"},{"প্রজাপতি","butterfly"},{"মাছ","fish"},{"ঘোড়া","horse"},
            {"হাতি","elephant"},{"বাঘ","tiger"},{"সিংহ","lion"},{"মানুষ","person"},{"মেয়ে","girl"},
            {"ছেলে","boy"},{"বাচ্চা","child"},{"ঘর","house"},{"বাড়ি","house"},{"গাড়ি","car"},{"লাল","red"},{"নীল","blue"},{"সবুজ","green"},
            {"হলুদ","yellow"},{"সাদা","white"},{"কালো","black"},{"গোলাপি","pink"},{"কমলা","orange"},
            {"বেগুনি","purple"},{"সোনালি","golden"},{"রঙিন","colorful"},{"সুন্দর","beautiful"},{"ছোট","small"},
            {"বড়","big"},{"বনের","forest"},{"বন","forest"},{"জঙ্গল","jungle"},{"মাঠ","field"},{"ক্ষেত","field"},
            {"পুকুর","pond"},{"নদীর","river"},{"পাহাড়ের","mountain"},{"আকাশে","in the sky"},{"উড়ছে","flying"},
            {"উড়ন্ত","flying"},{"বসে","sitting"},{"দাঁড়িয়ে","standing"},{"দৌড়াচ্ছে","running"},{"খেলছে","playing"},
            {"হাসছে","smiling"},{"গোলাপ","rose"},{"সূর্যমুখী","sunflower"},{"পদ্ম","lotus"},{"আম","mango"},
            {"কলা","banana"},{"আপেল","apple"},{"ময়ূর","peacock"},{"পেঁচা","owl"},{"ঈগল","eagle"},
            {"হরিণ","deer"},{"খরগোশ","rabbit"},{"প্রজাপতির","butterfly"},{"বিড়ালের","cat"},{"কুকুরের","dog"},
            {"মানুষের","person"},{"মেয়ের","girl"},{"ছেলের","boy"},{"গ্রামের","village"},{"শহরের","city"},
            {"সমুদ্রের","sea"},{"সৈকত","beach"},{"ঝরনা","waterfall"},{"বরফ","snow"},{"মেঘ","clouds"},
            {"তারা","stars"},{"জোছনা","moonlight"},{"সূর্যাস্ত","sunset"},{"সূর্যোদয়","sunrise"}};
        for (String[] e : map) q = q.replace(e[0], e[1]);
        return q + ", detailed, beautiful, high quality, sharp focus";
    }

    private String saveGeneratedImage(byte[] bytes) {
        try {
            File dir = new File(getFilesDir(), "gen-images");
            if (!dir.exists()) dir.mkdirs();
            String name = "chatm-" + System.currentTimeMillis() + ".jpg";
            FileOutputStream out = new FileOutputStream(new File(dir, name));
            out.write(bytes); out.close();
            return name;
        } catch (Exception e) { return ""; }
    }

    private byte[] bitmapBytes(Bitmap bmp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out);
        return out.toByteArray();
    }

    private void downloadImage(final Bitmap bmp) {
        new Thread(new Runnable() { public void run() {
            String name = "ChatM-" + System.currentTimeMillis() + ".jpg";
            boolean ok = false;
            try {
                byte[] bytes = bitmapBytes(bmp);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ChatM");
                    cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        OutputStream out = getContentResolver().openOutputStream(uri);
                        out.write(bytes); out.close();
                        cv.clear(); cv.put(MediaStore.Images.Media.IS_PENDING, 0);
                        getContentResolver().update(uri, cv, null, null);
                        ok = true;
                    }
                } else {
                    File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(
                            android.os.Environment.DIRECTORY_PICTURES), "ChatM");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, name);
                    FileOutputStream out = new FileOutputStream(f);
                    out.write(bytes); out.close();
                    Intent scan = new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE);
                    scan.setData(Uri.fromFile(f)); sendBroadcast(scan);
                    ok = true;
                }
            } catch (Exception ignored) {}
            final boolean done = ok;
            runOnUiThread(new Runnable() { public void run() {
                Toast.makeText(MainActivity.this,ui( done
                        ? "✅ Gallery-তে save হয়েছে (Pictures/ChatM)"
                        : "❌ Save হয়নি, আবার চেষ্টা করুন"), Toast.LENGTH_LONG).show();
            }});
        }}).start();
    }

    private void shareImage(Bitmap bmp) {
        try {
            File dir = new File(getCacheDir(), "shared");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "chatm-" + System.currentTimeMillis() + ".jpg");
            FileOutputStream out = new FileOutputStream(f);
            out.write(bitmapBytes(bmp)); out.close();
            Uri uri = androidx.core.content.FileProvider.getUriForFile(
                    this, "com.rifat.chatmsocial.fileprovider", f);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("image/jpeg");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "ছবি share করুন"));
        } catch (Exception e) {
            Toast.makeText(this,ui( "❌ Share হয়নি"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showImageOptions(final Bitmap bmp) {
        new AlertDialog.Builder(this)
                .setTitle("ছবি")
                .setItems(new CharSequence[]{"⬇️ Download (Gallery-তে save)", "↗ Share"},
                        new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) downloadImage(bmp); else shareImage(bmp);
                            }
                        }).show();
    }

    private void showImageFullscreen(final Bitmap bmp, String caption) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFF120A2E);
        box.setPadding(dp(10), dp(10), dp(10), dp(10));
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(true);
        box.addView(iv);
        TextView cap = text(caption, 13, HINT_TEXT, false);
        cap.setPadding(dp(4), dp(8), dp(4), dp(8));
        box.addView(cap);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button dl = compactButton(primaryButton("⬇️ Download"));
        dl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { downloadImage(bmp); }});
        Button sh = compactButton(lightButton("↗ Share", LIGHT_TEXT));
        sh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { shareImage(bmp); }});
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(dl, bp); row.addView(sh, bp);
        box.addView(row);
        ScrollView sv = new ScrollView(this); sv.addView(box);
        new AlertDialog.Builder(this).setView(sv).show();
    }

    private void addImageBubble(Bitmap bmp, String caption) {
        addImageBubble(bmp, caption, null);
    }
    private void addImageBubble(final Bitmap bmp, final String caption,
                                final File rawFile) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_COLOR);
        bg.setCornerRadius(dp(18));
        box.setBackground(bg);
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.82);
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setAdjustViewBounds(true);
        iv.setLayoutParams(new LinearLayout.LayoutParams(maxW - dp(16),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        iv.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showImageFullscreen(bmp, caption); }});
        iv.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { showImageOptions(bmp); return true; }});
        box.addView(iv);
        TextView cap = text(caption, 13, HINT_TEXT, false);
        cap.setPadding(dp(4), dp(6), dp(4), dp(2));
        box.addView(cap);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button dl = compactButton(primaryButton("⬇️ Download"));
        dl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (rawFile != null && rawFile.exists()) downloadRawFile(rawFile);
                else downloadImage(bmp);
            }});
        Button sh = compactButton(lightButton("↗ Share", LIGHT_TEXT));
        sh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (rawFile != null && rawFile.exists()) openRawFile(rawFile, true);
                else shareImage(bmp);
            }});
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bp.setMargins(dp(3), dp(4), dp(3), 0);
        row.addView(dl, bp); row.addView(sh, bp);
        box.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.START;
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        box.setLayoutParams(lp);
        if (chatList != null) chatList.addView(box);
        scrollChatToBottom();
    }

    /** Instant deterministic browser action (v4.7): one-line commands in
     *  Bengali / Roman Bengali / English / Hindi open the browser and act
     *  immediately — no Gemini round-trip, no "thinking" chat first.
     *  Search only searches; play plays the first result; login opens the
     *  login page, tries, and reports what only the user can do
     *  (password / OTP / CAPTCHA are never typed by the app). */
    private static final String[][] BROWSER_SITES = {
        {"YouTube","youtube|ইউটিউব|youtu.be|यूट्यूब","https://www.youtube.com/",
         "https://www.youtube.com/results?search_query=","https://accounts.google.com/ServiceLogin?service=youtube"},
        {"GitHub","github|git hub|গিটহাব|गिटहब","https://github.com/",
         "https://github.com/search?q=","https://github.com/login"},
        {"Facebook","facebook|ফেসবুক|फेसबुक|fb","https://www.facebook.com/",
         "https://www.facebook.com/search/top?q=","https://www.facebook.com/login"},
        {"Messenger","messenger|মেসেঞ্জার","https://www.messenger.com/","","https://www.messenger.com/"},
        {"Instagram","instagram|ইনস্টাগ্রাম|insta","https://www.instagram.com/",
         "https://www.instagram.com/explore/search/keyword/?q=","https://www.instagram.com/accounts/login/"},
        {"TikTok","tiktok|টিকটক","https://www.tiktok.com/",
         "https://www.tiktok.com/search?q=","https://www.tiktok.com/login"},
        {"X","twitter|টুইটার","https://x.com/","https://x.com/search?q=","https://x.com/i/flow/login"},
        {"Telegram","telegram|টেলিগ্রাম","https://web.telegram.org/","","https://web.telegram.org/"},
        {"WhatsApp","whatsapp|whats app|হোয়াটসঅ্যাপ","https://web.whatsapp.com/","","https://web.whatsapp.com/"},
        {"Gmail","gmail|জিমেইল","https://mail.google.com/",
         "https://mail.google.com/mail/u/0/#search/","https://accounts.google.com/"},
        {"Google","google|গুগল|गूगल","https://www.google.com/",
         "https://www.google.com/search?q=","https://accounts.google.com/"},
        {"ChatGPT","chatgpt|chat gpt|চ্যাটজিপিটি","https://chatgpt.com/",
         "https://chatgpt.com/?q=","https://chatgpt.com/auth/login"},
        {"Claude","claude|ক্লড","https://claude.ai/","","https://claude.ai/login"},
        {"Gemini","gemini|জেমিনি","https://gemini.google.com/","","https://accounts.google.com/"},
        {"Cloudflare","cloudflare|ক্লাউডফ্লেয়ার","https://dash.cloudflare.com/","","https://dash.cloudflare.com/login"},
        {"AdMob","admob","https://admob.google.com/","","https://admob.google.com/"},
        {"Play Store","play store|প্লে স্টোর","https://play.google.com/store",
         "https://play.google.com/store/search?q=","https://accounts.google.com/"},
        {"Wikipedia","wikipedia|উইকিপিডিয়া","https://bn.wikipedia.org/",
         "https://bn.wikipedia.org/w/index.php?search=","https://bn.wikipedia.org/wiki/Special:UserLogin"},
        {"Daraz","daraz|দারাজ","https://www.daraz.com.bd/",
         "https://www.daraz.com.bd/catalog/?q=","https://member.daraz.com.bd/user/login"},
        {"Amazon","amazon|অ্যামাজন","https://www.amazon.com/",
         "https://www.amazon.com/s?k=","https://www.amazon.com/ap/signin"},
        {"Spotify","spotify","https://open.spotify.com/",
         "https://open.spotify.com/search/","https://accounts.spotify.com/login"},
        {"Netflix","netflix","https://www.netflix.com/",
         "https://www.netflix.com/search?q=","https://www.netflix.com/login"},
    };

    private String[] findBrowserSite(String m) {
        for (String[] site : BROWSER_SITES) {
            for (String alias : site[1].split("\\|")) {
                if (m.contains(alias)) return site;
            }
        }
        if (m.matches(".*(^|\\s)x(\\s|$|\\s+(kholo|open|login|search)).*"))
            return BROWSER_SITES[6];
        return null;
    }

    private void browserReply(String reply) {
        addBubble(reply, false);
        setHeaderStatus("🌐 Browser চলছে…", true);
        appendModelHistory(historyKey(), reply);
        scrollChatToBottom();
    }

    private void appendModelHistory(String histKey, String reply) {
        try {
            JSONObject modelTurn = new JSONObject();
            modelTurn.put("role", "model");
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", reply));
            modelTurn.put("parts", parts);
            historyFor(histKey).put(modelTurn);
            saveConversations();
        } catch (Exception ignored) {}
    }

    private boolean tryAutoBrowse(String msg) {
        if (msg == null) return false;
        String m = msg.toLowerCase(Locale.US).trim();
        if (m.isEmpty() || m.length() > 300) return false;
        // How/why questions are chat, not commands.
        if (containsAny(m, "কিভাবে","কীভাবে","kivabe","how to","how do","কেন ",
                "why ","कैसे","क्यों","ki hobe","কি হবে")) return false;
        // Telling/instructing the assistant is chat, not browse.
        if (isAssistantInstruction(msg)) return false;
        if (containsAny(m,"latest","আজকের খবর","সর্বশেষ","live news","এখনকার") && !containsAny(m,"open","খোলো","browser","ব্রাউজার","browse","ব্রাউজ","youtube","ইউটিউব")) { forceGrounding=true; return false; }
        boolean login = containsAny(m, "login","log in","sign in","সাইন ইন",
                "লগইন","লগ ইন","लॉगिन","लॉग इन","signin");
        String[] manage = {"post","publish","analytics","upload","subscribe",
            "schedule","comment","পোস্ট","আপলোড","অ্যানালিটিক্স"};
        if (!login) for (String w : manage) if (m.contains(w)) return false;
        boolean play = containsAny(m, "play","chalao","chalu koro","chalu karo",
                "চালাও","চালু করুন","চালু করে","চালিয়ে","শোনাও","শুনতে চাই","শুনব",
                "lagao","লাগাও","bajao","बजाओ","चलाओ","चालू करो","चालू कर",
                "सुनाओ","listen","watch koro","দেখতে চাই","dekhte chai");
        boolean search = containsAny(m, "search","খোঁজ","খুঁজ","সার্চ","find",
                "khojo","खोजो","सर्च","ढूंढो","search dao","search koro");
        boolean open = containsAny(m, "open","kholo","khule dao","খোলো","খুলো",
                "খুলে দিন","খুলে","jao","যাও","ঢোকো","dhoko","browser","ব্রাউজার",
                "website","ওয়েবসাইট","खोलो","जाओ","ब्राउज़र","visit","নিয়ে যান","browse","browsing","ব্রাউজ","ब्राउज़",
                "le jao","chalao browser");
        boolean song = containsAny(m, "গান","song","music","gana","गाना","गाने");
        boolean video = containsAny(m, "ভিডিও","video","वीडियो");
        boolean pause = containsAny(m, "pause","থামাও","থামো","thamo","বন্ধ করুন",
                "বন্ধ করো","bondho koro","cancel","বাদ দাও","bad dao","লাগবে না",
                "lagbe na","band karo","रोको","बंद करो","stop koro","stop");
        String[] site = findBrowserSite(m);
        String q = cleanBrowseQuery(msg);
        String url = extractUrl(msg);
        if (url == null) url = extractDomain(msg);

        // Pause / close: instant, only when it clearly means the browser/media.
        if (pause && (song || video || site != null
                || containsAny(m,"browser","ব্রাউজার","browse","ব্রাউজ","search",
                        "সার্চ","music"))) {
            if (containsAny(m,"browser","ব্রাউজার") && !song && !video) {
                browser().closePanel(false);
                browserReply("🌐 Browser বন্ধ করেছি।");
            } else {
                browser().pauseCurrent();
                browserReply("⏸️ থামিয়েছি। আবার চালাতে বললেই চালাব।");
            }
            return true;
        }

        if (site != null) {
            String name = site[0];
            if (login) {
                final String histKey = historyKey();
                final String siteName = name;
                browser().openLogin(name, site[4],
                        new BrowserTool.LoginListener() {
                    public void onLoginState(String st, String state, String u) {
                        String r;
                        if ("logged_in".equals(state))
                            r = "✅ " + siteName + "-এ আগেই login করা আছে — সরাসরি ঢুকে গেছি।";
                        else if ("captcha".equals(state))
                            r = "⚠️ " + siteName + " CAPTCHA/verify চাইছে — এটা আমি পারব না, browser-এ আপনি নিজে করুন।";
                        else if ("qr".equals(state))
                            r = "⚠️ " + siteName + " QR scan চাইছে — ফোন দিয়ে scan করুন, এটা আমি পারব না।";
                        else if ("password".equals(state))
                            r = "🔐 " + siteName + " login page খুলেছি। Password/OTP আমি দিতে পারব না — browser-এ আপনি নিজে লিখে login করুন।";
                        else
                            r = "🌐 " + siteName + " খুলেছি। Login-এর password/OTP লাগলে browser-এ আপনি নিজে দিন — ওটা আমি পারব না।";
                        if (histKey.equals(historyKey())) addBubble(r, false);
                        setHeaderStatus("🌐 " + siteName, false);
                        appendModelHistory(histKey, r);
                        scrollChatToBottom();
                    }
                });
                browserReply("🔐 " + name + " login খুলছি…");
                return true;
            }
            if (play) {
                if ("YouTube".equals(name)) { playOnYouTube(q, song); return true; }
                if (!q.isEmpty() && !site[3].isEmpty()) {
                    browser().openInstant(siteSearchUrl(site, q), true,
                            "▶ " + name + " খুলছে…");
                    browserReply("▶ " + name + "-এ \"" + q + "\" চালাচ্ছি…");
                } else {
                    browser().openInstant(site[2], true, "▶ " + name + " খুলছে…");
                    browserReply("▶ " + name + " খুলে চালাচ্ছি…");
                }
                return true;
            }
            if (search) {
                if (q.isEmpty()) q = song ? "popular song" : (video ? "popular video" : "");
                if ("YouTube".equals(name)) {
                    browser().openYouTube(q, false);
                    browserReply(q.isEmpty() ? "▶ YouTube খুলছি…"
                            : "🔎 YouTube-এ \"" + q + "\" search করছি…");
                } else if (!q.isEmpty() && !site[3].isEmpty()) {
                    browser().openInstant(siteSearchUrl(site, q), false,
                            "🔎 " + name + " খুলছে…");
                    browserReply("🔎 " + name + "-এ \"" + q + "\" search করছি…");
                } else {
                    browser().openInstant(site[2], false, "🌐 " + name + " খুলছে…");
                    browserReply("🌐 " + name + " খুলেছি"
                            + (q.isEmpty() ? "।" : " — এখানে সরাসরি search link নেই, ভেতরে \"" + q + "\" লিখে search করুন।"));
                }
                if (!q.isEmpty()) prefs.edit().putString("last_browse_query", q).apply();
                return true;
            }
            if (open || m.split("\\s+").length <= 3) {
                browser().openInstant(site[2], false, "🌐 " + name + " খুলছে…");
                browserReply("🌐 " + name + " খুলছি…");
                return true;
            }
            return false; // site mentioned in a sentence: normal chat
        }

        if ((song || video) && play) { playOnYouTube(q, song); return true; }
        if ((song || video) && search) {
            if (q.isEmpty()) q = song ? "popular song" : "popular video";
            browser().openYouTube(q, false);
            prefs.edit().putString("last_browse_query", q).apply();
            browserReply("🔎 YouTube-এ \"" + q + "\" search করছি…");
            return true;
        }
        if (login && url != null) {
            String loginUrl = url.startsWith("http") ? url : "https://" + url;
            browser().openInstant(loginUrl, false, "🔐 Login খুলছে…");
            browserReply("🔐 Login page খুলছি: " + loginUrl
                    + " — password/OTP লাগলে আপনি নিজে দিন।");
            return true;
        }
        if (url != null && (open || search || play || m.split("\\s+").length <= 2)) {
            browser().openInstant(url, play, "🌐 Browser খুলছে…");
            browserReply("🌐 Browser খুলছি: " + url);
            return true;
        }
        if (search && !q.isEmpty() && !containsAny(m,"browser","ব্রাউজার","browse","ব্রাউজ","website","ওয়েবসাইট","open","খোলো")) {
            forceGrounding=true; return false;
        }
        if (search && !q.isEmpty()) {
            try {
                browser().openInstant("https://www.google.com/search?q="
                        + java.net.URLEncoder.encode(q, "UTF-8"), false,
                        "🔎 Search করছি…");
                prefs.edit().putString("last_browse_query", q).apply();
                browserReply("🔎 \"" + q + "\" search করছি…");
                return true;
            } catch (Exception e) { return false; }
        }
        if (open) {
            if (containsAny(m, "file","photo","ছবি","app","settings","সেটিংস",
                    "door","দরজা")) return false;
            if (!q.isEmpty()) {
                try {
                    browser().openInstant("https://www.google.com/search?q="
                            + java.net.URLEncoder.encode(q, "UTF-8"), false,
                            "🌐 Browser খুলছে…");
                    browserReply("🌐 Browser-এ \"" + q + "\" খুলছি…");
                    return true;
                } catch (Exception e) { return false; }
            }
            browser().showPanel();
            browserReply("🌐 Browser খুলেছি।");
            return true;
        }
        return false;
    }

    private String siteSearchUrl(String[] site, String q) {
        try {
            String enc = java.net.URLEncoder.encode(q, "UTF-8");
            if ("Gmail".equals(site[0]) || "Spotify".equals(site[0]))
                return site[3] + enc.replace("+", "%20");
            return site[3] + enc;
        } catch (Exception e) { return site[2]; }
    }

    private void playOnYouTube(String q, boolean song) {
        if (q == null || q.trim().isEmpty()) {
            String cur = browser().currentUrl();
            if (cur != null && (cur.contains("youtube.com")
                    || cur.contains("youtu.be"))) {
                browser().playCurrent();
                browserReply("▶ চালাচ্ছি…");
                return;
            }
            q = prefs.getString("last_browse_query", "");
            if (q.isEmpty()) q = song ? "popular song" : "trending video";
        }
        browser().openYouTube(q, true);
        prefs.edit().putString("last_browse_query", q).apply();
        browserReply("▶ YouTube খুলে \"" + q + "\" চালাচ্ছি…");
    }

    private boolean containsAny(String m, String... words) {
        for (String w : words) if (m.contains(w)) return true;
        return false;
    }
    private String extractUrl(String msg) {
        for (String tok : msg.split("\\s+")) {
            String t = tok.trim().replaceAll("[।,.!?]+$", "");
            if (t.startsWith("http://") || t.startsWith("https://")
                    || t.startsWith("www.")) return t;
        }
        return null;
    }
    private String extractDomain(String msg) {
        for (String tok : msg.split("\\s+")) {
            String t = tok.trim().replaceAll("[।,.!?]+$", "");
            if (t.matches("[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(/\\S*)?")
                    && t.matches(".*\\.(com|net|org|io|ai|co|bd|in|dev|app|me|tv|xyz)(/.*)?"))
                return t;
        }
        return null;
    }
    /** Strip trigger/site/filler words (BN/Roman/EN/Hindi), keep the query. */
    private String cleanBrowseQuery(String msg) {
        String q = " " + msg + " ";
        String[] phrases = {"খুলে দিন","চালু করুন","চালু করে দিন","শুনতে চাই",
            "দেখতে চাই","search dao","search koro","search karo","chalu koro",
            "chalu karo","khule dao","le jao","নিয়ে যান","चालू करो","log in",
            "sign in","whats app","git hub","chat gpt","play store"};
        for (String p : phrases)
            q = q.replaceAll("(?i)" + java.util.regex.Pattern.quote(p), " ");
        java.util.HashSet<String> strip = new java.util.HashSet<String>(
            java.util.Arrays.asList(
            "youtube","ইউটিউব","youtu.be","यूट्यूब","github","গিটহাব","गिटहब",
            "facebook","ফেসবুক","फेसबुक","fb","messenger","মেসেঞ্জার","instagram",
            "ইনস্টাগ্রাম","insta","tiktok","টিকটক","twitter","টুইটার","x","telegram",
            "টেলিগ্রাম","whatsapp","হোয়াটসঅ্যাপ","gmail","জিমেইল","google","গুগল",
            "गूगल","chatgpt","চ্যাটজিপিটি","claude","ক্লড","gemini","জেমিনি",
            "cloudflare","ক্লাউডফ্লেয়ার","admob","wikipedia","উইকিপিডিয়া","daraz",
            "দারাজ","amazon","অ্যামাজন","spotify","netflix",
            "search","সার্চ","খোঁজো","খুঁজো","খোঁজ","খুঁজে","find","khojo","खोजो",
            "सर्च","ढूंढो","play","চালাও","চালিয়ে","চালা","chalao","শোনাও","শুনবো",
            "শুনব","শুনি","listen","watch","দেখাও","দেখো","open","খোলো","খুলো",
            "খুলে","kholo","browser","ব্রাউজার","ब्राउज़र","browse","browsing","ব্রাউজ","ब्राउज़","website","ওয়েবসাইট",
            "ঢোকো","dhoko","গিয়ে","যাও","jao","जाओ","खोलो","चलाओ","बजाओ","सुनाओ",
            "login","লগইন","लॉगिन","signin","গান","song","music","gana","गाना",
            "गाने","ভিডিও","video","वीडियो","একটা","একটি","ekta","ek","एक","আমাকে",
            "আমার","amar","मेरा","मेरी","জন্য","please","করো","করে","দাও","dao",
            "koro","karo","करो","lagao","লাগাও","bajao","এ","তে","থেকে","এর","কে",
            "e","te","me","par","pe","in","on","the","a","an","of","er","ta","টি",
            "টা","na","না","to","তো","আবার","abar","phir","फिर"));
        StringBuilder out = new StringBuilder();
        for (String tok : q.split("\\s+")) {
            String t = tok.trim().replaceAll("^[।,.!?\"']+|[।,.!?\"']+$", "");
            if (t.isEmpty()) continue;
            String low = t.toLowerCase(Locale.US);
            if (strip.contains(low)) continue;
            boolean drop = false;
            for (String[] site : BROWSER_SITES) {
                for (String alias : site[1].split("\\|")) {
                    if (low.startsWith(alias)) {
                        String rest = low.substring(alias.length());
                        if (rest.equals("e") || rest.equals("te")
                                || rest.equals("এ") || rest.equals("তে")
                                || rest.equals("য়") || rest.equals("এর")
                                || rest.equals("me") || rest.equals("par"))
                            drop = true;
                    }
                }
            }
            if (!drop) out.append(t).append(' ');
        }
        return out.toString().trim();
    }

    private void callGemini(final int depth) { callGemini(depth,-1); }
    private void callGemini(final int depth, final int histLen) {
        String chosenModel = prefs.getString("gemini_model", "auto");
        // Fast path: short simple chat in Auto -> fastest model first
        // (server still falls back to the full chain if it fails).
        if (depth == 0 && "auto".equals(chosenModel) && pendingImage == null) {
            String m = lastUserMsg.toLowerCase(Locale.US);
            String[] heavy = {"post","publish","browser","website","http","analytics",
                "schedule","comment","message","search","youtube","song","play","video",
                "খোঁজ","পোস্ট","ওয়েবসাইট","ব্রাউজ","ইউটিউব","গান","চালাও","শুন","ভিডিও"};
            boolean simple = m.length() > 0 && m.length() <= 300;
            for (String h : heavy) if (m.contains(h)) simple = false;
            if (simple) chosenModel = "auto"; // detailed reply, server routes fast
        }
        if (liveCall && depth == 0) chosenModel = "gemini-3.5-flash-lite"; // fastest for call
        // Bare-"ok" retry: stronger model, more thinking, explicit order.
        final boolean ackRetry = depth == 0 && ackRetryCount > 0;
        if (ackRetry) chosenModel = ackRetryCount == 1
                ? "gemini-helium" : "gemini-4-hydrogen";
        final String model = chosenModel;
        // Fast reply: minimal thinking always, no thinking delay.
        final String thinking = ackRetry ? "low" : "minimal";
        final boolean grounding = prefs.getBoolean("grounding", false) || forceGrounding; forceGrounding=false;
        final boolean jsonMode = pendingJsonMode;
        pendingJsonMode = false;
        aiBusy = true;
        setHeaderStatus("ভাবছে…", true);
        final TextView typing = addBubble("…", false);
        final BubbleRef typingRef = refFor(typing);
        if (typingRef != null) typingRef.inProgress = true;
        final String platform = currentPlatform;
        final String histKey = historyKey();
        final int gen = chatGeneration;

        new Thread(new Runnable() {
            public void run() {
                try {
                    boolean mcpOn = mcpConnected(); // full control in chat/call/voice
                    if (mcpOn && (mcpToolsCache == null || mcpToolsCache.length() == 0)) {
                        try { refreshMcpData(); } catch (Exception ignored) {}
                    }
                    JSONArray tools = null;
                    if (!jsonMode) {
                        tools = Tools.mcpDeclarations(
                                mcpOn ? mcpToolsCache : null, grounding);
                    }
                    GeminiClient client = new GeminiClient(model,
                            prefs.getString("last_working_model", ""));
                    client.jsonMode = jsonMode;
                    JSONArray histAll = historyFor(histKey);
                    if(histLen>0 && histLen<histAll.length()){
                        JSONArray cut=new JSONArray();
                        for(int i=0;i<histLen;i++) cut.put(histAll.opt(i));
                        histAll=cut;
                    }
                    final JSONArray contentsSnapshot = sanitizedSnapshot(histAll);
                    client.streamChat(contentsSnapshot,
                            Tools.systemPrompt(platform, appDisplayName(),
                                    mcpOn, channelsSummary())
                            + "\nLANGUAGE: Reply in " + (isEn()?"English":"Bengali")
                            + "\nADDRESS: Always address the user respectfully as আপনি and use করুন/বলুন/দিন form. Never use তুমি/তোমার/করো/বলো."
                            + " unless user clearly uses another language."
                            + (liveCall ? "\nLIVE CALL: Reply in 1-2 short spoken sentences, warm and natural, no lists/markdown/emoji. Answer fast." : "")
                            + "\nINTENT: Understand meaning+context, not keywords. "
                            + "Normal question=chat; browse only if user explicitly asks to open/visit/browse; "
                            + "search/latest info=search grounding; short follow-ups refer to previous context; "
                            + "never repeat a tool for okay/thanks. Use full context and memory; learn from corrections. "
                            + "Distinguish: (a) user instructing/telling you (remember, preference, correction, "
                            + "say it this way) = understand, apply it and confirm what you understood in detail, "
                            + "do NOT browse; (b) explicit browse/open/search/play/click command = do it with tools; "
                            + "(c) question/chat = answer it. Pronouns (eta/ota/ওটা/এটা) refer to the previous "
                            + "topic/site/query in context. If truly ambiguous, ask one short clarifying question "
                            + "instead of guessing browse. "
                            + "Never answer only ok; give a proper detailed reply."
                            + (ackRetry ? "\nRETRY: your previous reply was only a bare acknowledgement, which is "
                            + "forbidden. Now answer the user's last message fully and in detail." : ""),
                            tools, thinking, new GeminiClient.Callback() {
                                public void onTextDelta(String delta, final String full) {
                                    runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (gen != chatGeneration) return;
                                            String shown = depth > 0
                                                    ? dedupeCardRepeat(full) : full;
                                            if (depth == 0 && isBareAck(shown)) return; // never flash "ok"
                                            if (typingRef != null) typingRef.rawText = shown;
                                            typing.setText(ui(shown));
                                            if(liveCall) speakLiveStream(shown,false);
                                            setHeaderStatus(GeminiClient.displayName(headerModelId)
                                                    + " লিখছে…", true);
                                            scrollChatToBottom();
                                        }
                                    });
                                }
                                public void onStatus(final String statusMsg) {
                                    runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (gen != chatGeneration) return;
                                            // Busy/fallback notes live in header only.
                                            setHeaderStatus(statusMsg.replace("⏳ ", ""), true);
                                        }
                                    });
                                }
                                public void onTryingModel(final String tryingModel,
                                                          final boolean isFallback) {
                                    runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (gen != chatGeneration) return;
                                            headerModelId = tryingModel;
                                            refreshModelPill();
                                            if (!isFallback) {
                                                setHeaderStatus(GeminiClient.displayName(tryingModel)
                                                        + " ভাবছে…", true);
                                            }
                                        }
                                    });
                                }
                                public void onComplete(final String full,
                                                       final List<JSONObject> calls,
                                                       final String modelUsed,
                                                       final JSONArray rawParts) {
                                    prefs.edit().putString("last_working_model",
                                            modelUsed).apply();
                                    runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (gen != chatGeneration) return;
                                            if(liveCall) speakLiveStream(full==null?"":full,true);
                                            handleModelReply(typing, full, calls, depth,
                                                    modelUsed, histKey, gen, rawParts);
                                        }
                                    });
                                }
                                public void onError(final String message, int code) {
                                    runOnUiThread(new Runnable() {
                                        public void run() {
                                            if (gen != chatGeneration) return;
                                            if (typingRef != null) {
                                                typingRef.inProgress = false;
                                                typingRef.rawText = "❌ " + message;
                                            }
                                            typing.setText(ui("❌ " + message));
                                            headerModelId = "";
                                            refreshModelPill();
                                            setHeaderStatus("সমস্যা হয়েছে", false);
                                            scrollChatToBottom();
                                        }
                                    });
                                }
                            });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            if (gen != chatGeneration) return;
                            if (typingRef != null) {
                                typingRef.inProgress = false;
                                typingRef.rawText = "❌ " + e.getMessage();
                            }
                            typing.setText(ui("❌ " + e.getMessage()));
                            headerModelId = "";
                            refreshModelPill();
                            setHeaderStatus("সমস্যা হয়েছে", false);
                        }
                    });
                }
            }
        }).start();
    }

    // ---------- Dedupe guard: cards show data, text must not repeat it ----------
    private static String normalizeForMatch(String t) {
        if (t == null) return "";
        return t.toLowerCase()
                .replaceAll("[\\p{Punct}।…·•#*_`>\\[\\](){}|\\\\/\\-]+", " ")
                .replaceAll("\\s+", " ").trim();
    }

    private boolean lineRepeatsCard(String line) {
        String low = line.toLowerCase();
        for (String link : lastCardLinks) {
            if (link == null || link.isEmpty()) continue;
            String l = link.toLowerCase();
            if (low.contains(l)) return true;
            // Match by trailing numeric ID (reel/post id) even if URL differs.
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{8,})").matcher(l);
            String id = null;
            while (m.find()) id = m.group(1);
            if (id != null && low.contains(id)) return true;
        }
        String normLine = normalizeForMatch(line);
        if (normLine.length() < 8) return false;
        for (String title : lastCardTitles) {
            String normTitle = normalizeForMatch(title);
            if (normTitle.length() < 8) continue;
            String probe = normTitle.length() > 40
                    ? normTitle.substring(0, 40) : normTitle;
            // First few words of the card title appearing in the line = repeat.
            String[] words = probe.split(" ");
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < words.length && i < 4; i++) {
                if (key.length() > 0) key.append(' ');
                key.append(words[i]);
            }
            if (key.length() >= 8 && normLine.contains(key.toString())) return true;
        }
        return false;
    }

    /**
     * Removes a repeated item list from the AI text when the same items are
     * already shown as cards. Keeps intro/outro sentences. Conservative:
     * only acts when at least two lines repeat card links/titles.
     */
    private String dedupeCardRepeat(String full) {
        if (full == null || full.isEmpty()) return full;
        if (lastCardLinks.isEmpty() && lastCardTitles.isEmpty()) return full;
        String[] lines = full.split("\n", -1);
        boolean[] dup = new boolean[lines.length];
        int dupCount = 0;
        for (int i = 0; i < lines.length; i++) {
            if (lineRepeatsCard(lines[i])) { dup[i] = true; dupCount++; }
        }
        if (dupCount < 2) return full;
        boolean[] drop = new boolean[lines.length];
        boolean inDupBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            boolean numbered = trimmed.matches("^[0-9০-৯]+[.)।].*");
            if (dup[i] || (numbered && i + 2 < lines.length
                    && (dup[i + 1] || dup[i + 2]))) {
                drop[i] = true;
                inDupBlock = true;
                continue;
            }
            if (inDupBlock) {
                // Sub-lines of a dropped item: indented, bullet, date/link lines.
                if (trimmed.isEmpty()) { drop[i] = true; continue; }
                if (line.startsWith(" ") || line.startsWith("\t")
                        || trimmed.startsWith("-") || trimmed.startsWith("•")
                        || trimmed.contains("প্রকাশ") || trimmed.contains("লিংক")
                        || trimmed.contains("http")) {
                    drop[i] = true;
                    continue;
                }
                inDupBlock = false; // real outro sentence: keep from here
            }
            // Intro line announcing the list below is now wrong (cards are above).
            if ((trimmed.contains("তালিকা") || trimmed.contains("list"))
                    && (trimmed.contains("নিচে") || trimmed.contains("দেওয়া")
                        || trimmed.contains("দেওয়া") || trimmed.contains("below"))) {
                drop[i] = true;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (drop[i]) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(lines[i]);
        }
        String cleaned = sb.toString().replaceAll("\n{3,}", "\n\n").trim();
        if (cleaned.isEmpty()) {
            return "উপরে কার্ডে দেখাচ্ছি। আর কিছু জানতে চাইলে বলুন!";
        }
        return cleaned;
    }

    private void handleModelReply(TextView typing, String full,
                                  List<JSONObject> calls, final int depth,
                                  String modelUsed, final String histKey, final int gen,
                                  JSONArray rawParts) {
        // Bare "ok" is never shown/stored: auto-retry on a stronger model.
        if (depth == 0 && (calls == null || calls.isEmpty()) && isBareAck(full)
                && !userOnlyAck() && ackRetryCount < 2) {
            ackRetryCount++;
            BubbleRef r = refFor(typing);
            if (r != null) bubbleRefs.remove(r);
            if (chatList != null && typing.getParent() == chatList)
                chatList.removeView(typing);
            setHeaderStatus("ভাবছে…", true);
            callGemini(0, historyFor(histKey).length());
            return;
        }
        if (depth == 0 && (calls == null || calls.isEmpty()) && isBareAck(full)
                && !userOnlyAck()) {
            full = isEn()
                ? "I understood your message. Please tell me a little more about what you want, and I will do it properly."
                : "আপনার কথাটা বুঝেছি। ঠিক কী চান আরেকটু বলুন, আমি ঠিকভাবে করে দিচ্ছি।";
            rawParts = null;
        }
        ackRetryCount = 0;
        final BubbleRef typingRef = refFor(typing);
        // Cards already show tool data; strip any repeated list from text.
        final String displayFull = (depth > 0 && full != null)
                ? dedupeCardRepeat(full) : full;
        if (typingRef != null) {
            typingRef.inProgress = false;
            typingRef.rawText = (displayFull != null && !displayFull.isEmpty())
                    ? displayFull : "🔧 Action তৈরি…";
            typingRef.historyIndex = historyFor(histKey).length();
        }
        try {
            JSONObject modelTurn = new JSONObject();
            modelTurn.put("role", "model");
            if (displayFull != null && !displayFull.isEmpty()) typing.setText(ui(displayFull));
            else typing.setText(ui("🔧 Action তৈরি…"));
            JSONArray parts;
            if (rawParts != null && rawParts.length() > 0) {
                // Verbatim model parts incl. thoughtSignature — never rebuilt,
                // otherwise Gemini 3/4/Helium reject the next turn with 400.
                parts = new JSONArray(rawParts.toString());
            } else {
                parts = new JSONArray();
                if (displayFull != null && !displayFull.isEmpty()) {
                    parts.put(new JSONObject().put("text", displayFull));
                }
                for (JSONObject call : calls) {
                    parts.put(new JSONObject().put("functionCall", call));
                }
            }
            modelTurn.put("parts", parts);
            historyFor(histKey).put(modelTurn);
            saveConversations();
        } catch (Exception ignored) {}

        lastAnsweredModel = modelUsed;
        headerModelId = "";
        refreshModelPill();
        if (calls.isEmpty()) {
            aiBusy = false;
            setHeaderStatus(GeminiClient.displayName(modelUsed) + " উত্তর দিয়েছে", false);
            scrollChatToBottom();
            return;
        }
        setHeaderStatus("Action তৈরি হয়েছে", false);
        if (depth >= 8) {
            addBubble("⚠️ অনেকগুলো action হয়ে গেছে, এখানেই থামলাম।", false);
            return;
        }
        final JSONArray responses = new JSONArray();
        final int[] remaining = new int[]{calls.size()};
        boolean requireApproval = prefs.getBoolean("require_approval", true);
        for (final JSONObject call : calls) {
            String original = Tools.originalName(mcpToolsCache, call.optString("name"));
            boolean browserCall = BrowserTool.isBrowserTool(original);
            boolean needApproval = browserCall
                    ? BrowserTool.needsApproval(original, call.optJSONObject("args"))
                    : (requireApproval || Tools.isWriteTool(original));
            if (needApproval) {
                showActionCard(call, new ActionDecision() {
                    public void decided(boolean approved) {
                        resolveCall(call, approved, responses, remaining, depth, histKey, gen);
                    }
                });
            } else {
                resolveCall(call, true, responses, remaining, depth, histKey, gen);
            }
        }
    }

    private interface ActionDecision { void decided(boolean approved); }

    /** Friendly Bengali title + icon for an MCP tool action. */
    private String[] actionTitleFor(String name) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.startsWith("browser_")) return new String[]{"🌐", "Browser-এ submit করবে"};
        if (n.contains("publish_now")) return new String[]{"🚀", "এখনই publish করবে"};
        if (n.contains("publish")) return new String[]{"📤", "Post publish করবে"};
        if (n.contains("delete_post")) return new String[]{"🗑️", "Post delete করবে"};
        if (n.contains("update_post")) return new String[]{"✏️", "Post update করবে"};
        if (n.contains("retry")) return new String[]{"🔄", "Post আবার try করবে"};
        if (n.contains("reply") && n.contains("delete")) return new String[]{"🗑️", "Reply delete করবে"};
        if (n.contains("reply") && n.contains("hide")) return new String[]{"🙈", "Reply hide করবে"};
        if (n.contains("reply")) return new String[]{"💬", "Comment-এ reply দেবে"};
        if (n.contains("media")) return new String[]{"🖼️", "Media upload করবে"};
        if (n.contains("list") || n.contains("get") || n.contains("open")
                || n.contains("select")) return new String[]{"🔍", "তথ্য দেখবে"};
        return new String[]{"🔧", "Action চালাবে"};
    }

    /** One-line meta for compact approval card: platform/channel · time. */
    private String actionMeta(String name, JSONObject args) {
        String where = "";
        if (args != null) {
            String flat = args.toString();
            JSONArray channels = cachedChannels();
            for (int i = 0; i < channels.length() && where.isEmpty(); i++) {
                JSONObject ch = channels.optJSONObject(i);
                if (ch == null) continue;
                String id = ch.optString("id", "");
                if (!id.isEmpty() && flat.contains(id)) {
                    where = ch.optString("platform", "");
                    String chName = ch.optString("name", "");
                    if (!chName.isEmpty()) where += (where.isEmpty() ? "" : " — ") + chName;
                }
            }
            if (where.isEmpty()) {
                String platform = firstNonEmpty(args, "platform", "provider", "network");
                String channel = firstNonEmpty(args, "channel_name", "channel", "page_name", "handle");
                if (channel.startsWith("conn_")) channel = "";
                where = platform;
                if (!channel.isEmpty() && !channel.equalsIgnoreCase(platform))
                    where += (where.isEmpty() ? "" : " — ") + channel;
            }
        }
        if (where.isEmpty() && currentPlatform != null) where = currentPlatform;
        String when = "";
        if (args != null) when = firstNonEmpty(args, "scheduled_at", "schedule_time",
                "publish_at", "scheduledFor", "scheduled_for", "time");
        String n = name == null ? "" : name.toLowerCase();
        if (when.isEmpty() && n.contains("publish")) when = "এখনই";
        if (!where.isEmpty() && !when.isEmpty()) return where + " · " + when;
        if (!where.isEmpty()) return where;
        if (!when.isEmpty()) return when;
        if (args != null) {
            String t = firstNonEmpty(args, "title", "caption", "text", "message");
            if (!t.isEmpty()) return clip(t.replace("\n", " "), 60);
        }
        return "MCP action";
    }

    /** Human-readable detail lines from tool args (no raw JSON / ids). */
    private String actionDetails(JSONObject args) {
        if (args == null || args.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        String[][] fields = {
            {"platform", "প্ল্যাটফর্ম"}, {"channel", "Channel"}, {"channel_name", "Channel"},
            {"title", "শিরোনাম"}, {"text", "লেখা"}, {"caption", "Caption"},
            {"message", "Message"}, {"content", "Content"}, {"description", "বিবরণ"},
            {"scheduled_at", "Schedule"}, {"schedule_time", "Schedule"},
            {"publish_at", "Publish সময়"}, {"scheduledFor", "Schedule"},
            {"url", "Link"}, {"media_url", "Media"}, {"visibility", "Visibility"},
            {"privacy", "Privacy"}};
        java.util.Set<String> shown = new java.util.HashSet<String>();
        for (String[] f : fields) {
            Object v = args.opt(f[0]);
            if (v == null || v instanceof JSONObject || v instanceof JSONArray) continue;
            String val = String.valueOf(v).trim();
            if (val.isEmpty() || val.startsWith("conn_")) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(f[1]).append(": ").append(clip(val, 180));
            shown.add(f[0]);
            if (sb.length() > 500) break;
        }
        if (sb.length() == 0) {
            // Fallback: a few plain key: value lines, skipping id-like values.
            Iterator<String> keys = args.keys();
            int lines = 0;
            while (keys.hasNext() && lines < 4) {
                String k = keys.next();
                Object v = args.opt(k);
                if (v == null || v instanceof JSONObject || v instanceof JSONArray) continue;
                String val = String.valueOf(v).trim();
                if (val.isEmpty() || val.startsWith("conn_")
                        || k.toLowerCase().contains("id")) continue;
                if (sb.length() > 0) sb.append("\n");
                sb.append(k).append(": ").append(clip(val, 140));
                lines++;
            }
        }
        return sb.toString();
    }

    /** Small centered status pill left in chat after a card is decided. */
    private void addStatusPill(String msg, boolean ok) {
        TextView pill = text(msg, 14, ok ? 0xFF86EFAC : 0xFFFCA5A5, true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ok ? 0xFF14532D : 0xFF7F1D1D);
        bg.setCornerRadius(dp(20));
        pill.setBackground(bg);
        pill.setPadding(dp(16), dp(8), dp(16), dp(8));
        pill.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.setMargins(dp(4), dp(6), dp(4), dp(6));
        pill.setLayoutParams(lp);
        final BubbleRef ref = new BubbleRef();
        ref.view = pill;
        ref.textView = pill;
        ref.rawText = msg;
        bubbleRefs.add(ref);
        pill.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showMessageMenu(ref);
                return true;
            }
        });
        chatList.addView(pill);
        scrollChatToBottom();
    }

    /** Animate the approval card out and remove it from the chat. */
    private void dismissActionCard(final LinearLayout cardView, final BubbleRef cardRef) {
        bubbleRefs.remove(cardRef);
        cardView.animate().alpha(0f).scaleY(0.85f).setDuration(220)
                .withEndAction(new Runnable() {
                    public void run() {
                        if (chatList != null) chatList.removeView(cardView);
                    }
                }).start();
    }

    private void showActionCard(final JSONObject call, final ActionDecision decision) {
        final String name = GeminiClient.normalizeFnName(call.optString("name"));
        JSONObject args = call.optJSONObject("args");
        String[] titleInfo = actionTitleFor(name);
        final String friendly = titleInfo[1];
        String meta = actionMeta(name, args);

        final LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(CARD_COLOR);
        cardBg.setCornerRadius(dp(24));
        cardBg.setStroke(dp(1), CARD_STROKE);
        c.setBackground(cardBg);
        c.setElevation(dp(6));
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(dp(4), dp(6), dp(4), dp(6));
        c.setLayoutParams(cardLp);

        // Compact header: gradient icon circle + title + one meta line
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = text(titleInfo[0], 20, LIGHT_TEXT, false);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setShape(GradientDrawable.OVAL);
        iconBg.setColors(new int[]{0xFF7C3AED, 0xFFDB2777});
        iconBg.setOrientation(GradientDrawable.Orientation.TL_BR);
        icon.setBackground(iconBg);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        headerRow.addView(icon);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setPadding(dp(12), 0, dp(8), 0);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView titleView = text(friendly, 17, LIGHT_TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(titleView);
        TextView metaView = text(meta, 13, 0xFFB8B2D9, false);
        metaView.setSingleLine(true);
        metaView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(metaView);
        headerRow.addView(titleCol);
        c.addView(headerRow);

        final BubbleRef cardRef = new BubbleRef();
        cardRef.view = c;
        cardRef.rawText = titleInfo[0] + " " + friendly + "\n" + meta;
        cardRef.actionCard = true;
        bubbleRefs.add(cardRef);
        View.OnLongClickListener cardMenu = new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showMessageMenu(cardRef);
                return true;
            }
        };
        c.setOnLongClickListener(cardMenu);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
        final Button decline = lightButton("বাতিল", 0xFFFCA5A5);
        final Button approve = new Button(this);
        approve.setText(ui("✅  Approve"));
        approve.setTextColor(Color.WHITE);
        approve.setTextSize(17);
        approve.setTypeface(Typeface.DEFAULT_BOLD);
        approve.setBackground(gradient(0xFF15803D, 0xFF059669, dp(16)));
        approve.setPadding(dp(16), dp(12), dp(16), dp(12));
        decline.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams approveLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        approveLp.setMargins(0, 0, dp(10), 0);
        approve.setLayoutParams(approveLp);
        approve.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (cardRef.decided) return;
                cardRef.decided = true;
                dismissActionCard(c, cardRef);
                addStatusPill("✅ Approved — " + friendly + " চলছে…", true);
                decision.decided(true);
            }
        });
        decline.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (cardRef.decided) return;
                cardRef.decided = true;
                dismissActionCard(c, cardRef);
                decision.decided(false);
            }
        });
        row.addView(approve);
        row.addView(decline);
        c.addView(row);
        setHeaderStatus("Approval-এর অপেক্ষায়: " + friendly, false);
        chatList.addView(c);
        scrollChatToBottom();
    }

    private boolean aiBusy;
    private BrowserTool browser() {
        if (browserTool == null) {
            browserTool = new BrowserTool(this);
            browserTool.setCloseListener(new BrowserTool.CloseListener() {
                public void onBrowserClosedByUser() {
                    // Closing/removing the browser stops AI browser work.
                    chatGeneration++;
                    if (aiBusy) {
                        aiBusy = false;
                        setHeaderStatus("Browser বন্ধ — AI থেমেছে", false);
                        if (chatList != null)
                            addBubble("🌐 Browser বন্ধ করা হয়েছে — AI-এর browser কাজ থেমে গেছে।", false);
                        scrollChatToBottom();
                    } else {
                        setHeaderStatus("Browser বন্ধ হয়েছে", false);
                    }
                }
            });
        }
        return browserTool;
    }

    private void resolveCall(final JSONObject call, boolean approved,
                             final JSONArray responses, final int[] remaining,
                             final int depth, final String histKey, final int gen) {
        if (gen != chatGeneration) return;
        final String geminiName = call.optString("name");
        final String name = Tools.originalName(mcpToolsCache, geminiName);
        final JSONObject args = call.optJSONObject("args");
        if (!approved) {
            try {
                JSONObject result = new JSONObject();
                result.put("status", "declined_by_user");
                addFunctionResponse(responses, geminiName, result);
            } catch (Exception ignored) {}
            addBubble("❌ " + name + " বাতিল করা হয়েছে।", false);
            setHeaderStatus("", false);
            finishResolve(responses, remaining, depth, histKey, gen);
            return;
        }
        if (BrowserTool.isBrowserTool(name)) {
            setHeaderStatus("🌐 Browser চলছে…", true);
            browser().execute(name, args, new BrowserTool.Callback() {
                public void done(final JSONObject result) {
                    runOnUiThread(new Runnable() {
                        public void run() {
                            String st = result.optString("status", "");
                            if ("closed_by_user".equals(st)) {
                                aiBusy = false;
                                setHeaderStatus("Browser বন্ধ — AI থেমেছে", false);
                                return; // do not continue the agent loop
                            }
                            if ("needs_user".equals(st)) {
                                addBubble("🌐 আপনি নিজে browser-এ এই ধাপটা করুন "
                                        + "(login / CAPTCHA / password), তারপর বলুন।", false);
                                setHeaderStatus("আপনার অপেক্ষায়", false);
                            } else if ("error".equals(st)) {
                                addBubble("❌ Browser: " + result.optString("error", ""), false);
                                setHeaderStatus("সমস্যা হয়েছে", false);
                            } else {
                                String t = result.optString("title", "");
                                addBubble("🌐 " + (t.isEmpty() ? "Browser" : t), false);
                                setHeaderStatus("Browser হয়ে গেছে", false);
                            }
                            scrollChatToBottom();
                            try {
                                JSONObject r = new JSONObject(result.toString());
                                if (r.optString("text", "").length() > 8000)
                                    r.put("text", r.optString("text").substring(0, 8000));
                                addFunctionResponse(responses, geminiName, r);
                            } catch (Exception ignored) {}
                            finishResolve(responses, remaining, depth, histKey, gen);
                        }
                    });
                }
            });
            return;
        }
        if (!mcpConnected()) {
            try {
                JSONObject result = new JSONObject();
                result.put("status", "error");
                result.put("error", "MCP not connected. Ask user to connect Rizamo MCP (free) in Settings.");
                addFunctionResponse(responses, geminiName, result);
            } catch (Exception ignored) {}
            addBubble("⚠️ MCP connect করা নেই — Settings থেকে MCP connect করুন।", false);
            setHeaderStatus("Disconnect হয়েছে", false);
            finishResolve(responses, remaining, depth, histKey, gen);
            return;
        }
        setHeaderStatus("MCP tool চলছে: " + name + "…", true);
        new Thread(new Runnable() {
            public void run() {
                JSONObject result = new JSONObject();
                String bubbleText;
                final List<String[]> thumbs = new ArrayList<String[]>();
                final List<String[]> postCards = new ArrayList<String[]>();
                final String[] postHeader = new String[]{""};
                try {
                    McpClient client = new McpClient(mcpUrl(), ensureMcpToken());
                    JSONObject mcpResult = client.callTool(name,
                            args == null ? new JSONObject() : args);
                    Object payload = extractPayload(mcpResult);
                    boolean isError = mcpResult.optBoolean("isError", false);
                    result.put("status", isError ? "error" : "success");
                    result.put("tool", name);
                    if (payload instanceof JSONObject || payload instanceof JSONArray) {
                        result.put("result", payload);
                    } else {
                        result.put("result", payload == null ? "" : payload.toString());
                    }
                    // Raw JSON goes to Gemini only; user sees clean post cards.
                    postCards.addAll(extractPostCards(payload));
                    String summary = formatToolResult(name, payload, thumbs);
                    postHeader[0] = (isError ? "❌ " : "✅ ") + name
                            + (postCards.isEmpty() ? "" : " · " + postCards.size() + "টা post");
                    bubbleText = (isError ? "❌ " : "✅ ") + name
                            + (summary.isEmpty() ? " হয়ে গেছে।" : "\n" + summary);
                } catch (Exception e) {
                    try {
                        result.put("status", "error");
                        result.put("tool", name);
                        result.put("error", String.valueOf(e.getMessage()));
                    } catch (Exception ignored) {}
                    bubbleText = "❌ " + name + ": " + e.getMessage();
                }
                final String text = bubbleText;
                final JSONObject finalResult = result;
                runOnUiThread(new Runnable() {
                    public void run() {
                        for (String[] c : postCards) {
                            if (c[3] != null && !c[3].isEmpty()) lastCardLinks.add(c[3]);
                            if (c[1] != null && !c[1].isEmpty()) lastCardTitles.add(c[1]);
                        }
                        java.util.regex.Matcher um = java.util.regex.Pattern
                                .compile("https?://[^\\s)\\]]+").matcher(text);
                        while (um.find()) lastCardLinks.add(um.group());
                        if (!postCards.isEmpty()) addPostCardsCard(postHeader[0], postCards, text);
                        else if (thumbs.isEmpty()) addBubble(text, false);
                        else addToolResultCard(text, thumbs);
                        if (remaining[0] > 1) {
                            setHeaderStatus("MCP tool চলছে…", true);
                        } else {
                            setHeaderStatus(name + " হয়ে গেছে", false);
                        }
                        scrollChatToBottom();
                        try {
                            addFunctionResponse(responses, geminiName, finalResult);
                        } catch (Exception ignored) {}
                        finishResolve(responses, remaining, depth, histKey, gen);
                    }
                });
            }
        }).start();
    }


    // ---------- MCP tool result formatting (human-readable, thumbnails) ----------

    private static String clip(String text, int max) {
        if (text == null) return "";
        text = text.trim();
        if (text.length() <= max) return text;
        int cut = text.lastIndexOf(' ', max);
        if (cut < max / 2) cut = max;
        return text.substring(0, cut).trim() + "…";
    }

    private boolean looksLikePost(JSONObject o) {
        return o.has("thumbnailUrl") || o.has("thumbnail_url") || o.has("permalink")
                || o.has("permalink_url")
                || ((o.has("caption") || o.has("message") || o.has("text"))
                    && (o.has("platform") || o.has("publishedAt") || o.has("createdAt")
                        || o.has("published_at") || o.has("created_at") || o.has("url")));
    }

    private void collectPosts(Object node, List<JSONObject> out, int depth) {
        if (node == null || depth > 6 || out.size() >= 10) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && out.size() < 10; i++) {
                collectPosts(arr.opt(i), out, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        if (looksLikePost(o)) { out.add(o); return; }
        Iterator<String> keys = o.keys();
        while (keys.hasNext() && out.size() < 10) {
            Object child = o.opt(keys.next());
            if (child instanceof JSONObject || child instanceof JSONArray) {
                collectPosts(child, out, depth + 1);
            }
        }
    }

    private String prettyDate(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String d = raw.replace('T', ' ');
        int dot = d.indexOf('.');
        if (dot > 0) d = d.substring(0, dot);
        d = d.replace("Z", "").trim();
        if (d.length() > 16) d = d.substring(0, 16);
        return d;
    }

    /**
     * Renders an MCP payload as readable text; collects {thumbnailUrl, link}
     * pairs into thumbs for image display. Raw JSON never shown to the user.
     */
    private String formatToolResult(String tool, Object payload, List<String[]> thumbs) {
        if (payload == null) return "";
        if (payload instanceof String) return clip((String) payload, 800);
        List<JSONObject> posts = new ArrayList<JSONObject>();
        collectPosts(payload, posts, 0);
        if (!posts.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append(posts.size()).append("টা post পাওয়া গেছে:");
            int n = 1;
            for (JSONObject post : posts) {
                String platform = firstNonEmpty(post, "platform", "provider", "network",
                        "channel", "channelName", "pageName");
                String title = firstNonEmpty(post, "title", "caption", "message", "text",
                        "description", "name");
                String date = prettyDate(firstNonEmpty(post, "publishedAt", "published_at",
                        "createdAt", "created_at", "date", "scheduledAt", "scheduled_at"));
                String link = firstNonEmpty(post, "permalink", "permalink_url", "url",
                        "link", "postUrl", "post_url");
                String thumb = firstNonEmpty(post, "thumbnailUrl", "thumbnail_url",
                        "thumbnail", "imageUrl", "image_url", "image", "picture",
                        "full_picture", "mediaUrl", "media_url", "coverUrl", "cover_url");
                sb.append("\n\n").append(n++).append(". ");
                if (!platform.isEmpty()) sb.append("[").append(platform).append("] ");
                sb.append(title.isEmpty() ? "(caption নেই)" : clip(title, 160));
                if (!date.isEmpty()) sb.append("\n🗓️ ").append(date);
                String status = firstNonEmpty(post, "status", "state");
                if (!status.isEmpty()) sb.append(" · ").append(status);
                if (!link.isEmpty()) sb.append("\n🔗 ").append(link);
                if (!thumb.isEmpty() && thumb.startsWith("http")) {
                    thumbs.add(new String[]{thumb, link});
                }
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder();
        prettyValue(payload, sb, 0, new int[]{0});
        return sb.toString().trim();
    }

    private void prettyValue(Object node, StringBuilder sb, int depth, int[] lines) {
        if (node == null || lines[0] > 30 || depth > 3) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            Iterator<String> keys = o.keys();
            while (keys.hasNext() && lines[0] <= 30) {
                String key = keys.next();
                Object v = o.opt(key);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    sb.append("\n").append(key).append(":");
                    lines[0]++;
                    prettyValue(v, sb, depth + 1, lines);
                } else if (v != null && !"null".equals(String.valueOf(v))) {
                    String val = String.valueOf(v);
                    if (val.isEmpty()) continue;
                    sb.append("\n").append(key).append(": ").append(clip(val, 200));
                    lines[0]++;
                }
            }
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && i < 10 && lines[0] <= 30; i++) {
                Object v = arr.opt(i);
                if (v instanceof JSONObject || v instanceof JSONArray) {
                    sb.append("\n").append(i + 1).append(".");
                    lines[0]++;
                    prettyValue(v, sb, depth + 1, lines);
                } else if (v != null) {
                    sb.append("\n• ").append(clip(String.valueOf(v), 200));
                    lines[0]++;
                }
            }
            if (arr.length() > 10) sb.append("\n…আরো ").append(arr.length() - 10).append("টা");
            return;
        }
        sb.append(clip(String.valueOf(node), 800));
    }

    /** Structured post data {thumb, title, meta, link} for card display. */
    private List<String[]> extractPostCards(Object payload) {
        List<String[]> cards = new ArrayList<String[]>();
        if (payload == null || payload instanceof String) return cards;
        List<JSONObject> posts = new ArrayList<JSONObject>();
        collectPosts(payload, posts, 0);
        for (JSONObject post : posts) {
            String platform = firstNonEmpty(post, "platform", "provider", "network",
                    "channel", "channelName", "pageName");
            if (!platform.isEmpty()) {
                platform = platform.substring(0, 1).toUpperCase() + platform.substring(1);
            }
            String title = firstNonEmpty(post, "title", "caption", "message", "text",
                    "description", "name");
            title = title.replaceAll("\\s+", " ").trim();
            if (title.isEmpty()) title = "(caption নেই)";
            String date = prettyDate(firstNonEmpty(post, "publishedAt", "published_at",
                    "createdAt", "created_at", "date", "scheduledAt", "scheduled_at"));
            String status = firstNonEmpty(post, "status", "state");
            StringBuilder meta = new StringBuilder();
            if (!platform.isEmpty()) meta.append(platform);
            if (!date.isEmpty()) {
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append(date);
            }
            if (!status.isEmpty()) {
                if (meta.length() > 0) meta.append("  ·  ");
                meta.append(status);
            }
            String link = firstNonEmpty(post, "permalink", "permalink_url", "url",
                    "link", "postUrl", "post_url");
            String thumb = firstNonEmpty(post, "thumbnailUrl", "thumbnail_url",
                    "thumbnail", "imageUrl", "image_url", "image", "picture",
                    "full_picture", "mediaUrl", "media_url", "coverUrl", "cover_url");
            if (!thumb.startsWith("http")) thumb = "";
            cards.add(new String[]{thumb, clip(title, 180), meta.toString(), link});
        }
        return cards;
    }

    /**
     * Professional post list (YouTube style): one clean card per post —
     * 16:9 thumbnail on top, bold title (max 2 lines) below it, small meta
     * line under the title. Whole card taps through to the permalink.
     */
    private void addPostCardsCard(String header, List<String[]> cards, String rawSummary) {
        int cardWidth = (int) (getResources().getDisplayMetrics().widthPixels * 0.86);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.START;
        clp.setMargins(dp(4), dp(4), dp(4), dp(4));
        container.setLayoutParams(clp);

        TextView head = text(header, 14, 0xE6EDE9FF, true);
        head.setPadding(dp(2), dp(2), dp(2), dp(8));
        container.addView(head);

        int thumbHeight = (int) ((cardWidth - dp(24)) * 9f / 16f);
        for (final String[] card : cards) {
            final String thumbUrl = card[0];
            final String link = card[3];
            LinearLayout postCard = new LinearLayout(this);
            postCard.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CARD_COLOR);
            bg.setStroke(dp(1), CARD_STROKE);
            bg.setCornerRadius(dp(18));
            postCard.setBackground(bg);
            postCard.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.setMargins(0, 0, 0, dp(12));
            postCard.setLayoutParams(plp);

            if (!thumbUrl.isEmpty()) {
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, thumbHeight));
                iv.setOutlineProvider(new ViewOutlineProvider() {
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(14));
                    }
                });
                iv.setClipToOutline(true);
                iv.setBackgroundColor(CARD_ALT);
                postCard.addView(iv);
                loadThumbnail(iv, thumbUrl);
            } else {
                TextView placeholder = text("▶", 40, LIGHT_TEXT, true);
                placeholder.setGravity(Gravity.CENTER);
                placeholder.setBackground(gradient(0xFF7C3AED, 0xFFDB2777, dp(14)));
                placeholder.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, thumbHeight));
                postCard.addView(placeholder);
            }

            TextView title = text(card[1], 16, LIGHT_TEXT, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(dp(2), dp(10), dp(2), 0);
            postCard.addView(title);

            if (!card[2].isEmpty()) {
                TextView meta = text(card[2], 13, 0xFFB8B2D9, false);
                meta.setMaxLines(1);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                meta.setPadding(dp(2), dp(4), dp(2), dp(2));
                postCard.addView(meta);
            }

            if (link != null && !link.isEmpty()) {
                postCard.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
                        } catch (Exception ignored) {}
                    }
                });
            }
            container.addView(postCard);
        }

        final BubbleRef ref = new BubbleRef();
        ref.view = container;
        ref.textView = head;
        ref.mine = false;
        ref.rawText = rawSummary;
        bubbleRefs.add(ref);
        View.OnLongClickListener menu = new View.OnLongClickListener() {
            public boolean onLongClick(View v) { showMessageMenu(ref); return true; }
        };
        container.setOnLongClickListener(menu);
        head.setOnLongClickListener(menu);
        chatList.addView(container);
        scrollChatToBottom();
    }

    /** Tool result card: summary text + thumbnail images (tap = permalink). */
    private void addToolResultCard(String summary, List<String[]> thumbs) {
        LinearLayout cardView = new LinearLayout(this);
        cardView.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_COLOR);
        bg.setStroke(dp(1), CARD_STROKE);
        bg.setCornerRadius(dp(18));
        cardView.setBackground(bg);
        cardView.setPadding(dp(14), dp(10), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.82),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.START;
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        cardView.setLayoutParams(lp);

        TextView tv = text(summary, 15, LIGHT_TEXT, false);
        Linkify.addLinks(tv, Linkify.WEB_URLS);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        cardView.addView(tv);

        for (final String[] pair : thumbs) {
            final String thumbUrl = pair[0];
            final String link = pair[1];
            final ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(120));
            ilp.setMargins(0, dp(10), 0, 0);
            iv.setLayoutParams(ilp);
            iv.setOutlineProvider(new ViewOutlineProvider() {
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(14));
                }
            });
            iv.setClipToOutline(true);
            iv.setBackgroundColor(CARD_ALT);
            final String openUrl = (link != null && !link.isEmpty()) ? link : thumbUrl;
            iv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(openUrl)));
                    } catch (Exception ignored) {}
                }
            });
            cardView.addView(iv);
            loadThumbnail(iv, thumbUrl);
        }

        final BubbleRef ref = new BubbleRef();
        ref.view = cardView;
        ref.textView = tv;
        ref.mine = false;
        ref.rawText = summary;
        bubbleRefs.add(ref);
        View.OnLongClickListener menu = new View.OnLongClickListener() {
            public boolean onLongClick(View v) { showMessageMenu(ref); return true; }
        };
        cardView.setOnLongClickListener(menu);
        tv.setOnLongClickListener(menu);
        chatList.addView(cardView);
        scrollChatToBottom();
    }

    private void loadThumbnail(final ImageView iv, final String url) {
        Bitmap cached = thumbCache.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        new Thread(new Runnable() {
            public void run() {
                Bitmap bmp = null;
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(15000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)");
                    InputStream in = conn.getInputStream();
                    bmp = BitmapFactory.decodeStream(in);
                    in.close();
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
                final Bitmap result = bmp;
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (result != null) {
                            if (thumbCache.size() > 24) thumbCache.clear();
                            thumbCache.put(url, result);
                            iv.setImageBitmap(result);
                        } else {
                            iv.setVisibility(View.GONE); // fail gracefully
                        }
                    }
                });
            }
        }).start();
    }

    private void addFunctionResponse(JSONArray responses, String name, JSONObject result)
            throws Exception {
        JSONObject part = new JSONObject();
        JSONObject fr = new JSONObject();
        fr.put("name", name);
        fr.put("response", result);
        part.put("functionResponse", fr);
        responses.put(part);
    }

    private void finishResolve(JSONArray responses, int[] remaining, int depth,
                               String histKey, int gen) {
        if (gen != chatGeneration) return;
        remaining[0]--;
        if (remaining[0] <= 0) {
            try {
                JSONObject userTurn = new JSONObject();
                userTurn.put("role", "user");
                userTurn.put("parts", responses);
                historyFor(histKey).put(userTurn);
                saveConversations();
            } catch (Exception ignored) {}
            callGemini(depth + 1);
        }
    }

    // ---------- Voice (continuous: tap on, keeps listening, tap off) ----------
    private void setMicState(boolean listening) {
        voiceListening = listening;
        if (micButton != null) {
            micButton.setText(listening ? "⏹️" : "🎤");
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(listening ? 0xFFDC2626 : 0xFF7C3AED);
            micButton.setBackground(bg);
            if (micPulse != null) { micPulse.cancel(); micPulse = null; }
            micButton.setScaleX(1f);
            micButton.setScaleY(1f);
            if (listening) {
                micPulse = ObjectAnimator.ofFloat(micButton, "scaleX", 1f, 1.18f);
                micPulse.setDuration(550);
                micPulse.setRepeatMode(ValueAnimator.REVERSE);
                micPulse.setRepeatCount(ValueAnimator.INFINITE);
                micPulse.start();
            }
        }
        if (chatInput != null) {
            chatInput.setHint(listening ? "🎤 শুনছি… বলতেই থাকুন (বন্ধ করতে ⏹️ চাপ দিন)"
                    : "লিখুন বা voice দিন…");
        }
    }

    /** Sent text must never come back in next dictation. */
    private void clearVoiceDraft() {
        voiceCommittedText = "";
        if (voiceListening) {
            voiceGeneration++; // ignore in-flight partials of sent text
            try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) {}
            restartVoiceDelayed(500);
        }
    }

    /** User tapped off (or left the chat): stop now, keep already-heard text. */
    private void stopVoice() {
        if (!voiceListening && recognizer == null) return;
        voiceGeneration++;      // late callbacks from this session are ignored
        voiceRestartToken++;    // cancel any pending restart timer
        if (chatInput != null) {
            voiceCommittedText = chatInput.getText().toString().trim();
        }
        setMicState(false);
        try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) {}
        try { if (recognizer != null) recognizer.stopListening(); } catch (Exception ignored) {}
        final SpeechRecognizer old = recognizer;
        mainHandler.postDelayed(new Runnable() {
            public void run() {
                try { if (old != null) old.destroy(); } catch (Exception ignored) {}
                if (recognizer == old) recognizer = null;
            }
        }, 800);
    }

    private void destroyRecognizer() {
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) {}
        recognizer = null;
    }

    private void startVoice() {
        if (liveCall) return; // call = Gemini Live, not dictation
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this,ui( "🎤 Voice-এর জন্য microphone permission দিন"),
                    Toast.LENGTH_SHORT).show();
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        voiceLocaleIndex = isEn() ? VOICE_LOCALES.length-1
                : Math.min(prefs.getInt("voice_locale_index", 0),
                VOICE_LOCALES.length - 1);
        voiceClientErrorStreak = 0;
        voiceNetworkErrorStreak = 0;
        voiceRestartToken++;
        voiceCommittedText = liveCall ? "" : (chatInput == null ? ""
                : chatInput.getText().toString().trim());
        setMicState(true);
        if(!liveCall) Toast.makeText(this,ui( "🎤 Voice চালু — বলতেই থাকুন, বন্ধ করতে আবার mic চাপ দিন"),
                Toast.LENGTH_SHORT).show();
        startVoiceAttempt();
    }

    /** Restart listening while the toggle is ON (after each result / silence). */
    private void restartVoiceDelayed(long delayMs) {
        if (!voiceListening) return;
        final int gen = voiceGeneration;
        final int token = ++voiceRestartToken; // supersedes older timers
        mainHandler.postDelayed(new Runnable() {
            public void run() {
                if (voiceListening && gen == voiceGeneration
                        && token == voiceRestartToken) {
                    startVoiceAttempt();
                }
            }
        }, delayMs);
    }

    private void appendVoiceText(final String heardRaw, final boolean commit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(new Runnable() {
                public void run() { appendVoiceText(heardRaw, commit); }
            });
            return;
        }
        String heard = heardRaw == null ? "" : heardRaw.trim();
        String shown;
        if (!voiceCommittedText.isEmpty() && heard.startsWith(voiceCommittedText)) {
            shown = heard; // service returned cumulative text; don't duplicate
        } else {
            shown = voiceCommittedText.isEmpty() ? heard
                    : (heard.isEmpty() ? voiceCommittedText
                            : voiceCommittedText + " " + heard);
        }
        if (commit) voiceCommittedText = shown;
        if (chatInput != null) {
            chatInput.setText(shown);
            chatInput.setSelection(shown.length());
        }
    }

    // Spoken-language script + punctuation: bn -> । / ?, en -> . / ?
    private String punctuate(String t){
        if(t==null) return "";
        t=t.trim(); if(t.isEmpty()) return t;
        char last=t.charAt(t.length()-1);
        if(last=='।'||last=='.'||last=='!'||last=='?') return t;
        String m=t.toLowerCase(Locale.US);
        boolean q=containsAny(m,"কি ","কী ","কেন","কখন","কোথায়","কিভাবে","কীভাবে",
            "কত","কে ","কার","কোন","হবে কি","আছে কি","what","why","how","when",
            "where","who","which","can you","do you","is it");
        boolean bn=false;
        for(int i=0;i<t.length();i++) if(t.charAt(i)>=0x0980&&t.charAt(i)<=0x09FF) bn=true;
        if(!bn && t.length()>0) t=Character.toUpperCase(t.charAt(0))+t.substring(1);
        return t+(q?"?":(bn?"।":"."));
    }
    private void startVoiceAttempt() {
        if (!voiceListening) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setMicState(false);
            voiceIntentFallback();
            return;
        }
        // Reuse the recognizer across restarts (recreating every time causes
        // beeps and ERROR_RECOGNIZER_BUSY on many phones); it is destroyed
        // only on busy/client/network errors or when voice turns off.
        if (recognizer == null) {
            try {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            } catch (Exception e) {
                setMicState(false);
                voiceIntentFallback();
                return;
            }
        }
        final int gen = voiceGeneration;
        final boolean[] attemptDone = new boolean[]{false};
        try {
        recognizer.setRecognitionListener(new RecognitionListener() {
            public void onReadyForSpeech(Bundle p) {}
            public void onBeginningOfSpeech() {
                voiceClientErrorStreak = 0;
                voiceNetworkErrorStreak = 0;
            }
            public void onRmsChanged(float v) {}
            public void onBufferReceived(byte[] b) {}
            public void onEndOfSpeech() {}
            public void onError(int error) {
                if (attemptDone[0]) return;
                attemptDone[0] = true;
                if(liveCall) clearCallLiveBubble();
                if (gen == voiceGeneration && voiceListening) handleVoiceError(error);
            }
            public void onResults(Bundle results) {
                if (attemptDone[0]) return; // no duplicate final append
                attemptDone[0] = true;
                if (gen != voiceGeneration || !voiceListening) return;
                voiceClientErrorStreak = 0;
                voiceNetworkErrorStreak = 0;
                prefs.edit().putInt("voice_locale_index", voiceLocaleIndex).apply();
                ArrayList<String> matches = results == null ? null
                        : results.getStringArrayList(
                                SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()
                        && matches.get(0) != null && !matches.get(0).trim().isEmpty()) {
                    if(liveCall){ final String said=punctuate(matches.get(0).trim());
                        clearCallLiveBubble(); stopVoice();
                        if(!said.isEmpty()) sendMessage(said);
                        else resumeCallListening();
                        return; }
                    appendVoiceText(punctuate(matches.get(0).trim()), true);
                }
                // Keep listening until the user taps the mic off.
                restartVoiceDelayed(400);
            }
            public void onPartialResults(Bundle partial) {
                if (attemptDone[0]) return; // late partial must not duplicate
                if (gen != voiceGeneration || !voiceListening) return;
                ArrayList<String> matches = partial == null ? null
                        : partial.getStringArrayList(
                                SpeechRecognizer.RESULTS_RECOGNITION);
                if (matches != null && !matches.isEmpty()) {
                    if(liveCall) showCallLiveText(matches.get(0));
                    else appendVoiceText(matches.get(0), false);
                }
            }
            public void onEvent(int type, Bundle params) {}
        });
        } catch (Exception e) {
            destroyRecognizer();
            restartVoiceDelayed(500);
            return;
        }
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        String locale = VOICE_LOCALES[Math.min(voiceLocaleIndex, VOICE_LOCALES.length - 1)];
        if (!locale.isEmpty()) {
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale);
        }
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        long silence = liveCall ? 700L : 1400L; // call: send fast after speech ends
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silence);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silence);
        intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, liveCall?500L:1000L);
        intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try {
            recognizer.startListening(intent);
        } catch (Exception e) {
            destroyRecognizer();
            if (++voiceClientErrorStreak >= 3) {
                voiceClientErrorStreak = 0;
                setMicState(false);
                voiceIntentFallback();
            } else {
                restartVoiceDelayed(500);
            }
        }
    }

    private void handleVoiceError(int error) {
        if (!voiceListening) return; // user already tapped off
        // Language not supported -> bn-BD, then bn-IN, then device default.
        if ((error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                && voiceLocaleIndex < VOICE_LOCALES.length - 1) {
            voiceLocaleIndex++;
            destroyRecognizer();
            restartVoiceDelayed(300);
            return;
        }
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                // Silence / nothing understood: keep listening, no toast spam.
                // Recognizer is reused; just restart after a short pause.
                restartVoiceDelayed(400);
                return;
            case SpeechRecognizer.ERROR_CLIENT:
                // Repeated client errors mean the service is broken on this
                // phone; don't loop forever — fall back to the system dialog.
                destroyRecognizer();
                if (++voiceClientErrorStreak >= 3) {
                    voiceClientErrorStreak = 0;
                    setMicState(false);
                    voiceIntentFallback();
                } else {
                    restartVoiceDelayed(500);
                }
                return;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                destroyRecognizer();
                restartVoiceDelayed(500);
                return;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER:
                destroyRecognizer();
                if (++voiceNetworkErrorStreak >= 4) {
                    voiceNetworkErrorStreak = 0;
                    setMicState(false);
                    Toast.makeText(this,ui(
                            "ইন্টারনেটে সমস্যা — voice-এর জন্য net লাগবে। "
                            + "Net ঠিক করে আবার mic চাপ দিন।"),
                            Toast.LENGTH_LONG).show();
                } else {
                    restartVoiceDelayed(2000);
                }
                return;
            default:
                break;
        }
        // Hard errors: turn the toggle off and explain in Bengali.
        setMicState(false);
        destroyRecognizer();
        String msg;
        switch (error) {
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                msg = "Microphone permission নেই — Settings > Apps > ChatM Social > Permissions থেকে Microphone চালু করুন"; break;
            case SpeechRecognizer.ERROR_AUDIO:
                msg = "Microphone-এ সমস্যা হচ্ছে, অন্য app mic ব্যবহার করছে কিনা দেখুন"; break;
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                msg = "এই ফোনে বাংলা voice নেই — Google app-এর voice typing settings থেকে বাংলা (বাংলাদেশ) download করুন"; break;
            default:
                msg = "Voice কাজ করল না, আবার try করুন। বারবার হলে Google app update করে voice typing চালু করুন"; break;
        }
        Toast.makeText(this,ui( msg), Toast.LENGTH_LONG).show();
    }

    /** Fallback: system voice dialog when no RecognitionService is bound. */
    private void voiceIntentFallback() {
        setMicState(false);
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "বলো…");
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            startActivityForResult(intent, REQ_VOICE_INTENT);
        } catch (Exception e) {
            Toast.makeText(this,ui(
                    "এই ফোনে voice service নেই। Google app install/update করে "
                    + "Settings-এ voice typing চালু করুন, তাহলে voice কাজ করবে।"),
                    Toast.LENGTH_LONG).show();
        }
    }

    // ---------- Activity results ----------
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE_INTENT) {
            if (resultCode == RESULT_OK && data != null && chatInput != null) {
                ArrayList<String> matches = data.getStringArrayListExtra(
                        RecognizerIntent.EXTRA_RESULTS);
                if (matches != null && !matches.isEmpty()) {
                    String old = chatInput.getText().toString().trim();
                    String shown = old.isEmpty() ? matches.get(0)
                            : old + " " + matches.get(0);
                    chatInput.setText(shown);
                    chatInput.setSelection(shown.length());
                }
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        if (requestCode == REQ_MEDIA) {
            composerMediaUri = uri.toString();
            String mime = getContentResolver().getType(uri);
            composerMediaMime = mime == null ? "" : mime;
            composerMediaType = composerMediaMime.startsWith("video/")
                    ? "video" : "image";
            composerMediaName = "";
            composerMediaSize = 0;
            Cursor cursor = null;
            try {
                cursor = getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (nameIdx >= 0) composerMediaName = cursor.getString(nameIdx);
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        composerMediaSize = cursor.getLong(sizeIdx);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cursor != null) cursor.close();
            }
            if (composerMediaName == null || composerMediaName.isEmpty()) {
                composerMediaName = "video".equals(composerMediaType)
                        ? "video.mp4" : "photo.jpg";
            }
            refreshComposerMedia();
        } else if (requestCode == REQ_PROFILE_PIC) {
            prefs.edit().putString("profile_uri", uri.toString()).apply();
            showProfile();
        } else if (requestCode == REQ_CHAT_FILE) {
            try {
                String name = "file.txt"; long size = 0;
                Cursor cur = null;
                try {
                    cur = getContentResolver().query(uri,
                            new String[]{OpenableColumns.DISPLAY_NAME,
                                    OpenableColumns.SIZE}, null, null, null);
                    if (cur != null && cur.moveToFirst()) {
                        int ni = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        int si = cur.getColumnIndex(OpenableColumns.SIZE);
                        if (ni >= 0) name = cur.getString(ni);
                        if (si >= 0 && !cur.isNull(si)) size = cur.getLong(si);
                    }
                } catch (Exception ignored) {
                } finally { if (cur != null) cur.close(); }
                String mime = getContentResolver().getType(uri);
                if (mime == null) mime = mimeForExt(extOf(name));
                if (mime.startsWith("image/")) {
                    Bitmap bmp = loadBitmap(uri, 1024);
                    if (bmp == null) throw new Exception("ছবি পড়া গেল না");
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
                    pendingImage = out.toByteArray();
                    pendingImageMime = "image/jpeg"; pendingFileBytes = null;
                    attachLabel.setText(ui("🖼️ " + name + " attach হয়েছে — এখন message পাঠান"));
                } else {
                    // All file types attachable. Text/PDF: content read.
                    // Audio/video/PDF: bytes sent to AI. Other binary:
                    // attached with name/type/size so AI knows the file.
                    if (size > 8_000_000) throw new Exception(ui("File অনেক বড় (8MB-এর বেশি)"));
                    InputStream in = getContentResolver().openInputStream(uri);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > 8_000_000) break;
                    }
                    in.close();
                    byte[] bytes = out.toByteArray();
                    if (bytes.length > 8_000_000)
                        throw new Exception(ui("File অনেক বড় (8MB-এর বেশি)"));
                    String ext = extOf(name);
                    boolean textLike = mime.startsWith("text/")
                            || "application/json".equals(mime)
                            || ext.matches("txt|md|csv|json|srt|vtt|log|xml|html|htm|java|kt|js|ts|py|c|cpp|h|css|yml|yaml|ini");
                    String text;
                    if ("pdf".equals(ext)) {
                        text = extractPdfText(bytes);
                        if (text == null || text.trim().isEmpty())
                            text = "[PDF file: " + name + "]";
                        pendingFileBytes = bytes;
                    } else if (textLike) {
                        text = new String(bytes, "UTF-8");
                        pendingFileBytes = null;
                    } else {
                        text = "[Attached file: " + name + " · " + mime + " · "
                                + bytes.length + " bytes]";
                        pendingFileBytes = (mime.startsWith("audio/")
                                || mime.startsWith("video/")) ? bytes : null;
                    }
                    pendingFileName = name;
                    pendingFileText = text;
                    pendingFileMime = mime;
                    attachLabel.setText(ui("📎 " + name + " attach হয়েছে — এখন message পাঠান"));
                }
            } catch (Exception e) {
                Toast.makeText(this,ui( "❌ " + e.getMessage()), Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_CHAT_IMAGE) {
            try {
                Bitmap bmp = loadBitmap(uri, 1024);
                if (bmp == null) throw new Exception("ছবি পড়া গেল না");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
                pendingImage = out.toByteArray();
                pendingImageMime = "image/jpeg";
                attachLabel.setText(ui("🖼️ ছবি attach হয়েছে — এখন message পাঠান"));
            } catch (Exception e) {
                Toast.makeText(this,ui( "❌ " + e.getMessage()), Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_AUDIO) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (livePendingPermission && liveCall) {
                    livePendingPermission = false; startGeminiLive();
                } else startVoice();
            } else if (!shouldShowRequestPermissionRationale(
                    Manifest.permission.RECORD_AUDIO)) {
                Toast.makeText(this,ui(
                        "Microphone permission বন্ধ করা আছে — Settings > Apps > "
                        + "ChatM Social > Permissions থেকে Microphone চালু করুন"),
                        Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this,ui(
                        "Microphone permission ছাড়া voice হবে না — আবার mic চাপ দিয়ে Allow করুন"),
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Picture-in-Picture when leaving with the browser visible, so
        // video keeps playing in a floating window.
        try {
            if (Build.VERSION.SDK_INT >= 26 && browserTool != null
                    && browserTool.isOpenForPip()) {
                android.app.PictureInPictureParams params =
                        new android.app.PictureInPictureParams.Builder()
                        .setAspectRatio(new android.util.Rational(16, 9))
                        .build();
                enterPictureInPictureMode(params);
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onPause() {
        try { AdManager.get(this).pauseBanner(); } catch (Exception ignored) { }
        // Leaving the app (or opening picker/dialog) stops listening.
        // Browser is deliberately NOT paused: music/video keep playing
        // in background (BrowserService foreground + keep-alive JS).
        if (browserTool != null) browserTool.onAppPause();
        if (!liveCall) stopVoice();
        else pauseLiveInstantTranscript(); // Gemini transcript continues in background
        super.onPause();
    }

    @Override
    protected void onResume() {
        try { AdManager.get(this).resumeBanner(); } catch (Exception ignored) { }
        super.onResume();
        if (browserTool != null) browserTool.onAppResume();
        if (liveCall) startLiveInstantTranscript();
    }

    @Override
    protected void onDestroy() {
        try { AdManager.get(this).destroyBanner(); } catch (Exception ignored) { }
        voiceGeneration++;
        if (geminiLive != null) { geminiLive.stop(); geminiLive = null; }
        LiveCallService.stop(this);
        stopLiveInstantTranscript();
        setMicState(false);
        destroyRecognizer();
        super.onDestroy();
    }
}
