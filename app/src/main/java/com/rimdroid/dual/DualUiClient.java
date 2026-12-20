package com.rimdroid.dual;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The app side of the dual-screen UI on RimWorld 1.7: talks to RimDroidDualBridge in the game
 * (tools/rimworld17/dualbridge/DualBridge.cs) over 127.0.0.1, one JSON object per line.
 * The game sends its state (tabs, speed, selection, gizmos) whenever it changes; the bottom screen
 * (DualUiView) sends commands back. Reconnects by itself while the game starts or restarts.
 */
public final class DualUiClient {
    public static final String TAG = "RimDroid/DualUi";
    public static final int PORT = 47617;

    public interface Listener {
        void onState(JSONObject state);
        void onConnection(boolean connected);
        /** The pixels of icon {@code id} (null: it has none to show). */
        default void onIcon(int id, android.graphics.Bitmap icon) {}
    }

    private static String token;

    /** One token per app process: the bridge only talks to a client that knows it. */
    public static synchronized String token() {
        if (token == null) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x));
            token = s.toString();
        }
        return token;
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private volatile Listener listener;
    private volatile boolean running;
    private volatile boolean hideTop;
    private volatile JSONObject hideConfig;
    private volatile Socket socket;
    private volatile OutputStream out;
    private volatile JSONObject lastState;

    /** The latest state from the game (null before the first). */
    public JSONObject lastState() { return lastState; }

    public void setListener(Listener l) {
        listener = l;
        JSONObject s = lastState;
        if (l != null) { l.onConnection(out != null); if (s != null) l.onState(s); }
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        new Thread(this::loop, "rd-dual-client").start();
    }

    public synchronized void stop() {
        running = false;
        closeSocket();
    }

    /** Whether the game hides its own bottom bar and inspect pane (the bottom screen shows them). */
    public void setHideTop(boolean hide) {
        hideTop = hide;
        sendHide();
    }

    /** Which parts the top screen leaves out while hidden: {"bar","letters","alerts","res"}: bool. */
    public void setHideConfig(JSONObject config) {
        hideConfig = config;
        sendHide();
    }

    private void sendHide() {
        JSONObject o = obj("c", "hideTop");
        try { o.put("v", hideTop); if (hideConfig != null) o.put("hide", hideConfig); } catch (JSONException ignored) {}
        send(o);
    }

    public void sendCommand(JSONObject cmd) { send(cmd); }

    public static JSONObject obj(String key, Object value) {
        JSONObject o = new JSONObject();
        try { o.put(key, value); } catch (JSONException ignored) {}
        return o;
    }

    private void send(JSONObject o) {
        if (o == null) return;
        final String line = o.toString() + "\n";
        sender.execute(() -> {
            OutputStream os = out;
            if (os == null) return;
            try {
                os.write(line.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } catch (Exception e) {
                Log.i(TAG, "send failed: " + e.getMessage());
                closeSocket();
            }
        });
    }

    private void loop() {
        boolean loggedWait = false;
        while (running) {
            try (Socket s = new Socket(InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), PORT)) {
                s.setTcpNoDelay(true);
                socket = s;
                OutputStream os = s.getOutputStream();
                JSONObject hello = obj("c", "hello").put("token", token()).put("hideTop", hideTop);
                if (hideConfig != null) hello.put("hide", hideConfig);
                os.write((hello + "\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
                out = os;
                Log.i(TAG, "connected to the game");
                loggedWait = false;
                postConnection(true);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while (running && (line = in.readLine()) != null) {
                    try {
                        JSONObject state = new JSONObject(line);
                        if ("icon".equals(state.optString("t"))) { postIcon(state); continue; }
                        ui.post(() -> {
                            lastState = state;
                            Listener l = listener;
                            if (l != null) l.onState(state);
                        });
                    } catch (JSONException e) {
                        Log.w(TAG, "bad state line", e);
                    }
                }
            } catch (Exception e) {
                if (!loggedWait) { Log.i(TAG, "waiting for the game: " + e.getMessage()); loggedWait = true; }
            } finally {
                out = null;
                socket = null;
                postConnection(false);
            }
            if (running) try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
        }
    }

    private void postIcon(JSONObject m) {
        int id = m.optInt("id", -1);
        int w = m.optInt("w"), h = m.optInt("h");
        android.graphics.Bitmap bmp = null;
        if (w > 0 && h > 0) {
            try {
                byte[] px = android.util.Base64.decode(m.optString("rgba"), android.util.Base64.DEFAULT);
                if (px.length >= w * h * 4) {
                    int[] argb = new int[w * h];
                    for (int i = 0; i < argb.length; i++) {
                        int o = i * 4;
                        argb[i] = ((px[o + 3] & 0xFF) << 24) | ((px[o] & 0xFF) << 16) | ((px[o + 1] & 0xFF) << 8) | (px[o + 2] & 0xFF);
                    }
                    bmp = android.graphics.Bitmap.createBitmap(argb, w, h, android.graphics.Bitmap.Config.ARGB_8888);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "bad icon " + id, e);
            }
        }
        final android.graphics.Bitmap icon = bmp;
        ui.post(() -> { Listener l = listener; if (l != null) l.onIcon(id, icon); });
    }

    private void postConnection(boolean connected) {
        ui.post(() -> { Listener l = listener; if (l != null) l.onConnection(connected); });
    }

    private void closeSocket() {
        Socket s = socket;
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }
}
