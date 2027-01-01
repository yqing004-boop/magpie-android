package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测速与健康检查：向选中的模型发一条极短请求（hi，最多 8 token），测首字延迟、总耗时和可用性，
 * 辅助判断供应商 / 模型当前是否可用、速度如何（辅助路由选择）。
 *
 * <p>只在本机模式可用；看板模式只读，不提供测速。测试会真实消耗极少量额度，
 * 所以默认不勾选，由用户手动勾选或点「每供应商首个」。
 */
final class SpeedTestSheet {

    private static final String RESULTS_KEY = "speed_results";
    private static final int MAX_CONCURRENT = 2;
    private static final int MAX_TOKENS = 8;

    private SpeedTestSheet() {
    }

    private static final class Raw {
        String id = "";
        String name = "";
        String provider = "";
    }

    private static final class Model {
        Raw raw;
        CheckBox box;
        TextView result;
        String resultText = "";
    }

    private static final class Result {
        boolean ok;
        long ttftMs;
        long totalMs;
        String err = "";

        static Result ok(long ttft, long total) {
            Result r = new Result();
            r.ok = true;
            r.ttftMs = ttft;
            r.totalMs = total;
            return r;
        }

        static Result fail(String why) {
            Result r = new Result();
            r.ok = false;
            r.err = why == null || why.isEmpty() ? "失败" : why;
            return r;
        }
    }

    private static final class State {
        final Activity act;
        final Ui ui;
        final Handler uiH = new Handler(Looper.getMainLooper());
        final List<Model> models = new ArrayList<>();
        final Map<String, Model> byId = new LinkedHashMap<>();
        final Set<String> selected = new LinkedHashSet<>();
        final AtomicBoolean stop = new AtomicBoolean(false);
        final List<HttpURLConnection> active =
                java.util.Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger done = new AtomicInteger(0);
        Dialog dialog;
        TextView summary;
        TextView startBtn;
        LinearLayout listBox;
        volatile boolean closed;
        volatile boolean running;
        int total;
        int okCount;
        int failCount;
        ExecutorService pool;

        State(Activity act, Ui ui) {
            this.act = act;
            this.ui = ui;
        }
    }

