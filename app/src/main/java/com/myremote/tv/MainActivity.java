package com.myremote.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int VOICE_REQUEST = 42;

    private TvClient tv;
    private WebView web;
    private final ExecutorService searchPool = Executors.newSingleThreadExecutor();
    private final ExecutorService suggestPool = Executors.newSingleThreadExecutor();
    private volatile boolean volumeKeys = true;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tv = new TvClient(getApplicationContext());
        volumeKeys = getSharedPreferences("tv", MODE_PRIVATE).getBoolean("volumeKeys", true);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0B0B0F);
        web.setHapticFeedbackEnabled(true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "TV");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    // Phone volume buttons control the TV volume while the app is open
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (volumeKeys && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            try { tv.sendKey(keyCode == KeyEvent.KEYCODE_VOLUME_UP ? "KEY_VOLUP" : "KEY_VOLDOWN"); } catch (Exception ignored) {}
            web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (volumeKeys && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) return true;
        return super.onKeyUp(keyCode, event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("window.handleBack && window.handleBack()", result -> {
            if (!"true".equals(result)) MainActivity.super.onBackPressed();
        });
    }

    // Voice search result comes back here
    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != VOICE_REQUEST) return;
        String text = "";
        if (resultCode == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty()) text = r.get(0);
        }
        String js = "window.onVoice && window.onVoice(" + JSONObject.quote(text) + ")";
        web.evaluateJavascript(js, null);
    }

    private void js(String code) { web.post(() -> web.evaluateJavascript(code, null)); }

    /** Methods callable from the page as TV.xxx(). Each returns a JSON string {ok, error}. */
    private class Bridge {
        private String ok() { return "{\"ok\":true}"; }
        private String fail(Exception e) {
            try { return new JSONObject().put("ok", false).put("error", e.getMessage()).toString(); }
            catch (Exception x) { return "{\"ok\":false}"; }
        }

        @JavascriptInterface public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return ""; }
        }
        @JavascriptInterface public String status() { return tv.statusJson(); }
        @JavascriptInterface public String setIp(String ip) { tv.setIp(ip); return ok(); }
        @JavascriptInterface public String key(String k) { try { tv.sendKey(k); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String text(String t) { try { tv.sendText(t); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String app(String id) { try { tv.launchApp(id); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String wake() { try { tv.wake(); return ok(); } catch (Exception e) { return fail(e); } }

        /** Async: result arrives via window.onYtPlayed(ok, message). */
        @JavascriptInterface public String ytPlay(String id) {
            try {
                tv.playYouTube(id, (ok, msg) -> js("window.onYtPlayed(" + ok + "," + JSONObject.quote(msg) + ")"));
                return ok();
            } catch (Exception e) { return fail(e); }
        }

        /** Async: results arrive via window.onYtResults(token, resultsArray). */
        @JavascriptInterface public void ytSearch(String query, String token) {
            searchPool.execute(() -> {
                String results = tv.searchYouTube(query);
                js("window.onYtResults(" + JSONObject.quote(token) + "," + results + ")");
            });
        }

        /** Async: suggestions arrive via window.onYtSuggest(token, list). */
        @JavascriptInterface public void ytSuggest(String query, String token) {
            suggestPool.execute(() -> {
                String list = tv.suggestYouTube(query);
                js("window.onYtSuggest(" + JSONObject.quote(token) + "," + list + ")");
            });
        }

        @JavascriptInterface public void voice() {
            web.post(() -> {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_PROMPT, "What do you want to watch?");
                try { startActivityForResult(i, VOICE_REQUEST); }
                catch (ActivityNotFoundException e) { js("window.onVoice && window.onVoice(null)"); }
            });
        }

        @JavascriptInterface public boolean getVolumeKeys() { return volumeKeys; }
        @JavascriptInterface public void setVolumeKeys(boolean on) {
            volumeKeys = on;
            getSharedPreferences("tv", MODE_PRIVATE).edit().putBoolean("volumeKeys", on).apply();
        }

        @JavascriptInterface public void haptic() {
            web.post(() -> web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP));
        }
    }
}
