package com.magpie.android;

import android.view.View;
import android.graphics.drawable.GradientDrawable;
import android.view.animation.AnimationUtils;
import android.widget.ProgressBar;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 一页 tab 的公共骨架：一个竖着滚的容器 + 「正在读取 / 读不到」的兜底。
 *
 * <p>刷新的节奏固定：主线程开个圈 → 后台线程取 JSON → 回主线程重画。
 * 后台失败一律走 {@link #failed}，页面上给出原因和「重试」，而不是白屏 ——
 * magpie 的内部接口改字段时，这是唯一能保证 App 不崩的地方。
 */
abstract class NativePage {

    final NativeHome host;
    final Ui ui;
    final PullToRefresh layout;
    final ScrollView scroll;
    final LinearLayout content;

    private final TextView refreshHint;

    volatile boolean loading;
    /** 是否已绘制过真实内容（首绘后置 true，缓存优先只用于首绘）。 */
    protected boolean painted = false;
    /** 缓存态「缓存 · 更新中…」提示，网络失败/超时后要撤掉。 */
    protected TextView cacheHint;
    private boolean pendingForceRefresh = false;
    /** 后台真正在跑着的加载：onDetach 不清它，避免快速回挂时并发第二份 load。 */
    private volatile boolean inFlight;
    long lastLoadAt;

    /** 页面上现在挂的是「网关正在启动」而不是内容，刷 spinner 没意义。 */
    private boolean waiting;

    /** 已经为了「magpie 还在读」重取了几次。 */
    private int rechecks;

    /** 挂起还没跑的重试，页面被换掉时要撤掉，否则它会在后台一直请求。 */
    private Runnable pendingRecheck;

    /** 页面还挂在这个 tab 上吗；false 时不再排新的重试。 */
    private boolean attached = true;

    /** 页面现在是否挂在当前 tab 上（子页面用它决定要不要起常驻轮询）。 */
    boolean isAttached() {
        return attached;
    }

    NativePage(NativeHome host) {
        this.host = host;
        this.ui = host.ui;

        scroll = new ScrollView(host);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);

        content = new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        // 底部留白 = 悬浮胶囊的高度 + 一点余量：内容铺到屏幕底边（胶囊
        // 下面才有东西透出来），同时最后一张卡能滚到胶囊上方不被挡住。
        content.setPadding(0, ui.dp(4), 0,
                NativeHome.bottomInset(ui) + ui.dp(16));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshHint = ui.text("", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        refreshHint.setGravity(android.view.Gravity.CENTER);
        refreshHint.setPadding(0, ui.dp(2), 0, ui.dp(8));

        // 下拉刷新：滚到顶再往下拽就重读这一页（60 秒内节流，只转动画）
        layout = new PullToRefresh(host, scroll, ui);
        layout.setOnRefresh(() -> pullRefresh());
    }

    View view() {
        return layout;
    }

    /** 页面的标题名（给下拉刷新提示用）。 */
    abstract String name();

    /** 后台线程里做网络请求，拿到数据后自己 post 回主线程画。 */
    abstract void load();

    /**
     * 页面被换掉 / App 退到后台时收尾：撤掉挂起的额度重试，并标记为分离。
     *
     * <p>子类可以覆盖，但**必须先调 super**——否则 {@link #recheckLater()}
     * 排下的那几次「额度还在读，再问一次」会一直在后台打接口。
     */
    void onDetach() {
        attached = false;
        clearPendingRecheck();
        // 注意：这里只清 loading（让下拉圈收掉），但**不清 inFlight** ——
        // onDetach 时后台 load() 可能还在跑，清掉它会让快速回挂时又起一份
        // load（并发两份、数据错乱）。让在飞的 load 走自己的 done()/failed()
        // 收尾即可（所有 load 路径都会调 done）。
        loading = false;
        if (layout != null) {
            layout.finishRefresh();
        }
    }

    /**
     * 把这一页的用户选择（周期、筛选、模式…）存进 bundle。
     *
     * <p>为什么需要：原来 NativeHome.onSaveInstanceState 只存了 tab，
     * 切主题 recreate 或者进程被杀恢复之后，周期/筛选全部回到默认值，
     * 用户得重新选一遍。子页按自己的字段覆盖即可。
     */
    void savePageState(android.os.Bundle out) {
        // 默认什么都不存
    }

    /** 从 bundle 恢复用户选择（与 savePageState 对应）。 */
    void restorePageState(android.os.Bundle in) {
        // 默认什么都不恢复
    }

    /** 重新挂上（切回这个 tab 时由 {@link NativeHome#selectTab} 调）。 */
    void onAttach() {
        attached = true;
        // 切回本 tab 时补一次（内容可能是上次挂的，标记过就不会重复）
        ui.autoPressScale(content);
    }

    /**
     * 再点一次当前 tab 时调：收起本页展开的卡片并回到顶部。
     *
     * <p>默认只回顶部；账号页覆盖它，把展开的供应商/账号卡片全部收起。
     */
    void collapseAndScrollTop() {
        scroll.post(() -> scroll.smoothScrollTo(0, 0));
    }

    /**
     * 清空内容层并重建，**但保持滚动位置**。
     *
     * <p>直接 `removeAllViews()` 会让内容高度瞬间归零，ScrollView 就把
     * scrollY 收成 0；新内容填好后再滚不回原位。表现出来就是「自动刷新时
     * 页面突然往下跳一下」，跟手动下拉刷新一样。
     *
     * <p>做法：先记下 scrollY，重建完在下一帧恢复。
     *
     * @param rebuild 真正重建内容的动作（里面自己 addView）
     */
    void rebuildKeepingScroll(final Runnable rebuild) {
        final int y = scroll.getScrollY();
        rebuild.run();
        // 内容重建后统一补一次按压反馈：全项目 224 处 setOnClickListener，
        // 靠人工包一层只覆盖到 47 处，剩下的点下去像点在图片上。
        // 在树层面兜底，新页面、新按钮都自动获得。
        ui.autoPressScale(content);
        if (y > 0) {
            // 布局还没完成时 scrollTo 会被夹到 0，等一帧再滚
            scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    /**
     * 重画的目标容器。
     *
     * <p>默认就是整页 {@link #content}；固定表头的页面（比如用量页的周期条）
     * 覆盖成自己的内容层，这样「正在读取 / 读不到」只会换掉下面那块，表头还在。
     */
    LinearLayout renderTarget() {
        return content;
    }

    // ------------------------------------------------------------------
    // 刷新
    // ------------------------------------------------------------------

    void refresh(boolean force) {
        if (loading || inFlight) {
            // 正在加载时来的 force 刷新不要直接丢掉 —— 写操作（启停账号、
            // 签到、刷额度、改模型）之后立刻 refresh(true)，如果正好撞上
            // 一轮加载，这次刷新就没了，用户看到的是操作前的旧快照，
            // 表现为「点了停用又变回启用」「签到完按钮还是『签到』」。
            // 记下标记，本轮 done() 里补跑一次。
            if (force) {
                pendingForceRefresh = true;
            }
            return;
        }
        if (!force && System.currentTimeMillis() - lastLoadAt < 30000) {
            return;
        }
        loading = true;
        inFlight = true;
        lastLoadAt = System.currentTimeMillis();
        host.post(() -> {
            // 空页面直接上「正在读取」大字，不要再叠一条小提示；
            // 等待网关启动时也不叠
            if (renderTarget().getChildCount() == 0) {
                showLoading();
            } else if (!waiting) {
                headerSpinner(true);
            }
        });
        host.bg(() -> {
            try {
                load();
            } catch (Throwable t) {
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                host.post(() -> {
                    inFlight = false;
                    loading = false;
                    headerSpinner(false);
                    failed("读取失败：" + msg);
                    // 异常分支也必须收掉下拉圈：否则 PullToRefresh 的
                    // refreshing 一直是 true，后续下拉全被拒，看着像卡死。
                    if (layout != null) {
                        layout.finishRefresh();
                    }
                });
            }
        });
    }

    /**
     * 下拉刷新专用：60 秒内重复下拉只转动画、不真正重新拉数据。
     *
     * <p>为什么单独一个方法：{@code refresh(true)} 还被切周期、重试、账号
     * 刷新这些按钮用，那些必须真正刷新。只有下拉这个入口要节流。
     */
    void pullRefresh() {
        if (loading) {
            layout.finishRefresh();
            return;
        }
        if (System.currentTimeMillis() - lastLoadAt < 60_000) {
            // 只转一下动画表示收到了，不发请求
            headerSpinner(true);
            host.postDelayed(() -> {
                headerSpinner(false);
                if (layout != null) {
                    layout.finishRefresh();
                }
            }, 600);
            return;
        }
        refresh(true);
    }

    /** 撤掉「缓存 · 更新中…」提示（网络失败/超时、转而显示缓存时调用）。 */
    protected void clearCacheHint() {
        if (cacheHint != null) {
            android.view.ViewParent p = cacheHint.getParent();
            if (p instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) p).removeView(cacheHint);
            }
            cacheHint = null;
        }
    }

    /** 后台任务收尾：一定要调用，否则页面会一直卡在加载态。 */
    void done() {
        host.post(() -> {
            inFlight = false;
            loading = false;
            painted = true;
            headerSpinner(false);
            if (layout != null) {
                layout.finishRefresh();
            }
            if (pendingForceRefresh) {
                pendingForceRefresh = false;
                host.post(() -> refresh(true));
            }
        });
    }

    /** 回前台/从网页返回时强刷：正在加载就记下，加载完(done)立刻再刷一次。 */
    void forceRefreshOnReturn() {
        if (loading || inFlight) {
            pendingForceRefresh = true;
            return;
        }
        refresh(true);
    }

    /**
     * magpie 说「额度还在读」时，过一会儿自己再问一次。
     *
     * <p>供应商额度是异步读的：第一次请求秒回一份旧卡，同时回一个
     * {@code X-Magpie-Reading: 1}，网页看到这个头就隔一会儿再问。这里一样，
     * 但只重提三次，不追着网关打。
     */
    void recheckLater() {
        if (rechecks >= 5 || !attached) {
            return;
        }
        rechecks++;
        // 先取消上一份：原来直接覆盖字段，旧 Runnable 还挂在 handler 上，
        // 切页/后台之后会继续打接口，越积越多。
        if (pendingRecheck != null) {
            host.cancel(pendingRecheck);
            pendingRecheck = null;
        }
        final Runnable task = () -> {
            pendingRecheck = null;
            if (attached) {
                refresh(true);
            }
        };
        pendingRecheck = task;
        host.postDelayed(task, 3000L * rechecks);
    }

    /** 统一清理待执行的 recheck（done/failed/detach 都用它）。 */
    private void clearPendingRecheck() {
        if (pendingRecheck != null) {
            host.cancel(pendingRecheck);
            pendingRecheck = null;
        }
    }

    /** 一次真正的刷新后，重提计数清零。 */
    void rechecksDone() {
        rechecks = 0;
    }

    private void headerSpinner(boolean on) {
        // 爸爸 2026-11-24 定：读取过程不给用户看任何指示——下拉刷新有它自己的
        // 转圈（PullToRefresh 自带），页面内不再叠「正在读取」浮条。
        // 空方法占位：保留调用点，将来要恢复往这里加。
    }

    /** 顶部读取条：转圈 + 文字，浮在页面内容上方，不被内容重建清掉。惰性建（要用 host）。 */
    private LinearLayout spinnerBar;
    private android.view.animation.Animation spinnerAnim;
    private android.widget.ProgressBar spinnerView;

    private void ensureSpinner() {
        if (spinnerBar != null) {
            return;
        }
        spinnerView = new android.widget.ProgressBar(host);
        spinnerBar = makeSpinnerBar();
        spinnerAnim = makeSpinnerAnim();
        spinnerView.setAnimation(spinnerAnim);
    }

    private LinearLayout makeSpinnerBar() {
        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER);
        bar.setVisibility(android.view.View.GONE);
        // 不要灰色挡条：就一个转圈 + 文字，浮在页面顶部
        int pad = ui.dp(8);
        bar.setPadding(pad, ui.dp(4), pad, ui.dp(4));
        spinnerView.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        bar.addView(spinnerView);
        refreshHint.setPadding(ui.dp(8), 0, 0, 0);
        bar.addView(refreshHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return bar;
    }

    private android.view.animation.Animation makeSpinnerAnim() {
        android.view.animation.RotateAnimation a = new android.view.animation.RotateAnimation(
                0, 360, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
                android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f);
        a.setDuration(900);
        a.setRepeatCount(android.view.animation.Animation.INFINITE);
        a.setInterpolator(host, android.R.anim.linear_interpolator);
        return a;
    }

    // ------------------------------------------------------------------
    // 三种兜底状态
    // ------------------------------------------------------------------

    void showLoading() {
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = false;
        target.removeAllViews();
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(24), ui.dp(60), ui.dp(24), ui.dp(24));
        TextView t = ui.text("正在读取 magpie…", Ui.SP_BODY_LG, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(android.view.Gravity.CENTER);
        box.addView(t);
        target.addView(box);
    }

    /** 网关还没起来时的等待态，跟「读不到」区分开。 */
    void showWaiting() {
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = true;
        headerSpinner(false);
        target.removeAllViews();
        if (Prefs.dashboardActive(host)) {
            showDashboardState(false, null);
            return;
        }
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(24), ui.dp(56), ui.dp(24), ui.dp(24));
        box.setGravity(android.view.Gravity.CENTER_HORIZONTAL);

        TextView t = ui.text("网关正在启动…", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        t.setGravity(android.view.Gravity.CENTER);
        box.addView(t);

        // 常驻提示：装错包（壳包 <1M）是新手最常见的问题，直接在启动页说清楚
        boolean k = true;
        try {
            k = new java.io.File(GatewayService.rootDir(host), "magpie").isFile()
                    || new java.io.File(GatewayService.rootDir(host), "magpie.bak").isFile();
        } catch (Throwable ignored) {
            k = true;
        }
        final boolean hasKernel = k;

        TextView s = ui.text(hasKernel
                        ? "magpie 的内核第一次启动要解压二进制，通常十几秒。"
                        : "没有检测到内核文件，当前安装的可能是「轻量包」。",
                Ui.SP_BODY, hasKernel ? M3.ON_SURFACE_VARIANT : M3.ERROR, false);
        s.setGravity(android.view.Gravity.CENTER);
        s.setLayoutParams(ui.matchWrap(8));
        s.setLineSpacing(ui.dp(4), 1f);
        box.addView(s);

        TextView tip = ui.text(
                "如果网关启动超过三分钟，请检查下载的是否是小于 1M 不带内核安装包；"
                        + "第一次使用请下载大于等于 98M 带内核的安装包。",
                Ui.SP_BODY, hasKernel ? M3.ON_SURFACE_VARIANT : M3.ERROR, false);
        tip.setGravity(android.view.Gravity.CENTER);
        tip.setLineSpacing(ui.dp(4), 1f);
        tip.setLayoutParams(ui.matchWrap(10));
        box.addView(tip);

        TextView log = ui.pill("看日志", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER);
        log.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        StringBuilder sb = new StringBuilder();
        String tail = GatewayService.lastLog(6);
        if (tail != null && !tail.trim().isEmpty()) {
            sb.append(tail.trim());
        }
        String last = sb.length() > 240 ? sb.substring(sb.length() - 240) : sb.toString();
        if (!last.isEmpty()) {
            TextView l = ui.mono(last, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
            l.setLayoutParams(ui.matchWrap(16));
            box.addView(l);
        }
        target.addView(box);
    }

    /** 看板连不上（自动重试 5 次仍失败）时的状态页。 */
    void showDashboardOffline(String why) {
        if (!Prefs.dashboardActive(host)) {
            return;
        }
        waiting = true;
        headerSpinner(false);
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        target.removeAllViews();
        showDashboardState(true, why);
    }

    /**
     * 看板连接状态页（连接中 / 连不上）。
     * 大按钮 + 当前地址 + 失败原因 + 排查卡，替代原来只有一句小字的等待态。
     */
    private void showDashboardState(boolean offline, String why) {
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        LinearLayout page = ui.column();
        page.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(24));

        LinearLayout hero = ui.card();
        hero.setPadding(ui.dp(20), ui.dp(28), ui.dp(20), ui.dp(22));
        hero.setGravity(android.view.Gravity.CENTER_HORIZONTAL);

        LinearLayout iconBox = ui.row();
        iconBox.setGravity(android.view.Gravity.CENTER);
        iconBox.setBackground(ui.round(ui.col(offline ? M3.ERROR_CONTAINER : M3.PRIMARY_CONTAINER), 18));
        iconBox.addView(ui.icon(offline ? R.drawable.ic_circle_alert : R.drawable.ic_globe,
                offline ? M3.ON_ERROR_CONTAINER : M3.PRIMARY, 30),
                new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));
        hero.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64)));

        TextView badge = ui.text(offline ? "已自动重试仍未连上" : "看板模式 · 远程连接",
                Ui.SP_TINY, offline ? M3.ERROR : M3.PRIMARY, true);
        badge.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        badge.setBackground(ui.round(ui.col(offline ? M3.ERROR_CONTAINER : M3.PRIMARY_CONTAINER), 999));
        LinearLayout.LayoutParams blp = ui.wrap();
        blp.topMargin = ui.dp(14);
        hero.addView(badge, blp);

        TextView title = ui.text(offline ? "暂时连不上远端 Magpie" : "正在连接远端 Magpie…",
                Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        title.setGravity(android.view.Gravity.CENTER);
        hero.addView(title, ui.matchWrap(12));

        TextView sub = ui.text(offline
                        ? "本机网关保持关闭，网络恢复后可直接重试"
                        : "不启动本机网关，正在读取远端数据",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        sub.setGravity(android.view.Gravity.CENTER);
        hero.addView(sub, ui.matchWrap(8));

        // 当前地址
        LinearLayout addrBox = ui.column();
        addrBox.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOW), 12));
        addrBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        addrBox.addView(ui.text("当前连接地址", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false));
        TextView addr = ui.text(Prefs.dashboardUrl(host), Ui.SP_CAPTION, M3.ON_SURFACE, true);
        addr.setLineSpacing(ui.dp(2), 1f);
        addrBox.addView(addr, ui.matchWrap(4));
        hero.addView(addrBox, ui.matchWrap(18));

        if (offline) {
            LinearLayout errBox = ui.column();
            errBox.setBackground(ui.round(ui.col(M3.ERROR_CONTAINER), 12));
            errBox.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            TextView err = ui.text("失败原因：" + (why == null || why.isEmpty() ? "连接超时或无法访问" : why),
                    Ui.SP_CAPTION, M3.ON_ERROR_CONTAINER, true);
            err.setLineSpacing(ui.dp(2), 1f);
            errBox.addView(err);
            hero.addView(errBox, ui.matchWrap(14));
        }

        // 主按钮：立即重试 / 重新连接
        TextView retry = ui.text(offline ? "重新连接" : "立即重试",
                Ui.SP_BODY_LG, M3.ON_PRIMARY, true);
        retry.setGravity(android.view.Gravity.CENTER);
        retry.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
        retry.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        retry.setClickable(true);
        retry.setFocusable(true);
        Motion.press(retry);
        retry.setOnClickListener(v -> host.retryDashboardNow());
        hero.addView(retry, ui.matchWrap(20));

        // 次按钮：看板设置（改地址 / 密钥）
        TextView cfg = ui.text(offline ? "修改地址 / 密钥" : "看板设置",
                Ui.SP_BODY_LG, M3.PRIMARY, true);
        cfg.setGravity(android.view.Gravity.CENTER);
        cfg.setBackground(ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 999,
                ui.col(M3.PRIMARY), 1f));
        cfg.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        cfg.setClickable(true);
        cfg.setFocusable(true);
        Motion.press(cfg);
        cfg.setOnClickListener(v -> DashboardSheet.show(host, ui,
                (g, i, t) -> host.runMenuAction(g, i, t)));
        hero.addView(cfg, ui.matchWrap(12));

        if (offline) {
            TextView browser = ui.text("用浏览器打开这个地址看看", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            browser.setGravity(android.view.Gravity.CENTER);
            browser.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOW), 999));
            browser.setPadding(ui.dp(18), ui.dp(11), ui.dp(18), ui.dp(11));
            browser.setClickable(true);
            browser.setFocusable(true);
            Motion.press(browser);
            browser.setOnClickListener(v -> {
                try {
                    Warn.open(host, Prefs.dashboardUrl(host));
                } catch (Throwable ignored) {
                }
            });
            hero.addView(browser, ui.matchWrap(12));
        }
        page.addView(hero, ui.matchWrap(12));

        // 排查卡
        LinearLayout tips = ui.card();
        tips.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(12));
        tips.addView(ui.text(offline ? "快速排查" : "连不上时检查这几项",
                Ui.SP_BODY_LG, M3.ON_SURFACE, true));
        tips.addView(dashTip("地址格式要对",
                "局域网填 http://电脑IP:3430；Cloudflare 隧道等域名请填 https:// 开头的地址。"));
        tips.addView(dashTip("网络要互通",
                "局域网需要同一 Wi-Fi 且远端开了「局域网访问」；跨公网用 Tailscale 或隧道域名。"));
        tips.addView(dashTip("密钥 k 可能变了",
                "远端 Magpie 重启后 k 会重新生成，到「看板设置」里粘贴新链接并测试连接。"));
        page.addView(tips, ui.matchWrap(12));

        target.addView(page);
    }

    private LinearLayout dashTip(String title, String body) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(10), 0, ui.dp(10));
        LinearLayout texts = ui.column();
        texts.addView(ui.text(title, Ui.SP_CAPTION, M3.ON_SURFACE, true));
        TextView t = ui.text(body, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        t.setLineSpacing(ui.dp(2), 1f);
        texts.addView(t, ui.matchWrap(4));
        row.addView(texts, ui.weight(1f));
        return row;
    }

    /** 读不到时：原因 + 重试 + 打开网页兜底。 */
    void failed(String why) {
        inFlight = false;
        clearPendingRecheck();
        // 失败后不应该再消费上一轮排下的「补刷」标记（否则下次成功后
        // 会无缘无故多刷一轮）。
        pendingForceRefresh = false;
        LinearLayout target = renderTarget();
        if (target == null) {
            return;
        }
        waiting = false;
        headerSpinner(false);
        if (layout != null) {
            layout.finishRefresh();
        }

        // 已经有内容在屏幕上（自动刷新 / 切回页面时的一次超时）：
        // 不要把它换成整页错误卡 —— 用户正在看的数据、展开状态和滚动位置
        // 全都会丢，恢复后还要整页重建。只给一条非阻塞提示。
        if (painted && target.getChildCount() > 0) {
            host.toastPublic("更新失败：" + why + "（显示的是上一次的数据）");
            return;
        }

        target.removeAllViews();

        LinearLayout box = ui.cardWithMargin();
        box.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));

        TextView title = ui.text("这一页现在读不出来", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        box.addView(title);

        TextView body = ui.text(why, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        body.setLineSpacing(ui.dp(4), 1f);
        body.setLayoutParams(ui.matchWrap(8));
        box.addView(body);

        // 密钥/拒绝一类的问题，多数是内核刚换代而壳里还存着旧凭据：
        // 走一次「菜单 → 控制后台」会重新对齐 key，再回来通常就好了。
        boolean dash = Prefs.dashboardActive(host);
        TextView fix = ui.text(dash
                        ? "请到 设置 → 看板模式 检查 magpie 地址和密钥是否正确。"
                        : "请尝试去 菜单 → 控制后台，然后返回主界面重试。",
                Ui.SP_BODY, M3.PRIMARY, true);
        fix.setLineSpacing(ui.dp(4), 1f);
        fix.setLayoutParams(ui.matchWrap(10));
        box.addView(fix);

        // 密钥不对时：给一颗可直接点的「重启网关并重试」，比让用户自己去翻菜单快
        if (!dash && why != null && why.contains("密钥")) {
            TextView heal = ui.pill("重启网关并重试", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
            heal.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
            LinearLayout.LayoutParams hlp = ui.wrap();
            hlp.topMargin = ui.dp(12);
            heal.setOnClickListener(v -> {
                GatewayService.restart(host);
                host.toastPublic("网关重启中，稍等几秒会自动重新读取");
                host.uiHandlerPostDelayed(() -> refresh(true), 3500);
            });
            box.addView(heal, hlp);
        }

        LinearLayout actions = ui.row();
        actions.setLayoutParams(ui.matchWrap(14));

        TextView retry = ui.pill("重试", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER);
        retry.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        retry.setOnClickListener(v -> refresh(true));
        actions.addView(retry);

        if (dash) {
            TextView cfg = ui.pill("看板设置", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
            cfg.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
            LinearLayout.LayoutParams clp = ui.wrap();
            clp.leftMargin = ui.dp(8);
            cfg.setOnClickListener(v -> DashboardSheet.show(host, ui,
                    (g, i, t) -> host.runMenuAction(g, i, t)));
            actions.addView(cfg, clp);
        }

        TextView web = ui.pill("打开网页", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        web.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        LinearLayout.LayoutParams wlp = ui.wrap();
        wlp.leftMargin = ui.dp(8);
        // 走统一漏斗，让「控制后台跳转浏览器」开关也管到这里
        web.setOnClickListener(v -> host.openWebViewFor(null));
        actions.addView(web, wlp);

        box.addView(actions);
        target.addView(box);

        TextView hint = ui.text("magpie 的接口是内部接口，升级后字段可能变。"
                + "网页界面永远是最全的，长按右上角地址栏也能直接进。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        hint.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), 0);
        hint.setLineSpacing(ui.dp(2), 1f);
        target.addView(hint);
    }

    /** 空数据时的一句提示。 */
    View empty(String s) {
        LinearLayout box = ui.cardWithMargin();
        TextView t = ui.text(s, Ui.SP_BODY_LG, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(0, ui.dp(24), 0, ui.dp(24));
        box.addView(t);
        return box;
    }
}
