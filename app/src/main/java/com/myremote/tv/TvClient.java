package com.myremote.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** Talks to a Samsung (Tizen) TV over its local network API. */
public class TvClient {

    private static final String APP_NAME =
            Base64.encodeToString("My Remote".getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);

    // Common Samsung app IDs (newer + older IDs)
    private static final Map<String, String[]> FAVORITES = new LinkedHashMap<>();
    static {
        FAVORITES.put("Netflix", new String[]{"3201907018807", "11101200001"});
        FAVORITES.put("YouTube", new String[]{"111299001912"});
        FAVORITES.put("Prime Video", new String[]{"3201910019365", "3201512006785", "org.tizen.ignition"});
        FAVORITES.put("Disney+", new String[]{"3201901017640"});
        FAVORITES.put("Spotify", new String[]{"3201606009684"});
    }

    private final SharedPreferences prefs;
    private final OkHttpClient http;
    private final OkHttpClient rest;
    private final OkHttpClient web = new OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build();
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile WebSocket ws;
    private volatile boolean connected = false;
    private volatile boolean connecting = false;
    private volatile String lastError = "";
    private final List<String[]> installedApps = new ArrayList<>(); // {id, name}
    private final Map<String, String> resolvedIds = new LinkedHashMap<>();

    public TvClient(Context ctx) {
        prefs = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE);
        http = buildClient();
        rest = http.newBuilder().readTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build();
        main.post(reconnectLoop);
    }

    // ---------- settings ----------
    String ip() { return prefs.getString("ip", ""); }
    String token() { return prefs.getString("token", ""); }
    String mac() { return prefs.getString("mac", ""); }
    private void put(String k, String v) { prefs.edit().putString(k, v).apply(); }

    public void setIp(String ip) {
        put("ip", ip.trim());
        put("token", "");
        synchronized (resolvedIds) { resolvedIds.clear(); }
        synchronized (installedApps) { installedApps.clear(); }
        WebSocket w = ws;
        if (w != null) w.cancel();
        connected = false;
        connecting = false;
        connect();
    }

    // ---------- connection ----------
    private final Runnable reconnectLoop = new Runnable() {
        @Override public void run() {
            connect();
            main.postDelayed(this, 4000);
        }
    };

    private synchronized void connect() {
        if (ip().isEmpty() || connected || connecting) return;
        connecting = true;
        String tok = token().isEmpty() ? "" : "&token=" + token();
        String url = "wss://" + ip() + ":8002/api/v2/channels/samsung.remote.control?name=" + APP_NAME + tok;
        ws = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override public void onMessage(WebSocket socket, String text) {
                try { handleMessage(new JSONObject(text)); } catch (Exception ignored) {}
            }
            @Override public void onClosed(WebSocket socket, int code, String reason) {
                connected = false; connecting = false;
            }
            @Override public void onFailure(WebSocket socket, Throwable t, Response r) {
                connected = false; connecting = false;
                lastError = "Can't reach TV - is it on and on the same Wi-Fi?";
            }
        });
    }

    private void handleMessage(JSONObject msg) throws Exception {
        String event = msg.optString("event");
        if ("ms.channel.connect".equals(event)) {
            connected = true; connecting = false; lastError = "";
            JSONObject data = msg.optJSONObject("data");
            if (data != null && data.has("token")) put("token", data.getString("token"));
            requestApps();
            bg.execute(this::fetchMac);
            main.postDelayed(() -> bg.execute(this::probeFavorites), 2500);
        } else if ("ms.channel.unauthorized".equals(event)) {
            lastError = "TV refused. Press Allow on the TV popup.";
        } else if ("ed.installedApp.get".equals(event)) {
            JSONObject data = msg.optJSONObject("data");
            JSONArray arr = data == null ? null : data.optJSONArray("data");
            List<String[]> list = new ArrayList<>();
            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.getJSONObject(i);
                list.add(new String[]{a.optString("appId"), a.optString("name")});
            }
            list.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
            synchronized (installedApps) { installedApps.clear(); installedApps.addAll(list); }
            bg.execute(this::probeFavorites);
        }
    }

    private void send(JSONObject obj) {
        WebSocket w = ws;
        if (!connected || w == null) throw new IllegalStateException("Not connected to TV");
        w.send(obj.toString());
    }

    // ---------- commands ----------
    public void sendKey(String key) throws Exception {
        JSONObject p = new JSONObject()
                .put("Cmd", "Click").put("DataOfCmd", key)
                .put("Option", "false").put("TypeOfRemote", "SendRemoteKey");
        send(new JSONObject().put("method", "ms.remote.control").put("params", p));
    }

    public void sendText(String text) throws Exception {
        String b64 = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        JSONObject p = new JSONObject()
                .put("Cmd", b64).put("DataOfCmd", "base64").put("TypeOfRemote", "SendInputString");
        send(new JSONObject().put("method", "ms.remote.control").put("params", p));
    }

    private void requestApps() {
        try {
            JSONObject p = new JSONObject().put("event", "ed.installedApp.get").put("to", "host");
            send(new JSONObject().put("method", "ms.channel.emit").put("params", p));
        } catch (Exception ignored) {}
    }

    /** ids may be a comma-separated list; tries each until one launches. Runs in background. */
    public void launchApp(String ids) {
        if (!connected) throw new IllegalStateException("Not connected to TV");
        bg.execute(() -> {
            for (String id : ids.split(",")) {
                if (restApp("POST", id) / 100 == 2) return;
                wsLaunch(id, "DEEP_LINK");
                try { Thread.sleep(700); } catch (InterruptedException ignored) {}
                wsLaunch(id, "NATIVE_LAUNCH");
            }
        });
    }

    private void wsLaunch(String id, String type) {
        try {
            JSONObject data = new JSONObject().put("appId", id).put("action_type", type);
            JSONObject p = new JSONObject().put("event", "ed.apps.launch").put("to", "host").put("data", data);
            send(new JSONObject().put("method", "ms.channel.emit").put("params", p));
        } catch (Exception ignored) {}
    }

    /** Returns HTTP status code (0 on failure). Tries http:8001 then https:8002. */
    private int restApp(String method, String id) {
        int code = restCall("http://" + ip() + ":8001/api/v2/applications/" + id, method);
        if (code / 100 == 2) return code;
        int code2 = restCall("https://" + ip() + ":8002/api/v2/applications/" + id, method);
        return code2 != 0 ? code2 : code;
    }

    private int restCall(String url, String method) {
        Request.Builder b = new Request.Builder().url(url);
        if ("POST".equals(method)) b.post(RequestBody.create(new byte[0], MediaType.get("application/json")));
        try (Response r = rest.newCall(b.build()).execute()) {
            return r.code();
        } catch (Exception e) {
            return 0;
        }
    }

    private void probeFavorites() {
        for (Map.Entry<String, String[]> f : FAVORITES.entrySet()) {
            String found = null;
            synchronized (installedApps) {
                for (String id : f.getValue())
                    for (String[] a : installedApps) if (a[0].equals(id)) { found = id; break; }
            }
            if (found == null) {
                for (String id : f.getValue()) {
                    if (restApp("GET", id) == 200) { found = id; break; }
                }
            }
            if (found != null) synchronized (resolvedIds) { resolvedIds.put(f.getKey(), found); }
        }
    }

    private void fetchMac() {
        try (Response r = rest.newCall(new Request.Builder()
                .url("http://" + ip() + ":8001/api/v2/").build()).execute()) {
            String mac = new JSONObject(r.body().string()).getJSONObject("device").optString("wifiMac");
            if (!mac.isEmpty()) put("mac", mac);
        } catch (Exception ignored) {}
    }

    /** Wake-on-LAN magic packet. */
    public void wake() {
        String m = mac().replaceAll("[^0-9A-Fa-f]", "");
        if (m.length() != 12) throw new IllegalStateException("Connect once while the TV is on first");
        bg.execute(() -> {
            try {
                byte[] macBytes = new byte[6];
                for (int i = 0; i < 6; i++) macBytes[i] = (byte) Integer.parseInt(m.substring(i * 2, i * 2 + 2), 16);
                byte[] pkt = new byte[6 + 16 * 6];
                for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xff;
                for (int i = 6; i < pkt.length; i += 6) System.arraycopy(macBytes, 0, pkt, i, 6);
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setBroadcast(true);
                    InetAddress bc = InetAddress.getByName("255.255.255.255");
                    for (int i = 0; i < 3; i++) { s.send(new DatagramPacket(pkt, pkt.length, bc, 9)); Thread.sleep(300); }
                }
            } catch (Exception ignored) {}
        });
    }


    // ---------- YouTube: search on the phone, play on the TV ----------

    /** Returns a JSON array of {id,title,channel,length,thumb}. Blocking - call off the UI thread. */
    public String searchYouTube(String query) {
        try {
            JSONObject client = new JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")
                    .put("hl", "en").put("gl", "US");
            JSONObject body = new JSONObject().put("context", new JSONObject().put("client", client)).put("query", query);
            Request req = new Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36")
                    .post(RequestBody.create(body.toString().getBytes(StandardCharsets.UTF_8), MediaType.get("application/json")))
                    .build();
            try (Response r = web.newCall(req).execute()) {
                JSONObject root = new JSONObject(r.body().string());
                JSONArray out = new JSONArray();
                collectVideos(root, out);
                return out.toString();
            }
        } catch (Exception e) {
            return "[]";
        }
    }

    // Walks YouTube's response and pulls out videos (handles old and new result formats).
    private void collectVideos(Object node, JSONArray out) throws Exception {
        if (out.length() >= 25) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject v = o.optJSONObject("videoRenderer");
            if (v != null && v.has("videoId")) {
                out.put(new JSONObject()
                        .put("id", v.getString("videoId"))
                        .put("title", runsText(v.optJSONObject("title")))
                        .put("channel", runsText(v.optJSONObject("ownerText")))
                        .put("length", v.optJSONObject("lengthText") == null ? "" : v.getJSONObject("lengthText").optString("simpleText"))
                        .put("thumb", "https://i.ytimg.com/vi/" + v.getString("videoId") + "/mqdefault.jpg"));
                return;
            }
            JSONObject l = o.optJSONObject("lockupViewModel");
            if (l != null && "LOCKUP_CONTENT_TYPE_VIDEO".equals(l.optString("contentType")) && l.has("contentId")) {
                String id = l.getString("contentId");
                String title = "";
                JSONObject md = l.optJSONObject("metadata");
                if (md != null && md.optJSONObject("lockupMetadataViewModel") != null) {
                    JSONObject t = md.getJSONObject("lockupMetadataViewModel").optJSONObject("title");
                    if (t != null) title = t.optString("content");
                }
                out.put(new JSONObject().put("id", id).put("title", title).put("channel", "").put("length", "")
                        .put("thumb", "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg"));
                return;
            }
            JSONArray names = o.names();
            if (names != null) for (int i = 0; i < names.length(); i++) collectVideos(o.opt(names.getString(i)), out);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) collectVideos(a.opt(i), out);
        }
    }

    private static String runsText(JSONObject t) {
        if (t == null) return "";
        if (t.has("simpleText")) return t.optString("simpleText");
        JSONArray runs = t.optJSONArray("runs");
        StringBuilder sb = new StringBuilder();
        if (runs != null) for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text"));
        }
        return sb.toString();
    }

    /** Plays a YouTube video on the TV. Uses DIAL (port 8080), falls back to app launch with the video. */
    public void playYouTube(String videoId) {
        if (ip().isEmpty()) throw new IllegalStateException("Set the TV address first");
        bg.execute(() -> {
            int code = 0;
            try (Response r = rest.newCall(new Request.Builder()
                    .url("http://" + ip() + ":8080/ws/apps/YouTube")
                    .post(RequestBody.create(("v=" + videoId).getBytes(StandardCharsets.UTF_8), MediaType.get("text/plain; charset=utf-8")))
                    .build()).execute()) {
                code = r.code();
            } catch (Exception ignored) {}
            if (code / 100 == 2) return;
            try {
                JSONObject data = new JSONObject().put("appId", "111299001912")
                        .put("action_type", "DEEP_LINK").put("metaTag", "v=" + videoId);
                JSONObject p = new JSONObject().put("event", "ed.apps.launch").put("to", "host").put("data", data);
                send(new JSONObject().put("method", "ms.channel.emit").put("params", p));
            } catch (Exception ignored) {}
        });
    }

    // ---------- status for the UI ----------
    public String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("connected", connected).put("tvIp", ip()).put("error", lastError).put("canWake", !mac().isEmpty());
            JSONArray favs = new JSONArray();
            synchronized (resolvedIds) {
                boolean known = !resolvedIds.isEmpty();
                for (Map.Entry<String, String[]> f : FAVORITES.entrySet()) {
                    String id = resolvedIds.get(f.getKey());
                    if (id == null && !known) id = android.text.TextUtils.join(",", f.getValue());
                    if (id != null) favs.put(new JSONObject().put("name", f.getKey()).put("id", id));
                }
            }
            o.put("favorites", favs);
            JSONArray apps = new JSONArray();
            synchronized (installedApps) {
                for (String[] a : installedApps) apps.put(new JSONObject().put("id", a[0]).put("name", a[1]));
            }
            o.put("apps", apps);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    // TV uses a self-signed certificate on the local network; accept it.
    private static OkHttpClient buildClient() {
        try {
            X509TrustManager trustAll = new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) {}
                public void checkServerTrusted(X509Certificate[] c, String a) {}
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(null, new TrustManager[]{trustAll}, new SecureRandom());
            return new OkHttpClient.Builder()
                    .sslSocketFactory(ssl.getSocketFactory(), trustAll)
                    .hostnameVerifier((h, s) -> true)
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.SECONDS)
                    .pingInterval(20, TimeUnit.SECONDS)
                    .build();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
