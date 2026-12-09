package com.sulcisoca.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.Locale;

/** SulcisOca: il gioco web gira tutto in locale dentro una WebView (nessun server, nessuna connessione).
 *  I tasti del controller (Xbox via Bluetooth) vengono passati al gioco come window.Pad.key / Pad.axes. */
public class MainActivity extends Activity {
    private static final String LOCAL = "https://appassets.androidplatform.net/";
    private static final String START = LOCAL + "assets/www/index.html";
    private String padJs = null;
    private WebView web;
    private LanServer lan;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                return loader.shouldInterceptRequest(req.getUrl());
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String s = req.getUrl().getScheme();
                return !("http".equals(s) || "https".equals(s));   // offline (assets) o server SulcisOca: si resta nell'app
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!url.startsWith(LOCAL)) injectOnline();   // partita online: controller + pulsante per tornare offline
            }
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame() && !req.getUrl().toString().startsWith(LOCAL)) view.loadUrl(START + "#neterr");
            }
        });
        lan = new LanServer(getAssets(), (rid, method, path, query, body) -> runOnUiThread(() ->
                web.evaluateJavascript("window.LanServer&&LanServer.req(" + rid + "," + JSONObject.quote(method) + "," + JSONObject.quote(path) + ","
                        + JSONObject.quote(query) + "," + JSONObject.quote(body) + ")", null)));
        web.addJavascriptInterface(new Bridge(), "SulcisNative");
        web.setWebChromeClient(new WebChromeClient());   // serve per confirm()/alert()
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        setContentView(web);
        hideBars();
        if (saved != null) web.restoreState(saved);
        else web.loadUrl(START);
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) hideBars(); }
    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }
    @Override protected void onPause() { super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); hideBars(); }

    @Override protected void onDestroy() { if (lan != null) lan.stop(); super.onDestroy(); }

    /* ---------- ponte JS ↔ app (multigiocatore locale) ---------- */
    private void callback(int id, JSONObject res) {
        if (id <= 0) return;
        final String js = "window.__nativeCb&&__nativeCb(" + id + "," + JSONObject.quote(res.toString()) + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    private class Bridge {
        @JavascriptInterface
        public void post(String json) {
            try {
                JSONObject m = new JSONObject(json);
                int id = m.optInt("id");
                String cmd = m.optString("cmd");
                if (cmd.equals("lanReply")) { lan.reply(m.optInt("rid"), m.optInt("status", 200), m.optString("body", "{}")); return; }
                if (cmd.equals("lanStop")) { lan.stop(); callback(id, new JSONObject().put("ok", true)); return; }
                if (cmd.equals("lanStart")) {
                    JSONObject r = new JSONObject();
                    try {
                        lan.start(m.optInt("port", 8080));
                        String ip = localIp();
                        r.put("ip", ip == null ? "(nessuna rete Wi-Fi)" : ip);
                    } catch (Exception e) { r.put("error", "porta occupata o rete non disponibile (" + e.getMessage() + ")"); }
                    callback(id, r);
                    return;
                }
                if (cmd.equals("scan")) { final int port = m.optInt("port", 8080); new Thread(() -> callback(id, scan(port))).start(); return; }
                if (cmd.equals("version")) {
                    String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                    callback(id, new JSONObject().put("version", v).put("os", "Android"));
                    return;
                }
                if (cmd.equals("ip")) { String ip = localIp(); callback(id, new JSONObject().put("ip", ip == null ? "" : ip)); return; }
                callback(id, new JSONObject().put("error", "comando sconosciuto"));
            } catch (Exception ignored) {}
        }
    }

    /** IPv4 della rete locale (Wi-Fi o hotspot), preferendo le interfacce wlan/ap. */
    private static List<String> localIps() {
        List<String> best = new ArrayList<>(), other = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase(Locale.ROOT);
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("eth")) best.add(a.getHostAddress());
                    else other.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {}
        best.addAll(other);
        return best;
    }
    private static String localIp() { List<String> l = localIps(); return l.isEmpty() ? null : l.get(0); }

    /** Cerca partite: prova /api/lanhello su tutti gli indirizzi della propria rete /24. */
    private static JSONObject scan(int port) {
        JSONObject res = new JSONObject();
        JSONArray hosts = new JSONArray();
        try {
            List<String> mine = localIps();
            if (mine.isEmpty()) return res.put("error", "Non sei collegato a nessuna rete Wi-Fi.").put("hosts", hosts);
            ExecutorService pool = Executors.newFixedThreadPool(48);
            List<String> found = Collections.synchronizedList(new ArrayList<>());
            for (String ip : mine) {
                String pre = ip.substring(0, ip.lastIndexOf('.') + 1);
                for (int i = 1; i < 255; i++) {
                    final String target = pre + i;
                    pool.submit(() -> {
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL("http://" + target + ":" + port + "/api/lanhello").openConnection();
                            c.setConnectTimeout(700); c.setReadTimeout(1500);
                            try (InputStream in = c.getInputStream()) {
                                byte[] b = new byte[4096]; int n = 0, r;
                                while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
                                JSONObject o = new JSONObject(new String(b, 0, n, "UTF-8"));
                                if ("lan".equals(o.optString("sulcis"))) { o.put("ip", target); o.remove("sulcis"); found.add(o.toString()); }
                            }
                        } catch (Exception ignored) {}
                    });
                }
            }
            pool.shutdown();
            pool.awaitTermination(15, TimeUnit.SECONDS);
            for (String f : found) hosts.put(new JSONObject(f));
            res.put("hosts", hosts);
        } catch (Exception e) { try { res.put("error", String.valueOf(e)).put("hosts", hosts); } catch (Exception ignored) {} }
        return res;
    }

    private void injectOnline() {
        if (padJs == null) {
            try (InputStream in = getAssets().open("www/pad.js")) {
                byte[] b = new byte[in.available()]; int n = 0, r;
                while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
                padJs = new String(b, 0, n, "UTF-8");
            } catch (Exception e) { padJs = ""; }
        }
        web.evaluateJavascript("if(!window.Pad){" + padJs + "\n}", null);
        web.evaluateJavascript("(function(){if(document.getElementById('__off'))return;var b=document.createElement('button');b.id='__off';b.textContent='\uD83D\uDCF4 Offline';"
                + "b.style.cssText='position:fixed;left:6px;bottom:6px;z-index:99999;padding:6px 10px;border-radius:10px;border:0;background:rgba(30,30,30,.8);color:#fff;font:bold 13px sans-serif';"
                + "b.onclick=function(){if(confirm('Tornare al gioco offline?'))location.href='" + START + "';};document.body.appendChild(b);})();", null);
    }

    private void js(String code) { web.evaluateJavascript("window.Pad&&" + code, null); }

    // tasto Indietro di Android = tasto B (chiude le finestre), non esce dal gioco
    @Override public void onBackPressed() { js("Pad.key('b')"); }

    private static String padName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_DPAD_CENTER: return "a";
            case KeyEvent.KEYCODE_BUTTON_B: return "b";
            case KeyEvent.KEYCODE_BUTTON_X: return "x";
            case KeyEvent.KEYCODE_BUTTON_Y: return "y";
            case KeyEvent.KEYCODE_BUTTON_L1: return "lb";
            case KeyEvent.KEYCODE_BUTTON_R1: return "rb";
            case KeyEvent.KEYCODE_BUTTON_L2: return "lt";
            case KeyEvent.KEYCODE_BUTTON_R2: return "rt";
            case KeyEvent.KEYCODE_BUTTON_START: return "start";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "select";
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            default: return null;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int src = e.getSource();
        boolean pad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (src & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD
                || KeyEvent.isGamepadButton(e.getKeyCode());
        String name = padName(e.getKeyCode());
        if (pad && e.getKeyCode() == KeyEvent.KEYCODE_BACK) name = "b";
        if (pad && name != null) {
            boolean dpad = name.equals("up") || name.equals("down") || name.equals("left") || name.equals("right");
            if (e.getAction() == KeyEvent.ACTION_DOWN && (e.getRepeatCount() == 0 || dpad)) js("Pad.key('" + name + "')");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && e.getAction() == MotionEvent.ACTION_MOVE) {
            float lt = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
            float rt = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
            js(String.format(Locale.US, "Pad.axes(%.2f,%.2f,%.2f,%.2f,%d,%d,%.2f,%.2f)",
                    e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y),
                    e.getAxisValue(MotionEvent.AXIS_Z), e.getAxisValue(MotionEvent.AXIS_RZ),
                    Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y)), lt, rt));
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }
}
