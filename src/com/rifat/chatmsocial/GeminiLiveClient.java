package com.rifat.chatmsocial;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Real Gemini Live voice: server mints a short-lived ephemeral token
 * (/live-token, keys stay on server), app connects directly to Gemini
 * BidiGenerateContentConstrained. Mic PCM16 16kHz, speaker PCM16 24kHz,
 * transcripts shown instantly in chat. Female voice Aoede by default.
 */
final class GeminiLiveClient {
    interface Listener {
        void onReady(String model);
        void onInputText(String text, boolean finished);
        void onOutputText(String text, boolean finished);
        void onTurnComplete();
        void onInterrupted();
        void onModelAudio();
        void onError(String message);
        void onClosed();
    }

    private static final String HOST = "chatm-server.rifathossainraa17.workers.dev";
    private static final String GOOGLE_HOST = "generativelanguage.googleapis.com";
    private final Context ctx;
    private final Listener listener;
    private volatile boolean running = false;
    private volatile boolean ready = false;
    private SSLSocket socket;
    private OutputStream out;
    private final Object writeLock = new Object();
    private AudioRecord recorder;
    private AudioTrack track;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;
    private AutomaticGainControl agc;
    private AudioManager audioManager;
    private int prevAudioMode = AudioManager.MODE_NORMAL;
    private boolean prevSpeakerphone = false;
    private boolean audioModeSet = false;
    // Half-duplex echo gate: while the model is speaking (and a short
    // tail after playback ends) the mic sends silence, so the speaker's
    // own voice can never reach Gemini as "user speech" even when the
    // phone's hardware AEC is weak (loudspeaker echo).
    private volatile boolean modelTurnActive = false;
    private volatile long gateUntilMs = 0;
    private volatile long lastModelAudioMs = 0;
    private final LinkedBlockingQueue<byte[]> playQueue = new LinkedBlockingQueue<byte[]>(240);
    private final SecureRandom random = new SecureRandom();
    private volatile boolean errorSent = false;
    private volatile boolean muted = false;
    void setMuted(boolean m) { muted = m; }
    boolean isMuted() { return muted; }

