package com.rifat.chatmsocial;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Upload debug log (v3.5): internal file, viewable/copyable in Settings. */
public class DebugLog {
    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "upload-debug.log");
    }

    public static synchronized void log(Context c, String msg) {
        try {
            String clean = redact(msg == null ? "" : msg);
            String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date()) + "  " + clean + "\n";
            File f = file(c);
            // Keep last ~150 KB.
            if (f.exists() && f.length() > 150000) {
                String old = read(c);
                String tail = old.length() > 80000
                        ? old.substring(old.length() - 80000) : old;
                FileOutputStream out = new FileOutputStream(f, false);
                out.write(tail.getBytes("UTF-8"));
                out.close();
            }
            FileOutputStream out = new FileOutputStream(f, true);
            out.write(line.getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {}
    }

    /** Strip tokens and signed-URL query strings before logging. */
    public static String redact(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?i)(bearer\\s+)[A-Za-z0-9._\\-]+", "$1***");
        s = s.replaceAll("(?i)(rz_live_|sk-|ghp_)[A-Za-z0-9._\\-]+", "***");
        s = s.replaceAll("(https?://[^\\s\"']+)\\?[^\\s\"']+", "$1?<signed>");
        if (s.length() > 4000) s = s.substring(0, 4000) + "…[truncated]";
        return s;
    }

    public static synchronized String read(Context c) {
        try {
            File f = file(c);
            if (!f.exists()) return "";
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 200000)];
            int n = in.read(buf);
            in.close();
            return n > 0 ? new String(buf, 0, n, "UTF-8") : "";
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized void clear(Context c) {
        try { file(c).delete(); } catch (Exception ignored) {}
    }
}