    static void show(final Activity act, final Ui ui) {
        final State st = new State(act, ui);
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        st.dialog = dialog;

        LinearLayout root = ui.column();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        root.setBackground(bg);
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 标题行 + 返回
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, ui.dp(2), 0, ui.dp(6));
        android.widget.ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 20);
        back.setRotation(180f);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(4), ui.dp(8), ui.dp(12), ui.dp(8));
        backHit.setClickable(true);
        backHit.setFocusable(true);
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        backHit.setOnClickListener(v -> dialog.dismiss());
        bar.addView(backHit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = ui.text("测速与健康", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        bar.addView(title, tlp);
        root.addView(bar);

        TextView desc = ui.text(
                "向勾选的模型发送一条极短请求（hi，最多 " + MAX_TOKENS
                        + " token），测首字延迟、总耗时和可用性，辅助选择路由。\n"
                        + "会真实消耗极少量额度；默认不勾选。仅本机模式可用。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        desc.setLineSpacing(ui.dp(2), 1f);
        desc.setLayoutParams(ui.matchWrap(8));
        root.addView(desc);

        if (Prefs.dashboardActive(act)) {
            TextView msg = ui.text("测速走本机网关链路，看板模式暂不支持。请关闭看板模式回到本机网关后再试。",
                    Ui.SP_BODY_LG, M3.ON_SURFACE_VARIANT, false);
            msg.setPadding(ui.dp(4), ui.dp(24), ui.dp(4), ui.dp(24));
            root.addView(msg);
            root.addView(new View(act), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            finishDialog(act, ui, dialog, root);
            return;
        }

        // 选择操作行
        LinearLayout selRow = ui.row();
        selRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams slp = ui.matchWrap(6);
        selRow.setLayoutParams(slp);
        TextView selAll = chip(ui, "全选", false);
        selAll.setOnClickListener(v -> selectAll(st, true));
        selRow.addView(selAll);
        TextView selNone = chip(ui, "清空", false);
        LinearLayout.LayoutParams nlp = ui.wrap();
        nlp.leftMargin = ui.dp(6);
        selNone.setOnClickListener(v -> selectAll(st, false));
        selRow.addView(selNone, nlp);
        TextView selOne = chip(ui, "每供应商首个", false);
        LinearLayout.LayoutParams olp = ui.wrap();
        olp.leftMargin = ui.dp(6);
        selOne.setOnClickListener(v -> selectOnePerProvider(st));
        selRow.addView(selOne, olp);
        root.addView(selRow);

        // 摘要 + 开始按钮
        LinearLayout actRow = ui.row();
        actRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams alp = ui.matchWrap(10);
        actRow.setLayoutParams(alp);
        st.summary = ui.text("正在读取模型列表…", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        st.summary.setLineSpacing(ui.dp(2), 1f);
        actRow.addView(st.summary, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        st.startBtn = chip(ui, "开始测速", true);
        st.startBtn.setOnClickListener(v -> onStartClicked(st));
        LinearLayout.LayoutParams blp = ui.wrap();
        blp.leftMargin = ui.dp(8);
        actRow.addView(st.startBtn, blp);
        root.addView(actRow);

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        st.listBox = ui.column();
        scroll.addView(st.listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        finishDialog(act, ui, dialog, root);
        loadModels(st);
    }

    private static void finishDialog(final Activity act, final Ui ui,
                                     final Dialog dialog, LinearLayout root) {
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode != android.view.KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                d.dismiss();
            }
            return true;
        });
        dialog.setOnDismissListener(d -> {
            if (activeState != null) {
                activeState.closed = true;
                activeState.stop.set(true);
                try {
                    synchronized (activeState.active) {
                        for (HttpURLConnection c : activeState.active) {
                            try {
                                c.disconnect();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                ExecutorService p = activeState.pool;
                if (p != null) {
                    p.shutdownNow();
                }
            }
        });
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        Ui.setupImmersiveDialog(dialog, ui);
        dialog.show();
        Ui.installDialogInsets(root, ui, 16, 10, 16);
    }

    /** 当前打开的测速面板状态（同一时间只有一个）。 */
    private static volatile State activeState;

    private static TextView chip(Ui ui, String label, boolean primary) {
        TextView b = ui.text(label, 12.5f,
                primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
        b.setBackground(primary
                ? ui.round(ui.col(M3.PRIMARY), 999)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999,
                        ui.col(M3.OUTLINE), 1f));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        return b;
    }

    private static void loadModels(final State st) {
        activeState = st;
        new Thread(() -> {
            final List<Raw> loaded = fetchModels(st.act);
            final String err = loaded == null ? "读不到模型列表（网关可能没启动）" : null;
            st.uiH.post(() -> {
                if (st.closed || st.act.isFinishing() || st.act.isDestroyed()) {
                    return;
                }
                if (loaded == null) {
                    st.listBox.removeAllViews();
                    TextView t = st.ui.text(err + "\n请确认网关正在运行，然后重新打开本页。",
                            Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
                    t.setPadding(st.ui.dp(4), st.ui.dp(20), st.ui.dp(4), st.ui.dp(8));
                    st.listBox.addView(t);
                    st.summary.setText(I18n.t("模型列表读取失败"));
                    st.startBtn.setVisibility(View.GONE);
                    return;
                }
                buildList(st, loaded);
            });
        }, "speed-models").start();
    }

    /** 从本机网关 /v1/models 读模型列表。 */
    private static List<Raw> fetchModels(Context ctx) {
        HttpURLConnection c = null;
        try {
            int port = GatewayService.gatewayPort(ctx);
            URL url = new URL("http://127.0.0.1:" + port + "/v1/models");
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(8000);
            c.setRequestProperty("Authorization", "Bearer magpie");
            c.setRequestProperty("Accept", "application/json");
            if (c.getResponseCode() != 200) {
                return null;
            }
            String body = readAll(c, 4 * 1024 * 1024);
            JSONObject o = new JSONObject(body);
            JSONArray data = o.optJSONArray("data");
            if (data == null) {
                return null;
            }
            List<Raw> out = new ArrayList<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject m = data.optJSONObject(i);
                if (m == null) {
                    continue;
                }
                String id = m.optString("id", "").trim();
                if (id.isEmpty()) {
                    continue;
                }
                Raw r = new Raw();
                r.id = id;
                String name = m.optString("display_name", "").trim();
                if (name.isEmpty()) {
                    name = m.optString("name", "").trim();
                }
                r.name = name.isEmpty() ? id : name;
                String prov = m.optString("owned_by", "").trim();
                if (prov.isEmpty()) {
                    int slash = id.indexOf('/');
                    prov = slash > 0 ? id.substring(0, slash) : "其他";
                }
                r.provider = prov;
                out.add(r);
            }
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void buildList(final State st, final List<Raw> raws) {
        st.models.clear();
        st.byId.clear();
        st.selected.clear();
        st.listBox.removeAllViews();
        JSONObject saved = savedResults(st.act);

        Map<String, List<Raw>> groups = new LinkedHashMap<>();
        for (Raw r : raws) {
            List<Raw> l = groups.get(r.provider);
            if (l == null) {
                l = new ArrayList<>();
                groups.put(r.provider, l);
            }
            l.add(r);
        }

        for (Map.Entry<String, List<Raw>> e : groups.entrySet()) {
            TextView head = st.ui.text(e.getKey() + " · " + e.getValue().size() + " 个模型",
                    Ui.SP_CAPTION, M3.PRIMARY, true);
            head.setLetterSpacing(st.ui.track(0.02f));
            head.setPadding(st.ui.dp(4), st.ui.dp(12), 0, st.ui.dp(4));
            st.listBox.addView(head);

            for (final Raw r : e.getValue()) {
                final Model m = new Model();
                m.raw = r;
                m.box = new CheckBox(st.act);
                m.box.setClickable(false);
                m.box.setFocusable(false);
                try {
                    m.box.setButtonTintList(ColorStateList.valueOf(st.ui.col(M3.PRIMARY)));
                } catch (Throwable ignored) {
                }

                LinearLayout row = st.ui.row();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(st.ui.dp(4), st.ui.dp(7), st.ui.dp(4), st.ui.dp(7));
                row.setClickable(true);
                row.setFocusable(true);
                Motion.press(row);

                row.addView(m.box, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                LinearLayout col = st.ui.column();
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = st.ui.dp(4);
                TextView name = st.ui.text(r.name, Ui.SP_BODY, M3.ON_SURFACE, true);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(name);
                TextView idv = st.ui.mono(r.id, 10.5f, M3.ON_SURFACE_VARIANT);
                idv.setSingleLine(true);
                idv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                col.addView(idv, st.ui.matchWrap(2));
                m.result = st.ui.text("", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
                m.result.setVisibility(View.GONE);
                m.result.setLineSpacing(st.ui.dp(2), 1f);
                col.addView(m.result, st.ui.matchWrap(3));
                row.addView(col, clp);

                row.setOnClickListener(v -> {
                    if (st.running) {
                        return;
                    }
                    boolean on = !st.selected.contains(r.id);
                    if (on) {
                        st.selected.add(r.id);
                    } else {
                        st.selected.remove(r.id);
                    }
                    m.box.setChecked(on);
                    updateStartLabel(st);
                });

                // 上次结果
                if (saved != null && saved.has(r.id)) {
                    JSONObject sv = saved.optJSONObject(r.id);
                    if (sv != null) {
                        m.resultText = formatSaved(sv);
                        showResult(st, m, m.resultText, sv.optBoolean("ok", false), true);
                    }
                }

                st.listBox.addView(row);
                st.models.add(m);
                st.byId.put(r.id, m);
            }
        }
        if (st.models.isEmpty()) {
            TextView t = st.ui.text("没有读到可用模型", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
            t.setPadding(st.ui.dp(4), st.ui.dp(20), st.ui.dp(4), st.ui.dp(8));
            st.listBox.addView(t);
        }
        updateStartLabel(st);
    }

    private static void updateStartLabel(State st) {
        if (st.startBtn == null) {
            return;
        }
        if (st.running) {
            st.startBtn.setText(I18n.t("停止测速"));
            return;
        }
        int n = st.selected.size();
        st.startBtn.setText(I18n.t(n > 0 ? "开始测速（" + n + "）" : "开始测速"));
        if (st.summary != null) {
            st.summary.setText(I18n.t("已选 " + n + " / " + st.models.size() + " 个模型"));
        }
    }

    private static void selectAll(State st, boolean on) {
        if (st.running) {
            return;
        }
        st.selected.clear();
        for (Model m : st.models) {
            if (on) {
                st.selected.add(m.raw.id);
            }
            m.box.setChecked(on);
        }
        st.summary.setText(I18n.t("已选 " + st.selected.size() + " / " + st.models.size() + " 个模型"));
        updateStartLabel(st);
    }

    private static void selectOnePerProvider(State st) {
        if (st.running) {
            return;
        }
        st.selected.clear();
        Set<String> seen = new LinkedHashSet<>();
        for (Model m : st.models) {
            m.box.setChecked(false);
        }
        for (Model m : st.models) {
            if (seen.add(m.raw.provider)) {
                st.selected.add(m.raw.id);
                m.box.setChecked(true);
            }
        }
        st.summary.setText(I18n.t("已选每个供应商的首个模型（" + st.selected.size() + " 个）"));
        updateStartLabel(st);
    }

    private static void onStartClicked(State st) {
        if (st.running) {
            st.stop.set(true);
            st.startBtn.setText(I18n.t("正在停止…"));
            try {
                synchronized (st.active) {
                    for (HttpURLConnection c : st.active) {
                        try {
                            c.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (st.selected.isEmpty()) {
            I18n.toast(st.act, "请先勾选要测速的模型", Toast.LENGTH_SHORT).show();
            return;
        }
        startTests(st);
    }

    private static void startTests(final State st) {
        st.running = true;
        st.stop.set(false);
        st.done.set(0);
        st.total = st.selected.size();
        st.okCount = 0;
        st.failCount = 0;
        st.startBtn.setText(I18n.t("停止测速"));
        st.summary.setText(I18n.t("测速中 0 / " + st.total + "…"));
        final List<String> ids = new ArrayList<>(st.selected);
        for (String id : ids) {
            Model m = st.byId.get(id);
            if (m != null) {
                showResult(st, m, "排队中…", false, false);
                m.result.setTextColor(st.ui.col(M3.ON_SURFACE_VARIANT));
            }
        }
        st.pool = Executors.newFixedThreadPool(MAX_CONCURRENT);
        for (final String id : ids) {
            st.pool.submit(() -> {
                if (st.stop.get() || st.closed) {
                    return;
                }
                final Model m = st.byId.get(id);
                if (m != null) {
                    st.uiH.post(() -> {
                        if (!st.closed) {
                            showResult(st, m, "测速中…", false, false);
                            m.result.setTextColor(st.ui.col(M3.PRIMARY));
                        }
                    });
                }
                final Result r = testOne(st.act, id, st.stop, st.active);
                if (!"已停止".equals(r.err)) {
                    saveResult(st.act, id, r);   // 用户手动停止的不覆盖上次结果
                }
                st.uiH.post(() -> {
                    if (st.closed || st.act.isFinishing() || st.act.isDestroyed()) {
                        return;
                    }
                    int d = st.done.incrementAndGet();
                    if (r.ok) {
                        st.okCount++;
                    } else {
                        st.failCount++;
                    }
                    Model mm = st.byId.get(id);
                    if (mm != null) {
                        showResult(st, mm, formatResult(r), r.ok, false);
                    }
                    st.summary.setText(I18n.t("完成 " + d + " / " + st.total
                            + " · 成功 " + st.okCount + " · 失败 " + st.failCount));
                    if (d >= st.total) {
                        finishTests(st);
                    }
                });
            });
        }
    }

    private static void finishTests(State st) {
        st.running = false;
        ExecutorService p = st.pool;
        st.pool = null;
        if (p != null) {
            p.shutdownNow();
        }
        if (st.stop.get()) {
            st.summary.setText(I18n.t("已停止 · 完成 " + st.done.get() + " / " + st.total
                    + " · 成功 " + st.okCount + " · 失败 " + st.failCount));
        }
        st.startBtn.setText(I18n.t("重新测速（" + st.selected.size() + "）"));
    }

    private static void showResult(State st, Model m, String text, boolean ok, boolean saved) {
        m.resultText = text;
        m.result.setVisibility(View.VISIBLE);
        m.result.setText(I18n.t(text));
        m.result.setTextColor(st.ui.col(ok ? M3.TERTIARY : M3.ERROR));
    }

    private static String formatResult(Result r) {
        if (!r.ok) {
            return "失败：" + r.err;
        }
        String ttft = r.ttftMs > 0 ? r.ttftMs + "ms" : "—";
        return "首字 " + ttft + " · 总 " + I18n.format(Locale.US, "%.1fs", r.totalMs / 1000.0)
                + " · 正常";
    }

    private static String formatSaved(JSONObject o) {
        if (o.optBoolean("ok", false)) {
            long ttft = o.optLong("ttft", 0);
            long total = o.optLong("total", 0);
            return "上次 首字 " + (ttft > 0 ? ttft + "ms" : "—")
                    + " · 总 " + I18n.format(Locale.US, "%.1fs", total / 1000.0);
        }
        String err = o.optString("err", "失败");
        return "上次 失败：" + err;
    }

    private static JSONObject savedResults(Context ctx) {
        try {
            String s = Prefs.shared(ctx).getString(RESULTS_KEY, "");
            if (s == null || s.isEmpty()) {
                return null;
            }
            return new JSONObject(s);
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized void saveResult(Context ctx, String id, Result r) {
        try {
            JSONObject all = savedResults(ctx);
            if (all == null) {
                all = new JSONObject();
            }
            JSONObject o = new JSONObject();
            o.put("ok", r.ok);
            o.put("ttft", r.ttftMs);
            o.put("total", r.totalMs);
            o.put("err", r.err);
            o.put("at", System.currentTimeMillis());
            all.put(id, o);
            Prefs.shared(ctx).edit().putString(RESULTS_KEY, all.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 测一次：流式请求，测首字与总耗时
    // ------------------------------------------------------------------

    private static Result testOne(Context ctx, String modelId,
                                  AtomicBoolean stop, List<HttpURLConnection> active) {
        long t0 = System.nanoTime();
        HttpURLConnection c = null;
        try {
            int port = GatewayService.gatewayPort(ctx);
            URL url = new URL("http://127.0.0.1:" + port + "/v1/chat/completions");
            c = (HttpURLConnection) url.openConnection();
            active.add(c);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(45000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "text/event-stream");
            c.setRequestProperty("Authorization", "Bearer magpie");
            JSONObject req = new JSONObject();
            req.put("model", modelId);
            req.put("stream", true);
            req.put("max_tokens", MAX_TOKENS);
            JSONArray msgs = new JSONArray();
            JSONObject msg = new JSONObject();
            msg.put("role", "user");
            msg.put("content", "hi");
            msgs.put(msg);
            req.put("messages", msgs);
            byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
                out.flush();
            }
            int code = c.getResponseCode();
            if (code != 200) {
                String err = readError(c);
                return Result.fail("HTTP " + code + (err.isEmpty() ? "" : "：" + err));
            }
            String ct = c.getContentType();
            if (ct != null && !ct.toLowerCase(Locale.US).contains("event-stream")) {
                // 有的实现忽略 stream 直接回 JSON
                String text = readAll(c, 1024 * 1024);
                if (stop.get()) {
                    return Result.fail("已停止");
                }
                long totalMs = Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
                try {
                    JSONObject o = new JSONObject(text);
                    String err = errFromJson(o);
                    if (!err.isEmpty()) {
                        return Result.fail(err);
                    }
                    JSONArray ch = o.optJSONArray("choices");
                    if (ch != null && ch.length() > 0) {
                        return Result.ok(totalMs, totalMs);
                    }
                } catch (Throwable ignored) {
                }
                return Result.fail("返回格式异常");
            }
            long firstMs = -1;
            long lastMs = -1;
            long deadline = System.nanoTime() + 60_000_000_000L;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (stop.get()) {
                        return Result.fail("已停止");
                    }
                    if (System.nanoTime() > deadline) {
                        return Result.fail("超时");
                    }
                    String t = line.trim();
                    if (!t.startsWith("data:")) {
                        continue;
                    }
                    String data = t.substring(5).trim();
                    if (data.isEmpty()) {
                        continue;
                    }
                    if ("[DONE]".equals(data)) {
                        break;
                    }
                    long ms = Math.max(0, (System.nanoTime() - t0) / 1_000_000L);
                    lastMs = ms;
                    try {
                        JSONObject o = new JSONObject(data);
                        if (o.has("error")) {
                            String err = errFromJson(o);
                            if (!err.isEmpty()) {
                                return Result.fail(err);
                            }
                        }
                        JSONArray ch = o.optJSONArray("choices");
                        if (ch != null && ch.length() > 0) {
                            JSONObject c0 = ch.optJSONObject(0);
                            if (c0 != null) {
                                boolean content = false;
                                JSONObject d = c0.optJSONObject("delta");
                                if (d != null) {
                                    String s = d.optString("content", "");
                                    if (s.isEmpty()) {
                                        s = d.optString("reasoning_content", "");
                                    }
                                    if (s.isEmpty()) {
                                        s = d.optString("reasoning", "");
                                    }
                                    if (!s.isEmpty()) {
                                        content = true;
                                    }
                                }
                                if (!content && c0.has("text")
                                        && !c0.optString("text", "").isEmpty()) {
                                    content = true;
                                }
                                if (!content && c0.has("finish_reason")
                                        && !c0.isNull("finish_reason")) {
                                    content = true;
                                }
                                if (content && firstMs < 0) {
                                    firstMs = ms;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                        if (firstMs < 0) {
                            firstMs = ms;
                        }
                    }
                }
            }
            if (stop.get()) {
                return Result.fail("已停止");
            }
            long totalMs = Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
            if (firstMs < 0) {
                firstMs = lastMs > 0 ? lastMs : totalMs;
            }
            return Result.ok(firstMs, totalMs);
        } catch (Throwable t) {
            if (stop.get()) {
                return Result.fail("已停止");
            }
            return Result.fail(friendly(t));
        } finally {
            if (c != null) {
                try {
                    active.remove(c);
                } catch (Throwable ignored) {
                }
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String friendly(Throwable t) {
        if (t instanceof java.net.SocketTimeoutException) {
            return "超时";
        }
        if (t instanceof java.net.ConnectException) {
            return "连接失败（网关可能没启动）";
        }
        String m = t.getMessage();
        if (m == null || m.isEmpty()) {
            m = t.getClass().getSimpleName();
        }
        if (m.length() > 120) {
            m = m.substring(0, 120) + "…";
        }
        return m;
    }

    private static String readError(HttpURLConnection c) {
        try (InputStream in = c.getErrorStream()) {
            if (in == null) {
                return "";
            }
            String raw = readAll(in, 64 * 1024);
            if (raw == null || raw.trim().isEmpty()) {
                return "";
            }
            try {
                JSONObject o = new JSONObject(raw);
                String e = errFromJson(o);
                if (!e.isEmpty()) {
                    return e;
                }
            } catch (Throwable ignored) {
            }
            String s = raw.trim().replace('\n', ' ');
            return s.length() > 120 ? s.substring(0, 120) + "…" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String errFromJson(JSONObject o) {
        if (o == null) {
            return "";
        }
        Object err = o.opt("error");
        String msg = "";
        if (err instanceof JSONObject) {
            JSONObject eo = (JSONObject) err;
            msg = eo.optString("message", "");
            if (msg.isEmpty()) {
                msg = eo.optString("type", "");
            }
        } else if (err instanceof String) {
            msg = (String) err;
        }
        if (msg.isEmpty()) {
            msg = o.optString("message", "");
        }
        if (msg.isEmpty()) {
            msg = o.optString("detail", "");
        }
        msg = msg.replace('\n', ' ').trim();
        if (msg.length() > 140) {
            msg = msg.substring(0, 140) + "…";
        }
        return msg;
    }

    private static String readAll(InputStream in, int limit) throws java.io.IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 12);
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) {
                break;
            }
            bos.write(buf, 0, n);
        }
        return bos.toString("UTF-8");
    }

    private static String readAll(HttpURLConnection c, int limit) throws java.io.IOException {
        try (InputStream in = c.getInputStream()) {
            return readAll(in, limit);
        }
    }
}
