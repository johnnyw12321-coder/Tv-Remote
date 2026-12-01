package com.myremote.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONObject;

public class MainActivity extends Activity {

    private TvClient tv;
    private WebView web;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tv = new TvClient(getApplicationContext());
        web = new WebView(this);
        web.setBackgroundColor(0xFF0E0F13);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "TV");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    /** Methods callable from the page as TV.xxx(). Each returns a JSON string {ok, error}. */
    private class Bridge {
        private String ok() { return "{\"ok\":true}"; }
        private String fail(Exception e) {
            try { return new JSONObject().put("ok", false).put("error", e.getMessage()).toString(); }
            catch (Exception x) { return "{\"ok\":false}"; }
        }

        @JavascriptInterface public String status() { return tv.statusJson(); }
        @JavascriptInterface public String setIp(String ip) { tv.setIp(ip); return ok(); }
        @JavascriptInterface public String key(String k) { try { tv.sendKey(k); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String text(String t) { try { tv.sendText(t); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String app(String id) { try { tv.launchApp(id); return ok(); } catch (Exception e) { return fail(e); } }
        @JavascriptInterface public String wake() { try { tv.wake(); return ok(); } catch (Exception e) { return fail(e); } }
    }
}
