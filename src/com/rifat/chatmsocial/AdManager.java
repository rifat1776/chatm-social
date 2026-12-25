package com.rifat.chatmsocial;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.ump.ConsentForm;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.FormError;
import com.google.android.ump.UserMessagingPlatform;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Google AdMob ads (v4.3) — small and few, per Rifat's instruction:
 *  - NO ad on app entry / home.
 *  - Tapping the "Chat" card may show ONE interstitial, frequency-capped
 *    (max 1 per 3 minutes, max 5 per day), plus a small banner at the
 *    top of the Chat screen only.
 *
 * Real AdMob IDs (Rifat's account, 2026-12-25): App ID in
 * AndroidManifest.xml, interstitial unit below. No real banner unit
 * yet, so the banner stays hidden until one is created and its ID is
 * put in BANNER_UNIT_ID. Never click your own live ads (invalid
 * traffic can close the account).
 */
public class AdManager {

    public static final String APP_ID =
            "ca-app-pub-8520812802857145~9781205259";
    // No real banner unit yet: empty = banner hidden.
    private static final String BANNER_UNIT_ID = "";
    private static final String INTERSTITIAL_UNIT_ID =
            "ca-app-pub-8520812802857145/7098880799";      // real interstitial

    private static final long MIN_GAP_MS = 3L * 60 * 1000; // 1 per 3 min
    private static final int MAX_PER_DAY = 5;

    private static AdManager instance;

    private final Activity activity;
    private final SharedPreferences prefs;
    private boolean consentDone;
    private boolean adsReady;
    private boolean initializing;
    private InterstitialAd interstitial;
    private boolean interstitialLoading;
    private AdView bannerView;

    private AdManager(Activity activity) {
        this.activity = activity;
        this.prefs = activity.getSharedPreferences("chatm", Context.MODE_PRIVATE);
    }

    public static synchronized AdManager get(Activity activity) {
        if (instance == null || instance.activity != activity) {
            instance = new AdManager(activity);
        }
        return instance;
    }

    /**
     * UMP consent first (form only if Google requires it for this user),
     * then MobileAds init + preload one interstitial. Safe to call often;
     * shows nothing by itself. Call after home is shown, not as an entry ad.
     */
    public void prepare() {
        if (adsReady || initializing) return;
        initializing = true;
        try {
            ConsentInformation consent = UserMessagingPlatform
                    .getConsentInformation(activity);
            ConsentRequestParameters params = new ConsentRequestParameters
                    .Builder().build();
            consent.requestConsentInfoUpdate(activity, params,
                    new ConsentInformation.OnConsentInfoUpdateSuccessListener() {
                        public void onConsentInfoUpdateSuccess() {
                            UserMessagingPlatform.loadAndShowConsentFormIfRequired(
                                    activity,
                                    new ConsentForm.OnConsentFormDismissedListener() {
                                        public void onConsentFormDismissed(FormError e) {
                                            consentDone = true;
                                            maybeInitAds();
                                        }
                                    });
                            // If no form is required the callback above may
                            // still fire; also try init when already allowed.
                            if (consent.canRequestAds()) {
                                consentDone = true;
                                maybeInitAds();
                            }
                        }
                    },
                    new ConsentInformation.OnConsentInfoUpdateFailureListener() {
                        public void onConsentInfoUpdateFailure(FormError e) {
                            // Consent check failed (offline etc.): do not block
                            // the app; ads simply stay off this session.
                            initializing = false;
                        }
                    });
        } catch (Exception e) {
            initializing = false;
        }
    }

    private void maybeInitAds() {
        if (adsReady || !consentDone) return;
        try {
            ConsentInformation consent = UserMessagingPlatform
                    .getConsentInformation(activity);
            if (!consent.canRequestAds()) { initializing = false; return; }
        } catch (Exception ignored) { }
        MobileAds.initialize(activity,
                new com.google.android.gms.ads.initialization.OnInitializationCompleteListener() {
                    public void onInitializationComplete(
                            com.google.android.gms.ads.initialization.InitializationStatus status) {
                        adsReady = true;
                        initializing = false;
                        loadInterstitial();
                    }
                });
    }

    private void loadInterstitial() {
        if (!adsReady || interstitial != null || interstitialLoading) return;
        interstitialLoading = true;
        InterstitialAd.load(activity, INTERSTITIAL_UNIT_ID,
                new AdRequest.Builder().build(),
                new InterstitialAdLoadCallback() {
                    @Override
                    public void onAdLoaded(InterstitialAd ad) {
                        interstitial = ad;
                        interstitialLoading = false;
                    }
                    @Override
                    public void onAdFailedToLoad(LoadAdError error) {
                        interstitial = null;
                        interstitialLoading = false;
                    }
                });
    }

    private boolean capAllows() {
        long now = System.currentTimeMillis();
        long last = prefs.getLong("ad_last_shown", 0);
        if (now - last < MIN_GAP_MS) return false;
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .format(new Date(now));
        int count = today.equals(prefs.getString("ad_day", ""))
                ? prefs.getInt("ad_day_count", 0) : 0;
        return count < MAX_PER_DAY;
    }

    private void recordShown() {
        long now = System.currentTimeMillis();
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .format(new Date(now));
        int count = today.equals(prefs.getString("ad_day", ""))
                ? prefs.getInt("ad_day_count", 0) : 0;
        prefs.edit().putLong("ad_last_shown", now)
                .putString("ad_day", today)
                .putInt("ad_day_count", count + 1).apply();
    }

    /**
     * Called when the user taps the "Chat" card. Shows one interstitial
     * if loaded and the frequency cap allows; otherwise does nothing
     * (chat opens immediately, never blocked waiting for an ad).
     */
    public void onChatOpened() {
        prepare();
        if (!adsReady) return;
        if (interstitial == null) { loadInterstitial(); return; }
        if (!capAllows()) return;
        final InterstitialAd ad = interstitial;
        interstitial = null;
        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override public void onAdDismissedFullScreenContent() {
                loadInterstitial();
            }
            @Override public void onAdFailedToShowFullScreenContent(
                    com.google.android.gms.ads.AdError e) {
                loadInterstitial();
            }
        });
        recordShown();
        ad.show(activity);
    }

    /**
     * Small banner for the top of the Chat screen only. Returns a view
     * the caller adds; loads only when ads are ready/consented. If ads
     * are not ready yet it retries shortly via prepare().
     */
    public AdView createChatBanner() {
        if (BANNER_UNIT_ID.isEmpty()) {
            AdView empty = new AdView(activity);
            empty.setVisibility(android.view.View.GONE);
            return empty;
        }
        prepare();
        if (bannerView != null && bannerView.getParent() != null) {
            ((ViewGroup) bannerView.getParent()).removeView(bannerView);
        }
        bannerView = new AdView(activity);
        bannerView.setAdSize(AdSize.BANNER); // small 320x50
        bannerView.setAdUnitId(BANNER_UNIT_ID);
        bannerView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (adsReady) {
            bannerView.loadAd(new AdRequest.Builder().build());
        } else {
            // Load once init finishes (poll briefly, max ~10s).
            final AdView view = bannerView;
            final android.os.Handler h =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            final int[] tries = {0};
            Runnable retry = new Runnable() {
                public void run() {
                    if (adsReady) {
                        view.loadAd(new AdRequest.Builder().build());
                    } else if (++tries[0] < 20 && view.getParent() != null) {
                        h.postDelayed(this, 500);
                    }
                }
            };
            h.postDelayed(retry, 500);
        }
        return bannerView;
    }

    public void pauseBanner() { if (bannerView != null) bannerView.pause(); }
    public void resumeBanner() { if (bannerView != null) bannerView.resume(); }
    public void destroyBanner() {
        if (bannerView != null) { bannerView.destroy(); bannerView = null; }
    }
}