    GeminiLiveClient(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    boolean isRunning() { return running; }

    void start(final String voice, final String lang, final String userId,
               final String recentContext) {
        if (running) return;
        running = true; ready = false; errorSent = false;
        new Thread(new Runnable() { public void run() { connectLoop(voice, lang, userId, recentContext); } },
                "gemini-live").start();
    }

    private void fail(String msg) {
        if (!errorSent) { errorSent = true; listener.onError(msg); }
    }

    private void connectLoop(String voice, String lang, String userId, String recentContext) {
        try {
            // 1) Ephemeral token + setup from our server (keys stay server-side)
            String tokenUrl = "https://" + HOST + "/live-token?voice="
                    + URLEncoder.encode(voice, "UTF-8")
                    + "&lang=" + URLEncoder.encode(lang, "UTF-8")
                    + "&user=" + URLEncoder.encode(userId == null ? "" : userId, "UTF-8");
            java.net.HttpURLConnection hc = (java.net.HttpURLConnection)
                    new java.net.URL(tokenUrl).openConnection();
            hc.setConnectTimeout(10000); hc.setReadTimeout(15000);
            hc.setRequestProperty("X-App-Token", ServerToken.value());
            InputStream tin = hc.getInputStream();
            ByteArrayOutputStream tb = new ByteArrayOutputStream();
            byte[] tmp = new byte[8192]; int tn;
            while ((tn = tin.read(tmp)) > 0) tb.write(tmp, 0, tn);
            tin.close();
            JSONObject tok = new JSONObject(new String(tb.toByteArray(), "UTF-8"));
            if (!tok.optBoolean("ok") || tok.optString("token").length() == 0) {
                fail("Live voice connect হয়নি"); stopInternal(true); return;
            }
            String accessToken = tok.getString("token");
            JSONObject setup = tok.optJSONObject("setup");
            // Recent chat context so the call understands follow-ups,
            // pronouns and what was already discussed before the call.
            if (setup != null && recentContext != null
                    && !recentContext.trim().isEmpty()) {
                try {
                    JSONObject sys = setup.optJSONObject("systemInstruction");
                    if (sys == null) { sys = new JSONObject();
                        sys.put("parts", new JSONArray().put(
                            new JSONObject().put("text", "")));
                        setup.put("systemInstruction", sys); }
                    JSONArray parts = sys.optJSONArray("parts");
                    if (parts == null || parts.length() == 0) {
                        parts = new JSONArray().put(
                            new JSONObject().put("text", ""));
                        sys.put("parts", parts); }
                    JSONObject first = parts.optJSONObject(0);
                    String ctx = recentContext.length() > 4000
                        ? recentContext.substring(recentContext.length() - 4000)
                        : recentContext;
                    first.put("text", first.optString("text", "")
                        + "\nRECENT CONTEXT (chat before this call; use it for "
                        + "follow-ups and pronouns like eta/ota):\n" + ctx);
                } catch (Exception ignored) {}
            }

            // 2) Direct WebSocket to Gemini Live (constrained, ephemeral token)
            socket = (SSLSocket) SSLSocketFactory.getDefault().createSocket(GOOGLE_HOST, 443);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(20000);
            out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            byte[] keyBytes = new byte[16]; random.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String path = "/ws/google.ai.generativelanguage.v1alpha.GenerativeService"
                    + ".BidiGenerateContentConstrained?access_token="
                    + URLEncoder.encode(accessToken, "UTF-8");
            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + GOOGLE_HOST + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(req.getBytes("UTF-8")); out.flush();
            String headers = readHeaders(in);
            if (!headers.contains(" 101")) {
                fail("Live voice connect হয়নি");
                stopInternal(true);
                return;
            }
            socket.setSoTimeout(0);
            // 3) Setup frame first (female voice, language, memory from server)
            JSONObject setupMsg = new JSONObject();
            setupMsg.put("setup", setup);
            sendFrame(1, setupMsg.toString().getBytes("UTF-8"));
            startAudio();
            readFrames(new DataInputStream(in));
        } catch (Exception e) {
            if (running) fail("Live voice connect হয়নি");
        } finally {
            boolean was = running;
            stopInternal(false);
            if (was) listener.onClosed();
        }
    }

    private String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0; int b;
        byte[] end = {'\r', '\n', '\r', '\n'};
        while ((b = in.read()) != -1) {
            buf.write(b);
            if (buf.size() > 16384) break;
            if (b == end[matched]) { matched++; if (matched == 4) break; }
            else matched = (b == '\r') ? 1 : 0;
        }
        return new String(buf.toByteArray(), "UTF-8");
    }

