package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 原生主界面：不再有 WebView，直接调 magpie 的 HTTP 接口画出来。
 *
 * <pre>
 * ┌──────────────────────────────┐
 * │ ○ Magpie            [地址] ⋮ │  顶栏：状态 + 网关地址 + 菜单
 * ├──────────────────────────────┤
 * │                              │
 * │        页面内容（可滚动）      │  概览 / 用量 / 账号 / 路由
 * │                              │
 * ├──────────────────────────────┤
 * │  概览    用量    账号    路由  │  底部切换
 * └──────────────────────────────┘
 * </pre>
 *
 * <p>WebView 那版整个留着（{@link MainActivity}），从 ⋮ 菜单进得去：
 * 插件安装、隐私脱敏、同步备份这些深度功能网页才全。
 */
public class NativeHome extends I18nActivity implements ChromeLoginSheet.Host {

    private static final String TAG = "MagpieNative";
    /** 从网页「原生菜单」按钮进来时，直接弹菜单。 */
    public static final String EXTRA_OPEN_MENU = "open_menu";
    /** 从网页菜单委派过来时，用它带 group*1000+index 让本 Activity 执行某条菜单动作。 */
    public static final String EXTRA_RUN_MENU_ACTION = "run_menu_action";

    /**
     * 一次性 nonce：只有本进程（MainActivity 的网页桥）签发的合法。
     *
     * <p>为什么需要：NativeHome 是 LAUNCHER activity，必须 exported=true，
     * 于是任何本机 App 都能 startActivity 带 {@code run_menu_action} /
     * {@code open_menu} 进来 —— 无确认地重启网关、把带 key 的链接复制进
     * 剪贴板、打开诊断端口。这里要求 extra 里带一个由本进程签发、用完即废的
     * 随机串；外部 App 读不到 /data，伪造不出来。
     */
    public static final String EXTRA_NONCE = "nonce";

    private static volatile String issuedNonce;

    /** 本进程签发一个 nonce（MainActivity 拉起本页前调用）。 */
    static String issueNonce() {
        String n = Long.toHexString(System.nanoTime())
                + "-" + Integer.toHexString((int) (Math.random() * 0x7fffffff));
        issuedNonce = n;
        return n;
    }

    /** 校验并消费 nonce。 */
    private boolean consumeNonce(android.content.Intent it) {
        if (it == null) {
            return false;
        }
        String given = it.getStringExtra(EXTRA_NONCE);
        String expect = issuedNonce;
        issuedNonce = null;   // 一次性
        return given != null && expect != null && given.equals(expect);
    }
    /** 当前存活的 NativeHome（weak），供网页宿主把菜单动作委派给活实例。 */
    static java.lang.ref.WeakReference<NativeHome> CURRENT;

    /**
     * 网关被外部路径（快捷磁贴、设置页等）停掉后，清掉首页缓存的 gatewayReady。
     * 不清的话状态点/通知还会按旧值报「运行中」。
     */
    static void onGatewayStopped() {
        NativeHome cur = CURRENT == null ? null : CURRENT.get();
        if (cur != null) {
            cur.gatewayReady = false;
        }
    }

    static final int TAB_OVERVIEW = 0;
    static final int TAB_USAGE = 1;
    static final int TAB_ACCOUNTS = 2;
    static final int TAB_MASKING = 3;
    static final int TAB_ROUTES = 4;

    /** 前台可见时多久自己刷一次页面数据。 */
    private static final long AUTO_REFRESH = 40_000L;

    Ui ui;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    // 新手引导要拿这两个控件做高亮目标
    View guideAvatar() {
        return avatar;
    }

    View guideMenu() {
        return menuBtn;
    }

    /** 新手引导：底栏（长按弹菜单）。 */
    View guideTabBar() {
        return tabBar;
    }

    void uiHandlerPostDelayed(Runnable r, long ms) {
        uiHandler.postDelayed(r, ms);
    }

    /** 新手引导第 3 步「去看看」直接打开保活策略实验室。 */
    void openPowerLabGuide() {
        PowerLab.show(this, ui);
    }
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    private ImageView avatar;
    private TextView menuBtn;
    private TextView stateText;
    private View stateDot;
    private TextView gwPill;
    private TextView lanPill;
    /** 顶栏中间的「插件」胶囊：点一下直接进网页的插件页。 */
    private TextView pluginPill;

    /** 动态文案改变时通知顶栏重新分配空间。 */
    private TopBarView topBar;

    private FrameLayout pageHost;
    private android.view.View tabBar;
    /** 极简模式：独立四页壳（概览/路由/用量/请求），本次进程内不再改变。 */
    private boolean minimal;
    /** 看板模式：不启动本机网关，只读查看远端（电脑）magpie 的数据。 */
    private boolean dashboard;
    /** 极简页头右上角的明暗切换按钮（重建时刷新图标）。 */
    private TextView minThemeBtn;

    // 切页动画时长（ms）。太短像瞬移，太长发飘。
    /** 旧页滑出屏幕。 */
    private static final int SLIDE_OUT_MS = 120;
    /** 新页从侧面滑进来。 */
    private static final int SLIDE_IN_MS = 140;
    /** 不够远时滑回原位。 */
    private static final int REBOUND_MS = 130;

    // ===== 底栏上滑隐藏 / 下滑出现 =====
    /** 底部渐隐罩（和底栏一起藏/露，否则底栏下去后会留一条模糊带）。 */
    private View fade;
    /** 当前挂钩的页面滚动容器，切页时要解绑。 */
    private ScrollView hideBoundScroll;
    /** 累计滚动位移（px）：超过阈值才动一次，避免每个像素都触发动画。 */
    private int hideAccum;
    /** 底栏当前是不是藏起来的。 */
    private boolean tabBarHidden;
    /** 一次判定要累计滚多少像素（16dp）。 */
    private int hideThresholdPx = 1;

    private NativePage[] pages;
    private int tab = TAB_OVERVIEW;
    /** 每个 Tab 的滚动位置（scrollY）：切页时保存，返回时恢复。 */
    private final int[] tabScrollY = new int[5];

    /** 当前模式下的 tab 数量：完整模式 5 个，极简模式 4 个。 */
    int tabCount() {
        return minimal ? 4 : 5;
    }

    volatile boolean gatewayReady;
    private volatile boolean polling;
    /** pollGateway 的代际号：pause/destroy 递增使其失效，旧循环据此退出。 */
    private volatile int pollGen;
    /** 连续失败次数与下次允许重扫的时间（退避上限），防止网关起不来时每 2s 重扫。 */
    private int pollFailCount;
    private long pollRetryAt;
    private boolean resumed;
    /** 上次把内核签到记录并进本地签到日志的时间（毫秒）。 */
    private long lastCheckinLogSync = 0L;
    /** 上次处理过的「从网页返回」时间戳，避免重复触发。 */
    private long lastHandledWebReturn = 0;

