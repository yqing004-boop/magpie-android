package com.magpie.android;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 「实时 · 网关正在做的决定」：magpie 网页路由页最上面那块。
 *
 * <p>数据来自 {@code GET /api/gateway/trace?after=<seq>&wait=1} 长轮询，
 * 见 {@link TraceSource}。
 */
final class LivePanel {

    private final NativeHome host;
    private final Ui ui;

    private final LinearLayout root;
    private final LinearLayout body;

    /** 三个运行态计数：请求 / 改道 / 错误，各自一格。 */
    private LinearLayout statRequests;
    private LinearLayout statRerouted;
    private LinearLayout statErrors;

    /** 最近一次 trace 的 totals（请求/改道/错误），底部计数用。 */
    private JSONObject lastTotals;

    private final TraceSource source = new TraceSource();

    /** 每次 trace 回来顺手转一份给别人（请求记录区要用同一批 routes）。 */
    private java.util.function.Consumer<JSONArray> forward;

    /**
     * 并发请求：同时显示最近若干条 route（网页那样），而不是只显示最后一条。
     * 以前 apply() 只挑 id 最大的一条重画，多个 agent/会话并发时每来一条就整块
     * 换成另一条 → 界面反复跳。现在按 route id 累积成列表、并列展示、可展开。
     */
    private static final int MAX_LIVE = 30;
    private static final long DONE_TTL_MS = 20_000L;
    private final java.util.LinkedHashMap<Long, Entry> entries = new java.util.LinkedHashMap<>();

    /** 组头「收起/展开」状态，跨多次 trace 刷新保持。 */
    private boolean treeCollapsed = false;
    /** 决策树里各供应商的展开/收起状态（key=provider id；在集合里=已收起）。 */
    private final java.util.Set<String> provCollapsed = new java.util.HashSet<>();

    private static final class Entry {
        long id;
        JSONObject route;
        long lastSeen;
        boolean done;
        long doneAt;
        boolean expanded;
    }

