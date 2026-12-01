package com.myremote.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private TvClient tv;
    private WebView web;
    private final ExecutorService searchPool = Executors.newSingleThreadExecutor();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tv = new TvClient(getApplicationContext());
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

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("window.handleBack && window.handleBack()", result -> {
            if (!"true".equals(result)) MainActivity.super.onBackPressed();
        });
    }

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
        @JavascriptInterface public String ytPlay(String id) { try { tv.playYouTube(id); return ok(); } catch (Exception e) { return fail(e); } }

        /** Async: results arrive via window.onYtResults(token, resultsArray). */
        @JavascriptInterface public void ytSearch(String query, String token) {
            searchPool.execute(() -> {
                String results = tv.searchYouTube(query);
                String js = "window.onYtResults(" + JSONObject.quote(token) + "," + results + ")";
                web.post(() -> web.evaluateJavascript(js, null));
            });
        }

        @JavascriptInterface public void haptic() {
            web.post(() -> web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP));
        }
    }
}
