package com.rifat.chatmsocial;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.AudioManager;
import android.media.AudioFocusRequest;
import android.media.AudioAttributes;
import android.net.wifi.WifiManager;

/** Keeps browser media (YouTube/music) alive while minimized/background. */
public class BrowserService extends Service {
    // Actions wired by BrowserTool so notification / lock-screen media
    // controls can restart playback (the reliable recovery path when a
    // site pauses on minimize).
    public static volatile Runnable playAction;
    public static volatile Runnable pauseAction;
    public static volatile Runnable stopAction;
    public static void setActions(Runnable play, Runnable pause, Runnable stop) {
        playAction = play; pauseAction = pause; stopAction = stop;
    }
    private PowerManager.WakeLock wakeLock;
    private MediaSession mediaSession;
    private AudioFocusRequest focusRequest;
    private WifiManager.WifiLock wifiLock;

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, BrowserService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }
    public static void stop(Context c) {
        try { c.stopService(new Intent(c, BrowserService.class)); } catch (Exception ignored) {}
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? null : intent.getAction();
        if ("com.rifat.chatmsocial.BROWSER_PLAY".equals(act)) {
            if (playAction != null) playAction.run();
        } else if ("com.rifat.chatmsocial.BROWSER_PAUSE".equals(act)) {
            if (pauseAction != null) pauseAction.run();
        } else if ("com.rifat.chatmsocial.BROWSER_STOP".equals(act)) {
            if (stopAction != null) stopAction.run();
            stopSelf();
            return START_NOT_STICKY;
        }
        String channelId = "browser_playback";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(new NotificationChannel(channelId,
                        "Browser playback", NotificationManager.IMPORTANCE_LOW));
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 7, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);
        b.setContentTitle("🌐 Browser চলছে")
                .setContentText("গান/video background-এ চলবে — ফিরতে tap করুন")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(pi).setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        String[] acts = {"▶ Play", "⏸ Pause", "✕ Stop"};
        String[] codes = {"BROWSER_PLAY", "BROWSER_PAUSE", "BROWSER_STOP"};
        for (int i = 0; i < acts.length; i++) {
            Intent ai = new Intent(this, BrowserService.class);
            ai.setAction("com.rifat.chatmsocial." + codes[i]);
            PendingIntent api = PendingIntent.getService(this, 20 + i, ai,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_play, acts[i], api).build());
        }
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(7101, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(7101, n);
        } catch (Exception e) {
            try {
                if (Build.VERSION.SDK_INT >= 29)
                    startForeground(7101, n,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(7101, n);
            } catch (Exception ignored) {
                try { startForeground(7101, n); } catch (Exception ignored2) {}
            }
        }
        try {
            if (mediaSession == null) {
                mediaSession = new MediaSession(this, "ChatM Browser");
                mediaSession.setMetadata(new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, "ChatM Browser")
                        .build());
            }
            mediaSession.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { if (playAction != null) playAction.run(); }
                @Override public void onPause() { if (pauseAction != null) pauseAction.run(); }
                @Override public void onStop() { if (stopAction != null) stopAction.run(); }
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
            mediaSession.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_STOP
                            | PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING,
                            PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build());
            mediaSession.setActive(true);
        } catch (Exception ignored) {}
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChatM:browser");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(); // held while service runs, released in onDestroy
            }
        } catch (Exception ignored) {}
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null && focusRequest == null) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                            public void onAudioFocusChange(int f) { /* never pause browser media */ }
                        }).build();
                am.requestAudioFocus(focusRequest);
            }
        } catch (Exception ignored) {}
        try {
            WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(WIFI_SERVICE);
            if (wm != null && (wifiLock == null || !wifiLock.isHeld())) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ChatM:browser");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception ignored) {}
        return START_STICKY;
    }

    @Override public void onDestroy() {
        try { if (mediaSession != null) { mediaSession.setActive(false); mediaSession.release(); } } catch (Exception ignored) {}
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) {}
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null && focusRequest != null) am.abandonAudioFocusRequest(focusRequest);
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}