    // ---- WebSocket frames ----
    private void sendFrame(int opcode, byte[] payload) throws IOException {
        synchronized (writeLock) {
            if (out == null) throw new IOException("closed");
            ByteArrayOutputStream f = new ByteArrayOutputStream();
            f.write(0x80 | opcode);
            int len = payload.length;
            if (len < 126) f.write(0x80 | len);
            else if (len <= 0xFFFF) { f.write(0x80 | 126); f.write(len >> 8); f.write(len); }
            else {
                f.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) f.write((int) ((len >>> (8 * i)) & 0xFF));
            }
            byte[] mask = new byte[4]; random.nextBytes(mask);
            f.write(mask);
            for (int i = 0; i < len; i++) f.write(payload[i] ^ mask[i % 4]);
            out.write(f.toByteArray()); out.flush();
        }
    }

    private void readFrames(DataInputStream in) throws IOException {
        ByteArrayOutputStream frag = null; int fragOpcode = -1;
        while (running) {
            int b0 = in.read(); if (b0 < 0) break;
            int b1 = in.read(); if (b1 < 0) break;
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            if (len < 0 || len > 4 * 1024 * 1024) break;
            byte[] mask = null;
            if (masked) { mask = new byte[4]; in.readFully(mask); }
            byte[] payload = new byte[(int) len];
            in.readFully(payload);
            if (masked) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            if (opcode == 8) break; // close
            if (opcode == 9) { try { sendFrame(10, payload); } catch (Exception ignored) {} continue; }
            if (opcode == 10) continue;
            if (opcode == 0) { // continuation
                if (frag != null) frag.write(payload);
                if (fin && frag != null) { handleMessage(fragOpcode, frag.toByteArray()); frag = null; }
                continue;
            }
            if (!fin) { fragOpcode = opcode; frag = new ByteArrayOutputStream(); frag.write(payload); continue; }
            handleMessage(opcode, payload);
        }
    }

    private void handleMessage(int opcode, byte[] payload) {
        // Gemini sends JSON in binary frames too.
        try {
            JSONObject m = new JSONObject(new String(payload, "UTF-8"));
            if (m.has("setupComplete")) {
                ready = true; listener.onReady("gemini-4-live"); return;
            }
            JSONObject sc = m.optJSONObject("serverContent");
            if (sc == null) return;
            JSONObject inT = sc.optJSONObject("inputTranscription");
            if (inT != null && inT.optString("text").length() > 0)
                listener.onInputText(inT.optString("text"), inT.optBoolean("finished"));
            JSONObject outT = sc.optJSONObject("outputTranscription");
            if (outT != null && outT.optString("text").length() > 0)
                listener.onOutputText(outT.optString("text"), outT.optBoolean("finished"));
            JSONObject turn = sc.optJSONObject("modelTurn");
            if (turn != null) {
                JSONArray parts = turn.optJSONArray("parts");
                if (parts != null) for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part == null) continue;
                    JSONObject inline = part.optJSONObject("inlineData");
                    if (inline != null && inline.optString("data").length() > 0) {
                        byte[] audio = Base64.decode(inline.optString("data"), Base64.DEFAULT);
                        if (!modelTurnActive) { modelTurnActive = true;
                            try { listener.onModelAudio(); } catch (Exception ignored) {} }
                        lastModelAudioMs = System.currentTimeMillis();
                        gateUntilMs = Math.max(gateUntilMs, lastModelAudioMs + 1200);
                        if (playQueue.size() > 200) playQueue.poll();
                        playQueue.offer(audio);
                    } else if (part.optString("text").length() > 0) {
                        listener.onOutputText(part.optString("text"), false);
                    }
                }
            }
            if (sc.optBoolean("interrupted")) {
                playQueue.clear(); flushTrack();
                modelTurnActive = false; gateUntilMs = 0;
                listener.onInterrupted();
            }
            if (sc.optBoolean("turnComplete")) {
                modelTurnActive = false;
                // Keep the gate for the playback tail still in the buffer.
                gateUntilMs = Math.max(gateUntilMs,
                        System.currentTimeMillis() + 700);
                listener.onTurnComplete();
            }
        } catch (Exception ignored) {}
    }

    // ---- Audio ----
    private void startAudio() {
        // Communication audio mode + loudspeaker: this is what engages
        // the phone's hardware echo-cancellation path for VOICE_COMMUNICATION.
        // Without it the mic hears the loudspeaker and the AI replies to itself.
        try {
            audioManager = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager != null) {
                prevAudioMode = audioManager.getMode();
                prevSpeakerphone = audioManager.isSpeakerphoneOn();
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                audioManager.setSpeakerphoneOn(true);
                audioModeSet = true;
            }
        } catch (Exception ignored) {}
        // Speaker 24kHz
        try {
            int minOut = AudioTrack.getMinBufferSize(24000,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(24000)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(minOut * 2, 24000))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            track.play();
            new Thread(new Runnable() { public void run() { playLoop(); } }, "live-play").start();
        } catch (Exception e) { fail("Speaker চালু হয়নি"); }

        // Mic 16kHz
        try {
            int minIn = AudioRecord.getMinBufferSize(16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    16000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(minIn * 2, 12800));
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(recorder.getAudioSessionId());
                    if (aec != null) aec.setEnabled(true);
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(recorder.getAudioSessionId());
                    if (ns != null) ns.setEnabled(true);
                }
                // AGC amplifies the speaker echo back into the mic: off.
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(recorder.getAudioSessionId());
                    if (agc != null) agc.setEnabled(false);
                }
            } catch (Exception ignored) {}
            recorder.startRecording();
            new Thread(new Runnable() { public void run() { recordLoop(); } }, "live-rec").start();
        } catch (Exception e) { fail("Microphone চালু হয়নি"); }
    }

    private void recordLoop() {
        byte[] buf = new byte[1600]; // 50ms @16kHz PCM16, fast
        while (running && recorder != null) {
            int n;
            try { n = recorder.read(buf, 0, buf.length); } catch (Exception e) { break; }
            if (n <= 0 || muted) continue; // muted: send nothing
            if (!ready) continue;
            byte[] chunk = new byte[n];
            long now = System.currentTimeMillis();
            boolean gated = now < gateUntilMs
                    || (modelTurnActive && now - lastModelAudioMs < 3000);
            if (!gated) System.arraycopy(buf, 0, chunk, 0, n);
            // gated: chunk stays all-zero silence, stream stays alive,
            // but the AI's own voice never goes back to Gemini.
            try {
                JSONObject audio = new JSONObject();
                audio.put("mimeType", "audio/pcm;rate=16000");
                audio.put("data", Base64.encodeToString(chunk, Base64.NO_WRAP));
                JSONObject ri = new JSONObject(); ri.put("audio", audio);
                JSONObject msg = new JSONObject(); msg.put("realtimeInput", ri);
                sendFrame(1, msg.toString().getBytes("UTF-8"));
            }
            catch (Exception e) { if (running) fail("Live voice connect হয়নি"); break; }
        }
    }

    private void playLoop() {
        while (running) {
            try {
                byte[] chunk = playQueue.poll(300, TimeUnit.MILLISECONDS);
                if (chunk == null || track == null) continue;
                long chunkMs = chunk.length * 1000L / (24000L * 2L);
                gateUntilMs = Math.max(gateUntilMs,
                        System.currentTimeMillis() + chunkMs + 700);
                track.write(chunk, 0, chunk.length);
                gateUntilMs = Math.max(gateUntilMs,
                        System.currentTimeMillis() + 700);
            } catch (Exception e) { if (!running) break; }
        }
    }

    private void flushTrack() {
        try { if (track != null) { track.pause(); track.flush(); track.play(); } }
        catch (Exception ignored) {}
    }

    void stop() { stopInternal(true); }

    private synchronized void stopInternal(boolean notifySocket) {
        if (!running && socket == null) return;
        running = false; ready = false;
        try { if (notifySocket && out != null) sendFrame(8, new byte[0]); }
        catch (Exception ignored) {}
        try { if (recorder != null) { recorder.stop(); recorder.release(); } } catch (Exception ignored) {}
        recorder = null;
        try { if (aec != null) aec.release(); } catch (Exception ignored) {}
        try { if (ns != null) ns.release(); } catch (Exception ignored) {}
        try { if (agc != null) agc.release(); } catch (Exception ignored) {}
        aec = null; ns = null; agc = null;
        modelTurnActive = false; gateUntilMs = 0;
        try {
            if (audioModeSet && audioManager != null) {
                audioManager.setSpeakerphoneOn(prevSpeakerphone);
                audioManager.setMode(prevAudioMode);
            }
        } catch (Exception ignored) {}
        audioModeSet = false;
        playQueue.clear();
        try { if (track != null) { track.pause(); track.flush(); track.stop(); track.release(); } }
        catch (Exception ignored) {}
        track = null;
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
    }
}
