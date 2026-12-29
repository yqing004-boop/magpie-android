package com.magpie.android;

import android.content.ClipData;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 账号页：按供应商分组，两级折叠。
 *
 * <pre>
 * ▼ 天枢                    5 个账号 · 余额 $4.18
 *     ▸ 账号1                          $4.18
 *     ▸ 账号2                          $4.18
 * ▼ WorkBuddy               2 个账号 · Total credits 692 / 5342
 *     ▾ 个人1                Credits 0 / 500 · 最紧 61.6% 剩余
 *         [展开后的额度窗口、重置倒计时、读取时间]
 * </pre>
 *
 * <p>阶梯靠左内边距做：一级卡片左右各 14dp，二级缩进到 34dp，视觉上像树。
 * 供应商那一行写这家**合计**（余额去重相加、额度窗口按名字累加），
 * 不用点开就大致知道这家还有多少 —— 算法在 {@link QuotaAgg}。
 */
final class NativePageAccounts extends NativePage {

    /** 一级（供应商）缩进。 */
    private static final int INDENT_L1 = 14;
    /** 二级（账号）缩进。 */
    private static final int INDENT_L2 = 30;

    /**
     * 当前主题 cardBg 的左右绘制内缩（px）：GlassCardDrawable 的卡片主体四周
     * 内缩 SHADOW_INSET_DP；玻璃精修卡和仪器盘的圆角底不走它，不内缩。
     */
    private int cardBgInsetPx() {
        return (ui.polished || ui.style.console) ? 0 : Math.round(ui.dp(Ui.SHADOW_INSET_DP));
    }

    /** 把顶部汇总卡 / 工具栏的左右外边界对齐到供应商卡的可见边缘。 */
    private void alignAccountTopGutter(View v, int insetPx) {
        if (ui.polished || v == null) {
            return;
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (!(lp instanceof ViewGroup.MarginLayoutParams)) {
            return;
        }
        ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) lp;
        int edge = Math.max(0, ui.dp(INDENT_L1) - insetPx);
        mp.leftMargin = edge;
        mp.rightMargin = edge;
        v.setLayoutParams(mp);
    }

    private final Map<String, String> offProviders = new LinkedHashMap<>();
    /** provider id → icon 字段（/api/providers 里的原始值，如 file:xxx / workbuddy-color）。 */
    private final Map<String, String> providerIcons = new LinkedHashMap<>();

    /** 签到的 /api/state 快照（开关+今日状态），签到动作后刷新。 */
    private volatile org.json.JSONObject checkinState;
    /** 账号级「今日缓存命中率」映射：key = provider + "|" + account，value = 0-100。 */
    private volatile java.util.Map<String, Double> cacheHitMap = java.util.Collections.emptyMap();
    private volatile boolean netArrived = false;
    /** 正在签到中的供应商（防止重复点）。 */
    private final java.util.Set<String> checkinBusy = new java.util.HashSet<>();

    /** 本次 render 读一次 plugin-checkin.json，供所有卡片共用（避免每张卡读一次盘）。 */
    private org.json.JSONObject diskCheckinRecs;

    /** 本次 render 的 provider→额度条目，签到弹窗要用它拿真实 checkinKey。 */
    private Map<String, List<JSONObject>> quotaByProvider = new LinkedHashMap<>();

    /** 最近一次渲染时的全部 provider key 和账号 key，用于「再点一次 tab 全部收起」。 */
    private final List<String> lastProviderKeys = new ArrayList<>();
    private final List<String> lastAccountKeys = new ArrayList<>();

    NativePageAccounts(NativeHome host) {
        super(host);
    }

