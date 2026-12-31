package com.magpie.android;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 「请求」区：实时 / 今天 / 昨天 / 更早的日期 标签栏 + 请求列表。
 *
 * <p>照网页来：
 * <pre>
 * 请求
 * [实时] [今天 686] [昨天 562] [11-12 804] [11-11 1209] …
 * ─────────────────────────────────
 * 15:57  minimax-m3.1-flash    4.4s
 *        天枢 · AstrBot · 1.2k token · $0.0004
 * </pre>
 *
 * <p>数据两路：
 * <ul>
 *   <li>「实时」——{@code /api/gateway/trace}（跟 {@link LivePanel} 同一个源，
 *       这里只用它的 routes 列成流水）</li>
 *   <li>「今天/昨天/更早」——{@code /api/gateway/history?day=YYYY-MM-DD}，
 *       带 {@code days[]} 给出每一天的请求数（就是标签上那些数字）</li>
 * </ul>
 */
final class TraceLog {

    /** 每个标签最多展示的请求卡片数，不影响网关统计和日期标签的总数。 */
    private static final int REQUEST_LIMIT = 15;

    private final NativeHome host;
    private final Ui ui;

    private final LinearLayout root;
    private final LinearLayout tabs;
    private final LinearLayout list;

    /** 每天的请求数（来自 history 的 days[]），按日期从新到旧。 */
    private final List<String[]> days = new ArrayList<>();  // [day, requests]
    /** 当前选中的标签：null=实时，否则是日期。 */
    private String selected;
    /** 每次切换标签递增，迟到的历史回调不得覆盖当前画面。 */
    private int dayGen;

    /** 实时的最近若干条。 */
    private JSONArray liveRoutes = new JSONArray();

    /**
     * 已合并过的实时条目，按 route id 去重。
     *
     * <p>{@link LivePanel} 的长轮询每 26 秒最多回一次，每次只带「变化的」
     * 路由；只靠最新一批的话，前一条会从列表里消失。这里按 id 保留最近的请求。
     */
    private final java.util.LinkedHashMap<Long, JSONObject> liveBuffer =
            new java.util.LinkedHashMap<>();

    /** 已经自动从「实时」切到最近有记录的一天，只切一次。 */
    private boolean fallbackDone;

    /** route id → /api/usage/requests 的行（取 ep 协议转换、access、ws 徽标用）。 */
    private final java.util.Map<Long, JSONObject> usageMeta =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean metaFetching;
    private volatile long metaFetchedAt;

    TraceLog(NativeHome host, Ui ui) {
        this.host = host;
        this.ui = ui;

        root = ui.column();
        // 自己在该方向上必须 wrap：父级是竖直 LinearLayout 时，
        // MATCH_PARENT 会让几个子项平分整屏高度，中间凭空多出空白
        root.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout head = ui.row();
        head.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(2));
        head.addView(ui.text("请求", Ui.SP_BODY_LG, M3.ON_SURFACE, true), ui.weight(1));
        root.addView(head, wrapLp());