    private final List<TextView> tabViews = new ArrayList<>();
    /** 底栏每个 tab 的图标字，选中时一起变色。 */
    private final List<android.widget.ImageView> tabGlyphs = new ArrayList<>();
    /** 底栏每个 tab 的整块视图（选中/触摸反馈）。 */
    private final List<android.view.View> tabItems = new ArrayList<>();
    /** 非极简底栏：每个 tab 的图标徽章容器（控制上移凸起 translationY）。 */
    private final List<android.view.View> tabBadgeBoxes = new ArrayList<>();
    /** 图标徽章外层浅色切环（选中时缩放显现）。 */
    private final List<android.view.View> tabBadgeHalos = new ArrayList<>();
    /** 蓝色实心圆底（选中时缩放显现，图标变白色）。 */
    private final List<android.view.View> tabBadgeDots = new ArrayList<>();
    /** 底栏横向滑动状态：起始页、按下 x（px）、当前连续位置（0..N-1）。 */
    private int tabSwipeBase = -1;
    private float tabSwipeDownX;
    /** 滑动预览时当前滑到/高亮的那一格（0..N-1）；不改变 tab 变量、不切页。 */
    private int tabSwipePreview = -1;
    /** 系统导航条高度：底栏要抬到它上面，内容则铺到它下面（真沉浸）。 */
    private int navHeight;
    /** 同一个值给 NativePage 用（页面算底部留白）。 */
    private static int sNavHeight;
    /** 真实导航区 inset 算出的底栏底部边距（WindowInsets.bottom，max(inset,12dp)+8dp）。 */
    private static int sBottomMargin;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshHeader();
            uiHandler.postDelayed(this, 2000);
        }
    };

    private final Runnable autoRefresh = new Runnable() {
        @Override
        public void run() {
            if (resumed && gatewayReady) {
                currentPage().refresh(false);
            }
            uiHandler.postDelayed(this, refreshInterval());
        }
    };

    /** 看板省流开启时放慢自动刷新（40s → 120s），减少隧道上的请求压力。 */
    private long refreshInterval() {
        return (dashboard && Prefs.dashboardLowFreq(this)) ? 120_000L : AUTO_REFRESH;
    }

    /** 看板设置里切换低频开关后，立即按新间隔重排自动刷新。 */
    void rescheduleAutoRefresh() {
        uiHandler.removeCallbacks(autoRefresh);
        uiHandler.postDelayed(autoRefresh, refreshInterval());
    }

    /** 看板模式下原地更换远端地址/密钥：不杀进程、不重启 App，只重连和重建页面。 */
    void reloadDashboardConnection() {
        if (!dashboard || !Prefs.dashboardActive(this)) {
            return;
        }
        polling = false;
        pollGen++;
        gatewayReady = false;
        pollFailCount = 0;
        pollRetryAt = 0;
        pendingPageState = null;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) {
                try {
                    pages[i].onDetach();
                } catch (Throwable ignored) {
                }
                pages[i] = null;
            }
            tabScrollY[i] = 0;
        }
        refreshHeader(true);
        selectTab(tab, false);
        pollGateway();
    }

    /** 看板设置里改默认周期时，同步到已经建好的概览页。 */
    void applyDashboardPeriod(String period) {
        if (!dashboard || pages == null || TAB_OVERVIEW >= pages.length) {
            return;
        }
        if (pages[TAB_OVERVIEW] instanceof NativePageOverview) {
            ((NativePageOverview) pages[TAB_OVERVIEW]).applyDefaultPeriod(period);
        }
    }

    /** 看板连接页「立即重试 / 重新连接」：清掉退避后马上重新探测远端。 */
    void retryDashboardNow() {
        if (!dashboard || !Prefs.dashboardActive(this)) {
            return;
        }
        pollGen++;
        polling = false;
        gatewayReady = false;
        pollFailCount = 0;
        pollRetryAt = 0;
        refreshHeader(true);
        currentPage().showWaiting();
        pollGateway();
    }

    /** 登录请求轮询是否正在后台跑（避免叠线程）。 */
    private boolean loginPollBusy;

    /**
     * 每秒看插件是否请求壳开网页登录（HOME/magpie-browser-login-request.json）；
     * 前台才跑。
     *
     * <p>读盘放到后台线程：这一步原来是主线程直接 isFile()+读文件+删文件，
     * 每秒一次。SD 卡或 /data 慢的时候就是每秒一次主线程 I/O，
     * 滚动和点击都会抖。
     */
    private final Runnable loginRequestPoll = new Runnable() {
        @Override
        public void run() {
            if (resumed && !loginPollBusy) {
                loginPollBusy = true;
                final android.content.Context appCtx = NativeHome.this;
                Thread t = new Thread(() -> {
                    WebLoginActivity.LoginRequest r = null;
                    try {
                        r = WebLoginActivity.takeLoginRequest(appCtx);
                    } catch (Throwable ignored) {
                    }
                    final WebLoginActivity.LoginRequest res = r;
                    uiHandler.post(() -> {
                        loginPollBusy = false;
                        if (res != null && resumed && !isFinishing()) {
                            startActivity(new Intent(NativeHome.this, WebLoginActivity.class)
                                    .putExtra(WebLoginActivity.EXTRA_PROVIDER, res.provider)
                                    .putExtra(WebLoginActivity.EXTRA_URL, res.url)
                                    .putExtra(WebLoginActivity.EXTRA_DOMAINS, res.domains)
                                    .putExtra(WebLoginActivity.EXTRA_TOKEN_FILE, res.tokenFile));
                        }
                    });
                }, "login-req-poll");
                t.setDaemon(true);
                t.start();
            }
            if (resumed) {
                uiHandler.postDelayed(this, 1000);
            }
        }
    };

    /**
     * 启动后延迟执行的一次性任务（版本弹窗 / 保活引导 / 自动检查）。
     * 存成字段是为了 onPause 能精确撤销；回调里再判 resumed/isFinishing/isDestroyed，
     * 避免用户几秒内就退出后仍然弹框或拉起别的 Activity。
     */
    private final Runnable launchWhatsNew = () -> {
        if (resumed && !isFinishing() && !isDestroyed()) WhatsNew.maybeShow(this);
    };
    private final Runnable launchBackgroundGuide = () -> {
        if (resumed && !isFinishing() && !isDestroyed()) BackgroundGuide.maybeShowOnLaunch(this);
    };
    private final Runnable launchFreezeNudge = () -> {
        if (resumed && !isFinishing() && !isDestroyed()) FreezeGuard.nudgeOnOpen(this);
    };
    private final Runnable launchAutoCheck = () -> {
        if (resumed && !isFinishing() && !isDestroyed()) autoCheckUpdates();
    };
    private final Runnable launchShellCheck = () -> {
        if (resumed && !isFinishing() && !isDestroyed())
            ShellUpdateFlow.autoCheck(this, ShellUpdateFlow.m3(this, ui));
    };

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 首次使用先选运行模式（本地网关 / 远端看板）。老用户升级时 modeChosen 默认 true，不会进这里。
        if (!Prefs.modeChosen(this)) {
            Intent modeIntent = new Intent(this, ModeSelectActivity.class);
            modeIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(modeIntent);
            finish();
            return;
        }
        DiagServer.currentActivity = this; // 供诊断端口 /views 抓视图树
        ui = new Ui(this);
        dashboard = Prefs.dashboardActive(this);
        minimal = Prefs.minimalMode(this) && !dashboard;
        pages = new NativePage[minimal ? 4 : 5];
        // 先把窗口底色铺成本主题的页面底色：主题切换重建的瞬间露出的是它，
        // 不会闪白/闪黑（深色主题尤其明显）。
        ThemeSwitch.paintWindow(this);
        Prefs.webKey(this);
        // 先量出导航条高度再建底栏：建底栏时要用真实 navHeight 算 margin。
        // 原先先建底栏后 setupImmersive，此刻 navHeight 还是 0，底栏只离底
        // 6dp、被系统导航/手势条盖住；之后才赋值也补不回 margin。
        navHeight = barHeight("navigation_bar_height");
        sNavHeight = navHeight;
        buildShell();
        setupImmersive();
        // 按设置决定是否从系统「最近任务」隐藏（防手滑划掉）
        applyHideFromRecents(this, Prefs.hideFromRecents(this));
        if (dashboard) {
            // 看板模式：不启动本机网关/内核，确保残留的前台服务停了
            try {
                GatewayService.stop(this);
            } catch (Throwable ignored) {
            }
        } else {
            startGateway();
        }
        pollGateway();
        if (!dashboard) {
            // 定时自检默认开着：确保开机/更新后 JobScheduler 真的排上了
            try {
                AutoRevive.apply(this);
            } catch (Throwable ignored) {
            }
            // Android 13+ 通知是运行时权限：不申请的话前台服务的常驻通知直接被隐藏，
            // 系统对没有可见通知的常驻服务更容易冻结（targetSdk 34 起这是硬要求）。
            requestNotificationPermissionIfNeeded();
            // 升级 App 后，把还在跑的旧版守护自动换成新脚本
            try {
                KeepAliveRoot.ensureCurrent(this);
            } catch (Throwable ignored) {
            }
            // 进程被系统杀掉再重开时，悬浮球窗口跟着进程一起没了，
            // 但 Prefs.ballEnabled 还是 true —— 不在这里恢复，开关显示「开」却看不到球。
            try {
                FloatingBall.sync(this);
            } catch (Throwable ignored) {
            }
            // WorkBuddy 登录保活：token 剩不到 20 天时主动续期。
            // 放在 startGateway 之后：先让网关起来，保活走后台线程不挡启动。
            WbKeepalive.maybeRun(this);
        }
        if (savedInstanceState != null) {
            // 模式切换走冷重启（进程都换了），正常 recreate 时两边模式一致才恢复 tab；
            // 万一是同进程重建且模式不同，旧 tab 下标没有意义，直接回首 tab。
            boolean savedMinimal = savedInstanceState.getBoolean("minimal", false);
            if (savedMinimal == minimal) {
                tab = savedInstanceState.getInt("tab", TAB_OVERVIEW);
                // 恢复各页的用户选择（周期/筛选/模式），不能只恢复 tab。
                // 页面是懒创建的，这里只记下 bundle，等 currentPage() 建出来再补恢复。
                pendingPageState = savedInstanceState;
            } else {
                tab = 0;
            }
        } else {
            // 允许外部指定一上来停在哪个 tab（调式与快捷方式用）
            tab = getIntent() == null ? TAB_OVERVIEW
                    : getIntent().getIntExtra("tab", TAB_OVERVIEW);
        }
        tab = Math.max(0, Math.min(tabCount() - 1, tab));
        selectTab(tab, true);
        snapshotConfig();   // 记下本次构建用的配置，供 onConfigurationChanged 比对

        // 版本更新弹窗 / 保活引导 / 两个自动检查：统一串行队列，一次只弹一个。
        // 之前 1-6 秒内分别调度，Dialog 不会 pause Activity，resumed 检查不能阻止
        // 后续弹窗盖上来。现在按优先级排队，等上一个 dismiss 再弹下一个。
        // 更新说明排最前，且本地 / 看板模式都弹（队列是串行的，放后面会被
        // 其它启动任务依次累加到二三十秒后才出现）。
        LaunchQueue.enqueue(this, launchWhatsNew, 1200);
        if (!dashboard) {
            try {
                RunHealth.onLaunch(this);
            } catch (Throwable ignored) {
            }
            LaunchQueue.enqueue(this, () -> LightweightPrompt.maybeShow(this, ui), 700);
            LaunchQueue.enqueue(this, () -> InstallMismatch.maybeWarn(this), 1000);
            LaunchQueue.enqueue(this, launchBackgroundGuide, 2500);
            LaunchQueue.enqueue(this, launchFreezeNudge, 3200);
            LaunchQueue.enqueue(this, () -> FeatureGuide.maybeShowOnLaunch(this), 4200);
            LaunchQueue.enqueue(this, () -> FeatureNudge.maybeShow(this), 5200);
            LaunchQueue.enqueue(this, launchAutoCheck, 4000);
            LaunchQueue.enqueue(this, launchShellCheck, 6000);
        }
        // 若这次重建来自切主题：新内容从透明淡入，把重建卡顿藏成一次渐变
        ThemeSwitch.fadeInIfPending(this);

        // 外部 extra 一律先验 nonce：NativeHome 是 LAUNCHER（必须 exported），
        // 别的 App 也能发这些 extra，不校验就等于给了它们一条未授权的
        // 「远程点菜单」通道。
        final boolean fromSelf = consumeNonce(getIntent());
        if (!fromSelf && getIntent() != null) {
            boolean hadExtras = getIntent().hasExtra(EXTRA_OPEN_MENU)
                    || getIntent().hasExtra(EXTRA_RUN_MENU_ACTION);
            if (hadExtras) {
                getIntent().removeExtra(EXTRA_OPEN_MENU);
                getIntent().removeExtra(EXTRA_RUN_MENU_ACTION);
                AppTrace.add("ui", "拒绝外部菜单触发（nonce 不符）");
            }
        }

        // 从网页「原生菜单」按钮进来：等界面建好后弹菜单
        if (fromSelf && getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_OPEN_MENU, false)) {
            getIntent().removeExtra(EXTRA_OPEN_MENU);
            uiHandler.postDelayed(() -> {
                if (uiAlive()) {
                    showMenu();
                }
            }, 350);
        }
        int runCode = (!fromSelf || getIntent() == null) ? -1
                : getIntent().getIntExtra(EXTRA_RUN_MENU_ACTION, -1);
        if (runCode >= 0) {
            getIntent().removeExtra(EXTRA_RUN_MENU_ACTION);
            final int code = runCode;
            uiHandler.postDelayed(() -> {
                if (uiAlive()) {
                    runMenuAction(code / 1000, code % 1000, "");
                }
            }, 400);
        }
    }

    /** 底栏横向滑动：滑到哪格哪格图标凸起（不切页），松手才切到该页签。 */
    private final class TabSwipeFrame extends android.widget.FrameLayout {
        private final int touchSlop;
        private float downX, downY;
        private boolean sliding;

        TabSwipeFrame(android.content.Context c) {
            super(c);
            touchSlop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
        }

        @Override
        public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    sliding = false;
                    return false;
                case android.view.MotionEvent.ACTION_MOVE: {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (!sliding && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                        sliding = true;
                        beginTabSwipe(downX);
                        moveTabSwipe(ev.getX());
                    }
                    return sliding;
                }
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_MOVE:
                    if (sliding) moveTabSwipe(ev.getX());
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (sliding) { finishTabSwipe(); sliding = false; }
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (sliding) { cancelTabSwipe(); sliding = false; }
                    return true;
                default:
                    return true;
            }
        }
    }

    private void beginTabSwipe(float downX) {
        tabSwipeBase = tab;
        tabSwipeDownX = downX;
        tabSwipePreview = tab;
    }

    /** 手指滑到哪一格，那一格图标就显示凸起选中态（只改样式，不切页）。 */
    private void moveTabSwipe(float x) {
        if (tabSwipeBase < 0) return;
        float itemW = tabBar.getWidth() / (float) tabCount();
        if (itemW <= 0) return;
        int idx = (int) Math.floor(x / itemW);
        idx = Math.max(0, Math.min(tabCount() - 1, idx));
        if (idx == tabSwipePreview) return;
        tabSwipePreview = idx;
        applyTabSelectionVisuals(tabSwipePreview, true);
    }

    /** 松手：跳到当前预览到的那一格；没变就恢复原选中样式。 */
    private void finishTabSwipe() {
        if (tabSwipeBase < 0) return;
        int target = tabSwipePreview;
        tabSwipeBase = -1;
        tabSwipePreview = -1;
        if (target != tab) selectTab(target, true);
        else applyTabSelectionVisuals(tab, true);
    }

    private void cancelTabSwipe() {
        tabSwipeBase = -1;
        tabSwipePreview = -1;
        applyTabSelectionVisuals(tab, true);
    }

    /**
     * 300ms 长按：系统的 OnLongClickListener 固定约 500ms（ViewConfiguration），
     * 用户要求更快，所以自己计时。
     *
     * <p>OnTouchListener 返回 false，点击事件照常分发；长按已经触发过时，
     * 由 {@link #consumeIfFired()} 在点击回调里吃掉那一次，避免「长按弹出菜单、
     * 松手又切了个 tab」。
     */
    private static final class LongPress300 implements android.view.View.OnTouchListener {
        private final android.os.Handler h;
        private final Runnable action;
        private final float[] down = new float[2];
        private Runnable task;
        private boolean fired;

        LongPress300(NativeHome host, Runnable action) {
            this.h = host.uiHandler;
            this.action = action;
        }

        boolean consumeIfFired() {
            if (fired) {
                fired = false;
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouch(android.view.View v, android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    fired = false;
                    down[0] = e.getRawX();
                    down[1] = e.getRawY();
                    // 按压缩小：按下 0.96，松手/取消弹回。和长按共用同一个
                    // OnTouchListener（setOnTouchListener 会互相覆盖）。
                    v.animate().cancel();
                    Motion.haptic(v);
                    v.animate().scaleX(Motion.PRESS_SCALE).scaleY(Motion.PRESS_SCALE)
                            .setDuration(Motion.PRESS_IN_MS)
                            .setInterpolator(
                                    new android.view.animation.DecelerateInterpolator())
                            .setInterpolator(new android.view.animation.DecelerateInterpolator())
                            .start();
                    task = () -> {
                        fired = true;
                        v.setPressed(false);
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(Motion.PRESS_OUT_MS).start();
                        action.run();
                    };
                    h.postDelayed(task, 300);
                    break;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (task != null
                            && Math.hypot(e.getRawX() - down[0], e.getRawY() - down[1]) > 40) {
                        h.removeCallbacks(task);   // 手指划走了：不算长按
                        task = null;
                    }
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (task != null) {
                        h.removeCallbacks(task);
                        task = null;
                    }
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(Motion.PRESS_OUT_MS).start();
                    break;
                default:
                    break;
            }
            return false;
        }
    }

    private static final int REQ_NOTIF = 0x50;

    /** Android 13+ 请求通知权限；用户拒绝也继续（只是保活效果差一些）。 */
    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (Prefs.notifAsked(this)) {
                return;   // 问过一次就别反复烦人
            }
            Prefs.setNotifAsked(this, true);
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        } catch (Throwable ignored) {
        }
    }

    /** 这个 Activity 还能不能安全弹 UI（延迟任务回来时先问一句）。 */
    private boolean uiAlive() {
        return !isFinishing() && !isDestroyed();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_MENU, false)) {
            intent.removeExtra(EXTRA_OPEN_MENU);
            uiHandler.postDelayed(() -> {
                if (uiAlive()) {
                    showMenu();
                }
            }, 250);
        }
        int runCode = intent == null ? -1 : intent.getIntExtra(EXTRA_RUN_MENU_ACTION, -1);
        if (runCode >= 0) {
            intent.removeExtra(EXTRA_RUN_MENU_ACTION);
            final int code = runCode;
            uiHandler.postDelayed(() -> {
                if (uiAlive()) {
                    runMenuAction(code / 1000, code % 1000, "");
                }
            }, 400);
        }
    }

    /**
     * 静默查 magpie 内核更新：24 小时一次，看到新版就把版本号记下来提醒一句。
     *
     * <p>逻辑跟旧壳一致：不动网关、不自动装，只告诉你有新版，装在「检查更新」页。
     */
    private void autoCheckUpdates() {
        // 内置 bun 版的内核打在 libmagpie.so 里，只能随 App 整包更新，
        // 不能单独升级内核；再提醒「可以更新了」只会让用户白点一次，
        // 所以这个变体不检测、也不提醒内核更新。
        if (GatewayService.isBundledBun(this)) {
            return;
        }
        long since = System.currentTimeMillis() - Prefs.lastCheck(this);
        if (since < 24L * 60 * 60 * 1000) {
            String known = Prefs.knownLatest(this);
            if (known != null && known.length() > 0) {
                if (Prefs.kernelUpdateTip(this)) {
                    toast("magpie " + known + " 可以更新了（⋮ → 检查 magpie 更新）");
                }
            }
            return;
        }
        bg(() -> {
            try {
                Updater.Release rel = Updater.latest(this);
                String local = Updater.localVersion(this);
                if (local.length() == 0) {
                    local = Prefs.installedVersion(this);
                }
                boolean newer = Updater.newer(rel.version, local);
                Prefs.noteChecked(this, newer ? rel.version : "");
                if (newer && !Updater.isRunning()) {
                    final String v = rel.version;
                    post(() -> {
                        if (Prefs.kernelUpdateTip(this)) {
                            toast("magpie " + v + " 可以更新了（⋮ → 检查 magpie 更新）");
                        }
                    });
                }
            } catch (Exception e) {
                Log.i(TAG, "静默检查更新没成功: " + e.getMessage());
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", tab);
        out.putBoolean("minimal", minimal);
        // 各页自己的选择（周期 / 筛选 / 脱敏模式…）也一起存，
        // 否则切主题 recreate 或进程被杀恢复后全部回到默认值
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) {
                continue;
            }
            Bundle b = new Bundle();
            pages[i].savePageState(b);
            if (!b.isEmpty()) {
                out.putBundle("page" + i, b);
            }
        }
    }

    /** 上一次构建 Ui 时的配置快照，用来判断要不要重建。 */
    private int lastCfgWidth;
    private float lastCfgFontScale = -1f;
    private int lastCfgNightMode = -1;

    /**
     * Manifest 声明了 orientation / screenSize / screenLayout 等 configChanges，
     * 所以旋转、分屏、折叠屏展开时系统不会重建 Activity —— 但 Ui 在构造时
     * 一次性捕获了屏幕宽、fontScale、主题色和 style，导航栏高度也只在
     * onCreate 量一次。不处理就会停在旧配置：缩放不对、底栏避让错位。
     *
     * <p>这里比对关键值，变了就 recreate() 走一次完整重建。
     * （onSaveInstanceState 现在会把 tab 和各页的选择一起存下来，重建后用户
     * 的选择不会丢，所以 recreate 是安全的。）
     */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        try {
            int w = cfg.screenWidthDp;
            float fs = cfg.fontScale;
            int night = cfg.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            boolean changed = (lastCfgWidth != 0 && lastCfgWidth != w)
                    || (lastCfgFontScale > 0f && Math.abs(lastCfgFontScale - fs) > 0.01f)
                    || (lastCfgNightMode >= 0 && lastCfgNightMode != night);
            if (changed && !isFinishing() && !isDestroyed()) {
                recreate();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 记录当前配置，供 {@link #onConfigurationChanged} 比对。 */
    private void snapshotConfig() {
        try {
            android.content.res.Configuration cfg = getResources().getConfiguration();
            lastCfgWidth = cfg.screenWidthDp;
            lastCfgFontScale = cfg.fontScale;
            lastCfgNightMode = cfg.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        CURRENT = new java.lang.ref.WeakReference<>(this);
        DiagServer.currentActivity = this; // 回前台重新登记（覆盖可能残留的旧 Activity）
        // 端口冲突：变了就重建 header 横幅；进程首次提示一次 Toast（只提示，不改端口）
        int pcNow = GatewayService.portConflict;
        if (pcNow != shownConflictPort) {
            shownConflictPort = pcNow;
            if (headerSlot != null) {
                rebuildHeader();
            }
        }
        if (pcNow != 0 && !Prefs.portConflictToastShown(this)) {
            Prefs.setPortConflictToastShown(this, true);
            toast("端口 " + pcNow + " 被其他程序占用，magpie 可能连不上");
        }
        // 启动/回前台兜底：AppTask 在 onCreate 时可能尚未登记，这里再补一次「排除最近任务」
        uiHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) {
                applyHideFromRecents(this, Prefs.hideFromRecents(this));
            }
        }, 100);
        // 从后台回来：如果刚才后台待得够久（小米 greeze 约 40 秒就冻），
        // 补一条「为什么刚才卡」的提醒；时间戳为 0 时什么都不做。
        if (!dashboard) {
            FreezeGuard.checkAfterReturn(this, Prefs.freezeLeftAt(this));
            // 自动用量归档：App 启动或回到前台检查一次（内部限频：24h 最多 3 次、间隔 ≥30 分钟）
            UsageArchive.autoCheckIfDue(this);
        }
        // 前台才起这两条定时器：顶栏状态点每 2 秒、页面数据每 40 秒。
        // 放在 onResume 里成对启停，后台就一次唤醒都没有。
        uiHandler.removeCallbacks(ticker);
        uiHandler.removeCallbacks(autoRefresh);
        uiHandler.postDelayed(ticker, 400);
        uiHandler.postDelayed(autoRefresh, refreshInterval());
        uiHandler.removeCallbacks(loginRequestPoll);
        if (!dashboard) {
            uiHandler.postDelayed(loginRequestPoll, 500);
        }
        // 从设置页回来可能换了种子色/莫奈，令牌变了就整页重来
        int[] now = M3.current(this);
        if (!minimal && now[M3.SURFACE] != ui.col(M3.SURFACE)) {
            ThemeSwitch.recreate(this);
            return;
        }
        refreshHeader(true);
        NativePage p = currentPage();
        p.onAttach();
        if (!gatewayReady && !polling && System.currentTimeMillis() >= pollRetryAt
                && (GatewayService.isAlive() || GatewayService.isReady() || GatewayService.isStarting())) {
            pollGateway();  // foreground after a paused startup: don't stay "Starting…" forever
        }
        if (MainActivity.webReturnAt > lastHandledWebReturn) {
            // 从 magpie 网页（WebView）退出/切走走回原生：强刷当前页，不等节流、不被 inFlight 挡
            lastHandledWebReturn = MainActivity.webReturnAt;
            refreshHeader(true);
            if (!gatewayReady) {
                pollGateway();
            }
            p.forceRefreshOnReturn();
        } else if (gatewayReady) {
            p.refresh(false); // 切 Tab 走 TTL（30s 内不重复拉）
        }
        // 签到日志：回前台把内核新落盘的签到记录并进本地日志（跨天保留超过 7 天的历史）
        if (!dashboard) {
            try {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastCheckinLogSync > 10 * 60 * 1000L) {
                    lastCheckinLogSync = nowMs;
                    bg(() -> {
                        try {
                            CheckinLog.sync(this, null);
                        } catch (Throwable ignored) {
                        }
                    });
                }
            } catch (Throwable ignored) {
            }
            // 隔了很久才回来：探一次网关，判断是否被冻结/被杀
            try {
                RunHealth.onForeground(this);
            } catch (Throwable ignored) {
            }
            // 回前台再对一次悬浮球：个别 ROM 会在后台把 overlay 窗口收掉，
            // sync 是幂等的（已经在显示就什么都不做）。
            try {
                FloatingBall.sync(this);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        NativeHome cur = CURRENT == null ? null : CURRENT.get();
        if (cur == this) {
            CURRENT = null;
        }
        // 后台不再唤醒 CPU：顶栏点不需要实时刷，页面数据等回到前台再说
        uiHandler.removeCallbacks(ticker);
        uiHandler.removeCallbacks(autoRefresh);
        uiHandler.removeCallbacks(loginRequestPoll);
        // 一次性启动任务也撤销：几秒内退到后台就不该再弹框 / 拉 Activity
        uiHandler.removeCallbacks(launchWhatsNew);
        uiHandler.removeCallbacks(launchBackgroundGuide);
        uiHandler.removeCallbacks(launchFreezeNudge);
        uiHandler.removeCallbacks(launchAutoCheck);
        uiHandler.removeCallbacks(launchShellCheck);
        LaunchQueue.clear();
        // 停掉网关探测循环：退后台不再每 ~50s 唤醒探测
        stopPolling();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 记下退后台的时间。只在「真的离开 App」时记：
        // 跳到本 App 里的设置页/网页页时 onStop 也会响，但进程仍在前台，
        // 系统不会冻结，不该算成后台。此刻自己的 onActivityStopped 还没跑，
        // 所以 startedActivities()==1 就是「只剩我这一扇窗口了」。
        if (!isChangingConfigurations() && App.startedActivities() <= 1) {
            FreezeGuard.markBackgrounded(this);
        }
        // 记下退到后台的时刻 + 当时的进程内存：下次启动/回前台用它算「在外面待了多久、当时多大」
        Prefs.setRunLastStopAt(this, System.currentTimeMillis());
        try {
            Prefs.setRunLastStopMemKb(this, android.os.Debug.getPss());
        } catch (Throwable ignored) {
        }
        // 后台把页面上的常驻任务全停掉（路由页的长轮询、额度重试），
        // 回到前台时 onResume 会把当前这个页重新挂上。
        for (NativePage p : pages) {
            if (p != null) {
                p.onDetach();
            }
        }
    }

    @Override
    protected void onDestroy() {
        // 走到这里就是「正常结束」（含切主题重建）：标记一下，下次启动不会误报被杀
        Prefs.setRunCleanExit(this, true);
        if (DiagServer.currentActivity == this) {
            DiagServer.currentActivity = null;
        }
        super.onDestroy();
        stopPolling();
        uiHandler.removeCallbacksAndMessages(null);
        pool.shutdownNow();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        FloatingBallSheet.onActivityResult(this, requestCode, resultCode, data);
        if (requestCode == FileManager.REQ_IMPORT_FILE) {
            if (resultCode == RESULT_OK && data != null) {
                FileManager.onFilePicked(this, ui, data.getData());
            }
            return;
        }
        if (requestCode == PluginTools.REQ_PLUGIN_DIR) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                PluginTools.onFolderPicked(this, data.getData(), this::styleDialog);
            }
            return;
        }
        if (requestCode == BackupCenter.REQ_RESTORE
                || requestCode == BackupCenter.REQ_MAGPIE_RESTORE) {
            BackupCenter.onPicked(this, requestCode, resultCode, data);
        }
    }

    @Override
    public void onBackPressed() {
        if (tab != 0) {
            selectTab(0, true);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------
    // 线程
    // ------------------------------------------------------------------

    void bg(Runnable r) {
        try {
            pool.execute(r);
        } catch (Exception e) {
            Log.w(TAG, "后台任务没排上: " + e);
        }
    }

    void post(Runnable r) {
        uiHandler.post(r);
    }

    void postDelayed(Runnable r, long ms) {
        uiHandler.postDelayed(r, ms);
    }

    /** 撤掉一个挂起的任务（页面切走时要撤重试）。 */
    void cancel(Runnable r) {
        uiHandler.removeCallbacks(r);
    }

    // ------------------------------------------------------------------
    // 骨架
    // ------------------------------------------------------------------

    private void buildShell() {
        // 首帧兜底：资源值（navHeight），WindowInsets 回调后会被真实 inset 覆盖。
        sBottomMargin = ui.dp(8) + navHeight;
        FrameLayout root = new FrameLayout(this);
        // 根布局不铺实色：页面自己在 shell 里铺底色，底栏悬浮在外面，
        // 它那圈空隙就透出系统壁纸（酷安那种观感）。
        if (minimal) {
            root.setBackground(Minimal.background(this));
        } else {
            root.setBackgroundColor(ui.pageBg());
        }

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        // 页面铺满整屏：胶囊是浮在它上面的半透明层，透出来的是下面滚动的
        // 内容（酷安那种），不是壁纸 —— 所以这里不能留空。
        shell.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶栏放进一个可替换的槽位：自定义顶栏切换后要能整块重建
        // （胶囊的 add/remove 只在 buildHeader 里做一次，光改文字刷不出来）
        headerSlot = new LinearLayout(this);
        headerSlot.setOrientation(LinearLayout.VERTICAL);
        headerSlot.addView(minimal ? buildMinimalHeader() : buildHeader(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View conflictBanner = buildConflictBanner();
        if (conflictBanner != null) {
            headerSlot.addView(conflictBanner);
        }
        shownConflictPort = GatewayService.portConflict;
        shell.addView(headerSlot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pageHost = new SwipePager(this, ui);
        // 横向滑动切 tab：跟手拖动 + 松手吸附/回弹。
        //
        // 以前是「纯抬手判定」——手指滑过去屏幕纹丝不动，松手才突然换页，
        // 手感发飘。现在拖动时当前页跟着手指平移（乘 0.9 做阻尼），
        // 松手按位移或甩动速度决定切还是弹回。
        ((SwipePager) pageHost).setOnSwipe(new SwipePager.OnSwipe() {
            @Override
            public void onDrag(float dx, float width) {
                View cur = pageHost.getChildAt(0);
                if (cur == null) {
                    return;
                }
                // 到头了还给阻尼，但拖不动 —— 让用户感到边界
                int target = tab + (dx < 0 ? 1 : -1);
                boolean hasNeighbor = target >= 0 && target < tabCount();
                // 位移上限 0.55：拖满也只露出 55% 屏宽，留白面积减半。
                cur.setTranslationX(dx * (hasNeighbor ? 0.55f : 0.22f));
            }

            @Override
            public void onRelease(boolean cut, int dir) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                final View cur = pageHost.getChildAt(0);
                final int next = tab + dir;
                final boolean canGo = next >= 0 && next < tabCount();
                if (cur == null) {
                    return;
                }
                if (!cut || !canGo) {
                    // 不够远或到头：滑回原位。用 Decelerate 收尾，
                    // 比线性更像「被弹回来」。
                    cur.animate().translationX(0f)
                            .setDuration(REBOUND_MS)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                            .start();
                    return;
                }
                // 够远：**先换页，再同时做两段动画**。
                //
                // 以前是「旧页先滑出去 → 滑完才 selectTab → 新页才建出来」，
                // 那 120ms 里屏幕上什么都没有，就是你看到的空白延迟。
                // 现在把顺序倒过来：立刻换页（新页先摆在屏幕外），
                // 旧页滑出和新页滑入同时进行，任何一帧都有内容。
                final float w = pageHost.getWidth();
                final int dirFinal = dir;

                // 记住旧页，selectTab 会把它从 pageHost 摘掉
                final View oldPage = cur;
                oldPage.animate().cancel();
                oldPage.setTranslationX(0f);

                // 立刻换页。新页此刻在 pageHost 里、位于 0 位置。
                selectTab(next, true);
                final View fresh = pageHost.getChildAt(0);

                if (fresh == null || fresh == oldPage) {
                    return;
                }
                // 新页先摆到对面（还没上屏，这一帧不会被用户看到）
                fresh.setTranslationX(dirFinal * w * 0.32f);
                fresh.setAlpha(0.55f);
                fresh.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    // 这一帧里可能又被切走了（连点两次），别给已摘下的视图做动画
                    if (fresh.getParent() != pageHost) {
                        return;
                    }
                    fresh.animate().translationX(0f).alpha(1f)
                            .setDuration(SLIDE_IN_MS)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                            .start();
                });

                // 旧页此时已不在 pageHost 里，但还握着 animate()，
                // 它滑出去的过程用户看不到 —— 真正上屏的是新页滑入。
                // 这里不再给旧页做动画，省一帧的开销。
            }
        });
        shell.addView(pageHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(shell);

        // 底部渐隐罩：内容滚到底时从下往上「逐渐清晰」，不再把半截字硬切在
        // 胶囊栏/导航条下面。放在 shell 之上、底栏之下；不可点、不拦触摸。
        // 高度取 bottomInset + 约 20dp，让渐隐从更高处开始；底部为不透明的页面
        // 底色，顶部同色 alpha=0。切主题会 recreate，按新 SURFACE 重新生成即可。
        if (!minimal) {
            fade = new View(this);
            // 渐隐罩换页面底色 pageBg（不是 SURFACE 白）：白色半透明会成白雾显脏。
            // alpha 从底栏上方约 20dp 处 0 渐变到物理底边不透明；高度=bottomMargin+64dp+20dp。
            int fadeSurface = ui.pageBg();
            GradientDrawable fadeBg = new GradientDrawable(
                    GradientDrawable.Orientation.BOTTOM_TOP,
                    new int[]{fadeSurface, (fadeSurface & 0x00FFFFFF)});
            fade.setBackground(fadeBg);
            fade.setClickable(false);
            fade.setFocusable(false);
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, sBottomMargin + ui.dp(64) + ui.dp(20));
            flp.gravity = Gravity.BOTTOM;
            root.addView(fade, flp);
        } else {
            fade = null;
        }

        // 底栏是浮在内容上面的胶囊：不占布局高度，页面在它下面继续铺。
        // 宽度铺满（左右各留 16dp），像酷安那样一条横贯的胶囊，而不是中间
        // 一小块 —— 四个 tab 平分宽度，手指更好按。
        View bar = minimal ? buildMinimalTabBar() : buildTabBar();
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        // 照酷安那条的比例：左右只留一点点（8dp），离屏幕底边也近（10dp），
        // 整条细长横贯；上下留白靠胶囊自己的 padding，不靠外边距。
        if (minimal) {
            blp.leftMargin = ui.dp(16);
            blp.rightMargin = ui.dp(16);
        } else {
            blp.leftMargin = ui.dp(12);
            blp.rightMargin = ui.dp(12);
        }
        blp.bottomMargin = sBottomMargin;
        root.addView(bar, blp);

        // 用真实 WindowInsets 算底栏底部边距：navigation_bar_height 资源值在手势导航机上不可靠
        // （常常仍按三键导航的高度给，底栏被多抬一截）。inset 变化时同步更新。
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in) {
                int navInset;
                if (Build.VERSION.SDK_INT >= 30) {
                    navInset = in.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
                } else {
                    navInset = in.getSystemWindowInsetBottom();
                }
                int bm = Math.max(navInset, ui.dp(12)) + ui.dp(8);
                if (bm != sBottomMargin) {
                    sBottomMargin = bm;
                    blp.bottomMargin = bm;
                    bar.requestLayout();
                    for (NativePage p : pages) {
                        if (p != null) {
                            p.content.setPadding(0, ui.dp(4), 0, bottomInset(ui) + ui.dp(16));
                        }
                    }
                }
                return in;
            }
        });
        root.requestApplyInsets();

        // 注意：这里**不**给 pageHost 留底部空白。内容要一直铺到屏幕底边，
        // 这样滚动时卡片从半透明胶囊下面经过，才有「浮在上面」的观感。
        // 最后一张卡会不会被挡住由页面自己的底部 padding 负责（见 NativePage）。
        setContentView(root);
    }

    // ------------------------------------------------------------------
    // 底栏上滑隐藏 / 下滑出现（方案 A：纯手势，不做「滚到底自动露出」）
    // ------------------------------------------------------------------

    /**
     * 把滚动监听挂到某个页面的 ScrollView 上（切页时先解绑上一个）。
     *
     * <p>为什么每次切页都重挂：5 个 tab 各有自己的 {@link NativePage#scroll}，
     * {@code setOnScrollChangeListener} 只有一个槽位，换个页面就得换监听对象。
     * 目前只有 PartSheet 的另一个滚动区用到这个 API，页面这边没人占。
     */
    private void bindTabBarAutoHide(NativePage p) {
        if (hideBoundScroll != null) {
            try {
                hideBoundScroll.setOnScrollChangeListener(null);
            } catch (Throwable ignored) {
            }
            hideBoundScroll = null;
        }
        hideAccum = 0;
        // 切页面时底栏一律先露出来：新页面还没滚动，藏着的底栏会让人以为丢了
        setTabBarHidden(false, true);

        if (p == null || p.scroll == null) {
            return;
        }
        hideBoundScroll = p.scroll;
        hideThresholdPx = Math.max(1, ui.dp(16));
        hideBoundScroll.setOnScrollChangeListener(
                (v, scrollX, scrollY, oldScrollX, oldScrollY) -> onPageScrolled(scrollY, oldScrollY));
    }

    /**
     * 滚动回调：往下读（手指上滑，scrollY 变大）藏底栏；往上回（scrollY 变小）露出。
     *
     * <p>三条硬规则：
     * <ul>
     *   <li>已经在顶部（scrollY<=0）一律露出——此时用户是想看头部的，藏了没道理，
     *       而且这时候再上滑触发的是下拉刷新，不是继续读。</li>
     *   <li>累计位移超过 16dp 才动一次。每个像素都 animate 会不停打断上一个动画，
     *       表现就是底栏抽搐（onScrollChanged 是高频回调）。</li>
     *   <li>下拉刷新只在 scrollY==0 处发生，被上面第一条覆盖，不用单独判。</li>
     * </ul>
     */
    private void onPageScrolled(int scrollY, int oldScrollY) {
        if (tabBar == null) {
            return;
        }
        if (scrollY <= 0) {
            hideAccum = 0;
            setTabBarHidden(false, false);
            return;
        }
        // 下拉刷新只发生在 scrollY==0 处，上面那条已经覆盖，这里不必再判刷新状态
        hideAccum += scrollY - oldScrollY;
        if (hideAccum >= hideThresholdPx) {
            hideAccum = 0;
            setTabBarHidden(true, false);
        } else if (hideAccum <= -hideThresholdPx) {
            hideAccum = 0;
            setTabBarHidden(false, false);
        }
    }

    /**
     * 藏 / 露底栏（连底部渐隐罩一起动）。
     *
     * <p>只改 translationY，不动 LayoutParams、不动 pageHost 的布局，所以
     * 内容区一点不跟着动，也不会有一次重新测量 —— 这是选这个做法的原因。
     *
     * @param instant true = 不做动画（切页面时用，避免新页面一进来底栏从下往上滑）
     */
    private void setTabBarHidden(boolean hidden, boolean instant) {
        if (tabBar == null) {
            return;
        }
        if (hidden == tabBarHidden && !instant) {
            return;
        }
        tabBarHidden = hidden;
        // 藏出屏幕：胶囊自身高度 + 它离屏幕底的外边距 + 导航条，再留 8dp 余量
        float dy = ui.dp(64) + sBottomMargin + ui.dp(8);   // 与 bottomInset 同源推导
        float barTo = hidden ? dy : 0f;
        float fadeTo = hidden ? (fade == null ? 0f
                : (fade.getHeight() > 0 ? fade.getHeight() : bottomInset(ui))) : 0f;

        if (instant) {
            tabBar.animate().cancel();
            tabBar.setTranslationY(barTo);
            if (fade != null) {
                fade.animate().cancel();
                fade.setTranslationY(fadeTo);
            }
            return;
        }
        // 250ms + decelerate，不带弹跳。
        tabBar.animate().translationY(barTo).setDuration(250)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        if (fade != null) {
            fade.animate().translationY(fadeTo).setDuration(250)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
    }

    /**
     * 悬浮底栏的高度（含外边距），页面用它算底部留白。
     *
     * <p>页面内容铺到屏幕底边（这样胶囊下面才有东西透出来），但最后一屏
     * 要能滚出胶囊，所以滚动内容自己再加这么多底部空白。
     */
    static int bottomInset(Ui ui) {
        // 统一从实际导航 inset 推导：页面底部留白 = 底栏 64dp + 底边距 + 16dp
        return ui.dp(64) + sBottomMargin + ui.dp(16);
    }

    // ------------------------------------------------------------------
    // 极简模式：品牌头 + 四个胶囊 tab
    // ------------------------------------------------------------------

    /** 极简模式品牌头：透明喜鹊标 + Magpie 名称 + 状态行；右侧明暗切换 + 更多菜单。 */
    private View buildMinimalHeader() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(18), ui.dp(8), ui.dp(14), ui.dp(4));

        avatar = new ImageView(this);
        avatar.setImageResource(headerLogoRes());
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        avatar.setContentDescription(I18n.t("Magpie 图标"));
        row.addView(avatar, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = ui.dp(10);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = ui.textColor("Magpie", 20f, Minimal.text(this), true);
        titleRow.addView(brand);
        TextView tag = ui.textColor("极简", 13f, Minimal.sub(this), false);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tagLp.leftMargin = ui.dp(6);
        titleRow.addView(tag, tagLp);
        col.addView(titleRow);

        LinearLayout stRow = new LinearLayout(this);
        stRow.setOrientation(LinearLayout.HORIZONTAL);
        stRow.setGravity(Gravity.CENTER_VERTICAL);
        stateDot = new View(this);
        stateDot.setBackgroundResource(R.drawable.dot_off);
        stRow.addView(stateDot, new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8)));
        stateText = ui.textColor(getString(R.string.header_starting), 11.5f,
                Minimal.sub(this), false);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = ui.dp(6);
        stRow.addView(stateText, stlp);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = ui.dp(3);
        col.addView(stRow, srlp);
        row.addView(col, clp);
        col.setOnClickListener(v -> {
            try {
                showGatewayDialog();
            } catch (Throwable ignored) {
            }
        });

        // 明暗切换圆钮
        minThemeBtn = ui.textColor(Minimal.dark(this) ? "☀" : "☾", 19f,
                Minimal.sub(this), false);
        minThemeBtn.setGravity(Gravity.CENTER);
        minThemeBtn.setBackground(Minimal.pillStroke(ui, Minimal.card(this),
                Minimal.cardStroke(this)));
        minThemeBtn.setContentDescription(I18n.t("切换明暗"));
        minThemeBtn.setOnClickListener(v -> toggleMinimalTheme());
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
        row.addView(minThemeBtn, tlp);

        // 更多菜单圆钮
        TextView more = ui.textColor("⋮", 20f, Minimal.sub(this), true);
        more.setGravity(Gravity.CENTER);
        more.setBackground(Minimal.pillStroke(ui, Minimal.card(this),
                Minimal.cardStroke(this)));
        more.setContentDescription(I18n.t("更多菜单"));
        more.setOnClickListener(v -> showMenu());
        // 新手引导/新功能提示里「右上角菜单」的锚点也要指向它，否则是 null 会一直重试
        menuBtn = more;
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
        mlp.leftMargin = ui.dp(8);
        row.addView(more, mlp);

        wrap.addView(row);
        return wrap;
    }

    /** 极简模式里切换明暗：写主题模式并平滑重建。 */
    private void toggleMinimalTheme() {
        Prefs.setThemeMode(this, M3.dark(this) ? 2 : 1);
        ThemeSwitch.recreate(this);
    }

    /** 极简模式底栏：白色悬浮胶囊，选中项带淡青胶囊底（四 tab）。 */
    private View buildMinimalTabBar() {
        LinearLayout bar = new LinearLayout(this);
        tabBar = bar;
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(Minimal.pillStroke(ui, Minimal.navBg(this),
                Minimal.navStroke(this)));
        bar.setElevation(ui.dp(8));
        bar.setClipToOutline(false);
        bar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), v.getHeight() / 2f);
            }
        });
        int padH = ui.dp(8), padV = ui.dp(7);
        bar.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bar.setLayoutParams(blp);

        String[] names = {"概览", "路由", "用量", "请求"};
        String[] ruNames = {"Обзор", "Маршрут", "Расход", "Запросы"};
        boolean ruTabs = I18n.isRussian();
        int[] glyphs = {R.drawable.ic_layout_dashboard, R.drawable.ic_route,
                R.drawable.ic_chart_column, R.drawable.ic_terminal};
        tabViews.clear();
        tabGlyphs.clear();
        tabItems.clear();
        tabBadgeBoxes.clear();
        tabBadgeHalos.clear();
        tabBadgeDots.clear();
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, ui.dp(7), 0, ui.dp(7));

            ImageView glyph = new ImageView(this);
            glyph.setImageResource(glyphs[i]);
            glyph.setColorFilter(Minimal.sub(this));
            glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
            item.addView(glyph, new LinearLayout.LayoutParams(ui.dp(21), ui.dp(21)));

            TextView t = ui.textColor(ruTabs ? ruNames[i] : names[i], ruTabs ? 10f : 11f,
                    Minimal.sub(this), false);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            if (ruTabs) {
                t.setSingleLine(true);
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = ui.dp(3);
            item.addView(t, tlp);

            final LongPress300 longPress = new LongPress300(this, this::showMenu);
            item.setOnTouchListener(longPress);
            item.setOnClickListener(v -> {
                if (longPress.consumeIfFired()) {
                    return;
                }
                if (index == tab) {
                    currentPage().collapseAndScrollTop();
                    return;
                }
                selectTab(index, true);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(ui.dp(2), 0, ui.dp(2), 0);
            bar.addView(item, lp);
            tabViews.add(t);
            tabGlyphs.add(glyph);
            tabItems.add(item);
        }
        bar.setOnLongClickListener(v -> {
            showMenu();
            return true;
        });
        return tabBar;
    }

    /** 左上角头像资源：按当前页面背景亮度选择浅色奶白版或深色炭蓝版（与 M3 / Minimal 深色切换保持一致）。 */
    private int headerLogoRes() {
        int c = ui.pageBg();
        int lum = (((c >> 16) & 0xFF) * 299 + ((c >> 8) & 0xFF) * 587 + (c & 0xFF) * 114) / 1000;
        return lum < 128 ? R.drawable.ic_header_logo_dark : R.drawable.ic_launcher_legacy;
    }

    private View buildHeader() {
        // 三区顶栏组件（见 TopBarView）：左区头像+标题、中区胶囊（按优先级
        // 自动降级）、右区 ⋮ 固定。原来手写的横向 LinearLayout 没有可收缩项，
        // 胶囊一多/字体一大就把 ⋮ 挤出屏幕。
        TopBarView bar = new TopBarView(this);
        topBar = bar;
        // 俄语字长偏长：顶栏胶囊字号略小、左右内边距收紧，只在俄语界面生效。
        final boolean ruHeader = I18n.isRussian();
        final float pillSp = ruHeader ? 10.5f : Ui.SP_CAPTION;
        final int pillPadH = ruHeader ? 8 : 10;

        avatar = new ImageView(this);
        // 左上角品牌头像与桌面图标统一：浅底用奶白图标，深底自动换深炭蓝底萌鹊图标避免刺眼
        avatar.setImageResource(headerLogoRes());
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // 头像尺寸必须显式给：组件是按子项的 LayoutParams 量的，不给就退回
        // 「内容固有大小」，PNG 原图尺寸会把整条顶栏吃掉（实测头像变成一大坨）。
        avatar.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        // 无障碍：图标按钮要念得出来
        avatar.setContentDescription(I18n.t("喜鹊图标，长按可自定义顶栏"));
        // 34dp 的图标小于无障碍建议的 48dp：热区往外撑 7dp，视觉不变
        ui.expandTouch(avatar, 7);
        // 长按喜鹊图标：自定义顶栏显示哪些胶囊
        avatar.setClickable(true);
        avatar.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                TopBarSheet.show(NativeHome.this, ui);
                return true;
            }
        });

        TextView title = ui.textFixed("Magpie", 16f, M3.ON_SURFACE, true);
        stateDot = new View(this);
        stateDot.setBackgroundResource(R.drawable.dot_off);
        stateText = ui.textFixed(getString(R.string.header_starting), 11,
                M3.ON_SURFACE_VARIANT, false);
        bar.setLeading(avatar, title, stateDot, stateText, Prefs.topbarTitleOn(this), ui);

        gwPill = ui.textFixed(gatewayLabel(), pillSp, M3.ON_SURFACE_VARIANT, false);
        ui.pastelPill(gwPill, R.drawable.ic_gauge, Pastel.SKY);
        gwPill.setPadding(ui.dp(pillPadH), ui.dp(5), ui.dp(pillPadH), ui.dp(5));
        gwPill.setGravity(Gravity.CENTER);
        gwPill.setSingleLine(true);
        gwPill.setVisibility(android.view.View.VISIBLE);
        Motion.press(gwPill);
        gwPill.setOnClickListener(v -> showGatewayDialog());
        gwPill.setOnLongClickListener(v -> {
            openWebUi();
            return true;
        });
        // 胶囊是否显示 = 「网关地址」或「精简网关」任一开着。
        // 这两个位控制的是**同一个胶囊**：ADDR 决定文案用完整地址，COMPACT 决定
        // 文案用「网关」两个字。只判 ADDR 的话，用户切成精简后整个胶囊会消失
        // （用户实测「网关两个字都不显示了」）。
        if (Prefs.topbarOn(this, Prefs.TOP_ADDR)
                || Prefs.topbarOn(this, Prefs.TOP_COMPACT)) {
            bar.addPill(gwPill, TopBarView.Priority.HIGH, "网关");
        }

        // 中间的「插件」胶囊：和「局域网」同一套样式，点一下直接开网页的
        // 插件页（插件安装、登录、开关都在那里，原生做不完）。
        // 与「网关」胶囊同款：SURFACE 底 + OUTLINE_VARIANT 描边，三个按钮颜色一致
        pluginPill = ui.textFixed("插件", pillSp, M3.ON_SURFACE_VARIANT, false);
        ui.pastelPill(pluginPill, R.drawable.ic_plug, Pastel.VIOLET);
        pluginPill.setPadding(ui.dp(pillPadH), ui.dp(5), ui.dp(pillPadH), ui.dp(5));
        pluginPill.setGravity(Gravity.CENTER);
        Motion.press(pluginPill);
        pluginPill.setOnClickListener(v -> openWebView("plugins"));
        if (Prefs.topbarOn(this, Prefs.TOP_PLUGIN)) {
            bar.addPill(pluginPill, TopBarView.Priority.MEDIUM, null);
        }

        lanPill = ui.textFixed(dashboard ? "看板" : (Prefs.lan(this) ? "局域网" : "本机"),
                pillSp, M3.ON_SURFACE_VARIANT, false);
        ui.pastelPill(lanPill, R.drawable.ic_radio, Pastel.MINT);
        lanPill.setPadding(ui.dp(pillPadH), ui.dp(5), ui.dp(pillPadH), ui.dp(5));
        lanPill.setGravity(Gravity.CENTER);
        Motion.press(lanPill);
        lanPill.setOnClickListener(v -> showLanDialog());
        if (Prefs.topbarOn(this, Prefs.TOP_LAN)) {
            bar.addPill(lanPill, TopBarView.Priority.LOW, null);
        }

        // 「后台」胶囊（默认隐藏，用户可在长按图标里打开）
        // 文案只用两个字：顶栏四个胶囊并排，四个字会把「局域网」挤出去。
        // 配色和另外三个一致（pastelPill + 色相），不用旧的灰底灰字。
        if (Prefs.topbarOn(this, Prefs.TOP_CONSOLE)) {
            TextView consolePill = ui.textFixed("后台", pillSp,
                    M3.ON_SURFACE_VARIANT, false);
            ui.pastelPill(consolePill, R.drawable.ic_monitor_cog, Pastel.SAND);
            consolePill.setPadding(ui.dp(pillPadH), ui.dp(5), ui.dp(pillPadH), ui.dp(5));
            consolePill.setGravity(Gravity.CENTER);
            Motion.press(consolePill);
            consolePill.setOnClickListener(v -> openWebUi());
            bar.addPill(consolePill, TopBarView.Priority.LOWEST, null);
        }

        TextView menu = ui.textFixed("\u22EE", Ui.SP_SUBTITLE, M3.ON_SURFACE_VARIANT, true);
        menuBtn = menu;
        menu.setGravity(Gravity.CENTER);
        // 改用有界圆形涟漪：borderless 会把涟漪扩到 View 外，
        // 这个按钮又贴着屏幕右缘，结果是被切掉大半的灰色大圆。
        menu.setBackground(ui.iconButtonBg());
        menu.setContentDescription(I18n.t("更多菜单"));
        menu.setOnClickListener(v -> showMenu());
        // ⋮ 进右区：组件测量时最先预留，永不参与挤压
        menu.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        bar.setTrailing(menu);
        excludeFromGestures(menu);
        excludeFromGestures(bar);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** 返回用户选择的文案；临时精简由顶栏自行处理，不覆盖原文。 */
    private String gatewayLabel() {
        if (dashboard) {
            if (Prefs.topbarOn(this, Prefs.TOP_COMPACT)) {
                return "看板";
            }
            return dashboardHostPort();
        }
        if (Prefs.topbarOn(this, Prefs.TOP_COMPACT)) {
            return "网关";
        }
        return Prefs.browserHost(this) + ":" + GatewayService.gatewayPort(this);
    }

    private int selectableItemBackground() {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        return tv.resourceId;
    }

    /**
     * 悬浮胶囊底栏。
     *
     * <p>观感照酷安那条：整条是一颗横贯屏幕的胶囊，四周留空隙、透出下面的
     * 内容；四个 tab 平分宽度，选中的那颗带一块更亮的胶囊底。
     * 胶囊本身是一层半透明的亮色玻璃（{@link M3#SURFACE_BRIGHT} + alpha）。
     */
    /** 圆角白卡 + 选中图标凸起 Dock 底栏（非极简模式）。 */
    private View buildTabBar() {
        TabSwipeFrame wrap = new TabSwipeFrame(this);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        tabBar = wrap;

        // 底栏白卡：总容器 62dp = 上方透明空间 8dp（留给微凸起圆钮）+ 白卡 54dp。
        final float bodyH = 56f, bodyTop = 8f, corner = 24f;   // Muse：容器64=top8+白卡56；圆角24保留
        android.view.View bodyCard = new android.view.View(this);
        int surface = ui.col(M3.SURFACE_CONTAINER_LOWEST);   // 哑光白（天光主题 = FFFFFF）
        GradientDrawable bodyBg = new GradientDrawable();
        bodyBg.setColor(surface);
        bodyBg.setCornerRadius(ui.dp(corner));
        // 不加描边：1dp 描边在底沿会形成一条明显的硬横线。只靠柔和 elevation 阴影浮起。
        bodyCard.setBackground(bodyBg);
        bodyCard.setElevation(0f);   // 去掉投影（它就是底部的白色分界线来源）
        bodyCard.setClipToOutline(false);
        bodyCard.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(android.view.View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ui.dp(corner));
            }
        });
        FrameLayout.LayoutParams cblp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(bodyH));
        cblp.topMargin = ui.dp(bodyTop);
        wrap.addView(bodyCard, cblp);

        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        // bodyCard 带 elevation 画阴影，在 Android 里 Z 序高于 elevation=0 的兄弟 View，
        // 会把无 elevation 的 row（图标/文字）整层盖在白卡底下（1.8.494 空白底栏的原因）。
        // 把 row 提到更高 Z（12dp > 白卡 8dp），同时给它空 outline 不投自身阴影。
        row.setElevation(ui.dp(12));
        row.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(android.view.View v, android.graphics.Outline o) {
                o.setEmpty();
            }
        });
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(64));
        rlp.topMargin = 0;
        wrap.addView(row, rlp);

        String[] names = {"概览", "用量", "账号", "脱敏", "路由"};
        // 俄语：底部 1/5 宽度放不下长词，改用短标签（只影响 ru；其它语言仍用原 names）
        String[] ruNames = {"Обзор", "Расход", "Акк.", "Маски", "Маршрут"};
        boolean ruTabs = I18n.isRussian();
        int[] glyphs = {R.drawable.ic_layout_dashboard, R.drawable.ic_chart_column,
                R.drawable.ic_circle_user_round, R.drawable.ic_shield_check,
                R.drawable.ic_route};
        tabViews.clear();
        tabGlyphs.clear();
        tabItems.clear();
        tabBadgeBoxes.clear();
        tabBadgeHalos.clear();
        tabBadgeDots.clear();

        for (int i = 0; i < names.length; i++) {
            final int index = i;
            android.widget.FrameLayout item = new android.widget.FrameLayout(this);
            item.setClipChildren(false);
            item.setClipToPadding(false);

            android.widget.FrameLayout badgeBox = new android.widget.FrameLayout(this);

            android.view.View halo = new android.view.View(this);
            GradientDrawable haloBg = new GradientDrawable();
            haloBg.setShape(GradientDrawable.OVAL);
            haloBg.setColor(ui.pageBg());
            halo.setBackground(haloBg);

            android.view.View dot = new android.view.View(this);
            // 选中圆钮跟当前主题主色走（同色相渐变），和选中文字 ui.col(M3.PRIMARY) 一致；
            // 不再写死蓝色渐变，墨 / 仪器等绿色强调主题下才不打架。
            GradientDrawable dotBg = ui.softFill(ui.col(M3.PRIMARY), 999f);
            dotBg.setShape(GradientDrawable.OVAL);
            dot.setBackground(dotBg);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32));
            dlp.gravity = Gravity.CENTER;
            badgeBox.addView(halo, new FrameLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            badgeBox.addView(dot, dlp);

            android.widget.ImageView glyph = ui.icon(glyphs[i], M3.ON_SURFACE_VARIANT, 22);
            FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22));
            glp.gravity = Gravity.CENTER;
            badgeBox.addView(glyph, glp);

            FrameLayout.LayoutParams bblp = new FrameLayout.LayoutParams(ui.dp(40), ui.dp(40));
            bblp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            bblp.topMargin = ui.dp(8);   // 中心基准 y=28，加 translationY 后精确落位
            item.addView(badgeBox, bblp);

            TextView t = ui.textFixed(ruTabs ? ruNames[i] : names[i],
                    ruTabs ? 10f : Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, true);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            if (ruTabs) {
                t.setSingleLine(true);
            }
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = ui.dp(43);
            item.addView(t, tlp);

            final LongPress300 longPress = new LongPress300(this, this::showMenu);
            item.setOnTouchListener(longPress);
            item.setOnClickListener(v -> {
                if (longPress.consumeIfFired()) {
                    return;
                }
                if (index == tab) {
                    currentPage().collapseAndScrollTop();
                    return;
                }
                selectTab(index, true);
            });

            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            row.addView(item, ilp);
            tabViews.add(t);
            tabGlyphs.add(glyph);
            tabItems.add(item);
            tabBadgeBoxes.add(badgeBox);
            tabBadgeHalos.add(halo);
            tabBadgeDots.add(dot);
        }

        wrap.setOnLongClickListener(v -> {
            showMenu();
            return true;
        });
        return wrap;
    }

    // ------------------------------------------------------------------
    // tab
    // ------------------------------------------------------------------

    /** onCreate 时拿到的 savedState：页面是懒创建的，创建时再补恢复。 */
    private Bundle pendingPageState;

    NativePage currentPage() {
        if (pages[tab] == null) {
            pages[tab] = createPage(tab);
            // 懒创建的页面在这里补恢复它的选择（周期/筛选/模式）
            if (pendingPageState != null) {
                Bundle b = pendingPageState.getBundle("page" + tab);
                if (b != null) {
                    pages[tab].restorePageState(b);
                }
            }
        }
        return pages[tab];
    }

    private NativePage createPage(int which) {
        if (minimal) {
            switch (which) {
                case 1:
                    return new MinimalPageRoutes(this);
                case 2:
                    return new MinimalPageUsage(this);
                case 3:
                    return new MinimalPageRequests(this);
                default:
                    return new MinimalPageOverview(this);
            }
        }
        switch (which) {
            case TAB_USAGE:
                return new NativePageUsage(this);
            case TAB_ACCOUNTS:
                return new NativePageAccounts(this);
            case TAB_MASKING:
                return new NativePageMasking(this);
            case TAB_ROUTES:
                return new NativePageRoutes(this);
            default:
                return new NativePageOverview(this);
        }
    }

    /** 只刷新页签选中样式（不切页、不动页面）：selectTab 与滑动预览共用。 */
    private void applyTabSelectionVisuals(int sel, boolean animate) {
        // 设计稿：选中态用青色文字 + 青色图标，无胶囊背景，更克制
        // 每个 tab 一个固定色相（概览蓝 / 用量金 / 账号紫 / 脱敏绿 / 路由青）：
        // 选中＝饱和色 + 淡色胶囊底，未选中＝灰。靠色相形成肌肉记忆。
        for (int i = 0; i < tabViews.size(); i++) {
            boolean on = i == sel;
            if (minimal) {
                TextView t = tabViews.get(i);
                t.setTextColor(on ? Minimal.accent(this) : Minimal.sub(this));
                if (i < tabGlyphs.size()) {
                    tabGlyphs.get(i).setColorFilter(on
                            ? Minimal.accent(this) : Minimal.sub(this));
                    tabGlyphs.get(i).setAlpha(1f);
                }
                if (i < tabItems.size()) {
                    tabItems.get(i).setBackground(on
                            ? ui.round(Minimal.accentSoft(this), 999f) : null);
                }
                continue;
            }
            int activeColor = ui.col(M3.PRIMARY);
            TextView t = tabViews.get(i);
            t.setTextColor(on ? activeColor : ui.col(M3.ON_SURFACE_VARIANT));
            t.setTypeface(Ui.sansTypeface(on));
            android.widget.ImageView glyph = tabGlyphs.get(i);
            glyph.setAlpha(1f);
            glyph.setColorFilter(on ? ui.col(M3.ON_PRIMARY) : ui.col(M3.ON_SURFACE_VARIANT));

            // 选中：主题主色圆底 + 外圈 pageBg 切环显现，整枚徽章向上凸起
            android.view.View box = tabBadgeBoxes.get(i);
            android.view.View halo = tabBadgeHalos.get(i);
            android.view.View dot = tabBadgeDots.get(i);
            // 首次布局前直接落位，避免启动时圆钮飞一下
            boolean anim = animate && box.getWidth() > 0 && resumed;
            // 选中圆钮 32dp 中心落在 y=20dp（范围 y=4..36），微凸出白卡上沿(y=8)仅 4dp；
            // 外圈切环 40dp 范围 y=0..40 正好在容器内不越界。未选中图标中心 y=24dp。
            float boxTy = on ? -ui.dp(8) : -ui.dp(4);
            float scale = on ? 1f : 0f;
            float dotScale = on ? 1f : 0.45f;
            android.view.animation.Interpolator interp =
                    new android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f);
            box.animate().cancel();
            halo.animate().cancel();
            dot.animate().cancel();
            if (anim) {
                box.animate().translationY(boxTy).setDuration(280L).setInterpolator(interp).start();
                halo.animate().scaleX(scale).scaleY(scale).alpha(on ? 1f : 0f)
                        .setDuration(280L).setInterpolator(interp).start();
                dot.animate().scaleX(dotScale).scaleY(dotScale).alpha(on ? 1f : 0f)
                        .setDuration(280L).setInterpolator(interp).start();
            } else {
                box.setTranslationY(boxTy);
                halo.setScaleX(scale);
                halo.setScaleY(scale);
                halo.setAlpha(on ? 1f : 0f);
                dot.setScaleX(dotScale);
                dot.setScaleY(dotScale);
                dot.setAlpha(on ? 1f : 0f);
            }
        }
    }

    void selectTab(int which, boolean refresh) {
        final int oldTab = tab;
        tab = Math.max(0, Math.min(tabCount() - 1, which));
        applyTabSelectionVisuals(tab, true);
        // 上一个页如果挂着常驻轮询，先收掉，别在后台空转；
        // 当前这页在下面 currentPage() 之后**统一 attach 一次**即可，这里不要再
        // 给当前页 onAttach（否则会调两次，非幂等页面会重复注册/重复轮询）。
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) {
                continue;
            }
            if (i != tab) {
                pages[i].onDetach();
            }
        }

        NativePage p = currentPage();
        p.onAttach();
        // 底栏上滑隐藏 / 下滑出现：每个页面有自己的 ScrollView，切页时重挂
        bindTabBarAutoHide(p);
        // 保存旧页的滚动位置，恢复目标页的滚动位置。
        // 之前每次 selectTab 都 scrollTo(0,0)，对照信息时丢阅读位置。
        NativePage old = pages[oldTab];
        if (old != null && old.scroll != null) {
            tabScrollY[oldTab] = old.scroll.getScrollY();
        }
        pageHost.removeAllViews();
        pageHost.addView(p.view(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 恢复目标页的滚动位置（首次为 0）
        p.scroll.post(() -> p.scroll.scrollTo(0, tabScrollY[tab]));
        if (gatewayReady) {
            if (refresh) {
                p.refresh(false);
            }
        } else {
            p.showWaiting();
            if (!polling) {
                pollGateway();
            }
        }
    }

    // ------------------------------------------------------------------
    // 网关
    // ------------------------------------------------------------------

    private void startGateway() {
        try {
            Intent i = new Intent(this, GatewayService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
        } catch (Exception e) {
            Log.e(TAG, "网关服务起不来", e);
        }
    }

    /** 主动停掉网关探测循环：递增代际让在飞循环退出，并复位 polling。 */
    private void stopPolling() {
        pollGen++;
        polling = false;
    }

    private void pollGateway() {
        if (polling) {
            return;
        }
        polling = true;
        final int myGen = ++pollGen;
        if (dashboard) {
            // 看板模式：探测远端 magpie 是否可达（GET /api/state?last=1）
            bg(() -> {
                final String[] lastWhy = {""};
                for (int i = 0; i < 5; i++) {
                    if (myGen != pollGen || isDestroyed() || isFinishing()
                            || Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    MagpieApi.Result r = MagpieApi.get(this, "/api/state?last=1", 4000, 10000);
                    if (r != null && r.ok()) {
                        post(() -> {
                            if (myGen != pollGen) {
                                return;
                            }
                            polling = false;
                            pollFailCount = 0;
                            pollRetryAt = 0;
                            gatewayReady = true;
                            refreshHeader(true);
                            currentPage().refresh(true);
                        });
                        return;
                    }
                    if (r != null) {
                        lastWhy[0] = r.error != null && !r.error.isEmpty()
                                ? r.error : ("HTTP " + r.code);
                    }
                    GatewayService.sleep(3000);
                }
                post(() -> {
                    if (myGen != pollGen) {
                        return;
                    }
                    polling = false;
                    gatewayReady = false;
                    pollFailCount++;
                    long backoff = Math.min(60_000L, 3_000L * pollFailCount);
                    pollRetryAt = System.currentTimeMillis() + backoff;
                    refreshHeader(true);
                    currentPage().showDashboardOffline(lastWhy[0]);
                });
            });
            return;
        }
        bg(() -> {
            String host = Prefs.browserHost(this);
            int port = GatewayService.webPort(this);
            for (int i = 0; i < 200; i++) {
                // 被 pause/destroy 取消、代际被新一次取代、或线程被中断 → 立即退出，
                // 不再在后台空转（原先没这些检查，退后台仍每 ~50s 唤醒探测）。
                if (myGen != pollGen || isDestroyed() || isFinishing()
                        || Thread.currentThread().isInterrupted()) {
                    return;
                }
                if (GatewayService.portOpen(host, port)) {
                    post(() -> {
                        if (myGen != pollGen) {
                            return;   // 已失效：旧代回调不要改状态
                        }
                        polling = false;
                        pollFailCount = 0;
                        pollRetryAt = 0;
                        gatewayReady = true;
                        refreshHeader();
                        // 网关就绪后把壳里的局域网开关推给 magpie（幂等）
                        LanSync.pushIfNeeded(this);
                        currentPage().refresh(false); // 网关就绪走 TTL（30s 内不重复拉）
                        // 读一次内核汇率（/api/state 的 fx.rate），人民币显示换算用；读到后刷新当前页
                        bg(() -> {
                            try {
                                MagpieApi.Result sr = MagpieApi.stateLast(this);
                                if (sr != null && sr.ok()) {
                                    post(() -> {
                                        if (myGen == pollGen && !isDestroyed() && !isFinishing()) {
                                            currentPage().refresh(true);
                                        }
                                    });
                                }
                            } catch (Throwable ignored) {
                            }
                        });
                    });
                    return;
                }
                GatewayService.sleep(250);
            }
            post(() -> {
                if (myGen != pollGen) {
                    return;
                }
                polling = false;
                gatewayReady = false;
                // 失败退避：连续失败越多，下次允许重扫越晚，上限 60s。仅前台续扫。
                pollFailCount++;
                long backoff = Math.min(60_000L, 3_000L * pollFailCount);
                pollRetryAt = System.currentTimeMillis() + backoff;
                refreshHeader();
                // 一直没等到端口：页面上给「启动中」而不是「读不到」，
                // 因为这时候接口本来就还没起来，不是读失败。
                currentPage().showWaiting();
            });
        });
    }

    /**
     * 顶栏状态点、地址胶囊、局域网胶囊。
     *
     * <p>每 2 秒调一次，所以**值没变就别碰 View**：{@code setText} 会触发布局
     * 测量和重绘，两年下来是白白几百次无用的 measure/layout。
     *
     * @param force 忽略缓存强制刷一遍（onResume、改设置后要用）
     */
    void refreshHeader() {
        refreshHeader(false);
    }

    /**
     * 整块重建顶栏。
     *
     * <p>{@link #refreshHeader()} 只更新已有胶囊的文字，**不能增删胶囊**——
     * 「自定义顶栏」里勾选/取消的项，add/remove 只在 {@code buildHeader()} 里
     * 执行一次。所以切换显示项后必须走这个方法重建，而不是只刷文字。
     * 面板保持打开，用户点完就能看到顶栏实时变化。
     */
    void rebuildHeader() {
        if (headerSlot == null) {
            return;
        }
        headerSlot.removeAllViews();
        headerSlot.addView(minimal ? buildMinimalHeader() : buildHeader(),
                new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View conflictBanner = buildConflictBanner();
        if (conflictBanner != null) {
            headerSlot.addView(conflictBanner);
        }
        // 清掉缓存，让 refreshHeader 认为所有值都变了，强制刷一遍
        headerGw = null;
        headerLan = null;
        headerState = -1;
        refreshHeader(true);
    }

    /** 上次已反映到 header 的端口冲突值（0=无）：变了才重建 header 横幅。 */
    private int shownConflictPort = -1;

    private int headerState = -1;
    private String headerGw, headerLan;

    /**
     * 端口冲突横幅（header 下方常驻，可关）：端口被别的程序占用时提示，点「知道了」按端口记忆。
     * 无冲突 / 该端口已被「知道了」→ 返回 null。
     */
    private View buildConflictBanner() {
        int port = GatewayService.portConflict;
        if (port == 0 || port == Prefs.portConflictDismissedPort(this)) {
            return null;
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(ui.round(ui.col(M3.ERROR_CONTAINER), ui.dp(12)));
        int pad = ui.dp(12);
        card.setPadding(pad, ui.dp(8), pad, ui.dp(8));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(ui.dp(12), ui.dp(2), ui.dp(12), ui.dp(8));
        card.setLayoutParams(clp);

        String owner = GatewayService.portConflictOwner;
        String titleText;
        String bodyText;
        if (owner == null || owner.isEmpty()) {
            // 我们自己的残留（一般已被自动清理；到这里说明清理失败）或未知
            titleText = "⚠ 端口 " + port + " 被占用";
            bodyText = "上次运行的 magpie 进程还没退出。请点「重启网关」或重启手机。";
        } else {
            titleText = "⚠ 端口 " + port + " 被「" + owner + "」占用";
            bodyText = "请先关闭「" + owner + "」，或在设置里换一个端口。";
        }
        TextView title = ui.text(titleText, Ui.SP_BODY_LG, M3.ON_ERROR_CONTAINER, true);
        card.addView(title);
        TextView body = ui.text(bodyText, Ui.SP_CAPTION, M3.ON_ERROR_CONTAINER, false);
        body.setLineSpacing(ui.dp(2), 1f);
        body.setLayoutParams(ui.matchWrap(4));
        card.addView(body);

        TextView ok = ui.pill("知道了", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        ok.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        ok.setOnClickListener(v -> {
            Prefs.setPortConflictDismissedPort(NativeHome.this, port);
            rebuildHeader();
        });
        LinearLayout.LayoutParams olp = ui.wrap();
        olp.topMargin = ui.dp(8);
        olp.gravity = Gravity.END;
        card.addView(ok, olp);
        return card;
    }
    /** 顶栏槽位：切换「自定义顶栏」后整块重建，让胶囊实时增删。 */
    private LinearLayout headerSlot;

    private void refreshHeader(boolean force) {
        // 网关被快捷磁贴/设置页等外部路径停掉后，缓存的 gatewayReady 可能还是旧 true。
        // 以 GatewayService 的实时状态纠正（都不是活动态就清掉），别让顶栏/通知误报运行。
        if (!dashboard && gatewayReady
                && !GatewayService.isAlive() && !GatewayService.isReady()
                && !GatewayService.isStarting()) {
            gatewayReady = false;
        }
        if (minimal) {
            boolean alive = GatewayService.isAlive() || GatewayService.isReady() || gatewayReady;
            int state = gatewayReady ? 2 : alive ? 1 : 0;
            if (force || state != headerState) {
                headerState = state;
                if (stateDot != null) {
                    stateDot.setBackgroundResource(gatewayReady
                            ? R.drawable.dot_ok : R.drawable.dot_off);
                }
                if (stateText != null) {
                    stateText.setText(state == 2 ? R.string.header_running
                            : state == 1 ? R.string.header_starting
                            : R.string.header_stopped);
                }
            }
            if (state < 2 && !polling && resumed
                    && System.currentTimeMillis() >= pollRetryAt) {
                pollGateway();
            }
            if (alive && gatewayReady) {
                GatewayService.syncNotification(this, true);
            }
            int pc = GatewayService.portConflict;
            if (pc != shownConflictPort) {
                shownConflictPort = pc;
                if (headerSlot != null) {
                    rebuildHeader();
                }
            }
            if (pc != 0 && !Prefs.portConflictToastShown(this)) {
                Prefs.setPortConflictToastShown(this, true);
                toast("端口 " + pc + " 被其他程序占用，magpie 可能连不上");
            }
            return;
        }
        boolean alive = dashboard ? gatewayReady : (GatewayService.isAlive() || GatewayService.isReady() || gatewayReady);
        int state = gatewayReady ? 2 : alive ? 1 : 0;

        if (force || state != headerState) {
            headerState = state;
            stateDot.setBackgroundResource(gatewayReady
                    ? R.drawable.dot_ok : R.drawable.dot_off);
            if (dashboard) {
                stateText.setText(I18n.t(state == 2 ? "已连接" : state == 1 ? "连接中" : "未连接"));
            } else {
                stateText.setText(state == 2 ? R.string.header_running
                        : state == 1 ? R.string.header_starting
                        : R.string.header_stopped);
            }
        }
        // 网关没起：只有前台、且过了失败退避时间才续扫，避免退后台还被每 2s 拉起来。
        if (state < 2 && !polling && resumed
                && System.currentTimeMillis() >= pollRetryAt) {
            pollGateway();
        }

        String gwShow = gatewayLabel();
        if (force || !gwShow.equals(headerGw)) {
            headerGw = gwShow;
            topBar.setPillLabel(gwPill, gwShow);
        }
        String lan = dashboard ? "远程" : (Prefs.lan(this) ? "局域网" : "本机");
        if (force || !lan.equals(headerLan)) {
            headerLan = lan;
            topBar.setPillLabel(lanPill, lan);
        }

        // syncNotification 内部已按状态翻转去重（lastNotifAlive），
        // ticker 每 2 秒调它不会重发通知。
        if (!dashboard && alive && gatewayReady) {
            GatewayService.syncNotification(this, true);
        }

        // 端口冲突：ticker 每 2s 调一次，冲突值变了就重建 banner + 首次 Toast（只提示不改端口）
        int pc = dashboard ? 0 : GatewayService.portConflict;
        if (pc != shownConflictPort) {
            shownConflictPort = pc;
            if (headerSlot != null) {
                rebuildHeader();
            }
        }
        if (pc != 0 && !Prefs.portConflictToastShown(this)) {
            Prefs.setPortConflictToastShown(this, true);
            toast("端口 " + pc + " 被其他程序占用，magpie 可能连不上");
        }
    }

    /** 看板模式远端地址的 host:port 文案；解析失败就返回原地址。 */
    private String dashboardHostPort() {
        try {
            java.net.URI uri = java.net.URI.create(MagpieApi.base(this));
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return MagpieApi.base(this);
            }
            int port = uri.getPort();
            return host + (port > 0 ? ":" + port : "");
        } catch (Throwable ignored) {
            return Prefs.dashboardUrl(this);
        }
    }

    // ------------------------------------------------------------------
    // 菜单
    // ------------------------------------------------------------------

    /**
     * 顶栏 ⋮：外壳能做的事全在这儿。
     *
     * <p>不用 AlertDialog 的纯文字列表（那样就是一排字，没有边界），改成
     * 自己搭的底部面板：每个动作都是一张带圆角底、描边、涟漪的卡片，
     * 左边一个图标底块，右边标题 + 一行说明。分组标题是浅色小字。
     */
    private void showMenu() {
        MenuSheet.show(this, ui, this::runMenuAction);
    }

    /**
     * 卡片底：浅色主题用「比页面更亮」的近白底、不描边，靠明度差分层；
     * 深色主题反过来——页面已经很暗，卡片再亮就没有层次，所以保留一圈极淡描边。
     */
    /** 菜单动作表：和 {@link #showMenu()} 里的 titles 一一对应。 */
    /** 打开网页界面并落到「供应商」页（账号页的「添加供应商」按钮用）。 */
    void openProvidersPage() {
        openWebView("providers");
    }

    /** 打开壳内 WebView 网页登录（E2Sci / ChatExcel）。 */
    void openWebLogin(String url) {
        String provider = url != null && url.contains("chatexcel") ? "chatexcel" : "e2sci";
        startActivity(new Intent(this, WebLoginActivity.class)
                .putExtra(WebLoginActivity.EXTRA_URL, url)
                .putExtra(WebLoginActivity.EXTRA_PROVIDER, provider));
    }

    @Override
    public void chromeLoginMarvis() {
        PluginTools.promptMarvisCallback(this, ui, this::styleDialog);
    }

    @Override
    public void chromeLoginE2Sci() {
        openWebLogin(WebLoginActivity.URL_E2SCI);
    }

    @Override
    public void chromeLoginChatExcel() {
        openWebLogin(WebLoginActivity.URL_CHATEXCEL);
    }

    void runMenuAction(int group, int index, String title) {
        if (dashboard) {
            // 看板模式只读：放行查看/App 自身动作（控制后台/赞赏/外观/布局/网页链接/关于/引导/
            // 自定义菜单/检查 App 更新/更新设置）。这些不读写远端网关配置，不需要被只读拦住。
            boolean allow = (group == 0 && (index == 0 || index == 1 || index == 2 || index == 5))
                    || (group == 3 && index == 2)
                    || (group == 4 && (index == 0 || index == 1 || index == 3 || index == 4))
                    || (group == 5 && index == 0)
                    || (group == 6 && index == 0);
            if (!allow) {
                toast("该功能只操作本机，看板模式不可用");
                return;
            }
        }
        switch (group) {
            case 0: // 控制台：赞赏 / 控制后台 / 界面主题 / 错误诊断 / AI 排查端口
                switch (index) {
                    case 0:
                        showDonate();
                        break;
                    case 1:
                        openWebUi();
                        break;
                    case 2:
                        ThemeSheet.show(this, ui);
                        break;
                    case 3:
                        confirmAndDiagnose();
                        break;
                    case 5:
                        LayoutScaleSheet.show(this, ui);
                        break;
                    default:
                        showDiagPort();
                        break;
                }
                break;
            case 1: // 网关：重启 / 悬浮球 / 保活实验室 / 日志 / 复制地址
                switch (index) {
                    case 0:
                        GatewayService.restart(this);
                        gatewayReady = false;
                        toast("正在重启网关…");
                        pollGateway();
                        break;
                    case 1: // 悬浮球（独立入口）
                        FloatingBallSheet.show(this, ui);
                        break;
                    case 2: // 保活策略实验室（PowerLab 自己那页）
                        PowerLab.show(this, ui);
                        break;
                    case 3:
                        showLog();
                        break;
                    case 4:
                        copyGateway();
                        break;
                    case 5:
                        installAntigravityCli();
                        break;
                    case 6:
                        pinWebKey();
                        break;
                    case 7:
                        toggleHideRecents();
                        break;
                    case 8:
                        DeviceCompatSheet.show(this, ui);
                        break;
                    case 9:
                        TopBarSheet.show(this, ui);
                        break;
                    default:
                        KeepAliveCenter.show(this, ui, this::runMenuAction);
                        break;
                }
                break;
            case 2: // 插件：导入 / Chrome 登录子面板 / 文件管理器 / 存储分析
                switch (index) {
                    case 0:
                        PluginImportSheet.show(this, ui);
                        break;
                    case 1:
                        ChromeLoginSheet.show(this, ui);
                        break;
                    case 2:
                        FileManager.open(this, ui, FileManager.root(this));
                        break;
                    case 3:
                        CacheCleaner.show(this, ui);
                        break;
                    default:
                        CacheCleaner.show(this, ui);
                        break;
                }
                break;
            case 3: // 更新：检查内核 / 检查App / 更新设置
                switch (index) {
                    case 0:
                        if (GatewayService.isBundledBun(this)) {
                            toast("内置 bun 版内核随 App 更新，无需单独更新");
                            break;
                        }
                        startActivity(new Intent(this, UpdateActivity.class));
                        break;
                    case 1:
                        ShellUpdateFlow.checkNow(this, this::styleDialog);
                        break;
                    default:
                        startActivity(new Intent(this, UpdateSettingsActivity.class));
                        break;
                }
                break;
            case 9: // 后台保活中心
                KeepAliveCenter.show(this, ui, this::runMenuAction);
                break;
            case 10: // MCP 技能服务
                SkillMcpSheet.show(this, ui);
                break;
            case 12: // Cloudflare 隧道（命名隧道）
                startActivity(new Intent(this, TunnelActivity.class));
                break;
            case 8: // 运行条件（权限体检，仍可从被杀提示里进来）
                RunConditions.show(this, ui, this::runMenuAction);
                break;
            case 7: // 备份与恢复
                BackupCenter.show(this, ui, this::runMenuAction);
                break;
            case 6: // 自定义菜单（只在设置页出现）
                MenuCustomSheet.show(this, ui, this::runMenuAction);
                break;
            case 5: // 更新：0 = 查 App，1 = 查内核（拆开了，见 MenuAllSheet 注释）
                switch (index) {
                    case 0:
                        // 只查 App：走 ShellUpdateFlow（CDN 清单 → latest 重定向
                        // → 镜像 → API），失败会弹「上次成功检查」的提示
                        ShellUpdateFlow.checkNow(this, this::styleDialog);
                        break;
                    case 1:
                        // 只查内核：走 UpdateActivity（内核有自己的渠道和镜像设置）
                        if (GatewayService.isBundledBun(this)) {
                            toast("内置 bun 版内核随 App 更新，无需单独更新");
                            break;
                        }
                        startActivity(new Intent(this, UpdateActivity.class));
                        break;
                    default:
                        break;
                }
                break;
            default: // 其他：复制登录链接 / 浏览器 / 设置 / 关于
                switch (index) {
                    case 0:
                        copyWebLoginLink();
                        break;
                    case 1:
                        openInBrowser();
                        break;
                    case 2:
                        openSettings();
                        break;
                    case 3:
                        showAbout();
                        break;
                    default:
                        FeatureGuide.showManually(this);
                        break;
                }
                break;
        }
    }

    /** 菜单「安装 Antigravity CLI」：先确认（说明体积），再后台下载安装。 */
    private void installAntigravityCli() {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(I18n.t("安装 Antigravity CLI"))
                .setMessage(I18n.t("给 Antigravity 供应商装 CLI。将从官方源下载 android arm64 包：\n"
                        + "下载约 65MB，约 200MB 磁盘占用。\n"
                        + "装好后去供应商页点“重试”即可登录。\n\n现在开始？"))
                .setPositiveButton(I18n.t("开始安装"), (d, w) -> runAntigravityInstall())
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        styleDialog(dlg);
        dlg.show();
    }

    private void runAntigravityInstall() {
        // 和 App 里其它进度弹窗统一：自绘 + 横条 + 百分比（原来是系统
        // AlertDialog 只改一句文字，没有进度条）
        final BusyDialog busy = BusyDialog.show(this, this::styleDialog,
                "安装 Antigravity CLI", "正在下载安装…（约 65MB，请保持前台）", true);
        AntigravityCli.install(this, new AntigravityCli.Progress() {
            @Override
            public void onProgress(int percent) {
                busy.percent(percent);
            }

            @Override
            public void onDone(String version, String path, long size) {
                busy.dismiss();
                toast("已安装 Antigravity CLI " + version + "，去供应商页点“重试”登录");
            }

            @Override
            public void onError(String reason) {
                busy.dismiss();
                toast("安装失败：" + reason);
            }
        });
    }

    /**
     * 复制带 key 的网页登录链接。
     *
     * <p>为什么要有这条：magpie 网页对没带 key 的请求会回一张「magpie web」
     * 登录页，要你粘 MAGPIE_WEB_KEY。用户手上通常没有那串东西，就卡在登录页。
     * 而壳自己就知道 key（{@link GatewayService#webUrl} 拼的就是它）。
     *
     * <p><b>只复制本机回环这一条</b>：用户是在自己手机上复制、粘到本机浏览器，
     * 127.0.0.1 就够。绝不能把局域网地址用换行拼进去 —— 粘进地址栏后换行会
     * 污染 ?k= 参数，magpie 就报「this link's key is not this magpie web's」。
     */
    /** 看板模式远端网页地址（带 k）；本机模式返回本机地址。 */
    private String dashboardWebUrl() {
        if (!dashboard) {
            return GatewayService.webUrl(this);
        }
        String base = MagpieApi.base(this);
        String key = Prefs.dashboardKey(this);
        if (key == null || key.isEmpty()) {
            return base + "/";
        }
        return base + "/?k=" + Uri.encode(key);
    }

    private void copyWebLoginLink() {
        String link = dashboardWebUrl();
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("magpie", link));
        }
        toast(Prefs.lan(this)
                ? "已复制本机登录链接，粘到浏览器即可"
                : "已复制登录链接，粘到浏览器即可（带 key，不用再输）");
    }

    /** 复制「控制后台最后停留那页」的完整地址（含 k=）；没记录就提示先去逛一圈。 */
    private void copyLastWebUrl() {
        String url = Prefs.lastWebUrl(this);
        if (url == null || url.isEmpty()) {
            toast("还没有记录，先去控制后台逛一圈");
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("magpie", url));
        }
        toast("已复制上次网页地址");
    }

    /** 菜单「固定网关当前访问密钥（K值）」：确认后锁定当前 k，重启网关生效。 */
    private void pinWebKey() {
        final String k = Prefs.webKey(this);
        if (isWebKeyLockedSafe()) {
            AlertDialog dlg = new AlertDialog.Builder(this)
                    .setTitle(I18n.t("固定访问密钥"))
                    .setMessage(I18n.t("当前 K 值已固定为 " + k))
                    .setPositiveButton(I18n.t("知道了"), null)
                    .create();
            styleDialog(dlg);
            dlg.show();
            return;
        }
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(I18n.t("固定访问密钥"))
                .setMessage(I18n.t("将把当前 K 值固定为：\n" + k
                        + "\n\n之后重启网关/App 都不会变（清除 App 数据才会重置）。确定？"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (lockWebKeySafe()) {
                        GatewayService.restart(this);
                        toast("已固定，网关重启中…");
                    } else {
                        toast("固定失败：当前版本暂不支持");
                    }
                })
                .create();
        styleDialog(dlg);
        dlg.show();
    }

    /** 反射调 Prefs.isWebKeyLocked(Context)（core 新增；未到位时按未锁定处理）。 */
    private boolean isWebKeyLockedSafe() {
        return Prefs.isWebKeyLocked(this);
    }

    /** 反射调 Prefs.lockWebKey(Context)（core 新增；成功返回 true）。 */
    private boolean lockWebKeySafe() {
        Prefs.lockWebKey(this);
        return true;
    }

    /** 菜单「隐藏最近任务（防误删）」：AppTask.setExcludeFromRecents 立即生效，不重启不 finish。 */
    private void toggleHideRecents() {
        boolean newVal = !Prefs.hideFromRecents(this);
        Prefs.setHideFromRecents(this, newVal);
        applyHideFromRecents(this, newVal);
        toast(newVal ? "已隐藏，最近任务里看不到 magpie 了" : "已恢复显示在最近任务");
    }

    /** 通过 Intent 标志把当前 task 从系统「最近任务」排除/恢复（Activity 无 setExcludeFromRecents，这是标准可用的做法）。 */
    static void applyHideFromRecents(android.app.Activity act, boolean hide) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) act.getSystemService(
                    android.content.Context.ACTIVITY_SERVICE);
            if (am == null) {
                return;
            }
            java.util.List<android.app.ActivityManager.AppTask> tasks = am.getAppTasks();
            if (tasks == null) {
                return;
            }
            for (android.app.ActivityManager.AppTask t : tasks) {
                t.setExcludeFromRecents(hide);   // 立即生效：true=移出最近任务，false=恢复
            }
        } catch (Throwable ignored) {
        }
    }

    /** 用系统浏览器打开 magpie 网页（带 key，直接登进去）。 */
    private void openInBrowser() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(dashboardWebUrl())));
        } catch (Exception e) {
            toast("打不开浏览器：" + e.getMessage());
        }
    }

    /** 给 NativePage 系用的弹窗样式入口（同 {@link #styleDialog}）。 */
    void styleDialogPublic(android.app.AlertDialog dlg) {
        styleDialog(dlg);
    }

    private void styleDialog(AlertDialog dlg) {
        try {
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawable(ui.dialogBg());
            }
        } catch (Exception ignored) {
        }
        dlg.setOnShowListener(x -> {
            try {
                int titleId = dlg.getContext().getResources().getIdentifier(
                        "alertTitle", "id", "android");
                if (titleId > 0) {
                    TextView title = dlg.findViewById(titleId);
                    if (title != null) {
                        title.setTypeface(Ui.sansTypeface(true));
                        title.setTextColor(ui.col(M3.ON_SURFACE));
                    }
                }
                TextView msg = dlg.findViewById(android.R.id.message);
                if (msg != null) {
                    msg.setTypeface(Ui.sansTypeface(false));
                }
            } catch (Throwable ignored) {
            }
            // 主按钮实心主色；次按钮带圆角边框盒（不裸写文字）
            for (int id : new int[]{AlertDialog.BUTTON_POSITIVE,
                    AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE}) {
                android.widget.Button b = dlg.getButton(id);
                if (b != null) {
                    boolean primary = id == AlertDialog.BUTTON_POSITIVE;
                    b.setTextColor(ui.col(primary ? M3.ON_PRIMARY : M3.ON_SURFACE));
                    b.setBackground(primary
                            ? ui.round(ui.col(M3.PRIMARY), 14f)
                            : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f,
                                    ui.col(M3.OUTLINE_VARIANT), 1f));
                    b.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT,
                            primary ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
                    b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(14f));
                    b.setMinHeight(ui.dp(42));
                    b.setMinimumHeight(ui.dp(42));
                    b.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8));
                    b.setAllCaps(false);
                    android.view.ViewGroup.LayoutParams blp0 = b.getLayoutParams();
                    if (blp0 instanceof android.widget.LinearLayout.LayoutParams) {
                        android.widget.LinearLayout.LayoutParams blp =
                                (android.widget.LinearLayout.LayoutParams) blp0;
                        blp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                        blp.width = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
                        blp.setMargins(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(4));
                        b.setLayoutParams(blp);
                    }
                }
            }
            ui.fitDialogButtonPanel(dlg);
        });
    }

    private void openWebUi() {
        openWebView(null);
    }

    /**
     * 打开网页界面，并停在指定的那一页。
     *
     * <p>magpie 的网页是单页应用，页面靠 URL 的 hash 切换（`#view=plugins`）。
     * 传 {@code view} 就直接落到那一页，省得用户自己再点一遍。
     *
     * @param view 要落的页（"plugins" / "providers" / "usage" …），null 就是首页
     */
    /**
     * 给原生页用的网页入口。
     *
     * <p>私有版本带着 Intent 拼装和异常提示，页面那边不该重复一遍，
     * 所以留一个包级转发。
     */
    void openWebViewFor(String view) {
        openWebView(view);
    }

    private void openWebView(String view) {
        if (dashboard) {
            // 看板模式：远端网页后台交给系统浏览器打开（不启动本机 WebView / 网关）
            try {
                String u = dashboardWebUrl();
                if (view != null && !view.isEmpty()) {
                    String enc = java.net.URLEncoder.encode(
                            MainActivity.sanitizeView(view), "UTF-8");
                    u = u + (u.contains("?") ? "&" : "?") + "view=" + enc + "#view=" + enc;
                }
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Exception e) {
                toast("打不开网页界面：" + e.getMessage());
            }
            return;
        }
        // 「控制后台跳转浏览器」开关：打开后所有打开后台的操作都交给系统浏览器。
        // 存在的理由：旧版系统 WebView 渲染这个页面会排版错乱（底部按钮挤成
        // 一行、文字截断），而同一地址用浏览器打开正常；壳里改 WebView 设置
        // 实测无效，所以给用户一个逃生口。
        if (Prefs.backendInBrowser(this) && openConsoleInBrowser(view)) {
            return;
        }
        try {
            Intent i = new Intent(this, MainActivity.class);
            if (view != null && !view.isEmpty()) {
                i.putExtra(MainActivity.EXTRA_VIEW, view);
            }
            startActivity(i);
        } catch (Exception e) {
            toast("打不开网页界面：" + e.getMessage());
        }
    }

    /**
     * 用系统浏览器打开控制后台（带密钥、可落到指定页）。
     *
     * @return 成功交给浏览器返回 true；没有可用浏览器返回 false，调用方回退 App 内 WebView
     */
    private boolean openConsoleInBrowser(String view) {
        try {
            // withView 会拼成 ...?k=<key>&view=<v>#view=<v>，直接免登录并落到目标页；
            // 不要手工拼 #view=，漏掉 query 里的 view= 时页面路由不一定认
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse(MainActivity.withView(this, view)));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            // 没有浏览器 / 被禁用：不能让用户点了没反应，回退 App 内打开
            toast("没有可用浏览器，改为在 App 内打开：" + e.getMessage());
            return false;
        }
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void copyGateway() {
        String url;
        if (dashboard) {
            url = dashGatewayCopyUrl;
            if (url == null || url.isEmpty()) {
                toast("远端网关地址还没读到，稍后再试");
                return;
            }
        } else {
            url = "http://" + Prefs.browserHost(this) + ":"
                    + GatewayService.gatewayPort(this) + "/v1";
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("magpie", url));
        }
        toast("已复制 " + url);
    }

    /** 看板模式：从远端 /api/state 与 /api/caller-keys 读网关地址和局域网密钥，用于顶栏网关弹窗。 */
    private volatile String dashGatewayCopyUrl = "";

    /**
     * 点顶栏地址胶囊弹出的网关信息卡：本机地址 + 密钥掩码，
     * 三个按钮：复制密钥 / 关闭 / 复制网关。
     */
    private void showGatewayDialog() {
        if (dashboard) {
            new Thread(() -> {
                String err = null;
                String secret = "";
                String gwUrl = "";
                String base = MagpieApi.base(this);
                try {
                    String remoteHost = "";
                    int remotePort = 0;
                    try {
                        java.net.URI u = java.net.URI.create(base);
                        remoteHost = u.getHost() == null ? "" : u.getHost();
                        remotePort = u.getPort();
                    } catch (Throwable ignored) {
                    }
                    MagpieApi.Result st = MagpieApi.stateLast(this, 5000);
                    JSONObject s = st != null && st.ok() ? st.json() : null;
                    if (s == null) {
                        MagpieApi.Result full = MagpieApi.get(this, "/api/state", 6000, 10000);
                        s = full != null && full.ok() ? full.json() : null;
                    }
                    if (s == null) {
                        err = st != null && st.error != null && !st.error.isEmpty()
                                ? st.error : "读取远端网关信息失败";
                    } else {
                        JSONObject settings = s.optJSONObject("settings");
                        boolean lanOn = settings != null && settings.optBoolean("lan", false);
                        String lanKeyId = settings == null ? "" : settings.optString("lanKeyId", "");
                        String gw = s.optString("gateway", "");
                        int gwPort = 0;
                        try {
                            gwPort = java.net.URI.create(gw).getPort();
                        } catch (Throwable ignored) {
                        }
                        if (gwPort <= 0) {
                            gwPort = remotePort > 0 ? Math.max(1, remotePort - 5) : 3425;
                        }
                        if (!remoteHost.isEmpty()) {
                            gwUrl = "http://" + remoteHost + ":" + gwPort + "/v1";
                        }
                        if (lanOn) {
                            MagpieApi.Result ck = MagpieApi.get(this, "/api/caller-keys", 3000, 6000);
                            JSONArray arr = MagpieApi.callerKeys(ck);
                            if (arr != null) {
                                String keyId = "";
                                String masked = "";
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONObject k = arr.optJSONObject(i);
                                    if (k == null) {
                                        continue;
                                    }
                                    boolean def = (lanKeyId != null && !lanKeyId.isEmpty()
                                            && lanKeyId.equals(k.optString("id", "")))
                                            || k.optBoolean("lan", false);
                                    if (def && !k.optBoolean("off", false)) {
                                        keyId = k.optString("id", "");
                                        masked = k.optString("masked", "");
                                        break;
                                    }
                                }
                                if (!keyId.isEmpty()) {
                                    try {
                                        JSONObject body = new JSONObject();
                                        body.put("key", keyId);
                                        MagpieApi.Result cp = MagpieApi.post(this,
                                                "/api/caller-keys/copy-key", body.toString(), 8000);
                                        JSONObject cj = cp != null && cp.ok() ? cp.json() : null;
                                        String sec = cj == null ? "" : cj.optString("secret", "");
                                        if (!sec.isEmpty() && !sec.startsWith("sk-magpie-revoked-")) {
                                            secret = sec;
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                if (secret.isEmpty()) {
                                    secret = masked;
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final String fGw = gwUrl;
                final String fSec = secret;
                final String fErr = err;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (fGw.equals("")) {
                        toast(fErr == null || fErr.isEmpty() ? "读取远端网关信息失败" : fErr);
                        return;
                    }
                    dashGatewayCopyUrl = fGw;
                    buildGatewayDialog(fGw, fSec, true);
                });
            }, "dash-gateway-info").start();
            return;
        }
        final String url = "http://" + Prefs.browserHost(this) + ":"
                + GatewayService.gatewayPort(this) + "/v1";
        // 读局域网密钥是磁盘 IO：放后台读，回到主线程再弹窗（别在主线程读文件卡顿）。
        LanInfo.lanSecretAsync(this, secret -> buildGatewayDialog(url, secret, false));
    }

    private void buildGatewayDialog(String url, final String secret, boolean remote) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final boolean hasSecret = secret != null && !secret.isEmpty();
        final String fUrl = url;

        String[] secLabels;
        Runnable[] secActions;
        if (hasSecret) {
            secLabels = new String[]{"复制密钥", "关闭"};
            secActions = new Runnable[]{() -> {
                Clip.sensitive(this, "magpie", secret);
                toast("已复制完整密钥");
            }, null};
        } else {
            secLabels = new String[]{"复制本机调用", "关闭"};
            secActions = new Runnable[]{() -> {
                String example = "网关地址: " + fUrl + "\n"
                        + "Authorization: Bearer magpie  （Magpie 默认密钥：magpie）";
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("magpie", example));
                }
                toast("已复制地址和调用说明");
            }, null};
        }

        Dlg.show(this, ui, "网关信息", remote ? "远端网关地址与调用密钥" : "本机网关地址与调用密钥",
                body -> {
                    TextView l1 = ui.text("网关地址", 12f, M3.ON_SURFACE_VARIANT, true);
                    body.addView(l1);

                    body.addView(Dlg.monoBox(this, ui, fUrl, "复制", () -> {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("magpie", fUrl));
                        }
                        toast("已复制 " + fUrl);
                    }), ui.matchWrap(8));

                    TextView l2 = ui.text("局域网密钥（其它设备连过来用）",
                            12f, M3.ON_SURFACE_VARIANT, true);
                    body.addView(l2, ui.matchWrap(14));
                    if (hasSecret) {
                        body.addView(Dlg.monoBox(this, ui, LanInfo.mask(secret), "复制", () -> {
                            Clip.sensitive(this, "magpie", secret);
                            toast("已复制完整密钥");
                        }), ui.matchWrap(8));
                    } else {
                        TextView none = ui.text("还没有（局域网共享没开；开启后才会生成）",
                                12f, M3.ON_SURFACE_VARIANT, false);
                        body.addView(none, ui.matchWrap(8));
                    }

                    TextView tip = ui.text(remote
                                    ? "这是看板连接的远端 Magpie 网关；局域网密钥用于其它设备连远端。"
                                    : "本机调用不需要密钥（Authorization 填任意值，如 magpie）。",
                            11.5f, M3.ON_SURFACE_VARIANT, false);
                    tip.setLineSpacing(ui.dp(2), 1f);
                    body.addView(tip, ui.matchWrap(12));
                },
                "复制网关", this::copyGateway, secLabels, secActions);
    }

    /** 给 NativePage 系用的 toast 入口。 */
    void toastPublic(String s) {
        toast(s);
    }

    private void toast(String s) {
        I18n.toast(this, s, Toast.LENGTH_SHORT).show();
    }

    private void showLanDialog() {
        if (dashboard) {
            DashboardSheet.show(this, ui, this::runMenuAction);
            return;
        }
        // 网卡枚举 + 读密钥都是阻塞操作：都放后台，两块都回来后再回主线程拼弹窗。
        LanInfo.lanSecretAsync(this, secret ->
                LanInfo.localIpsAsync(ips -> buildLanDialog(ips, secret)));
    }

    private void buildLanDialog(List<String> ips, final String secret) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        final List<String> fIps = ips == null ? new java.util.ArrayList<>() : ips;
        final String firstUrl = "http://" + (fIps.isEmpty() ? "127.0.0.1" : fIps.get(0))
                + ":" + GatewayService.gatewayPort(this) + "/v1";
        final boolean hasSecret = secret != null && !secret.isEmpty();

        String[] secLabels = hasSecret
                ? new String[]{"复制密钥", "关闭"}
                : new String[]{"关闭"};
        Runnable[] secActions = hasSecret
                ? new Runnable[]{() -> {
                    Clip.sensitive(this, "magpie", secret);
                    toast("已复制完整密钥");
                }, null}
                : new Runnable[]{null};

        Dlg.show(this, ui, "局域网访问",
                Prefs.lan(this) ? "同一 Wi-Fi 下的设备用下面的地址和密钥连接"
                        : "当前局域网访问未开启，外部设备暂时连不上",
                body -> {
                    TextView l1 = ui.text("网关地址", 12f, M3.ON_SURFACE_VARIANT, true);
                    body.addView(l1);
                    if (fIps.isEmpty()) {
                        TextView none = ui.text("没找到局域网地址（请确认 Wi-Fi 已连接）",
                                12f, M3.ON_SURFACE_VARIANT, false);
                        body.addView(none, ui.matchWrap(8));
                    } else {
                        for (String ip : fIps) {
                            final String u = "http://" + ip + ":"
                                    + GatewayService.gatewayPort(this) + "/v1";
                            body.addView(Dlg.monoBox(this, ui, u, "复制", () -> {
                                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                if (cm != null) {
                                    cm.setPrimaryClip(ClipData.newPlainText("magpie", u));
                                }
                                toast("已复制 " + u);
                            }), ui.matchWrap(8));
                        }
                    }

                    TextView l2 = ui.text("密钥", 12f, M3.ON_SURFACE_VARIANT, true);
                    body.addView(l2, ui.matchWrap(14));
                    if (hasSecret) {
                        body.addView(Dlg.monoBox(this, ui, LanInfo.mask(secret), "复制", () -> {
                            Clip.sensitive(this, "magpie", secret);
                            toast("已复制完整密钥");
                        }), ui.matchWrap(8));
                    } else {
                        TextView none = ui.text("还没有（共享没开或密钥已停用）",
                                12f, M3.ON_SURFACE_VARIANT, false);
                        body.addView(none, ui.matchWrap(8));
                    }

                    if (!Prefs.lan(this)) {
                        TextView offTip = ui.text("局域网访问现在是关的，去设置里打开才能被别的设备连上。",
                                11.5f, M3.ON_SURFACE_VARIANT, false);
                        offTip.setLineSpacing(ui.dp(2), 1f);
                        body.addView(offTip, ui.matchWrap(12));
                    }
                },
                fIps.isEmpty() ? "复制本机地址" : "复制首选地址", () -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("magpie", firstUrl));
                    }
                    toast("已复制 " + firstUrl);
                }, secLabels, secActions);
    }

    private void showLog() {
        String log = GatewayService.lastLog(200);
        if (log == null || log.trim().isEmpty()) {
            log = "（还没有输出）";
        }
        ScrollView sc = new ScrollView(this);
        TextView t = new TextView(this);
        t.setText(I18n.t(log));
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(11.5f));
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        int p = ui.dp(16);
        t.setPadding(p, p, p, p);
        t.setTextIsSelectable(true);
        sc.addView(t);

        // 自建内容：日志 + 底部按钮行（四个动作，含「导出诊断包」）
        LinearLayout box = ui.column();
        LinearLayout head = ui.row();
        head.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(8));
        head.addView(ui.text("magpie 日志（最后 200 行）", Ui.SP_SUBTITLE, M3.ON_SURFACE, true), ui.weight(1));
        box.addView(head);
        LinearLayout scWrap = ui.column();
        int logH = Math.min(ui.dp(420),
                (int) (getResources().getDisplayMetrics().heightPixels * 0.52f));
        scWrap.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, logH));
        box.addView(scWrap);

        LinearLayout actions = ui.row();
        actions.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(12));
        TextView copy = ui.text("复制全部", Ui.SP_BODY_LG, M3.PRIMARY, true);
        copy.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", t.getText().toString()));
            }
            toast("已复制日志");
        });
        actions.addView(copy, ui.weight(1));

        TextView diag = ui.text("导出诊断包", Ui.SP_BODY_LG, M3.PRIMARY, true);
        diag.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        final android.app.Dialog[] dlgRef = new android.app.Dialog[1];
        diag.setOnClickListener(v -> {
            if (dlgRef[0] != null) {
                dlgRef[0].dismiss();   // 先关日志弹层，避免 Dialog 套 Dialog
            }
            confirmAndDiagnose();
        });
        actions.addView(diag, ui.weight(1));

        TextView report = ui.text("上报问题", Ui.SP_BODY_LG, M3.PRIMARY, true);
        report.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        report.setOnClickListener(v -> {
            if (dlgRef[0] != null) {
                dlgRef[0].dismiss();
            }
            ReportIssue.show(this, ui);
        });
        actions.addView(report, ui.weight(1));

        TextView close = ui.text("关闭", Ui.SP_BODY_LG, M3.PRIMARY, true);
        close.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        close.setOnClickListener(v -> {
            if (v.getTag() instanceof android.app.Dialog) {
                ((android.app.Dialog) v.getTag()).dismiss();
            }
        });
        actions.addView(close, ui.weight(1));
        box.addView(actions);

        android.app.Dialog dlg = new android.app.Dialog(this, R.style.Theme_Magpie_Sheet);
        dlgRef[0] = dlg;
        close.setTag(dlg);
        GradientDrawable bg = ui.round(ui.pageBg(), 28);
        bg.setCornerRadii(new float[]{
                ui.dp(28), ui.dp(28), ui.dp(28), ui.dp(28), 0, 0, 0, 0});
        box.setBackground(bg);
        dlg.setContentView(box);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.88f);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.min(maxH, getResources().getDisplayMetrics().heightPixels));
        }
        dlg.show();
    }

    // ==================================================================
    // 错误诊断（菜单 → 控制台 → 错误诊断）
    // ==================================================================

    /**
     * 赞赏作者：微信赞赏码 + 支付宝收款码，两张图纵向排列。
     *
     * <p>纯属自愿，不构成任何服务承诺。magpie 本体由 yetone 开发，
     * 本项目只是非官方 Android 移植。
     */
    private void showDonate() {
        // 实现搬到 DonateSheet：MainActivity（网页壳）也要用同一份，
        // 两处各写一遍迟早会分叉。
        DonateSheet.show(this, this::styleDialog);
    }


    /**
     * 先弹确认（耗时 + 隐私脱敏说明），确认后带百分比进度条收集，
     * 完成后弹三选项（取消 / 保存本地 / 发送至作者邮箱）。
     */
    /**
     * AI 排查端口：用法弹窗。
     *
     * <p>为什么做成弹窗而不是直接开端口：端口的 key 用户不知道的话
     * 外部也连不上，所以第一步永远是把「地址 + key」展示/复制给用户；
     * 顺手把用法写给不会用的人 —— 或者整条地址丢给 AI，让 AI 自己连。
     */
    /** 当前打开的诊断端口弹窗（重置密钥 / 切换执行通道后要重开）。 */
    private android.app.AlertDialog diagSheet;

    private void dismissDiagSheet() {
        try {
            if (diagSheet != null && diagSheet.isShowing()) {
                diagSheet.dismiss();
            }
        } catch (Throwable ignored) {
        }
        diagSheet = null;
    }

    private void showDiagPort() {
        DiagServer.ensure(this); // 没起就先起（内核活着的话）
        int port = DiagServer.runningPort();
        // 独立诊断密钥（和网页主密钥分开）+ 永远只在本机回环：
        // 这个端口有 /exec，不该跟着「允许局域网访问」暴露到 WiFi 上，
        // 也不该让主密钥泄漏等于手机被控制。
        String key = Prefs.diagKey(this);
        String host = "127.0.0.1";
        String base = port > 0
                ? "http://" + host + ":" + port
                : "http://127.0.0.1:" + DiagServer.PORT;
        String addr = base + "/pack?key=" + key;

        LinearLayout box = ui.column();
        int pad = ui.dp(18);
        box.setPadding(pad, ui.dp(8), pad, ui.dp(4));

        TextView t1 = ui.text("这是给 AI 软件看的现场端口：手机上的 AI 助手"
                        + "（或电脑上的 AI）连上来，就能自己读 magpie 的日志、"
                        + "崩溃记录、插件状态，不用你截图描述。",
                Ui.SP_BODY_LG, M3.ON_SURFACE, false);
        t1.setLineSpacing(ui.dp(2), 1f);
        t1.setLayoutParams(ui.matchWrap(8));
        box.addView(t1);

        TextView t2 = ui.text("会用的（AI 软件支持自定义地址）：", Ui.SP_BODY_LG,
                M3.ON_SURFACE, true);
        t2.setPadding(0, ui.dp(12), 0, ui.dp(2));
        box.addView(t2);

        TextView steps = ui.text("1. 在 AI 软件里让它「访问下面这个地址」\n"
                        + "2. 把地址发给它，AI 自己 curl 读取\n"
                        + "3. 然后 AI 会直接告诉你 magpie 哪里出了问题",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        steps.setLineSpacing(ui.dp(2), 1f);
        steps.setLayoutParams(ui.matchWrap(8));
        box.addView(steps);

        TextView t3 = ui.text("不会用的（最简单）：", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        t3.setPadding(0, ui.dp(12), 0, ui.dp(2));
        box.addView(t3);

        TextView t4 = ui.text("点下面的「复制地址」，把整条粘给 AI 软件对话里，"
                        + "加一句「帮我排查 magpie 的问题」就行。剩下的 AI 自己来。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t4.setLineSpacing(ui.dp(2), 1f);
        t4.setLayoutParams(ui.matchWrap(10));
        box.addView(t4);

        // 安全提示 + 两个管理按钮
        TextView warn = ui.text(
                "这条地址里带的是诊断专用密钥（和网页主密钥分开），"
                        + "只在本机回环可用，局域网上的设备连不上。"
                        + "发给 AI 软件没关系；但别把它贴到公开的地方。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        warn.setLineSpacing(ui.dp(2), 1f);
        warn.setLayoutParams(ui.matchWrap(10));
        box.addView(warn);

        LinearLayout mgr = ui.row();
        mgr.setLayoutParams(ui.matchWrap(10));
        LinearLayout rotate = ui.actionButton(0, "重置密钥", 1, true);
        rotate.setOnClickListener(v -> {
            Prefs.rotateDiagKey(this);
            DiagServer.ensure(this);   // 换 key 后重起一遍
            toast("诊断密钥已重置，旧地址立即失效");
            dismissDiagSheet();
            showDiagPort();
        });
        mgr.addView(rotate, ui.wrap());
        LinearLayout.LayoutParams mrp = ui.wrap();
        mrp.leftMargin = ui.dp(8);
        LinearLayout exec = ui.actionButton(0, Prefs.diagExecEnabled(this)
                ? "关闭执行通道" : "临时开启执行通道（10 分钟）", 1, true);
        exec.setOnClickListener(v -> {
            if (Prefs.diagExecEnabled(this)) {
                Prefs.disableDiagExec(this);
                toast("执行通道已关闭");
            } else {
                Prefs.enableDiagExec(this, 10);
                toast("执行通道已开启，10 分钟后自动关闭");
            }
            dismissDiagSheet();
            showDiagPort();
        });
        mgr.addView(exec, mrp);
        box.addView(mgr);

        // 地址卡片
        TextView addrBox = new TextView(this);
        addrBox.setText(I18n.t(addr));
        addrBox.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(11));
        addrBox.setTypeface(android.graphics.Typeface.MONOSPACE);
        addrBox.setTextColor(ui.col(M3.ON_SURFACE));
        GradientDrawable ab = ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12);
        addrBox.setBackground(ab);
        addrBox.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        addrBox.setTextIsSelectable(true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, ui.dp(12), 0, 0);
        box.addView(addrBox, alp);

        // 局域网提示
        if (Prefs.lan(this)) {
            TextView lan = ui.text("已开放局域网：同一 Wi-Fi 下的设备都能连这个端口"
                            + "（地址里的 key 就是密码，别发到公开群）。",
                    Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            lan.setPadding(0, ui.dp(8), 0, 0);
            box.addView(lan);
        }

        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t("AI 排查端口"))
                .setView(Ui.cappedScroll(this, box, 0.60f))
                .setPositiveButton(I18n.t("复制地址"), (d, w) -> {
                    ClipboardManager cm =
                            (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("magpie", addr));
                    }
                    toast("已复制，粘给 AI 软件就能开始排查");
                })
                .setNeutralButton(I18n.t("AI排查复制"), (d, w) -> {
                    // 一段现成的排查话术 + 排查链接：粘给 AI 后它自己知道该干嘛
                    String text = "我是 magpie（AI 网关）Android 版的用户，手机上开了一个诊断端口。"
                            + "请访问下面这个地址读取现场信息（日志、崩溃记录、插件状态），"
                            + "然后直接告诉我 magpie 有什么问题、怎么解决：\n" + addr;
                    ClipboardManager cm =
                            (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("magpie", text));
                    }
                    toast("已复制排查文案，直接粘给 AI 即可");
                })
                .setNegativeButton(I18n.t("关闭"), null)
                .setCancelable(true)
                .create();
        styleDialog(dlg);
        diagSheet = dlg;
        dlg.show();
    }

    /** 局域网里本机的 IPv4（开「允许局域网访问」时弹窗地址用它）。 */
    private String lanIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                java.util.Enumeration<java.net.InetAddress> addrs =
                        nis.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (!a.isLoopbackAddress() && a instanceof java.net.Inet4Address) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }

    private void confirmAndDiagnose() {
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(8));
        sc.addView(box);
        Ui.capScrollHeight(this, sc, 0.58f);

        box.addView(ui.banner(R.drawable.ic_stethoscope,
                "将收集一份完整的现场信息，用于定位问题。"));

        // 收集项：图标 + 文字，一行一条
        String[][] items = {
                {"ic_file_text", "网关日志、崩溃记录、进程与资源占用"},
                {"ic_package", "插件清单与每个插件的加载错误"},
                {"ic_database", "供应商/额度/路由组配置（不含密钥）"},
                {"ic_activity", "系统口径流量、VPN 状态、外部连接"},
                {"ic_folder", "数据目录结构与各文件大小"},
        };
        LinearLayout list = ui.settingCard();
        LinearLayout.LayoutParams llp = ui.matchWrap(10);
        list.setLayoutParams(llp);
        for (int i = 0; i < items.length; i++) {
            int res = getResources().getIdentifier(items[i][0], "drawable", getPackageName());
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, ui.dp(8), 0, ui.dp(8));
            if (res != 0) {
                row.addView(ui.icon(res, M3.ON_SURFACE_VARIANT, 16));
            }
            TextView t = ui.text(items[i][1], Ui.SP_BODY, M3.ON_SURFACE, false);
            t.setLineSpacing(ui.dp(1), 1f);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = ui.dp(12);
            row.addView(t, tlp);
            list.addView(row);
            if (i < items.length - 1) {
                list.addView(ui.thinDivider());
            }
        }
        box.addView(list);

        TextView note = ui.text("诊断可能耗时较久（几十秒）。包里的密钥、Token、"
                        + "密码、账号都会自动脱敏或打码，但其余信息仍是你的真实环境数据。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        note.setLineSpacing(ui.dp(2), 1f);
        note.setLayoutParams(ui.matchWrap(4));
        box.addView(note);

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t("错误诊断"))
                .setView(sc)
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("开始诊断"), (d, w) -> runDiagnose())
                .setCancelable(true)
                .create();
        styleDialog(dlg);
        dlg.show();
    }

    /** 带百分比进度条的诊断流程。 */
    private void runDiagnose() {
        // 顶栏自检：遍历「宽度 × 字号 × 胶囊数」组合，断言 ⋮ 始终落在组件内。
        // 规格要求至少在这里跑一遍（结果写 AppTrace，随诊断包一起带走）。
        try {
            // 必须主线程：View.measure/layout 不能在后台线程跑
            runOnUiThread(() -> {
                try {
                    TopBarView.selfCheck(NativeHome.this);
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
        // 自建对话框：标题 + 百分比大字 + 进度条 + 当前步骤
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t("正在诊断…"))
                .setNegativeButton(I18n.t("取消"), null)
                .setCancelable(false)
                .create();

        LinearLayout box = ui.column();
        int pad = ui.dp(20);
        box.setPadding(pad, ui.dp(8), pad, ui.dp(4));

        final TextView pct = ui.text("0%", Ui.SP_HERO, M3.PRIMARY, true);
        box.addView(pct);

        final ProgressBar pb = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        Ui.tintProgressBar(pb, ui.col(M3.PRIMARY));
        pb.setMax(100);
        pb.setProgress(0);
        pb.setProgressTintList(android.content.res.ColorStateList.valueOf(
                ui.col(M3.PRIMARY)));
        pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(
                ui.col(M3.SURFACE_CONTAINER_HIGHEST)));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8));
        plp.topMargin = ui.dp(8);
        box.addView(pb, plp);

        final TextView step = ui.text("准备中…", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        step.setLayoutParams(ui.matchWrap(10));
        box.addView(step);

        dlg.setView(box);
        styleDialog(dlg);
        dlg.show();

        // 取消标志：用户点取消就不再往下走
        final boolean[] canceled = {false};
        dlg.setOnDismissListener(d -> canceled[0] = true);

        bg(() -> {
            try {
                final DiagnosticsPack.DiagResult r = DiagnosticsPack.export(this,
                        (percent, what) -> post(() -> {
                            if (canceled[0]) {
                                return;
                            }
                            pct.setText(I18n.t(percent + "%"));
                            pb.setProgress(percent);
                            step.setText(I18n.t(what));
                        }));
                post(() -> {
                    if (canceled[0]) {
                        return;
                    }
                    dlg.dismiss();
                    showDiagDoneDialog(r);
                });
            } catch (Exception e) {
                final String why = e.getMessage() == null ? e.toString() : e.getMessage();
                post(() -> {
                    if (canceled[0]) {
                        return;
                    }
                    dlg.dismiss();
                    new android.app.AlertDialog.Builder(this)
                            .setTitle(I18n.t("诊断失败"))
                            .setMessage(I18n.t(why))
                            .setPositiveButton(I18n.t("知道了"), null)
                            .show();
                });
            }
        });
    }

    /**
     * 诊断包收集完后的三个选项。
     *
     * <p>保存本地：文件已在 Download（或应用目录），toast 提示位置。
     * 发送至作者邮箱：先确保文件已保存，再拉起系统邮箱
     * （ACTION_SENDTO mailto:，带主题不带附件——附件走邮箱 App 自带
     * 的添加流程；作者邮箱同时复制到剪贴板，用户粘一下就能发）。
     */
    private void showDiagDoneDialog(final DiagnosticsPack.DiagResult r) {
        final java.io.File f = r.file;
        // 完整路径直接显示（爸爸 2026-11-23 要求）：私有目录时用户能照着找
        String msg = f.getName() + "\n大小 " + NativeData.bytes(f.length())
                + "\n位置：" + r.location
                + "\n完整路径：\n" + r.absolutePath
                + "\n\n保存到本地，或发送给作者排查。"
                // 文件躺在公共下载目录里，任何人都能读；而且脱敏是按已知
                // 格式认的，不保证百分之百干净。发出去之前请自己扫一眼（S15）。
                + "\n\n提醒：这个包里是设备和运行信息，内含的密钥已自动脱敏，"
                + "但脱敏按已知格式识别，不能保证一条不漏。发给别人或贴到公开"
                + "地方之前，建议自己先打开扫一眼。";
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(I18n.t("诊断包已生成"))
                .setMessage(I18n.t(msg))
                .setPositiveButton(I18n.t("发送至作者邮箱"),
                        (d, w) -> sendDiagByEmail(f))
                .setNeutralButton(I18n.t("保存本地"),
                        (d, w) -> toast("已保存：" + r.location))
                .setNegativeButton(I18n.t("取消"), null)
                .create();
        styleDialog(dlg);
        dlg.show();
    }

    /**
     * 拉起系统邮箱：ACTION_SEND 直接带 zip 附件（FileProvider 授权），
     * 用户不用再手动添加。作者邮箱同时进剪贴板兜底。
     */
    private void sendDiagByEmail(final java.io.File f) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("magpie",
                    DiagnosticsPack.AUTHOR_EMAIL));
        }
        try {
            String ver = "?";
            try {
                ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception ignored) {
            }
            android.net.Uri stream = ApkFileProvider.shareUri(this, f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_EMAIL, new String[]{DiagnosticsPack.AUTHOR_EMAIL});
            i.putExtra(Intent.EXTRA_SUBJECT, "Magpie for Android " + ver + " 诊断反馈");
            i.putExtra(Intent.EXTRA_TEXT, "问题描述：\n\n\n（附件为错误诊断包，"
                    + "含日志/插件状态/流量归属等现场信息，密钥已脱敏）");
            i.putExtra(Intent.EXTRA_STREAM, stream);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, I18n.t("发送诊断包")));
        } catch (Exception e) {
            // 没有 zip 分享能力的邮箱：退化成 mailto 纯文字，附件手动
            try {
                String ver = "?";
                try {
                    ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                } catch (Exception ignored) {
                }
                Uri uri = Uri.parse("mailto:" + DiagnosticsPack.AUTHOR_EMAIL
                        + "?subject=" + java.net.URLEncoder.encode(
                                "Magpie for Android " + ver + " 诊断反馈", "UTF-8")
                        + "&body=" + java.net.URLEncoder.encode(
                                "问题描述：\n\n诊断包位置：" + f.getAbsolutePath(), "UTF-8"));
                startActivity(new Intent(Intent.ACTION_SENDTO, uri));
            } catch (Exception ignored) {
            }
            toast("邮箱不支持带附件，作者邮箱已复制：" + DiagnosticsPack.AUTHOR_EMAIL
                    + "\n诊断包位置：" + f.getAbsolutePath());
        }
    }

    private void ignoreBattery() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                toast("系统没有这个设置页");
            }
        }
    }

    private void showAbout() {
        String ver = "?";
        int code = 0;
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            ver = pi.versionName == null ? "?" : pi.versionName;
            code = pi.versionCode;
        } catch (Exception ignored) {
        }
        final String verLine = "Magpie for Android " + ver
                + " (code " + code + ")"
                + (GatewayService.isBundledBun(this) ? " bun版" : "");

        PopDialogs.centerCard(this, ui, "关于", null, null, "知道了",
                new PopDialogs.Body() {
                    @Override
                    public void build(LinearLayout into) {
                        LinearLayout box = ui.column();

                        TextView verView = ui.mono(verLine, 12, M3.ON_SURFACE_VARIANT);
                        verView.setLayoutParams(ui.matchWrap(2));
                        box.addView(verView);

                        box.addView(linkRow("软件开源", "github.com/yqing004-boop/magpie-android",
                                "https://github.com/yqing004-boop/magpie-android"));
                        box.addView(linkRow("APK 移植制作者", "酷安 @图图没耳朵",
                                "https://www.coolapk.com/u/1642567"));
                        box.addView(linkRow("交流群", "QQ 群：magpie手机移植版（1053848850）",
                                DiagnosticsPack.QQ_GROUP_URL));

                        TextView lic = ui.text("magpie 核心：Copyright © 2026 yetone · MIT License",
                                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
                        lic.setLayoutParams(ui.matchWrap(14));
                        box.addView(lic);

                        TextView note = ui.text("非官方移植，与 yetone 无关。\n"
                                        + "四页界面由软件直接调本机 magpie 的 HTTP 接口绘制；"
                                        + "插件安装、隐私脱敏、同步备份等深度功能在「⋮ → 打开控制后台」的网页里。\n"
                                        + "所有数据都来自本机 127.0.0.1，不出手机。",
                                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
                        note.setLayoutParams(ui.matchWrap(8));
                        note.setLineSpacing(ui.dp(2), 1f);
                        box.addView(note);

                        final ScrollView sc = new ScrollView(NativeHome.this);
                        sc.setVerticalScrollBarEnabled(false);
                        sc.addView(box, new android.widget.ScrollView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                        final int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
                        sc.getViewTreeObserver().addOnGlobalLayoutListener(
                                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                                    boolean capped;
                                    @Override
                                    public void onGlobalLayout() {
                                        if (capped) {
                                            return;
                                        }
                                        if (sc.getHeight() > maxH) {
                                            capped = true;
                                            ViewGroup.LayoutParams lp = sc.getLayoutParams();
                                            lp.height = maxH;
                                            sc.setLayoutParams(lp);
                                        }
                                    }
                                });
                        into.addView(sc, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                }, null);
    }

    /** 关于里的一行：左边标签，下面一行可点的地址。 */
    private View linkRow(String label, String shown, final String url) {
        LinearLayout row = ui.column();
        row.setLayoutParams(ui.matchWrap(10));

        TextView l = ui.text(label, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        row.addView(l);

        TextView a = ui.text(shown, Ui.SP_BODY_LG, M3.PRIMARY, true);
        a.setPadding(0, ui.dp(2), 0, 0);
        a.setBackgroundResource(selectableItemBackground());
        a.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                // 没浏览器就退回复制，总不能点了没反应
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("magpie", url));
                }
                toast("已复制 " + url);
            }
        });
        row.addView(a);
        return row;
    }

    // ------------------------------------------------------------------
    // 外观
    // ------------------------------------------------------------------

    /**
     * 真沉浸：状态栏和底部导航条都透明，页面铺满整个屏幕。
     *
     * <p>关键是三个 flag 缺一不可：
     * <ul>
     *   <li>{@code LAYOUT_STABLE} —— 布局不随后续系统栏变化跳动</li>
     *   <li>{@code LAYOUT_FULLSCREEN} —— 内容铺到状态栏下面</li>
     *   <li>{@code LAYOUT_HIDE_NAVIGATION} —— <b>内容铺到导航条下面</b>；
     *       少了这一条，底部会留一条系统栏高度的空白，就是那条「白边」</li>
     * </ul>
     * 再配 {@code LIGHT_*} 让系统栏图标在浅色背景上变深。
     */
    private void setupImmersive() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ 显式关掉导航条的对比度遮罩，不然系统会在
            // 透明导航条底下垫一层半透明的深色/白色，白边就是这么来的
            w.setNavigationBarContrastEnforced(false);
            w.setStatusBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // 手势导航条（小白条）模式下也让内容铺到它下面
            w.getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        int surface = ui.col(M3.SURFACE);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        boolean light = minimal ? !Minimal.dark(this) : !MainActivity.darkColor(surface);
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(flags);
        // Android 11+ 还有一层「系统栏插件不出让空间」的开关，手势导航条下
        // 只靠 flag 有时仍会留缝；显式声明内容自己铺到系统栏后面。
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }

        // 顶部让出状态栏；底部**不让** —— 内容一路铺到屏幕最底边，
        // 导航条透明浮在上面，这才是沉浸。底栏自己会抬到导航条之上。
        int sb = barHeight("status_bar_height");
        navHeight = barHeight("navigation_bar_height");
        sNavHeight = navHeight;
        View content = ((ViewGroup) findViewById(android.R.id.content)).getChildAt(0);
        if (content != null) {
            content.setPadding(0, sb, 0, 0);
        }
    }

    private int barHeight(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : ui.dp(24);
    }

    private void excludeFromGestures(View v) {
        if (Build.VERSION.SDK_INT < 29) {
            return;
        }
        v.post(() -> {
            List<android.graphics.Rect> rects = new ArrayList<>(1);
            rects.add(new android.graphics.Rect(0, 0, v.getWidth(), v.getHeight()));
            v.setSystemGestureExclusionRects(rects);
        });
    }
}
