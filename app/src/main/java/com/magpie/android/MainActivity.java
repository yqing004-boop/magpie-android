package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.database.Cursor;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebChromeClient.FileChooserParams;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.PopupMenu;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * magpie's window on a phone: a WebView pointed at the Web UI the gateway
 * process serves on its own loopback port, with the page's API, the model
 * picker and the agent keys all behind it.

 * Nothing in here knows anything about magpie's internals — the Activity
 * only polls a TCP port and loads an URL, so a newer magpie needs no change
 * to the wrapper.
 */
public class MainActivity extends I18nActivity implements MenuSheet.Host, ChromeLoginSheet.Host {

    private static final String TAG = "MagpieActivity";

    /** 打开时直接落到哪一页（"plugins" / "providers" / "usage" …）。 */
    static final String EXTRA_VIEW = "view";
    /** 从网页界面退出/切走时的时间戳：原生首页据此判断「从网页返回」要强刷。 */
    public static volatile long webReturnAt = 0;
    private static final int REQ_SETTINGS = 1;
    private static final int REQ_FILE = 2;
    private static final int REQ_UPDATE = 3;
    /** 导入本地插件：SAF 选文件夹。 */
    /** 自动查更新的间隔：一天问一次就够了，别每次开 App 都跑流量。 */
    private static final long AUTO_CHECK_EVERY = 24L * 60 * 60 * 1000;

    private WebView web;
    /** 当前页面是否内部页（magpie 网页），用于 JS 桥只对内部页开放。 */
    private volatile boolean lastInternal = false;
    private View overlay;
    private TextView statusTitle;
    private TextView statusBody;
    private Button retry;
    private Button showLog;
    private Button statusSettings;
    private ScrollView overlayScroll;

    // 顶栏卡片
    private View webCard;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<String> internalHosts = new HashSet<>();

    private volatile boolean loaded;
    private volatile boolean polling;
    /** 等待网关就绪的轮次：Activity 销毁/重开时作废旧后台线程的回调，避免对已销毁页面调 loadPage。 */
    private int pollGen;
    private volatile ValueCallback<Uri[]> fileCallback;
    /** 文件选择器是否已经在前台：防止同时弹出两个 chooser 抢同一个回调。 */
    private volatile boolean fileChooserActive;

    /** 「跳转到某页」的轮次号与待撤销的定时任务：页面重载/销毁时整体作废。 */
    private int jumpGen;
    private final java.util.ArrayList<Runnable> jumpTasks = new java.util.ArrayList<>();
    /** 重建 WebView 期间挡住重复回调，别一次死两个进程建出三个页面。 */
    private volatile boolean webRebuilding;
    /** 上次看到的 MagpieApi 自愈时间戳：变了就重载 WebView。 */
    private long lastSeenHealAt;
    /** Activity 不可见后，按设置延迟释放 WebView；不碰 GatewayService。 */
    private boolean appInBackground;
    private boolean webReleased;
    private final Runnable releaseWebTask = this::releaseWebForBackground;
    /** 网关刚更新/启动慢时，等待阶段先显示提示，别让 WebView 一直空白。 */
    private final Runnable showOpeningTask = this::showOpeningStatus;
    /** 页面加载期间的原生遮罩：首屏真正画出内容后才撤掉，避免白屏。 */
    private volatile boolean coveringLoad;
    private volatile boolean pageFinished;
    private long coverDeadline;
    /** 30s load countdown: spinner + "30S" text above the three buttons. */
    private View loadCountdown;
    private TextView loadCountdownText;
    private long loadCountdownDeadline;
    private volatile boolean loadCountdownActive;
    private boolean loadTimeoutShown;
    private final Runnable loadCountdownTick = this::tickLoadCountdown;
    private final Runnable pollPageVisibleTask = this::pollPageVisible;
    private final Runnable coverFallbackTask = this::onLoadCoverTimeout;

    // ------------------------------------------------------------------

    /** 当前 APK 是否 debuggable（等价于 BuildConfig.DEBUG，手工构建也能用）。 */
    private boolean isDebuggableBuild() {
        try {
            return (getApplicationInfo().flags
                    & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        } catch (Throwable t) {
            return false;   // 拿不到就当发布版，宁可不给调试
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DiagServer.currentActivity = this; // 供诊断端口 /views 抓视图树
        Prefs.webKey(this);
        setContentView(R.layout.activity_main);
        // 按设置决定是否从系统「最近任务」隐藏（防手滑划掉）
        NativeHome.applyHideFromRecents(this, Prefs.hideFromRecents(this));

        web = findViewById(R.id.web);
        overlay = findViewById(R.id.overlay);
        overlayScroll = findViewById(R.id.overlay);
        statusTitle = findViewById(R.id.status_title);
        statusBody = findViewById(R.id.status_body);
        loadCountdown = findViewById(R.id.status_countdown);
        loadCountdownText = findViewById(R.id.status_countdown_text);
        retry = findViewById(R.id.status_retry);
        showLog = findViewById(R.id.status_show_log);
        statusSettings = findViewById(R.id.status_settings);
        webCard = findViewById(R.id.web_card);

        statusBody.setMovementMethod(new ScrollingMovementMethod());

        setupImmersive();
        applyTheme();

        setupWebView(savedInstanceState);

        retry.setOnClickListener(v -> startGatewayAndWait());
        showLog.setOnClickListener(v -> showLog());
        statusSettings.setOnClickListener(v -> openSettings());

        startGatewayAndWait();
        // 更新检查、后台保活引导、Marvis / 插件导入等壳侧动作都在原生主界面做
    }

    // ------------------------------------------------------------------
    // 沉浸：状态栏/导航栏透明，内容铺到屏幕边
    // ------------------------------------------------------------------

    private void setupImmersive() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        applySystemBars(M3.current(this)[M3.SURFACE]);

        // 没有壳顶栏了：WebView 直接让出状态栏，底部让出导航条。
        //
        // 这里必须用 WindowInsets 的真实值，不能用反射来的 status_bar_height /
        // navigation_bar_height：那些资源值是「三键导航」的固定高度（48dp = 132px），
        // 手势导航下系统条实际只有 16dp（44px），按 48dp 留就会在底栏下面多出
        // 约 32dp 的空白（用户实测「底栏和导航条离太远」）。
        // insets 由系统按当前导航方式给出，旋转/分屏/切三键也会自动更新。
        installInsetsPadding();
    }

    /** 用真实 WindowInsets 给 WebView 区域和错误页留系统栏空间。 */
    private void installInsetsPadding() {
        final View target = webCard;
        if (target == null) {
            int sb = barHeight("status_bar_height");
            int nav = barHeight("navigation_bar_height");
            overlay.setPadding(0, sb, 0, nav);
            return;
        }
        // 先按老办法铺一次兜底：万一 listener 因为窗口还没 attach 而不触发，
        // 界面至少是正确的（只是底部可能多留一点），不会压到系统条下面。
        int sbf = barHeight("status_bar_height");
        int navf = barHeight("navigation_bar_height");
        target.setPadding(0, sbf, 0, navf);
        if (overlay != null) {
            overlay.setPadding(0, sbf, 0, navf);
        }
        target.setOnApplyWindowInsetsListener((v, ins) -> {
            applyBarInsets(ins);
            return ins;
        });
        target.requestApplyInsets();
        // listener 在「窗口还没 attach」时不会回调，这里主动读一次；
        // onResume 还会再读，覆盖旋转/分屏/切导航方式的情况。
        applyInsetsNow();
    }

    /** 主动从当前窗口读一次 insets（不依赖 listener 是否触发）。 */
    private void applyInsetsNow() {
        if (webCard == null) {
            return;
        }
        try {
            android.view.WindowInsets ins =
                    getWindow().getDecorView().getRootWindowInsets();
            if (ins != null) {
                applyBarInsets(ins);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按「WindowInsets − 网页 env」算出真正该由壳补的留白。 */
    private void applyBarInsets(android.view.WindowInsets ins) {
        if (webCard == null) {
            return;
        }
        int[] r = systemBarInsets(ins);
        // 极少数 ROM 会给 0：退回反射值，宁可多留也不要压在系统条下面。
        if (r[0] <= 0) {
            r[0] = barHeight("status_bar_height");
        }
        if (r[3] <= 0) {
            r[3] = barHeight("navigation_bar_height");
        }
        int top = r[0];
        int bottom = r[3];
        // 减去网页已经用 env() 留掉的那部分，保证「网页 + 壳」加起来只有一份。
        if (envTopCss >= 0) {
            top = Math.max(0, r[0] - Math.round(envTopCss * density()));
        }
        if (envBottomCss >= 0) {
            bottom = Math.max(0, r[3] - Math.round(envBottomCss * density()));
        }
        android.util.Log.i("MagpieInsets",
                "insets t=" + r[0] + " b=" + r[3] + " | env t=" + envTopCss + " b=" + envBottomCss
                        + " | pad t=" + top + " b=" + bottom);
        webCard.setPadding(r[1], top, r[2], bottom);
        if (overlay != null) {
            overlay.setPadding(r[1], r[0], r[2], r[3]);   // 错误页不认 env，用全额
        }
    }

    /**
     * 系统栏真实占位（px）：{top, left, right, bottom}。
     *
     * <p>只用 systemBars / stable inset，**不含输入法**——键盘弹出交给
     * adjustResize 缩窗口，这里再算一次 IME 高度就会双份。
     */
    private static int[] systemBarInsets(android.view.WindowInsets ins) {
        if (ins == null) {
            return new int[]{0, 0, 0, 0};
        }
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets i = ins.getInsets(
                    android.view.WindowInsets.Type.systemBars());
            return new int[]{i.top, i.left, i.right, i.bottom};
        }
        return new int[]{ins.getStableInsetTop(), ins.getStableInsetLeft(),
                ins.getStableInsetRight(), ins.getStableInsetBottom()};
    }

    /** 系统栏高度（给别的界面复用，避免各自反射一遍）。 */
    static int barHeightOf(android.content.Context ctx, String name) {
        int id = ctx.getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id)
                : Math.round(24 * ctx.getResources().getDisplayMetrics().density);
    }

    private int barHeight(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    // ------------------------------------------------------------------
    // 外观：莫奈取色 / 自定义背景色
    // ------------------------------------------------------------------

    static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 0xff, ag = (a >> 8) & 0xff, ab = a & 0xff;
        int br = (b >> 16) & 0xff, bg2 = (b >> 8) & 0xff, bb = b & 0xff;
        int r = Math.round(ar + (br - ar) * t);
        int g = Math.round(ag + (bg2 - ag) * t);
        int bl = Math.round(ab + (bb - ab) * t);
        return Color.rgb(r, g, bl);
    }

    static boolean darkColor(int c) {
        double lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
        return lum < 0.5;
    }

    /** 一块 M3 圆角底。 */
    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    /** M3 filled tonal 按钮：secondary container 底 + on-secondary container 字。 */
    private void tonalButton(Button b, int[] s) {
        b.setBackground(rounded(s[M3.SECONDARY_CONTAINER], 20));
        b.setTextColor(s[M3.ON_SECONDARY_CONTAINER]);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(24), dp(12), dp(24), dp(12));
    }

    /**
     * 只给错误页上色：整个界面就是一个 WebView，magpie 自己的配色由它决定，
     * 壳不越权改。
     */
    private void applyTheme() {
        int[] s = M3.current(this);
        int surface = s[M3.SURFACE];

        // 网页已经报过主题色时用它：onResume 重跑 applyTheme 不会把状态栏跳回壳底色。
        int page = webThemeColor != 0 ? webThemeColor : surface;
        findViewById(R.id.root).setBackgroundColor(page);
        if (webCard != null) {
            webCard.setBackgroundColor(page);
        }
        overlay.setBackgroundColor(surface);   // 错误页始终用壳底色

        applySystemBars(page);

        statusTitle.setTextColor(s[M3.ON_SURFACE]);
        statusBody.setTextColor(s[M3.ON_SURFACE_VARIANT]);
        tonalButton(retry, s);
        tonalButton(showLog, s);
        tonalButton(statusSettings, s);
    }

    /** 网页最近一次上报的 --bg；0 = 还没报过（用壳主题色兜底）。 */
    private int webThemeColor = 0;

    /** 已经为「登录页」自动重载过几次；最多两次，避免死循环。 */
    private int signInRetries;

    /**
     * 网页自己用 env(safe-area-inset-*) 留了多少（CSS px，-1 = 还没报）。
     *
     * <p>这个值必须减掉：magpie 的 app.css 里
     * {@code body.web:not(.panel){--tabbar:calc(50.5px + env(safe-area-inset-bottom))}}、
     * {@code .top{padding-top:calc(6px + env(safe-area-inset-top))}}，
     * 网页已经在算系统条了。壳再按 WindowInsets 全额补一遍就是双份——
     * 用户看到的「底栏离导航条太远」正是这么来的。
     */
    private float envTopCss = -1f;
    private float envBottomCss = -1f;

    /**
     * 网页主题色变化：同步 WebView 背后的底色 + 状态栏/导航栏图标明暗。
     *
     * <p>为什么读的是 CSS 变量 {@code --bg} 而不是 {@code getComputedStyle(body).backgroundColor}：
     * magpie 的 app.css 从不给 body 画背景（只有 body.panel 才画），body 的 computed
     * background 是 {@code rgba(0,0,0,0)}。按颜色解析会得到纯黑，把壳和状态栏全涂黑
     * ——PR #4 就栽在这里。
     */
    private void applyWebThemeColor(String cssColor) {
        int color = parseCssColor(cssColor);
        if (color == 0) {
            return;   // 透明/解析失败：保持现状，绝不拿黑顶上去
        }
        webThemeColor = color;
        findViewById(R.id.root).setBackgroundColor(color);
        if (webCard != null) {
            webCard.setBackgroundColor(color);
        }
        applySystemBars(color);
    }

    /**
     * 解析 #rgb / #rrggbb / #rrggbbaa / rgb() / rgba()；无法解析或 alpha≈0 返回 0。
     *
     * <p>alpha 这一条是刻意加的：透明色当成颜色用会把界面涂黑。
     */
    private static int parseCssColor(String s) {
        if (s == null) {
            return 0;
        }
        s = s.trim();
        if (s.isEmpty()) {
            return 0;
        }
        try {
            if (s.startsWith("#")) {
                String h = s.substring(1);
                if (h.length() == 3) {
                    h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1)
                            + h.charAt(2) + h.charAt(2);
                }
                if (h.length() == 8) {
                    int a = Integer.parseInt(h.substring(6, 8), 16);
                    if (a <= 2) {
                        return 0;
                    }
                    h = h.substring(0, 6);
                }
                return h.length() == 6
                        ? Color.rgb(Integer.parseInt(h.substring(0, 2), 16),
                                    Integer.parseInt(h.substring(2, 4), 16),
                                    Integer.parseInt(h.substring(4, 6), 16)) : 0;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)"
                            + "(?:\\s*,\\s*([0-9.]+))?")
                    .matcher(s);
            if (m.find()) {
                String a = m.group(4);
                if (a != null && Double.parseDouble(a) <= 0.01) {
                    return 0;
                }
                return Color.rgb(Integer.parseInt(m.group(1)),
                                 Integer.parseInt(m.group(2)),
                                 Integer.parseInt(m.group(3)));
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static String hex(int c) {
        return I18n.format("#%06X", 0xFFFFFF & c);
    }




    /** 状态栏/导航栏透明，图标颜色按背景深浅翻。 */
    private void applySystemBars(int pageColor) {
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        boolean light = !darkColor(pageColor);
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }


    @Override
    protected void onResume() {
        super.onResume();
        appInBackground = false;
        DiagServer.currentActivity = this; // 回前台重新登记（WebView 页也能看）
        ui.removeCallbacks(releaseWebTask);
        // 回前台若页面还活着就重新起心跳（幂等：先撤再加，别叠两份）
        ui.removeCallbacks(heartbeat);
        if (loaded && web != null) {
            ui.postDelayed(heartbeat, 15000);
        }
        // 旋转、分屏、三键↔手势切换后重新量一次系统栏（listener 本身也会回调，
        // 这里只是保证从后台回来时也刷新）。
        applyInsetsNow();
        ui.removeCallbacks(loginRequestPoll);
        ui.postDelayed(loginRequestPoll, 500);
        // MagpieApi 自愈成功了（web key 已对齐）→ 用新 ?k= 重新加载 WebView，别停在 Sign in 页
        if (MagpieApi.webHealAt > lastSeenHealAt) {
            lastSeenHealAt = MagpieApi.webHealAt;
            if (web != null && isInternal(web.getUrl())) {
                web.reload();
            }
        }
        if (webReleased && web == null) {
            rebuildWeb(false);
            // Do not clear the flag here: rebuildWeb clears it only after the new WebView exists.
        }
        // 从设置页回来可能换了背景/莫奈色，重画一遍
        applyTheme();
        GatewayService.syncNotification(this, GatewayService.isAlive());
        String patchNote = GatewayService.takePatchNote();
        if (patchNote != null && !patchNote.isEmpty()) {
            I18n.toast(this, patchNote, Toast.LENGTH_LONG).show();
        }
        if (!loaded && !polling && (GatewayService.isAlive() || GatewayService.isReady() || GatewayService.isStarting())) {
            poll();
        }
    }

    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (!loaded) {
                return;
            }
            if (!GatewayService.isAlive()) {
                showStatus();
            } else {
                ui.postDelayed(this, 15000);
            }
        }
    };