        // 两个子块都要 wrap_content：不给 LayoutParams 的话，垂直 LinearLayout
        // 会把它们按 MATCH_PARENT 平分高度，中间就凭空多出一大段空白
        tabs = ui.row();
        tabs.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(2));
        root.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        list = ui.column();
        list.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), 0);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        paintTabs();
        showEmpty();
    }

    View view() {
        return root;
    }

    // ------------------------------------------------------------------

    /** 拉日期列表（一次），然后画标签。只留今天、昨天两个。 */
    void loadDays() {
        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.get(host, "/api/gateway/history?day=", 8000, 20000);
            if (!r.ok()) {
                return;
            }
            JSONObject o = r.json();
            JSONArray arr = NativeData.arr(o, "days");
            // 只保留今天和昨天，更早的历史不要了
            java.text.SimpleDateFormat todayFmt = new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US);
            long now = System.currentTimeMillis();
            long dayMs = 24L * 3600 * 1000;
            String today = todayFmt.format(new java.util.Date(now));
            String yesterday = todayFmt.format(new java.util.Date(now - dayMs));
            List<String[]> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject d = arr.optJSONObject(i);
                if (d == null) {
                    continue;
                }
                String day = NativeData.str(d, "day", "");
                if (!day.equals(today) && !day.equals(yesterday)) {
                    continue;
                }
                out.add(new String[]{
                        day,
                        String.valueOf(NativeData.num(d, "requests"))});
                if (out.size() >= 2) {
                    break;
                }
            }
            fetchUsageMetaFor(null);
            host.post(() -> {
                days.clear();
                days.addAll(out);
                paintTabs();
                // 日期齐了才知道「实时」空不空：实时没数据、但今天有记录，
                // 就直接切到今天，别让用户对着空列表猜是不是坏了
                if (selected == null && liveRoutes.length() == 0 && !days.isEmpty()) {
                    selected = days.get(0)[0];
                    paintTabs();
                    loadDay(selected);
                } else if (selected == null) {
                    render();
                }
            });
        });
    }

    /** 后台线程：拉用量台账行，按 route_id 记下协议/接入方式徽标数据；失败忽略。 */
    private void fetchUsageMetaFor(String day) {
        try {
            String path = day == null
                    ? "/api/usage/requests?period=today&limit=500"
                    : "/api/usage/requests?period=30d&limit=500&day=" + android.net.Uri.encode(day);
            MagpieApi.Result r = MagpieApi.get(host, path, 8000, 25000);
            if (!r.ok()) {
                return;
            }
            JSONObject o = r.json();
            JSONArray rows = NativeData.arr(o, "rows");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject x = rows.optJSONObject(i);
                if (x == null) {
                    continue;
                }
                long rid = NativeData.lng(x, "route_id");
                if (rid != 0) {
                    usageMeta.put(rid, x);
                }
            }
            metaFetchedAt = System.currentTimeMillis();
        } catch (Throwable ignored) {
        }
    }

    /** 实时标签：有路由缺徽标数据时后台补拉（节流）；拉完重画实时列表。 */
    private void maybeFetchLiveMeta() {
        if (metaFetching) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - metaFetchedAt < 4000) {
            return;
        }
        boolean missing = false;
        for (int i = 0; i < liveRoutes.length(); i++) {
            JSONObject r = liveRoutes.optJSONObject(i);
            if (r != null && !usageMeta.containsKey(r.optLong("id", 0))) {
                missing = true;
                break;
            }
        }
        if (!missing) {
            return;
        }
        metaFetching = true;
        host.bg(() -> {
            try {
                fetchUsageMetaFor(null);
            } finally {
                metaFetching = false;
            }
            host.post(() -> {
                if (selected == null) {
                    render();
                }
            });
        });
    }

    /** 实时那一栏的数据（由 LivePanel 的轮询顺手带过来）。 */
    void setLive(JSONArray routes) {
        if (routes == null) {
            return;
        }
        for (int i = 0; i < routes.length(); i++) {
            JSONObject r = routes.optJSONObject(i);
            if (r == null) {
                continue;
            }
            liveBuffer.put(r.optLong("id", 0), r);
        }
        while (liveBuffer.size() > REQUEST_LIMIT) {
            java.util.Iterator<Long> it = liveBuffer.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
        liveRoutes = new JSONArray();
        for (JSONObject r : liveBuffer.values()) {
            liveRoutes.put(r);
        }
        if (selected == null) {
            render();
            maybeFetchLiveMeta();
        }
    }

    // ------------------------------------------------------------------

    private void paintTabs() {
        tabs.removeAllViews();
        // 实时
        addTab("实时", null);
        for (String[] d : days) {
            String label = dayLabel(d[0]);
            if (d[1] != null && !d[1].isEmpty() && !"0".equals(d[1])) {
                label += " " + d[1];
            }
            addTab(label, d[0]);
        }
    }

    private void addTab(String label, final String day) {
        boolean on = (day == null && selected == null)
                || (day != null && day.equals(selected));
        TextView t = on
                ? ui.textColor(label, Ui.SP_CAPTION, Pastel.fg(host, Pastel.SKY), true)
                : ui.text(label, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        t.setBackground(on ? ui.round(Pastel.fill(host, Pastel.SKY, 0x42), 999) : null);
        t.setOnClickListener(v -> {
            if (day == null ? selected == null : day.equals(selected)) {
                return;
            }
            dayGen++;
            selected = day;
            paintTabs();
            if (day == null) {
                render();
            } else {
                loadDay(day);
            }
        });
        LinearLayout.LayoutParams lp = ui.wrap();
        lp.rightMargin = ui.dp(8);
        tabs.addView(t, lp);
    }

    /** 标签上的日期：今天 / 昨天 / 11-12。 */
    private String dayLabel(String day) {
        if (day == null || day.isEmpty()) {
            return "";
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US);
        try {
            long at = f.parse(day).getTime();
            long now = System.currentTimeMillis();
            long dayMs = 24L * 3600 * 1000;
            java.text.SimpleDateFormat today = new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US);
            String t0 = today.format(new java.util.Date(now));
            String t1 = today.format(new java.util.Date(now - dayMs));
            if (day.equals(t0)) {
                return "今天";
            }
            if (day.equals(t1)) {
                return "昨天";
            }
            return day.substring(5); // MM-DD
        } catch (Exception e) {
            return day;
        }
    }

    // ------------------------------------------------------------------

    private void render() {
        list.removeAllViews();
        if (liveRoutes == null || liveRoutes.length() == 0) {
            showEmpty();
            return;
        }
        // setLive 已限制条数，倒序展示即可。
        for (int i = liveRoutes.length() - 1; i >= 0; i--) {
            JSONObject r = liveRoutes.optJSONObject(i);
            if (r != null) {
                list.addView(row(r));
            }
        }
    }

    private void showEmpty() {
        list.removeAllViews();
        // 「实时」是网关内存里那几条：网关刚重启过就是空的，但历史里明明有
        // 几百条。这种情况下直接把视图切到最近有记录的那天，否则用户会以为
        // 整个请求区坏了。

        TextView t = ui.text("magpie 启动以来还没有请求", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, ui.dp(20), 0, ui.dp(8));
        list.addView(t, wrapLp());

        TextView hint = ui.text("agent 经 magpie 发出的每个请求都列在这里：由谁应答、"
                        + "为何选它，以及每次尝试。更早的请求按天保存，在上面的日期里查看。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        hint.setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(12));
        hint.setLineSpacing(ui.dp(2), 1f);
        list.addView(hint, wrapLp());
    }

    private void loadDay(final String day) {
        final int myGen = ++dayGen;
        list.removeAllViews();
        TextView loading = ui.text("正在读取 " + day + " 的记录…", Ui.SP_CAPTION,
                M3.ON_SURFACE_VARIANT, false);
        loading.setPadding(0, ui.dp(16), 0, 0);
        list.addView(loading);

        host.bg(() -> {
            MagpieApi.Result r = MagpieApi.get(host,
                    "/api/gateway/history?day=" + android.net.Uri.encode(day), 8000, 25000);
            if (!r.ok()) {
                host.post(() -> {
                    if (myGen != dayGen || selected == null || !day.equals(selected)) return;
                    list.removeAllViews();
                    TextView t = ui.text("读不到这一天的记录：" + r.why(), 11.5f,
                            M3.ERROR, false);
                    t.setPadding(0, ui.dp(16), 0, 0);
                    list.addView(t);
                });
                return;
            }
            // 关键：17MB 的 history JSON 绝不能在主线程 new JSONObject ——
            // 会把 256MB 堆打满直接 OOM。在后台线程解析，只把最近展示的几条
            // 小对象带回去，主线程只负责画 View。
            final JSONArray last;
            try {
                JSONObject o = new JSONObject(r.body);
                JSONArray routes = NativeData.arr(o, "routes");
                int n = Math.min(routes.length(), REQUEST_LIMIT);
                last = new JSONArray();
                // History 返回 oldest first；从末尾取，最新的在上。
                for (int i = routes.length() - 1; i >= routes.length() - n; i--) {
                    JSONObject x = routes.optJSONObject(i);
                    if (x != null) {
                        last.put(x);
                    }
                }
            } catch (Throwable t) {
                final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                host.post(() -> {
                    if (myGen != dayGen || selected == null || !day.equals(selected)) return;
                    list.removeAllViews();
                    TextView e = ui.text("记录解析失败：" + msg, Ui.SP_CAPTION, M3.ERROR, false);
                    e.setPadding(0, ui.dp(16), 0, 0);
                    list.addView(e);
                });
                return;
            }
            fetchUsageMetaFor(day);
            host.post(() -> {
                if (myGen != dayGen || selected == null || !day.equals(selected)) return;
                list.removeAllViews();
                if (last.length() == 0) {
                    TextView t = ui.text("这一天没有记录", Ui.SP_CAPTION,
                            M3.ON_SURFACE_VARIANT, false);
                    t.setPadding(0, ui.dp(16), 0, 0);
                    list.addView(t);
                    return;
                }
                for (int i = 0; i < last.length(); i++) {
                    JSONObject x = last.optJSONObject(i);
                    if (x != null) {
                        list.addView(row(x));
                    }
                }
            });
        });
    }

    /** 一条请求：卡片，含 时间/AGENT/状态/请求模型/实际模型/供应商·账号/输入/输出/费用/耗时/首字/速度；放不下自动换行。 */
    private View row(JSONObject r) {
        LinearLayout box = ui.column();
        box.setBackground(ui.card(18f));
        box.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = ui.dp(10);
        box.setLayoutParams(blp);

        box.setClickable(true);
        box.setFocusable(true);
        box.setOnClickListener(v -> {
            if (box.getTag() instanceof JSONObject) {
                CtxSheet.show((android.app.Activity) host, ui, (JSONObject) box.getTag());
            }
        });
        box.setTag(r);

        int status = NativeData.num(r, "status");
        boolean canceled = NativeData.flag(r, "canceled");
        boolean done = NativeData.flag(r, "done");
        boolean bad = status >= 400 || canceled;

        // ---- 顶行：时间 · AGENT · 状态 ----
        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = ui.mono(clockText(NativeData.str(r, "time", "")), 10.5f, M3.ON_SURFACE_VARIANT);
        top.addView(t);

        String agentId = NativeData.str(r, "agent", "");
        String agentName = agentDisplay(agentId);
        TextView agIcon = ui.text(ProviderIcons.initial(agentName), 9.5f, M3.ON_TERTIARY_CONTAINER, true);
        agIcon.setGravity(Gravity.CENTER);
        agIcon.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 99f));
        LinearLayout.LayoutParams aglp = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
        aglp.leftMargin = ui.dp(8);
        top.addView(agIcon, aglp);

        TextView agName = ui.text(agentName, Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        agName.setSingleLine(true);
        agName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams anlp = ui.weight(1f);
        anlp.leftMargin = ui.dp(8);
        top.addView(agName, anlp);

        String stStr;
        if (status > 0) {
            stStr = String.valueOf(status);
        } else if (canceled) {
            stStr = I18n.t("已取消");
        } else if (!done) {
            stStr = I18n.t("进行中");
        } else {
            stStr = "";
        }
        if (!stStr.isEmpty()) {
            View dot = new View(host);
            dot.setBackground(ui.round(ui.col(bad ? M3.ERROR : M3.TERTIARY), 99f));
            top.addView(dot, new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8)));
            TextView st = ui.textColor(stStr, Ui.SP_CAPTION,
                    ui.col(bad ? M3.ERROR_TEXT : M3.TERTIARY_TEXT), true);
            LinearLayout.LayoutParams stlp = ui.wrap();
            stlp.leftMargin = ui.dp(6);
            top.addView(st, stlp);
        }
        box.addView(top);

        // ---- 请求模型 / 实际模型（两列并排，各自可换行） ----
        LinearLayout modelRow = ui.row();
        modelRow.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams mlp = ui.matchWrap(12);
        modelRow.setLayoutParams(mlp);
        String reqModel = NativeData.str(r, "model", "?");
        String served = servedModel(r);
        modelRow.addView(kvColumn("请求模型", reqModel), ui.weight(1f));
        LinearLayout.LayoutParams second = ui.weight(1f);
        second.leftMargin = ui.dp(12);
        modelRow.addView(kvColumn("实际模型", served), second);
        box.addView(modelRow);

        // ---- 供应商 · 账号 ----
        String provider = NativeData.str(r, "provider", "");
        JSONObject pick = pickedOrder(r);
        String provName = pick == null ? NativeData.pretty(provider)
                : NativeData.str(pick, "name", NativeData.pretty(provider));
        if (provName == null || provName.isEmpty()) {
            provName = NativeData.pretty(provider);
        }
        String iconName = pick == null ? "" : NativeData.str(pick, "icon", "");
        String preset = pick == null ? "" : NativeData.str(pick, "preset", "");
        android.graphics.drawable.Drawable pIcon =
                ProviderIcons.drawable(host, iconName, provider, preset);
        String who = pick == null ? "" : NativeData.str(pick, "who", "");
        if (who.isEmpty() && pick != null) {
            who = NativeData.str(pick, "user", "");
        }
        String kind = pick == null ? "" : NativeData.str(pick, "kind", "");

        LinearLayout.LayoutParams wlbl = ui.matchWrap(12);
        box.addView(ui.text("供应商 · 账号", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false), wlbl);

        FlowLayout whoFlow = new FlowLayout(host, ui.dp(10), ui.dp(6));
        LinearLayout provUnit = ui.row();
        if (pIcon != null) {
            android.widget.ImageView iv = new android.widget.ImageView(host);
            iv.setImageDrawable(pIcon);
            iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            provUnit.addView(iv, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
        }
        TextView pn = ui.text(provName, Ui.SP_BODY, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams pnlp = ui.wrap();
        pnlp.leftMargin = ui.dp(5);
        provUnit.addView(pn, pnlp);
        whoFlow.addView(provUnit);

        if (!who.isEmpty()) {
            TextView wv = ui.text(who, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, true);
            whoFlow.addView(wv);
        }
        if (!kind.isEmpty()) {
            String kindText = "key".equals(kind) ? I18n.t("密钥") : ("account".equals(kind) ? I18n.t("账号") : "");
            if (!kindText.isEmpty()) {
                whoFlow.addView(badge(kindText, false));
            }
        }
        String effort = NativeData.effortLabel(r);
        if (!effort.isEmpty()) {
            whoFlow.addView(badge(effort, false));
        }
        JSONObject meta = usageMeta.get(r.optLong("id", 0));
        if (meta != null) {
            String access = NativeData.str(meta, "access", "");
            if ("subscription".equals(access)) {
                whoFlow.addView(badge(I18n.t("订阅账号"), false));
            } else if ("api".equals(access)) {
                whoFlow.addView(badge("API", false));
            }
            String proto = protoBadge(meta);
            if (!proto.isEmpty()) {
                whoFlow.addView(badge(proto, false));
            }
        }
        box.addView(whoFlow);

        // ---- 数值行：输入/输出/费用/耗时/首字/速度（放不下自动换行） ----
        FlowLayout nums = new FlowLayout(host, ui.dp(16), ui.dp(8));
        LinearLayout.LayoutParams nlp = ui.matchWrap(12);
        nums.setLayoutParams(nlp);

        org.json.JSONArray usage = NativeData.arr(r, "usage");
        org.json.JSONObject u0 = usage.length() > 0 ? usage.optJSONObject(0) : null;
        long inWhole = 0;
        long outTok = 0;
        if (u0 != null) {
            long in = NativeData.lng(u0, "in");
            long cr = NativeData.lng(u0, "cache_read");
            long cw = NativeData.lng(u0, "cache_write");
            inWhole = in + cr + cw;
            outTok = NativeData.lng(u0, "out");
        }
        if (outTok <= 0) {
            outTok = NativeData.lng(r, "out");
        }
        if (inWhole <= 0) {
            long total = NativeData.lng(r, "tokens");
            if (total > 0) {
                inWhole = Math.max(0, total - outTok);
            }
        }
        long ms = (long) NativeData.dec(r, "ms");
        long ttft = ttftOf(r);
        long speed = speedOfRow(r, ttft);
        double cost = NativeData.dec(r, "cost");

        double hit = CacheHit.pct(u0);
        if (bad) {
            nums.addView(metric("输入（含缓存）", "—", M3.ON_SURFACE));
            nums.addView(metric("输出", "—", M3.ON_SURFACE));
            nums.addView(metric("缓存命中", "—", M3.ON_SURFACE));
            nums.addView(metric("费用", "—", M3.ON_SURFACE));
            nums.addView(metric("耗时", "—", M3.ON_SURFACE));
            StringBuilder note = new StringBuilder();
            if (canceled) {
                note.append(I18n.t("已取消"));
                if (status > 0) {
                    note.append(" · ").append(I18n.t("上游")).append(" ").append(status);
                }
            } else {
                note.append(I18n.t("失败"));
                if (status > 0) {
                    note.append(" · ").append(status);
                }
            }
            nums.addView(metric("", note.toString(), bad ? M3.ERROR_TEXT : M3.ON_SURFACE_VARIANT));
        } else {
            nums.addView(metric("输入（含缓存）", inWhole > 0 ? NativeData.tokens(inWhole) : "—", M3.ON_SURFACE));
            nums.addView(metric("输出", outTok > 0 ? NativeData.count(outTok) : "—", M3.ON_SURFACE));
            nums.addView(metric("缓存命中", hit >= 0 ? NativeData.percent(hit) : "—", M3.TERTIARY_TEXT));
            nums.addView(metric("费用", cost > 0 ? NativeData.cost(cost) : "—", M3.TERTIARY_TEXT));
            LinearLayout timeItem = ui.row();
            TextView tk = ui.text("耗时", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
            timeItem.addView(tk);
            TextView tv = ui.textColor(ms > 0 ? NativeData.ms(ms) : "—", Ui.SP_BODY, ui.col(M3.ON_SURFACE), true);
            LinearLayout.LayoutParams tlp = ui.wrap();
            tlp.leftMargin = ui.dp(6);
            timeItem.addView(tv, tlp);
            if (ttft > 0) {
                TextView ft = ui.text("首字 " + NativeData.ms(ttft), Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                LinearLayout.LayoutParams flp = ui.wrap();
                flp.leftMargin = ui.dp(8);
                timeItem.addView(ft, flp);
            }
            nums.addView(timeItem);
            nums.addView(metric("速度", speed > 0 ? speed + " token/秒" : "—", M3.PRIMARY));
        }
        box.addView(nums);

        return box;
    }

    /** 协议名：/v1/messages → Anthropic；/v1/responses → Responses；/v1/chat/completions → Chat；generateContent → Gemini。 */
    private static String protoOf(String path) {
        if (path == null) {
            return "";
        }
        String p = path.toLowerCase(java.util.Locale.US);
        if (p.contains("/messages")) {
            return "Anthropic";
        }
        if (p.contains("/responses")) {
            return "Responses";
        }
        if (p.contains("/chat/completions")) {
            return "Chat";
        }
        if (p.contains("generatecontent") || p.contains("/generate")) {
            return "Gemini";
        }
        return "";
    }

    /** 协议徽标文案：与网页 usage 请求表一致（Chat → Responses、· WS 等）。 */
    private static String protoBadge(JSONObject meta) {
        if (meta == null || "log".equals(NativeData.str(meta, "source", ""))) {
            return "";
        }
        String ep = NativeData.str(meta, "ep", "");
        if (ep.isEmpty()) {
            return "";
        }
        String[] parts = ep.split(" → ");
        String from = protoOf(parts[0]);
        String to = parts.length > 1 ? protoOf(parts[1]) : from;
        if (to.isEmpty()) {
            return "";
        }
        if (from.isEmpty()) {
            from = to;
        }
        String s = from.equals(to) ? to : from + " → " + to;
        if (NativeData.flag(meta, "ws")) {
            s += " · WS";
        }
        return s;
    }

    /** 小标签：K-V 列（label 上，value 下，value 可换行）。 */
    private View kvColumn(String label, String value) {
        LinearLayout col = ui.column();
        col.addView(ui.text(label, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false));
        TextView v = ui.text(value == null || value.isEmpty() ? "—" : value, Ui.SP_BODY, M3.ON_SURFACE, true);
        v.setSingleLine(false);
        v.setEllipsize(null);
        LinearLayout.LayoutParams lp = ui.matchWrap(4);
        v.setLayoutParams(lp);
        col.addView(v);
        return col;
    }

    /** 数字指标小项：label + value 横排，作为 FlowLayout 子项。 */
    private View metric(String label, String value, int valueRole) {
        LinearLayout item = ui.row();
        if (label != null && !label.isEmpty()) {
            item.addView(ui.text(label, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false));
        }
        TextView v = ui.textColor(value, Ui.SP_BODY, ui.col(valueRole), true);
        v.setFontFeatureSettings("tnum");
        LinearLayout.LayoutParams lp = ui.wrap();
        if (label != null && !label.isEmpty()) {
            lp.leftMargin = ui.dp(6);
        }
        item.addView(v, lp);
        return item;
    }

    private TextView badge(String text, boolean accent) {
        TextView b = ui.text(text, 9.5f,
                accent ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE_VARIANT, true);
        b.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        b.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 8f,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        return b;
    }

    /** 实际模型：route.served → 最后一条 try.served → route.model。 */
    private static String servedModel(JSONObject r) {
        String served = NativeData.str(r, "served", "");
        if (!served.isEmpty()) {
            return served;
        }
        JSONArray tries = NativeData.arr(r, "tries");
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject t = tries.optJSONObject(i);
            if (t != null) {
                String sv = NativeData.str(t, "served", "");
                if (!sv.isEmpty()) {
                    return sv;
                }
            }
        }
        return NativeData.str(r, "model", "—");
    }

    /** Agent 显示名：dsh → DeepSeek Harness、workbuddy → WorkBuddy，其它按 NativeData.pretty。 */
    private static String agentDisplay(String id) {
        if (id == null || id.isEmpty()) {
            return I18n.t("未知来源");
        }
        if ("dsh".equals(id)) {
            return "DeepSeek Harness";
        }
        if ("workbuddy".equals(id)) {
            return "WorkBuddy";
        }
        return NativeData.pretty(id);
    }

    /** 时刻：当天显示 HH:mm:ss，跨天显示 MM-dd HH:mm。 */
    private static String clockText(String iso) {
        long at = NativeData.parseTime(iso);
        if (at <= 0) {
            return "--:--";
        }
        java.util.Date d = new java.util.Date(at);
        if (System.currentTimeMillis() - at < 24L * 3600 * 1000) {
            return new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(d);
        }
        return new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(d);
    }

    /** 本次回答命中的 order 项（与 LivePanel 同逻辑）：按最后成功的 try id 找，找不到取第一条。 */
    private static JSONObject pickedOrder(JSONObject route) {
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

    private static String lastAnsweredId(JSONArray tries) {
        if (tries == null) {
            return null;
        }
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

    /** 自动换行的流式布局：子项放不下就折到下一行。 */
    private static final class FlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        FlowLayout(android.content.Context c, int hGap, int vGap) {
            super(c);
            this.hGap = hGap;
            this.vGap = vGap;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int widthSize = MeasureSpec.getSize(widthMeasureSpec);
            int maxW = Math.max(0, widthSize - getPaddingLeft() - getPaddingRight());
            int x = 0, y = 0, rowH = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) {
                    continue;
                }
                child.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > maxW) {
                    x = 0;
                    y += rowH + vGap;
                    rowH = 0;
                }
                x += cw + hGap;
                if (ch > rowH) {
                    rowH = ch;
                }
            }
            int height = getPaddingTop() + getPaddingBottom() + y + rowH;
            setMeasuredDimension(resolveSize(widthSize, widthMeasureSpec),
                    resolveSize(height, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int maxW = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int x = 0;
            int y = getPaddingTop();
            int rowH = 0;
            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) {
                    continue;
                }
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > maxW) {
                    x = 0;
                    y += rowH + vGap;
                    rowH = 0;
                }
                child.layout(getPaddingLeft() + x, y, getPaddingLeft() + x + cw, y + ch);
                x += cw + hGap;
                if (ch > rowH) {
                    rowH = ch;
                }
            }
        }
    }

    /** 首字耗时（毫秒）：优先 route.ttft，缺失时退到最后一条 try 的 ttft。 */
    private static long ttftOf(JSONObject r) {
        long v = NativeData.lng(r, "ttft");
        if (v > 0) {
            return v;
        }
        JSONArray tries = NativeData.arr(r, "tries");
        for (int i = tries.length() - 1; i >= 0; i--) {
            JSONObject t = tries.optJSONObject(i);
            if (t != null) {
                long tv = NativeData.lng(t, "ttft");
                if (tv > 0) {
                    return tv;
                }
            }
        }
        return 0;
    }

    /** 输出速度（token/秒）：近似网页算法，out / (ms - 首字耗时)。 */
    private static long speedOfRow(JSONObject r, long ttft) {
        long out = NativeData.lng(r, "out");
        double ms = NativeData.dec(r, "ms");
        if (out <= 0 || ms <= 0) {
            return 0;
        }
        long w = (long) ms - ttft;
        if (w < 100) {
            return 0;
        }
        // 上限保护：异常数据（如 <100ms 的短请求）不显示离谱速度
        if (out * 1000L > 10000L * w) {
            return 0;
        }
        return Math.round(out * 1000.0 / w);
    }
    /** 垂直 LinearLayout 的子项必须显式给 WRAP_CONTENT，否则会和别的子项平分整屏高度。 */
    private LinearLayout.LayoutParams wrapLp() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

}
