package com.rifat.chatmsocial;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * In-app update check (v4.3): GitHub Releases of rifat1776/chatm-social.
 * Settings card button "Checking for update" + quiet auto-check when
 * Settings opens. If a newer release exists, downloads its APK with
 * DownloadManager and opens the installer (asks install permission).
 */
public class UpdateChecker {

    private static final String LATEST_API =
            "https://api.github.com/repos/rifat1776/chatm-social/releases/latest";

    public interface Callback {
        void onResult(boolean updateAvailable, String latestVersion,
                      String apkUrl, String message);
        /** Download progress: percent 0-100, bytes so far / total (-1 unknown). */
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    public static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Compare dotted versions: >0 if a newer than b. */
    static int compareVersions(String a, String b) {
        String[] pa = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] pb = b.replaceAll("[^0-9.]", "").split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length && !pa[i].isEmpty()
                    ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty()
                    ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    public static void check(final Activity activity, final Callback cb) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    HttpURLConnection conn = (HttpURLConnection)
                            new URL(LATEST_API).openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(10000);
                    conn.setRequestProperty("Accept",
                            "application/vnd.github+json");
                    conn.setRequestProperty("User-Agent", "ChatM-Social");
                    int code = conn.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    JSONObject rel = new JSONObject(sb.toString());
                    String tag = rel.optString("tag_name", "");
                    String latest = tag.startsWith("v") || tag.startsWith("V")
                            ? tag.substring(1) : tag;
                    String apkUrl = "";
                    JSONArray assets = rel.optJSONArray("assets");
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            if (name.toLowerCase().endsWith(".apk")) {
                                apkUrl = a.optString("browser_download_url", "");
                                break;
                            }
                        }
                    }
                    final String current = currentVersion(activity);
                    final boolean newer = !latest.isEmpty()
                            && compareVersions(latest, current) > 0;
                    final String fLatest = latest;
                    final String fUrl = apkUrl;
                    activity.runOnUiThread(new Runnable() {
                        public void run() {
                            if (newer && !fUrl.isEmpty()) {
                                cb.onResult(true, fLatest, fUrl,
                                        "🎉 নতুন update আছে: v" + fLatest
                                                + " (এখন v" + current + ")");
                            } else if (newer) {
                                cb.onResult(false, fLatest, "",
                                        "নতুন version v" + fLatest
                                                + " আছে, কিন্তু APK পাওয়া যায়নি");
                            } else {
                                cb.onResult(false, fLatest, "",
                                        "✅ আপনি latest version-এ আছো (v"
                                                + current + ")");
                            }
                        }
                    });
                } catch (final Exception e) {
                    activity.runOnUiThread(new Runnable() {
                        public void run() {
                            cb.onResult(false, "", "",
                                    "❌ Update check হয়নি — internet দেখুন");
                        }
                    });
                }
            }
        }).start();
    }

    /**
     * Download the APK and open installer when done. Returns status text
     * via callback message (updateAvailable=true when install launched).
     */
    public static void downloadAndInstall(final Activity activity,
                                          final String apkUrl,
                                          final String version,
                                          final Callback cb) {
        // Install permission (Android 8+): send user to allow it first.
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
            } catch (Exception ignored) { }
            cb.onResult(false, version, apkUrl,
                    "আগে \"Install unknown apps\" allow করুন, তারপর আবার চাপ দিন");
            return;
        }
        final String fileName = "ChatM-Social-v" + version + ".apk";
        File dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = activity.getFilesDir();
        final File outFile = new File(dir, fileName);
        if (outFile.exists()) outFile.delete();

        DownloadManager.Request req =
                new DownloadManager.Request(Uri.parse(apkUrl));
        req.setTitle("ChatM Social v" + version);
        req.setDescription("Update download হচ্ছে…");
        req.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        req.setDestinationUri(Uri.fromFile(outFile));
        req.setMimeType("application/vnd.android.package-archive");
        final DownloadManager dm = (DownloadManager)
                activity.getSystemService(Context.DOWNLOAD_SERVICE);
        final long downloadId = dm.enqueue(req);
        final boolean[] finished = {false};
        cb.onProgress(0, 0, -1);
        cb.onResult(false, version, apkUrl, "⬇️ Download হচ্ছে… 0%");
        // Poll DownloadManager for percent progress (bytes/total).
        new Thread(new Runnable() {
            public void run() {
                int lastPercent = -1;
                while (!finished[0]) {
                    try { Thread.sleep(350); } catch (Exception ignored) { }
                    if (finished[0]) break;
                    Cursor c = null;
                    try {
                        c = dm.query(new DownloadManager.Query()
                                .setFilterById(downloadId));
                        if (c == null || !c.moveToFirst()) continue;
                        int status = c.getInt(c.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_STATUS));
                        final long done = c.getLong(c.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                        final long total = c.getLong(c.getColumnIndexOrThrow(
                                DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                        if (status == DownloadManager.STATUS_SUCCESSFUL
                                || status == DownloadManager.STATUS_FAILED) {
                            break;
                        }
                        if (total > 0) {
                            int pct = (int) Math.min(99,
                                    Math.max(0, done * 100 / total));
                            if (pct != lastPercent) {
                                lastPercent = pct;
                                final int fPct = pct;
                                activity.runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (!finished[0]
                                                && !activity.isFinishing()) {
                                            cb.onProgress(fPct, done, total);
                                        }
                                    }
                                });
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (c != null) c.close();
                    }
                }
            }
        }).start();

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long id = intent.getLongExtra(
                        DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != downloadId) return;
                finished[0] = true;
                try { activity.unregisterReceiver(this); }
                catch (Exception ignored) { }
                boolean ok = false;
                Cursor c = dm.query(new DownloadManager.Query()
                        .setFilterById(downloadId));
                if (c != null && c.moveToFirst()) {
                    int status = c.getInt(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_STATUS));
                    ok = status == DownloadManager.STATUS_SUCCESSFUL;
                    c.close();
                }
                if (ok && outFile.exists()) {
                    cb.onProgress(100, outFile.length(), outFile.length());
                    installApk(activity, outFile);
                    cb.onResult(true, version, apkUrl,
                            "📦 Download শেষ (100%) — Install চাপ দিন");
                } else {
                    cb.onResult(false, version, apkUrl,
                            "❌ Download হয়নি — আবার try করুন");
                }
            }
        };
        IntentFilter filter =
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(receiver, filter,
                    Context.RECEIVER_EXPORTED);
        } else {
            activity.registerReceiver(receiver, filter);
        }
    }

    private static void installApk(Activity activity, File apk) {
        Uri uri = FileProvider.getUriForFile(activity,
                activity.getPackageName() + ".fileprovider", apk);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        activity.startActivity(intent);
    }
}