    /**
     * 再点一次底栏「账号」：收起所有展开的供应商/账号卡片，并回到页面顶部。
     */
    @Override
    void collapseAndScrollTop() {
        boolean changed = false;
        for (String k : lastProviderKeys) {
            if (Collapse.expanded(host, k, false)) {
                Collapse.setExpanded(host, k, false);
                changed = true;
            }
        }
        for (String k : lastAccountKeys) {
            if (Collapse.expanded(host, k, false)) {
                Collapse.setExpanded(host, k, false);
                changed = true;
            }
        }
        if (changed) {
            // 收起后重画一次（refresh 走 rebuildKeepingScroll 会保留旧 scrollY）
            refresh(true);
        }
        // 无论是否重建，最后都显式回顶：否则「收起并回顶」只收起、不回顶。
        // 放在下一帧执行，兼容重建前/后两种时序，最终 scrollY 都是 0。
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

    @Override
    String name() {
        return "账号";
    }

    /** 从 providers(?last=1) 结果解析出「关掉的供应商」和账号/Key 开关状态。 */
    /** 从 /api/providers 的结果里取 providers 数组（兼容裸数组与 {providers:[…]}）。 */
    private static org.json.JSONArray providerArray(MagpieApi.Result r) {
        if (r == null) {
            return null;
        }
        org.json.JSONArray a = r.array();
        if (a != null) {
            return a;
        }
        org.json.JSONObject o = r.json();
        return o == null ? null : NativeData.arr(o, "providers");
    }

    private void parseProvidersInto(MagpieApi.Result prov, Map<String, String> off,
                                    Map<String, Boolean> state) {
        if (prov == null || !prov.ok()) {
            return;
        }
        JSONObject o = prov.json();
        JSONArray arr = NativeData.arr(o, "providers");
        providerIcons.clear();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null) {
                continue;
            }
            String id = NativeData.str(p, "id", "");
            providerIcons.put(id, NativeData.str(p, "icon", ""));
            if (NativeData.flag(p, "off")) {
                off.put(id, NativeData.str(p, "name", ""));
            }
            JSONObject acct = NativeData.obj(p, "account");
            if (acct != null) {
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int j = 0; j < logins.length(); j++) {
                    JSONObject l = NativeData.at(logins, j);
                    if (l != null) {
                        state.put(id + "|" + NativeData.str(l, "user", ""),
                                NativeData.flag(l, "on"));
                    }
                }
            }
            JSONArray keys = NativeData.arr(p, "keyList");
            for (int j = 0; j < keys.length(); j++) {
                JSONObject k = NativeData.at(keys, j);
                if (k != null) {
                    boolean on = NativeData.flag(k, "on");
                    String masked = NativeData.str(k, "masked", "");
                    String keyName = NativeData.str(k, "name", "");
                    if (!masked.isEmpty()) {
                        state.put(id + "|key|" + masked, on);
                    }
                    if (!keyName.isEmpty() && !keyName.equals(masked)) {
                        state.put(id + "|key|" + keyName, on);
                    }
                }
            }
        }
    }

    @Override
    void load() {
        netArrived = false;
        // 签到记录只落盘、没有进程内缓存，但读盘要放在这里（后台线程）：
        // render() 是在主线程跑的，不能在里面做 I/O。
        try {
            diskCheckinRecs = Checkins.diskRecords(host);
        } catch (Throwable ignored) {
        }
        // 并行拉一次「今日 usage」的账号级缓存命中率（失败静默跳过，不影响额度展示）
        final java.util.concurrent.atomic.AtomicReference<java.util.Map<String, Double>> hitRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread hitThread = new Thread(() -> {
            try {
                MagpieApi.Result u = MagpieApi.get(host, "/api/usage?period=today", 6000, 15000);
                if (u.ok() && u.json() != null) {
                    org.json.JSONArray accs = NativeData.arr(u.json(), "accounts");
                    java.util.Map<String, Double> m = new java.util.HashMap<>();
                    for (int i = 0; i < accs.length(); i++) {
                        org.json.JSONObject it = NativeData.at(accs, i);
                        if (it == null) {
                            continue;
                        }
                        String prov = NativeData.str(it, "provider", "");
                        String acc = NativeData.str(it, "account", "");
                        if (acc.isEmpty()) {
                            acc = NativeData.str(it, "user", "");
                        }
                        if (prov.isEmpty() && acc.isEmpty()) {
                            continue;
                        }
                        double h = CacheHit.pct(it);
                        if (h >= 0) {
                            m.put(prov + "|" + acc, h);
                        }
                    }
                    hitRef.set(m);
                }
            } catch (Throwable ignored) {
                // 静默：缓存拿不到就只是不显示
            }
        }, "magpie-usage-hit");
        hitThread.setDaemon(true);
        hitThread.start();

        // 缓存：只要 PageCache 有额度缓存就算「有缓存」（用于快超时/失败提示），
        // 但只在首绘(!painted)才铺缓存画面，避免每次刷新重画跳动。
        boolean acctHasCache = false;
        MagpieApi.Result cq = null;
        try {
            cq = MagpieApi.cached(host, "/api/usage/quotas");
        } catch (Throwable ignored) {
        }
        if (cq != null && cq.array() != null && !netArrived) {
            acctHasCache = true;
            if (!painted) {
                final JSONArray cqArr = QuotaCache.merge(cq.array());
                final Map<String, String> coff = new LinkedHashMap<>();
                final Map<String, Boolean> cstate = new LinkedHashMap<>();
                MagpieApi.Result cp = MagpieApi.cached(host, "/api/providers?last=1");
                if (cp != null) {
                    parseProvidersInto(cp, coff, cstate);
                    // 顺手把用户自己上传的供应商图标拉到本地（已缓存的跳过）。
                    // 下完这次画不出来，下次进页面就有了。
                    ProviderIcons.prefetch(host, providerArray(cp));
                }
                MagpieApi.Result ccs = MagpieApi.cached(host, "/api/state?last=1");
                final JSONObject cCheck = (ccs != null) ? ccs.json() : null;
                host.post(() -> {
                    if (netArrived) {
                        return;
                    }
                    onState.clear();
                    onState.putAll(cstate);
                    offProviders.clear();
                    offProviders.putAll(coff);
                    if (cCheck != null) {
                        checkinState = cCheck;
                    }
                    render(cqArr);
                    cacheHint = ui.text("缓存 · 更新中…", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                    cacheHint.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), 0);
                    content.addView(cacheHint, 0);
                });
            }
        }
        final boolean hasCache = acctHasCache;

        // 网络阶段：有缓存则超时缩短；providers/state 与额度并行，避免串行干等
        final int qTimeout = hasCache ? 9000 : MagpieApi.READ_SLOW_MS;
        final int psTimeout = hasCache ? 6000 : MagpieApi.READ_MS;
        final MagpieApi.Result[] provRef = new MagpieApi.Result[1];
        final MagpieApi.Result[] stateRef = new MagpieApi.Result[1];
        Thread psThread = new Thread(() -> {
            try {
                provRef[0] = MagpieApi.providersLast(host, psTimeout);
                stateRef[0] = MagpieApi.stateLast(host, psTimeout);
            } catch (Throwable ignored) {
            }
        }, "magpie-acct-ps");
        psThread.setDaemon(true);
        psThread.start();

        MagpieApi.Result quota = MagpieApi.quotas(host, qTimeout);
        // psThread 里是「串行两请求」，最坏要 2*psTimeout；
        // 原来只等 psTimeout + 2500ms —— 超时后当成空结果，
        // onState 被清空，accountIsOn 查不到一律 true，
        // 已停用的账号全部显示成「停用」按钮
        try {
            psThread.join(2L * psTimeout + 3000L);
        } catch (InterruptedException ignored) {
        }

        // 有缓存时：第一次超时不报错，先改「更新较慢」，再用长超时静默重试一次
        if (!quota.ok() && acctHasCache) {
            final String why1 = quota.why();
            AppTrace.add("ui", "accounts quotas 超时重试 " + why1);
            host.post(() -> setCacheHintText("缓存 · 更新较慢，仍在刷新…"));
            MagpieApi.Result retry = MagpieApi.quotas(host, 20000);
            if (retry.ok()) {
                quota = retry;
                AppTrace.add("ui", "accounts quotas 重试成功");
            } else {
                AppTrace.add("ui", "accounts quotas 重试仍失败 " + retry.why());
            }
        }

        if (!quota.ok()) {
            final String why = quota.why();
            host.post(() -> {
                if (hasCache) {
                    clearCacheHint();
                    host.toastPublic("更新超时/失败，显示缓存");
                } else {
                    failed(why);
                }
                done();
            });
            return;
        }
        // 供应商列表只是用来标「关掉的」，读不到不影响这一页
        MagpieApi.Result prov = provRef[0] != null ? provRef[0] : new MagpieApi.Result();
        Map<String, String> off = new LinkedHashMap<>();
        if (prov.ok()) {
            JSONObject o = prov.json();
            JSONArray arr = NativeData.arr(o, "providers");
            providerIcons.clear();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = NativeData.at(arr, i);
                if (p == null) {
                    continue;
                }
                providerIcons.put(NativeData.str(p, "id", ""),
                        NativeData.str(p, "icon", ""));
                if (NativeData.flag(p, "off")) {
                    off.put(NativeData.str(p, "id", ""),
                            NativeData.str(p, "name", ""));
                }
            }
        }
        JSONArray q = QuotaCache.merge(quota.array());
        // 开关状态在 /api/providers 里；顺手读回来，跟额度一起画
        Map<String, Boolean> state = new LinkedHashMap<>();
        if (prov.ok()) {
            JSONObject o = prov.json();
            JSONArray arr = NativeData.arr(o, "providers");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = NativeData.at(arr, i);
                if (p == null) {
                    continue;
                }
                String id = NativeData.str(p, "id", "");
                JSONObject acct = NativeData.obj(p, "account");
                if (acct != null) {
                    JSONArray logins = NativeData.arr(acct, "logins");
                    for (int j = 0; j < logins.length(); j++) {
                        JSONObject l = NativeData.at(logins, j);
                        if (l != null) {
                            state.put(id + "|" + NativeData.str(l, "user", ""),
                                    NativeData.flag(l, "on"));
                        }
                    }
                }
                JSONArray keys = NativeData.arr(p, "keyList");
                for (int j = 0; j < keys.length(); j++) {
                    JSONObject k = NativeData.at(keys, j);
                    if (k != null) {
                        // key 型卡片的 user 可能是 key 的 name（用户自己起的名，
                        // 如「国模」「福利」），也可能是 masked key。两个都当键存，
                        // 否则按 name 来的卡片会查不到开关状态（误显示「停用」）。
                        boolean on = NativeData.flag(k, "on");
                        String masked = NativeData.str(k, "masked", "");
                        String keyName = NativeData.str(k, "name", "");
                        if (!masked.isEmpty()) {
                            state.put(id + "|key|" + masked, on);
                        }
                        if (!keyName.isEmpty() && !keyName.equals(masked)) {
                            state.put(id + "|key|" + keyName, on);
                        }
                    }
                }
            }
        }

        // 签到状态：读不到不影响本页（额度照画，签到按钮不出现）
        MagpieApi.Result cs = stateRef[0] != null ? stateRef[0] : new MagpieApi.Result();
        if (cs.ok() && cs.json() != null) {
            checkinState = cs.json();
        }

        // 等并行 usage 命中率最多 3s（已和额度/供应商请求重叠，基本不额外拖慢）
        try {
            hitThread.join(3000);
        } catch (InterruptedException ignored) {
        }
        java.util.Map<String, Double> hm = hitRef.get();
        cacheHitMap = hm == null ? java.util.Collections.<String, Double>emptyMap() : hm;

        netArrived = true;
        final boolean reading = quota.reading;
        host.post(() -> {
            // 开关状态先落地，accountRow 建卡片时要用。
            // 只有真读到 state 才覆盖：读失败时保留上一轮的 onState，
            // 否则整页开关会一起翻成「全开」。
            if (cs.ok() && cs.json() != null && !state.isEmpty()) {
                onState.clear();
                onState.putAll(state);
            }
            offProviders.clear();
            offProviders.putAll(off);
            if (reading) {
                Log.i("MagpieNative", "额度还在读，稍后再问");
            }
            render(q);
            done();
            if (reading) {
                recheckLater();
            } else {
                rechecksDone();
            }
        });
    }

    // ------------------------------------------------------------------

    /** 把「缓存 · 更新中…」这类提示改成别的文案；没有提示就忽略（只改文本，不重建）。 */
    private void setCacheHintText(String s) {
        try {
            if (cacheHint != null) {
                cacheHint.setText(I18n.t(s));
            }
        } catch (Throwable t) {
            AppTrace.add("ui", "accounts hint !! " + t.getClass().getSimpleName());
        }
    }

    /** 安全分段构建：一段抛异常只记 AppTrace，不拖累其它（R4）。 */
    private void addSafe(LinearLayout into, String tag, java.util.concurrent.Callable<View> f) {
        try {
            View v = f.call();
            if (v != null) {
                // 强制覆盖 LP：权重 0、高度 WRAP，杜绝任何 builder 自带的
                // height=0+weight 生效。
                //
                // 但**必须保留原来的 margin**：之前一律 new 一个干净的 LP，
                // 卡片自己设的上下 8dp 边距就没了，卡片贴在一起 ——
                // 底部投影正好被下一张卡的白色区域压住，看起来「没有阴影」。
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        0f);
                ViewGroup.LayoutParams old = v.getLayoutParams();
                if (old instanceof ViewGroup.MarginLayoutParams) {
                    lp.setMargins(((ViewGroup.MarginLayoutParams) old).leftMargin,
                            ((ViewGroup.MarginLayoutParams) old).topMargin,
                            ((ViewGroup.MarginLayoutParams) old).rightMargin,
                            ((ViewGroup.MarginLayoutParams) old).bottomMargin);
                }
                into.addView(v, lp);
                AppTrace.add("ui", tag + " lp=" + lp.width + "x" + lp.height + " w=" + lp.weight);
            }
        } catch (Throwable t) {
            AppTrace.add("ui", tag + " !! " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private void render(JSONArray quotas) {
        // 签到记录在 load()（后台线程）里读好随快照带进来。
        // 原来这里每轮渲染都在主线程读一次文件 —— 40 秒自动刷新 +
        // 每次切页都会命中，账号一多就掉帧。
        rebuildKeepingScroll(() -> {
            content.setOrientation(LinearLayout.VERTICAL);
            try {
                ViewGroup.LayoutParams clp = content.getLayoutParams();
                AppTrace.add("ui", "accounts content lp=" + (clp == null ? "-" : clp.width + "x" + clp.height)
                        + ((clp instanceof LinearLayout.LayoutParams)
                        ? " w=" + ((LinearLayout.LayoutParams) clp).weight : ""));
            } catch (Throwable ignored) {
            }
            content.removeAllViews();

            if (quotas == null || quotas.length() == 0) {
                addSafe(content, "accounts-empty", () -> {
                    LinearLayout b = ui.column();
                    b.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    b.addView(emptyState());
                    b.addView(howToAdd());
                    return b;
                });
                return;
            }

            Map<String, List<JSONObject>> byProvider = new LinkedHashMap<>();
            for (int i = 0; i < quotas.length(); i++) {
                JSONObject q = NativeData.at(quotas, i);
                if (q == null) {
                    continue;
                }
                String p = NativeData.str(q, "provider", "?");
                List<JSONObject> list = byProvider.get(p);
                if (list == null) {
                    list = new ArrayList<>();
                    byProvider.put(p, list);
                }
                list.add(q);
            }

            // 按用户长按拖动保存的顺序重排（没保存过的按接口原序排在后面）
            final Map<String, List<JSONObject>> ordered = applyProviderOrder(byProvider);
            quotaByProvider = ordered;
            // 长按卡片可拖动换位置
            content.setOnDragListener(new CardDragListener());

            addSafe(content, "accounts-summary", () -> summaryBar(quotas, ordered.size()));
            addSafe(content, "accounts-tools", () -> expandAllBar());
            for (Map.Entry<String, List<JSONObject>> e : ordered.entrySet()) {
                final String pid = e.getKey();
                final List<JSONObject> list = e.getValue();
                addSafe(content, "accounts-pg " + pid, () -> providerGroup(pid, list));
            }

            lastProviderKeys.clear();
            lastAccountKeys.clear();
            for (Map.Entry<String, List<JSONObject>> e : ordered.entrySet()) {
                lastProviderKeys.add("prov:" + e.getKey());
                for (JSONObject q : e.getValue()) {
                    lastAccountKeys.add(accountKey(q));
                }
            }
            // 清掉已不存在的供应商/账号的折叠状态（删账号、改名都会留孤儿键，
            // 只增不减会让状态集随历史无限增长）。按前缀清理，不碰其它页面的键。
            Collapse.retainPrefix(host, "prov:", new java.util.HashSet<>(lastProviderKeys));
            Collapse.retainPrefix(host, "acct:", new java.util.HashSet<>(lastAccountKeys));

            TextView foot = ui.text("额度由各家供应商接口读取，可能滞后几分钟；"
                            + "点账号那一行展开明细，右边「刷新」重读单个账号。",
                    Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            foot.setPadding(ui.dp(24), ui.dp(16), ui.dp(24), 0);
            foot.setLineSpacing(ui.dp(2), 1f);
            content.addView(foot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f));

            // R5：布局快照，便于自证
            final LinearLayout target = content;
            target.post(() -> {
                StringBuilder sb = new StringBuilder("accounts 布局: children=" + target.getChildCount()
                        + " contentH=" + target.getHeight() + " scrollY=" + scroll.getScrollY());
                for (int i = 0; i < target.getChildCount(); i++) {
                    View c = target.getChildAt(i);
                    sb.append(" #").append(i).append("=").append(c.getClass().getSimpleName())
                            .append("(").append(c.getWidth()).append("x").append(c.getHeight())
                            .append(" y=").append(c.getTop()).append("..").append(c.getBottom());
                    ViewGroup.LayoutParams lp = c.getLayoutParams();
                    if (lp != null) {
                        sb.append(" lp=").append(lp.width).append("x").append(lp.height);
                        if (lp instanceof LinearLayout.LayoutParams) {
                            sb.append(" wg=").append(((LinearLayout.LayoutParams) lp).weight);
                        }
                    }
                    sb.append(")");
                }
                AppTrace.add("ui", sb.toString());
            });
        });
    }

    /** 签到站已下线：保留按钮，点击弹窗提示，并可去插件市场搜索相关插件。 */
    private void showCheckinStationOffline() {
        PopDialogs.centerCard(host, ui, "签到站功能暂时下线", null,
                "由于风控问题，签到站功能暂时下线。\n\n可去插件市场搜索「猫猫旅行」「签到」等关键词，下载对应插件。",
                "知道了", null, null, "去插件市场",
                () -> host.openWebViewFor("plugins"));
    }

    /** 账号页「小眼睛」：切换账号名打码，并提示「账号已打码」。 */
    private void toggleAccountMask() {
        boolean now = !Prefs.accountsMasked(host);
        Prefs.setAccountsMasked(host, now);
        host.toastPublic(now ? "账号已打码" : "已取消账号打码");
        refresh(true);
    }

    /** 账号名打码：留首尾字符，中间 ***。 */
    private static String maskAccountName(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() <= 2) return "***";
        return t.charAt(0) + "***" + t.charAt(t.length() - 1);
    }

    private View summaryBar(JSONArray accounts, int providers) {
        if (true) {
            QuotaAgg.Total tot = QuotaAgg.total(accounts);
            boolean anyOn = checkinState != null && anyCheckinOn(checkinState);
            View summary = PolishedViews.accountSummary(ui, accounts, providers, tot.value, tot.note, tot.label, anyOn,
                    this::showCheckinStationOffline, this::showCheckinSheet, this::toggleAccountMask);
            alignAccountTopGutter(summary, cardBgInsetPx());
            return summary;
        }
        // 宽度必须和下面的供应商卡一致（用户实测「上宽下小不好看」）。
        //
        // 之前用 cardWithMargin()，它把 16dp 边距设在**卡片自己**身上 —— 但
        // addSafe() 加子 view 时会用新的 MATCH_PARENT/边距 0 的 LayoutParams 覆盖掉，
        // 于是顶部卡实际是全宽贴边，而供应商卡是「外层 wrap + 内层 header 带 14dp 边距」，
        // 内层边距能活下来。所以这里照供应商卡的做法：外层容器 + 内层卡片带边距。
        LinearLayout wrap = ui.column();
        LinearLayout card = ui.card();
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 上下留 8dp：卡片背景底部有约 4dp 的内缩阴影带，
        // 原来只留 4dp，阴影正好被下一张卡压住，看不见。
        clp.setMargins(ui.dp(INDENT_L1), ui.dp(8), ui.dp(INDENT_L1), ui.dp(8));
        card.setLayoutParams(clp);
        wrap.addView(card);
        LinearLayout row = ui.row();

        // 上面三格：纯读数，结构一致（大数字 + 小标签）
        row.addView(ui.stat(String.valueOf(accounts.length()), "个账号", M3.ON_SURFACE, 1f));
        row.addView(ui.stat(String.valueOf(providers), "家供应商", M3.ON_SURFACE, 1f));

        // 第三格：总积分。比原来的「0 家已关闭」有用得多——那个值几乎恒为 0，
        // 白占三分之一栏位；积分是每天都会看的数。
        QuotaAgg.Total tot = QuotaAgg.total(accounts);
        row.addView(ui.stat(tot.value, tot.label, M3.ON_SURFACE, 1f));

        card.addView(row);

        // 总积分的「剩余：xxx」单独一行，跟在三格下面。
        // 为什么不塞进 stat 的小标签：那行只有 11sp 一截宽度，写不下「剩余 1710 / 10903 积分」，
        // 单独一行反而能写全，也不会把 15/8 那两个数字的基线拉歪。
        if (!tot.note.isEmpty()) {
            TextView note = ui.text(tot.note, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            note.setSingleLine(true);
            note.setEllipsize(android.text.TextUtils.TruncateAt.END);
            note.setLayoutParams(ui.matchWrap(6));
            card.addView(note);
        }

        // 下面一条状态行：状态点 + 文案 + 右对齐入口。
        // 和上面的「读数」在物理上分开，一类信息一件事。
        boolean anyOn = checkinState != null && anyCheckinOn(checkinState);
        LinearLayout bar = ui.row();
        bar.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), ui.dp(0));
        bar.setClickable(true);
        bar.setFocusable(true);
        bar.setOnClickListener(v -> showCheckinSheet());

        bar.addView(ui.dot(anyOn ? M3.TERTIARY : M3.OUTLINE_VARIANT, 6));
        TextView sub = ui.text(anyOn ? "自动签到已开启" : "自动签到未开启", Ui.SP_BODY,
                anyOn ? M3.ON_SURFACE : M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams slp = ui.wrap();
        slp.leftMargin = ui.dp(8);
        bar.addView(sub, slp);
        bar.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        // 「签到站」入口：塞在这一行原有的空白里，不新增行、不改变卡片高度。
        TextView wbEntry = ui.text("签到站 ›", Ui.SP_BODY, M3.PRIMARY, true);
        wbEntry.setPadding(ui.dp(8), ui.dp(2), ui.dp(12), ui.dp(2));
        wbEntry.setOnClickListener(v -> showCheckinStationOffline());
        bar.addView(wbEntry);

        bar.addView(ui.text("设置 ›", Ui.SP_BODY, M3.PRIMARY, false));

        card.addView(bar);
        return wrap;
    }

    /**
     * 自动签到弹层：每家供应商一个开关行。
     *
     * <p>上游没有总开关，每家各自一个（内置四家 + 插件型）。这里列出的
     * 是「有账号可签」的：内置四家恒列（开关本来就要有地方放），插件型
     * 只列 checkinPlugins 里报上来的。
     */
    private void showCheckinSheet() {
        if (checkinState == null) {
            host.toastPublic("读不到签到状态，稍后再试");
            return;
        }

        Map<String, Boolean> sw = Checkins.switches(checkinState);
        // 只列「真的还有账号」的家（内置四家查 quotas，插件型同样查）
        java.util.List<String> order = new java.util.ArrayList<>();
        for (int i = 0; i < Checkins.BUILTIN.length; i++) {
            String vendor = Checkins.BUILTIN[i][0];
            if (!hasAccounts(vendor)) {
                continue;
            }
            order.add(vendor);
        }
        java.util.List<String> pluginOnly = new java.util.ArrayList<>();
        JSONObject st = checkinState.optJSONObject("settings");
        JSONObject pcMap = st == null ? null : st.optJSONObject("pluginCheckins");
        if (pcMap != null) {
            java.util.Iterator<String> it = pcMap.keys();
            while (it.hasNext()) {
                String id = it.next();
                String key = "plugin:" + id;
                if (isInheritedPluginId(id) || order.contains(key)) {
                    continue;
                }
                if (!hasAccounts(key)) {
                    continue;
                }
                pluginOnly.add(key);
            }
        }
        for (String k : sw.keySet()) {
            if (!k.startsWith("plugin:") || order.contains(k) || pluginOnly.contains(k)) {
                continue;
            }
            // 内置 vendor 的别名（qoder / trae-cn / minimax-code …）已经由内置行代表，
            // 不能再追加成一个 plugin: 行（A06：同一家出现两个自动签到开关）。
            if (Checkins.isBuiltinAlias(k.substring("plugin:".length()))) {
                continue;
            }
            if (hasAccounts(k)) {
                pluginOnly.add(k);
            }
        }
        order.addAll(pluginOnly);

        if (order.isEmpty()) {
            host.toastPublic("没有可签到的账号");
            return;
        }

        PopDialogs.centerCard(host, ui, "自动签到", order.size() + " 家",
                "开启后每天自动帮这家账号签到领积分；也可以在卡片上手动点「签到」。",
                "完成", new PopDialogs.Body() {
                    @Override
                    public void build(LinearLayout into) {
                        ScrollView sc = new ScrollView(host);
                        sc.setVerticalScrollBarEnabled(false);
                        LinearLayout cardList = ui.column();
                        cardList.setPadding(0, ui.dp(4), 0, ui.dp(4));
                        cardList.setBackground(ui.round(
                                M3.dark(host) ? ui.col(M3.SURFACE_CONTAINER)
                                        : ui.col(M3.SURFACE_CONTAINER_HIGH), 16f));

                        final Map<String, PopDialogs.SwitchPill> live =
                                new LinkedHashMap<>();
                        for (int i = 0; i < order.size(); i++) {
                            final String vendor = order.get(i);
                            Boolean on = sw.get(vendor);
                            if (on == null) {
                                on = false;
                            }
                            final String name = vendor.startsWith("plugin:")
                                    ? NativeData.pretty(vendor.substring("plugin:".length()))
                                    : vendorTitle(vendor);
                            final String vendorKey = vendor;
                            int offN = Checkins.offAccountCount(checkinState, vendorKey,
                                    quotasFor(vendorKey));

                            LinearLayout rowWrap = ui.column();
                            LinearLayout row = ui.row();
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(ui.dp(2), 0, ui.dp(2), 0);

                            LinearLayout left = ui.column();
                            TextView nameTv = ui.text(name, 13.5f,
                                    offN > 0 ? M3.TERTIARY : M3.ON_SURFACE, true);
                            left.addView(nameTv);
                            row.addView(left, new LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                            PopDialogs.SwitchPill swv = new PopDialogs.SwitchPill(host, ui, on);
                            row.addView(swv, new LinearLayout.LayoutParams(
                                    ui.dp(46), ui.dp(27)));
                            rowWrap.addView(row, new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(50)));

                            if (offN > 0) {
                                TextView offTip = ui.text(offN + " 个账号已单独关闭",
                                        10.5f, M3.TERTIARY, false);
                                LinearLayout.LayoutParams olp = ui.matchWrap(0);
                                olp.bottomMargin = ui.dp(4);
                                rowWrap.addView(offTip, olp);
                            }

                            final PopDialogs.SwitchPill swRef = swv;
                            final boolean[] rollingBack = {false};
                            swv.setOnCheckedChangeListener((b, checked) -> {
                                if (rollingBack[0]) {
                                    rollingBack[0] = false;
                                    return;
                                }
                                swRef.setEnabled(false);
                                host.bg(() -> {
                                    JSONObject[] out = {checkinState};
                                    String err = Checkins.setSwitch(host, vendor, checked, out);
                                    host.post(() -> {
                                        swRef.setEnabled(true);
                                        if (err != null) {
                                            rollingBack[0] = true;
                                            swRef.setChecked(!checked);
                                            host.toastPublic("设不上：" + err);
                                        } else {
                                            checkinState = out[0];
                                            host.toastPublic(name + " 自动签到已"
                                                    + (checked ? "开启" : "关闭"));
                                            refresh(true);
                                        }
                                    });
                                });
                            });

                            LinearLayout rowBox = new LinearLayout(host);
                            rowBox.setOrientation(LinearLayout.VERTICAL);
                            if (i > 0) {
                                View div = new View(host);
                                div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                                rowBox.addView(div, dlp);
                            }
                            rowBox.addView(rowWrap);
                            cardList.addView(rowBox, ui.matchWrap(0));
                            live.put(vendor, swv);
                        }
                        sc.addView(cardList, new android.widget.ScrollView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                        final int maxH = ui.dp(360);
                        final ScrollView fSc = sc;
                        fSc.getViewTreeObserver().addOnGlobalLayoutListener(
                                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                                    boolean capped;
                                    @Override
                                    public void onGlobalLayout() {
                                        if (capped) {
                                            return;
                                        }
                                        if (fSc.getHeight() > maxH) {
                                            capped = true;
                                            ViewGroup.LayoutParams lp = fSc.getLayoutParams();
                                            lp.height = maxH;
                                            fSc.setLayoutParams(lp);
                                        }
                                    }
                                });
                        into.addView(sc, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                },
                null);
    }

    /**
     * 自动签到是否「已开启」：**全部**都开着才算（爸爸定的口径）——
     * 供应商级开关（内置四家 + 插件型）和账号级开关（checkinAccounts）
     * 任何一个没开，就是「未开启自动签到」。
     * <p>为什么账号级也要算：网页后台能单独把某个账号设为「不参与每日
     * 自动签到」（settings/checkin-account），那也是一种"没开"。
     */
    private boolean anyCheckinOn(JSONObject state) {
        java.util.Map<String, Boolean> sw = Checkins.switches(state);
        if (sw.isEmpty()) {
            return false;
        }
        for (Boolean b : sw.values()) {
            if (!b) {
                return false;
            }
        }
        // 账号级：只有「当前真实存在的账号」被关掉才算没开全。
        // checkinOff 是累积数组，删掉的账号会留残留（WorkBuddy 曾残留 10 条），
        // 所以必须拿 quotas 里的 checkinKey 求交集，不能只看数组非空。
        for (Map.Entry<String, List<JSONObject>> e : quotaByProvider.entrySet()) {
            if (Checkins.offAccountCount(state, e.getKey(), e.getValue()) > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 签到弹窗里的 vendor key（"workbuddy" 或 "plugin:dumate"）→ 对应的额度条目。
     * 找不到返回 null（offAccountCount 会退回按前缀计数）。
     */
    /** 这个 vendor 现在还有账号吗（quotaByProvider 里有没有对应 provider）。 */
    private boolean hasAccounts(String vendorKey) {
        List<JSONObject> l = quotasFor(vendorKey);
        return l != null && !l.isEmpty();
    }

    private List<JSONObject> quotasFor(String vendorKey) {
        if (vendorKey == null || quotaByProvider.isEmpty()) {
            return null;
        }
        List<JSONObject> l = quotaByProvider.get(vendorKey);
        if (l != null) {
            return l;
        }
        if (vendorKey.startsWith("plugin:")) {
            return quotaByProvider.get(vendorKey.substring("plugin:".length()));
        }
        return null;
    }

    /**
     * 这个 outcome 是不是「不可签」（不是「未签」）。
     *
     * <p>对齐上游 app.js 的 checkinRow 分支：
     * <ul>
     *   <li>{@code inactive} —— 现在没有签到活动（ZCode 免费计划就报这个）</li>
     *   <li>{@code ineligible} —— 账号不符合条件</li>
     *   <li>{@code captcha} —— 要验证码，magpie 不解</li>
     *   <li>{@code own-app} —— 得去厂商自己的 App 里签</li>
     * </ul>
     */
    private static boolean isNotCheckinable(String outcome) {
        return "inactive".equals(outcome) || "ineligible".equals(outcome)
                || "captcha".equals(outcome) || "own-app".equals(outcome);
    }

    /** 这个插件 provider id 是不是内置四家某个变体（弹层里不重复列）。 */
    private static boolean isInheritedPluginId(String id) {
        // 以 vendorOf 的归一映射为准（trae-cn→trae、minimax-code→minimax…），
        // 再保留历史口径里另算的 workbuddy-ai。
        return Checkins.isBuiltinAlias(id) || "workbuddy-ai".equals(id);
    }

    private static String vendorTitle(String vendor) {
        for (int i = 0; i < Checkins.BUILTIN.length; i++) {
            if (Checkins.BUILTIN[i][0].equals(vendor)) {
                return Checkins.VENDOR_TITLES[i];
            }
        }
        return vendor;
    }

    /** 工具栏一行：刷新模型 / 全部模型 / 添加供应商（横向可滑动）。 */
    private View expandAllBar() {
        if (true) {
            View bar = PolishedViews.accountToolbar(ui, this::refreshModels, this::showAllModels,
                    () -> host.startActivity(new android.content.Intent(host, AddProviderActivity.class)));
            alignAccountTopGutter(bar, 0);
            return bar;
        }
        // 天光这类「只有一个亮蓝作强调」的主题：三颗马卡龙色胶囊会跳出去，
        // 改成和概览页筛选条同一套语言——一条白条、三格、竖分割线。
        if (ui.style.segTrack) {
            return trackToolBar();
        }
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, ui.dp(8), 0, ui.dp(2));

        // 统一精致的胶囊：主操作(刷新模型)用强调色，次操作(全部模型/展开)用描边款
        LinearLayout refreshModels = ui.actionButton(R.drawable.ic_rotate_cw, "刷新模型", 0, false, Pastel.SKY);
        // 异步按钮：点了立刻禁用 + 变「刷新中…」，否则用户不知道点上了，
        // 会连点好几次（每次都在真发一次 providersWait，很慢）。
        refreshModels.setOnClickListener(v ->
                ui.runWithBusy(refreshModels, "刷新中…", this::refreshModels));
        row.addView(refreshModels);

        LinearLayout allModels = ui.actionButton(R.drawable.ic_layout_dashboard, "全部模型", 0, false, Pastel.VIOLET);
        LinearLayout.LayoutParams mlp = ui.wrap();
        mlp.leftMargin = ui.dp(8);
        allModels.setOnClickListener(v -> showAllModels());
        row.addView(allModels, mlp);

        // 添加供应商：打开原生管理页（不再跳 magpie 网页后台）
        LinearLayout addProvider = ui.actionButton(R.drawable.ic_link, "添加供应商", 0, false, Pastel.SAND);
        LinearLayout.LayoutParams alp = ui.wrap();
        alp.leftMargin = ui.dp(8);
        addProvider.setOnClickListener(v -> host.startActivity(
                new android.content.Intent(host, AddProviderActivity.class)));
        row.addView(addProvider, alp);

        // 「全部展开 / 全部收起」那颗切换胶囊已按用户要求去掉：
        // 每家供应商卡片自己就有展开箭头，整页一键展开用得少，还占掉一行右侧的位置。
        // 想一键收起仍然可以再点一次底部「账号」tab（见 collapseAllOnRetap）。
        return ui.hScroll(row);
    }

    /**
     * 天光主题的工具栏：一条白色圆角条，三格平分，中间两根竖分割线。
     *
     * <p>和概览页的「全部供应商 | 全部模型」沿用同一套视觉（白底 + 6% 发丝边
     * + 16dp 圆角 + 22dp 圆角图标块），所以两页放一起看不出是两套东西。
     * 图标块里用中性色而不是各自的色相——这个主题里颜色只留给状态。
     */
    private View trackToolBar() {
        LinearLayout wrap = ui.column();

        LinearLayout strip = ui.row();
        strip.setGravity(Gravity.CENTER_VERTICAL);
        int p = ui.dp(4);
        strip.setPadding(p, p, p, p);
        int hair = (ui.col(M3.ON_SURFACE) & 0x00FFFFFF) | 0x0F000000;   // ≈6%
        strip.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 16f, hair, 1f));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 和上下卡片同一条竖线
        slp.setMargins(ui.dp(INDENT_L1), ui.dp(8), ui.dp(INDENT_L1), ui.dp(2));
        strip.setLayoutParams(slp);

        strip.addView(trackAction(R.drawable.ic_rotate_cw, "刷新模型",
                v -> refreshModels()), weight());
        strip.addView(trackSplit());
        strip.addView(trackAction(R.drawable.ic_layout_dashboard, "全部模型",
                v -> showAllModels()), weight());
        strip.addView(trackSplit());
        strip.addView(trackAction(R.drawable.ic_link, "添加供应商",
                v -> host.startActivity(
                        new android.content.Intent(host, AddProviderActivity.class))),
                weight());

        wrap.addView(strip);
        return wrap;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private View trackSplit() {
        View v = new View(host);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        // 必须显式给尺寸：裸 View 没有内容，WRAP_CONTENT 下宽高都是 0，线就看不见了
        v.setLayoutParams(new LinearLayout.LayoutParams(
                Math.max(1, ui.dp(1)), ui.dp(18)));
        return v;
    }

    /** 白条里的一格：22dp 圆角图标块 + 中性文字。 */
    private LinearLayout trackAction(int iconRes, String text, View.OnClickListener onClick) {
        LinearLayout btn = ui.row();
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        btn.setClickable(true);
        btn.setFocusable(true);

        android.widget.FrameLayout chip = new android.widget.FrameLayout(host);
        chip.setBackground(ui.round(ui.col(M3.SECONDARY_CONTAINER), 8f));
        android.widget.ImageView ic = ui.icon(iconRes, M3.SECONDARY, 13f);
        chip.addView(ic, new android.widget.FrameLayout.LayoutParams(
                ui.dp(13), ui.dp(13), Gravity.CENTER));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
        clp.rightMargin = ui.dp(4);
        btn.addView(chip, clp);

        TextView t = ui.text(text, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btn.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btn.setOnClickListener(onClick);
        return btn;
    }

    /**
     * 手动拉取一次各家供应商的模型表。
     *
     * <p>走 {@code /api/providers?wait}：magpie 会真去问供应商（最多 8 秒），
     * 而不是只给上次缓存。完事后重读本页。
     */
    private void refreshModels() {
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.providersWait(host);
            host.post(() -> {
                if (!r.ok()) {
                    toast("刷新模型失败：" + r.why());
                    return;
                }
                toast("模型表已刷新，正在重读…");
                QuotaCache.reset();
                refresh(true);
            });
        });
    }

    /**
     * 弹出「全部模型」：按供应商分组，列出当前每个模型的显示名、
     * provider id、模型 id，以及该供应商的全收写法 {@code id/*}。
     */
    private void showAllModels() {
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.providersFull(host);
            final MagpieApi.Result res = r;
            final boolean ok = res.ok();
            final String why = ok ? null : res.why();
            // 大 JSON 在后台解析：70+ 供应商的模型表在主线程 parse 会卡顿/ANR。
            final JSONObject parsed = ok ? res.json() : null;
            host.post(() -> {
                if (!ok) {
                    toast("读不到模型列表：" + why);
                    return;
                }
                if (parsed == null) {
                    toast("模型列表解析失败");
                    return;
                }
                buildAllModelsSheet(parsed);
            });
        });
    }

    /** 全部模型弹窗（数据已在 res 里，直接建 UI）。 */
    private void buildAllModelsSheet(JSONObject o) {
        android.app.Dialog dialog = new android.app.Dialog(host, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        GradientDrawable bg = ui.round(ui.pageBg(), 28);
        bg.setCornerRadii(new float[]{
                ui.dp(28), ui.dp(28), ui.dp(28), ui.dp(28), 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(ui.dp(16), ui.dp(16), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(host, "navigation_bar_height"));

        TextView title = ui.text("全部模型", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        title.setPadding(ui.dp(4), 0, 0, ui.dp(4));
        root.addView(title);

        TextView sub = ui.text("显示名 / provider id / 模型 id · 全收写法",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        sub.setPadding(ui.dp(4), 0, 0, ui.dp(12));
        root.addView(sub);

        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout scrollContent = ui.column();
        scroll.addView(scrollContent, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 搜索框 + 搜索按钮：和设置页同一套逻辑（随列表滚动、黑白小按钮、输入即过滤、清空恢复全部）
        LinearLayout searchRow = ui.row();
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = ui.dp(4);
        srp.bottomMargin = ui.dp(10);
        searchRow.setLayoutParams(srp);

        final android.widget.EditText searchIn = new android.widget.EditText(host);
        searchIn.setHint(I18n.t("搜索模型名 / provider id / 模型 id…"));
        searchIn.setSingleLine(true);
        searchIn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        searchIn.setTextColor(ui.col(M3.ON_SURFACE));
        searchIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        searchIn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        searchIn.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        searchRow.addView(searchIn, new LinearLayout.LayoutParams(
                0, ui.dp(40), 1f));

        final TextView searchBtn = ui.text("搜索", Ui.SP_BODY, M3.ON_SURFACE, true);
        searchBtn.setGravity(Gravity.CENTER);
        searchBtn.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        searchBtn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999,
                ui.col(M3.OUTLINE), 1f));
        searchBtn.setClickable(true);
        searchBtn.setFocusable(true);
        Motion.press(searchBtn);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(36));
        slp.leftMargin = ui.dp(8);
        searchRow.addView(searchBtn, slp);
        scrollContent.addView(searchRow);

        LinearLayout list = ui.column();
        scrollContent.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final JSONArray providers = NativeData.arr(o, "providers");
        renderAllModels(providers, list, "");

        final String[] applied = {""};
        final Runnable applySearch = new Runnable() {
            @Override
            public void run() {
                String q = searchIn.getText().toString().trim();
                if (q.equals(applied[0])) {
                    return;
                }
                applied[0] = q;
                renderAllModels(providers, list, q);
                scroll.post(() -> scroll.scrollTo(0, 0));
            }
        };
        searchIn.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                applySearch.run();
            }
        });
        searchBtn.setOnClickListener(v -> {
            applied[0] = null;
            applySearch.run();
        });
        searchIn.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchIn.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                applied[0] = null;
                applySearch.run();
                return true;
            }
            return false;
        });

        // 返回键：搜索中先清空搜索回全部模型并收起键盘；否则关闭弹层
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode != android.view.KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                                host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (searchIn.getText().length() > 0) {
                    searchIn.setText("");
                    searchIn.clearFocus();
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(searchIn.getWindowToken(), 0);
                    }
                } else if (searchIn.hasFocus()) {
                    searchIn.clearFocus();
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(searchIn.getWindowToken(), 0);
                    }
                } else {
                    d.dismiss();
                }
            }
            return true;
        });

        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        android.view.Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            int screenH = host.getResources().getDisplayMetrics().heightPixels;
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.9f));
        }
        dialog.show();
    }

    /** 按关键词渲染「全部模型」：匹配供应商名/id/模型名/模型 id/完整引用 pid/mid。 */
    private void renderAllModels(JSONArray providers, LinearLayout list, String query) {
        list.removeAllViews();
        String q = query == null ? "" : query.trim();
        String ql = q.toLowerCase(java.util.Locale.US);
        boolean any = false;
        for (int i = 0; i < providers.length(); i++) {
            JSONObject p = NativeData.at(providers, i);
            if (p == null) {
                continue;
            }
            String pid = NativeData.str(p, "id", "");
            String pname = NativeData.str(p, "name", pid);
            JSONArray models = NativeData.arr(p, "models");
            boolean providerHit = !ql.isEmpty() && (
                    pname.toLowerCase(java.util.Locale.US).contains(ql)
                            || pid.toLowerCase(java.util.Locale.US).contains(ql));
            JSONArray filtered = new JSONArray();
            if (ql.isEmpty() || providerHit) {
                for (int k = 0; k < models.length(); k++) {
                    JSONObject m = NativeData.at(models, k);
                    if (m != null) {
                        filtered.put(m);
                    }
                }
            } else {
                for (int k = 0; k < models.length(); k++) {
                    JSONObject m = NativeData.at(models, k);
                    if (m == null) {
                        continue;
                    }
                    String mid = NativeData.str(m, "id", "?");
                    String mname = NativeData.str(m, "name", "");
                    if (mname.isEmpty()) {
                        mname = mid;
                    }
                    if (mname.toLowerCase(java.util.Locale.US).contains(ql)
                            || mid.toLowerCase(java.util.Locale.US).contains(ql)
                            || (pid + "/" + mid).toLowerCase(java.util.Locale.US).contains(ql)) {
                        filtered.put(m);
                    }
                }
            }
            if (ql.isEmpty() || providerHit || filtered.length() > 0) {
                any = true;
                list.addView(providerBlock(pid, pname, filtered));
            }
        }
        if (!any) {
            TextView empty = ui.text("没有找到匹配「" + q + "」的模型", Ui.SP_BODY,
                    M3.ON_SURFACE_VARIANT, false);
            empty.setPadding(ui.dp(8), ui.dp(24), ui.dp(8), ui.dp(8));
            list.addView(empty);
        }
    }

    /** 一家供应商的模型块：标题行（显示名 + provider id + 全收写法）+ 模型行。 */
    private View providerBlock(String pid, String pname, JSONArray models) {
        LinearLayout card = ui.column();
        ui.glowCard(card, ui.glowStroke(ui.col(M3.SURFACE_CONTAINER), 16,
                ui.col(M3.OUTLINE_VARIANT), 1));
        int pad = ui.dp(12);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = ui.matchWrap(8);
        lp.leftMargin = ui.dp(2);
        lp.rightMargin = ui.dp(2);
        card.setLayoutParams(lp);

        LinearLayout head = ui.row();
        TextView t = ui.text(pname, Ui.SP_TITLE, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView wild = ui.mono(pid + "/*", Ui.SP_TINY, M3.PRIMARY);
        wild.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", pid + "/*"));
            }
            toast("已复制 " + pid + "/*");
        });
        head.addView(wild);
        card.addView(head);

        TextView pidLine = ui.mono("provider id: " + pid, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
        pidLine.setLayoutParams(ui.matchWrap(3));
        card.addView(pidLine);

        if (models.length() == 0) {
            TextView none = ui.text("（没有模型）", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            none.setLayoutParams(ui.matchWrap(6));
            card.addView(none);
            return card;
        }

        for (int i = 0; i < models.length(); i++) {
            JSONObject m = NativeData.at(models, i);
            if (m == null) {
                continue;
            }
            String mid = NativeData.str(m, "id", "?");
            String mname = NativeData.str(m, "name", "");
            if (mname.isEmpty()) {
                mname = mid;
            }
            card.addView(modelRow(pid, mname, mid, m));
        }
        return card;
    }

    /**
     * 一个模型行：上行 显示名 + 倍率 + 能力胶囊，下行 模型 id。
     * 长按复制完整引用 {@code pid/mid}。
     */
    private View modelRow(final String pid, String mname, final String mid, JSONObject m) {
        LinearLayout row = ui.column();
        row.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        row.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 10));
        LinearLayout.LayoutParams lp = ui.matchWrap(3);
        row.setLayoutParams(lp);

        LinearLayout top = ui.row();

        TextView mn = ui.text(mname, Ui.SP_BODY, M3.ON_SURFACE, true);
        mn.setSingleLine(true);
        mn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(mn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 倍率：rate 是「一个请求消耗套餐多少倍」；0 = 没给
        double rate = NativeData.dec(m, "rate");
        if (rate > 0) {
            TextView r = ui.mono(rateText(rate) + "×", 10.5f, M3.PRIMARY);
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(8);
            top.addView(r, rlp);
        }

        // 能力胶囊：免费 / 视觉 / 推理 / 生图 / 生视频
        if (NativeData.flag(m, "free")) {
            top.addView(capPill("免费", M3.TERTIARY_CONTAINER, M3.ON_TERTIARY_CONTAINER));
        }
        if (NativeData.flag(m, "images")) {
            top.addView(capPill("视觉", M3.SECONDARY_CONTAINER, M3.ON_SECONDARY_CONTAINER));
        }
        JSONArray efforts = NativeData.arr(m, "efforts");
        if (efforts.length() > 0) {
            top.addView(capPill("推理", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER));
        }
        String kind = NativeData.str(m, "kind", "");
        if ("image".equalsIgnoreCase(kind)) {
            top.addView(capPill("生图", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        } else if ("video".equalsIgnoreCase(kind)) {
            top.addView(capPill("生视频", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER));
        }

        row.addView(top);

        TextView mi = ui.mono(mid, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
        mi.setSingleLine(true);
        mi.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mi.setLayoutParams(ui.matchWrap(2));
        row.addView(mi);

        row.setOnLongClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", pid + "/" + mid));
            }
            toast("已复制 " + pid + "/" + mid);
            return true;
        });
        return row;
    }

    private View capPill(String s, int bg, int fg) {
        TextView t = ui.text(s, Ui.SP_TINY, fg, true);
        t.setBackground(ui.round(ui.col(bg), 999));
        int px = ui.dp(6), py = ui.dp(2);
        t.setPadding(px, py, px, py);
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.leftMargin = ui.dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    private String rateText(double rate) {
        if (rate >= 100) {
            return String.valueOf(Math.round(rate));
        }
        String s = I18n.format(java.util.Locale.US, "%.2f", rate);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void toast(String s) {
        I18n.toast(host, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * 账号折叠状态的键。
     *
     * <p>不要用 alias（显示名）：它是用户随时能改的可变字段，一改名
     * 展开状态就丢了。这里用 provider + user + seat + kind，都是登录后
     * 稳定的字段；seat/kind 用来区分同一账号下的不同凭据类型。
     */
    private String accountKey(JSONObject q) {
        return "acct:" + NativeData.str(q, "provider", "") + "|"
                + NativeData.str(q, "user", "") + "|"
                + NativeData.str(q, "seat", "") + "|"
                + NativeData.str(q, "kind", "");
    }

    // ------------------------------------------------------------------
    // 一级：供应商
    // ------------------------------------------------------------------

    /** 按 Prefs 里保存的顺序重排；保存里没有的保持接口原序排在后面。 */
    private Map<String, List<JSONObject>> applyProviderOrder(
            Map<String, List<JSONObject>> in) {
        String saved = Prefs.providerOrder(host);
        if (saved == null || saved.trim().isEmpty()) {
            return in;
        }
        java.util.List<String> order = new java.util.ArrayList<>();
        for (String x : saved.split(",")) {
            String k = x.trim();
            if (!k.isEmpty()) {
                order.add(k);
            }
        }
        Map<String, List<JSONObject>> out = new LinkedHashMap<>();
        for (String pid : order) {
            List<JSONObject> l = in.get(pid);
            if (l != null) {
                out.put(pid, l);
            }
        }
        for (Map.Entry<String, List<JSONObject>> e : in.entrySet()) {
            if (!out.containsKey(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /** 拖动排序手柄：竖排三条短线；视觉不变，触摸区扩到 44x48dp。 */
    private View dragHandle(final String id) {
        // 精致的六点拖拽握把（两列三行小圆点，细、密、淡，保留按住拖动）
        LinearLayout h = new LinearLayout(host);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setGravity(Gravity.CENTER);
        int dotColor = (ui.col(M3.ON_SURFACE_VARIANT) & 0x00FFFFFF) | 0x5A000000;
        for (int r = 0; r < 3; r++) {
            LinearLayout lineRow = new LinearLayout(host);
            lineRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                View dot = new View(host);
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(dotColor);
                dot.setBackground(g);
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(ui.dp(2.6f), ui.dp(2.6f));
                if (c > 0) {
                    lp.leftMargin = ui.dp(2.8f);
                }
                lineRow.addView(dot, lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) {
                rlp.topMargin = ui.dp(3);
            }
            h.addView(lineRow, rlp);
        }
        h.setContentDescription(I18n.t("按住拖动，调整供应商顺序"));
        h.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                beginDrag(v, id);
            }
            return true;   // 消费：手柄不参与滚动，也不触发卡片折叠
        });
        return h;
    }

    private LinearLayout.LayoutParams handleLp() {
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(ui.dp(34), ui.dp(48));
        lp.leftMargin = ui.dp(2);
        lp.gravity = Gravity.CENTER_VERTICAL;
        return lp;
    }

    /** 真正开始拖动：给卡片挂上影子并提示，松手由 CardDragListener 存顺序。 */
    private void beginDrag(View v, String id) {
        draggingProvider = id;
        // 记下拖动前的顺序：取消（ESC / 掉到框外）时要还原，不能把中途
        // 交换出来的顺序落盘
        dragOrigin = providerOrderSnapshot();
        // 清掉按下态：拖动期间卡片不该一直保持灰色高亮
        v.setPressed(false);
        try {
            android.content.ClipData data =
                    android.content.ClipData.newPlainText("prov", id);
            // 影子用整张卡片，而不是手上那个小手柄 ——
            // 原来拖起来只有一小块手柄在飘，完全看不出在搬哪张卡
            View card = cardById(id);
            View.DragShadowBuilder shadow =
                    new View.DragShadowBuilder(card != null ? card : v);
            v.startDragAndDrop(data, shadow, null, 0);
            host.toastPublic("拖动卡片到新位置，松手保存顺序");
        } catch (Throwable t) {
            draggingProvider = null;
            dragOrigin = null;
        }
    }

    /** 拖动前的供应商顺序（取消时用来还原）。 */
    private java.util.List<String> dragOrigin;

    /** 当前 content 里供应商卡片的顺序。 */
    private java.util.List<String> providerOrderSnapshot() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < content.getChildCount(); i++) {
            Object tag = content.getChildAt(i).getTag();
            if (tag instanceof String && ((String) tag).startsWith("prov:")) {
                out.add(((String) tag).substring(5));
            }
        }
        return out;
    }

    /** 把卡片按给定顺序重排回 content（取消拖动时用）。 */
    private void restoreProviderOrder(java.util.List<String> order) {
        if (order == null || order.isEmpty()) {
            return;
        }
        int base = 0;
        for (int i = 0; i < content.getChildCount(); i++) {
            Object tag = content.getChildAt(i).getTag();
            if (tag instanceof String && ((String) tag).startsWith("prov:")) {
                base = i;
                break;
            }
        }
        for (int i = 0; i < order.size(); i++) {
            View card = cardById(order.get(i));
            if (card == null) {
                continue;
            }
            content.removeView(card);
            content.addView(card, Math.min(base + i, content.getChildCount()));
        }
    }

    /** 拖动中被提起的那张卡片（provider id）。 */
    private String draggingProvider;

    /**
     * 长按供应商卡片 → 拖着换位置。
     *
     * <p>只交换「供应商卡片」彼此的位置，summary / 工具条 / 页脚不动：
     * 判断 child 的 tag 是不是 "prov:" 开头。松手后把当前顺序存进 Prefs，
     * 下次进页面（以及刷新）都按这个顺序画。
     */
    private final class CardDragListener implements View.OnDragListener {
        @Override
        public boolean onDrag(View v, android.view.DragEvent e) {
            switch (e.getAction()) {
                case android.view.DragEvent.ACTION_DRAG_STARTED:
                    return true;
                case android.view.DragEvent.ACTION_DRAG_LOCATION: {
                    if (draggingProvider == null) {
                        return true;
                    }
                    autoScrollWhileDragging(e.getY());
                    View hit = cardAt(e.getY());
                    if (hit == null) {
                        return true;
                    }
                    Object tag = hit.getTag();
                    String hitId = (tag instanceof String && ((String) tag).startsWith("prov:"))
                            ? ((String) tag).substring(5) : null;
                    if (hitId == null || hitId.equals(draggingProvider)) {
                        return true;
                    }
                    View mine = cardById(draggingProvider);
                    if (mine == null) {
                        return true;
                    }
                    swapViews(mine, hit);
                    return true;
                }
                case android.view.DragEvent.ACTION_DRAG_ENDED:
                    draggingProvider = null;
                    if (e.getResult()) {
                        // 真的放下去了才存：原来不看结果，按 ESC 或掉到框外
                        // 也会把中途交换出来的顺序落盘
                        saveCurrentOrder();
                    } else if (dragOrigin != null) {
                        restoreProviderOrder(dragOrigin);
                        host.toastPublic("已取消拖动，顺序未改");
                    }
                    dragOrigin = null;
                    return true;
                default:
                    return true;
            }
        }
    }

    /**
     * 拖到列表上下边缘时自动滚动。
     *
     * <p>原来没有这个：长列表里想把卡片搬到屏幕外的位置根本做不到，
     * 只能先拖到边上再反复来回。
     */
    private void autoScrollWhileDragging(float yInContent) {
        if (scroll == null) {
            return;
        }
        final int edge = ui.dp(72);
        int top = scroll.getScrollY();
        int bottom = top + scroll.getHeight();
        if (yInContent < top + edge) {
            scroll.smoothScrollBy(0, -Math.max(ui.dp(28), (int) ((top + edge) - yInContent)));
        } else if (yInContent > bottom - edge) {
            scroll.smoothScrollBy(0, Math.max(ui.dp(28), (int) (yInContent - (bottom - edge))));
        }
    }

    /** 拖动位置 y 落在哪张供应商卡片上。 */
    private View cardAt(float y) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View c = content.getChildAt(i);
            Object tag = c.getTag();
            if (!(tag instanceof String) || !((String) tag).startsWith("prov:")) {
                continue;
            }
            float top = c.getTop();
            float bottom = c.getBottom();
            if (y >= top && y <= bottom) {
                return c;
            }
        }
        return null;
    }

    private View cardById(String pid) {
        for (int i = 0; i < content.getChildCount(); i++) {
            View c = content.getChildAt(i);
            if (("prov:" + pid).equals(c.getTag())) {
                return c;
            }
        }
        return null;
    }

    /** 交换两个 view 在父容器里的位置（ViewGroup 没有现成的 swap）。 */
    private void swapViews(View a, View b) {
        int ia = content.indexOfChild(a);
        int ib = content.indexOfChild(b);
        if (ia < 0 || ib < 0 || ia == ib) {
            return;
        }
        content.removeViewAt(Math.max(ia, ib));
        content.removeViewAt(Math.min(ia, ib));
        int first = Math.min(ia, ib);
        content.addView(ia < ib ? b : a, first);
        content.addView(ia < ib ? a : b, first + 1);
    }

    /** 把当前卡片顺序写进 Prefs（只记 provider id）。 */
    private void saveCurrentOrder() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.getChildCount(); i++) {
            Object tag = content.getChildAt(i).getTag();
            if (tag instanceof String && ((String) tag).startsWith("prov:")) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(((String) tag).substring(5));
            }
        }
        if (sb.length() > 0) {
            Prefs.setProviderOrder(host, sb.toString());
        }
    }

    private View providerGroup(String providerId, List<JSONObject> list) {
        if (ui.polished) {
            return providerGroupPolished(providerId, list);
        }
        LinearLayout wrap = ui.column();
        // 上下各留 8dp：卡片背景底部有约 4dp 的内缩投影带，不留白的话
        // 投影正好落在下一张卡的白色区域里被盖住，看起来「没有阴影」。
        //
        // 注意边距要设在 wrap 上而不是内层 card 上：addSafe 会用新的
        // LayoutParams 替换外层，内层 card 的 margin 也会被 wrap 自己的
        // 布局吃掉（wrap 是 column、子 view 加 margin 只影响内部间距，
        // 不影响 wrap 与相邻组的距离）。
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(0, ui.dp(8), 0, ui.dp(8));
        wrap.setLayoutParams(wlp);
        // 供长按拖动识别（CardDragListener 只搬带这个 tag 的子 view）
        wrap.setTag("prov:" + providerId);
        String key = "prov:" + providerId;
        boolean expanded = Collapse.expanded(host, key, false);

        String name = NativeData.pretty(providerId);
        for (JSONObject q : list) {
            String n = NativeData.str(q, "name", "");
            if (!n.isEmpty()) {
                name = n;
                break;
            }
        }

        // ---- 供应商标题卡（一级卡片：标题行 + 底部总使用进度条）----
        // 外层用 column：进度条要贴在卡片底部（和概览页「账号额度」一致），
        // 标题行本身仍是横向 row，结构不变，折叠/点击都挂在 header 上。
        LinearLayout header = ui.column();
        // 背景必须和概览页同一套：ui.cardBg() 返回 GlassCardDrawable，
        // 阴影是它自己画的（主体内缩 2.5dp，留白里画 caustic 三层扩散）。
        //
        // 之前这里用 ui.card(22) —— 那只是个普通 GradientDrawable，不画阴影，
        // 唯一阴影来源是下面那段 elevation，而天光主题 elevationDp=0，
        // 条件恒不成立，所以永远没有阴影。加边距、调 elevation 全是无用功。
        header.setBackground(ui.cardBg());
        // 波纹改走 foreground：background 已经被 GlassCardDrawable 占着，
        // 再套 RippleDrawable 会把它盖掉。mask 用同圆角的透明块限定波纹范围。
        // 涟漪调到 0x14：原来 0x22 在整卡那么大的面积上淡出要好几百毫秒，
        // 和按压缩放叠起来像「灰着停留」。
        int ripple = ui.col(M3.ON_SURFACE) & 0x14FFFFFF;
        GradientDrawable mask = ui.round(0xFFFFFFFF, ui.style.cardRadius);
        header.setForeground(new RippleDrawable(
                ColorStateList.valueOf(ripple), null, mask));
        header.setClickable(true);
        header.setFocusable(true);
        // 整卡用轻档：0.87 + 震动 + 覆盖整卡的前景涟漪淡出，叠起来像「灰着停留」。
        // 改成缩 2% 不震动，涟漪也跟着调淡（见下面的 ripple 值）。
        Motion.pressQuiet(header, 0.98f);
        header.setElevation(0);
        LinearLayout headerRow = ui.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(ui.dp(16), ui.dp(16), ui.dp(12), ui.dp(16));
        header.addView(headerRow, ui.matchWrap(0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 上下不再留 4dp：外层 wrap 已经有 8dp，叠起来会松一倍。
        // 左右保留缩进。
        // cardBg 的主体比 View 左右各内缩 2.5dp（留白画阴影），所以这里要把
        // 边距等量减回来，否则一级卡肉眼看到的白卡比子卡窄一圈 —— 用户反馈
        // 「子卡片变短了」就是这个：子卡用普通 drawable 不缩，一级卡缩了。
        int ins = cardBgInsetPx();
        hlp.setMargins(Math.max(0, ui.dp(INDENT_L1) - ins), 0,
                Math.max(0, ui.dp(INDENT_L1) - ins), 0);
        header.setLayoutParams(hlp);
        // 内容跟着内缩往里让，文字不会贴到「看不见的边界」
        header.setPadding(ins, 0, ins, ins * 2);

        TextView arrow = ui.text("", Ui.SP_BODY_LG, M3.ON_SURFACE_VARIANT, false);
        arrow.setGravity(Gravity.CENTER);
        headerRow.addView(arrow, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));

        // 供应商图标：magpie 那套 logo（打包成 PNG），没有就画首字母圆底
        headerRow.addView(providerIcon(providerId, list, 34), iconLp(34, 6, 0));

        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        headerRow.addView(titleBox, tlp);

        TextView title = ui.text(name, Ui.SP_TITLE, M3.ON_SURFACE, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBox.addView(title);

        // 这一家合计**不放在标题列里**：标题列被签到胶囊和拖动手柄挤窄，
        // 单行 + ellipsize 会把「2 个账号 · 总积分 2046.51 / 9995 积分」
        // 截成「2 个账号 · 总积分 2046.…」。改成下面独占一整行的 quotaLine。

        if (offProviders.containsKey(providerId)) {
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.rightMargin = ui.dp(4);
            headerRow.addView(ui.pill("已关闭", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER), olp);
        }

        // 签到按钮：这家有可签账号时出现。今天未签=主色「签到」，已签=灰「已签到」。
        // 点了立即调上游手动签到，完成（含结果提示）后刷新本页。
        addCheckinButton(headerRow, providerId, list);

        // ---- 二级：账号列表（缩进，一眼能看出是这家的子项）----
        LinearLayout body = ui.column();
        for (final JSONObject q : list) {
            addSafe(body, "accounts-row " + accountKey(q), () -> accountRow(q));
        }

        Collapse.wire(host, header, new Collapse.Unit(arrow, body, null, expanded), key);

        // 拖动手柄（右侧 ≡）：只有按住它才能拖动卡片排序。
        //
        // 为什么不做「长按卡片 2 秒」：ScrollView 会在判定滚动后抢走事件，
        // 子 View 再也收不到 MOVE/UP。于是「手指按住卡片下滑、但列表已经到顶
        // 滚不动」这种情形无法和「真要长按」区分——scrollY 不变、isPressed
        // 还是 true，2 秒后照样误触发。手柄是一个独立的 28dp 触摸区，
        // 滑动列表时手指不会落在它上面，从根上消除误触。
        final String dragId = providerId;
        headerRow.addView(dragHandle(dragId), handleLp());

        // 总使用进度条：**条走剩余**（剩余越多越满），颜色按剩余分四档，
        // 耗尽时缩成一个红点。和概览页「账号额度」卡同一个 ui.quotaBar(remaining)。
        // 这家合计独占一行（可换行到两行），用标题下方的空白，不再被挤掉
        LinearLayout quotaBox = ui.column();
        LinearLayout.LayoutParams qlp = ui.matchWrap(0);
        qlp.leftMargin = ui.dp(16);
        qlp.rightMargin = ui.dp(16);
        quotaBox.setLayoutParams(qlp);
        TextView total = ui.text(QuotaAgg.totalLine(list), 11.5f,
                M3.ON_SURFACE_VARIANT, false);
        total.setMaxLines(2);
        total.setLineSpacing(ui.dp(1), 1f);
        total.setEllipsize(android.text.TextUtils.TruncateAt.END);
        quotaBox.addView(total);
        header.addView(quotaBox);

        // 用 headlineLeft（剩余百分比）：无上限的供应商（只有「余额 400 积分」
        // 这种）返回 -1，这时不画条——画满条会让人误以为额度充足。
        double leftPct = QuotaAgg.headlineLeft(list);
        if (leftPct >= 0) {
            LinearLayout barBox = ui.column();
            LinearLayout.LayoutParams blp = ui.matchWrap(0);
            blp.leftMargin = ui.dp(16);
            blp.rightMargin = ui.dp(16);
            blp.bottomMargin = ui.dp(12);
            barBox.setLayoutParams(blp);
            barBox.addView(ui.quotaBar(leftPct));
            header.addView(barBox);
        } else {
            // 无额度条也要留出和有额度条一样的底部呼吸空间：有额度条时
            // barBox.bottomMargin 是 12dp，无条的占位缺了，就只剩 header 的
            // ins*2 底部 padding，被 GlassCardDrawable 的 1.6×ins 内缩吃掉
            // 后可见只剩约 1dp。
            View sp = new View(host);
            header.addView(sp, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(12)));
        }

        wrap.addView(header);
        // body 不再加边距：子卡（accountRow）自己已经有 INDENT_L2 的左边距，
        // 这里再加一层会叠成 60dp，把子卡挤得太短、摘要被截。
        //
        // 旧注释说「addSafe 会覆盖子卡 margin，所以只能加在 body 上」——
        // 那条已经过期：addSafe 现在会把原 LayoutParams 的 margin 读出来带过去
        // （否则供应商卡的上下 8dp 也会被吃掉）。
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.setMargins(0, ui.dp(2), 0, ui.dp(2));
        wrap.addView(body, bodyLp);
        return wrap;
    }

    /**
     * 供应商卡右侧的签到按钮。
     *
     * <p>判定链：没读到签到状态 / 这家没有可签账号（checkinAccounts 无记录）→
     * 不出现；今天已签（outcome claimed/done 且 day=北京时间今天）→ 灰胶囊
     * 「已签到」；否则主色胶囊「签到」，点了即调 POST /api/usage/&lt;vendor&gt;-checkin
     * （插件型 /api/usage/plugin-checkin）。结果 toast：成功带签到结果条数，
     * 失败带原因（captcha/own-app 这些特殊情况上游在 msg 里说）。
     */
    /** 「玻璃」精修版供应商卡：统一 40x40 图标框 + 标题/额度两行 + 右侧签到胶囊与手柄 + 细进度条。 */
    private View providerGroupPolished(String providerId, List<JSONObject> list) {
        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(6));
        wrap.setLayoutParams(wlp);
        wrap.setTag("prov:" + providerId);

        final String key = "prov:" + providerId;
        boolean expanded = Collapse.expanded(host, key, false);

        String name = NativeData.pretty(providerId);
        for (JSONObject q : list) {
            String n = NativeData.str(q, "name", "");
            if (!n.isEmpty()) {
                name = n;
                break;
            }
        }

        LinearLayout card = ui.column();
        card.setBackground(ui.round(ui.polishedCardFill(), 22f));

        LinearLayout headerInner = ui.column();
        LinearLayout headerRow = ui.row();
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(ui.dp(16), ui.dp(14), ui.dp(12), ui.dp(0));

        // 折叠箭头保留给 Collapse 用，但视觉隐藏（点卡片头部任意位置展开）
        final TextView arrow = ui.text("", 1, M3.ON_SURFACE_VARIANT, false);
        arrow.setVisibility(View.GONE);
        headerRow.addView(arrow, new LinearLayout.LayoutParams(0, 1));

        // 40x40 统一外框，内部图标固定 28x28 居中（不再一个大一个小）
        android.widget.FrameLayout iconBox = new android.widget.FrameLayout(host);
        iconBox.setBackground(ui.roundStroke(ui.polishedCardFill(), 11f, ui.polishedLine(), 1f));
        View pv = providerIcon(providerId, list, 28);
        iconBox.addView(pv, new android.widget.FrameLayout.LayoutParams(
                ui.dp(28), ui.dp(28), Gravity.CENTER));
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
        headerRow.addView(iconBox, iblp);

        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(11);
        titleBox.addView(tvPol(name, 14.5f, true, M3.ON_SURFACE));
        TextView total = tvPol(QuotaAgg.totalLine(list), 11.5f, false, M3.ON_SURFACE_VARIANT);
        total.setMaxLines(1);
        total.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBox.addView(total, ui.matchWrap(4));
        headerRow.addView(titleBox, tlp);

        if (offProviders.containsKey(providerId)) {
            TextView off = ui.pill("已关闭", M3.ERROR_CONTAINER, M3.ON_ERROR_CONTAINER);
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.leftMargin = ui.dp(4);
            headerRow.addView(off, olp);
        }

        addCheckinButton(headerRow, providerId, list);
        LinearLayout.LayoutParams hdlp = handleLp();
        hdlp.leftMargin = ui.dp(2);
        headerRow.addView(dragHandle(providerId), hdlp);
        headerInner.addView(headerRow, ui.matchWrap(0));

        double leftPct = QuotaAgg.headlineLeft(list);
        if (leftPct >= 0) {
            LinearLayout barWrap = ui.column();
            barWrap.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(14));
            barWrap.addView(PolishedViews.bar(ui, leftPct / 100.0,
                    leftPct < 20 ? M3.QUOTA_WARN : (leftPct < 45 ? M3.PRIMARY : M3.TERTIARY)));
            headerInner.addView(barWrap, ui.matchWrap(0));
        } else {
            View sp = new View(host);
            headerInner.addView(sp, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(14)));
        }

        card.addView(headerInner, ui.matchWrap(0));

        LinearLayout body = ui.column();
        for (final JSONObject q : list) {
            addSafe(body, "accounts-row " + accountKey(q), () -> accountRow(q));
        }
        Collapse.wire(host, headerInner, new Collapse.Unit(arrow, body, null, expanded), key);
        wrap.addView(card, ui.matchWrap(0));

        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.setMargins(ui.dp(6), ui.dp(4), 0, ui.dp(2));
        wrap.addView(body, bodyLp);
        return wrap;
    }

    private TextView tvPol(String s, float sp, boolean bold, int role) {
        TextView t = ui.text(s, sp, role, bold);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    private void addCheckinButton(LinearLayout header, String providerId,
                                  List<JSONObject> list) {
        if (checkinState == null) {
            return;
        }
        // 签到状态的正主：/api/usage/quotas 每个账号的 checkin 字段
        // （网页供应商详情里那句「今日已签到 +100，连续 28 天」就是它）。
        // /api/state 的 workbuddyCheckins 之类的数组内核根本不下发，
        // 落盘 plugin-checkin.json 只作兜底。
        String today = Checkins.todayBeijing();
        int total = 0;
        int doneCount = 0;
        int notApplicable = 0;
        boolean anyRecord = false;
        if (list != null) {
            for (JSONObject q : list) {
                if (q == null) {
                    continue;
                }
                JSONObject c = q.optJSONObject("checkin");
                if (c == null) {
                    continue;
                }
                anyRecord = true;
                total++;
                String day = NativeData.str(c, "day", "");
                String outcome = NativeData.str(c, "outcome", "");
                // 不可签的状态：这些不是「今天还没签」，而是这家根本没有可签的活动。
                // 例：ZCode 的 outcome=inactive + msg「no ZCode gift plan to claim」。
                // 注意：这里**不能**用 Checkins.notClaimed。failed 是「签了但失败」，
                // 按钮得留着让用户重试；只有 captcha/own-app/inactive/ineligible
                // 这类「这家本来就没法签」才计入不可签（全部不可签才隐藏按钮）。
                if (isNotCheckinable(outcome)) {
                    notApplicable++;
                    continue;
                }
                // 已签判定：day 是今天 且 outcome 不属于「没签成功」。
                // **不看 again** —— again 只说「上游口径不确定、稍后再问」，
                // 不代表没签。
                //
                // 这里原来只把 failed 当失败，于是 captcha / own-app /
                // inactive / need-session / expired 全被算成「已签到」：
                // 百度签到接口报错（outcome=failed 但现在能认出来了）、
                // ZCode 要过验证码（outcome=captcha）都会被显示成签完了。
                if (today.equals(day) && !Checkins.notClaimed(outcome)) {
                    doneCount++;
                }
            }
        }
        // 这家到底有没有签到能力：以内核登记的 settings.pluginCheckins 为准。
        //
        // 为什么不用 quotas 里的 checkinBy 判断：只要历史上有过一条签到记录
        // （比如通过 curl 手调接口留下的），quotas 就会带上 checkinBy/checkin，
        // 但那时内核可能并不认这家是可签插件。pluginCheckins 才是权威清单。
        //
        // 注意这只决定「要不要显示按钮」，不代表签到的先后。插件后来新增了
        // 签到能力（典型：workbuddy-ai 在 2026-12 的版本里补上了签到），
        // 内核把它登记进 pluginCheckins 后按钮自然会出现，不需要改这里。
        boolean capable = false;
        if (checkinState != null) {
            JSONObject st = checkinState.optJSONObject("settings");
            JSONObject pcMap = st == null ? null : st.optJSONObject("pluginCheckins");
            if (pcMap != null) {
                // 内置四家（workbuddy/trae/minimax/qoder）用供应商级 id 查；
                // 插件型用去掉 "plugin:" 前缀的 id 查。
                String vendor = Checkins.vendorOf(providerId);
                String keyId = vendor.startsWith("plugin:")
                        ? vendor.substring("plugin:".length()) : providerId;
                capable = pcMap.has(keyId);
                // 内置四家没有 pluginCheckins 条目时，退一步看它们的
                // BUILTIN 定义（这几家本来就有签到能力）
                if (!capable && Checkins.builtinApi(vendor) != null) {
                    capable = true;
                }
            }
        }
        if (!capable) {
            return;
        }
        // 有记录但全部是「不可签」（inactive/ineligible/captcha/own-app）→ 不显示按钮，
        // 点了也不会成功，显示个可点的「签到」只会误导。
        if (anyRecord && notApplicable >= total) {
            return;
        }
        String status;
        if (anyRecord) {
            // 全部可签账号都完成才显示「已签到」；部分完成保留按钮让用户继续签
            int applicable = total - notApplicable;
            status = (applicable > 0 && doneCount >= applicable) ? "done" : "due";
        } else {
            status = Checkins.diskStatus(diskCheckinRecs, providerId);
            if (status == null) {
                status = Checkins.statusOf(checkinState, providerId);
            }
        }
        if ("none".equals(status)) {
            return;
        }
        final int fTotal = total;
        final int fDone = doneCount;
        if (checkinBusy.contains(providerId)) {
            TextView busy = ui.pill("签到中…", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE_VARIANT);
            LinearLayout.LayoutParams blp = ui.wrap();
            blp.rightMargin = ui.dp(4);
            header.addView(busy, blp);
            return;
        }
        if ("done".equals(status)) {
            // 已签到：灰胶囊 + 绿点
            String doneLabel = (fTotal > 0 && fDone > 0 && fDone < fTotal)
                    ? ("已签 " + fDone + "/" + fTotal) : "已签到";
            TextView done = ui.pillColor(doneLabel,
                    Pastel.fill(host, Pastel.MINT, 0x1E), Pastel.fg(host, Pastel.MINT));
            done.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable dotOk = new GradientDrawable();
            dotOk.setShape(GradientDrawable.OVAL);
            dotOk.setColor(ui.col(M3.TERTIARY));
            // 文字前塞一个绿点：用 span 不方便，直接在胶囊左侧放点视图
            LinearLayout doneRow = new LinearLayout(host);
            doneRow.setGravity(Gravity.CENTER_VERTICAL);
            android.view.View dv = new android.view.View(host);
            dv.setBackground(dotOk);
            dv.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(6), ui.dp(6)));
            LinearLayout.LayoutParams dvlp = (LinearLayout.LayoutParams) dv.getLayoutParams();
            dvlp.rightMargin = ui.dp(4);
            doneRow.addView(dv);
            doneRow.addView(done);
            LinearLayout.LayoutParams dlp = ui.wrap();
            dlp.rightMargin = ui.dp(4);
            header.addView(doneRow, dlp);
            return;
        }
        // 签到＝待完成的动作，用薄荷绿（和「更新/安装」同一语义），
        // 不再用主色蓝——现在全站是粉彩体系，一块蓝色很突兀。
        // 部分账号已签时按钮显示「继续签到」，提示还有账号没签完
        String btnLabel = (fTotal > 0 && fDone > 0 && fDone < fTotal) ? "继续签到" : "签到";
        TextView btn = ui.pillColor(btnLabel,
                Pastel.fill(host, Pastel.MINT, 0x4A), Pastel.fg(host, Pastel.MINT));
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.rightMargin = ui.dp(4);
        btn.setOnClickListener(v -> {
            if (checkinBusy.contains(providerId)) {
                return;
            }
            checkinBusy.add(providerId);
            host.toastPublic("正在签到 " + providerId + " …");
            host.bg(() -> {
                JSONObject[] out = {checkinState};
                String err = Checkins.checkinNow(host, providerId, out);
                host.post(() -> {
                    checkinBusy.remove(providerId);
                    if (err != null) {
                        // 失败也要刷新：内核已经落盘了这次的结果（outcome=failed），
                        // 不重读的话按钮和卡片上的文字还是旧的，用户看不到变化。
                        checkinState = out[0] != null ? out[0] : checkinState;
                        host.toastPublic("签到失败：" + err);
                        refresh(true);
                    } else {
                        checkinState = out[0];
                        host.toastPublic("签到完成");
                        refresh(true);
                    }
                });
            });
        });
        header.addView(btn, lp);
    }

    /** 图标在标题行里的布局参数。 */
    private LinearLayout.LayoutParams iconLp(int sizeDp, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp));
        lp.leftMargin = ui.dp(leftDp);
        lp.rightMargin = ui.dp(rightDp);
        return lp;
    }

    /**
     * 一个供应商的 logo：优先用打包的 PNG，没有就画首字母圆底。
     *
     * <p>图标名来自 providers 的 {@code icon} 字段（{@code workbuddy-color} 这种），
     * 映射表和 PNG 都在 {@link ProviderIcons} 里。
     */
    private View providerIcon(String providerId, List<JSONObject> list, int sizeDp) {
        String icon = "";
        String preset = "";
        for (JSONObject q : list) {
            String i = NativeData.str(q, "icon", "");
            if (!i.isEmpty()) {
                icon = i;
                break;
            }
        }
        if (icon.isEmpty()) {
            String hint = providerIcons.get(providerId);
            if (hint != null) {
                icon = hint;
            }
        }
        String name = NativeData.pretty(providerId);
        for (JSONObject q : list) {
            String n = NativeData.str(q, "name", "");
            if (!n.isEmpty()) {
                name = n;
                break;
            }
        }
        // 额度卡里没有 preset，靠 provider id 命中映射表就够。
        // 先看用户自己上传的图标（file:xxx），再退回内置矢量/PNG。
        android.graphics.drawable.Drawable d =
                ProviderIcons.drawable(host, icon, providerId, preset);
        if (d != null) {
            ImageView iv = new ImageView(host);
            iv.setImageDrawable(d);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            return iv;
        }
        // 内置映射里没有的图标（如插件/新厂商、用户上传的 SVG 等）：按内核网页同一
        // 口径从本机内核图标接口动态取并缓存；取不到就保留首字母兜底。
        String dynIcon = icon.isEmpty() ? providerId : icon;
        return KernelIcons.tileLetter(host, ui, dynIcon, name, sizeDp);
    }

    // ------------------------------------------------------------------
    // 二级：账号
    // ------------------------------------------------------------------

    /**
     * 一个账号一行（缩进 + 更瘦的卡片）。
     *
     * <p>收起时两行：账号名 + 关键数字；展开后在里面摆额度窗口、重置倒计时。
     */
    private View accountRow(JSONObject q) {
        String key = accountKey(q);
        boolean expanded = Collapse.expanded(host, key, false);

        LinearLayout card = ui.column();
        // 二级卡片：左边缩进更多，右边留短一点，视觉上是「台阶」
        // 二级卡只靠底色比一级深一档 + 缩进区分层级。
        // 再加发光描边和 6dp 阴影，会和外层一级卡的阴影叠一起糊成一片。
        GradientDrawable bg = ui.roundStroke(ui.col(M3.SURFACE_CONTAINER), 14f,
                ui.col(M3.OUTLINE_VARIANT), 1f);
        card.setBackground(bg);
        card.setElevation(0);
        card.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // 右边距要和一级卡可见的边缘对齐：一级卡已把 SHADOW_INSET_DP 的
        // 内缩补回外边距（天光可见 14dp），子卡是普通圆角底不内缩，直接取
        // INDENT_L1；玻璃精修主题的网格是 16dp。
        int rightEdge = ui.polished ? 16 : INDENT_L1;
        clp.setMargins(ui.dp(INDENT_L2), ui.dp(2),
                ui.dp(rightEdge), ui.dp(2));
        card.setLayoutParams(clp);

        String providerId = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        String alias = NativeData.str(q, "alias", "");
        String seat = NativeData.str(q, "seat", "");
        String kind = NativeData.str(q, "kind", "");
        String title = !alias.isEmpty() ? alias : !user.isEmpty() ? user
                : !seat.isEmpty() ? seat : NativeData.pretty(providerId);
        if (Prefs.accountsMasked(host)) {
            title = maskAccountName(title);
        }
        boolean providerOff = offProviders.containsKey(providerId);

        // 关闭的账号整体置灰：卡片降不透明度，名字用次要色
        if (providerOff || !accountIsOn(q)) {
            card.setAlpha(0.45f);
        }

        // ---- 标题行：箭头 + 名字 + 摘要 + 刷新 ----
        LinearLayout head = ui.row();

        TextView arrow = ui.text("", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        arrow.setGravity(Gravity.CENTER);
        head.addView(arrow, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));

        LinearLayout titleBox = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(2);
        head.addView(titleBox, tlp);

        TextView name = ui.text(title, Ui.SP_BODY_LG,
                providerOff ? M3.ON_SURFACE_VARIANT : M3.ON_SURFACE, true);
        name.setSingleLine(true);
        // END 比 MIDDLE 好读：中间省略后只剩首尾几个字，认不出是谁
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleBox.addView(name);

        TextView teaser = ui.text(cardTeaser(q), 11, M3.ON_SURFACE_VARIANT, false);
        teaser.setSingleLine(true);
        teaser.setEllipsize(android.text.TextUtils.TruncateAt.END);
        teaser.setLayoutParams(ui.matchWrap(2));
        titleBox.addView(teaser);

        // 收起态只留「停用/启用」一个胶囊 —— 它是唯一改变系统状态的操作。
        // kind 标签和「刷新」都下沉到明细里，一行六件在窄屏上必然挤压。
        boolean on = accountIsOn(q);
        TextView toggle = ui.pill(on ? "停用" : "启用",
                on ? M3.ERROR_CONTAINER : M3.TERTIARY_CONTAINER,
                on ? M3.ON_ERROR_CONTAINER : M3.ON_TERTIARY_CONTAINER);
        toggle.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
        LinearLayout.LayoutParams glp = ui.wrap();
        glp.leftMargin = ui.dp(8);
        toggle.setOnClickListener(v -> toggleAccount(providerId, user, q, toggle));
        head.addView(toggle, glp);
        card.addView(head);

        // ---- 展开的明细：顶部先放 kind 标签 + 刷新额度 ----
        //
        // 懒构建：只有「进来就是展开的」才立刻建；收起的那份等用户第一次
        // 点开时才建。原来无条件 buildDetail，折叠着的详情照样占 View、
        // Drawable、监听器和测量成本，账号一多每轮自动刷新就掉帧。
        LinearLayout detail = ui.column();
        final boolean[] built = {false};
        Runnable buildOnce = () -> {
            if (built[0]) {
                return;
            }
            built[0] = true;
            detail.addView(detailActionBar(providerId, user, q, kind));
            buildDetail(q, detail);
        };

        Collapse.Unit unit = new Collapse.Unit(arrow, detail, teaser, expanded);
        unit.setOnFirstExpand(buildOnce);
        if (expanded) {
            buildOnce.run();   // 展开态进来：立即构建（Unit 构造时已 apply 过一次）
        }
        Collapse.wire(host, head, unit, key);
        card.addView(detail);
        return card;
    }

    /**
     * 展开后明细顶部的一条操作行：kind 标签在左，刷新额度在右。
     *
     * <p>为什么把「刷新」挪进来：收起态一屏能看到十几家供应商，多一颗胶囊
     * 就多一次视觉干扰；而刷新是深度操作，用户展开了才想刷。
     */
    private View detailActionBar(String providerId, String user, JSONObject q, String kind) {
        LinearLayout bar = ui.row();
        bar.setPadding(0, ui.dp(12), 0, ui.dp(2));

        if (kind != null && !kind.isEmpty()) {
            TextView k = ui.pill(kindName(kind), kindBg(kind), kindFg(kind));
            k.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(10f));
            k.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
            bar.addView(k);
        }

        bar.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        TextView refresh = ui.pill("刷新额度", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        refresh.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(10f));
        refresh.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
        refresh.setOnClickListener(v -> refreshOne(providerId, user, refresh));
        bar.addView(refresh);
        return bar;
    }

    /** 收起时那一行：余额优先，没有余额就报最紧的额度窗口。 */
    private String cardTeaser(JSONObject q) {
        String err = NativeData.str(q, "error", "");
        if (!err.isEmpty()) {
            String low = err.toLowerCase(java.util.Locale.US);
            if (err.contains("401") || low.contains("invalid_grant") || low.contains("refresh token")) {
                return "登录已失效 · 点开展开重登";
            }
            if (low.contains("timeout") || low.contains("timed out")) {
                return "网络超时 · 点开展开重试";
            }
            return "额度读取失败 · 点查看详情";
        }
        String balance = NativeData.str(q, "balance", "");
        QuotaAgg.Money money = QuotaAgg.parseBalance(balance);
        StringBuilder sb = new StringBuilder();
        if (money.ok) {
            sb.append(balance);
        }
        JSONArray windows = NativeData.arr(q, "windows");
        double worst = 101;
        String worstName = "";
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited")) {
                continue;
            }
            double left = 100 - Math.max(0, Math.min(100, NativeData.dec(w, "used")));
            if (left < worst) {
                worst = left;
                worstName = Zh.of(NativeData.str(w, "name", ""));
            }
        }
        if (worst <= 100) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            if (!worstName.isEmpty()) {
                sb.append(worstName).append(' ');
            }
            sb.append(NativeData.percent(worst)).append(" 剩余");
        }
        // 已用/总额：额度窗口给了 amount/limit 就直接展示
        String usedTotal = usedTotalLine(windows);
        if (!usedTotal.isEmpty()) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("已用 ").append(usedTotal);
        }
        if (sb.length() == 0) {
            String plan = Zh.of(NativeData.str(q, "plan", ""));
            sb.append(plan.isEmpty() ? "点开看详情" : plan);
        }
        // 额度/已用行末尾追加今日缓存命中率（有数据才显示，绝不显示 0% 误导）
        double cacheHit = cacheHitFor(q);
        if (cacheHit >= 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append("缓存 ").append(NativeData.percent(cacheHit));
        }
        return sb.toString();
    }

    /** 按 provider+账号 查今日缓存命中率；没映射返回 -1（调用方不显示）。 */
    private double cacheHitFor(JSONObject q) {
        java.util.Map<String, Double> m = cacheHitMap;
        if (m == null || m.isEmpty()) {
            return -1;
        }
        String prov = NativeData.str(q, "provider", "");
        String[] cands = {NativeData.str(q, "user", ""), NativeData.str(q, "alias", ""),
                NativeData.str(q, "seat", ""), NativeData.str(q, "name", "")};
        for (String c : cands) {
            if (c == null || c.isEmpty()) {
                continue;
            }
            Double v = m.get(prov + "|" + c);
            if (v != null) {
                return v;
            }
        }
        return -1;
    }

    /** 已用/总额：取第一个给 amount/limit 的额度窗口，拼 "x / y 单位"。 */
    private String usedTotalLine(JSONArray windows) {
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited")) {
                continue;
            }
            double amount = NativeData.dec(w, "amount");
            double limit = NativeData.dec(w, "limit");
            if (limit <= 0) {
                continue;
            }
            String unit = Zh.of(NativeData.str(w, "unit", ""));
            boolean showUnit = !unit.isEmpty();
            return shortCount(Math.max(0, amount)) + " / " + shortCount(limit)
                    + (showUnit ? " " + unit : "");
        }
        return "";
    }

    private boolean isAuthErr(String err) {
        String low = err.toLowerCase(java.util.Locale.US);
        return err.contains("401") || err.contains("403") || low.contains("invalid_grant")
                || low.contains("refresh token") || low.contains("unauthorized")
                || low.contains("sign-in") || low.contains("sign in");
    }

    private View errorBanner(String err) {
        boolean auth = isAuthErr(err);
        String low = err.toLowerCase(java.util.Locale.US);
        boolean net = !auth && (low.contains("timeout") || low.contains("timed out")
                || low.contains("network") || low.contains("dns") || low.contains("connection reset"));

        int bgColor = auth
                ? (M3.dark(host) ? ui.col(M3.ERROR_CONTAINER) : 0xFFFDF0EF)
                : (net ? (M3.dark(host) ? ui.col(M3.SURFACE_CONTAINER) : 0xFFFFF7EB)
                       : (M3.dark(host) ? ui.col(M3.SURFACE_CONTAINER) : 0xFFFDF2F1));
        int titleColor = auth ? (M3.dark(host) ? ui.col(M3.ON_ERROR_CONTAINER) : 0xFFB42318)
                : (net ? (M3.dark(host) ? ui.col(M3.ON_SURFACE) : 0xFFB4690E) : ui.col(M3.ERROR));
        int subColor = auth ? ui.col(M3.ON_ERROR_CONTAINER) : ui.col(M3.ON_SURFACE_VARIANT);
        if (!auth && !net) {
            subColor = ui.col(M3.ON_SURFACE_VARIANT);
        }

        LinearLayout box = ui.column();
        box.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(10));
        box.setBackground(ui.round(bgColor, 12f));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView badge = ui.textColor("!", 11f, 0xFFFFFFFF, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.round(auth ? 0xFFDC3B30 : 0xFFD97706, 999f));
        top.addView(badge, new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));

        String title = auth ? "登录已失效，需要重新登录"
                : net ? "暂时连不上供应商服务器" : "额度读取失败";
        TextView tv = ui.textColor(title, 13f, titleColor, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(8);
        top.addView(tv, tlp);

        // 主行动按钮：401 给重新登录；网络/其它错误给重试
        TextView actBtn = ui.textColor(auth ? "重新登录" : "重试", 11.5f,
                auth ? 0xFFFFFFFF : ui.col(M3.ON_SURFACE), true);
        actBtn.setGravity(Gravity.CENTER);
        actBtn.setPadding(ui.dp(11), ui.dp(6), ui.dp(11), ui.dp(6));
        actBtn.setBackground(ui.round(auth ? 0xFFDC3B30 : ui.col(M3.SURFACE_CONTAINER_HIGH), 10f));
        actBtn.setClickable(true);
        actBtn.setOnClickListener(v -> {
            if (auth) {
                host.openWebViewFor("providers");
                host.toastPublic("在供应商页找到该账号，点重新登录（Sign in again）");
            } else {
                I18n.toast(host, "正在重新读取…", android.widget.Toast.LENGTH_SHORT).show();
                refresh(true);
            }
        });
        top.addView(actBtn, ui.wrap());
        box.addView(top);

        LinearLayout bottom = ui.row();
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        String sub = auth ? "登录凭证已失效或被吊销，重登后自动恢复"
                : net ? "网络超时或接口繁忙，稍后刷新即可"
                      : "点右侧「详情」查看具体原因";
        TextView sv = ui.textColor(sub, 11f, subColor, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bottom.addView(sv, slp);

        TextView more = ui.text("详情 ›", 11.5f, M3.PRIMARY, true);
        more.setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4));
        more.setClickable(true);
        more.setOnClickListener(v -> showErrorDetail(err));
        bottom.addView(more);
        LinearLayout.LayoutParams blp = ui.matchWrap(4);
        blp.leftMargin = ui.dp(26);
        box.addView(bottom, blp);
        return box;
    }

    private void showErrorDetail(final String err) {
        PopDialogs.centerCard(host, ui, "读取失败详情", null, null, "知道了", into -> {
            ScrollView sc = new ScrollView(host);
            sc.setVerticalScrollBarEnabled(false);
            TextView tv = ui.text(err, 11.5f, M3.ON_SURFACE_VARIANT, false);
            tv.setTypeface(android.graphics.Typeface.MONOSPACE);
            tv.setLineSpacing(ui.dp(2), 1f);
            tv.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            tv.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 10f));
            sc.addView(tv);
            final int maxH = ui.dp(240);
            sc.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        boolean capped;
                        @Override
                        public void onGlobalLayout() {
                            if (!capped && sc.getHeight() > maxH) {
                                capped = true;
                                ViewGroup.LayoutParams lp = sc.getLayoutParams();
                                lp.height = maxH;
                                sc.setLayoutParams(lp);
                            }
                        }
                    });
            into.addView(sc, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView copy = ui.text("复制原文", 13f, M3.PRIMARY, true);
            copy.setPadding(ui.dp(12), ui.dp(12), 0, ui.dp(2));
            copy.setClickable(true);
            copy.setOnClickListener(v -> {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            host.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("magpie", err));
                    }
                    host.toastPublic("已复制错误原文");
                } catch (Throwable ignored) {
                }
            });
            LinearLayout cRow = ui.row();
            cRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            cRow.addView(copy);
            into.addView(cRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }, null, null, null);
    }

    private void buildDetail(JSONObject q, LinearLayout body) {
        body.setPadding(ui.dp(24), ui.dp(8), 0, 0);

        // 副标题：套餐名 / 到期 / 来自
        StringBuilder sub = new StringBuilder();
        String plan = Zh.of(NativeData.str(q, "plan", ""));
        if (!plan.isEmpty()) {
            sub.append(plan);
        }
        String until = NativeData.str(q, "until", "");
        if (!until.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("到期 ").append(NativeData.stamp(until));
        }
        String from = NativeData.str(q, "from", "");
        if (!from.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("来自 ").append(from);
        }
        String shared = NativeData.str(q, "sharedBalance", "");
        if (!shared.isEmpty()) {
            if (sub.length() > 0) {
                sub.append(" · ");
            }
            sub.append("共享余额 ").append(shared);
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 10.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            s.setLineSpacing(ui.dp(1), 1f);
            body.addView(s);
        }

        String err = NativeData.str(q, "error", "");
        if (!err.isEmpty()) {
            body.addView(errorBanner(err), ui.matchWrap(10));
            if (NativeData.flag(q, "readDeferred")) {
                TextView d = ui.text("这次没有去请求供应商，用的是上次读到的值。",
                        Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                d.setLayoutParams(ui.matchWrap(4));
                body.addView(d);
            }
            body.addView(readAtLine(q));
            return;
        }

        JSONArray windows = NativeData.arr(q, "windows");

        // 额度区的小标题：先说清下面每行那两个数字是什么。
        // 用户要的是「余额 / 总额度」，所以把余额和总量先摆一行，
        // 下面的窗口行再写「剩余 / 总额度」。
        String balance = NativeData.str(q, "balance", "");
        double totalLimit = 0;
        String totalUnit = "";
        for (int i = 0; i < windows.length(); i++) {
            JSONObject w = NativeData.at(windows, i);
            if (w == null || NativeData.flag(w, "unlimited") || NativeData.flag(w, "text")) {
                continue;
            }
            double lim = NativeData.dec(w, "limit");
            if (lim > 0) {
                totalLimit += lim;
                if (totalUnit.isEmpty()) {
                    totalUnit = Zh.of(NativeData.str(w, "unit", ""));
                }
            }
        }
        if (!balance.isEmpty() || totalLimit > 0) {
            // 有些供应商（WorkBuddy 这类）根本不报 balance，只有额度窗口。
            // 以前写成「余额 / 总额度　— / 10550 积分」，那个破折号看着像读失败；
            // 没有余额就只写总额度。
            StringBuilder cap = new StringBuilder();
            if (!balance.isEmpty()) {
                cap.append("余额 / 总额度　").append(balance);
                if (totalLimit > 0) {
                    cap.append(" / ").append(shortCount(totalLimit));
                    if (!totalUnit.isEmpty()) {
                        cap.append(' ').append(totalUnit);
                    }
                }
            } else {
                cap.append("总额度　").append(shortCount(totalLimit));
                if (!totalUnit.isEmpty()) {
                    cap.append(' ').append(totalUnit);
                }
            }
            TextView t = ui.text(cap.toString(), 10.5f, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(6));
            body.addView(t);
        }

        for (int i = 0; i < windows.length(); i++) {
            JSONObject win = NativeData.at(windows, i);
            if (win == null) {
                continue;
            }
            body.addView(windowRow(win, i == 0));
        }

        if (windows.length() == 0) {
            TextView t = ui.text("这个账号没有可读的额度窗口（可能只是登录态，也可能是"
                    + "供应商暂时不给数据）。", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(8));
            t.setLineSpacing(ui.dp(2), 1f);
            body.addView(t);
        }

        // Codex 的重置次数：resets.count 是还剩几次，until 是它们什么时候作废
        JSONObject resets = NativeData.obj(q, "resets");
        if (resets != null) {
            int left = NativeData.num(resets, "count");
            if (left > 0) {
                String untilR = NativeData.str(resets, "until", "");
                String line = "还有 " + left + " 次手动重置可用";
                String u2 = NativeData.until(untilR);
                if (!u2.isEmpty()) {
                    line += "（" + u2 + "过期）";
                }
                TextView t = ui.text(line, Ui.SP_TINY, M3.ON_TERTIARY_CONTAINER, false);
                t.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 10));
                int p = ui.dp(8);
                t.setPadding(p, p / 2, p, p / 2);
                t.setLayoutParams(ui.matchWrap(8));
                body.addView(t);
            }
        }

        body.addView(readAtLine(q));
    }

    // ------------------------------------------------------------------
    // 账号启停
    // ------------------------------------------------------------------

    /**
     * 这个账号现在是开着的吗。
     *
     * <p>magpie 的额度卡本身不带「开/关」字段，状态在 {@code /api/providers}
     * 里：订阅账号是 {@code account.logins[].on}，key 是 {@code keyList[].on}。
     * 这两处都没读到（比如 providers 读失败）就当作开着 —— 宁可让用户点一下
     * 「停用」，也不要凭空把账号标成关闭。
     */
    private boolean accountIsOn(JSONObject q) {
        String provider = NativeData.str(q, "provider", "");
        String user = NativeData.str(q, "user", "");
        for (Map.Entry<String, Boolean> e : onState.entrySet()) {
            if (e.getKey().equals(provider + "|" + user)) {
                return e.getValue();
            }
        }
        // key 型：user 是掩码过的 key（sk-1…6199），按 provider 找同名的
        for (Map.Entry<String, Boolean> e : onState.entrySet()) {
            if (e.getKey().equals(provider + "|key|" + user)) {
                return e.getValue();
            }
        }
        return true;
    }

    /** provider|user → 开关状态，从 /api/providers 读回来。 */
    private final Map<String, Boolean> onState = new LinkedHashMap<>();

    /**
     * 打开 / 关掉一个账号。
     *
     * <p>看这张卡是什么类型：
     * <ul>
     *   <li>{@code user} 出现在某个 provider 的 {@code account.logins[].user}
     *       里 → 订阅账号，{@code POST /api/login/on|off} body {agent,user}</li>
     *   <li>否则当成 key，{@code POST /api/keys/on|off} body {id,ref}</li>
     * </ul>
     */
    private void toggleAccount(final String provider, final String user,
                               JSONObject card, final TextView button) {
        final boolean nowOn = accountIsOn(card);
        final boolean wantOn = !nowOn;
        button.setEnabled(false);
        button.setText(I18n.t("…"));

        host.bg(() -> {
            // 先判断这是订阅账号还是 key
            boolean isLogin = false;
            String refFound = null;

            // 第一轮：?last=1（秒回，但可能是 null —— 从没打开过网页的供应商页时）
            MagpieApi.Result pr = MagpieApi.providersLast(host);
            if (pr.ok()) {
                String[] hit = resolveRef(pr.json(), provider, user);
                isLogin = "login".equals(hit[0]);
                refFound = hit[1];
            }
            // 第二轮：还找不到就拉全量。否则「?last=1 返回 null」会让所有 key 型
            // 供应商都启停不了（点了只弹「没在供应商列表里找到」）。
            if (!isLogin && (refFound == null || refFound.isEmpty())) {
                MagpieApi.Result full = MagpieApi.providersFull(host);
                if (full.ok()) {
                    String[] hit = resolveRef(full.json(), provider, user);
                    if ("login".equals(hit[0])) {
                        isLogin = true;
                    }
                    refFound = hit[1];
                }
            }

            String path;
            String body;
            if (isLogin) {
                path = "/api/login/" + (wantOn ? "on" : "off");
                body = "{\"agent\":\"" + esc(provider) + "\",\"user\":\""
                        + esc(user) + "\"}";
            } else {
                if (refFound == null || refFound.isEmpty()) {
                    host.post(() -> {
                        button.setEnabled(true);
                        button.setText(I18n.t(nowOn ? "停用" : "启用"));
                        toast("这个账号没在供应商列表里找到，先去网页界面看看");
                    });
                    return;
                }
                path = "/api/keys/" + (wantOn ? "on" : "off");
                body = "{\"id\":\"" + esc(provider) + "\",\"ref\":\""
                        + esc(refFound) + "\"}";
            }
            final boolean fLogin = isLogin;
            final String fUser = user;
            final String fProvider = provider;
            MagpieApi.Result r = MagpieApi.post(host, path, body, 30_000);
            host.post(() -> {
                button.setEnabled(true);
                if (!r.ok()) {
                    button.setText(I18n.t(nowOn ? "停用" : "启用"));
                    toast("操作失败：" + r.why());
                    return;
                }
                // 本地状态先改：/api/providers 是缓存版，刷新时可能还没转过来，
                // 会让按钮看起来「点了没反应」。账本一定要立刻反映刚做的操作。
                onState.put(fLogin ? fProvider + "|" + fUser
                                : fProvider + "|key|" + fUser,
                        wantOn);
                button.setText(I18n.t(wantOn ? "停用" : "启用"));
                button.setBackground(ui.round(
                        ui.col(wantOn ? M3.ERROR_CONTAINER : M3.TERTIARY_CONTAINER), 999));
                button.setTextColor(ui.col(wantOn
                        ? M3.ON_ERROR_CONTAINER : M3.ON_TERTIARY_CONTAINER));
                toast(wantOn ? "已启用" : "已停用，网关不再往它发请求");
                QuotaCache.reset();
                refresh(true);
            });
        });
    }

    /**
     * 拼进 JSON 的字符串转义。
     *
     * <p>原来只转义反斜杠和引号：账号名/邮箱里只要有换行或控制字符就能拼出
     * 非法 JSON，服务端直接 400，用户只看到一句含糊的失败（P2-5）。这里交给
     * JSONObject 序列化，所有该转的都转。
     */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        try {
            return new org.json.JSONObject().put("v", s).getString("v");
        } catch (Throwable t) {
            return s.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }

    /**
     * 在一份 {@code /api/providers} 响应里认出这张额度卡对应哪个账号。
     *
     * <p>返回 {@code [类型, ref]}：类型是 {@code login}（订阅账号，传 agent+user）
     * 或 {@code key}（API key，传 id+ref），ref 是 key 的指纹 id；认不出来就是
     * {@code ["", ""]}。
     *
     * <p>为什么不能只按 {@code masked} 匹配：key 型额度卡的 {@code user} 字段
     * 在 magpie 里取的是 {@code KeyName}（用户自己起的名，如「国模」「福利」），
     * 没有名字才是 {@code Mask(key)}。只认 masked 的话，带名字的 key 永远找不到，
     * 表现就是点了「停用」弹「这个账号没在供应商列表里找到」。
     */
    private static String[] resolveRef(JSONObject o, String provider, String user) {
        JSONArray arr = NativeData.arr(o, "providers");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = NativeData.at(arr, i);
            if (p == null || !provider.equals(NativeData.str(p, "id", ""))) {
                continue;
            }
            // 1) 订阅账号：account.logins[].user
            JSONObject acct = NativeData.obj(p, "account");
            if (acct != null) {
                JSONArray logins = NativeData.arr(acct, "logins");
                for (int j = 0; j < logins.length(); j++) {
                    JSONObject l = NativeData.at(logins, j);
                    if (l != null && user.equals(NativeData.str(l, "user", ""))) {
                        return new String[]{"login", ""};
                    }
                }
            }
            // 2) key：先按 name / masked 精确匹配
            JSONArray keys = NativeData.arr(p, "keyList");
            for (int j = 0; j < keys.length(); j++) {
                JSONObject k = NativeData.at(keys, j);
                if (k == null) {
                    continue;
                }
                String masked = NativeData.str(k, "masked", "");
                String kName = NativeData.str(k, "name", "");
                if (user.equals(masked) || user.equals(kName)) {
                    return new String[]{"key", NativeData.str(k, "id", "")};
                }
            }
            // 3) 兜底：比末尾四位（掩码是「前4…后4」，名字可能被别名/seat 覆盖）
            //
            // 必须唯一命中才算：两个 key 尾号相同时随便取第一把，会停掉另一个
            // 账号而界面还提示「已停用」—— 用户下次发现某个账号莫名其妙被关了，
            // 却找不到原因（P2-5）。认不出就不认，交给上层报「没找到」。
            if (user.length() >= 4) {
                String tail = user.substring(user.length() - 4);
                String unique = null;
                int matched = 0;
                for (int j = 0; j < keys.length(); j++) {
                    JSONObject k = NativeData.at(keys, j);
                    if (k == null) {
                        continue;
                    }
                    String masked = NativeData.str(k, "masked", "");
                    if (masked.length() >= 4 && masked.endsWith(tail)) {
                        matched++;
                        unique = NativeData.str(k, "id", "");
                    }
                }
                if (matched == 1 && unique != null && !unique.isEmpty()) {
                    return new String[]{"key", unique};
                }
                if (matched > 1) {
                    AppTrace.add("accounts", "尾四位匹配到 " + matched + " 把 key，拒绝猜");
                }
            }
            // 4) 只有一个 key 的供应商：卡片没名字时直接认它
            if (keys.length() == 1) {
                JSONObject k = NativeData.at(keys, 0);
                String id = k == null ? "" : NativeData.str(k, "id", "");
                if (!id.isEmpty()) {
                    return new String[]{"key", id};
                }
            }
            break;
        }
        return new String[]{"", ""};
    }

    /** 一个额度窗口：名字 + 剩余条 + 重置倒计时。 */
    private View windowRow(JSONObject win, boolean first) {
        LinearLayout box = ui.column();
        box.setLayoutParams(ui.matchWrap(first ? 8 : 10));

        String name = Zh.of(NativeData.str(win, "name", "额度"));
        boolean unlimited = NativeData.flag(win, "unlimited");
        boolean textOnly = NativeData.flag(win, "text");
        String display = NativeData.str(win, "display", "");
        double used = NativeData.dec(win, "used");
        // remaining 字段多数卡片不填，真正的口径是 used 百分比
        double remaining = 100 - Math.max(0, Math.min(100, used));
        String reset = NativeData.str(win, "resetsAt", "");
        String runsOut = NativeData.str(win, "runsOutAt", "");
        double amount = NativeData.dec(win, "amount");
        double limit = NativeData.dec(win, "limit");
        String unit = Zh.of(NativeData.str(win, "unit", ""));

        LinearLayout head = ui.row();
        head.addView(ui.text(name, Ui.SP_BODY, M3.ON_SURFACE, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String right;
        int color;
        if (unlimited) {
            right = "无限";
            color = ui.col(M3.TERTIARY);
        } else if (textOnly && !display.isEmpty()) {
            right = display;
            color = ui.col(M3.ON_SURFACE);
        } else if (limit > 0) {
            // 写「剩余 / 总额度」：用户要看的是还剩多少，不是已经花了多少。
            // 单位在窗口名里已经写过了（"积分" 配 "积分"）就别再挂一遍。
            boolean showUnit = !unit.isEmpty() && !name.contains(unit);
            right = shortCount(Math.max(0, limit - amount)) + " / " + shortCount(limit)
                    + (showUnit ? " " + unit : "");
            color = ui.quotaColor(remaining);
        } else {
            right = NativeData.percent(remaining) + " 剩余";
            color = ui.quotaColor(remaining);
        }
        TextView rightView = ui.textColor(right, Ui.SP_CAPTION, color, true);
        rightView.setSingleLine(true);
        rightView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(rightView);
        box.addView(head);

        if (!unlimited) {
            // 条走剩余：剩余越多越满，0 时缩成红点
            box.addView(ui.quotaBar(remaining));
        }

        StringBuilder sub = new StringBuilder();
        String u = NativeData.until(reset);
        if (!u.isEmpty()) {
            sub.append(u).append("重置");
        }
        if (!runsOut.isEmpty()) {
            String ru = NativeData.until(runsOut);
            if (!ru.isEmpty()) {
                if (sub.length() > 0) {
                    sub.append(" · ");
                }
                sub.append("额度 ").append(ru).append("过期");
            }
        }
        if (sub.length() > 0) {
            TextView s = ui.text(sub.toString(), 10, M3.ON_SURFACE_VARIANT, false);
            s.setLayoutParams(ui.matchWrap(4));
            box.addView(s);
        }
        return box;
    }

    /** 大数缩写：200000000 → 200M（窄卡里必须缩，否则数字把标题顶没）。 */
    private String shortCount(double v) {
        long n = Math.round(v);
        if (n < 100_000) {
            if (v == Math.rint(v)) {
                return String.valueOf((long) v);
            }
            String s = I18n.format(java.util.Locale.US, "%.2f", v);
            while (s.endsWith("0")) {
                s = s.substring(0, s.length() - 1);
            }
            if (s.endsWith(".")) {
                s = s.substring(0, s.length() - 1);
            }
            return s;
        }
        return NativeData.tokens(n);
    }

    private View readAtLine(JSONObject q) {
        String readAt = NativeData.str(q, "readAt", "");
        String asOf = NativeData.str(q, "asOf", "");
        StringBuilder sb = new StringBuilder();
        boolean last = NativeData.flag(q, "last");
        if (!readAt.isEmpty()) {
            sb.append("读取于 ").append(NativeData.stamp(readAt));
        } else if (!asOf.isEmpty()) {
            sb.append("缓存于 ").append(NativeData.stamp(asOf));
        }
        if (sb.length() == 0) {
            sb.append("供应商没有给出读取时间");
        }
        if (last) {
            sb.append(" · 最近一次被调用");
        }
        TextView t = ui.text(sb.toString(), 10, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(8));
        return t;
    }

    // ------------------------------------------------------------------
    // 操作：刷新单个账号
    // ------------------------------------------------------------------

    private void refreshOne(String provider, String user, TextView button) {
        button.setText(I18n.t("刷新中…"));
        button.setEnabled(false);
        host.bg(() -> {
            String path = "/api/usage/quotas/refresh?provider="
                    + android.net.Uri.encode(provider);
            if (user != null && !user.isEmpty()) {
                path += "&user=" + android.net.Uri.encode(user);
            }
            MagpieApi.Result r = MagpieApi.post(host, path, "{}", 30000);
            host.post(() -> {
                // 恢复成创建时的文案：原来这里写死「刷新」，
                // 点一次之后按钮名就变了（刷新额度 → 刷新），看着像换了个按钮
                button.setText(I18n.t("刷新额度"));
                button.setEnabled(true);
                if (!r.ok()) {
                    I18n.toast(host, "刷新失败：" + r.why(),
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                I18n.toast(host, "已重新读取，正在重画…",
                        android.widget.Toast.LENGTH_SHORT).show();
                refresh(true);
            });
        });
    }

    // ------------------------------------------------------------------
    // 空态
    // ------------------------------------------------------------------

    private View emptyState() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.text("还没有账号", Ui.SP_SUBTITLE, M3.ON_SURFACE, true));
        TextView t = ui.text("magpie 的账号是「登录态」：Codex、Claude Code 这些客户端登录过，"
                        + "magpie 会接手它们已经登好的那份，所以这里通常直接就有东西。"
                        + "如果真的是空的，先去网页界面里加一个供应商或登录一个客户端。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(10));
        t.setLineSpacing(ui.dp(4), 1f);
        card.addView(t);

        LinearLayout go = ui.actionButton(0, "打开网页界面", 0);
        // 走统一漏斗，让「控制后台跳转浏览器」开关也管到这里
        go.setOnClickListener(v -> host.openWebViewFor(null));
        LinearLayout row = ui.row();
        row.setLayoutParams(ui.matchWrap(14));
        row.addView(go);
        card.addView(row);
        return card;
    }

    private View howToAdd() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.text("原生界面的边界", Ui.SP_BODY_LG, M3.ON_SURFACE, true));
        TextView t = ui.text("这一页只负责「看」和「重读额度」。加供应商、登录账号、改额度上限"
                        + "这些动作在网页界面里更完整，也更好操作。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setLayoutParams(ui.matchWrap(8));
        t.setLineSpacing(ui.dp(2), 1f);
        card.addView(t);
        return card;
    }

    private String kindName(String kind) {
        switch (kind) {
            case "plan":
                return "套餐";
            case "balance":
                return "余额";
            default:
                return "订阅";
        }
    }

    private int kindBg(String kind) {
        switch (kind) {
            case "plan":
                return M3.SECONDARY_CONTAINER;
            case "balance":
                return M3.TERTIARY_CONTAINER;
            default:
                return M3.PRIMARY_CONTAINER;
        }
    }

    private int kindFg(String kind) {
        switch (kind) {
            case "plan":
                return M3.ON_SECONDARY_CONTAINER;
            case "balance":
                return M3.ON_TERTIARY_CONTAINER;
            default:
                return M3.ON_PRIMARY_CONTAINER;
        }
    }
}
