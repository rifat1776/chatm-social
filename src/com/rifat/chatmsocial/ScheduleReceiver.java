package com.rifat.chatmsocial;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fires at a locally-scheduled post's time: publishes through the MCP
 * server (PublishEngine), updates the stored post status, and notifies.
 * Also re-arms alarms after reboot.
 */
public class ScheduleReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            PublishEngine.rescheduleAll(context);
            return;
        }
        final long postId = intent == null ? 0 : intent.getLongExtra("post_id", 0);
        if (postId == 0) return;
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            public void run() {
                try {
                    publishDue(context, postId);
                } finally {
                    pending.finish();
                }
            }
        }).start();
    }

    private void publishDue(Context context, long postId) {
        SharedPreferences prefs = context.getSharedPreferences("chatm", Context.MODE_PRIVATE);
        JSONObject post = null;
        try {
            String json = prefs.getString("local_posts_json", "");
            JSONArray posts = (json == null || json.isEmpty())
                    ? new JSONArray() : new JSONArray(json);
            for (int i = 0; i < posts.length(); i++) {
                JSONObject o = posts.optJSONObject(i);
                if (o != null && o.optLong("id") == postId) { post = o; break; }
            }
        } catch (Exception ignored) {}
        if (post == null || !"scheduled".equals(post.optString("status"))) return;

        PublishEngine engine = new PublishEngine(context);
        try {
            String summary = engine.publish(post, false);
            updatePost(prefs, postId, "published", summary, "");
            PublishEngine.notify(context, "✅ Post publish হয়েছে", summary);
        } catch (PublishEngine.MediaUnsupportedException e) {
            updatePost(prefs, postId, "failed", "",
                    e.getMessage() + " Caption-only publish করতে app খুলে Publish চাপো।");
            PublishEngine.notify(context, "❌ Scheduled post হয়নি",
                    e.getMessage());
        } catch (Exception e) {
            updatePost(prefs, postId, "failed", "", String.valueOf(e.getMessage()));
            PublishEngine.notify(context, "❌ Scheduled post হয়নি",
                    String.valueOf(e.getMessage()));
        }
    }

    private void updatePost(SharedPreferences prefs, long postId,
                            String status, String result, String error) {
        try {
            String json = prefs.getString("local_posts_json", "");
            JSONArray posts = (json == null || json.isEmpty())
                    ? new JSONArray() : new JSONArray(json);
            for (int i = 0; i < posts.length(); i++) {
                JSONObject o = posts.optJSONObject(i);
                if (o != null && o.optLong("id") == postId) {
                    o.put("status", status);
                    if (!result.isEmpty()) o.put("publish_result", result);
                    if (!error.isEmpty()) o.put("publish_error", error);
                    break;
                }
            }
            prefs.edit().putString("local_posts_json", posts.toString()).apply();
        } catch (Exception ignored) {}
    }
}
