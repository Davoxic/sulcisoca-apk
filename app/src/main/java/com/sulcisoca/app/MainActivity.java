package com.sulcisoca.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import java.io.InputStream;
import java.util.Locale;

/** SulcisOca: il gioco web gira tutto in locale dentro una WebView (nessun server, nessuna connessione).
 *  I tasti del controller (Xbox via Bluetooth) vengono passati al gioco come window.Pad.key / Pad.axes. */
public class MainActivity extends Activity {
    private static final String LOCAL = "https://appassets.androidplatform.net/";
    private static final String START = LOCAL + "assets/www/index.html";
    private String padJs = null;
    private WebView web;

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