    LivePanel(NativeHome host, Ui ui) {
        this.host = host;
        this.ui = ui;

        root = ui.column();
        // 自己在该方向上必须 wrap：父级是竖直 LinearLayout 时，
        // MATCH_PARENT 会让几个子项平分整屏高度，中间凭空多出空白
        root.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean ruHeader = routeAnimStyle() && I18n.isRussian();
        // 俄语标题与三段样式切换器分行；原来同排抢宽，标题被挤到只剩窄竖条。
        LinearLayout head = ruHeader ? ui.column() : ui.row();
        if (routeAnimStyle()) {
            root.setBackground(ui.card(22));
            head.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(4));
            View title = PolishedViews.headLeft(ui, R.drawable.ic_route, "s",
                    "实时 · 网关正在做的决定");
            if (ruHeader) {
                head.addView(title, ui.matchWrap(0));
            } else {
                head.addView(title, ui.weight(1));
            }
        } else {
            head.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(2));
            head.addView(Pastel.sectionHeader(host, ui, R.drawable.ic_route,
                    "实时 · 网关正在做的决定", Pastel.TEAL, null), ui.weight(1));
        }
        if (routeAnimStyle()) {
            buildStyleSwitch(head);
        }
        root.addView(head, wrapLp());

        // 顶部只保留标题；「请求/改道/错误」计数与提示语都移到面板底部（见 syncBody/renderEmpty）。
        body = ui.column();
        body.setPadding(0, ui.dp(12), 0, 0);
        root.addView(body, wrapLp());

        renderEmpty();
    }

    // 路由主卡三种显示样式：0=时间线（当前）、1=冰蓝白（B1）、2=极光玻璃（B2）
    private static final String PREF_ROUTE_CARD = "route_card_style";
    private static final String KEY_ROUTE_CARD_MODE = "mode";
    private TextView[] styleSwitchBtns;

    private int styleMode() {
        try {
            int m = host.getSharedPreferences(PREF_ROUTE_CARD, 0)
                    .getInt(KEY_ROUTE_CARD_MODE, 0);
            return m >= 0 && m <= 2 ? m : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private void setStyleMode(int m) {
        try {
            host.getSharedPreferences(PREF_ROUTE_CARD, 0)
                    .edit().putInt(KEY_ROUTE_CARD_MODE, m).apply();
        } catch (Throwable ignored) {
        }
        paintStyleSwitch();
        lastRenderedSig = "";
        if (entries.isEmpty()) {
            renderEmpty();
        } else {
            syncBody();
        }
    }

    private void buildStyleSwitch(LinearLayout head) {
        final boolean ru = I18n.isRussian();
        LinearLayout track = ui.row();
        track.setGravity(Gravity.CENTER_VERTICAL);
        track.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999f));
        track.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
        // 俄语：分段控件只有一小条宽度，用短标签（Шкала / Синий / Сияние）；其它语言保持原词。
        String[] labels = I18n.isRussian()
                ? new String[]{"Шкала", "Синий", "Сияние"}
                : new String[]{"时间线", "冰蓝", "极光"};
        styleSwitchBtns = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int mode = i;
            TextView b = ui.text(labels[i], 10f, M3.ON_SURFACE_VARIANT, false);
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(ui.dp(7), ui.dp(4), ui.dp(7), ui.dp(4));
            b.setClickable(true);
            b.setFocusable(true);
            b.setOnClickListener(v -> {
                if (styleMode() != mode) {
                    setStyleMode(mode);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ru ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, ru ? 1f : 0f);
            if (!ru && i > 0) {
                lp.leftMargin = ui.dp(1);
            }
            track.addView(b, lp);
            styleSwitchBtns[i] = b;
        }
        LinearLayout.LayoutParams tlp = ru
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!ru) {
            tlp.leftMargin = ui.dp(8);
        } else {
            tlp.topMargin = ui.dp(8);
        }
        head.addView(track, tlp);
        paintStyleSwitch();
    }

    private void paintStyleSwitch() {
        if (styleSwitchBtns == null) {
            return;
        }
        int cur = styleMode();
        for (int i = 0; i < styleSwitchBtns.length; i++) {
            TextView b = styleSwitchBtns[i];
            if (b == null) {
                continue;
            }
            boolean on = i == cur;
            b.setTextColor(ui.col(on ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT));
            b.setBackground(on ? ui.round(ui.col(M3.PRIMARY), 999f) : null);
            b.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, on
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        }
    }

    /** 一格计数：上面大数字（tnum 等宽，数字跳不抖），下面小标签。 */
    private LinearLayout counterCell(String label, int valueRole) {
        LinearLayout box = ui.column();
        TextView v = ui.text("0", Ui.SP_SUBTITLE, valueRole, true);
        v.setFontFeatureSettings("tnum");
        box.addView(v);
        box.addView(ui.text(label, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false));
        return box;
    }

    /** 把某一格的大数字换掉；值没变就不动，避免每 26 秒重排一次。 */
    private void setCounter(LinearLayout cell, int value) {
        if (cell == null || cell.getChildCount() == 0) {
            return;
        }
        android.view.View v0 = cell.getChildAt(0);
        if (!(v0 instanceof TextView)) {
            return;
        }
        TextView v = (TextView) v0;
        String next = String.valueOf(value);
        if (!next.contentEquals(v.getText())) {
            v.setText(I18n.t(next));
        }
    }

    View view() {
        return root;
    }

    void setForward(java.util.function.Consumer<JSONArray> f) {
        this.forward = f;
    }

    void start() {
        source.start(host, new TraceSource.Sink() {
            @Override
            public void onTrace(JSONArray routes, JSONObject totals) {
                host.post(() -> {
                    apply(routes, totals);
                    if (forward != null && routes != null && routes.length() > 0) {
                        forward.accept(routes);
                    }
                });
            }

            @Override
            public void onError(String why) {
                // 网关没起来就保留上一帧，不刷屏
            }
        });
    }

    void stop() {
        source.stop();
    }

    private void apply(JSONArray routes, JSONObject totals) {
        if (totals != null) {
            lastTotals = totals;   // 底部计数用（顶部已不再显示）
        }
        long now = System.currentTimeMillis();
        if (routes != null) {
            for (int i = 0; i < routes.length(); i++) {
                JSONObject r = routes.optJSONObject(i);
                if (r == null) {
                    continue;
                }
                long id = r.optLong("id", 0);
                if (id <= 0) {
                    continue;
                }
                Entry e = entries.get(id);
                if (e == null) {
                    e = new Entry();
                    e.id = id;
                    entries.put(id, e);
                }
                e.route = r;
                e.lastSeen = now;
                if (NativeData.flag(r, "done")) {
                    e.done = true;
                    e.doneAt = now;
                } else {
                    e.done = false;
                }
            }
        }
        // 清掉完成已久（超过 TTL）的条目
        java.util.Iterator<java.util.Map.Entry<Long, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (e.done && now - e.doneAt > DONE_TTL_MS) {
                it.remove();
            }
        }
        // 超量：先淘汰已完成的，其次淘汰最旧的
        while (entries.size() > MAX_LIVE) {
            Long victim = null;
            for (java.util.Map.Entry<Long, Entry> en : entries.entrySet()) {
                if (en.getValue().done) {
                    victim = en.getKey();
                    break;
                }
            }
            if (victim == null) {
                for (Long k : entries.keySet()) {
                    victim = k;
                    break;
                }
            }
            entries.remove(victim);
        }
        scheduleRender();
    }

    /** 渲染是否已排队（节流用）。 */
    private boolean renderScheduled;

    /**
     * 合并渲染：一批数据只标记 dirty，200ms 内多次到达只重建一次。
     *
     * <p>原来每批 trace 都直接 syncBody() 整树重建（组头 + Agent 区 +
     * 完整决策树 + 内联上下文 + 计数）。流式请求、并发 agent 或频繁重试时
     * 主线程反复建树/测量，滚动和点击都卡，正在按压的 View 被替换还会丢反馈。
     */
    private void scheduleRender() {
        if (renderScheduled) {
            return;
        }
        renderScheduled = true;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            renderScheduled = false;
            try {
                syncBody();
            } catch (Throwable ignored) {
            }
        }, 200);
    }

    /** 当前并发：还在跑（done=false）的请求数，跨 agent / 会话统计。 */
    private int liveConcurrency() {
        int n = 0;
        for (Entry e : entries.values()) {
            if (!e.done) {
                n++;
            }
        }
        return n;
    }

    /**
     * 照 magpie 手机网页版：一条 featured route 渲染成一棵「分层决策树」——
     * 组头 + 策略说明 + Agent→magpie + 按 provider 分组的候选账号（可展开）+ 底部解释。
     * 取「最新进行中」的那条 route 作为 featured（都在跑就取最新一条）。
     */
    /** 上次渲染的签名：数据没变就跳过整树重建（原来每 200ms 必重建一次）。 */
    private String lastRenderedSig = "";

    private void syncBody() {
        if (entries.isEmpty()) {
            if (!lastRenderedSig.isEmpty()) {
                lastRenderedSig = "";
                renderEmpty();
            }
            return;
        }
        java.util.List<Entry> list = new java.util.ArrayList<>(entries.values());
        list.sort((a, b) -> Long.compare(b.id, a.id)); // 新的在上
        Entry feat = null;
        for (Entry e : list) {
            if (!e.done) {
                feat = e;
                break;
            }
        }
        if (feat == null) {
            feat = list.get(0);
        }
        // 数据签名：完全相同就不再重建视图，避免打断按压/焦点/读屏
        StringBuilder sigB = new StringBuilder();
        for (Entry e : list) {
            sigB.append(e.id).append('#')
                    .append(e.route == null ? "" : e.route.toString()).append(';');
        }
        String sig = sigB.toString();
        if (sig.equals(lastRenderedSig)) {
            return;
        }
        lastRenderedSig = sig;
        final JSONObject route = feat.route;
        final JSONObject group = NativeData.obj(route, "group");

        body.removeAllViews();

        // 主体容器：组头右侧的「收起/展开」控制它的显隐
        final LinearLayout main = ui.column();
        main.setLayoutParams(wrapLp());

        // 组头：<组名> · 启用 N 个        [收起/展开]
        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (routeAnimStyle()) {
            header.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(4));
        } else {
            header.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(4));
        }
        String grpName = groupName(group);
        int enabled = enabledCount(group, route);
        LinearLayout titleWrap = ui.row();
        titleWrap.setGravity(Gravity.CENTER_VERTICAL);
        TextView grpTitle = ui.text(grpName, Ui.SP_TITLE, M3.ON_SURFACE, true);
        grpTitle.setSingleLine(true);
        grpTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleWrap.addView(grpTitle);
        TextView grpCount = ui.text(" · 启用 " + enabled + " 个", Ui.SP_BODY_LG,
                M3.ON_SURFACE_VARIANT, false);
        grpCount.setSingleLine(true);
        titleWrap.addView(grpCount);
        header.addView(titleWrap, ui.weight(1));
        final TextView toggle = ui.text(treeCollapsed ? "展开" : "收起", Ui.SP_BODY, M3.PRIMARY, true);
        if (routeAnimStyle()) {
            toggle.setTextSize(11.5f);
            toggle.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            toggle.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), 10f,
                    ui.col(M3.OUTLINE_VARIANT), 1f));
            toggle.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));
        } else {
            toggle.setPadding(ui.dp(8), ui.dp(4), ui.dp(4), ui.dp(4));
        }
        header.addView(toggle);
        header.setClickable(true);
        main.setVisibility(treeCollapsed ? View.GONE : View.VISIBLE);
        header.setOnClickListener(v -> {
            treeCollapsed = !treeCollapsed;
            main.setVisibility(treeCollapsed ? View.GONE : View.VISIBLE);
            toggle.setText(I18n.t(treeCollapsed ? "展开" : "收起"));
        });
        body.addView(header, wrapLp());

        // 策略说明（方案 B 精简时放到组件下方的小字里，不再单独占一行）
        if (!routeAnimStyle()) {
            main.addView(policyNote(group));
        }
        // Agent → magpie
        java.util.LinkedHashMap<String, JSONObject> activeAgents = new java.util.LinkedHashMap<>();
        for (Entry en : list) {
            if (en.done) {
                continue;
            }
            String ag = NativeData.str(en.route, "agent", "");
            String key = ag.isEmpty() ? "?" : ag;
            if (!activeAgents.containsKey(key)) {
                activeAgents.put(key, en.route);
            }
        }
        java.util.List<JSONObject> agentRoutes = new java.util.ArrayList<>(activeAgents.values());
        if (agentRoutes.isEmpty()) {
            agentRoutes.add(route);   // 没有活跃请求时保留「等待请求」占位单卡
        }
        main.addView(agentToMagpie(agentRoutes, group));
        JSONArray triesTree = NativeData.arr(route, "tries");
        if (!routeAnimStyle()) {
            main.addView(connector(lastAnsweredId(triesTree) != null,
                    NativeData.flag(route, "done"), NativeData.num(route, "status")));
        }
        // 决策树（按 provider 分组）；polished（方案 B）走深色主卡 + 轻卡布局
        main.addView(decisionTree(route));
        if (routeAnimStyle()) {
            View sess = sessionContextSection(list);
            if (sess != null) {
                main.addView(sess, sess.getLayoutParams() == null
                        ? wrapLp() : sess.getLayoutParams());
            }
        }
        // 底部决策解释
        main.addView(bottomExplain(route));
        // 这条请求的上下文窗口已经在账号卡里内联展示（CtxInline），
        // 这里不再重复渲染底部那一条（所有主题同此处理）。
        // 底部计数：请求 / 改道 / 错误
        main.addView(bottomCounters());

        body.addView(main, wrapLp());
    }

    // ------------------------------------------------------------------
    // 分层决策树（Phase 1）
    // ------------------------------------------------------------------

    /** 玻璃(0)、仪器(2)、墨(3)、天光(4) 用新版路由卡片；原版(1) 保持经典布局。 */
    private boolean routeAnimStyle() {
        int idx = M3.themeIndex(host);
        return idx == 0 || idx >= 2;
    }

    private String groupName(JSONObject group) {
        if (group == null) {
            return "路由组";
        }
        String n = NativeData.str(group, "ref", NativeData.str(group, "name", ""));
        return n.isEmpty() ? "路由组" : n;
    }

    /** 启用数：优先 group.members 长度，否则用 order 里去重后的账号数。 */
    private int enabledCount(JSONObject group, JSONObject route) {
        if (group != null) {
            JSONArray m = NativeData.arr(group, "members");
            if (m.length() > 0) {
                return m.length();
            }
        }
        JSONArray order = NativeData.arr(route, "order");
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < order.length(); i++) {
            JSONObject w = order.optJSONObject(i);
            if (w != null) {
                String id = NativeData.str(w, "id", "");
                if (!id.isEmpty()) {
                    ids.add(id);
                }
            }
        }
        return ids.size();
    }

    private View policyNote(JSONObject group) {
        String routing = group == null ? "" : NativeData.str(group, "routing", "");
        TextView t = ui.text(routingExplain(routing), 11.5f, M3.ON_SURFACE_VARIANT, false);
        t.setLineSpacing(ui.dp(4), 1f);
        t.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        return t;
    }

    private String routingExplain(String routing) {
        String r = routing == null ? "" : routing.toLowerCase(java.util.Locale.US);
        if (r.contains("smart")) {
            return "智能：按可用额度、模型匹配与历史成功率综合排序，优先选能直接回答的账号。";
        }
        if (r.equals("order")) return "顺序优先：第一个账号一直回答，直到它不可用或失败，再按顺序换下一个。";
        if (r.equals("drain")) return "用尽切换：一个账号一直回答直到额度用尽，再切下一个；即使前一个额度重置了也不换回去。";
        if (r.equals("pace-drain")) return "到期前逐个用：先用每小时可剩余额度最多、快过期的账号，用完或失败后按同样规则选下一个。";
        if (r.equals("rotate")) return "轮流使用：每发一条新消息就换下一个账号轮转，同一轮里的工具调用仍留在原账号。";
        if (r.equals("usage")) return "余量多用优先：剩余可用额度最多的账号排前面（密钥按近期发送 token 数排序）。";
        if (r.equals("manual")) return "手动指定：所有请求都固定发往该组卡片上选定的模型。";
        if (r.equals("weight")) return "按权重：按各账号/密钥配置的权重比例分摊请求；失败的休息账号暂时跳过。";
        if (r.equals("free")) return "免费优先：优先使用不消耗订阅额度或积分的免费模型，免费模型不可用才用付费模型。";
        if (r.equals("cheap")) return "价格最低：优先使用当前每百万 token 价格最低的模型。";
        if (r.equals("expiring")) return "免费额度先用：优先使用免费套餐或快到期作废的免费额度，付费模型只在免费额度用尽后接手。";
        if (r.isEmpty() || r.contains("pace")) {
            return "额度优先：余额最先重置的账号排前面，避免额度在重置时作废；"
                    + "用到 90% 以上的留到其他都无法响应时才用；失败后休息中的排最后。";
        }
        return "路由策略：" + routing + "（按可用额度与匹配度排序，失败/暂停的排后面）。";
    }

    private String routingLabel(String routing) {
        String r = routing == null ? "" : routing.toLowerCase(java.util.Locale.US);
        if (r.isEmpty() || r.contains("pace")) return "额度优先";
        if (r.contains("smart")) return "智能";
        if (r.equals("order")) return "顺序优先";
        if (r.equals("drain")) return "用尽切换";
        if (r.equals("pace-drain")) return "到期前逐个用";
        if (r.equals("rotate")) return "轮流使用";
        if (r.equals("usage")) return "余量多用优先";
        if (r.equals("manual")) return "手动指定";
        if (r.equals("weight")) return "按权重";
        if (r.equals("free")) return "免费优先";
        if (r.equals("cheap")) return "价格最低";
        if (r.equals("expiring")) return "免费额度先用";
        return r;
    }

    /** 多个活跃 Agent 卡 竖排 → 各一条青色虚线 → 右侧一个 magpie 卡。 */
    private View agentToMagpie(java.util.List<JSONObject> routes, JSONObject group) {
        if (routeAnimStyle()) {
            return agentToMagpiePolished(routes, group);
        }
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(8));
        row.setLayoutParams(lp);

        LinearLayout left = ui.column();
        for (JSONObject r : routes) {
            String agent = NativeData.str(r, "agent", "");
            String model = NativeData.str(r, "model", "");
            String who = (agent == null || agent.isEmpty()) ? "等待请求" : NativeData.pretty(agent);
            LinearLayout lineRow = ui.row();
            lineRow.setGravity(Gravity.CENTER_VERTICAL);
            lineRow.addView(agentCard(who, model),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            RouteLines hl = new RouteLines(host, ui);
            hl.setHorizontal(true);
            hl.setDots(true);
            hl.setLive(NativeData.flag(r, "done") ? false : true, false);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ui.dp(32), ui.dp(22));
            hlp.gravity = Gravity.CENTER_VERTICAL;
            hlp.leftMargin = ui.dp(2);
            lineRow.addView(hl, hlp);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = ui.dp(12);
            left.addView(lineRow, rlp);
        }
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3f));

        LinearLayout mag = box(magpieNodeLabel(host),
                "magpie", null, true, false);
        String routing = group == null ? "" : NativeData.str(group, "routing", "");
        TextView chip = badge(routingLabel(routing),
                ui.col(M3.SECONDARY_CONTAINER), ui.col(M3.ON_SECONDARY_CONTAINER));
        LinearLayout.LayoutParams chlp = ui.wrap();
        chlp.topMargin = ui.dp(4);
        mag.addView(chip, chlp);
        row.addView(mag, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));
        return row;
    }

    /** 方案 C（淡蓝配色）：顶栏两个胶囊节点（Agent → magpie）+ 细虚线流动。 */
    private View agentToMagpiePolished(java.util.List<JSONObject> routes, JSONObject group) {
        if (styleMode() != 0) {
            return bPipeBar(routes, group);
        }
        LinearLayout wrap = ui.row();
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(10));
        wrap.setLayoutParams(lp);
        JSONObject r0 = routes.isEmpty() ? null : routes.get(0);
        String agent = r0 == null ? "" : NativeData.str(r0, "agent", "");
        String who = agent == null || agent.isEmpty() ? "等待请求" : NativeData.pretty(agent);
        String model = r0 == null ? "" : NativeData.str(r0, "model", "");
        String routing = effectiveRouting(r0, group);
        String rLabel = routingLabel(routing);
        wrap.addView(cNode(initialOf(who, "A"), who,
                model.isEmpty() ? "Agent" : shortModel(model), false, null, null),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        RouteAnim.DashLineView link = new RouteAnim.DashLineView(host);
        link.setColor(ui.col(M3.PRIMARY));
        link.setRunning(r0 != null && !NativeData.flag(r0, "done"));
        LinearLayout.LayoutParams linkLp = new LinearLayout.LayoutParams(ui.dp(46), ui.dp(10));
        linkLp.leftMargin = ui.dp(6);
        linkLp.rightMargin = ui.dp(6);
        wrap.addView(link, linkLp);
        // magpie 节点下方补「路由规则 ›」胶囊，点击弹出该规则的说明
        wrap.addView(cNode("M", "magpie", magpieNodeLabel(host), true, rLabel + " ›", v -> {
            showRoutingRuleDialog(routing, group);
        }),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return wrap;
    }

    /** 方案 C 的胶囊节点：小圆角图标 + 名称 + 副标题，淡蓝描边。 */
    private View cNode(String badgeText, String title, String sub, boolean primary,
                       String pillText, View.OnClickListener pillClick) {
        LinearLayout box = ui.row();
        box.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable boxBg = ui.roundStroke(primary ? ui.col(M3.PRIMARY_CONTAINER)
                        : ui.col(M3.SURFACE_CONTAINER_LOW), 18f,
                primary ? ui.col(M3.PRIMARY) : ui.col(M3.OUTLINE_VARIANT), primary ? 1.5f : 1f);
        box.setBackground(boxBg);
        box.setPadding(ui.dp(9), ui.dp(9), ui.dp(9), ui.dp(9));
        TextView ico = ui.text(badgeText == null || badgeText.isEmpty() ? "?" : badgeText,
                10.5f, primary ? M3.ON_PRIMARY : M3.ON_PRIMARY_CONTAINER, true);
        ico.setGravity(Gravity.CENTER);
        ico.setSingleLine(true);
        ico.setBackground(ui.round(ui.col(primary ? M3.PRIMARY : M3.PRIMARY_CONTAINER), 11f));
        box.addView(ico, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));
        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(8);
        TextView name = ui.text(title, 11.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);
        TextView st = ui.text(sub == null ? "" : sub, 9f, M3.ON_SURFACE_VARIANT, false);
        st.setSingleLine(true);
        st.setEllipsize(android.text.TextUtils.TruncateAt.END);
        st.setLayoutParams(ui.matchWrap(2));
        texts.addView(st);
        if (pillText != null && !pillText.isEmpty()) {
            TextView pill = ui.text(pillText, 9f, M3.SURFACE, true);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            pill.setBackground(ui.round(ui.col(M3.ON_SURFACE), 999f));
            pill.setPadding(ui.dp(7), ui.dp(3), ui.dp(7), ui.dp(3));
            LinearLayout.LayoutParams plp = ui.matchWrap(0);
            plp.topMargin = ui.dp(6);
            texts.addView(pill, plp);
            if (pillClick != null) {
                box.setClickable(true);
                box.setFocusable(true);
                Motion.press(box);
                box.setOnClickListener(pillClick);
            }
        }
        box.addView(texts, tlp);
        return box;
    }

    /** B1/B2 顶部三段流光管线：Agent → magpie → 路由组。 */
    private View bPipeBar(java.util.List<JSONObject> routes, JSONObject group) {
        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(18), ui.dp(6), ui.dp(18), ui.dp(12));
        wrap.setLayoutParams(lp);
        wrap.setBackground(ui.card(18));
        wrap.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(11));

        JSONObject r0 = routes.isEmpty() ? null : routes.get(0);
        String agent = r0 == null ? "" : NativeData.str(r0, "agent", "");
        String who = agent == null || agent.isEmpty() ? "等待请求" : NativeData.pretty(agent);
        // 只有请求还在进行时，管线才流动；完成后停成静态虚线，避免像还在跑
        boolean livePipe = r0 != null && !NativeData.flag(r0, "done");
        String model = r0 == null ? "" : NativeData.str(r0, "model", "");
        String routing = effectiveRouting(r0, group);
        int enabled = r0 == null ? 1 : Math.max(1, enabledCount(group, r0));
        JSONObject pickW = pickedOrderItem(r0);
        String provKey = pickW == null ? "" : NativeData.str(pickW, "provider",
                NativeData.str(pickW, "name", ""));
        String provTitle = (pickW == null || provKey.isEmpty())
                ? "路由组" : providerDisplay(provKey, pickW);
        String provSub = pickW == null ? "" : shortModel(NativeData.str(pickW, "model", ""));
        if (provSub == null || provSub.isEmpty()) {
            provSub = groupName(group);
        }

        LinearLayout nodesRow = ui.row();
        nodesRow.setGravity(Gravity.TOP);
        nodesRow.addView(pipeNode(initialOf(who, "A"), who,
                model.isEmpty() ? "Agent" : shortModel(model), false, 0),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        RouteAnim.ConnectorBarView c1 = new RouteAnim.ConnectorBarView(host);
        c1.setColors(ui.col(M3.PRIMARY), ui.col(M3.OUTLINE_VARIANT));
        c1.setRunning(livePipe);
        LinearLayout.LayoutParams c1lp = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(14));
        c1lp.topMargin = ui.dp(13);
        c1lp.leftMargin = ui.dp(2);
        c1lp.rightMargin = ui.dp(2);
        nodesRow.addView(c1, c1lp);
        nodesRow.addView(pipeAppNode("magpie", routingLabel(routing)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        RouteAnim.ConnectorBarView c2 = new RouteAnim.ConnectorBarView(host);
        c2.setColors(ui.col(M3.PRIMARY), ui.col(M3.OUTLINE_VARIANT));
        c2.setRunning(livePipe);
        LinearLayout.LayoutParams c2lp = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(14));
        c2lp.topMargin = ui.dp(13);
        c2lp.leftMargin = ui.dp(2);
        c2lp.rightMargin = ui.dp(2);
        nodesRow.addView(c2, c2lp);
        nodesRow.addView(pipeProviderNode(r0, provTitle, provSub),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(nodesRow, wrapLp());

        LinearLayout note = ui.row();
        note.setGravity(Gravity.CENTER_VERTICAL);
        String modelLine = model == null || model.isEmpty() ? " " : model;
        String effort = NativeData.effortLabel(r0);
        if (effort != null && !effort.isEmpty()) {
            modelLine = modelLine + " • " + effort;
        }
        TextView leftNote = ui.text(modelLine,
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        leftNote.setSingleLine(true);
        leftNote.setEllipsize(android.text.TextUtils.TruncateAt.END);
        note.addView(leftNote, ui.weight(1));
        TextView rightNote = ui.mono(magpieNodeLabel(host), Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
        rightNote.setSingleLine(true);
        note.addView(rightNote);
        LinearLayout.LayoutParams nlp = ui.matchWrap(0);
        nlp.topMargin = ui.dp(10);
        wrap.addView(note, nlp);
        return wrap;
    }

    /** 当前生效的路由方式：先看组配置，缺失时取 order 第一项的 provider routing。 */
    private String effectiveRouting(JSONObject route, JSONObject group) {
        String r = group == null ? "" : NativeData.str(group, "routing", "");
        if (r != null && !r.isEmpty()) {
            return r;
        }
        JSONArray order = route == null ? null : NativeData.arr(route, "order");
        if (order != null) {
            for (int i = 0; i < order.length(); i++) {
                JSONObject w = order.optJSONObject(i);
                if (w != null) {
                    String wr = NativeData.str(w, "routing", "");
                    if (!wr.isEmpty()) {
                        return wr;
                    }
                }
            }
        }
        return "";
    }

    private void showRoutingRuleDialog(String routing, JSONObject group) {
        String title = "路由规则：" + routingLabel(routing);
        String body = routingExplain(routing);
        String grp = groupName(group);
        if (grp != null && !grp.isEmpty() && !"路由组".equals(grp)) {
            body = body + "\n\n" + I18n.t("当前分组：") + grp;
        }
        PopDialogs.centerCard(host, ui, title, null, body, I18n.t("知道了"), null, null);
    }

    /** 方案 B 的一个管线节点：圆角小方块 + 名称 + 副标题。 */
    private View pipeNode(String badgeText, String title, String sub, boolean primary, int kind) {
        TextView bubble = ui.text(badgeText == null || badgeText.isEmpty() ? "?" : badgeText,
                14f, primary ? M3.ON_PRIMARY : (kind == 1 ? M3.ON_TERTIARY_CONTAINER : M3.PRIMARY), true);
        bubble.setGravity(Gravity.CENTER);
        bubble.setSingleLine(true);
        bubble.setBackground(ui.round(ui.col(primary ? M3.PRIMARY
                : (kind == 1 ? M3.TERTIARY_CONTAINER : M3.SURFACE_CONTAINER_HIGH)), 13f));
        return pipeNodeWithBubble(bubble, title, sub);
    }

    /** 中间节点：用 App 图标（随深浅主题切换）。 */
    private View pipeAppNode(String title, String sub) {
        android.widget.ImageView iv = new android.widget.ImageView(host);
        iv.setImageResource(appLogoRes());
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setContentDescription(I18n.t("Magpie 图标"));
        return pipeNodeWithBubble(iv, title, sub);
    }

    /** 路由组节点：显示当前选中供应商的图标；没有图标就显示供应商名首字母。 */
    private View pipeProviderNode(JSONObject route, String title, String sub) {
        JSONObject w = pickedOrderItem(route);
        String provKey = w == null ? "" : NativeData.str(w, "provider",
                NativeData.str(w, "name", ""));
        String iconName = w == null ? "" : NativeData.str(w, "icon", "");
        String name = (w == null || provKey.isEmpty())
                ? sub : providerDisplay(provKey, w);
        android.graphics.drawable.Drawable icon = null;
        if (w != null) {
            icon = ProviderIcons.drawable(host,
                    iconName,
                    NativeData.str(w, "provider", ""),
                    NativeData.str(w, "preset", ""));
        }
        if (icon == null && !provKey.isEmpty()) {
            icon = ProviderIcons.drawable(host, "", provKey, "");
        }
        if (icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(host);
            iv.setImageDrawable(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            return pipeNodeWithBubble(iv, title, sub);
        }
        String dynIcon = iconName.isEmpty() ? provKey : iconName;
        return pipeNodeWithBubble(KernelIcons.tileLetter(host, ui, dynIcon, name, 40),
                title, sub);
    }

    private View pipeNodeWithBubble(View bubble, String title, String sub) {
        LinearLayout col = ui.column();
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(0, 0, 0, 0);
        col.addView(bubble, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        TextView name = ui.text(title, 11f, M3.ON_SURFACE, true);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name, ui.matchWrap(6));
        TextView subTv = ui.text(sub == null ? "" : sub, 9f,
                M3.ON_SURFACE_VARIANT, false);
        subTv.setGravity(Gravity.CENTER);
        subTv.setSingleLine(true);
        subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(subTv, ui.matchWrap(2));
        return col;
    }

    /** 当前回答/排首位的供应商 order 项；都没有时 null。 */
    private JSONObject pickedOrderItem(JSONObject route) {
        if (route == null) {
            return null;
        }
        JSONArray order = NativeData.arr(route, "order");
        if (order.length() == 0) {
            return null;
        }
        String answeredId = lastAnsweredId(NativeData.arr(route, "tries"));
        if (answeredId != null && !answeredId.isEmpty()) {
            for (int i = 0; i < order.length(); i++) {
                JSONObject w = order.optJSONObject(i);
                if (w != null && answeredId.equals(NativeData.str(w, "id", ""))) {
                    return w;
                }
            }
        }
        return order.optJSONObject(0);
    }

    /** App 图标：与 NativeHome 顶栏一致，按页面底色亮度选深浅版。 */
    private int appLogoRes() {
        int c = ui.pageBg();
        int lum = (((c >> 16) & 0xFF) * 299 + ((c >> 8) & 0xFF) * 587
                + (c & 0xFF) * 114) / 1000;
        return lum < 128 ? R.drawable.ic_header_logo_dark : R.drawable.ic_launcher_legacy;
    }

    private static String initialOf(String s, String fallback) {
        if (s == null) {
            return fallback;
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return fallback;
        }
        return t.length() >= 2 ? t.substring(0, 2).toUpperCase(java.util.Locale.US)
                : t.toUpperCase(java.util.Locale.US);
    }

    /** 网页样式的 Agent 卡：● 名称 + 模型（等宽小字），圆角居中，无抬头。 */
    private LinearLayout agentCard(String name, String model) {
        LinearLayout box = ui.column();
        // 和全站卡片统一：白底 + 发丝边 + 大圆角
        box.setBackground(ui.card(16));
        if (ui.style.elevationDp > 0) {
            box.setElevation(ui.dp(2));
        }
        box.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout nameRow = ui.row();
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        nameRow.addView(dot(M3.PRIMARY, 7));
        TextView n = ui.text(name, Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = ui.wrap();
        nlp.leftMargin = ui.dp(8);
        nameRow.addView(n, nlp);
        box.addView(nameRow);

        if (model != null && !model.isEmpty()) {
            String shown = model;
            int slash = model.indexOf('/');
            if (model.length() > 24 && slash > 0) {
                // 长模型名在 "/" 处折两行，前缀（provider）完整可见
                shown = model.substring(0, slash + 1) + "\n" + model.substring(slash + 1);
            }
            TextView m = ui.mono(shown, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
            m.setSingleLine(false);
            m.setMaxLines(2);
            m.setEllipsize(android.text.TextUtils.TruncateAt.END);
            m.setGravity(Gravity.CENTER);
            m.setLayoutParams(ui.matchWrap(6));
            box.addView(m);
        }
        return box;
    }

    /** 决策树主体：order[] 按 provider 分组，每组一行供应商 + 其下可展开的账号行。 */
    private View decisionTree(JSONObject route) {
        if (routeAnimStyle()) {
            return decisionTreeB(route);
        }
        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(ui.polished ? 18 : 16), ui.dp(8), ui.dp(ui.polished ? 18 : 16), ui.dp(2));
        wrap.setLayoutParams(lp);

        JSONArray order = NativeData.arr(route, "order");
        if (order.length() == 0) {
            return wrap;
        }
        JSONArray tries = NativeData.arr(route, "tries");
        String answeredId = lastAnsweredId(tries);

        java.util.LinkedHashMap<String, java.util.List<JSONObject>> byProv =
                new java.util.LinkedHashMap<>();
        for (int i = 0; i < order.length(); i++) {
            JSONObject w = order.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String prov = NativeData.str(w, "provider", "");
            if (prov.isEmpty()) {
                prov = NativeData.str(w, "name", "");
            }
            if (prov.isEmpty()) {
                prov = "?";
            }
            java.util.List<JSONObject> g = byProv.get(prov);
            if (g == null) {
                g = new java.util.ArrayList<>();
                byProv.put(prov, g);
            }
            g.add(w);
        }

        int shown = 0;
        for (java.util.Map.Entry<String, java.util.List<JSONObject>> e : byProv.entrySet()) {
            if (shown >= 10) {
                break;
            }
            wrap.addView(providerRow(route, e.getKey(), e.getValue(), tries, answeredId));
            shown++;
        }
        return wrap;
    }

    /** 方案 B：深色速度主卡（当前回答供应商）+ 其余供应商轻卡。 */
    private View decisionTreeB(JSONObject route) {
        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(18), ui.dp(0), ui.dp(18), ui.dp(4));
        wrap.setLayoutParams(lp);

        JSONArray order = NativeData.arr(route, "order");
        if (order.length() == 0) {
            return wrap;
        }
        JSONArray tries = NativeData.arr(route, "tries");
        String answeredId = lastAnsweredId(tries);

        java.util.LinkedHashMap<String, java.util.LinkedHashMap<String, java.util.List<JSONObject>>> byProv =
                new java.util.LinkedHashMap<>();
        for (int i = 0; i < order.length(); i++) {
            JSONObject w = order.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String prov = NativeData.str(w, "provider", "");
            if (prov.isEmpty()) {
                prov = NativeData.str(w, "name", "");
            }
            if (prov.isEmpty()) {
                prov = "?";
            }
            String id = NativeData.str(w, "id", "");
            if (id.isEmpty()) {
                id = "?";
            }
            java.util.LinkedHashMap<String, java.util.List<JSONObject>> groups = byProv.get(prov);
            if (groups == null) {
                groups = new java.util.LinkedHashMap<>();
                byProv.put(prov, groups);
            }
            java.util.List<JSONObject> same = groups.get(id);
            if (same == null) {
                same = new java.util.ArrayList<>();
                groups.put(id, same);
            }
            same.add(w);
        }

        String pickProv = null;
        String pickId = null;
        java.util.List<JSONObject> pickItems = null;
        for (java.util.Map.Entry<String, java.util.LinkedHashMap<String, java.util.List<JSONObject>>> pe
                : byProv.entrySet()) {
            for (java.util.Map.Entry<String, java.util.List<JSONObject>> ae : pe.getValue().entrySet()) {
                if (ae.getKey() != null && ae.getKey().equals(answeredId)) {
                    pickProv = pe.getKey();
                    pickId = ae.getKey();
                    pickItems = ae.getValue();
                    break;
                }
            }
            if (pickItems != null) {
                break;
            }
        }
        if (pickItems == null) {
            java.util.Map.Entry<String, java.util.LinkedHashMap<String, java.util.List<JSONObject>>> pe =
                    byProv.entrySet().iterator().next();
            java.util.Map.Entry<String, java.util.List<JSONObject>> ae =
                    pe.getValue().entrySet().iterator().next();
            pickProv = pe.getKey();
            pickId = ae.getKey();
            pickItems = ae.getValue();
        }

        if (styleMode() != 0) {
            // B1/B2：上方流光管线（agentToMagpiePolished 已画），这里放速度主卡 + 上下文 + 双列其它供应商
            View hero = bHeroCard(route, pickProv, pickItems, tries, answeredId);
            LinearLayout.LayoutParams hlp = ui.matchWrap(0);
            wrap.addView(hero, hlp);
            try {
                View ctx = CtxInline.inline((android.app.Activity) host, ui, route);
                LinearLayout.LayoutParams clp = ui.matchWrap(0);
                clp.topMargin = ui.dp(8);
                wrap.addView(ctx, clp);
            } catch (Throwable ignored) {
            }
            LinearLayout grid = null;
            int col = 0;
            for (java.util.Map.Entry<String, java.util.LinkedHashMap<String, java.util.List<JSONObject>>> pe
                    : byProv.entrySet()) {
                for (java.util.Map.Entry<String, java.util.List<JSONObject>> ae : pe.getValue().entrySet()) {
                    if (pe.getKey().equals(pickProv) && ae.getKey().equals(pickId)) {
                        continue;
                    }
                    if (grid == null || col == 0) {
                        grid = ui.row();
                        grid.setGravity(Gravity.TOP);
                        LinearLayout.LayoutParams glp = ui.matchWrap(0);
                        glp.topMargin = ui.dp(10);
                        wrap.addView(grid, glp);
                    }
                    View card = bOtherCard(route, pe.getKey(), ae.getValue());
                    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cp.leftMargin = col == 1 ? ui.dp(8) : 0;
                    cp.rightMargin = col == 0 ? ui.dp(8) : 0;
                    grid.addView(card, cp);
                    col++;
                    if (col == 2) {
                        col = 0;
                    }
                }
            }
            if (grid != null && col == 1) {
                View filler = new View(host);
                LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                        0, ui.dp(1), 1f);
                fp.leftMargin = ui.dp(8);
                grid.addView(filler, fp);
            }
            return wrap;
        }

        // 时间线（当前默认）：流光竖线 + 节点圆点 + 当前回答浅蓝框 + 其余候选轻行
        FrameLayout timeline = new FrameLayout(host);
        LinearLayout tContent = ui.column();
        timeline.addView(tContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        RouteAnim.TimelineView rail = new RouteAnim.TimelineView(host);
        rail.setColors(ui.col(M3.OUTLINE_VARIANT), ui.col(M3.PRIMARY));
        FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(
                ui.dp(3), ViewGroup.LayoutParams.MATCH_PARENT);
        railLp.leftMargin = ui.dp(18);
        railLp.topMargin = ui.dp(18);
        railLp.bottomMargin = ui.dp(22);
        timeline.addView(rail, railLp);

        tContent.addView(timelineRow(bHeroCard(route, pickProv, pickItems, tries, answeredId), true), wrapLp());
        // 当前请求的上下文窗口入口，挂在时间线下方
        LinearLayout ctxWrap = ui.column();
        ctxWrap.setPadding(ui.dp(40), 0, 0, 0);
        try {
            ctxWrap.addView(CtxInline.inline((android.app.Activity) host, ui, route));
        } catch (Throwable ignored) {
        }
        tContent.addView(ctxWrap, wrapLp());

        for (java.util.Map.Entry<String, java.util.LinkedHashMap<String, java.util.List<JSONObject>>> pe
                : byProv.entrySet()) {
            for (java.util.Map.Entry<String, java.util.List<JSONObject>> ae : pe.getValue().entrySet()) {
                if (pe.getKey().equals(pickProv) && ae.getKey().equals(pickId)) {
                    continue;
                }
                tContent.addView(timelineRow(bOtherCard(route, pe.getKey(), ae.getValue()), false), wrapLp());
            }
        }
        wrap.addView(timeline, wrapLp());
        return wrap;
    }

    /** 时间线的一行：左侧 40dp 指示列（圆点）+ 右侧内容。 */
    private View timelineRow(View content, boolean active) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        LinearLayout indicator = ui.column();
        indicator.setGravity(Gravity.CENTER_HORIZONTAL);
        View dot = new View(host);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(ui.col(active ? M3.PRIMARY : M3.OUTLINE_VARIANT));
        dot.setBackground(dg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13));
        dlp.topMargin = ui.dp(20);
        indicator.addView(dot, dlp);
        row.addView(indicator, new LinearLayout.LayoutParams(ui.dp(40), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.bottomMargin = ui.dp(14);
        row.addView(content, clp);
        return row;
    }

    /** 方案 B 深色主卡：当前回答供应商的速度、2×2 额度、回答状态。 */
    private View bHeroCard(JSONObject route, String provKey, java.util.List<JSONObject> items,
                           JSONArray tries, String answeredId) {
        final JSONObject w0 = items.get(0);
        String label;
        try {
            label = providerDisplay(provKey, w0);
        } catch (Throwable t) {
            label = provKey == null || provKey.isEmpty() ? "Provider" : provKey;
        }
        final String model = shortModel(NativeData.str(w0, "model", ""));
        final boolean done = NativeData.flag(route, "done");
        final int status = NativeData.num(route, "status");
        final JSONObject rest = activeRest(w0, tries);
        final boolean restNow = rest != null;
        JSONObject failedTryObj = null;
        {
            java.util.Set<String> oneId = new java.util.HashSet<>();
            oneId.add(NativeData.str(w0, "id", ""));
            JSONObject lt = lastTryOf(oneId, tries);
            if (lt != null && NativeData.flag(lt, "done")
                    && (NativeData.num(lt, "status") >= 400 || !NativeData.str(lt, "fail", "").isEmpty())) {
                failedTryObj = lt;
            }
        }
        final JSONObject failedTry = failedTryObj;
        final boolean failedNow = restNow || failedTry != null;
        final int mode = styleMode();

        LinearLayout card = ui.column();
        card.setBackground(heroDrawable(failedNow, mode));
        card.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(12));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = ui.text(label, 13.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String tagText;
        int tagRole;
        if (restNow) {
            tagText = "暂停恢复中";
            tagRole = M3.ERROR;
        } else if (failedNow && !done) {
            tagText = "失败 · 重试中";
            tagRole = M3.ERROR;
        } else if (!done) {
            tagText = "首选 · 回答中";
            tagRole = M3.ON_PRIMARY_CONTAINER;
        } else if (status >= 400) {
            tagText = "首选 · 失败";
            tagRole = M3.ERROR;
        } else {
            tagText = "首选 · 已答";
            tagRole = M3.ON_PRIMARY_CONTAINER;
        }
        TextView tag = ui.text(tagText, 9.5f, tagRole, true);
        if (!failedNow && mode == 2 && !M3.dark(host)) {
            tag.setTextColor(0xFF6D28D9);
        }
        tag.setSingleLine(true);
        tag.setBackground(ui.round(tagBgColor(failedNow, mode), 999f));
        tag.setPadding(ui.dp(7), ui.dp(3), ui.dp(7), ui.dp(3));
        LinearLayout.LayoutParams tagLp = ui.wrap();
        tagLp.leftMargin = ui.dp(6);
        top.addView(tag, tagLp);

        if (!model.isEmpty()) {
            TextView mt = ui.text(model, 9.5f, M3.ON_SURFACE_VARIANT, false);
            mt.setSingleLine(true);
            mt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = ui.wrap();
            mlp.leftMargin = ui.dp(8);
            top.addView(mt, mlp);
        }
        card.addView(top);

        // 具体使用的账号/密钥（一个供应商有多个账号或密钥时，直接看出本次用的是哪一个）
        String who = NativeData.str(w0, "who", "");
        if (who.isEmpty()) {
            who = NativeData.str(w0, "user", "");
        }
        if (!who.isEmpty()) {
            String kind = NativeData.str(w0, "kind", "");
            String accLabel = "key".equals(kind) ? I18n.t("密钥") : I18n.t("账号");
            LinearLayout accRow = ui.row();
            accRow.setGravity(Gravity.CENTER_VERTICAL);
            accRow.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOW), 9f));
            accRow.setPadding(ui.dp(9), ui.dp(3), ui.dp(10), ui.dp(3));
            TextView lb = ui.text(accLabel, 10f, M3.ON_SURFACE_VARIANT, false);
            accRow.addView(lb);
            TextView val = ui.text(who, 11f, M3.ON_SURFACE, true);
            val.setSingleLine(true);
            val.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            val.setMaxWidth(ui.dp(190));
            LinearLayout.LayoutParams vlp = ui.wrap();
            vlp.leftMargin = ui.dp(7);
            accRow.addView(val, vlp);
            String plan = NativeData.str(w0, "plan", "");
            if (plan != null && !plan.isEmpty()) {
                TextView pl = ui.text(plan, 9.5f, M3.ON_SURFACE_VARIANT, false);
                pl.setSingleLine(true);
                LinearLayout.LayoutParams plp = ui.wrap();
                plp.leftMargin = ui.dp(7);
                accRow.addView(pl, plp);
            }
            LinearLayout.LayoutParams alpl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alpl.topMargin = ui.dp(8);
            card.addView(accRow, alpl);
        }

        long speed = speedOf(route);
        if (mode != 0) {
            // B1 / B2 大号输出速度 + 右侧均衡器跳动
            LinearLayout mid = ui.row();
            mid.setGravity(Gravity.BOTTOM);
            LinearLayout.LayoutParams midLp = ui.matchWrap(0);
            midLp.topMargin = ui.dp(12);
            TextView lab = ui.text("输出速度", 10.5f, M3.ON_SURFACE_VARIANT, false);
            mid.addView(lab);
            TextView num;
            if (M3.dark(host)) {
                num = ui.text(speed > 0 ? String.valueOf(speed) : "—", 34f, M3.PRIMARY, true);
            } else if (mode == 2) {
                num = ui.textColor(speed > 0 ? String.valueOf(speed) : "—", 34f, 0xFF3B36E0, true);
            } else {
                num = ui.text(speed > 0 ? String.valueOf(speed) : "—", 34f, M3.PRIMARY, true);
            }
            num.setFontFeatureSettings("tnum");
            LinearLayout.LayoutParams numLp = ui.wrap();
            numLp.leftMargin = ui.dp(10);
            mid.addView(num, numLp);
            TextView unit = ui.text(" token/秒", 11.5f, M3.ON_SURFACE_VARIANT, false);
            LinearLayout.LayoutParams ulp = ui.wrap();
            ulp.leftMargin = ui.dp(6);
            ulp.bottomMargin = ui.dp(3);
            mid.addView(unit, ulp);
            mid.addView(new View(host), ui.weight(1));
            RouteAnim.EqView eq = new RouteAnim.EqView(host);
            if (mode == 2) {
                eq.setColors(M3.dark(host) ? ui.col(M3.PRIMARY) : 0xFF34D399,
                        M3.dark(host) ? ui.col(M3.PRIMARY) : 0xFF6366F1);
            } else {
                eq.setColors(M3.dark(host) ? ui.col(M3.PRIMARY) : 0xFF5EC2FF, ui.col(M3.PRIMARY));
            }
            // 只有还在生成时才跳；请求结束后柱子静止（速度数字仍保留）
            eq.setRunning(!done);
            LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(ui.dp(58), ui.dp(34));
            eqLp.leftMargin = ui.dp(10);
            eqLp.bottomMargin = ui.dp(2);
            mid.addView(eq, eqLp);
            card.addView(mid, midLp);
        }

        // 2×2 额度格：只有 1 项时独占整行（不再补一个隐形占位格留出半屏空白）；
        // 奇数项收尾时最后一格同样撑满整行。
        if (!items.isEmpty()) {
            LinearLayout row = null;
            int col = 0;
            int max = Math.min(items.size(), 4);
            for (int i = 0; i < max; i++) {
                boolean fullRow = max == 1 || (max % 2 == 1 && i == max - 1);
                if (row == null || col == 0) {
                    row = ui.row();
                    LinearLayout.LayoutParams rlp = ui.matchWrap(0);
                    rlp.topMargin = ui.dp(12);
                    card.addView(row, rlp);
                }
                View stat = bQuotaStat(items.get(i));
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (!fullRow) {
                    sp.leftMargin = col == 1 ? ui.dp(5) : 0;
                    sp.rightMargin = col == 0 ? ui.dp(5) : 0;
                }
                row.addView(stat, sp);
                col++;
                if (col == 2) {
                    col = 0;
                }
            }
        }

        // 底部回答 / 失败状态（优先显示休息/报错信息，与后台一致）
        LinearLayout ans = ui.row();
        ans.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams alp = ui.matchWrap(0);
        alp.topMargin = ui.dp(12);
        RouteAnim.PulseDotView dot = new RouteAnim.PulseDotView(host);
        dot.setColor(failedNow || (done && status >= 400) ? ui.col(M3.ERROR) : ui.col(M3.PRIMARY));
        ans.addView(dot, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
        String ansText;
        String tail = "";
        if (restNow) {
            ansText = restSay(rest);
            if (!done) {
                tail = I18n.t("稍后重试");
            }
        } else if (failedTry != null) {
            int st = NativeData.num(failedTry, "status");
            String fw = failWord(NativeData.str(failedTry, "fail", ""), rest);
            ansText = (st > 0 ? st + " · " : "") + fw;
            if (!done) {
                tail = I18n.t("稍后重试");
            }
        } else if (!done) {
            ansText = "回答中…";
            tail = answeringTail(route);
            if (tail != null && tail.startsWith(" · ")) {
                tail = tail.substring(3);
            }
            if (tail == null || tail.isEmpty()) {
                tail = speed > 0 ? speed + " token/秒" : "";
            }
        } else if (status >= 400) {
            ansText = "回答失败 " + status;
        } else {
            ansText = "回答完成";
            tail = speed > 0 ? speed + " token/秒" : "";
        }
        boolean redState = failedNow || (done && status >= 400);
        TextView at = ui.text(ansText, 11.5f, redState ? M3.ERROR : M3.PRIMARY, true);
        at.setSingleLine(true);
        at.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams atlp = ui.wrap();
        atlp.leftMargin = ui.dp(6);
        ans.addView(at, atlp);
        if (!tail.isEmpty()) {
            TextView rt = ui.text(tail, 9.5f, M3.ON_SURFACE_VARIANT, false);
            rt.setSingleLine(true);
            rt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(8);
            ans.addView(rt, rlp);
        }
        // 同一行右侧：当前并发（灰细体，不抢回答状态的注意力）
        ans.addView(new View(host), ui.weight(1));
        TextView conc = ui.text(I18n.t("当前并发：") + liveConcurrency(),
                9.5f, M3.ON_SURFACE_VARIANT, false);
        conc.setSingleLine(true);
        conc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ans.addView(conc, ui.wrap());
        card.addView(ans, alp);
        ui.clickable(card, heroDrawable(failedNow, mode));
        final JSONObject mine = route;
        card.setOnClickListener(v -> {
            if (mine != null) {
                CtxSheet.show((android.app.Activity) host, ui, mine);
            }
        });
        return card;
    }

    private GradientDrawable heroDrawable(boolean failedNow, int mode) {
        if (failedNow) {
            return ui.roundStroke(ui.col(M3.ERROR_CONTAINER), 20f, ui.col(M3.ERROR), 1.5f);
        }
        if (mode == 1 && !M3.dark(host)) {
            return ui.roundStroke(0xFFFFFFFF, 20f, 0xFFCFE3FF, 1.5f);
        }
        if (mode == 2 && !M3.dark(host)) {
            GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFFEAF2FF, 0xFFF4EEFF, 0xFFE9FBF2});
            gd.setCornerRadius(ui.dp(20));
            gd.setStroke(ui.dp(1.5f), 0xFFDFD8FA);
            return gd;
        }
        return ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 20f, ui.col(M3.PRIMARY), 1.5f);
    }

    private int tagBgColor(boolean failedNow, int mode) {
        if (failedNow) {
            return ui.col(M3.SURFACE_CONTAINER_LOWEST);
        }
        if (mode != 0 && !M3.dark(host)) {
            return mode == 2 ? 0xFFECE4FF : 0xFFDCEBFF;
        }
        return ui.col(M3.SURFACE_CONTAINER_LOWEST);
    }

    /** 主卡里的一格额度：白底小格 + 进度条（按当前显示样式换渐变）。 */
    private View bQuotaStat(JSONObject w) {
        LinearLayout box = ui.column();
        int mode = styleMode();
        if (mode != 0 && !M3.dark(host)) {
            int fillBg = mode == 1 ? 0xFFF5F9FF : 0xFFFFFFFF;
            int line = mode == 1 ? 0xFFE3EEFF : 0xFFFFFFFF;
            box.setBackground(ui.roundStroke(fillBg, 12f, line, 1f));
        } else {
            box.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12f));
        }
        box.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(7));

        double used = NativeData.dec(w, "used");
        double amount = NativeData.dec(w, "amount");
        double limit = NativeData.dec(w, "limit");
        double remain = Math.max(0, Math.min(100, 100.0 - used));
        String unit = Zh.of(NativeData.str(w, "unit", ""));
        String label = unit.isEmpty() ? "额度" : unit;
        if (label.length() > 12) {
            label = label.substring(0, 12) + "…";
        }
        if (w.has("balance") && !w.isNull("balance")) {
            label = unit.isEmpty() ? I18n.t("余额") : unit + I18n.t("余额");
        }

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView lt = ui.text(label, 9.5f, M3.ON_SURFACE_VARIANT, false);
        lt.setSingleLine(true);
        lt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(lt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pct = ui.text(Math.round(remain) + "%", 11f, M3.PRIMARY, true);
        pct.setFontFeatureSettings("tnum");
        top.addView(pct);
        box.addView(top, wrapLp());

        LinearLayout track = new LinearLayout(host);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999f));
        LinearLayout.LayoutParams tlp = ui.matchWrap(0);
        tlp.topMargin = ui.dp(6);
        View fill = new View(host);
        if (mode != 0 && !M3.dark(host)) {
            GradientDrawable fg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    mode == 2 ? new int[]{0xFF6366F1, 0xFF2E7CF6} : new int[]{0xFF2E7CF6, 0xFF38BDF8});
            fg.setCornerRadius(ui.dp(4));
            fill.setBackground(fg);
        } else {
            fill.setBackground(ui.round(ui.col(M3.PRIMARY), 4f));
        }
        int p = Math.max(1, (int) Math.round(remain));
        track.addView(fill, new LinearLayout.LayoutParams(0, ui.dp(4), (float) p));
        if (p < 100) {
            track.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(4), (float) (100 - p)));
        }
        box.addView(track, tlp);

        String meta;
        if (w.has("balance") && !w.isNull("balance")) {
            meta = brief(NativeData.dec(w, "balance")) + (unit.isEmpty() ? "" : " " + unit);
        } else if (limit > 0) {
            double leftAmt = amount > 0 ? amount : limit * remain / 100.0;
            meta = brief(leftAmt) + " / " + brief(limit) + (unit.isEmpty() ? "" : " " + unit);
            meta += " · " + (I18n.isEnglish() ? "left " : "剩余 ") + Math.round(remain) + "%";
        } else {
            meta = (I18n.isEnglish() ? "left " : "剩余 ") + Math.round(remain) + "%";
        }
        JSONArray renews = NativeData.arr(w, "renews");
        if (renews.length() > 0) {
            String u = NativeData.until(renews.optString(0, ""));
            if (!u.isEmpty()) {
                meta += " · " + u + "重置";
            }
        }
        TextView mt = ui.text(meta, 8f, M3.ON_SURFACE_VARIANT, false);
        mt.setSingleLine(true);
        mt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mlp = ui.matchWrap(0);
        mlp.topMargin = ui.dp(5);
        box.addView(mt, mlp);
        return box;
    }

    /** 其余供应商/账号轻卡（两列时每张占一半宽）。 */
    private View bOtherCard(JSONObject route, String provKey, java.util.List<JSONObject> items) {
        JSONObject w = items.get(0);
        String label;
        try {
            label = providerDisplay(provKey, w);
        } catch (Throwable t) {
            label = provKey == null || provKey.isEmpty() ? "Provider" : provKey;
        }
        String who = NativeData.str(w, "who", "");
        LinearLayout card = ui.column();
        card.setBackground(ui.card(16));
        card.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(host);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(ui.col(M3.OUTLINE_VARIANT));
        dot.setBackground(dg);
        top.addView(dot, new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7)));
        TextView name = ui.text(label, 11.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = ui.dp(6);
        top.addView(name, nlp);
        card.addView(top);

        String sub = who == null || who.isEmpty() ? shortModel(NativeData.str(w, "model", "")) : who;
        String quota = quotaText(w);
        if (quota != null && !quota.isEmpty()) {
            sub = sub.isEmpty() ? quota : sub + " · " + quota;
        }
        // 其余候选若在报错休息中，也直接显示恢复信息
        java.util.Set<String> oneId = new java.util.HashSet<>();
        oneId.add(NativeData.str(w, "id", ""));
        JSONObject lt0 = lastTryOf(oneId, NativeData.arr(route, "tries"));
        boolean passRest = restActive(w.optJSONObject("rest"), System.currentTimeMillis())
                || (lt0 != null && restActive(lt0.optJSONObject("rest"), System.currentTimeMillis()));
        TextView st = ui.text(passRest && w.optJSONObject("rest") != null
                        ? restSay(w.optJSONObject("rest")) : sub,
                9.5f, passRest ? M3.ERROR : M3.ON_SURFACE_VARIANT, passRest);
        st.setSingleLine(true);
        st.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = ui.matchWrap(0);
        slp.topMargin = ui.dp(5);
        card.addView(st, slp);
        ui.clickable(card, ui.card(16));
        final JSONObject mine = route;
        card.setOnClickListener(v -> {
            if (mine != null) {
                CtxSheet.show((android.app.Activity) host, ui, mine);
            }
        });
        return card;
    }

    /** 若该账号/密钥仍在因失败休息中（rest.until 晚于当前时间），返回 rest 对象，否则 null。 */
    private JSONObject activeRest(JSONObject w, JSONArray tries) {
        long now = System.currentTimeMillis();
        JSONObject r = w.optJSONObject("rest");
        if (restActive(r, now)) {
            return r;
        }
        String id = NativeData.str(w, "id", "");
        java.util.Set<String> one = new java.util.HashSet<>();
        one.add(id);
        JSONObject lt = lastTryOf(one, tries);
        if (lt != null) {
            r = lt.optJSONObject("rest");
            if (restActive(r, now)) {
                return r;
            }
        }
        return null;
    }

    private static boolean restActive(JSONObject rest, long now) {
        if (rest == null) {
            return false;
        }
        long until = NativeData.parseTime(NativeData.str(rest, "until", ""));
        return until <= 0 || until > now;
    }

    /** 与内核网页一致的失败原因文案（rest.by=overloaded 等复合判定）。 */
    private String failWord(String why, JSONObject rest) {
        String w = why == null ? "" : why;
        if ("quota".equals(w) && rest != null && rest.optBoolean("rate", false)) {
            return I18n.t("频率限制");
        }
        if ("other".equals(w) && rest != null && "overloaded".equals(rest.optString("by", ""))) {
            return I18n.t("服务器过载");
        }
        if (w.isEmpty()) {
            return I18n.t("失败");
        }
        String known = failKnown(w);
        if (known != null) {
            return I18n.t(known);
        }
        return I18n.t("失败");
    }

    private static String failKnown(String w) {
        if ("rate".equals(w)) return "频率限制";
        if ("credit".equals(w)) return "余额不足";
        if ("quota".equals(w)) return "额度已用完";
        if ("auth".equals(w)) return "需要重新登录";
        if ("canceled".equals(w)) return "已取消";
        if ("overloaded".equals(w)) return "服务器过载";
        if ("verify".equals(w)) return "需要验证";
        if ("refused".equals(w)) return "被安全策略拒绝";
        if ("overflow".equals(w)) return "超出上下文长度";
        if ("proxy".equals(w)) return "代理不可达";
        if ("unreached".equals(w)) return "无法连接服务器";
        if ("offline".equals(w)) return "网络断开";
        if ("other".equals(w)) return "失败";
        return null;
    }

    /** 休息行文本，如 `502 · 服务器过载 · 15 秒后恢复`（与内核网页 restSay 一致）。 */
    private String restSay(JSONObject rest) {
        String why = NativeData.str(rest, "why", "");
        int st = NativeData.num(rest, "status");
        boolean named = failKnown(why) != null && !"other".equals(why);
        StringBuilder sb = new StringBuilder();
        if (!named && st > 0) {
            sb.append(st).append(" · ");
        }
        sb.append(failWord(why, rest));
        long until = NativeData.parseTime(NativeData.str(rest, "until", ""));
        long left = until - System.currentTimeMillis();
        if (until > 0 && left > 0) {
            sb.append(" · ");
            if (I18n.isEnglish()) {
                sb.append("back in ").append(durText(left));
            } else {
                sb.append(durText(left)).append("后恢复");
            }
        }
        return sb.toString();
    }

    private String durText(long ms) {
        long sec = Math.max(1, Math.round(ms / 1000.0));
        boolean en = I18n.isEnglish();
        if (sec < 60) {
            return sec + (en ? "s" : " 秒");
        }
        long min = Math.max(1, Math.round(sec / 60.0));
        if (min < 60) {
            return min + (en ? "m" : " 分钟");
        }
        long h = min / 60;
        long m = min % 60;
        return en ? (h + "h " + m + "m") : (h + "小时" + m + "分");
    }

    /** 当前速度：进行中用实时估算，完成后用最后一次 try 的耗时估算。 */
    private long speedOf(JSONObject route) {
        long live = LiveOutput.liveSpeed(route, System.currentTimeMillis());
        if (live > 0) {
            return live;
        }
        JSONArray tries = NativeData.arr(route, "tries");
        long estTok = NativeData.num(route, "estTok");
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject t = tries.optJSONObject(i);
            if (t == null) {
                continue;
            }
            long out = NativeData.num(t, "out");
            long tok = out > 0 ? out : estTok;
            double ms = NativeData.dec(t, "ms");
            if (ms > 0 && tok > 0) {
                return Math.round(tok * 1000.0 / ms);
            }
        }
        return 0;
    }

    /**
     * 方案 B：各会话的上下文窗口（对应网页路由页的「各会话的上下文窗口」）。
     * 取每条 route 的 prompt.window / prompt.tokens，按 agent + 会话 ID 去重，
     * 每个会话显示 名称 / Agent · tokens / window · 百分比 / 进度条；点击打开该会话的上下文详情。
     */
    private View sessionContextSection(java.util.List<Entry> list) {
        java.util.LinkedHashMap<String, JSONObject> byKey = new java.util.LinkedHashMap<>();
        for (Entry e : list) {
            if (e.route == null) {
                continue;
            }
            JSONObject prompt = NativeData.obj(e.route, "prompt");
            if (prompt == null || NativeData.num(prompt, "window") <= 0) {
                continue;
            }
            String agent = NativeData.str(e.route, "agent", "");
            String sess = NativeData.str(e.route, "parentSession",
                    NativeData.str(e.route, "session",
                            NativeData.str(e.route, "conv", "")));
            String key = agent + "|" + sess;
            if (!byKey.containsKey(key)) {
                byKey.put(key, e.route);
            }
            if (byKey.size() >= 6) {
                break;
            }
        }
        if (byKey.isEmpty()) {
            return null;
        }
        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(2));
        wrap.setLayoutParams(lp);

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = ui.text("上下文窗口", 12.5f, M3.ON_SURFACE, true);
        head.addView(title);
        TextView count = ui.text(" · " + byKey.size() + " 个会话", 10.5f,
                M3.ON_SURFACE_VARIANT, false);
        head.addView(count);
        wrap.addView(head, wrapLp());

        for (java.util.Map.Entry<String, JSONObject> en : byKey.entrySet()) {
            JSONObject r = en.getValue();
            JSONObject prompt = NativeData.obj(r, "prompt");
            int window = NativeData.num(prompt, "window");
            int tokens = NativeData.num(prompt, "tokens");
            int pct = window > 0 ? Math.max(0, Math.min(100, Math.round(tokens * 100f / window))) : 0;
            String agent = NativeData.str(r, "agent", "");
            String name = sessionTitleOf(r);

            LinearLayout card = ui.column();
            card.setBackground(ui.card(16));
            card.setPadding(ui.dp(13), ui.dp(10), ui.dp(13), ui.dp(9));
            LinearLayout.LayoutParams clp = ui.matchWrap(0);
            clp.topMargin = ui.dp(7);
            card.setLayoutParams(clp);

            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView nm = ui.text(name, 11.5f, M3.ON_SURFACE, true);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(nm, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            boolean live = !NativeData.flag(r, "done");
            RouteAnim.PulseDotView dot = new RouteAnim.PulseDotView(host);
            dot.setColor(live ? 0xFF0F9F6E : 0xFFC4CEDD);
            row.addView(dot, new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)));
            card.addView(row, wrapLp());

            String sub = (agent.isEmpty() ? "Agent" : NativeData.pretty(agent))
                    + " · " + NativeData.tokens(tokens) + " / " + NativeData.tokens(window)
                    + " · " + pct + "%";
            TextView st = ui.text(sub, 9.5f, M3.ON_SURFACE_VARIANT, false);
            st.setSingleLine(true);
            st.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams slp = ui.matchWrap(0);
            slp.topMargin = ui.dp(4);
            card.addView(st, slp);

            LinearLayout track = new LinearLayout(host);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 999f));
            LinearLayout.LayoutParams tlp = ui.matchWrap(0);
            tlp.topMargin = ui.dp(7);
            View fill = new View(host);
            fill.setBackground(ui.round(ui.col(M3.PRIMARY), 4f));
            int p = Math.max(1, pct);
            track.addView(fill, new LinearLayout.LayoutParams(0, ui.dp(5), (float) p));
            if (p < 100) {
                track.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(5), (float) (100 - p)));
            }
            card.addView(track, tlp);

            ui.clickable(card, ui.card(16));
            final JSONObject mine = r;
            card.setOnClickListener(v -> {
                if (mine != null) {
                    CtxSheet.show((android.app.Activity) host, ui, mine);
                }
            });
            wrap.addView(card, wrapLp());
        }
        return wrap;
    }

    private String sessionTitleOf(JSONObject r) {
        String t = NativeData.str(r, "sessionTitle", "");
        if (t != null && !t.trim().isEmpty()) {
            return t.trim();
        }
        String folder = NativeData.str(r, "folder", "");
        if (folder != null && !folder.trim().isEmpty()) {
            String f = folder.trim();
            int slash = Math.max(f.lastIndexOf('/'), f.lastIndexOf('\\'));
            if (slash >= 0 && slash + 1 < f.length()) {
                return f.substring(slash + 1);
            }
            return f;
        }
        String sid = NativeData.str(r, "parentSession",
                NativeData.str(r, "session", NativeData.str(r, "conv", "")));
        if (sid != null && !sid.isEmpty()) {
            return sid.length() > 8 ? sid.substring(0, 8) : sid;
        }
        String agent = NativeData.str(r, "agent", "");
        return agent.isEmpty() ? "会话" : NativeData.pretty(agent);
    }

    /** 最后一个「成功」try 的 id（没有成功的就退回最后一条 try 的 id）。 */
    private String lastAnsweredId(JSONArray tries) {
        String lastAny = null;
        for (int i = 0; i < tries.length(); i++) {
            JSONObject t = tries.optJSONObject(i);
            if (t != null) {
                String id = NativeData.str(t, "id", "");
                if (!id.isEmpty()) {
                    lastAny = id;
                }
            }
        }
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject t = tries.optJSONObject(i);
            if (t != null && NativeData.flag(t, "done")
                    && NativeData.num(t, "status") < 400) {
                String id = NativeData.str(t, "id", "");
                if (!id.isEmpty()) {
                    return id;
                }
            }
        }
        return lastAny;
    }

    private String providerDisplay(String provKey, JSONObject w) {
        // 供应商行显示供应商名（不用账号昵称）：内置映射 → Zh.of → 首字母大写 → 原 id。
        if (provKey == null || provKey.isEmpty()) {
            return "供应商";
        }
        String key = provKey.trim();
        String lower = key.toLowerCase(java.util.Locale.US);
        String builtin = builtinProviderName(lower);
        if (builtin != null) {
            return builtin;
        }
        String z = Zh.of(key);
        if (z != null && !z.isEmpty() && !z.equalsIgnoreCase(key)) {
            return z;
        }
        // 全小写 ascii（xxx / xxx-yyy）→ 首字母大写
        if (lower.equals(key) && key.matches("[a-z0-9._-]+")) {
            return Character.toUpperCase(key.charAt(0)) + key.substring(1);
        }
        return key;
    }

    /** 常见供应商 id → 展示名（覆盖 ProviderIcons 里那批 + workbuddy/free）。 */
    private static String builtinProviderName(String lower) {
        switch (lower) {
            case "workbuddy": return "WorkBuddy";
            case "free": return "免费";
            case "antigravity": return "Antigravity";
            case "trae":
            case "trae-cn": return "Trae";
            case "qwen":
            case "qwenwork": return "Qwen";
            case "openai": return "OpenAI";
            case "anthropic": return "Anthropic";
            case "claude":
            case "claude-code": return "Claude";
            case "gemini": return "Gemini";
            case "moonshot":
            case "kimi": return "Kimi";
            case "zhipu":
            case "zai": return "Zhipu";
            case "openrouter": return "OpenRouter";
            case "siliconcloud": return "SiliconCloud";
            case "volcengine": return "Volcengine";
            case "baidu": return "Baidu";
            case "tencent": return "Tencent";
            case "xai": return "xAI";
            case "mistral": return "Mistral";
            case "groq": return "Groq";
            case "together": return "Together";
            case "fireworks": return "Fireworks";
            case "cerebras": return "Cerebras";
            case "perplexity": return "Perplexity";
            case "copilot": return "Copilot";
            case "cursor": return "Cursor";
            case "windsurf": return "Windsurf";
            case "cline": return "Cline";
            case "opencode": return "OpenCode";
            case "zed": return "Zed";
            case "ollama": return "Ollama";
            case "lmstudio": return "LM Studio";
            default: return null;
        }
    }

    private View providerRow(JSONObject route, String provKey, java.util.List<JSONObject> items,
                             JSONArray tries, String answeredId) {
        JSONObject w0 = items.get(0);
        String label = providerDisplay(provKey, w0);
        String repModel = "";
        for (JSONObject x : items) {
            String mm = NativeData.str(x, "model", "");
            if (!mm.isEmpty()) {
                repModel = shortModel(mm);
                break;
            }
        }
        final boolean collapsed = provCollapsed.contains(provKey);

        LinearLayout wrap = ui.column();
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = ui.dp(16);
        wrap.setLayoutParams(wlp);

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        ui.clickable(head, ui.card(16));
        if (ui.style.elevationDp > 0) {
            head.setElevation(ui.dp(2));
        }
        if (ui.polished) {
            head.setBackground(ui.roundStroke(ui.polishedCardFill(), 14f, ui.polishedLine(), 1f));
            head.setElevation(0);
            head.setPadding(ui.dp(11), ui.dp(9), ui.dp(11), ui.dp(9));
        } else {
            head.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        }

        // 先看用户自己上传的图标（file:xxx），再退回内置矢量/PNG；
        // icon/preset 缺失时用 provider id 再查一次。
        android.graphics.drawable.Drawable icon = ProviderIcons.drawable(host,
                NativeData.str(w0, "icon", ""),
                NativeData.str(w0, "provider", ""), NativeData.str(w0, "preset", ""));
        if (icon == null) {
            icon = ProviderIcons.drawable(host, "", provKey, "");
        }
        if (icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(host);
            iv.setImageDrawable(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            head.addView(iv, new LinearLayout.LayoutParams(
                    ui.dp(ui.polished ? 26 : 18), ui.dp(ui.polished ? 26 : 18)));
        } else {
            head.addView(dot(M3.ON_SURFACE_VARIANT, 8));
        }

        TextView name = ui.text(label, Ui.SP_BODY, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp;
        if (ui.polished) {
            nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nlp.leftMargin = ui.dp(9);
        } else {
            nlp = ui.wrap();
            nlp.leftMargin = ui.dp(8);
            name.setMaxWidth(ui.dp(120));
        }
        head.addView(name, nlp);

        if (!repModel.isEmpty()) {
            TextView rm = modelChip(repModel);
            LinearLayout.LayoutParams mlp = ui.wrap();
            mlp.leftMargin = ui.dp(6);
            head.addView(rm, mlp);
        }
        if (!ui.polished) {
            head.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));
        }

        // 路由方式胶囊（额度优先 / 智能）：放在模型之后、状态徽章之前
        JSONObject grpR = NativeData.obj(route, "group");
        String routingR = grpR == null ? "" : NativeData.str(grpR, "routing", "");
        String rlabel = routingLabel(routingR);
        if (!ui.polished && ("额度优先".equals(rlabel) || "智能".equals(rlabel))) {
            TextView rchip = badge(rlabel,
                    ui.col(M3.SECONDARY_CONTAINER), ui.col(M3.ON_SECONDARY_CONTAINER));
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(8);
            head.addView(rchip, rlp);
        }

        TextView pb = ui.polished ? null : providerBadge(items, tries);
        if (pb != null) {
            LinearLayout.LayoutParams bp = ui.wrap();
            bp.leftMargin = ui.dp(8);
            head.addView(pb, bp);
        }

        final TextView arr = ui.text(collapsed ? "\u25B8" : "\u25BE", Ui.SP_TINY,
                M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams al = ui.wrap();
        al.leftMargin = ui.dp(8);
        head.addView(arr, al);
        wrap.addView(head, wrapLp());

        // 账号容器：左侧竖向引导线 + 左缩进，做出「挂在供应商下面」的树形观感
        final LinearLayout treeRow = ui.row();
        LinearLayout.LayoutParams treeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        treeLp.topMargin = ui.dp(8);
        treeRow.setLayoutParams(treeLp);

        View guide = new View(host);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ui.col(M3.OUTLINE_VARIANT));
        guide.setBackground(gd);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ui.dp(2), ViewGroup.LayoutParams.MATCH_PARENT);
        treeRow.addView(guide, glp);

        final LinearLayout acc = ui.column();
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        alp.leftMargin = ui.dp(16);
        acc.setLayoutParams(alp);

        java.util.LinkedHashMap<String, java.util.List<JSONObject>> byId =
                new java.util.LinkedHashMap<>();
        for (JSONObject x : items) {
            String id = NativeData.str(x, "id", "");
            if (id.isEmpty()) {
                id = "?";
            }
            java.util.List<JSONObject> l = byId.get(id);
            if (l == null) {
                l = new java.util.ArrayList<>();
                byId.put(id, l);
            }
            l.add(x);
        }
        for (java.util.Map.Entry<String, java.util.List<JSONObject>> e : byId.entrySet()) {
            acc.addView(accountRow(route, e.getValue(), tries, answeredId));
        }
        treeRow.addView(acc, alp);
        treeRow.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        wrap.addView(treeRow, treeLp);

        head.setOnClickListener(v -> {
            boolean nowCollapsed = treeRow.getVisibility() == View.VISIBLE;
            treeRow.setVisibility(nowCollapsed ? View.GONE : View.VISIBLE);
            arr.setText(I18n.t(nowCollapsed ? "\u25B8" : "\u25BE"));
            if (nowCollapsed) {
                provCollapsed.add(provKey);
            } else {
                provCollapsed.remove(provKey);
            }
        });
        return wrap;
    }

    /** 供应商行徽章：只在该组「最后一条 try」失败或回答中时显示；成功不挂（避免每行都“已答”太吵）。 */
    private TextView providerBadge(java.util.List<JSONObject> items, JSONArray tries) {
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (JSONObject x : items) {
            String id = NativeData.str(x, "id", "");
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        JSONObject t = lastTryOf(ids, tries);
        if (t == null) {
            return null;
        }
        if (!NativeData.flag(t, "done")) {
            return badge("回答中…" + tryBytes(t), ui.col(M3.PRIMARY), ui.col(M3.ON_PRIMARY));
        }
        int st = NativeData.num(t, "status");
        if (st >= 400) {
            return badge(st + " · 失败", ui.col(M3.ERROR), ui.col(M3.ON_ERROR));
        }
        return null;
    }

    private JSONObject lastTryOf(java.util.Set<String> ids, JSONArray tries) {
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject t = tries.optJSONObject(i);
            if (t != null && ids.contains(NativeData.str(t, "id", ""))) {
                return t;
            }
        }
        return null;
    }

    /** 由一个 try 生成徽章：回答中(蓝) / 失败(红) / 已答(次要容器)。 */
    private TextView tryBadge(JSONObject t) {
        if (t == null) {
            return null;
        }
        if (!NativeData.flag(t, "done")) {
            return badge("回答中…" + tryBytes(t), ui.col(M3.PRIMARY), ui.col(M3.ON_PRIMARY));
        }
        int st = NativeData.num(t, "status");
        if (st >= 400) {
            return badge(st + " · 失败", ui.col(M3.ERROR), ui.col(M3.ON_ERROR));
        }
        long ms = (long) NativeData.dec(t, "ms");
        return badge(ms > 0 ? "已答 · " + NativeData.ms(ms) : "已答",
                ui.col(M3.SECONDARY_CONTAINER), ui.col(M3.ON_SECONDARY_CONTAINER));
    }

    /** 模型名做成浅底圆角小胶囊（等宽小字），替代纯文字。 */
    private TextView modelChip(String text) {
        TextView t = ui.mono(text, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
        t.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 999,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        int px = ui.dp(7), py = ui.dp(2);
        t.setPadding(px, py, px, py);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setMaxWidth(ui.dp(160));
        return t;
    }

    /** 徽章上的字节数：` 36 B` / ` 1.2 KiB`；0 或缺失就返回空串。 */
    private static String tryBytes(JSONObject t) {
        long b = NativeData.lng(t, "bytes");
        return b > 0 ? " " + bytesKiB(b) : "";
    }

    private TextView badge(String text, int bgColor, int fgColor) {
        TextView t = ui.textColor(text, Ui.SP_TINY, fgColor, true);
        t.setBackground(ui.round(bgColor, 999));
        int px = ui.dp(7), py = ui.dp(2);
        t.setPadding(px, py, px, py);
        t.setSingleLine(true);
        return t;
    }

    /** 一个账号一行（同 id 的多条 order 合并）。 */
    private View accountRow(JSONObject route, java.util.List<JSONObject> same, JSONArray tries,
                            String answeredId) {
        JSONObject w = same.get(0);
        String id = NativeData.str(w, "id", "");
        boolean picked = id != null && !id.isEmpty() && id.equals(answeredId);

        final LinearLayout card = ui.column();
        GradientDrawable bg = ui.polished
                ? ui.roundStroke(ui.polishedCardFill(), 16f,
                        ui.col(picked ? M3.PRIMARY : M3.OUTLINE_VARIANT), picked ? 1.5f : 1f)
                : ui.roundStroke(
                        ui.col(picked ? M3.SURFACE : M3.SURFACE_CONTAINER_LOW), 16,
                        ui.col(picked ? M3.ON_SURFACE : M3.OUTLINE_VARIANT), picked ? 2f : 1f);
        card.setBackground(bg);
        if (ui.style.elevationDp > 0) {
            card.setElevation(ui.dp(2));
        }
        card.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ui.dp(ui.polished ? 10 : 16);
        card.setLayoutParams(lp);

        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);

        View circle = new View(host);
        GradientDrawable cd = new GradientDrawable();
        cd.setShape(GradientDrawable.OVAL);
        cd.setColor(ui.col(ui.polished
                ? (picked ? M3.PRIMARY : M3.OUTLINE_VARIANT)
                : (picked ? M3.ON_SURFACE : M3.SURFACE_CONTAINER_HIGHEST)));
        circle.setBackground(cd);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
        clp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(circle, clp);

        android.graphics.drawable.Drawable icon = ProviderIcons.drawable(host,
                NativeData.str(w, "icon", ""),
                NativeData.str(w, "provider", ""), NativeData.str(w, "preset", ""));
        if (icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(host);
            iv.setImageDrawable(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
            ilp.leftMargin = ui.dp(4);
            row.addView(iv, ilp);
        }

        String who = NativeData.str(w, "who", NativeData.str(w, "name", "?"));
        TextView name = ui.text(who, Ui.SP_BODY, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp;
        if (ui.polished) {
            nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nlp.leftMargin = ui.dp(7);
        } else {
            name.setMaxWidth(ui.dp(120));
            nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.leftMargin = ui.dp(8);
        }
        row.addView(name, nlp);

        String plan = Zh.of(NativeData.str(w, "plan", ""));
        if (plan.isEmpty() && "account".equals(NativeData.str(w, "kind", ""))) {
            plan = "Free";
        }
        if (!plan.isEmpty()) {
            TextView p = ui.text(plan, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
            LinearLayout.LayoutParams plp = ui.wrap();
            plp.leftMargin = ui.dp(4);
            row.addView(p, plp);
        }

        StringBuilder models = new StringBuilder();
        for (JSONObject x : same) {
            String mm = NativeData.str(x, "model", "");
            if (mm.isEmpty()) {
                continue;
            }
            if (models.length() > 0) {
                models.append(" · ");
            }
            models.append(shortModel(mm));
        }
        if (models.length() > 0 && !ui.polished) {
            TextView m = modelChip(models.toString());
            LinearLayout.LayoutParams mlp = ui.wrap();
            mlp.leftMargin = ui.dp(8);
            row.addView(m, mlp);
        }
        if (!ui.polished) {
            row.addView(new View(host), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));
        }

        java.util.Set<String> one = new java.util.HashSet<>();
        one.add(id);
        TextView stateBadge;
        JSONObject restNowAcc = activeRest(w, tries);
        if (restNowAcc != null) {
            stateBadge = badge(restSay(restNowAcc), ui.col(M3.ERROR_CONTAINER), ui.col(M3.ERROR));
        } else if (ui.polished) {
            stateBadge = picked ? badge("当前路由", ui.col(M3.PRIMARY_CONTAINER), ui.col(M3.ON_PRIMARY_CONTAINER))
                    : badge("备用", ui.col(M3.TERTIARY_CONTAINER), ui.col(M3.ON_TERTIARY_CONTAINER));
        } else {
            stateBadge = tryBadge(lastTryOf(one, tries));
        }
        if (stateBadge != null) {
            LinearLayout.LayoutParams sbp = ui.wrap();
            sbp.leftMargin = ui.dp(8);
            row.addView(stateBadge, sbp);
        }
        card.addView(row);

        double used = NativeData.dec(w, "used");
        TextView info = ui.text(quotaText(w), 10.5f,
                used >= 90 ? M3.ERROR : M3.ON_SURFACE_VARIANT, false);
        if (!ui.polished) {
            info.setLineSpacing(ui.dp(1), 1f);
            info.setLayoutParams(ui.matchWrap(2));
            card.addView(info);
        }

        final JSONObject mine = route;
        // 页面内展开的上下文窗口（网页那种），不是弹窗
        card.addView(CtxInline.inline((android.app.Activity) host, ui, mine));
        ui.clickable(card, bg);
        card.setOnClickListener(v -> {
            if (mine != null) {
                CtxSheet.show((android.app.Activity) host, ui, mine);
            }
        });
        return card;
    }

    private String quotaText(JSONObject w) {
        double used = NativeData.dec(w, "used");
        double amount = NativeData.dec(w, "amount");
        double limit = NativeData.dec(w, "limit");
        String unit = Zh.of(NativeData.str(w, "unit", ""));
        StringBuilder sb = new StringBuilder();
        if (limit > 0) {
            sb.append(brief(amount)).append(" / ").append(brief(limit));
            if (!unit.isEmpty()) {
                sb.append(' ').append(unit);
            }
            // 像图2：额度之后、重置之前补一句「已用 X%」（used 取不到就省略）
            if (used > 0) {
                sb.append(" · 已用 ").append(NativeData.percent(used));
            }
        } else {
            sb.append("已用 ").append(NativeData.percent(used));
        }
        JSONArray renews = NativeData.arr(w, "renews");
        if (renews.length() > 0) {
            String u = NativeData.until(renews.optString(0, ""));
            if (!u.isEmpty()) {
                sb.append(" · ").append(u).append("重置");
            }
        }
        JSONObject rest = NativeData.obj(w, "rest");
        if (rest != null) {
            String u = NativeData.until(NativeData.str(rest, "until", ""));
            sb.append(" · 暂停使用");
            if (!u.isEmpty()) {
                sb.append(' ').append(u).append("恢复");
            }
        }
        if (NativeData.flag(w, "fallback")) {
            sb.append(" · 备用");
        }
        return sb.toString();
    }

    /**
     * 回答中状态的尾巴：` · 57.8 KiB · ≈ 319 token · 1 秒前`。
     *
     * <p>三个数都来自 trace 里那条 route（不是 estimate）：
     * {@code bytes} 已收到的响应字节、{@code estTok} 按已收内容估的 token、
     * {@code contentAt} 最后一次收到内容的时刻。任一缺失就跳过那一段，
     * 不会留下「· ·」这种空档。
     */
    private static String answeringTail(JSONObject route) {
        StringBuilder sb = new StringBuilder();
        long bytes = NativeData.lng(route, "bytes");
        if (bytes > 0) {
            sb.append(" · ").append(bytesKiB(bytes));
        }
        long estTok = NativeData.num(route, "estTok");
        if (estTok > 0) {
            sb.append(" · ≈ ").append(NativeData.tokens(estTok)).append(" token");
        }
        long contentAt = NativeData.lng(route, "contentAt");
        if (contentAt > 0) {
            long ago = System.currentTimeMillis() - contentAt;
            if (ago >= 0) {
                long sec = ago / 1000;
                sb.append(" · ").append(sec < 1 ? "刚刚" : sec + " 秒前");
            }
        }
        return sb.toString();
    }

    /**
     * 字节数按 1024 进制显示成 KiB / MiB，和 magpie 网页同一套单位。
     *
     * <p>不用 {@link NativeData#bytes(long)}：那个是 1000 进制（KB/MB），
     * 网页写的是 KiB，两个数放一起会差 2.4%，用户会以为数据不对。
     */
    private static String bytesKiB(long n) {
        if (n < 1024) {
            return n + " B";
        }
        double v = n / 1024.0;
        if (v < 1024) {
            return (v < 10 ? I18n.format(java.util.Locale.US, "%.1f", v)
                    : String.valueOf(Math.round(v))) + " KiB";
        }
        v /= 1024.0;
        return (v < 10 ? I18n.format(java.util.Locale.US, "%.1f", v)
                : String.valueOf(Math.round(v))) + " MiB";
    }

    private JSONObject findOrderItem(JSONArray order, String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (int i = 0; i < order.length(); i++) {
            JSONObject w = order.optJSONObject(i);
            if (w != null && id.equals(NativeData.str(w, "id", ""))) {
                return w;
            }
        }
        return null;
    }

    /** 底部一句决策解释（近似图2）：按「回答的那条 try」→ order 项取供应商友好名+模型。 */
    private View bottomExplain(JSONObject route) {
        JSONArray tries = NativeData.arr(route, "tries");
        JSONObject t = lastSuccessOrLast(tries);
        String text;
        if (tries.length() == 0 || t == null) {
            text = "暂无决策信息。";
        } else {
            String id = NativeData.str(t, "id", "");
            JSONObject ow = findOrderItem(NativeData.arr(route, "order"), id);
            String model = shortModel(ow != null
                    ? NativeData.str(ow, "model", "") : NativeData.str(route, "model", ""));
            String prov = ow == null ? "" : providerDisplay(
                    NativeData.str(ow, "provider", ""), ow);
            String tag;
            if (!prov.isEmpty() && !model.isEmpty()) {
                tag = prov + "(" + model + ")";
            } else if (!prov.isEmpty()) {
                tag = prov;
            } else if (!model.isEmpty()) {
                tag = model;
            } else {
                tag = "magpie";
            }

            if (!NativeData.flag(t, "done")) {
                // 回答中也要看得见进展：已收到多少字节、估算多少 token、多久前还在出字。
                // 以前这里只有「正在由 X 回答…」，用户完全不知道是真在生成还是卡住了
                // （网页那边一直显示 "回答中··· 57.8 KiB · ≈ 319 token · 1 秒前"）。
                text = "正在由 " + tag + " 回答…" + answeringTail(route);
            } else {
                int st = NativeData.num(t, "status");
                if (st >= 400) {
                    text = tag + " 返回 " + st + " · 失败，且无其他可问；"
                            + "这可能是暂时性错误，稍后会自动重试。";
                } else {
                    long ms = (long) NativeData.dec(t, "ms");
                    text = "由 " + tag + " 回答" + (ms > 0 ? " · " + NativeData.ms(ms) : "") + "。";
                }
            }
        }
        TextView v = ui.text(text, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        v.setLineSpacing(ui.dp(2), 1f);
        v.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        if (ui.polished) {
                View rv = (v);
                if (rv instanceof TextView) {
                    TextView pt = (TextView) rv;
                    pt.setTextColor(ui.col(M3.ON_SURFACE));
                    pt.setTextSize(12f);
                    pt.setBackground(ui.round(ui.polishedInset(), 999f));
                    pt.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
                }
                LinearLayout wrapB = ui.row();
                wrapB.setGravity(Gravity.CENTER);
                wrapB.setLayoutParams(ui.matchWrap(10));
                wrapB.addView(rv);
                return wrapB;
            }
        return v;
    }

    /** tries 里最后一条「成功」的；没有成功就退回最后一条（可能失败/进行中）。 */
    private JSONObject lastSuccessOrLast(JSONArray tries) {
        JSONObject last = null;
        for (int i = 0; i < tries.length(); i++) {
            JSONObject x = tries.optJSONObject(i);
            if (x != null) {
                last = x;
            }
        }
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject x = tries.optJSONObject(i);
            if (x != null && NativeData.flag(x, "done")
                    && NativeData.num(x, "status") < 400) {
                return x;
            }
        }
        return last;
    }

    /** 左侧：所有并发 agent 的小卡竖排；中间箭头；右侧：一个 magpie 卡。 */
    private View sourcesRow(java.util.LinkedHashMap<String, Entry> agents, Entry newest) {
        LinearLayout wrap = ui.column();
        wrap.setPadding(ui.dp(16), ui.dp(2), ui.dp(16), ui.dp(2));

        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = ui.column();
        int n = 0;
        for (Entry e : agents.values()) {
            String agent = NativeData.str(e.route, "agent", "");
            String model = NativeData.str(e.route, "model", "");
            String who = (agent == null || agent.isEmpty()) ? "等待请求" : NativeData.pretty(agent);
            LinearLayout b = box(who, "你的 Agent",
                    model.isEmpty() ? null : shortModel(model), false, false);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (n > 0) {
                blp.topMargin = ui.dp(8);
            }
            left.addView(b, blp);
            n++;
        }
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = ui.text("\u2192", Ui.SP_BODY_LG, M3.OUTLINE, false);
        arrow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ui.dp(26), ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(arrow, alp);

        JSONObject g = newest == null ? null : NativeData.obj(newest.route, "group");
        String grpName = g == null ? "" : NativeData.str(g, "ref", NativeData.str(g, "name", ""));
        LinearLayout magpie = box(magpieNodeLabel(host),
                "magpie", grpName.isEmpty() ? null : grpName, true, false);
        row.addView(magpie, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        wrap.addView(row, wrapLp());
        return wrap;
    }

    /** 一条 route 的完整明细：agent→magpie 两框 + 连线 + 候选账号卡 + 被排除。 */
    private void addDetail(LinearLayout parent, JSONObject route) {
        String agent = NativeData.str(route, "agent", "");
        String model = NativeData.str(route, "model", "");
        JSONObject group = NativeData.obj(route, "group");

        String answered = null;
        JSONArray tries = NativeData.arr(route, "tries");
        if (tries.length() > 0) {
            JSONObject last = tries.optJSONObject(tries.length() - 1);
            if (last != null) {
                answered = NativeData.str(last, "id", null);
            }
        }
        boolean done = NativeData.flag(route, "done");
        int status = NativeData.num(route, "status");

        parent.addView(nodes(agent, model, group));
        parent.addView(connector(answered != null, done, status));
        parent.addView(orderList(route, answered, tries, done, status));
        parent.addView(excluded(route));
    }

    /** 摘要行右侧的状态文字。 */
    private String summaryText(JSONObject route) {
        boolean done = NativeData.flag(route, "done");
        int status = NativeData.num(route, "status");
        if (!done) {
            return "回答中…";
        }
        if (status >= 400) {
            return "失败 " + status;
        }
        JSONArray tries = NativeData.arr(route, "tries");
        double ms = 0;
        if (tries.length() > 0) {
            JSONObject t = tries.optJSONObject(tries.length() - 1);
            if (t != null) {
                ms = NativeData.dec(t, "ms");
            }
        }
        return ms > 0 ? "已答 · " + NativeData.ms((long) ms) : "已答";
    }

    private void renderEmpty() {
        body.removeAllViews();
        body.addView(nodes(null, null, null));
        // 提示语只在空态显示；有数据后不再出现
        TextView hint = ui.text("等待请求；经 agent 发出请求后，这里实时播放："
                        + "路由把谁排第一及原因、每次尝试和各自的回应。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        hint.setLineSpacing(ui.dp(2), 1f);
        hint.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0);
        body.addView(hint);
        TextView t = ui.text("还没有请求", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, ui.dp(16), 0, ui.dp(12));
        body.addView(t);
        body.addView(bottomCounters());
    }

    /** 底部计数一行：请求 / 改道 / 错误（大号 tnum 数字 + 小标签，错误用红色）。 */
    private View bottomCounters() {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(8));
        int req = lastTotals == null ? 0 : NativeData.num(lastTotals, "requests");
        int rer = lastTotals == null ? 0 : NativeData.num(lastTotals, "rerouted");
        int err = lastTotals == null ? 0 : NativeData.num(lastTotals, "errors");
        row.addView(counterCell2("请求", req, Pastel.fg(host, Pastel.SKY)), ui.weight(1));
        row.addView(counterCell2("改道", rer, Pastel.fg(host, Pastel.SAND)), ui.weight(1));
        // err==0 时用 ui.col() 把令牌转成颜色值——counterCell2 收的是 ARGB，
        // 直接传 M3.ON_SURFACE_VARIANT(下标19) 会被当成 0x13 的近乎全透明色，数字就看不见了。
        row.addView(counterCell2("错误", err,
                err > 0 ? Pastel.fg(host, Pastel.ROSE) : ui.col(M3.ON_SURFACE_VARIANT)),
                ui.weight(1));
        return row;
    }

    /** 统计格：数值用直接给的颜色（不走令牌下标，避免 c[大数] 越界）。 */
    private LinearLayout counterCell2(String label, int value, int argb) {
        LinearLayout box = ui.column();
        TextView v = ui.textColor(String.valueOf(value), 22, argb, true);
        v.setFontFeatureSettings("tnum");
        box.addView(v);
        box.addView(ui.text(label, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false));
        return box;
    }

    private View nodes(String agent, String model, JSONObject group) {
        LinearLayout row = ui.row();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(16), 0, ui.dp(16), 0);
        row.setLayoutParams(lp);

        String who = (agent == null || agent.isEmpty()) ? "等待请求" : NativeData.pretty(agent);
        String sub = model == null || model.isEmpty() ? null : model;
        row.addView(box(who, "你的 Agent", sub, false, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = ui.text("\u2192", Ui.SP_BODY_LG, M3.OUTLINE, false);
        arrow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ui.dp(26), ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(arrow, alp);

        String grpName = group == null ? "" : NativeData.str(group, "ref",
                NativeData.str(group, "name", ""));
        row.addView(box(magpieNodeLabel(host),
                        "magpie", grpName.isEmpty() ? null : grpName, true, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private LinearLayout box(String main, String header, String sub,
                             boolean live, boolean idle) {
        LinearLayout box = ui.column();
        GradientDrawable bg = ui.roundStroke(
                ui.col(live ? M3.SURFACE_CONTAINER : M3.SURFACE_CONTAINER_LOW), 14,
                ui.col(live ? M3.ON_SURFACE : M3.OUTLINE_VARIANT), live ? 1.8f : 1f);
        box.setBackground(bg);
        box.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        box.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout head = ui.row();
        if (live) {
            head.addView(dot(M3.TERTIARY, 7));
        } else if (idle) {
            head.addView(dot(M3.ERROR, 7));
        }
        TextView h = ui.text(header, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams hlp = ui.wrap();
        if (live || idle) {
            hlp.leftMargin = ui.dp(4);
        }
        head.addView(h, hlp);
        box.addView(head);

        TextView m = ui.text(main, Ui.SP_BODY, M3.ON_SURFACE, true);
        m.setGravity(Gravity.CENTER);
        m.setSingleLine(true);
        m.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        m.setLayoutParams(ui.matchWrap(2));
        box.addView(m);

        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.mono(sub, Ui.SP_TINY, M3.ON_SURFACE_VARIANT);
            s.setGravity(Gravity.CENTER);
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            box.addView(s);
        }
        return box;
    }

    private View dot(int role, int sizeDp) {
        View v = new View(host);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(ui.col(role));
        v.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(sizeDp), ui.dp(sizeDp));
        lp.gravity = Gravity.CENTER_VERTICAL;
        v.setLayoutParams(lp);
        return v;
    }

    private View connector(boolean live, boolean done, int status) {
        RouteLines v = new RouteLines(host, ui);
        v.setLive(live, done && status >= 400);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(40));
        lp.setMargins(ui.dp(20), ui.dp(2), ui.dp(20), ui.dp(2));
        v.setLayoutParams(lp);
        return v;
    }

    private View orderList(JSONObject route, String answeredId,
                           JSONArray tries, boolean done, int status) {
        LinearLayout list = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(16), 0, ui.dp(16), 0);
        list.setLayoutParams(lp);

        JSONArray order = NativeData.arr(route, "order");
        if (order.length() == 0) {
            return list;
        }

        // 同一个账号会在 order 里出现多次（它服务的每个模型各一条）。网页上
        // 是「一个账号一张卡、右边的胶囊列它这次能服务的模型」，所以这里按
        // id 合并：同一个 id 只画一张卡，模型名拼在右边。
        java.util.LinkedHashMap<String, java.util.List<JSONObject>> byId =
                new java.util.LinkedHashMap<>();
        for (int i = 0; i < order.length(); i++) {
            JSONObject w = order.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String id = NativeData.str(w, "id", "");
            java.util.List<JSONObject> group = byId.get(id);
            if (group == null) {
                group = new java.util.ArrayList<>();
                byId.put(id, group);
            }
            group.add(w);
        }

        boolean marked = false;
        int shown = 0;
        for (java.util.Map.Entry<String, java.util.List<JSONObject>> e : byId.entrySet()) {
            if (shown >= 12) {
                break;
            }
            boolean picked = !marked && e.getKey().equals(answeredId);
            if (picked) {
                marked = true;
            }
            list.addView(card(e.getValue(), picked, tries, done, status, route));
            shown++;
        }
        int rest = byId.size() - shown;
        if (rest > 0) {
            TextView more = ui.text("还有 " + rest + " 个候选账号",
                    Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
            more.setPadding(0, ui.dp(2), 0, ui.dp(8));
            list.addView(more);
        }
        return list;
    }

    /**
     * 一个账号一张卡。
     *
     * @param same 同一个账号在 order 里的若干条（它服务的每个模型一条），
     *             第一条当主，其余模型名拼在右边
     */
    private View card(java.util.List<JSONObject> same, boolean picked, JSONArray tries,
                      boolean done, int status, JSONObject routeOfCard) {
        JSONObject w = same.get(0);
        LinearLayout card = ui.column();
        GradientDrawable bg = ui.roundStroke(
                ui.col(picked ? M3.SURFACE : M3.SURFACE_CONTAINER_LOW), 16,
                ui.col(picked ? M3.ON_SURFACE : M3.OUTLINE_VARIANT), picked ? 2f : 1f);
        card.setBackground(bg);
        if (ui.style.elevationDp > 0) {
            card.setElevation(ui.dp(2));
        }
        card.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ui.dp(16);
        card.setLayoutParams(lp);

        LinearLayout row = ui.row();

        View circle = new View(host);
        GradientDrawable cd = new GradientDrawable();
        cd.setShape(GradientDrawable.OVAL);
        cd.setColor(ui.col(picked ? M3.ON_SURFACE : M3.SURFACE_CONTAINER_HIGHEST));
        circle.setBackground(cd);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
        clp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(circle, clp);

        android.graphics.drawable.Drawable icon = ProviderIcons.drawable(host,
                NativeData.str(w, "icon", ""),
                NativeData.str(w, "provider", ""), NativeData.str(w, "preset", ""));
        if (icon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(host);
            iv.setImageDrawable(icon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
            ilp.leftMargin = ui.dp(8);
            row.addView(iv, ilp);
        }

        String who = NativeData.str(w, "who", NativeData.str(w, "name", "?"));
        if (who.length() > 20) {
            who = who.substring(0, 20) + "…";
        }
        // 名字按内容宽（最多 130dp），模型串吃剩下的并省略 —— 反过来的话
        // 一长串模型名会把账号名挤成 0 宽，玩家直接看不见是谁
        TextView name = ui.text(who, Ui.SP_BODY, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.leftMargin = ui.dp(8);
        name.setMaxWidth(ui.dp(130));
        row.addView(name, nlp);

        String plan = Zh.of(NativeData.str(w, "plan", ""));
        if (plan.isEmpty() && "account".equals(NativeData.str(w, "kind", ""))) {
            plan = "Free";
        }
        if (!plan.isEmpty()) {
            TextView p = ui.text(plan, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
            LinearLayout.LayoutParams plp = ui.wrap();
            plp.leftMargin = ui.dp(4);
            row.addView(p, plp);
        }

        // 模型：同一账号的多个模型拼成一行（网页上也是这么紧凑）
        StringBuilder models = new StringBuilder();
        for (JSONObject x : same) {
            String mm = NativeData.str(x, "model", "");
            if (mm.isEmpty()) {
                continue;
            }
            if (models.length() > 0) {
                models.append(" · ");
            }
            models.append(shortModel(mm));
        }
        if (models.length() > 0) {
            TextView m = ui.mono(models.toString(), 9, M3.ON_SURFACE_VARIANT);
            m.setSingleLine(true);
            m.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.leftMargin = ui.dp(8);
            row.addView(m, mlp);
        }
        card.addView(row);

        double used = NativeData.dec(w, "used");
        double amount = NativeData.dec(w, "amount");
        double limit = NativeData.dec(w, "limit");
        String unit = Zh.of(NativeData.str(w, "unit", ""));
        StringBuilder sb = new StringBuilder();
        if (limit > 0) {
            sb.append(brief(amount)).append(" / ").append(brief(limit));
            if (!unit.isEmpty()) {
                sb.append(' ').append(unit);
            }
            sb.append(" · ");
        }
        sb.append("已用 ").append(NativeData.percent(used));

        if (used >= 90) {
            sb.append(" · 留到最后");
        } else if (isPaced(w)) {
            sb.append(" · 先用积分更早到期的账号");
        }
        JSONArray renews = NativeData.arr(w, "renews");
        if (renews.length() > 0) {
            String u = NativeData.until(renews.optString(0, ""));
            if (!u.isEmpty()) {
                sb.append(" · ").append(u).append("重置");
            }
        }
        JSONObject rest = NativeData.obj(w, "rest");
        if (rest != null) {
            String u = NativeData.until(NativeData.str(rest, "until", ""));
            sb.append(" · 暂停使用");
            if (!u.isEmpty()) {
                sb.append(' ').append(u).append("恢复");
            }
        }
        if (NativeData.flag(w, "fallback")) {
            sb.append(" · 备用");
        }

        TextView info = ui.text(sb.toString(), 10.5f,
                used >= 90 ? M3.ERROR : M3.ON_SURFACE_VARIANT, false);
        info.setLineSpacing(ui.dp(1), 1f);
        info.setLayoutParams(ui.matchWrap(4));
        card.addView(info);

        card.addView(ui.quotaBar(Math.max(0, Math.min(100, used)),
                100 - Math.max(0, Math.min(100, used))));

        if (picked) {
            card.addView(stateLine(w, tries, done, status));
        }

        // 点开看这条请求的上下文窗口（跟网页上点一行一样）。
        // 用**这张卡自己**那条 route，而不是全局的「最新一条」——
        // 两个请求连着来时，点旧卡会打开新请求的上下文。
        final JSONObject mine = routeOfCard;
        card.addView(CtxInline.inline((android.app.Activity) host, ui, mine));
        ui.clickable(card, bg);
        card.setOnClickListener(v -> {
            if (mine != null) {
                CtxSheet.show((android.app.Activity) host, ui, mine);
            }
        });
        return card;
    }

    private View stateLine(JSONObject w, JSONArray tries, boolean done, int status) {
        String text;
        int role = M3.PRIMARY;

        JSONObject t = null;
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject x = tries.optJSONObject(i);
            if (x != null && NativeData.str(x, "id", "").equals(NativeData.str(w, "id", ""))) {
                t = x;
                break;
            }
        }

        if (t == null) {
            text = "这个请求没有经过它";
            role = M3.ON_SURFACE_VARIANT;
        } else if (!NativeData.flag(t, "done")) {
            long ms = System.currentTimeMillis()
                    - NativeData.parseTime(NativeData.str(t, "start", ""));
            text = "回答中… " + Math.max(1, ms / 1000) + "s";
        } else {
            int st = NativeData.num(t, "status");
            long ms = (long) NativeData.dec(t, "ms");
            if (st >= 400) {
                text = "失败（" + st + "）";
                role = M3.ERROR;
            } else {
                text = "回答了这个请求" + (ms > 0 ? " · " + NativeData.ms(ms) : "");
            }
        }

        TextView v = ui.textColor(text, Ui.SP_CAPTION, ui.col(role), true);
        v.setLayoutParams(ui.matchWrap(5));
        return v;
    }

    private View excluded(JSONObject route) {
        JSONArray left = NativeData.arr(route, "left");
        LinearLayout box = ui.column();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(16), ui.dp(2), ui.dp(16), 0);
        box.setLayoutParams(lp);
        if (left.length() == 0) {
            return box;
        }

        final LinearLayout detail = ui.column();
        final TextView arrow = ui.text("\u25B8", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        LinearLayout head = ui.row();
        TextView label = ui.text(left.length() + " 个被排除", 10.5f,
                M3.ON_SURFACE_VARIANT, false);
        head.addView(label, ui.weight(1));
        head.addView(arrow);
        head.setClickable(true);
        head.setOnClickListener(v -> {
            boolean open = detail.getVisibility() != View.VISIBLE;
            detail.setVisibility(open ? View.VISIBLE : View.GONE);
            arrow.setText(I18n.t(open ? "\u25BE" : "\u25B8"));
        });
        box.addView(head);

        for (int i = 0; i < left.length(); i++) {
            JSONObject w = left.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String who = NativeData.str(w, "who", NativeData.str(w, "name", "?"));
            StringBuilder why = new StringBuilder();
            if (NativeData.flag(w, "barred")) {
                why.append("不服务这个模型");
            }
            if (NativeData.flag(w, "unlisted")) {
                if (why.length() > 0) {
                    why.append(" · ");
                }
                why.append("仅供路由组");
            }
            JSONObject rest = NativeData.obj(w, "rest");
            if (rest != null) {
                if (why.length() > 0) {
                    why.append(" · ");
                }
                why.append("暂停使用");
            }
            if (why.length() == 0) {
                why.append("不在候选里");
            }
            TextView t = ui.text("· " + who + "：" + why, Ui.SP_TINY,
                    M3.ON_SURFACE_VARIANT, false);
            t.setPadding(ui.dp(8), ui.dp(2), 0, 0);
            detail.addView(t);
        }
        detail.setVisibility(View.GONE);
        box.addView(detail);
        return box;
    }

    private boolean isPaced(JSONObject w) {
        return "pace".equals(NativeData.str(w, "routing", ""));
    }

    private String shortModel(String m) {
        int slash = m.indexOf('/');
        return slash > 0 && slash < m.length() - 1 ? m.substring(slash + 1) : m;
    }

    private String brief(double v) {
        long n = Math.round(v);
        if (n < 100_000) {
            if (v == Math.rint(v)) {
                return String.valueOf(n);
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

    static final class RouteLines extends View {

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Ui ui;
        private boolean horizontal = false;
        private boolean dots = false;

        RouteLines(android.content.Context ctx, Ui ui) {
            super(ctx);
            this.ui = ui;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(ui.dp(1.8f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            // 网页那种青色虚线，默认就画出来（淡一点），活跃/失败再变色
            paint.setColor(0xCC7DD3C0);
            float dash = ui.dp(5);
            paint.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{dash, dash * 0.85f}, 0));
        }

        void setHorizontal(boolean h) {
            this.horizontal = h;
            invalidate();
        }

        void setDots(boolean d) {
            this.dots = d;
            invalidate();
        }

        void setLive(boolean live, boolean failed) {
            float dash = ui.dp(5);
            paint.setPathEffect(new android.graphics.DashPathEffect(
                    new float[]{dash, dash * 0.85f}, 0));
            if (failed) {
                paint.setColor(0xFFE24B4B);
            } else if (live) {
                paint.setColor(0xFF7DD3C0);
            } else {
                paint.setColor(0x997DD3C0);
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            path.reset();
            if (ui.polished) {
                paint.setColor(ui.col(M3.PRIMARY));
                if (horizontal) {
                    float y = h * 0.5f;
                    path.moveTo(0, y);
                    path.lineTo(w, y);
                } else {
                    path.moveTo(w * 0.5f, 0);
                    path.lineTo(w * 0.5f, h);
                }
            } else if (horizontal) {
                float y = h * 0.5f;
                path.moveTo(0, y);
                path.quadTo(w * 0.35f, y - h * 0.25f, w * 0.5f, y);
                path.quadTo(w * 0.65f, y + h * 0.25f, w, y);
            } else {
                float fromX = w * 0.72f;
                float toX = w * 0.12f;
                path.moveTo(fromX, 0);
                path.lineTo(fromX, h * 0.45f);
                path.quadTo(fromX, h * 0.8f, toX, h * 0.8f);
                path.lineTo(toX, h);
            }
            canvas.drawPath(path, paint);
            if (dots) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setStyle(Paint.Style.FILL);
                p.setColor(paint.getColor());
                canvas.drawCircle(w * 0.97f, h * 0.5f, ui.dp(2.6f), p);
            }
        }
    }

    /** 垂直 LinearLayout 的子项必须显式给 WRAP_CONTENT，否则会和别的子项平分整屏高度。 */
    private LinearLayout.LayoutParams wrapLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }


    /** 实时路由图里「magpie」节点显示的主机地址：看板模式显示远端地址。 */
    private static String magpieNodeLabel(NativeHome host) {
        if (Prefs.dashboardActive(host)) {
            String b = MagpieApi.base(host);
            try {
                java.net.URI u = java.net.URI.create(b);
                String h = u.getHost();
                int p = u.getPort();
                if (h != null && !h.isEmpty()) {
                    return h + (p > 0 ? ":" + p : "");
                }
            } catch (Throwable ignored) {
            }
            return b;
        }
        return Prefs.browserHost(host) + ":" + GatewayService.gatewayPort(host);
    }
}