    /** 每秒看插件是否请求壳开网页登录（HOME/magpie-browser-login-request.json）；前台才跑。 */
    private final Runnable loginRequestPoll = new Runnable() {
        @Override
        public void run() {
            if (appInBackground) {
                return;
            }
            WebLoginActivity.LoginRequest r = WebLoginActivity.takeLoginRequest(MainActivity.this);
            if (r != null) {
                startActivity(new Intent(MainActivity.this, WebLoginActivity.class)
                        .putExtra(WebLoginActivity.EXTRA_PROVIDER, r.provider)
                        .putExtra(WebLoginActivity.EXTRA_URL, r.url)
                        .putExtra(WebLoginActivity.EXTRA_DOMAINS, r.domains)
                        .putExtra(WebLoginActivity.EXTRA_TOKEN_FILE, r.tokenFile));
            }
            ui.postDelayed(this, 1000);
        }
    };

    /**
     * 通知点击在 singleTask Activity 已存在时走这里，而不是再创建一个窗口。
     * 只刷新壳状态；不重启网关、不重新 loadUrl，避免打断正在进行的页面操作。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        GatewayService.syncNotification(this, GatewayService.isAlive());
        // 已经有一扇 MainActivity 在栈上（singleTop）时，若这次带 view，按新 URL 重新加载一次
        String v = sanitizeView(intent == null ? null : intent.getStringExtra(EXTRA_VIEW));
        if (v != null && web != null) {
            loaded = false;
            loadPage();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(heartbeat);
        ui.removeCallbacks(loginRequestPoll);
        webReturnAt = System.currentTimeMillis();
    }

    @Override
    protected void onStop() {
        super.onStop();
        appInBackground = true;
        // 退后台收掉文件选择回调，别让 WebView/页面挂着等结果（否则泄漏/卡死）
        // 注意：全屏系统文件选择器会使本 Activity onStop，但此时不能清回调！
        // 只有不在文件选择流程中（用户真的切走）才清理；选择器返回时会走 onActivityResult。
        if (!isChangingConfigurations() && !fileChooserActive) {
            clearFileCallback();
        }
        ui.removeCallbacks(releaseWebTask);
        int minutes = Prefs.webReleaseMinutes(this);
        if (minutes > 0 && !isChangingConfigurations()) {
            long delay = minutes * 60_000L;
            Log.i(TAG, "后台页面释放计时开始：" + minutes + " 分钟");
            ui.postDelayed(releaseWebTask, delay);
        }
    }

    @Override
    protected void onDestroy() {
        // 诊断端口别攥着已销毁的 Activity（会连带整棵 View 树一起泄漏）
        if (DiagServer.currentActivity == this) {
            DiagServer.currentActivity = null;
        }
        webReturnAt = System.currentTimeMillis();
        // 作废还在等待的 poll 后台线程：它回来时不能再碰已销毁的 Activity / 已置空的 web
        pollGen++;
        polling = false;
        ui.removeCallbacks(releaseWebTask);
        ui.removeCallbacks(showOpeningTask);
        ui.removeCallbacks(pollPageVisibleTask);
        ui.removeCallbacks(coverFallbackTask);
        stopLoadCountdown();
        coveringLoad = false;
        ui.removeCallbacks(heartbeat);
        clearFileCallback();
        destroyWeb();
        super.onDestroy();
    }

    /**
     * 返回键：交给 WebView 历史。magpie 内核自带 webback.js，二级页面/弹层/菜单
     * 会压入历史记录并在 popstate 时逐级关闭；历史空了再回退到原生界面。
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null) {
            if (web.canGoBack()) {
                web.goBack();
                return true;
            }
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SETTINGS) {
            if (resultCode == RESULT_OK) {
                // 设置页自己会在端口/局域网/更新源变化时重启网关；这里**不再**
                // 重启第二遍 —— 以前两边各重启一次，日志里就是连着两条 exec 启动，
                // 两个进程抢同一个端口，正在跑的请求也被打断。
                loaded = false;
                poll();
            }
        } else if (requestCode == REQ_UPDATE) {
            if (resultCode == RESULT_OK) {
                // 更新页换掉了二进制并重启了网关：丢掉旧页面，等新进程上线
                loaded = false;
                GatewayService.resetState();
                startGatewayAndWait();
            }
        } else if (requestCode == REQ_FILE) {
            fileChooserActive = false;
            ValueCallback<Uri[]> cb = fileCallback;
            fileCallback = null;
            if (cb != null) {
                cb.onReceiveValue(data != null && data.getData() != null
                        ? new Uri[]{data.getData()} : null);
            }
        } else if (requestCode == PluginTools.REQ_PLUGIN_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                PluginTools.onFolderPicked(this, data.getData(), this::styleDialog);
            }
        } else if (requestCode == FileManager.REQ_IMPORT_FILE) {
            if (resultCode == RESULT_OK && data != null) {
                FileManager.onFilePicked(this, new Ui(this), data.getData());
            }
        } else if (requestCode == BackupCenter.REQ_RESTORE
                || requestCode == BackupCenter.REQ_MAGPIE_RESTORE) {
            // 备份恢复也要能在网页上发起：这两个面板现在就地弹在 MainActivity 上
            if (resultCode == RESULT_OK && data != null) {
                BackupCenter.onPicked(this, requestCode, resultCode, data);
            }
        }
    }

    // ------------------------------------------------------------------
    // WebView
    // ------------------------------------------------------------------

    private void setupWebView(Bundle saved) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        // 网页里的「原生菜单」按钮 → 打开原生菜单（仅内部页可用，见 openNativeMenuFromWeb 二次校验）
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void openNativeMenu() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        openNativeMenuFromWeb();
                    }
                });
            }

            /**
             * 网页里的悬浮球「插件」项：让网页自己切到对应视图。
             *
             * <p>和 openE2SciLogin 一样必须自校验来源，只认内部页。
             */
            @android.webkit.JavascriptInterface
            public void openView(final String view) {
                final String v = sanitizeView(view);
                if (v == null || v.isEmpty()) {
                    return;
                }
                // JavaScriptInterface runs on WebView's private bridge thread.
                // bridgeAllowed() calls WebView.getUrl(), which is UI-thread-only;
                // doing it here throws and the helper's catch makes every request
                // silently look unauthorized. Validate only after posting to UI.
                Log.i(TAG, "收到网页切视图桥请求: " + v);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!bridgeAllowed()) {
                            Log.w(TAG, "忽略非内部页的网页切视图请求: " + v);
                            return;
                        }
                        Log.i(TAG, "网页请求切视图: " + v);
                        openViewFromWeb(v);
                    }
                });
            }

            /** 悬浮球「退出后台」：回到 App 原生界面（NativeHome），不是退出 App。 */
            @android.webkit.JavascriptInterface
            public void exitConsole() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!bridgeAllowed()) {
                            return;
                        }
                        Log.i(TAG, "网页请求退出后台，回原生界面");
                        leaveConsole();
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public void openE2SciLogin() {
                // 与 openView 一样：先切到 UI 线程，再读取 WebView.getUrl() 做来源校验。
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!bridgeAllowed()) {
                            return;
                        }
                        openE2SciLoginFromWeb();
                    }
                });
            }

            /**
             * 网页把 --bg 的实际值报上来，壳据此决定状态栏/导航栏图标的明暗。
             *
             * <p>只动「图标明暗 + WebView 背后的底色」，不动错误页（overlay）——
             * 错误页是原生内容，跟着壳主题走，混进网页色会出现深底深字。
             * 和安全相关的一样，只有内部页才受理。
             */
            /**
             * 网页上报它自己用 env(safe-area-inset-*) 留了多少（CSS px）。
             * 壳按「WindowInsets 减去这个值」来补，避免双份留白。
             */
            @android.webkit.JavascriptInterface
            public void setWebSafeArea(final String topCss, final String bottomCss) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            envTopCss = Float.parseFloat(topCss);
                            envBottomCss = Float.parseFloat(bottomCss);
                        } catch (Exception ignored) {
                            return;
                        }
                        android.util.Log.i("MagpieInsets",
                                "网页 env: top=" + envTopCss + "px bottom=" + envBottomCss + "px");
                        if (webCard != null) {
                            webCard.requestApplyInsets();
                        }
                        if (coveringLoad && pageFinished) {
                            ui.removeCallbacks(pollPageVisibleTask);
                            ui.postDelayed(pollPageVisibleTask, 200);
                        }
                    }
                });
            }

            @android.webkit.JavascriptInterface
            public void setWebThemeColor(final String cssColor) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                            return;
                        }
                        applyWebThemeColor(cssColor);
                    }
                });
            }
        }, "MagpieAndroid");
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        // 恢复可缩放能力 + 跟随系统字体缩放：之前固定 100 并禁用缩放，
        // 系统大字体在 WebView 页面里完全不生效
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        // 让网页自己的 <meta name="viewport" content="width=device-width"> 生效：
        // useWideViewPort=true = 支持 viewport meta；loadWithOverviewMode=true = 按该宽度铺满屏幕。
        // **不设**这两项时 WebView 退回默认宽视口（约 980px），magpie 网页
        // @media(max-width:760px) 的手机适配不命中，就会出现「App 内是桌面版、底部 tab
        // 挤成一行，浏览器打开却正常」——正是这里必须设的原因。（旧注释把因果写反了。）
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // 跟随系统字体缩放（原来固定 100 忽略系统设置）
        int textZoom = 100;
        try {
            float fs = getResources().getConfiguration().fontScale;
            if (fs > 0f) {
                textZoom = Math.round(Math.min(1.6f, Math.max(0.85f, fs)) * 100);
            }
        } catch (Throwable ignored) {
        }
        s.setTextZoom(textZoom);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptFileSchemeCookies(true);
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                lastInternal = isInternal(url);
                if (isInternal(url)) {
                    pageFinished = false;
                    showLoadCover(false);
                }
            }

            /**
             * 页面渲染进程被系统回收（内存压力、长时间后台、渲染崩溃）时，
             * 不接管的话 Android 会把整个 App 一起杀掉 —— 表现为闪退。
             * 返回 true 表示自己处理：丢掉这个 WebView，重建一个再加载。
             */
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    return false;
                }
                boolean crashed = detail != null && detail.didCrash();
                Log.w(TAG, "WebView 渲染进程结束（didCrash=" + crashed + "），准备重建");
                ui.post(() -> rebuildWeb(crashed));
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (isInternal(u)) {
                    return false;
                }
                String scheme = schemeOf(u);
                if (!"http".equals(scheme) && !"https".equals(scheme) && !"intent".equals(scheme)) {
                    // javascript:/about:/data:/blob: 是页面自己的动作（复制、下载、
                    // 打开面板都靠它们），交给外部 Activity 会把页面打断；留在
                    // WebView 里由页面自己处理。
                    return false;
                }
                openExternal(u);
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()
                        && isInternal(request.getUrl().toString())) {
                    confirmGatewayDown();
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            WebResourceResponse response) {
                if (request != null && request.isForMainFrame()
                        && isInternal(request.getUrl().toString())
                        && response.getStatusCode() >= 500) {
                    confirmGatewayDown();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (isInternal(url)) {
                    loaded = true;
                    lastInternal = true;
                    injectFloatingOrb();
                    injectAndroidCss();
                    pageFinished = true;
                    ui.removeCallbacks(pollPageVisibleTask);
                    ui.postDelayed(pollPageVisibleTask, 300);
                    // 记住控制后台最后停留的完整地址（含 ?k=），供菜单「复制上次网页地址」用
                    try {
                        Prefs.setLastWebUrl(MainActivity.this,
                                view != null ? view.getUrl() : url);
                    } catch (Exception ignored) {
                    }
                    if (coveringLoad) {
                        // 等首屏可见元素出来后再撤遮罩（下方 pollPageVisibleTask 负责）
                        showLoadCover(true);
                    } else {
                        hideOverlay();
                    }
                    jumpToRequestedView();
                    detectSignInPage();
                    if (!GatewayService.isAlive()) {
                        confirmGatewayDown();
                    } else {
                        ui.postDelayed(heartbeat, 15000);
                    }
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                AlertDialog alert = new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t(view.getTitle()))
                        .setMessage(I18n.t(message))
                        .setCancelable(false)
                        .setPositiveButton(android.R.string.ok, (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .create();
                // 和 onJsPrompt 一致：白底 + 发丝边 + 大圆角，不用系统默认直角框
                Ui.style(MainActivity.this, alert);
                alert.show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                AlertDialog confirm = new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t(view.getTitle()))
                        .setMessage(I18n.t(message))
                        .setCancelable(false)
                        .setPositiveButton(android.R.string.ok, (d, w) -> result.confirm())
                        .setNegativeButton(android.R.string.cancel, (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .create();
                Ui.style(MainActivity.this, confirm);
                confirm.show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue,
                                      JsPromptResult result) {
                AlertDialog.Builder b = new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t(view.getTitle()))
                        .setMessage(I18n.t(message))
                        .setCancelable(false);
                final android.widget.EditText input = new android.widget.EditText(MainActivity.this);
                input.setText(defaultValue);
                b.setView(input);
                b.setPositiveButton(android.R.string.ok, (d, w) -> result.confirm(input.getText().toString()));
                b.setNegativeButton(android.R.string.cancel, (d, w) -> result.cancel());
                b.setOnCancelListener(d -> result.cancel());
                // 和全站弹窗统一：白底 + 发丝边 + 大圆角（系统默认是直角白框）
                android.app.AlertDialog promptDlg = b.create();
                Ui.style(MainActivity.this, promptDlg);
                promptDlg.show();
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                WebView.HitTestResult hit = view.getHitTestResult();
                String extra = hit == null ? null : hit.getExtra();
                if (extra != null && !extra.isEmpty() && !isInternal(extra)) {
                    String scheme = schemeOf(extra);
                    if ("http".equals(scheme) || "https".equals(scheme) || "intent".equals(scheme)) {
                        openExternal(extra);
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // magpie's page asks for the microphone and the camera for its
                // agent tools; nothing on this device is worth capturing, so
                // the request is answered so it does not sit there forever
                request.deny();
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                callback.invoke(origin, false, false);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileChooserActive) {
                    // 已经有一个选择器在前台：拒绝这次重复请求，避免两个 chooser 抢回调
                    callback.onReceiveValue(null);
                    return true;
                }
                fileChooserActive = true;
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                // accept 写的是 MIME（"text/plain"）还是扩展名（".md,.txt"）？
                // 扩展名列表不是合法 MIME，setType 后系统选择器要么打不开、要么
                // 什么都选不了（插件页的 accept=".md,.markdown,.txt,.json,.zip"
                // 就踩的这条）。扩展名一律放 */* —— 让用户选任何文件，类型检查由
                // 网页自己的 JS 做（file.name 后缀、file.text() 解析都在页面里）。
                String type = "*/*";
                if (params != null) {
                    String[] mime = params.getAcceptTypes();
                    if (mime != null && mime.length > 0 && mime[0] != null
                            && mime[0].contains("/") && !mime[0].startsWith(".")) {
                        type = mime[0];
                    }
                }
                intent.setType(type);
                try {
                    startActivityForResult(intent, REQ_FILE);
                } catch (Exception e) {
                    Log.w(TAG, "no file picker: " + e);
                    callback.onReceiveValue(null);
                    fileCallback = null;
                    fileChooserActive = false;
                }
                return true;
            }
        });

        web.setDownloadListener((url, userAgent, contentDisposition, mimetype, rowId) -> {
            // the page's own fetch handles its downloads; anything else goes
            // to the browser, which is where a link belongs
            if (isInternal(url)) {
                return;
            }
            openExternal(url);
        });

        web.setPadding(0, 0, 0, 0);
        // 保留细滚动条给长内容一点位置感（原先是全隐藏）
        web.setVerticalScrollBarEnabled(true);
        web.setHorizontalScrollBarEnabled(false);
        // 只在 debuggable 构建里开远程调试。
        // 原来无条件 true：release 包同样生效，只要接通一台已授权的 USB 电脑，
        // 就能经 DevTools 对全部 WebView（后台 + 登录页共享同一 profile）
        // 执行任意 JS、读 Cookie/localStorage，等于接管后台和第三方登录态。
        // 本项目手工构建、没有 BuildConfig，所以直接读 ApplicationInfo 的标志。
        WebView.setWebContentsDebuggingEnabled(isDebuggableBuild());

        if (saved != null && saved.containsKey("magpie_web_state")) {
            web.restoreState(saved);
        }
    }

    /**
     * 到时只释放页面：不 stop/restart 服务、不碰 magpie ELF、不影响 3425 上的请求。
     * 回到前台时 onResume 发现 web=null，再创建新的 WebView。
     */
    private void releaseWebForBackground() {
        if (!appInBackground || web == null || webRebuilding || isChangingConfigurations()) {
            return;
        }
        Log.i(TAG, "后台超时，释放 WebView；网关继续运行");
        destroyWeb();
        webReleased = true;
    }

    /** 彻底销毁当前 WebView 并置空（后台释放与 Activity 销毁共用，避免泄漏）。 */
    private void destroyWeb() {
        // 页面要销毁/重建：作废所有待跑的跳转重试
        jumpGen++;
        cancelJumpTasks();
        WebView w = web;
        if (w == null) {
            return;
        }
        try {
            ViewGroup parent = (ViewGroup) w.getParent();
            if (parent != null) {
                parent.removeView(w);
            }
        } catch (Exception ignored) {
        }
        try {
            w.setWebViewClient(null);
            w.setWebChromeClient(null);
            w.stopLoading();
            w.destroy();
        } catch (Exception e) {
            Log.w(TAG, "销毁 WebView 失败", e);
        }
        web = null;
    }

    /** 清掉挂起的文件选择回调（退后台/销毁时调用），否则页面/WebView 挂住不释放。 */
    private void clearFileCallback() {
        fileChooserActive = false;
        ValueCallback<Uri[]> cb = fileCallback;
        fileCallback = null;
        if (cb != null) {
            try {
                cb.onReceiveValue(null);
            } catch (Exception ignored) {
            }
        }
    }


    /**
     * 渲染进程没了：旧 WebView 实例已经作废（不能复用），销毁后在同一个
     * FrameLayout 里新建一个，重新绑定客户端再加载页面。
     *
     * <p>不 restoreState —— 页面状态本来就存在那个死掉的渲染进程里，
     * 直接重新加载首页最可靠。网关的数据不受影响。
     */
    private void rebuildWeb(final boolean crashed) {
        if (webRebuilding || isFinishing() || isDestroyed() || webCard == null) {
            return;
        }
        webRebuilding = true;
        try {
            ViewGroup parent = (ViewGroup) webCard;
            if (web != null) {
                try { web.setWebViewClient(null); } catch (Exception ignored) {}
                try { parent.removeView(web); } catch (Exception ignored) {}
                try { web.destroy(); } catch (Exception ignored) {}
            }

            web = new WebView(this);
            web.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            parent.addView(web);

            setupWebView(null);
            web.setBackgroundColor(M3.current(this)[M3.SURFACE]);

            loaded = false;
            if (webReleased) webReleased = false;
            I18n.toast(this, crashed ? R.string.web_render_crashed : R.string.web_restarted,
                    Toast.LENGTH_LONG).show();
            if (GatewayService.isAlive() || GatewayService.isReady()) {
                loadPage();
            } else {
                showStatus();
            }
        } catch (Exception e) {
            Log.e(TAG, "重建 WebView 失败", e);
            loaded = false;
            showStatus();
        } finally {
            webRebuilding = false;
        }
    }

    /**
     * 真正的 magpie 页面 = http(s) + 本机主机 + magpie 自己的端口。
     *
     * <p>复制按钮、下载、剪贴板这些页面内动作会用到 {@code javascript:}、
     * {@code about:}、{@code blob:}、{@code data:} 之类的地址：它们既不该被当成
     * "外部链接"交给系统浏览器，也不该被当成"我们的页面出错"。以前只按 host
     * 判断（这些地址的 host 是空的就落到 else 分支），一次复制就可能把整页顶成
     * 网关错误页。这里把协议和端口都算进来。
     */
    private boolean isInternal(String url) {
        String scheme = schemeOf(url);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        String host = hostOf(url);
        if (host.isEmpty()) {
            return false;
        }
        boolean local = host.equals("127.0.0.1") || host.equals("localhost")
                || host.equals("0.0.0.0") || host.equals("::1")
                || host.equals("magpie") || host.endsWith(".magpie")
                || internalHosts.contains(host);
        if (!local) {
            return false;
        }
        int port = portOf(url);
        return port == GatewayService.webPort(this) || port == GatewayService.gatewayPort(this);
    }

    /**
     * 在网页里注入可拖动的悬浮球（幂等）。
     *
     * <p>点一下弹两项：<b>菜单</b>走原生 {@link #openNativeMenuFromWeb()}，
     * <b>插件</b>直接让网页自己切到插件页（{@link #startViewJump}），
     * 省掉在手机上从网页菜单一层层翻进去。球可以上下拖、松手吸附到左右边缘，
     * 位置记在网页自己的 localStorage 里，网页刷新后还在原处。
     */
    private void injectFloatingOrb() {
        if (web == null) {
            return;
        }
        final String label = I18n.t("菜单");
        // 快捷菜单：第一项回原生界面，其余是网页里的七个页面（与侧边栏勾选的
        // 那七项一致）。文字跟随 App 语言，view 名必须是网页自己的 data-view。
        final String[][] items = {
                {"exit", I18n.t("退出后台")},
                {"providers", I18n.t("供应商")},
                {"routing", I18n.t("路由")},
                {"groups", I18n.t("路由组")},
                {"gateway", I18n.t("网关")},
                {"usage", I18n.t("用量")},
                {"masking", I18n.t("脱敏")},
                {"plugins", I18n.t("插件")},
        };
        final String[] iconPaths = {
                // 退出：门 + 向左箭头
                "M14 4h4a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-4M10 8l-4 4 4 4M6 12h10",
                // 供应商：两条横线 + 两个圆点
                "M4 8h16M4 16h16M9 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4M15 14a2 2 0 1 0 0 4 2 2 0 0 0 0-4",
                // 路由：三根柱
                "M5 19V9M12 19V5M19 19v-7",
                // 路由组：四宫格 + 加号
                "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM17 14v6M14 17h6",
                // 网关：两层机架
                "M3 4h18v7H3zM3 13h18v7H3zM7 7.5h.01M7 16.5h.01",
                // 用量：坐标 + 柱状
                "M4 19V5M4 19h16M8 15v-4M12 15V8M16 15v-6",
                // 脱敏：眼睛
                "M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6-10-6-10-6zM12 9.4a2.6 2.6 0 1 0 0 5.2 2.6 2.6 0 0 0 0-5.2",
                // 插件：拼图块
                "M10 4h4v3a2 2 0 0 0 4 0V4h2v16H4v-4h2a2 2 0 0 0 0-4H4V4z",
        };
        StringBuilder itemsJs = new StringBuilder("var ITEMS=[");
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                itemsJs.append(',');
            }
            itemsJs.append("{v:").append(jsStr(items[i][0]))
                    .append(",t:").append(jsStr(items[i][1]))
                    .append(",p:").append(jsStr(iconPaths[i]))
                    .append(",exit:").append("exit".equals(items[i][0]) ? "1" : "0")
                    .append('}');
        }
        itemsJs.append("];");
        StringBuilder js = new StringBuilder(4096);
        js.append("(function(){")
                .append("var OLD=document.getElementById('magpie-orb');")
                .append("if(OLD&&OLD.parentNode)OLD.parentNode.removeChild(OLD);")
                .append("var OLD2=document.getElementById('magpie-orb-menu');")
                .append("if(OLD2&&OLD2.parentNode)OLD2.parentNode.removeChild(OLD2);")
                .append("var S=56,M=8,SK='magpieOrbSide',TK='magpieOrbTop';")
                // 深色网页给深色材质，浅色给白色毛玻璃
                .append("var dark=false;")
                .append("try{dark=matchMedia('(prefers-color-scheme: dark)').matches;}catch(_){}")
                .append("try{var c=getComputedStyle(document.body).backgroundColor;")
                .append("var p=(c||'').replace(/[^0-9,]/g,'').split(',');")
                .append("if(p.length>=3){var l=(+p[0])*0.299+(+p[1])*0.587+(+p[2])*0.114;")
                .append("if(!isNaN(l))dark=l<110;}}catch(_){}")
                .append("var orbBg=dark?'rgba(38,42,56,0.92)':'rgba(255,255,255,0.88)';")
                .append("var orbBd=dark?'rgba(255,255,255,0.18)':'rgba(255,255,255,0.95)';")
                .append("var cardBg=dark?'rgba(30,34,46,0.98)':'rgba(255,255,255,0.99)';")
                .append("var cardBd=dark?'rgba(255,255,255,0.14)':'rgba(0,0,0,0.05)';")
                .append("var ink=dark?'#eef0f6':'#23262e',ink2=dark?'#a7aeba':'#7b8291';")
                // 球
                .append("var b=document.createElement('div');b.id='magpie-orb';")
                .append("b.setAttribute('role','button');b.setAttribute('aria-label',")
                .append(jsStr(label)).append(");")
                .append("var side='right';try{side=localStorage.getItem(SK)||'right';}catch(_){}")
                .append("var top=NaN;try{top=parseFloat(localStorage.getItem(TK));}catch(_){}")
                .append("if(!isFinite(top))top=Math.round(innerHeight*0.3);")
                .append("top=Math.max(M,Math.min(top,innerHeight-S-M));")
                .append("b.style.cssText='position:fixed;'+(side==='left'?'left':'right')+':'+M+'px;")
                .append("top:'+top+'px;width:'+S+'px;height:'+S+'px;border-radius:50%;z-index:2147483646;")
                .append("touch-action:none;-webkit-tap-highlight-color:transparent;")
                .append("display:flex;align-items:center;justify-content:center;background:'+orbBg+';")
                .append("border:1px solid '+orbBd+';")
                .append("box-shadow:0 6px 18px rgba(30,40,80,.20),0 1px 2px rgba(0,0,0,.06);")
                .append("backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);")
                .append("cursor:pointer;transition:box-shadow .16s,transform .16s';")
                // 球里放网页自己的 logo，取不到就退回一个 M
                .append("var logo=null;")
                .append("try{logo=document.querySelector('header.top .brand svg,header.top .brand img,.brand svg,.brand img');}")
                .append("catch(_){}")
                .append("if(logo){logo=logo.cloneNode(true);logo.style.pointerEvents='none';")
                .append("if(logo.tagName&&logo.tagName.toLowerCase()==='svg'){logo.setAttribute('width','26');logo.setAttribute('height','26');}")
                .append("else{logo.style.width='26px';logo.style.height='26px';logo.style.objectFit='contain';}")
                .append("b.appendChild(logo);}")
                .append("else{var tx0=document.createElement('span');tx0.textContent='M';")
                .append("tx0.style.cssText='font:600 20px/1 -apple-system,system-ui,sans-serif;color:'+ink+';pointer-events:none';")
                .append("b.appendChild(tx0);}")
                .append("document.body.appendChild(b);")
                // 菜单卡片
                .append("var m=document.createElement('div');m.id='magpie-orb-menu';")
                .append("m.style.cssText='position:fixed;z-index:2147483647;min-width:212px;max-width:76vw;")
                .append("border-radius:16px;overflow:hidden;background:'+cardBg+';border:1px solid '+cardBd+';")
                .append("box-shadow:0 18px 40px rgba(30,40,80,.24),0 2px 6px rgba(0,0,0,.06);")
                .append("display:none;max-height:'+Math.max(220,innerHeight-140)+'px;overflow-y:auto;")
                .append("-webkit-overflow-scrolling:touch';")
                .append(itemsJs)
                .append("function row(it){")
                .append("var r=document.createElement('div');")
                .append("r.style.cssText='display:flex;align-items:center;gap:12px;padding:12px 15px;cursor:pointer;")
                .append("-webkit-tap-highlight-color:transparent';")
                .append("var fg=it.exit?'#d64545':(dark?'#aab3c4':'#5a6478');")
                .append("var bg=it.exit?(dark?'rgba(214,69,69,.16)':'#fdeeee'):(dark?'rgba(255,255,255,.07)':'#f1f4fa');")
                .append("var ic=document.createElement('div');")
                .append("ic.style.cssText='width:32px;height:32px;border-radius:10px;flex:0 0 auto;display:flex;")
                .append("align-items:center;justify-content:center;background:'+bg+';color:'+fg+';';")
                .append("ic.innerHTML='<svg viewBox=\"0 0 24 24\" width=\"19\" height=\"19\" fill=\"none\"")
                .append(" stroke=\"currentColor\" stroke-width=\"1.9\" stroke-linecap=\"round\"")
                .append(" stroke-linejoin=\"round\"><path d=\"'+it.p+'\"/></svg>';")
                .append("var tx=document.createElement('div');tx.textContent=it.t;")
                .append("tx.style.cssText='min-width:0;font:500 15px/1.3 -apple-system,system-ui,sans-serif;color:'")
                .append("+(it.exit?'#d64545':ink)+';';")
                .append("r.appendChild(ic);r.appendChild(tx);")
                .append("r.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();hide();")
                .append("try{if(it.exit){MagpieAndroid.exitConsole();}else{MagpieAndroid.openView(it.v);}}catch(_){}});")
                .append("return r;}")
                .append("function sep(){var d=document.createElement('div');")
                .append("d.style.cssText='height:1px;margin:5px 14px;background:'")
                .append("+(dark?'rgba(255,255,255,.10)':'rgba(0,0,0,.06)');return d;}")
                .append("for(var i=0;i<ITEMS.length;i++){m.appendChild(row(ITEMS[i]));")
                .append("if(i===0)m.appendChild(sep());}")
                .append("document.body.appendChild(m);")
                .append("function hide(){m.style.display='none';}")
                .append("function place(){m.style.display='block';")
                .append("var r=b.getBoundingClientRect(),mw=m.offsetWidth,mh=m.offsetHeight;")
                .append("var left=(r.left+r.width/2<innerWidth/2)?(r.right+10):(r.left-mw-10);")
                .append("left=Math.max(8,Math.min(left,innerWidth-mw-8));")
                .append("var tp=r.top+r.height/2-mh/2;tp=Math.max(60,Math.min(tp,innerHeight-mh-8));")
                .append("m.style.left=left+'px';m.style.top=tp+'px';}")
                .append("function toggle(){if(m.style.display==='block'){hide();}else{place();}}")
                // 拖动 + 轻点判定
                .append("var dragging=false,moved=false,sx=0,sy=0,ox=0,oy=0,downAt=0;")
                .append("b.addEventListener('pointerdown',function(e){")
                .append("dragging=true;moved=false;downAt=Date.now();")
                .append("var r=b.getBoundingClientRect();sx=e.clientX;sy=e.clientY;ox=r.left;oy=r.top;")
                .append("b.style.transition='none';")
                .append("try{b.setPointerCapture(e.pointerId);}catch(_){}")
                .append("e.preventDefault();});")
                .append("b.addEventListener('pointermove',function(e){")
                .append("if(!dragging)return;")
                .append("var dx=e.clientX-sx,dy=e.clientY-sy;")
                .append("if(Math.abs(dx)+Math.abs(dy)>6)moved=true;")
                .append("var nl=Math.max(M,Math.min(ox+dx,innerWidth-S-M));")
                .append("var nt=Math.max(M,Math.min(oy+dy,innerHeight-S-M));")
                .append("b.style.left=nl+'px';b.style.top=nt+'px';b.style.right='auto';")
                .append("e.preventDefault();});")
                .append("function endDrag(){")
                .append("if(!dragging)return;dragging=false;")
                .append("b.style.transition='left .2s cubic-bezier(.2,.8,.2,1),top .2s cubic-bezier(.2,.8,.2,1)';")
                .append("var r=b.getBoundingClientRect();")
                .append("var goLeft=r.left+r.width/2<innerWidth/2;")
                .append("var nt=Math.max(M,Math.min(r.top,innerHeight-S-M));")
                .append("b.style.left=(goLeft?M:(innerWidth-S-M))+'px';b.style.top=nt+'px';b.style.right='auto';")
                .append("try{localStorage.setItem(SK,goLeft?'left':'right');")
                .append("localStorage.setItem(TK,String(Math.round(nt)));}catch(_){}")
                .append("if(!moved&&Date.now()-downAt<480){toggle();}}")
                .append("b.addEventListener('pointerup',function(){endDrag();});")
                .append("b.addEventListener('pointercancel',function(){endDrag();});")
                .append("document.addEventListener('pointerdown',function(e){")
                .append("if(m.style.display!=='block')return;")
                .append("if(b.contains(e.target)||m.contains(e.target))return;hide();},true);")
                .append("addEventListener('resize',function(){if(m.style.display==='block')place();});")
                .append("})();");
        try {
            web.evaluateJavascript(js.toString(), null);
        } catch (Throwable ignored) {
        }
    }

    /** 去多余空白 + 防 magpie 文字被更新按钮压扁（flex-shrink:0）。 */
    /**
     * 认出 magpie 的 Sign in 页并自愈。
     *
     * <p>为什么要这一步：magpie 在部分内核上不采纳 MAGPIE_WEB_KEY，自己另生成一个
     * key。界面这边如果先用旧 key 把页面加载了，就会落到登录页；而 key 对齐之后
     * 没有任何东西叫 WebView 重载 —— 用户不切后台就永远停在登录框。
     *
     * <p>识别依据（实测）：正常页 {@code body.class} 含 {@code web}
     * （{@code window web masked}）；登录页的 body 没有 class，且有
     * {@code input[type=password]}、正文含 "Sign in"。
     *
     * <p>页面是 JS 渲染的，{@code onPageFinished} 时可能还没画完，所以隔几个时间点
     * 各查一次（0 / 400 / 1200 / 2400ms），任一次命中就处理。
     */
    private void detectSignInPage() {
        final String js = "(function(){try{"
                + "var b=document.body;if(!b)return 'unknown';"
                + "if(b.classList&&b.classList.contains('web'))return 'ok';"
                + "if(document.querySelector('input[type=password]'))return 'signin';"
                + "var t=(b.innerText||'').slice(0,240);"
                + "if(t.indexOf('Sign in')>=0||t.indexOf('Paste the key')>=0)return 'signin';"
                + "return 'unknown';"
                + "}catch(e){return 'unknown';}})();";
        for (long delay : new long[]{0L, 400L, 1200L, 2400L}) {
            ui.postDelayed(() -> {
                WebView w = web;
                if (w == null || isFinishing() || isDestroyed()) {
                    return;
                }
                try {
                    w.evaluateJavascript(js, value -> {
                        if (value == null) {
                            return;
                        }
                        if (value.contains("signin")) {
                            onSignInDetected();
                        } else if (value.contains("ok")) {
                            // 正常页：清掉计数，下次再出问题还能自愈
                            signInRetries = 0;
                        }
                    });
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    /**
     * 确认落在登录页：先把 key 从日志对齐，再用新 key 重载；最多两次。
     *
     * <p>不对齐就直接重载是没用的 —— 同一个 key 再加载一次还是登录页。
     * 所以先 {@link GatewayService#resyncKeyFromLog}，它返回 true 说明 key 变了。
     * 如果 key 本来就是最新的（说明日志里也没有别的 key），重载两次后停在状态页
     * 并说明原因，不再空转。
     */
    private void onSignInDetected() {
        if (signInRetries >= 2) {
            return;
        }
        boolean changed = GatewayService.resyncKeyFromLog(this);
        if (!changed) {
            // key 已经是最新的却还是登录页：可能日志里还没有横幅（magpie 还没打印完）。
            // 等一会儿再看一次，不立刻判失败。
            if (signInRetries == 0) {
                signInRetries++;
                ui.postDelayed(() -> {
                    if (GatewayService.resyncKeyFromLog(this)) {
                        reloadWithCurrentKey();
                    }
                }, 1500);
            }
            return;
        }
        signInRetries++;
        reloadWithCurrentKey();
    }

    /** 用当前 Prefs 里的 key 重新拼 URL 加载（不动网关进程）。 */
    private void reloadWithCurrentKey() {
        WebView w = web;
        if (w == null || isFinishing() || isDestroyed()) {
            return;
        }
        loaded = false;
        lastSeenHealAt = MagpieApi.webHealAt;
        loadPage();
    }

    private void injectAndroidCss() {
        if (web == null) {
            return;
        }
        String js = "(function(){"
                + "if(document.getElementById('magpie-android-css'))return;"
                + "var st=document.createElement('style');"
                + "st.id='magpie-android-css';"
                + "st.textContent=''"
                // 这条以前是给「顶部大块空白」打的补丁，把 .top 的 padding-top 压成 4px。
                // 现在壳按「insets − 网页 env」补偿，网页自己那份 padding 必须留着，
                // 再压成 4px 就会把 header 顶进状态栏（用户实测 12:14 和 magpie 重叠）。
                + "+'body.web .top .brand{flex-shrink:0 !important;}'"
                + "+'body.web .top .actions{flex-shrink:0 !important;}'"
                // 细滚动条：Java 侧 setVerticalScrollBarEnabled 只管 WebView 自身那一层，
                // .view / 代码块这些嵌套滚动容器要靠 CSS。保留 4px 淡色条，不彻底隐藏。
                + "+'html,html *{scrollbar-width:thin !important;}'"
                + "+'html::-webkit-scrollbar,html *::-webkit-scrollbar{width:4px !important;height:4px !important;}'"
                + "+'html::-webkit-scrollbar-thumb,html *::-webkit-scrollbar-thumb{background:rgba(128,128,128,.35) !important;border-radius:2px !important;}'"
                // 左右对称 padding：个别 WebView 会谎报一个很大的 env(safe-area-inset-right)，
                // 页面按 max(12px, env(right)) 只给右边加，内容就整体偏左。
                // 只在「左右真的不等」时才加 .magpie-asym-fix 覆盖，正常机型一点不碰
                // （否则会把网页自己的 16px 边距压成 12px——实测过）。
                + "+'@media (max-width:760px){html.magpie-asym-fix body.web .view{padding-left:max(12px,env(safe-area-inset-left)) !important;padding-right:max(12px,env(safe-area-inset-left)) !important;}}'"
                // 顶栏别被长内容挤成两行：允许收缩、强制单行内容区
                + "+'body.web .top{min-width:0 !important;max-width:100% !important;}'"
                + "+'body.web .top .brand{min-width:0 !important;}'"
                + "+'body.web .top .actions{min-width:0 !important;max-width:100% !important;}'"
                // 更新胶囊浮起来：下载标签再长也不会把顶栏撑成第二行
                // （不加 pointer-events:none，保持可点）
                + "+'body.web .update-wrap{position:fixed !important;left:50% !important;top:calc(env(safe-area-inset-top) + 6px) !important;transform:translateX(-50%) !important;z-index:60;min-width:0;max-width:min(86vw,560px);margin:0 !important;}'"
                // 库 / 插件页的吸顶子标题：顶部那条半透明缝补成实色（只影响这两页）
                + "+'body.web #view-library .lib-head,body.web #view-plugins .pm-head{position:sticky !important;top:0 !important;}'"
                + "+'body.web #view-library .lib-head::before,body.web #view-plugins .pm-head::before{opacity:1 !important;top:-16px !important;bottom:-6px !important;background:var(--bg) !important;-webkit-backdrop-filter:none !important;backdrop-filter:none !important;}';"
                + "document.head.appendChild(st);"
                + "})();";
        try {
            web.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
        injectThemeSync();
    }

    /**
     * 主题同步：把页面 {@code --bg} 的实际值报给壳（只做一次，靠 MutationObserver 跟随）。
     *
     * <p>为什么不用轮询：切主题只改 {@code <html data-theme>}，一个属性观察器就够，
     * 不需要 setInterval 去反复读样式。
     */
    private void injectThemeSync() {
        if (web == null) {
            return;
        }
        String js = "(function(){"
                + "if(window.__magpieThemeSync)return;"
                + "window.__magpieThemeSync=true;"
                + "var last='';"
                + "function read(){try{"
                + "var v=getComputedStyle(document.documentElement).getPropertyValue('--bg');"
                + "if(!v)return;v=v.trim();"
                + "if(!v||v===last)return;last=v;"
                + "if(window.MagpieAndroid&&MagpieAndroid.setWebThemeColor)MagpieAndroid.setWebThemeColor(v);"
                + "}catch(e){}}"
                + "read();"
                + "try{new MutationObserver(read).observe(document.documentElement,"
                + "{attributes:true,attributeFilter:['data-theme','style','class']});}catch(e){}"
                + "try{window.addEventListener('resize',read);}catch(e){}"
                // 左右安全区若不等（WebView 谎报），才开修复类；相等就不碰页面 padding。
                + "function asym(){try{"
                + "var p=document.createElement('div');"
                + "p.style.cssText='position:fixed;left:0;top:0;width:0;height:0;visibility:hidden;padding-left:env(safe-area-inset-left);padding-right:env(safe-area-inset-right);';"
                + "(document.body||document.documentElement).appendChild(p);"
                + "var cs=getComputedStyle(p);var l=parseFloat(cs.paddingLeft)||0,r=parseFloat(cs.paddingRight)||0;"
                + "p.remove();"
                + "document.documentElement.classList.toggle('magpie-asym-fix',Math.abs(l-r)>1);"
                + "}catch(e){}}"
                + "asym();"
                + "try{window.addEventListener('resize',asym);}catch(e){}"
                // 把网页自己用 env() 留掉的安全区报给壳：壳按「WindowInsets - 这个值」补，
                // 否则网页和壳各留一份，底栏下面就会空出一截（用户实测）。
                + "function safe(){try{"
                + "var p=document.createElement('div');"
                + "p.style.cssText='position:fixed;left:0;top:0;width:0;height:0;visibility:hidden;padding-top:env(safe-area-inset-top);padding-bottom:env(safe-area-inset-bottom);';"
                + "(document.body||document.documentElement).appendChild(p);"
                + "var cs=getComputedStyle(p);var t=parseFloat(cs.paddingTop)||0,b=parseFloat(cs.paddingBottom)||0;"
                + "p.remove();"
                + "if(window.MagpieAndroid&&MagpieAndroid.setWebSafeArea)MagpieAndroid.setWebSafeArea(''+t,''+b);"
                + "}catch(e){}}"
                + "safe();"
                + "try{window.addEventListener('resize',safe);}catch(e){}"
                + "})();";
        try {
            web.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
    }

    /** JS 桥回调：只有当前是内部页时才打开原生菜单，否则忽略（安全二次校验）。 */
    private void openNativeMenuFromWeb() {
        try {
            if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                return;
            }
            // 直接在网页上盖原生菜单，不跳回 NativeHome
            MenuSheet.show(this, new Ui(this), this);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从控制后台回到 App 原生界面。
     *
     * <p>NativeHome 是 singleTask，用 REORDER_TO_FRONT 把已有实例带到前台，
     * 不会新建第二个首页；它不在栈上时（极少数从通知直开的情况）也能正常打开。
     */
    private void leaveConsole() {
        try {
            Intent i = new Intent(this, NativeHome.class);
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "回到原生界面失败", t);
        }
        finish();
    }

    /** MenuSheet.Host：优先把动作交给存活的 NativeHome 实例；没有就带 extra 拉起它执行。 */
    @Override
    /**
     * 菜单动作的分发。
     *
     * <p><b>为什么要就地弹</b>：以前这里一律把动作转给 {@link NativeHome}
     * （{@code cur.runMenuAction(...)}），而 NativeHome 通常还活着（只是被网页盖住），
     * 于是它把面板弹在自己身上 —— 用户明明在看 magpie 网页，却被推回了原生界面。
     *
     * <p>现在先试「就地弹」：这些面板本身都是 {@code Dialog} / {@code SheetPanel}，
     * 宿主只需要一个 {@code Activity}，用 MainActivity 完全够。只有真正要跳页面的
     * （检查更新、更新设置）才转发给 NativeHome。
     */
    public void onMenuAction(int group, int index, String title) {
        try {
            if (showLocally(group, index, title)) {
                return;
            }
            NativeHome cur = NativeHome.CURRENT == null ? null : NativeHome.CURRENT.get();
            if (cur != null && !cur.isFinishing() && !cur.isDestroyed()) {
                cur.runMenuAction(group, index, title);
                return;
            }
            Intent i = new Intent(this, NativeHome.class);
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            i.putExtra(NativeHome.EXTRA_RUN_MENU_ACTION, group * 1000 + index);
            // 本进程签发一次性 nonce：NativeHome 是 LAUNCHER（必须 exported），
            // 不校验的话任何本机 App 都能发这个 extra 触发菜单动作
            i.putExtra(NativeHome.EXTRA_NONCE, NativeHome.issueNonce());
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 能在网页上直接弹的面板就地弹掉。
     *
     * @return true = 已经就地处理；false = 这一项必须跳到原生页面
     */
    private boolean showLocally(int group, int index, String title) {
        Ui u = new Ui(this);
        switch (group) {
            case 0: // 控制台
                switch (index) {
                    case 0:   // 赞赏作者
                        DonateSheet.show(this, this::styleDialog);
                        return true;
                    case 2:   // 界面主题
                        ThemeSheet.show(this, u);
                        return true;
                    default:
                        return false;
                }
            case 2: // 插件
                switch (index) {
                    case 0:   // 导入插件（GitHub 链接 / 本地导入二级页）
                        PluginImportSheet.show(this, u);
                        return true;
                    case 1:   // 插件 Chrome 登录
                        ChromeLoginSheet.show(this, u);
                        return true;
                    case 2:   // 文件与存储
                        FileManager.open(this, u, FileManager.root(this));
                        return true;
                    case 3:   // 存储分析
                        CacheCleaner.show(this, u);
                        return true;
                    default:
                        return false;
                }
            case 7:   // 备份与恢复
                BackupCenter.show(this, u, this);
                return true;
            case 8:   // 运行条件
                RunConditions.show(this, u, this);
                return true;
            case 9:   // 后台保活中心
                KeepAliveCenter.show(this, u, this);
                return true;
            case 10:  // MCP 技能服务
                SkillMcpSheet.show(this, u);
                return true;
            default:
                return false;
        }
    }

    // ChromeLoginSheet.Host：网页壳也能直接打开这三条登录通道
    @Override
    public void chromeLoginMarvis() {
        PluginTools.promptMarvisCallback(this, new Ui(this), this::styleDialog);
    }

    @Override
    public void chromeLoginE2Sci() {
        startActivity(new Intent(this, WebLoginActivity.class)
                .putExtra(WebLoginActivity.EXTRA_URL, WebLoginActivity.URL_E2SCI)
                .putExtra(WebLoginActivity.EXTRA_PROVIDER, "e2sci"));
    }

    @Override
    public void chromeLoginChatExcel() {
        startActivity(new Intent(this, WebLoginActivity.class)
                .putExtra(WebLoginActivity.EXTRA_URL, WebLoginActivity.URL_CHATEXCEL)
                .putExtra(WebLoginActivity.EXTRA_PROVIDER, "chatexcel"));
    }

    /** JS 桥回调：内部页时直接打开 E2Sci 网页登录（MainActivity 不 finish，回来还在网页）。 */
    private void openE2SciLoginFromWeb() {
        try {
            if (!lastInternal || web == null || !isInternal(web.getUrl())) {
                return;
            }
            startActivity(new Intent(this, WebLoginActivity.class)
                    .putExtra(WebLoginActivity.EXTRA_URL, WebLoginActivity.URL_E2SCI));
        } catch (Throwable ignored) {
        }
    }

    private static String schemeOf(String url) {
        if (url == null) {
            return "";
        }
        int colon = url.indexOf(':');
        return colon <= 0 ? "" : url.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
    }

    private static int portOf(String url) {
        String host = hostOf(url);
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return -1;
        }
        String rest = url.substring(scheme + 3);
        String hostPart = rest;
        int slash = hostPart.indexOf('/');
        if (slash >= 0) {
            hostPart = hostPart.substring(0, slash);
        }
        int at = hostPart.lastIndexOf('@');
        if (at >= 0) {
            hostPart = hostPart.substring(at + 1);
        }
        int colon = hostPart.lastIndexOf(':');
        if (colon < 0 || colon < hostPart.length() - 6) {
            return -1;
        }
        try {
            return Integer.parseInt(hostPart.substring(colon + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        String rest = url.substring(scheme + 3);
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            rest = rest.substring(at + 1);
        }
        int colon = rest.indexOf(':');
        if (colon >= 0) {
            rest = rest.substring(0, colon);
        }
        return rest.toLowerCase();
    }

    /**
     * 网页桥的入口校验：只有「当前加载的页面确实是内部页」才受理。
     *
     * <p>只看 addJavascriptInterface 时的 URL 不行（之后可能跳走），必须
     * 每次调用时现取 {@code web.getUrl()} 判断。
     */
    private boolean bridgeAllowed() {
        try {
            WebView w = web;
            if (w == null) {
                return false;
            }
            String u = w.getUrl();
            return u != null && isInternal(u);
        } catch (Throwable t) {
            return false;
        }
    }

    private void openExternal(String url) {
        // 安全：外部链接只当普通 ACTION_VIEW「查看」处理。禁止 intent: 伪协议
        // 把任意 action/component/extras 透传给别的 App（intent-redirection）。
        // http 明文链接先提示一句（NSC 为了局域网没法全域收紧）。
        if (Warn.cleartext(url)) {
            I18n.toast(this, "注意：这是一个 http 明文链接，内容可能被同一网络的人篡改",
                    Toast.LENGTH_LONG).show();
        }
        try {
            Intent parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            // 只保留 data，其余一律丢掉重造：解析出来的 Intent 还可能带
            // package / extras / categories，那就是「借本应用之手给别的
            // App 塞参数」的路子（S20）。
            if (parsed != null && (parsed.getAction() == null
                    || Intent.ACTION_VIEW.equals(parsed.getAction()))
                    && parsed.getData() != null) {
                Intent i = new Intent(Intent.ACTION_VIEW, parsed.getData());
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + url + ": " + e);
        }
    }

    // ------------------------------------------------------------------
    // starting and waiting
    // ------------------------------------------------------------------

    private void startGatewayAndWait() {
        if (polling) return; // repeated taps must not queue another service start/restart
        coveringLoad = false;
        loadTimeoutShown = false;
        stopLoadCountdown();
        ui.removeCallbacks(pollPageVisibleTask);
        ui.removeCallbacks(coverFallbackTask);
        hideOverlay();
        ui.removeCallbacks(showOpeningTask);
        ui.postDelayed(showOpeningTask, 350);
        try {
            if (!GatewayService.isAlive() && !GatewayService.isReady() && !GatewayService.isStarting()) {
                Intent i = new Intent(this, GatewayService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(i);
                } else {
                    startService(i);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "cannot start the service", e);
        }
        poll();
    }

    private void poll() {
        if (polling) return;
        polling = true;
        final int myGen = ++pollGen;
        final String host = Prefs.browserHost(this);
        final int port = GatewayService.webPort(this);
        ui.post(() -> {
            if (myGen == pollGen && !isFinishing() && !isDestroyed()) {
                statusTitle.setText(R.string.status_starting);
            }
        });
        new Thread(() -> {
            final int[] foreign = {-1};
            final WebGatewayWait wait = new WebGatewayWait(android.os.SystemClock.elapsedRealtime());
            WebGatewayWait.Probe probe = new WebGatewayWait.Probe() {
                @Override public long now() { return android.os.SystemClock.elapsedRealtime(); }
                @Override public void pause(long ms) throws InterruptedException { Thread.sleep(ms); }
                @Override public WebGatewayWait.Port port() {
                    if (!GatewayService.portOpen(host, port)) return WebGatewayWait.Port.CLOSED;
                    if (GatewayService.procNetReadable()) {
                        int uid = GatewayService.listeningUid(port);
                        if (uid > 0 && uid != android.os.Process.myUid()) {
                            foreign[0] = uid;
                            return WebGatewayWait.Port.OCCUPIED;
                        }
                    }
                    return WebGatewayWait.Port.OPEN;
                }
                @Override public WebGatewayWait.Result http(long deadline) {
                    int code = GatewayService.gatewayHttpState(MainActivity.this, port, deadline);
                    if (code == GatewayService.GW_PROBE_OK) return WebGatewayWait.Result.READY;
                    if (code == GatewayService.GW_PROBE_BAD_KEY) return WebGatewayWait.Result.REJECTED;
                    if (now() >= deadline) return WebGatewayWait.Result.TIMEOUT;
                    return WebGatewayWait.Result.UNVERIFIED;
                }
                @Override public void refresh() { GatewayService.resyncKeyFromLog(MainActivity.this); }
            };
            WebGatewayWait.Result result;
            try {
                result = wait.run(probe);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable e) {
                result = WebGatewayWait.Result.UNVERIFIED;
            }
            final WebGatewayWait.Result fResult = result;
            final int fAttempts = wait.attempts;
            final long fElapsed = Math.max(0, android.os.SystemClock.elapsedRealtime() - wait.start);
            final int fForeign = foreign[0];
            ui.post(() -> {
                if (myGen != pollGen || isFinishing() || isDestroyed()) return;
                polling = false;
                ui.removeCallbacks(showOpeningTask);
                if (fResult == WebGatewayWait.Result.READY) {
                    loadPage();
                    return;
                }
                showStatus();
                String boot = bootSummary();
                String bootTail = boot.isEmpty() ? "" : "\n" + boot;
                if (fResult == WebGatewayWait.Result.OCCUPIED) {
                    statusTitle.setText(I18n.t("端口被占用"));
                    statusTitle.setTextColor(M3.current(this)[M3.ERROR]);
                    statusBody.setText(I18n.isEnglish()
                            ? "Web port " + port + " is used by another app (uid " + fForeign + "). To protect your access key it was not sent. Close that app, then tap Retry."
                            : "网页端口 " + port + " 被其他应用占用（uid " + fForeign + "）。为保护访问密钥，未向它发送密钥。请关闭该应用后点「重试」。");
                    statusBody.setText(statusBody.getText() + bootTail);
                } else if (fResult == WebGatewayWait.Result.MAINTENANCE) {
                    statusTitle.setText(I18n.isEnglish() ? "Maintenance in progress" : "正在维护文件");
                    statusBody.setText(I18n.isEnglish() ? "Please wait, then tap Retry." : "请稍等，再点「重试」。");
                    statusBody.setText(statusBody.getText() + bootTail);
                } else {
                    statusTitle.setText(I18n.isEnglish() ? "Console is not ready" : "控制后台暂时无法连接");
                    String detail;
                    switch (fResult) {
                        case CLOSED: detail = I18n.isEnglish() ? "No web port was detected." : "没有检测到网页端口。"; break;
                        case LOST: detail = I18n.isEnglish() ? "The web port was reachable earlier, but has now closed." : "网页端口曾经打开，但现在已经关闭。"; break;
                        case TIMEOUT: detail = I18n.isEnglish() ? "The time limit was reached before a usable web response." : "检查达到总时限，未取得可用的网页响应。"; break;
                        case REJECTED: detail = I18n.isEnglish() ? "The page authentication check did not pass." : "页面认证校验未通过。"; break;
                        case PAGE_ERROR: detail = I18n.isEnglish() ? "The page failed to load." : "页面加载失败。"; break;
                        default: detail = I18n.isEnglish() ? "The web port was reachable, but full verification did not pass." : "网页端口已打开，但未通过完整校验。"; break;
                    }
                    String timing = I18n.isEnglish()
                            ? String.format(java.util.Locale.US, "This check has ended (%d attempts, %.1f s).", fAttempts, fElapsed / 1000.0)
                            : String.format(java.util.Locale.US, "本轮检查已结束（检查 %d 次，用时 %.1f 秒）。", fAttempts, fElapsed / 1000.0);
                    statusBody.setText(timing + "\n" + detail + bootTail + "\n"
                            + (I18n.isEnglish() ? "Tap Retry to check again." : "请点「重试」重新检查。"));
                }
                overlay.setVisibility(View.VISIBLE);
            });
        }, "magpie-wait").start();
    }

    /** 只允许 [a-zA-Z0-9_.-]{1,80}（含插件页 plugin-xxx 的 key），其余当空。 */
    static String sanitizeView(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim();
        if (s.isEmpty() || s.length() > 80) {
            return null;
        }
        return s.matches("[a-zA-Z0-9_.-]{1,80}") ? s : null;
    }

    /**
     * 把「要落的 view」拼进 magpie 网页 URL：{@code ...?k=<key>&view=<v>#view=<v>}。
     * 网页路由认 query {@code view=} + hash {@code #view=}，直接按 URL 打开即可落到目标页。
     */
    static String withView(Context ctx, String view) {
        String base = GatewayService.webUrl(ctx);
        String v = sanitizeView(view);
        if (v == null || v.isEmpty()) {
            return base;
        }
        try {
            String enc = java.net.URLEncoder.encode(v, "UTF-8");
            return base + "&view=" + enc + "#view=" + enc;
        } catch (Exception e) {
            return base;
        }
    }

    /**
     * 只带 query 的地址，形如 {@code http://127.0.0.1:3430/?k=<key>&view=plugins}。
     *
     * <p>网页在浏览器里跳到插件页就是 {@code /?view=plugins} 这个形态（不带 hash），
     * 所以重新加载时用这条更贴近网页自己路由的写法。
     */
    static String withViewQuery(Context ctx, String view) {
        String base = GatewayService.webUrl(ctx);
        String v = sanitizeView(view);
        if (v == null || v.isEmpty()) {
            return base;
        }
        try {
            return base + "&view=" + java.net.URLEncoder.encode(v, "UTF-8");
        } catch (Exception e) {
            return base;
        }
    }

    private void loadPage() {
        WebView w = web;
        if (loaded || w == null || isFinishing() || isDestroyed()) {
            return;   // 已销毁/已释放 WebView：不能再 loadUrl，否则 NPE 闪退
        }
        loaded = true;
        pageFinished = false;
        ui.removeCallbacks(showOpeningTask);
        showLoadCover(false);
        String view = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_VIEW);
        String url = withView(this, view);
        Log.i(TAG, "loading " + url);
        try {
            w.loadUrl(url);
        } catch (Throwable t) {
            loaded = false;
            Log.w(TAG, "loadUrl 失败", t);
            showStatus();
        }
    }

    /**
     * 如果是从「插件」胶囊点进来的，加载完就切到那一页。
     *
     * <p>magpie 的网页是自绘的单页应用，`show(view)` 是模块内的局部函数、
     * 不在 window 上，调不到；手机版底栏还会被它自己重新分组。所以这里
     * 分三步试：
     * <ol>
     *   <li>直接点 `#nav` 里 `data-view` 匹配的按钮</li>
     *   <li>找不到就点「更多」，展开后再点</li>
     *   <li>还没有就按按钮上的文字找（中文/英文都试）</li>
     * </ol>
     * 全都失败就留在原页，不报错。
     */
    private void jumpToRequestedView() {
        String want = sanitizeView(getIntent() == null ? null
                : getIntent().getStringExtra(EXTRA_VIEW));
        if (want == null || want.isEmpty()) {
            return;
        }
        // 工具箱插件页：侧边栏按钮由 pluginpages.js 异步请求 /api/plugin-pages 后才插入，
        // 这里额外做几次轻量点击兜底，确保落到目标插件页（已激活则不重复点）。
        if (want.startsWith("plugin-")) {
            final String pk = want;
            final long[] pd = {300, 800, 1500, 2500, 4000};
            for (long ms : pd) {
                ui.postDelayed(() -> {
                    if (web == null || isFinishing() || isDestroyed()) {
                        return;
                    }
                    String js = "(function(){var w=" + jsStr(pk)
                            + ";var bs=document.querySelectorAll('button[data-plugin-page]');"
                            + "for(var i=0;i<bs.length;i++){if(bs[i].getAttribute('data-view')===w"
                            + "&&!bs[i].classList.contains('on')){bs[i].click();break;}}"
                            + "return true;})();";
                    try {
                        web.evaluateJavascript(js, null);
                    } catch (Throwable ignored) {
                    }
                }, ms);
            }
        }
        // 已经按 ?view=/#view= 直接打开了目标页：无需再模拟点击
        // （下面 6 轮点击只作为 URL 未带 view= 时的兜底）
        try {
            String cur = web == null ? null : web.getUrl();
            if (cur != null && cur.contains("view=")) {
                if (getIntent() != null) {
                    getIntent().removeExtra(EXTRA_VIEW);
                }
                return;
            }
        } catch (Exception ignored) {
        }
        startViewJump(want);
    }

    /**
     * 在当前网页里切到某个视图（悬浮球「插件」等入口用）。
     *
     * <p>网页是自绘单页应用，`show(view)` 调不到，所以按 hash → data-view 点击
     * → 展开「更多」→ 文字匹配的顺序重试，不依赖单次点击成功。
     */
    private void startViewJump(String want) {
        if (want == null || want.isEmpty() || web == null
                || isFinishing() || isDestroyed()) {
            return;
        }
        final String w = want;
        final String[] texts = textsFor(w);
        // 新一轮：作废上一轮所有待跑任务，然后按 [200,600,1200,2000,3000,4500]ms 依次尝试
        final int gen = ++jumpGen;
        cancelJumpTasks();
        final long[] delays = {200, 600, 1200, 2000, 3000, 4500};
        for (int i = 0; i < delays.length; i++) {
            final int attempt = i;
            Runnable r = () -> attemptJump(gen, w, texts, attempt);
            jumpTasks.add(r);
            ui.postDelayed(r, delays[i]);
        }
    }

    /**
     * 悬浮球「插件」：先在网页内切视图，切不过去就按 URL 重新进目标页。
     *
     * <p>网页里的导航是弹出式分组菜单，脚本点不到时不会有任何反应（用户实测
     * 「点了没动」），所以这里加一层兜底：1.2 秒后确认目标视图是否真的显示，
     * 不是就 {@code loadUrl(withView(...))} —— 和原生「插件」胶囊走同一条路。
     */
    private void openViewFromWeb(final String want) {
        if (web == null || want == null || want.isEmpty()) {
            return;
        }
        startViewJump(want);
        ui.postDelayed(() -> {
            // 这里不能按 jumpGen 提前退出：网页内一旦「校验通过」，重试循环会
            // 自己加代并取消任务，代次变了但目标页可能根本没打开。
            if (web == null || isFinishing() || isDestroyed()) {
                return;
            }
            try {
                web.evaluateJavascript(viewVisibleJs(want), value -> {
                    if (isJsTrue(value)) {
                        return;
                    }
                    if (web == null || isFinishing() || isDestroyed()) {
                        return;
                    }
                    Log.i(TAG, "页面内跳转未生效，改用 URL 直达 " + want);
                    try {
                        // 停掉剩下的页面内重试，别在新页面上继续乱点
                        jumpGen++;
                        cancelJumpTasks();
                        web.loadUrl(withViewQuery(MainActivity.this, want));
                        // 兜底的兜底：带 k= 重载后若还没落到目标页，就按浏览器里
                        // 的那条地址（只留 ?view=xxx，靠已经种下的登录 cookie）重来一次。
                        ui.postDelayed(() -> {
                            if (web == null || isFinishing() || isDestroyed()) {
                                return;
                            }
                            try {
                                web.evaluateJavascript(viewVisibleJs(want), value2 -> {
                                    if (isJsTrue(value2) || web == null
                                            || isFinishing() || isDestroyed()) {
                                        return;
                                    }
                                    try {
                                        web.evaluateJavascript("location.replace('/?view="
                                                + want + "')", null);
                                    } catch (Throwable ignored2) {
                                    }
                                });
                            } catch (Throwable ignored2) {
                            }
                        }, 2600);
                    } catch (Throwable ignored) {
                    }
                });
            } catch (Throwable ignored) {
            }
        }, 1500);
    }

    /** 目标视图是否已经显示（导航高亮 / 内容标题两种判断，宽松一点）。 */
    private static String viewVisibleJs(String want) {
        String[] texts = textsFor(want);
        return "(function(){try{"
                + "var want=" + jsStr(want) + ";var txt=" + jsStrArray(texts) + ";"
                + "var els=document.querySelectorAll('[data-view],[data-page],[data-plugin-page]');"
                + "for(var i=0;i<els.length;i++){var el=els[i];"
                + "var v=el.getAttribute('data-view')||el.getAttribute('data-page')||el.getAttribute('data-plugin-page');"
                + "if(v!==want)continue;"
                + "var c=' '+(el.className||'')+' ';"
                + "if(c.indexOf(' on ')>=0||c.indexOf(' active ')>=0||c.indexOf(' sel ')>=0||c.indexOf(' current ')>=0)return true;}"
                + "var hs=document.querySelectorAll('h1,h2,.page-title,.view-title,.title');"
                + "for(var j=0;j<hs.length;j++){var t=(hs[j].textContent||'').trim();"
                + "for(var k=0;k<txt.length;k++){if(t===txt[k])return true;}}"
                + "return false;}catch(e){return false;}})();";
    }

    /** 一次尝试：先执行「hash + data-view 点击 + 文字匹配」的 JS，320ms 后再校验是否到位。 */
    private void attemptJump(final int gen, final String want, final String[] texts,
                             final int attempt) {
        if (gen != jumpGen || web == null || isFinishing() || isDestroyed()) {
            return;
        }
        try {
            web.evaluateJavascript(jumpActionJs(want, texts), null);
        } catch (Exception e) {
            Log.w(TAG, "跳转动作失败(" + want + "): " + e);
            return;
        }
        ui.postDelayed(() -> verifyJump(gen, want, texts, attempt), 320);
    }

    /** 校验目标页是否已经显示；成功就停掉后续重试并清掉 EXTRA_VIEW。 */
    private void verifyJump(final int gen, final String want, final String[] texts,
                            final int attempt) {
        if (gen != jumpGen || web == null || isFinishing() || isDestroyed()) {
            return;
        }
        try {
            web.evaluateJavascript(jumpVerifyJs(want, texts), value -> {
                if (gen != jumpGen) {
                    return;
                }
                if (isJsTrue(value)) {
                    // 确认到位：清掉 extra，作废剩余轮次
                    jumpGen++;
                    cancelJumpTasks();
                    if (getIntent() != null) {
                        getIntent().removeExtra(EXTRA_VIEW);
                    }
                    Log.i(TAG, "已跳到 " + want + "（第 " + (attempt + 1) + " 轮确认）");
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "校验跳转失败(" + want + "): " + e);
        }
    }

    private void cancelJumpTasks() {
        for (Runnable r : jumpTasks) {
            ui.removeCallbacks(r);
        }
        jumpTasks.clear();
    }

    private static boolean isJsTrue(String v) {
        if (v == null) {
            return false;
        }
        return v.trim().startsWith("true");
    }

    /** 各 view 的中/英文文案（按文字匹配按钮时用）。 */
    private static String[] textsFor(String want) {
        switch (want) {
            case "library": return new String[]{"资源库", "Library"};
            case "plugins": return new String[]{"插件", "Plugins"};
            case "providers": return new String[]{"供应商", "Providers"};
            case "usage": return new String[]{"用量", "Usage"};
            case "routing": return new String[]{"路由", "Routing"};
            case "groups": return new String[]{"路由组", "Routing groups"};
            case "gateway": return new String[]{"网关", "Gateway"};
            case "masking": return new String[]{"脱敏", "Masking"};
            default: return new String[]{want};
        }
    }

    /**
     * 执行动作的 JS：可见的 data-view 项 → 可见的同名文字项 → 打开「更多」等下一轮。
     *
     * <p>要点是**只点看得见的元素**：导航是弹出式分组菜单，收起时里面的
     * 「插件」按钮虽然存在但看不见，直接 click 不会有任何反应；而每轮都无脑
     * 点「更多」又会把已经展开的菜单重新收起来，来回抖。
     */
    private static String jumpActionJs(String want, String[] texts) {
        return "(function(){\n"
                + "var want=" + jsStr(want) + ";\n"
                + "var txt=" + jsStrArray(texts) + ";\n"
                + "function norm(s){ return String(s==null?'':s).replace(/\\s+/g,' ').trim(); }\n"
                + "function seen(el){ try{ return !!(el.offsetWidth||el.offsetHeight"
                + "||el.getClientRects().length); }catch(e){ return false; } }\n"
                + "function hit(s){ for(var k=0;k<txt.length;k++){ if(s===txt[k]) return true; }"
                + "  for(var k=0;k<txt.length;k++){ if(s.indexOf(txt[k])===0) return true; } return false; }\n"
                // 找「文字正好是目标」的最深元素并点击：网页的导航项不一定是
                // button/a，常见是 div 或 li，只按标签选会漏掉。
                + "function deepest(ok){ var all=document.querySelectorAll('*');var best=null,bestN=1e9;\n"
                + "  for(var i=0;i<all.length;i++){ var el=all[i]; if(!seen(el)) continue;\n"
                + "    if(!ok(norm(el.textContent))) continue;\n"
                + "    var n=el.querySelectorAll('*').length;\n"
                + "    if(n<bestN){ bestN=n; best=el; } }\n"
                + "  return best; }\n"
                // ① 带 view 标识且可见
                + "var bs=document.querySelectorAll('[data-view],[data-page],[data-nav],[data-tab]');\n"
                + "for(var i=0;i<bs.length;i++){ var el=bs[i];\n"
                + "  var v=el.getAttribute('data-view')||el.getAttribute('data-page')"
                + "||el.getAttribute('data-nav')||el.getAttribute('data-tab');\n"
                + "  if(v===want&&seen(el)){ try{el.click();return true;}catch(e){} } }\n"
                // ② 看得见的同名项（菜单/底栏展开时命中）
                + "var t=deepest(hit);\n"
                + "if(t){ try{t.click();return true;}catch(e){} }\n"
                // ③ 还没展开：点「更多」把菜单打开，下一轮再来找
                + "var m2=deepest(function(s){ return s==='更多'||s==='More'||s==='more'; });\n"
                + "if(m2){ try{m2.click();return true;}catch(e){} }\n"
                + "var m3=document.querySelector('.nav-more,[data-view=\"more\"],[data-more]');\n"
                + "if(m3&&seen(m3)){ try{m3.click();return true;}catch(e){} }\n"
                // ④ 最后才动 hash（有些页面靠它路由）
                + "try{ if(location.hash!=='#view='+want){ location.hash='view='+want;\n"
                + "  try{window.dispatchEvent(new HashChangeEvent('hashchange'));}catch(e){}\n"
                + "} }catch(e){}\n"
                + "return true;\n"
                + "})();";
    }

    /** 校验的 JS：nav 选中态 / 目标容器可见 / 标题文字 / hash —— 任一命中即 true。 */
    private static String jumpVerifyJs(String want, String[] texts) {
        return "(function(){\n"
                + "var want=" + jsStr(want) + ";\n"
                + "var txt=" + jsStrArray(texts) + ";\n"
                + "function active(el){ var c=(el.className||'')+' '+(el.getAttribute&&el.getAttribute('class')||'');\n"
                + "  return /(^|\\s)(active|selected|current|is-active)(\\s|$)/.test(c) || el.getAttribute('aria-selected')==='true'; }\n"
                + "var bs=document.querySelectorAll('[data-view]');\n"
                + "for(var i=0;i<bs.length;i++){ if(bs[i].getAttribute('data-view')===want && active(bs[i])) return true; }\n"
                + "var el=document.querySelector('#view-'+want)||document.querySelector('[data-page=\"'+want+'\"]')||document.getElementById(want);\n"
                + "if(el){ var st=getComputedStyle(el);\n"
                + "  if(st.display!=='none'&&st.visibility!=='hidden'&&el.offsetParent!==null) return true; }\n"
                + "var heads=document.querySelectorAll('h1,h2,h3,[role=heading]');\n"
                + "for(var i=0;i<heads.length;i++){ var s=(heads[i].textContent||'').trim();\n"
                + "  for(var k=0;k<txt.length;k++){ if(s===txt[k]) return true; } }\n"
                // 不能只看 location.hash：跳转脚本第一轮就会把 hash 设成 #view=xxx，
                // 但网页未必真的切过去，早先版本因此「验证通过、实际没动」。
                + "return false;\n"
                + "})();";
    }

    private static String jsStrArray(String[] arr) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(jsStr(arr[i]));
        }
        return sb.append(']').toString();
    }

    /** Java 字符串 → JS 字符串字面量（只用来塞 view 名，很短）。 */
    private static String jsStr(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '\'') {
                sb.append('\\').append(c);
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c < 0x20) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    private void hideOverlay() {
        stopLoadCountdown();
        if (overlay != null && overlay.getVisibility() != View.GONE) {
            overlay.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // the overlay
    // ------------------------------------------------------------------

    /**
     * 页面报错不等于网关死了：子资源 404、复制动作失败、WebView 的一次空导航
     * 都会走到这里。先真的去连一次 Web UI 端口，连不上才盖错误页。
     */
    private void confirmGatewayDown() {
        final String host = Prefs.browserHost(this);
        final int port = GatewayService.webPort(this);
        new Thread(() -> {
            boolean up = false;
            for (int i = 0; i < 6 && !up; i++) {
                up = GatewayService.portOpen(host, port);
                if (!up) {
                    GatewayService.sleep(250);
                }
            }
            final boolean alive = up;
            ui.post(() -> {
                if (!alive) {
                    showStatus();
                }
            });
        }, "magpie-check").start();
    }

    private void showStatus() {
        stopLoadCountdown();
        ui.removeCallbacks(showOpeningTask);
        ui.removeCallbacks(pollPageVisibleTask);
        ui.removeCallbacks(coverFallbackTask);
        coveringLoad = false;
        loaded = false;
        statusTitle.setText(I18n.t(getString(GatewayService.isAlive()
                ? R.string.status_not_answering
                : R.string.status_not_running)));
        statusBody.setText(I18n.t(statusText()));
        overlay.setVisibility(View.VISIBLE);
        if (overlayScroll != null) {
            overlayScroll.post(() -> overlayScroll.fullScroll(View.FOCUS_UP));
        }
    }

    /** 等待网关就绪时先显示状态页；页面真正开始加载后会自动隐藏。 */
    private void showOpeningStatus() {
        if (loaded || isFinishing() || isDestroyed() || overlay == null) {
            return;
        }
        statusTitle.setTextColor(M3.current(this)[M3.ON_SURFACE]);
        statusTitle.setText(R.string.status_starting);
        statusBody.setText(R.string.status_waiting);
        overlay.setVisibility(View.VISIBLE);
    }

    /** 显示原生加载遮罩，直到页面首屏真的可见才撤掉（替代加载期空白 WebView）。 */
    private void showLoadCover(boolean afterFinished) {
        if (overlay == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (afterFinished && loadTimeoutShown) {
            ui.removeCallbacks(pollPageVisibleTask);
            ui.postDelayed(pollPageVisibleTask, 300);
            return;
        }
        coveringLoad = true;
        ui.removeCallbacks(showOpeningTask);
        statusTitle.setTextColor(M3.current(this)[M3.ON_SURFACE]);
        statusTitle.setText(R.string.status_loading_page);
        statusBody.setText(R.string.status_loading_page_hint);
        overlay.setVisibility(View.VISIBLE);
        if (!afterFinished) {
            coverDeadline = System.currentTimeMillis() + 30000L;
            startLoadCountdown();
        } else if (!loadCountdownActive && !loadTimeoutShown) {
            startLoadCountdown();
        }
        ui.removeCallbacks(coverFallbackTask);
        long waitMs = Math.max(500L, coverDeadline - System.currentTimeMillis());
        ui.postDelayed(coverFallbackTask, waitMs);
        if (afterFinished) {
            ui.removeCallbacks(pollPageVisibleTask);
            ui.postDelayed(pollPageVisibleTask, 300);
        }
    }

    private void startLoadCountdown() {
        loadCountdownDeadline = android.os.SystemClock.elapsedRealtime() + 30_000L;
        loadCountdownActive = true;
        loadTimeoutShown = false;
        if (loadCountdown != null) loadCountdown.setVisibility(View.VISIBLE);
        if (loadCountdownText != null) loadCountdownText.setText("30S");
        ui.removeCallbacks(loadCountdownTick);
        tickLoadCountdown();
    }

    private void tickLoadCountdown() {
        if (!loadCountdownActive) return;
        long left = loadCountdownDeadline - android.os.SystemClock.elapsedRealtime();
        if (left <= 0) {
            loadCountdownActive = false;
            if (loadCountdownText != null) loadCountdownText.setText("0S");
            onLoadCoverTimeout();
            return;
        }
        int sec = (int) ((left + 999) / 1000);
        if (loadCountdownText != null) loadCountdownText.setText(sec + "S");
        ui.postDelayed(loadCountdownTick, 250);
    }

    private void stopLoadCountdown() {
        loadCountdownActive = false;
        ui.removeCallbacks(loadCountdownTick);
        if (loadCountdown != null) loadCountdown.setVisibility(View.GONE);
    }

    /** 30s 到点还没加载出来：自动做一轮当时能做的检查，把可能的问题列出来。 */
    private void onLoadCoverTimeout() {
        if (loadTimeoutShown || !coveringLoad || isFinishing() || isDestroyed()) return;
        loadTimeoutShown = true;
        loadCountdownActive = false;
        ui.removeCallbacks(loadCountdownTick);
        if (loadCountdownText != null) loadCountdownText.setText("0S");
        statusTitle.setTextColor(M3.current(this)[M3.ON_SURFACE]);
        statusTitle.setText(I18n.isEnglish() ? "Console load timed out" : "控制后台加载超时");
        statusBody.setText(I18n.isEnglish() ? "Checking what went wrong…" : "正在自动检测问题…");
        final boolean pf = pageFinished;
        final int prog = web == null ? -1 : web.getProgress();
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            sb.append(I18n.isEnglish() ? "Problems detected:" : "自动检测到的问题：").append("\n");
            java.util.ArrayList<String> rows = new java.util.ArrayList<>();
            final String host = Prefs.browserHost(MainActivity.this);
            final int port = GatewayService.webPort(MainActivity.this);
            if (GatewayService.portConflict != 0) {
                rows.add(I18n.isEnglish()
                        ? "Web port " + port + " is used by another app" + (GatewayService.portConflictOwner.isEmpty() ? "" : " (" + GatewayService.portConflictOwner + ")")
                        : "网页端口 " + port + " 被其他应用占用" + (GatewayService.portConflictOwner.isEmpty() ? "" : "（" + GatewayService.portConflictOwner + "）"));
            }
            if (!GatewayService.isAlive() && !GatewayService.isStarting()) {
                rows.add(I18n.isEnglish() ? "Gateway service is not running (may have been killed)" : "网关服务没有在运行（可能被系统后台清理）");
            } else if (GatewayService.isStarting()) {
                rows.add(I18n.isEnglish() ? "Gateway is still starting" : "网关服务还在启动中");
            } else if (!GatewayService.isReady()) {
                rows.add(I18n.isEnglish() ? "Gateway process is running but not ready" : "网关进程在运行，但还没有就绪");
            }
            if (!GatewayService.portOpen(host, port)) {
                rows.add(I18n.isEnglish() ? "Web port " + port + " is not open" : "网页端口 " + port + " 没有打开");
            } else {
                int st = GatewayService.gatewayHttpState(MainActivity.this, port, 0L);
                if (st == GatewayService.GW_PROBE_BAD_KEY) {
                    rows.add(I18n.isEnglish() ? "Web page auth failed (access key mismatch)" : "网页认证没有通过（访问密钥不一致）");
                } else if (st != GatewayService.GW_PROBE_OK) {
                    String why = GatewayService.lastProbeWhy();
                    rows.add((I18n.isEnglish() ? "Web port responds but is not healthy: " : "网页端口有响应但异常：")
                            + (why == null || why.isEmpty() ? "HTTP probe failed" : why));
                }
            }
            String boot = bootSummary();
            if (!boot.isEmpty()) rows.add(boot);
            if (!pf) rows.add(I18n.isEnglish() ? "Page script has not finished loading (no onPageFinished)" : "页面脚本还没有加载完（WebView 还没回调 onPageFinished）");
            else rows.add((I18n.isEnglish() ? "Page returned but the first screen stayed blank" : "页面已经返回，但首屏内容没有出现")
                    + (prog >= 0 ? (I18n.isEnglish() ? " (progress " + prog + "%)" : "（加载进度 " + prog + "%）") : ""));
            if (rows.isEmpty()) rows.add(I18n.isEnglish() ? "No obvious fault signal found; the phone may just be slow." : "没有发现明确的故障信号，可能是手机比较卡或加载较慢。");
            for (String r : rows) sb.append("· ").append(r).append("\n");
            sb.append("\n").append(I18n.isEnglish()
                    ? "You can tap Retry, or restart the app and try again."
                    : "您可以点击重试，或重启软件后再重新进入。");
            final String out = sb.toString();
            GatewayService.appendLog("[load-timeout] " + out.replace('\n', ' '));
            AppTrace.add("ui", "load timeout: "
                    + (out.length() > 300 ? out.substring(0, 300) : out));
            ui.post(() -> {
                if (!isFinishing() && !isDestroyed() && loadTimeoutShown) statusBody.setText(out);
            });
        }, "magpie-load-diag").start();
    }

    private void finishLoadCover() {
        if (!coveringLoad) {
            return;
        }
        coveringLoad = false;
        loadTimeoutShown = false;
        stopLoadCountdown();
        ui.removeCallbacks(pollPageVisibleTask);
        ui.removeCallbacks(coverFallbackTask);
        if (!isFinishing() && !isDestroyed()) {
            hideOverlay();
        }
    }

    private void pollPageVisible() {
        if (!coveringLoad || !loaded || web == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (System.currentTimeMillis() >= coverDeadline && !loadTimeoutShown) {
            onLoadCoverTimeout();
            return;
        }
        try {
            web.evaluateJavascript(
                    "(function(){try{"
                            + "if(document.body&&document.body.classList.contains('web'))return '1';"
                            + "if(document.querySelector('input[type=password]'))return '1';"
                            + "var s=document.getElementById('side');"
                            + "if(s&&!s.hidden&&s.offsetParent!==null&&s.clientHeight>40)return '1';"
                            + "var vs=document.querySelectorAll('main.view,section.panel,[role=main]');"
                            + "for(var i=0;i<vs.length;i++){var el=vs[i];if(!el.hidden&&el.offsetParent!==null&&el.clientHeight>40)return '1';}"
                            + "return '0';}catch(e){return '0';}})()",
                    v -> {
                        if (!coveringLoad || isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (v != null && v.contains("1")) {
                            finishLoadCover();
                        } else if (pageFinished) {
                            ui.postDelayed(pollPageVisibleTask, 400);
                        }
                    });
        } catch (Throwable t) {
            ui.postDelayed(pollPageVisibleTask, 600);
        }
    }

    private String statusText() {
        StringBuilder sb = new StringBuilder();
        sb.append("网关地址  ").append(GatewayService.bindHost(this))
                .append(':').append(GatewayService.gatewayPort(this)).append('\n');
        sb.append("界面地址  http://127.0.0.1:").append(GatewayService.webPort(this))
                .append("/?k=…\n");
        if (Prefs.lan(this)) {
            sb.append("已开启局域网：同一 Wi-Fi 的电脑可用\n")
                    .append("  http://<本机IP>:").append(GatewayService.gatewayPort(this)).append('\n');
        }
        sb.append('\n');
        sb.append("数据目录  ").append(GatewayService.dataDir(this)).append('\n');
        sb.append("二进制    ").append(GatewayService.binary(this))
                .append(GatewayService.binary(this).exists() ? "" : "（尚未释放）").append('\n');
        sb.append("日志      ").append(GatewayService.logFile(this)).append('\n');
        String boot = bootSummary();
        if (!boot.isEmpty()) {
            sb.append('\n').append(boot).append('\n');
        }
        sb.append("\n── magpie 最近输出 ──────────────\n");
        String log = GatewayService.logFileTail(16 * 1024);
        if (log == null || log.trim().isEmpty()) {
            log = GatewayService.lastLog(60);
        }
        if (log == null || log.trim().isEmpty()) {
            sb.append("(空)\n");
        } else {
            sb.append(Redact.text(log)).append('\n');
        }
        return sb.toString();
    }

    /**
     * 网关上次启动失败的脱敏类别摘要：只给异常类名 / 已知类别和退出码。
     * 不回显 bootError 原文 —— e.toString() 里可能带 URL（含 k=）、密钥或响应体。
     */
    private static String bootSummary() {
        StringBuilder sb = new StringBuilder();
        String raw = GatewayService.bootError();
        if (raw != null && !raw.trim().isEmpty()) {
            String t = raw.trim();
            if (!"用量归档事务需要恢复".equals(t)) {
                int colon = t.indexOf(':');
                if (colon > 0) {
                    t = t.substring(0, colon);
                }
                int dot = t.lastIndexOf('.');
                if (dot >= 0 && dot + 1 < t.length()) {
                    t = t.substring(dot + 1);
                }
                t = Redact.text(t).trim();
                if (t.length() > 60) {
                    t = t.substring(0, 60);
                }
            }
            if (!t.isEmpty()) {
                sb.append(I18n.t("启动错误  ")).append(t);
            }
        }
        int code = GatewayService.exitCode();
        if (code >= 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(I18n.t("退出码    ")).append(code);
        }
        return sb.toString();
    }




    private TextView label(int[] c, int text, boolean bright) {
        TextView t = new TextView(this);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.spPxOf(this, 12f));
        t.setText(text);
        t.setTextColor(c[bright ? M3.ON_SURFACE : M3.ON_SURFACE_VARIANT]);
        t.setPadding(0, dp(12), 0, 0);
        return t;
    }

    /** 把回调地址交给插件：写到 magpie 子进程的 HOME 下，插件读完即删。 */
    private boolean writeMarvisCallback(String url) {
        try {
            java.io.File dir = GatewayService.homeDir(this);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            java.io.File f = new java.io.File(dir, "marvis-login-url.txt");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write(url.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            Log.w(TAG, "marvis callback write failed: " + e);
            return false;
        }
    }

    private void showLog() {
        // 读持久日志 magpie.log 的尾部（内存 tail 只有本次进程的 64KB，重启就没了）。
        String tail = GatewayService.logFileTail(64 * 1024);
        if (tail == null || tail.trim().isEmpty()) {
            tail = GatewayService.lastLog(0);
        }
        if (tail == null || tail.isEmpty()) {
            tail = "(还没有输出)";
        }
        // 日志里会有内核打印的 ?k=<web key> 之类，展示前先脱敏。
        tail = Redact.text(tail);
        final String log = tail;
        AlertDialog logDialog = new AlertDialog.Builder(this)
                .setTitle(I18n.t("magpie 日志（" + GatewayService.logFile(this).getAbsolutePath() + "）"))
                .setMessage(I18n.t(log))
                .setNeutralButton(I18n.t("复制"), (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("magpie", log));
                    }
                })
                .setPositiveButton(I18n.t("关闭"), null)
                .create();
        styleDialog(logDialog);
        logDialog.show();
    }

    private void openSettings() {
        Intent i = new Intent(this, SettingsActivity.class);
        startActivityForResult(i, REQ_SETTINGS);
    }

    private void openUpdate() {
        Intent i = new Intent(this, UpdateActivity.class);
        startActivityForResult(i, REQ_UPDATE);
    }


    /** 给系统 AlertDialog 换上 M3 的容器色，并把标题/正文/按钮刷成对应前景。 */
    private void styleDialog(AlertDialog dlg) {
        int[] c = M3.current(this);
        int stroke = (c[M3.PRIMARY] & 0x00FFFFFF) | 0x52000000;
        GradientDrawable dbg = rounded(M3.pageBg(this, c), 28);
        dbg.setStroke(Math.max(1, dp(2)), stroke);
        dlg.setOnShowListener(x -> {
            Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(dbg);
            }
            int alertTitleId = getResources().getIdentifier("alertTitle", "id", "android");
            TextView title = alertTitleId > 0 ? dlg.findViewById(alertTitleId) : null;
            if (title != null) {
                title.setTextColor(c[M3.ON_SURFACE]);
            }
            TextView msg = dlg.findViewById(android.R.id.message);
            if (msg != null) {
                msg.setTextColor(c[M3.ON_SURFACE_VARIANT]);
            }
            GradientDrawable btnBg = rounded(0x00000000, 999);
            btnBg.setStroke(Math.max(1, dp(1)), stroke);
            for (int id : new int[]{AlertDialog.BUTTON_POSITIVE,
                    AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE}) {
                Button b = dlg.getButton(id);
                if (b != null) {
                    b.setTextColor(c[M3.PRIMARY]);
                    b.setBackground(btnBg);
                }
            }
        });
    }

    /**
     * 页面是 magpie 自带的 Web UI，排版全由它自己的 CSS 响应式决定：
     * 窄屏下设置 tab 行要横滑（“同步与备份”“关于”在右边外面），
     * 宽屏下就跟你截图里在电脑浏览器看到的一样全铺开。
     * 桌面模式 = 报桌面 UA + 改宽视口，页面自己就会按宽屏排。
     */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";


    // ------------------------------------------------------------------
    // 壳（APK）自更新：方案一 —— App 内下载 + 拉起系统安装器，不跳浏览器
    // ------------------------------------------------------------------



    private String mirrorLabel(String mirror) {
        if (mirror == null || mirror.isEmpty()) {
            return getString(R.string.shell_mirror_official);
        }
        return mirror;
    }




    // ------------------------------------------------------------------
    // 导入本地插件：SAF 选文件夹 → 拷进沙箱 → 调 magpie API 加载
    // ------------------------------------------------------------------



    private String folderNameOf(Uri tree, String docId) {
        String name = null;
        Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId);
        Cursor nc = getContentResolver().query(docUri,
                new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
        if (nc != null) {
            try {
                if (nc.moveToFirst()) {
                    name = nc.getString(0);
                }
            } finally {
                nc.close();
            }
        }
        if (name == null || name.trim().isEmpty()) {
            name = docId.substring(docId.lastIndexOf('/') + 1);
        }
        return name;
    }
}
