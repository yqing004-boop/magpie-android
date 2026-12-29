package com.magpie.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * 全屏 WebView：画「自定义界面（HTML 主题包）」。
 *
 * <p>页面可以调用 window.magpie.request('/api/xxx') 取本机 /api/ 的 JSON。
 * 这个通道是通用转发（不列白名单）：只要是 /api/ 开头就能拿到，
 * 内核有而模板没写的接口也能用。只放 GET。
 */
public class HtmlThemeActivity extends Activity {

    private WebView web;
    private boolean bridgeReady;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!HtmlTheme.isActive(this)) {
            goNative();
            return;
        }
        if (!HtmlTheme.beginLaunch(this)) {
            goNative();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        try {
            s.setAllowFileAccessFromFileURLs(true);
            s.setAllowUniversalAccessFromFileURLs(false);
        } catch (Throwable ignored) {
        }
        web.setBackgroundColor(0xFF0D1526);
        web.addJavascriptInterface(new Bridge(), "magpieBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                injectBootstrap(view);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                injectBootstrap(view);
                HtmlTheme.markSuccess(HtmlThemeActivity.this);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return blockExternal(request.getUrl());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return blockExternal(Uri.parse(url));
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    fallback("页面打不开：" + error.getDescription());
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                fallback("页面渲染进程崩了");
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, android.webkit.JsResult result) {
                new AlertDialog.Builder(HtmlThemeActivity.this).setMessage(message)
                        .setPositiveButton("好", (d, w) -> result.confirm()).show();
                return true;
            }
        });

        setContentView(root);
        try {
            Window w = getWindow();
            if (w != null) w.setStatusBarColor(0xFF0D1526);
        } catch (Throwable ignored) {
        }

        web.loadUrl(Uri.fromFile(HtmlTheme.entry(this)).toString());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean blockExternal(Uri uri) {
        if (uri == null) return true;
        String sc = uri.getScheme();
        if ("file".equals(sc)) {
            try {
                String p = uri.getPath();
                return p == null || !p.startsWith(HtmlTheme.root(this).getCanonicalPath());
            } catch (Exception e) {
                return true;
            }
        }
        if ("about".equals(sc) || "data".equals(sc)) return false;
        return true; // https etc: don't navigate away
    }

    private void fallback(String why) {
        if (isFinishing()) return;
        try { Toast.makeText(this, "自定义界面出错，已回原生界面：" + why, Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
        HtmlTheme.setActive(this, false);
        goNative();
    }

    private void goNative() {
        try {
            startActivity(new android.content.Intent(this, NativeHome.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Throwable ignored) {
        }
        finish();
    }

    // ------------------------------------------------------------------
    // 长按底栏位置 → 打开原生菜单（不管 HTML 主题自己有没有实现）
    // ------------------------------------------------------------------

    private static final long LONG_PRESS_MS = 500L;
    private float touchDownX, touchDownY;
    private boolean inBarArea, longPressFired;
    private final Handler touchHandler = new Handler(Looper.getMainLooper());
    private final Runnable longPressRunnable = () -> {
        if (!inBarArea) return;
        inBarArea = false;
        longPressFired = true;
        HtmlTheme.openNativeMenu(this);
    };

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            touchDownX = ev.getRawX();
            touchDownY = ev.getRawY();
            inBarArea = touchDownY >= getResources().getDisplayMetrics().heightPixels - dp(72);
            longPressFired = false;
            if (inBarArea) touchHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (inBarArea && (Math.abs(ev.getRawX() - touchDownX) > dp(18)
                    || Math.abs(ev.getRawY() - touchDownY) > dp(18))) {
                inBarArea = false;
                touchHandler.removeCallbacks(longPressRunnable);
            }
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            touchHandler.removeCallbacks(longPressRunnable);
            if (longPressFired) {
                longPressFired = false;
                return true;
            }
            inBarArea = false;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        new AlertDialog.Builder(this).setMessage("退出自定义界面，回原生界面？")
                .setPositiveButton("退出", (d, w) -> HtmlTheme.exitToNative(this))
                .setNegativeButton("继续用", null).show();
    }

    @Override
    protected void onDestroy() {
        try { touchHandler.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        try { if (web != null) { web.removeJavascriptInterface("magpieBridge"); web.destroy(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // JS bridge：window.magpie.request(path) -> Promise
    // ------------------------------------------------------------------

    private static final String BOOTSTRAP = "(function(){"
            + "if(window.magpie)return;"
            + "var seq=0,pending={};"
            + "window.__magpieDone=function(id,code,body,err){var p=pending[id];if(!p)return;delete pending[id];"
            + "if(code>=200&&code<300){try{p.resolve(JSON.parse(body||'null'));}catch(e){p.resolve(body);}}"
            + "else{p.reject(new Error(err||('HTTP '+code)));}};"
            + "window.magpie={request:function(path){return new Promise(function(resolve,reject){"
            + "var id='m'+(++seq);pending[id]={resolve:resolve,reject:reject};"
            + "try{window.magpieBridge.request(id,String(path),'GET');}catch(e){delete pending[id];reject(e);}"            + "});},"
            + "openSettings:function(){window.magpieBridge.openSettings();},"
            + "exit:function(){window.magpieBridge.exit();}};"
            + "})();";

    private void injectBootstrap(WebView view) {
        try {
            view.evaluateJavascript(BOOTSTRAP, null);
            bridgeReady = true;
        } catch (Throwable ignored) {
        }
    }

    private final class Bridge {
        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(() -> startActivity(new android.content.Intent(HtmlThemeActivity.this, SettingsActivity.class)));
        }

        @JavascriptInterface
        public void exit() {
            runOnUiThread(() -> HtmlTheme.exitToNative(HtmlThemeActivity.this));
        }

        @JavascriptInterface
        public void request(final String id, final String path, final String method) {
            new Thread(() -> {
                String err = null;
                int code = -1;
                String body = "";
                try {
                    if (path == null || !path.startsWith("/api/")) {
                        err = "只允许 /api/ 开头的本机接口";
                    } else if (method != null && !"GET".equalsIgnoreCase(method)) {
                        err = "自定义界面只能 GET（只读）";
                    } else {
                        MagpieApi.Result r = MagpieApi.get(getApplicationContext(), path,
                                MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
                        code = r.code;
                        body = r.body == null ? "" : r.body;
                        if (r.error != null) err = r.error;
                        if (r.truncated) err = "响应太大，已截断";
                    }
                } catch (Throwable t) {
                    err = "请求失败：" + t;
                }
                final int fc = code;
                final String fb = body;
                final String fe = err;
                runOnUiThread(() -> {
                    try {
                        String js = "window.__magpieDone(" + JSONObject.quote(id) + ","
                                + fc + "," + JSONObject.quote(fb) + ","
                                + JSONObject.quote(fe == null ? "" : fe) + ");";
                        web.evaluateJavascript(js, null);
                    } catch (Throwable ignored) {
                    }
                });
            }, "html-theme-api").start();
        }
    }
}
