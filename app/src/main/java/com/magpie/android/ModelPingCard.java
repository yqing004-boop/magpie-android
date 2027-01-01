package com.magpie.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 概览页「模型连通性」卡片：上游来源（供应商 / 路由组）→ 目标模型 的节点管线。
 *
 * <p>交互参考 xunianooo/All-in 的「模型连通性测试」卡片：
 * <ul>
 *   <li>卡片头：模型连通性 + 右侧状态胶囊（实时探测 / 探测中 / 首字 xxxms / 不可用）</li>
 *   <li>节点 1 上游来源：显示 N / M 家可用，点开内联抽屉：搜索 + 含未暴露开关 + 供应商/路由组列表</li>
 *   <li>节点 2 目标模型：显示模型名与 id、最近一次延迟徽标，点开抽屉：搜索 + 分页 + 点模型立即测；「测本页」批量测</li>
 *   <li>操作：连通测试（短请求测首字 / 总耗时）、流式探测（逐字打印 + 首字 TTFT / 帧每秒 / 总耗时）</li>
 *   <li>结果区：成功绿 / 失败红 / 进行中蓝，展示指标与模型返回文本</li>
 * </ul>
 *
 * <p>数据来自本机 {@code /api/providers}（供应商、模型、路由组）与 {@code /v1/models}（已暴露模型集合）；
 * 测试请求走本机网关的 {@code /v1/chat/completions}。看板模式只读，不提供连通测试。
 */
final class ModelPingCard {

    private static final int PAGE_SIZE = 15;
    private static final String PREF_PROVIDER = "ping_provider";
    private static final String PREF_MODEL = "ping_model";
    private static final String STREAM_PROMPT = "用大约 120 字介绍你自己，不要标题";

    private final NativeHome host;
    private final Ui ui;
    private final LinearLayout root;
    private boolean polished;

    // ---- 数据 ----
    private static final class Mdl {
        String ref = "";
        String label = "";
        String id = "";
        String avatar = "";
        String providerId = "";
    }

    private static final class Entry {
        String id = "";
        String name = "";
        String note = "";
        String avatar = "";
        boolean group;
        boolean ready;
        final List<Mdl> models = new ArrayList<>();
    }

    private static final class PingRes {
        boolean ok;
        boolean stream;
        boolean rawText;   // true：text 是逐行账号结果（served/check），不套「模型返回："…"」
        long ttftMs;
        long totalMs;
        int chunks;
        long spanMs;
        double tps;        // served/check 的平均输出速度
        String err = "";
        String text = "";
        String note = "";
        int tone; // 0 ok, 1 warn, 2 bad
        String modelRef = "";
        String modelLabel = "";
    }

    private interface Progress {
        void onProgress(PingRes partial);
    }

    private final List<Entry> entries = new ArrayList<>();
    private Set<String> exposed;
    private Entry selectedEntry;
    private String selectedModel = "";
    private final Map<String, PingRes> results = new HashMap<>();

    private boolean showAll;
    private boolean providersOpen;
    private boolean modelsOpen;
    private boolean loading;
    private boolean loadFailed;
    private long loadedAt;
    private int modelPage;
    private String providerQuery = "";
    private String modelQuery = "";
    private boolean suppressSearch;

    private boolean running;
    private boolean streaming;
    private boolean batch;
    private volatile boolean stopRequested;
    private volatile HttpURLConnection activeConn;
    private int runSeq;

    // ---- 视图 ----
    private LinearLayout bodyWrap;
    private TextView disabledNote;

    private LinearLayout pillBox;
    private View pillDot;
    private TextView pillText;

    private LinearLayout box1;
    private LinearLayout trigger1;
    private TextView kicker1;
    private TextView main1;
    private TextView sub1;
    private ImageView chev1;
    private LinearLayout btnSearch1;
    private ImageView searchIcon1;
    private LinearLayout drawer1;
    private ScrollView providerScroll;
    private LinearLayout providerList;
    private TextView chipShowAll1;
    private EditText search1;

    private LinearLayout node2Row;
    private LinearLayout box2;
    private LinearLayout trigger2;
    private TextView kicker2;
    private TextView main2;
    private TextView sub2;
    private TextView latBadge;
    private ImageView chev2;
    private TextView btnPageTest;
    private LinearLayout drawer2;
    private ScrollView modelScroll;
    private LinearLayout modelList;
    private TextView chipShowAll2;
    private EditText search2;
    private LinearLayout pagerRow;
    private TextView pagerInfo;
    private TextView pagerPrev;
    private TextView pagerNext;

    private LinearLayout actionsRow;
    private LinearLayout btnQuick;
    private LinearLayout btnStream;
    private TextView btnStop;
    private TextView statusLine;

    private LinearLayout resultBox;
    private TextView resultHeader;
    private TextView resultStatus;
    private LinearLayout metricsRow;
    private TextView m1v, m2v, m3v;
    private TextView m1l, m2l, m3l;
    private TextView previewView;
    private TextView noteView;

    ModelPingCard(NativeHome host, Ui ui) {
        this.host = host;
        this.ui = ui;
        this.root = ui.cardWithMargin();
        this.polished = M3.themeIndex(host) == 0;
        build();
    }

    View view() {
        return root;
    }

    // ------------------------------------------------------------------
    // 构建静态视图
    // ------------------------------------------------------------------

    private void build() {
        // 卡片头：标题 + 状态胶囊
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        if (polished) {
            head.addView(PolishedViews.headLeft(ui, R.drawable.ic_route, "a", "模型连通性测试"), ui.weight(1));
        } else {
            head.addView(Pastel.sectionHeader(host, ui, R.drawable.ic_activity,
                    "模型连通性测试", Pastel.SAND, null), ui.weight(1));
        }

        pillBox = ui.row();
        pillBox.setGravity(Gravity.CENTER_VERTICAL);
        pillBox.setPadding(ui.dp(9), ui.dp(4), ui.dp(10), ui.dp(4));
        pillDot = new View(host);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
        dlp.rightMargin = ui.dp(6);
        pillBox.addView(pillDot, dlp);
        pillText = ui.text("实时探测", 11.5f, M3.ON_SURFACE_VARIANT, true);
        pillText.setSingleLine(true);
        pillBox.addView(pillText);
        head.addView(pillBox);
        root.addView(head);

        disabledNote = ui.text("看板模式只读，不支持模型连通测试。切回本机模式后可用。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        disabledNote.setLayoutParams(ui.matchWrap(10));
        disabledNote.setVisibility(View.GONE);
        root.addView(disabledNote);

        bodyWrap = ui.column();
        bodyWrap.setLayoutParams(ui.matchWrap(12));
        root.addView(bodyWrap);

        // ---- 管线：左侧竖线 + 两个节点 ----
        FrameLayout pipeWrap = new FrameLayout(host);
        LinearLayout.LayoutParams pwp = ui.matchWrap(0);
        pipeWrap.setLayoutParams(pwp);

        // 背景竖线（主色 → 第三色渐变，透明度低）
        View line = new View(host);
        GradientDrawable lg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{withAlpha(ui.col(M3.PRIMARY), 0x55), withAlpha(ui.col(M3.TERTIARY), 0x55)});
        lg.setCornerRadius(ui.dp(2));
        line.setBackground(lg);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(ui.dp(2),
                ViewGroup.LayoutParams.MATCH_PARENT);
        llp.gravity = Gravity.TOP | Gravity.START;
        llp.leftMargin = ui.dp(9);
        llp.topMargin = ui.dp(22);
        llp.bottomMargin = ui.dp(22);
        if (polished) {
            line.setVisibility(View.GONE);
        }
        pipeWrap.addView(line, llp);

        LinearLayout nodes = ui.column();
        nodes.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pipeWrap.addView(nodes);

        // ===== 节点 1：上游来源 =====
        LinearLayout row1 = ui.row();
        row1.setGravity(Gravity.TOP);
        nodes.addView(row1);
        if (!polished) {
            row1.addView(rail(false), new LinearLayout.LayoutParams(ui.dp(20), ui.dp(24)));
        }

        LinearLayout col1 = ui.column();
        col1.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(col1);

        box1 = ui.row();
        box1.setGravity(Gravity.CENTER_VERTICAL);
        box1.setPadding(ui.dp(10), ui.dp(9), ui.dp(8), ui.dp(9));
        styleNodeBox(box1, false);
        trigger1 = ui.row();
        trigger1.setGravity(Gravity.CENTER_VERTICAL);
        trigger1.setClickable(true);
        trigger1.setFocusable(true);
        Motion.press(trigger1);
        LinearLayout copy1 = ui.column();
        trigger1.addView(copy1, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kicker1 = ui.text("上游来源 · 读取中…", 11, M3.ON_SURFACE_VARIANT, false);
        kicker1.setSingleLine(true);
        copy1.addView(kicker1);
        main1 = ui.text("选择供应商或路由组", 13.5f, M3.ON_SURFACE, true);
        main1.setSingleLine(true);
        main1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams m1lp = ui.matchWrap(2);
        copy1.addView(main1, m1lp);
        sub1 = ui.text("", 10.5f, M3.ON_SURFACE_VARIANT, false);
        sub1.setSingleLine(true);
        sub1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub1.setVisibility(View.GONE);
        copy1.addView(sub1, ui.matchWrap(1));
        chev1 = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 16);
        LinearLayout.LayoutParams c1lp = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
        c1lp.leftMargin = ui.dp(6);
        trigger1.addView(chev1, c1lp);
        box1.addView(trigger1, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 参考 All-in：节点 1 右侧独立的搜索小方按钮
        btnSearch1 = ui.row();
        btnSearch1.setGravity(Gravity.CENTER);
        btnSearch1.setClickable(true);
        btnSearch1.setFocusable(true);
        Motion.press(btnSearch1);
        searchIcon1 = ui.icon(R.drawable.ic_search, M3.ON_SURFACE_VARIANT, 15);
        btnSearch1.addView(searchIcon1, new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)));
        btnSearch1.setOnClickListener(v -> toggleProviderDrawer());
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32));
        sblp.leftMargin = ui.dp(6);
        if (polished) {
            btnSearch1.setVisibility(View.GONE);
        }
        box1.addView(btnSearch1, sblp);

        col1.addView(box1, ui.matchWrap(0));
        trigger1.setOnClickListener(v -> toggleProviderDrawer());

        drawer1 = ui.column();
        drawer1.setVisibility(View.GONE);
        drawer1.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        drawer1.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), 18,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        LinearLayout.LayoutParams d1lp = ui.matchWrap(8);
        col1.addView(drawer1, d1lp);

        LinearLayout tools1 = ui.row();
        tools1.setGravity(Gravity.CENTER_VERTICAL);
        tools1.setPadding(ui.dp(4), 0, ui.dp(2), ui.dp(7));
        TextView hint1 = ui.text("选择供应商或路由组", 11, M3.ON_SURFACE_VARIANT, false);
        tools1.addView(hint1, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chipShowAll1 = makeChip("+ 含未暴露", false);
        chipShowAll1.setOnClickListener(v -> toggleShowAll());
        tools1.addView(chipShowAll1);
        drawer1.addView(tools1);

        SearchBox sb1 = makeSearchField("搜索供应商或路由组");
        search1 = sb1.edit;
        search1.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (suppressSearch) {
                    return;
                }
                providerQuery = s == null ? "" : s.toString();
                renderProviderDrawer();
            }
        });
        drawer1.addView(sb1.bar);
        providerScroll = makeInnerScroll();
        providerList = ui.column();
        providerScroll.addView(providerList);
        LinearLayout.LayoutParams pslp = ui.matchWrap(8);
        pslp.height = ui.dp(120);
        drawer1.addView(providerScroll, pslp);

        // ===== 节点 2：目标模型 =====
        node2Row = ui.row();
        node2Row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams n2lp = ui.matchWrap(polished ? 8 : 10);
        nodes.addView(node2Row, n2lp);
        if (!polished) {
            node2Row.addView(rail(true), new LinearLayout.LayoutParams(ui.dp(20), ui.dp(24)));
        }

        LinearLayout col2 = ui.column();
        col2.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        node2Row.addView(col2);

        box2 = ui.row();
        box2.setGravity(Gravity.CENTER_VERTICAL);
        box2.setPadding(ui.dp(10), ui.dp(9), ui.dp(8), ui.dp(9));
        styleNodeBox(box2, false);
        trigger2 = ui.row();
        trigger2.setGravity(Gravity.CENTER_VERTICAL);
        trigger2.setClickable(true);
        trigger2.setFocusable(true);
        Motion.press(trigger2);
        LinearLayout copy2 = ui.column();
        trigger2.addView(copy2, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout kickerRow2 = ui.row();
        kickerRow2.setGravity(Gravity.CENTER_VERTICAL);
        kicker2 = ui.text("目标模型", 11, M3.ON_SURFACE_VARIANT, false);
        kicker2.setSingleLine(true);
        kickerRow2.addView(kicker2);
        latBadge = ui.text("", 10.5f, M3.ON_TERTIARY_CONTAINER, true);
        latBadge.setSingleLine(true);
        latBadge.setPadding(ui.dp(6), ui.dp(1), ui.dp(6), ui.dp(1));
        latBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblp.leftMargin = ui.dp(6);
        kickerRow2.addView(latBadge, lblp);
        copy2.addView(kickerRow2);
        main2 = ui.text("选择模型", 13.5f, M3.ON_SURFACE, true);
        main2.setSingleLine(true);
        main2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy2.addView(main2, ui.matchWrap(2));
        sub2 = ui.text("", 10.5f, M3.ON_SURFACE_VARIANT, false);
        sub2.setTypeface(android.graphics.Typeface.MONOSPACE);
        sub2.setSingleLine(true);
        sub2.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        sub2.setVisibility(View.GONE);
        copy2.addView(sub2, ui.matchWrap(1));
        chev2 = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 16);
        LinearLayout.LayoutParams c2lp = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
        c2lp.leftMargin = ui.dp(6);
        trigger2.addView(chev2, c2lp);
        box2.addView(trigger2, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnPageTest = makeChip("测本页", false);
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptlp.leftMargin = ui.dp(6);
        btnPageTest.setOnClickListener(v -> startBatchTest());
        if (!polished) {
            box2.addView(btnPageTest, ptlp);
        }
        col2.addView(box2);
        trigger2.setOnClickListener(v -> toggleModelDrawer());

        drawer2 = ui.column();
        drawer2.setVisibility(View.GONE);
        drawer2.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        drawer2.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), 18,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        col2.addView(drawer2, ui.matchWrap(8));

        LinearLayout tools2 = ui.row();
        tools2.setGravity(Gravity.CENTER_VERTICAL);
        tools2.setPadding(ui.dp(4), 0, ui.dp(2), ui.dp(7));
        TextView hint2 = ui.text("轻点模型立即切换并测速", 11, M3.ON_SURFACE_VARIANT, false);
        tools2.addView(hint2, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chipShowAll2 = makeChip("+ 含未暴露", false);
        chipShowAll2.setOnClickListener(v -> toggleShowAll());
        tools2.addView(chipShowAll2);
        if (polished) {
            btnPageTest.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams bptlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bptlp.leftMargin = ui.dp(6);
            tools2.addView(btnPageTest, bptlp);
        }
        drawer2.addView(tools2);

        SearchBox sb2 = makeSearchField("按名称或 ID 过滤模型");
        search2 = sb2.edit;
        search2.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (suppressSearch) {
                    return;
                }
                modelQuery = s == null ? "" : s.toString();
                modelPage = 0;
                renderModelNode();
                renderModelDrawer();
            }
        });
        drawer2.addView(sb2.bar);
        modelScroll = makeInnerScroll();
        modelList = ui.column();
        modelScroll.addView(modelList);
        LinearLayout.LayoutParams mslp = ui.matchWrap(8);
        mslp.height = ui.dp(120);
        drawer2.addView(modelScroll, mslp);

        pagerRow = ui.row();
        pagerRow.setGravity(Gravity.CENTER_VERTICAL);
        pagerRow.setPadding(ui.dp(4), ui.dp(8), ui.dp(2), 0);
        pagerInfo = ui.text("", 10.5f, M3.ON_SURFACE_VARIANT, false);
        pagerInfo.setSingleLine(true);
        pagerRow.addView(pagerInfo, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pagerPrev = makeChip("上一页", false);
        pagerPrev.setOnClickListener(v -> changeModelPage(-1));
        LinearLayout.LayoutParams pvlp = ui.wrap();
        pvlp.leftMargin = ui.dp(6);
        pagerRow.addView(pagerPrev, pvlp);
        pagerNext = makeChip("下一页", false);
        pagerNext.setOnClickListener(v -> changeModelPage(1));
        LinearLayout.LayoutParams pnlp = ui.wrap();
        pnlp.leftMargin = ui.dp(6);
        pagerRow.addView(pagerNext, pnlp);
        pagerRow.setVisibility(View.GONE);
        drawer2.addView(pagerRow);

        // 把整条管线（上游来源 → 目标模型）挂进卡片主体
        bodyWrap.addView(pipeWrap);

        // ---- 操作按钮 ----
        actionsRow = ui.row();
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        actionsRow.setLayoutParams(ui.matchWrap(12));

        btnQuick = makeBigButton(R.drawable.ic_zap, "连通测试", true);
        btnQuick.setOnClickListener(v -> onQuickClicked());
        actionsRow.addView(btnQuick);

        btnStream = makeBigButton(R.drawable.ic_activity, "流式探测", false);
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(
                0, ui.dp(38), 1f);
        bslp.leftMargin = ui.dp(8);
        btnStream.setLayoutParams(bslp);
        btnStream.setOnClickListener(v -> onStreamClicked());
        actionsRow.addView(btnStream);
        bodyWrap.addView(actionsRow);

        btnStop = makeChip("停止探测", false);
        btnStop.setVisibility(View.GONE);
        LinearLayout stopRow = ui.row();
        stopRow.setGravity(Gravity.CENTER);
        stopRow.setLayoutParams(ui.matchWrap(8));
        stopRow.addView(btnStop);
        btnStop.setOnClickListener(v -> stopRunning());
        bodyWrap.addView(stopRow, ui.matchWrap(0));

        statusLine = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, false);
        statusLine.setLineSpacing(ui.dp(1.5f), 1f);
        LinearLayout.LayoutParams sllp = ui.matchWrap(8);
        bodyWrap.addView(statusLine, sllp);

        // ---- 结果区 ----
        resultBox = ui.column();
        resultBox.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
        resultBox.setVisibility(View.GONE);
        bodyWrap.addView(resultBox, ui.matchWrap(0));

        LinearLayout resHead = ui.row();
        resHead.setGravity(Gravity.CENTER_VERTICAL);
        resultHeader = ui.text("", 12.5f, M3.ON_SURFACE, true);
        resultHeader.setSingleLine(true);
        resultHeader.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        resHead.addView(resultHeader, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        resultStatus = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, true);
        resultStatus.setSingleLine(true);
        LinearLayout.LayoutParams rslp = ui.wrap();
        rslp.leftMargin = ui.dp(8);
        resHead.addView(resultStatus, rslp);
        resultBox.addView(resHead);

        metricsRow = ui.row();
        metricsRow.setGravity(Gravity.CENTER_VERTICAL);
        metricsRow.setLayoutParams(ui.matchWrap(8));
        m1v = addMetric(metricsRow, "首字 TTFT");
        m2v = addMetric(metricsRow, "帧 / 秒");
        m3v = addMetric(metricsRow, "总耗时");
        m1l = (TextView) ((LinearLayout) metricsRow.getChildAt(0)).getChildAt(1);
        m2l = (TextView) ((LinearLayout) metricsRow.getChildAt(1)).getChildAt(1);
        m3l = (TextView) ((LinearLayout) metricsRow.getChildAt(2)).getChildAt(1);
        resultBox.addView(metricsRow);

        previewView = ui.text("", 12.5f, M3.ON_SURFACE, false);
        previewView.setLineSpacing(ui.dp(2), 1f);
        previewView.setMaxLines(7);
        previewView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        previewView.setVisibility(View.GONE);
        resultBox.addView(previewView, ui.matchWrap(6));

        noteView = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, false);
        noteView.setLineSpacing(ui.dp(1.5f), 1f);
        noteView.setVisibility(View.GONE);
        resultBox.addView(noteView, ui.matchWrap(6));

        stylePill("idle", "实时探测");
        applyResultPanelStyle(-1);
        updateActions();
    }

    private View rail(boolean second) {
        FrameLayout f = new FrameLayout(host);
        View dot = new View(host);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(ui.col(second ? M3.TERTIARY : M3.PRIMARY));
        dot.setBackground(dg);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ui.dp(8), ui.dp(8));
        dlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        dlp.topMargin = ui.dp(16);
        f.addView(dot, dlp);
        return f;
    }

    private TextView addMetric(LinearLayout row, String label) {
        LinearLayout col = ui.column();
        col.setGravity(Gravity.CENTER_VERTICAL);
        TextView v = ui.text("—", 18f, M3.ON_SURFACE, true);
        v.setSingleLine(true);
        col.addView(v);
        TextView l = ui.text(label, 10.5f, M3.ON_SURFACE_VARIANT, false);
        l.setSingleLine(true);
        l.setLayoutParams(ui.matchWrap(1));
        col.addView(l);
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return v;
    }

    private void styleNodeBox(LinearLayout box, boolean open) {
        if (polished) {
            box.setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10));
            box.setBackground(ui.roundStroke(ui.polishedInset(), 14,
                    open ? ui.col(M3.PRIMARY) : ui.polishedLine(), 1f));
            return;
        }
        box.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), 18,
                open ? ui.col(M3.PRIMARY) : ui.col(M3.OUTLINE_VARIANT), 1f));
    }

    private LinearLayout makeBigButton(int iconRes, String label, boolean primary) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ui.dp(polished ? 38 : 38), 1f));
        if (polished) {
            b.setBackground(primary
                    ? ui.round(ui.col(M3.PRIMARY), 12)
                    : ui.round(ui.col(M3.PRIMARY_CONTAINER), 12));
        } else {
            b.setBackground(primary
                    ? ui.round(ui.col(M3.PRIMARY), 13)
                    : ui.round(withAlpha(ui.col(M3.PRIMARY), 0x22), 13));
        }
        int fgRole = primary ? M3.ON_PRIMARY : (polished ? M3.ON_PRIMARY_CONTAINER : M3.PRIMARY);
        ImageView ic = ui.icon(iconRes, fgRole, polished ? 15 : 16);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
        ilp.rightMargin = ui.dp(5);
        b.addView(ic, ilp);
        TextView t = ui.text(label, polished ? 12.5f : 13.5f, fgRole, true);
        t.setSingleLine(true);
        b.addView(t);
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        return b;
    }

    private TextView makeChip(String label, boolean on) {
        TextView b = ui.text(label, 11.5f, on ? M3.PRIMARY : M3.ON_SURFACE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        styleChip(b, label, on);
        return b;
    }

    private void styleChip(TextView b, String label, boolean on) {
        b.setText(I18n.t(label));
        b.setTextColor(ui.col(on ? M3.PRIMARY : M3.ON_SURFACE));
        b.setBackground(on
                ? ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 12, ui.col(M3.PRIMARY), 1f)
                : ui.roundStroke(ui.col(M3.SURFACE), 12, ui.col(M3.OUTLINE_VARIANT), 1f));
    }

    private static final class SearchBox {
        LinearLayout bar;
        EditText edit;
    }

    private SearchBox makeSearchField(String hint) {
        SearchBox sb = new SearchBox();
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(2), 0, 0, 0);
        ImageView ic = ui.icon(R.drawable.ic_search, M3.ON_SURFACE_VARIANT, 16);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
        ilp.leftMargin = ui.dp(2);
        ilp.rightMargin = ui.dp(8);
        bar.addView(ic, ilp);

        LinearLayout field = ui.row();
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
        field.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), 13,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        EditText et = new EditText(host);
        et.setBackground(null);
        et.setHint(I18n.t(hint));
        et.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        et.setTextColor(ui.col(M3.ON_SURFACE));
        et.setTextSize(13f);
        et.setSingleLine(true);
        et.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        et.setPadding(0, 0, 0, 0);
        field.addView(et, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(field, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sb.bar = bar;
        sb.edit = et;
        return sb;
    }

    private ScrollView makeInnerScroll() {
        ScrollView sv = new ScrollView(host);
        sv.setVerticalScrollBarEnabled(false);
        sv.setNestedScrollingEnabled(true);
        sv.setOnTouchListener((v, e) -> {
            if (v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false;
        });
        return sv;
    }

    // ------------------------------------------------------------------
    // 数据加载
    // ------------------------------------------------------------------

    void onShown() {
        // 看板模式也支持「连通测试 / 测本页」：走远端 /api/served/check（只读诊断 POST，不改远端配置）
        disabledNote.setVisibility(View.GONE);
        bodyWrap.setVisibility(View.VISIBLE);
        if (running || loading) {
            return;
        }
        if (entries.isEmpty() && !loadFailed) {
            loadData();
        } else if (entries.isEmpty() && loadFailed) {
            // 保留错误态，等用户点重试
        } else if (System.currentTimeMillis() - loadedAt > 45_000L) {
            loadData();
        }
    }

    private void loadData() {
        if (loading) {
            return;
        }
        loading = true;
        loadFailed = false;
        host.post(() -> kicker1.setText(I18n.t("上游来源 · 读取中…")));
        final Context app = host.getApplicationContext();
        new Thread(() -> {
            List<Entry> list = null;
            Set<String> exp = null;
            try {
                MagpieApi.Result pr = MagpieApi.providersFull(app);
                JSONObject pj = pr != null && pr.ok() ? pr.json() : null;
                if (pj != null) {
                    exp = fetchExposed(app);
                    list = parseEntries(pj, exp);
                }
            } catch (Throwable ignored) {
            }
            final List<Entry> fl = list;
            final Set<String> fe = exp;
            host.post(() -> {
                loading = false;
                if (fl == null) {
                    loadFailed = true;
                    kicker1.setText(I18n.t("上游来源 · 读取失败"));
                    main1.setText(I18n.t("点此重试"));
                    sub1.setVisibility(View.GONE);
                    updateActions();
                    return;
                }
                loadedAt = System.currentTimeMillis();
                entries.clear();
                entries.addAll(fl);
                exposed = fe;
                restoreSelection();
                renderAll();
                if (entries.isEmpty()) {
                    statusLine.setText(I18n.t("没有读到供应商或模型"));
                } else if (Prefs.dashboardActive(host)) {
                    statusLine.setText(I18n.t("看板模式：支持「连通测试」和「测本页」；「流式探测」需本机网关"));
                } else {
                    statusLine.setText(I18n.t("共 " + currentModelsAll().size()
                            + " 个模型 · 点下方「连通测试」或「流式探测」开始"));
                }
            });
        }, "ping-models").start();
    }

    private static Set<String> fetchExposed(Context ctx) {
        HttpURLConnection c = null;
        try {
            int port = GatewayService.gatewayPort(ctx);
            URL u = new URL("http://127.0.0.1:" + port + "/v1/models");
            c = (HttpURLConnection) u.openConnection();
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
            Set<String> set = new HashSet<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject m = data.optJSONObject(i);
                if (m != null) {
                    String id = m.optString("id", "").trim();
                    if (!id.isEmpty()) {
                        set.add(id);
                    }
                }
            }
            return set;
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

    private static List<Entry> parseEntries(JSONObject pj, Set<String> exp) {
        List<Entry> out = new ArrayList<>();
        Map<String, String[]> labelMap = new HashMap<>(); // ref -> {label, providerId}
        Map<String, String[]> provById = new HashMap<>(); // pid -> {name}

        JSONArray provs = pj.optJSONArray("providers");
        if (provs != null) {
            for (int i = 0; i < provs.length(); i++) {
                JSONObject p = provs.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String pid = p.optString("id", "").trim();
                if (pid.isEmpty()) {
                    continue;
                }
                String pname = p.optString("name", "").trim();
                if (pname.isEmpty()) {
                    pname = pid;
                }
                provById.put(pid, new String[]{pname});
                JSONArray ms = p.optJSONArray("models");
                if (ms == null) {
                    continue;
                }
                for (int j = 0; j < ms.length(); j++) {
                    JSONObject m = ms.optJSONObject(j);
                    if (m == null) {
                        continue;
                    }
                    String mid = m.optString("id", "").trim();
                    if (mid.isEmpty()) {
                        continue;
                    }
                    String ref = pid + "/" + mid;
                    String label = m.optString("name", "").trim();
                    if (label.isEmpty()) {
                        label = mid;
                    }
                    labelMap.put(ref, new String[]{label, pid});
                }
            }
        }

        // 路由组：gateway.groups
        JSONObject gw = pj.optJSONObject("gateway");
        JSONArray groups = gw == null ? null : gw.optJSONArray("groups");
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                JSONObject g = groups.optJSONObject(i);
                if (g == null) {
                    continue;
                }
                String gid = g.optString("id", "").trim();
                if (gid.isEmpty()) {
                    continue;
                }
                String gname = g.optString("name", "").trim();
                if (gname.isEmpty()) {
                    gname = gid.startsWith("group/") ? gid.substring(6) : gid;
                }
                Entry e = new Entry();
                e.id = gid;
                e.name = gname;
                e.group = true;
                e.avatar = "G";
                JSONArray mem = g.optJSONArray("members");
                if (mem != null) {
                    for (int j = 0; j < mem.length(); j++) {
                        String ref = mem.optString(j, "").trim();
                        if (ref.isEmpty()) {
                            continue;
                        }
                        Mdl m = new Mdl();
                        m.ref = ref;
                        String[] lm = labelMap.get(ref);
                        int slash = ref.indexOf('/');
                        m.providerId = slash > 0 ? ref.substring(0, slash) : "";
                        m.id = slash >= 0 ? ref.substring(slash + 1) : ref;
                        m.label = lm != null ? lm[0] : m.id;
                        m.avatar = firstChar(m.providerId.isEmpty() ? m.id : m.providerId);
                        e.models.add(m);
                    }
                }
                e.ready = !e.models.isEmpty();
                e.note = e.models.isEmpty() ? "组内无可用目标" : e.models.size() + " 个目标";
                out.add(e);
            }
        }

        // 供应商
        List<Entry> provEntries = new ArrayList<>();
        if (provs != null) {
            for (int i = 0; i < provs.length(); i++) {
                JSONObject p = provs.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String pid = p.optString("id", "").trim();
                if (pid.isEmpty()) {
                    continue;
                }
                String pname = p.optString("name", "").trim();
                if (pname.isEmpty()) {
                    pname = pid;
                }
                boolean off = p.optBoolean("off", false);
                boolean readyFlag = p.optBoolean("ready", false) && !off;
                Entry e = new Entry();
                e.id = pid;
                e.name = pname;
                e.avatar = firstChar(pname.isEmpty() ? pid : pname);
                JSONArray ms = p.optJSONArray("models");
                if (ms != null) {
                    for (int j = 0; j < ms.length(); j++) {
                        JSONObject m = ms.optJSONObject(j);
                        if (m == null) {
                            continue;
                        }
                        String mid = m.optString("id", "").trim();
                        if (mid.isEmpty()) {
                            continue;
                        }
                        Mdl md = new Mdl();
                        md.ref = pid + "/" + mid;
                        md.id = mid;
                        md.providerId = pid;
                        String label = m.optString("name", "").trim();
                        md.label = label.isEmpty() ? mid : label;
                        md.avatar = firstChar(pid);
                        e.models.add(md);
                    }
                }
                e.ready = readyFlag && !e.models.isEmpty();
                if (!e.ready) {
                    e.note = off ? "已关闭" : !readyFlag ? "未就绪" : "暂无模型";
                } else {
                    e.note = e.models.size() + " 个模型";
                }
                provEntries.add(e);
            }
        }

        // 可用排前面（稳定排序）
        List<Entry> groupsReady = new ArrayList<>();
        List<Entry> groupsNot = new ArrayList<>();
        for (Entry e : out) {
            (e.ready ? groupsReady : groupsNot).add(e);
        }
        List<Entry> provReady = new ArrayList<>();
        List<Entry> provNot = new ArrayList<>();
        for (Entry e : provEntries) {
            (e.ready ? provReady : provNot).add(e);
        }
        List<Entry> sorted = new ArrayList<>();
        sorted.addAll(groupsReady);
        sorted.addAll(provReady);
        sorted.addAll(groupsNot);
        sorted.addAll(provNot);
        return sorted;
    }

    private static String firstChar(String s) {
        if (s == null) {
            return "?";
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return "?";
        }
        return t.substring(0, 1).toUpperCase(Locale.US);
    }

    private void restoreSelection() {
        String pid = "";
        String mid = "";
        try {
            pid = Prefs.shared(host).getString(PREF_PROVIDER, "");
            mid = Prefs.shared(host).getString(PREF_MODEL, "");
        } catch (Throwable ignored) {
        }
        Entry chosen = null;
        if (pid != null && !pid.isEmpty()) {
            for (Entry e : visibleEntries()) {
                if (e.id.equals(pid) && e.ready) {
                    chosen = e;
                    break;
                }
            }
        }
        if (chosen == null) {
            for (Entry e : visibleEntries()) {
                if (e.ready) {
                    chosen = e;
                    break;
                }
            }
        }
        if (chosen == null) {
            List<Entry> vis = visibleEntries();
            if (!vis.isEmpty()) {
                chosen = vis.get(0);
            }
        }
        selectedEntry = chosen;
        selectedModel = "";
        if (chosen != null) {
            List<Mdl> ms = modelsOf(chosen);
            if (mid != null && !mid.isEmpty()) {
                for (Mdl m : ms) {
                    if (m.ref.equals(mid)) {
                        selectedModel = mid;
                        break;
                    }
                }
            }
            if (selectedModel.isEmpty() && !ms.isEmpty()) {
                selectedModel = ms.get(0).ref;
            }
        }
        modelPage = 0;
        saveSelection();
    }

    private void saveSelection() {
        try {
            Prefs.shared(host).edit()
                    .putString(PREF_PROVIDER, selectedEntry == null ? "" : selectedEntry.id)
                    .putString(PREF_MODEL, selectedModel == null ? "" : selectedModel)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 过滤 / 分页
    // ------------------------------------------------------------------

    private List<Mdl> modelsOf(Entry e) {
        List<Mdl> out = new ArrayList<>();
        if (e == null) {
            return out;
        }
        for (Mdl m : e.models) {
            if (!showAll && exposed != null && !exposed.contains(m.ref)) {
                continue;
            }
            out.add(m);
        }
        return out;
    }

    private List<Entry> visibleEntries() {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (!showAll && modelsOf(e).isEmpty()) {
                continue;
            }
            out.add(e);
        }
        return out;
    }

    private List<Entry> filteredEntries() {
        List<Entry> out = new ArrayList<>();
        String q = providerQuery == null ? "" : providerQuery.trim().toLowerCase(Locale.US);
        for (Entry e : visibleEntries()) {
            if (!q.isEmpty()) {
                String hay = (e.name + " " + e.id + " " + e.note).toLowerCase(Locale.US);
                if (!hay.contains(q)) {
                    continue;
                }
            }
            out.add(e);
        }
        return out;
    }

    private List<Mdl> currentModelsAll() {
        List<Mdl> base = modelsOf(selectedEntry);
        String q = modelQuery == null ? "" : modelQuery.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) {
            return base;
        }
        List<Mdl> out = new ArrayList<>();
        for (Mdl m : base) {
            String hay = (m.label + " " + m.ref + " " + m.id).toLowerCase(Locale.US);
            if (hay.contains(q)) {
                out.add(m);
            }
        }
        return out;
    }

    private List<Mdl> pageModels() {
        List<Mdl> all = currentModelsAll();
        int pages = Math.max(1, (all.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (modelPage < 0) {
            modelPage = 0;
        }
        if (modelPage >= pages) {
            modelPage = pages - 1;
        }
        int from = modelPage * PAGE_SIZE;
        int to = Math.min(all.size(), from + PAGE_SIZE);
        return new ArrayList<>(all.subList(from, to));
    }

    private Mdl findModel(String ref) {
        if (ref == null || ref.isEmpty()) {
            return null;
        }
        for (Entry e : entries) {
            for (Mdl m : e.models) {
                if (ref.equals(m.ref)) {
                    return m;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    private void renderAll() {
        renderProviderNode();
        renderModelNode();
        renderProviderDrawer();
        renderModelDrawer();
        updateActions();
    }

    private void renderProviderNode() {
        List<Entry> vis = visibleEntries();
        int ready = 0;
        for (Entry e : vis) {
            if (e.ready) {
                ready++;
            }
        }
        if (entries.isEmpty()) {
            kicker1.setText(I18n.t("上游来源 · 0 / 0 家可用"));
        } else {
            kicker1.setText(I18n.t("上游来源 · " + ready + " / " + vis.size() + " 家可用"));
        }
        if (selectedEntry != null) {
            main1.setText(I18n.t(selectedEntry.name));
            String note = selectedEntry.note == null ? "" : selectedEntry.note;
            if (!note.isEmpty()) {
                sub1.setText(I18n.t(note));
                sub1.setVisibility(View.VISIBLE);
            } else {
                sub1.setVisibility(View.GONE);
            }
        } else {
            main1.setText(I18n.t("选择供应商或路由组"));
            sub1.setVisibility(View.GONE);
        }
        styleNodeBox(box1, providersOpen);
        chev1.setRotation(providersOpen ? 180f : 0f);
        if (btnSearch1 != null) {
            btnSearch1.setBackground(providersOpen
                    ? ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 12, ui.col(M3.PRIMARY), 1f)
                    : ui.roundStroke(ui.col(M3.SURFACE), 12, ui.col(M3.OUTLINE_VARIANT), 1f));
        }
        if (searchIcon1 != null) {
            searchIcon1.setColorFilter(ui.col(providersOpen ? M3.PRIMARY : M3.ON_SURFACE_VARIANT));
        }
        drawer1.setVisibility(providersOpen ? View.VISIBLE : View.GONE);
    }

    private void renderModelNode() {
        List<Mdl> all = currentModelsAll();
        Mdl sel = null;
        if (!selectedModel.isEmpty()) {
            for (Mdl m : selectedEntry == null ? new ArrayList<Mdl>() : selectedEntry.models) {
                if (m.ref.equals(selectedModel)) {
                    sel = m;
                    break;
                }
            }
        }
        if (sel == null && !all.isEmpty()) {
            sel = all.get(0);
            selectedModel = sel.ref;
        }
        boolean canTest = sel != null;
        if (selectedEntry == null) {
            kicker2.setText(I18n.t("目标模型"));
            main2.setText(I18n.t("选择模型"));
            sub2.setVisibility(View.GONE);
        } else if (all.isEmpty()) {
            kicker2.setText(I18n.t("目标模型 · 匹配 0 个"));
            main2.setText(I18n.t("没有匹配的模型"));
            sub2.setVisibility(View.GONE);
        } else {
            kicker2.setText(I18n.t("目标模型 · 匹配 " + all.size() + " 个"));
            main2.setText(I18n.t(sel != null ? sel.label : "选择模型"));
            if (sel != null && !sel.label.equals(sel.ref)) {
                sub2.setText(I18n.t(sel.ref));
                sub2.setVisibility(View.VISIBLE);
            } else {
                sub2.setVisibility(View.GONE);
            }
        }
        if (sel != null) {
            PingRes r = results.get(sel.ref);
            if (r != null) {
                if (r.ok) {
                    long ms = r.ttftMs > 0 ? r.ttftMs : r.totalMs;
                    latBadge.setText(I18n.t(ms + "ms"));
                    latBadge.setTextColor(ui.col(M3.ON_TERTIARY_CONTAINER));
                    latBadge.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 999));
                } else {
                    latBadge.setText(I18n.t("失败"));
                    latBadge.setTextColor(ui.col(M3.ON_ERROR_CONTAINER));
                    latBadge.setBackground(ui.round(ui.col(M3.ERROR_CONTAINER), 999));
                }
                latBadge.setVisibility(View.VISIBLE);
            } else {
                latBadge.setVisibility(View.GONE);
            }
        } else {
            latBadge.setVisibility(View.GONE);
        }
        styleNodeBox(box2, modelsOpen);
        chev2.setRotation(modelsOpen ? 180f : 0f);
        drawer2.setVisibility(modelsOpen ? View.VISIBLE : View.GONE);
        btnPageTest.setVisibility(canTest ? View.VISIBLE : View.GONE);
    }

    private void renderProviderDrawer() {
        providerList.removeAllViews();
        List<Entry> list = filteredEntries();
        if (list.isEmpty()) {
            TextView t = ui.text("没有匹配的供应商或路由组", 11.5f,
                    M3.ON_SURFACE_VARIANT, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, ui.dp(14), 0, ui.dp(14));
            providerList.addView(t);
            setScrollHeight(providerScroll, 1);
            syncShowAllChips();
            return;
        }
        for (Entry e : list) {
            boolean sel = selectedEntry != null && selectedEntry.id.equals(e.id);
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
            row.setBackground(sel
                    ? ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 13, ui.col(M3.PRIMARY), 1f)
                    : ui.round(ui.col(M3.SURFACE), 13));
            if (e.ready) {
                row.setClickable(true);
                row.setFocusable(true);
                Motion.press(row);
                row.setOnClickListener(v -> selectEntry(e));
            } else {
                row.setAlpha(0.55f);
            }

            TextView av = ui.text(e.avatar, 12.5f,
                    sel ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT, true);
            av.setGravity(Gravity.CENTER);
            av.setBackground(sel
                    ? ui.round(ui.col(M3.PRIMARY), 10)
                    : ui.roundStroke(ui.col(M3.SURFACE), 10, ui.col(M3.OUTLINE_VARIANT), 1f));
            row.addView(av, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

            LinearLayout copy = ui.column();
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = ui.dp(9);
            row.addView(copy, clp);
            TextView title = ui.text(e.name, 12.5f,
                    sel ? M3.PRIMARY : M3.ON_SURFACE, true);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            copy.addView(title);
            TextView sub = ui.text(e.id, 10.5f, M3.ON_SURFACE_VARIANT, false);
            sub.setTypeface(android.graphics.Typeface.MONOSPACE);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            copy.addView(sub, ui.matchWrap(2));

            LinearLayout right = ui.row();
            right.setGravity(Gravity.CENTER_VERTICAL);
            TextView note = ui.text(e.note, 10.5f,
                    sel ? M3.PRIMARY : M3.ON_SURFACE_VARIANT, false);
            note.setSingleLine(true);
            right.addView(note);
            if (sel) {
                ImageView ck = ui.icon(R.drawable.ic_check, M3.PRIMARY, 14);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
                klp.leftMargin = ui.dp(4);
                right.addView(ck, klp);
            }
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.leftMargin = ui.dp(6);
            row.addView(right, rlp);

            LinearLayout.LayoutParams rowlp = ui.matchWrap(5);
            providerList.addView(row, rowlp);
        }
        setScrollHeight(providerScroll, list.size());
        syncShowAllChips();
    }

    private void renderModelDrawer() {
        modelList.removeAllViews();
        List<Mdl> all = currentModelsAll();
        List<Mdl> page = pageModels();
        int pages = Math.max(1, (all.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (page.isEmpty()) {
            TextView t = ui.text("没有匹配的模型，可调整搜索或点右上角「+ 含未暴露」",
                    11.5f, M3.ON_SURFACE_VARIANT, false);
            t.setGravity(Gravity.CENTER);
            t.setPadding(ui.dp(4), ui.dp(14), ui.dp(4), ui.dp(14));
            modelList.addView(t);
        } else {
            for (Mdl m : page) {
                boolean sel = m.ref.equals(selectedModel);
                LinearLayout row = ui.row();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(ui.dp(10), ui.dp(9), ui.dp(10), ui.dp(9));
                row.setBackground(sel
                        ? ui.roundStroke(ui.col(M3.PRIMARY_CONTAINER), 13, ui.col(M3.PRIMARY), 1f)
                        : ui.round(ui.col(M3.SURFACE), 13));
                row.setClickable(true);
                row.setFocusable(true);
                Motion.press(row);
                row.setOnClickListener(v -> selectModel(m, true));

                TextView av = ui.text(m.avatar, 12.5f,
                        sel ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT, true);
                av.setGravity(Gravity.CENTER);
                av.setBackground(sel
                        ? ui.round(ui.col(M3.PRIMARY), 10)
                        : ui.roundStroke(ui.col(M3.SURFACE), 10, ui.col(M3.OUTLINE_VARIANT), 1f));
                row.addView(av, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));

                LinearLayout copy = ui.column();
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = ui.dp(9);
                row.addView(copy, clp);
                TextView title = ui.text(m.label, 12.5f,
                        sel ? M3.PRIMARY : M3.ON_SURFACE, true);
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                copy.addView(title);
                TextView sub = ui.text(m.ref, 10.5f, M3.ON_SURFACE_VARIANT, false);
                sub.setTypeface(android.graphics.Typeface.MONOSPACE);
                sub.setSingleLine(true);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                copy.addView(sub, ui.matchWrap(2));

                LinearLayout right = ui.row();
                right.setGravity(Gravity.CENTER_VERTICAL);
                PingRes r = results.get(m.ref);
                if (r != null) {
                    TextView lat = ui.text(r.ok ? ((r.ttftMs > 0 ? r.ttftMs : r.totalMs) + "ms") : "失败",
                            10.5f, r.ok ? M3.ON_TERTIARY_CONTAINER : M3.ON_ERROR_CONTAINER, true);
                    lat.setSingleLine(true);
                    lat.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
                    lat.setBackground(ui.round(ui.col(r.ok ? M3.TERTIARY_CONTAINER : M3.ERROR_CONTAINER), 999));
                    right.addView(lat);
                }
                if (sel) {
                    ImageView ck = ui.icon(R.drawable.ic_check, M3.PRIMARY, 14);
                    LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
                    klp.leftMargin = ui.dp(5);
                    right.addView(ck, klp);
                }
                LinearLayout.LayoutParams rlp = ui.wrap();
                rlp.leftMargin = ui.dp(6);
                row.addView(right, rlp);

                modelList.addView(row, ui.matchWrap(5));
            }
        }
        setScrollHeight(modelScroll, page.size());

        if (pages > 1) {
            pagerRow.setVisibility(View.VISIBLE);
            pagerInfo.setText(I18n.t("匹配 " + all.size() + " 个 · 第 " + (modelPage + 1) + "/" + pages
                    + " 页（每页 " + PAGE_SIZE + " 个）"));
            pagerPrev.setAlpha(modelPage > 0 ? 1f : 0.4f);
            pagerPrev.setClickable(modelPage > 0);
            pagerNext.setAlpha(modelPage + 1 < pages ? 1f : 0.4f);
            pagerNext.setClickable(modelPage + 1 < pages);
        } else {
            pagerRow.setVisibility(View.GONE);
        }
        syncShowAllChips();
    }

    private void setScrollHeight(ScrollView sv, int rows) {
        if (sv == null) {
            return;
        }
        ViewGroup.LayoutParams lp = sv.getLayoutParams();
        if (lp == null) {
            lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(120));
        }
        int rowH = ui.dp(56);
        int want = Math.max(ui.dp(56), Math.min(rows * rowH + ui.dp(8), ui.dp(250)));
        if (rows <= 0) {
            want = ui.dp(84);   // 空状态提示文字两行
        }
        lp.height = want;
        sv.setLayoutParams(lp);
    }

    private void syncShowAllChips() {
        String label = showAll ? "已含未暴露 ✓" : "+ 含未暴露";
        styleChip(chipShowAll1, label, showAll);
        styleChip(chipShowAll2, label, showAll);
    }

    private void updateActions() {
        boolean can = !running && selectedModel != null && !selectedModel.isEmpty()
                && selectedEntry != null && !currentModelsAll().isEmpty();
        boolean canStream = can && !Prefs.dashboardActive(host);
        setBtnEnabled(btnQuick, can);
        setBtnStreamEnabled(btnStream, canStream);
        btnPageTest.setAlpha(can ? 1f : 0.45f);
        btnPageTest.setClickable(can);
        btnPageTest.setFocusable(can);
        if (running) {
            btnStop.setVisibility(View.VISIBLE);
            btnStop.setText(I18n.t(streaming ? "停止流式探测" : batch ? "停止测本页" : "停止探测"));
            btnStop.setAlpha(1f);
            btnStop.setClickable(true);
        } else {
            btnStop.setVisibility(View.GONE);
        }
    }

    private void setBtnEnabled(LinearLayout b, boolean on) {
        if (b == null) {
            return;
        }
        b.setAlpha(on ? 1f : 0.45f);
        b.setClickable(on);
        b.setFocusable(on);
    }

    private void setBtnStreamEnabled(LinearLayout b, boolean on) {
        setBtnEnabled(b, on);
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    private void toggleProviderDrawer() {
        if (loadFailed || entries.isEmpty()) {
            if (loadFailed) {
                loadData();
            }
            return;
        }
        providersOpen = !providersOpen;
        modelsOpen = false;
        renderProviderNode();
        renderModelNode();
        if (providersOpen) {
            renderProviderDrawer();
        }
    }

    private void toggleModelDrawer() {
        if (selectedEntry == null || currentModelsAll().isEmpty()) {
            return;
        }
        modelsOpen = !modelsOpen;
        providersOpen = false;
        renderProviderNode();
        renderModelNode();
        if (modelsOpen) {
            renderModelDrawer();
        }
    }

    private void toggleShowAll() {
        if (running) {
            return;
        }
        showAll = !showAll;
        modelPage = 0;
        List<Entry> vis = visibleEntries();
        if (selectedEntry == null || !vis.contains(selectedEntry)) {
            Entry next = null;
            for (Entry e : vis) {
                if (e.ready) {
                    next = e;
                    break;
                }
            }
            if (next == null && !vis.isEmpty()) {
                next = vis.get(0);
            }
            selectedEntry = next;
            selectedModel = "";
            if (next != null) {
                List<Mdl> ms = modelsOf(next);
                if (!ms.isEmpty()) {
                    selectedModel = ms.get(0).ref;
                }
            }
            saveSelection();
        } else {
            List<Mdl> ms = modelsOf(selectedEntry);
            boolean exists = false;
            for (Mdl m : ms) {
                if (m.ref.equals(selectedModel)) {
                    exists = true;
                    break;
                }
            }
            if (!exists && !ms.isEmpty()) {
                selectedModel = ms.get(0).ref;
                saveSelection();
            }
        }
        renderAll();
    }

    private void selectEntry(Entry e) {
        if (e == null || !e.ready) {
            return;
        }
        if (running) {
            I18n.toast(host, "正在测试中，请先停止", Toast.LENGTH_SHORT).show();
            return;
        }
        selectedEntry = e;
        providersOpen = false;
        modelsOpen = false;
        modelPage = 0;
        modelQuery = "";
        suppressSearch = true;
        search2.setText("");
        suppressSearch = false;
        List<Mdl> ms = modelsOf(e);
        selectedModel = ms.isEmpty() ? "" : ms.get(0).ref;
        saveSelection();
        hideResult();
        renderAll();
        if (selectedModel.isEmpty()) {
            statusLine.setText(I18n.t("这个来源没有可测试的模型"));
        } else if (Prefs.dashboardActive(host)) {
            statusLine.setText(I18n.t("看板模式：支持「连通测试」和「测本页」；「流式探测」需本机网关"));
        } else {
            statusLine.setText(I18n.t("共 " + ms.size() + " 个模型 · 点下方「连通测试」或「流式探测」开始"));
        }
    }

    private void selectModel(Mdl m, boolean autoTest) {
        if (m == null) {
            return;
        }
        if (running) {
            I18n.toast(host, "正在测试中，请先停止", Toast.LENGTH_SHORT).show();
            return;
        }
        selectedModel = m.ref;
        modelsOpen = false;
        saveSelection();
        renderModelNode();
        renderModelDrawer();
        updateActions();
        hideResult();
        if (autoTest) {
            startQuickTest(m.ref, false);
        }
    }

    private void changeModelPage(int delta) {
        List<Mdl> all = currentModelsAll();
        int pages = Math.max(1, (all.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int next = modelPage + delta;
        if (next < 0 || next >= pages) {
            return;
        }
        modelPage = next;
        renderModelNode();
        renderModelDrawer();
    }

    private void onQuickClicked() {
        if (running) {
            return;
        }
        if (selectedModel == null || selectedModel.isEmpty()) {
            I18n.toast(host, "先选一个模型", Toast.LENGTH_SHORT).show();
            return;
        }
        startQuickTest(selectedModel, true);
    }

    private void onStreamClicked() {
        if (running) {
            return;
        }
        if (Prefs.dashboardActive(host)) {
            I18n.toast(host, "看板模式不支持流式探测，可用「连通测试」", Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectedModel == null || selectedModel.isEmpty()) {
            I18n.toast(host, "先选一个模型", Toast.LENGTH_SHORT).show();
            return;
        }
        startStreamTest(selectedModel);
    }

    private void stopRunning() {
        if (!running) {
            return;
        }
        stopRequested = true;
        btnStop.setText(I18n.t("正在停止…"));
        btnStop.setClickable(false);
        final HttpURLConnection c = activeConn;
        if (c != null) {
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // 测试执行
    // ------------------------------------------------------------------

    private void startQuickTest(final String ref, final boolean byUser) {
        if (running || ref == null || ref.isEmpty()) {
            return;
        }
        running = true;
        streaming = false;
        batch = false;
        stopRequested = false;
        final int seq = ++runSeq;
        updateActions();
        stylePill("running", "连通探测中");
        Mdl m = findModel(ref);
        statusLine.setText(I18n.t((polished ? "正在测 " : "⏳ 正在测 ") + ref + (polished ? "…" : " …")));
        showResultRunning(ref, m != null ? m.label : ref,
                I18n.format("⏳ 正在向 %s 发起端到端连通性测试…", ref), false);
        new Thread(() -> {
            PingRes r = checkServed(ref);
            host.post(() -> {
                if (seq != runSeq) {
                    return;
                }
                finishRun(r, false);
            });
        }, "ping-quick").start();
    }

    private void startStreamTest(final String ref) {
        if (running || ref == null || ref.isEmpty()) {
            return;
        }
        if (Prefs.dashboardActive(host)) {
            I18n.toast(host, "看板模式不支持流式探测，可用「连通测试」", Toast.LENGTH_SHORT).show();
            return;
        }
        running = true;
        streaming = true;
        batch = false;
        stopRequested = false;
        final int seq = ++runSeq;
        updateActions();
        stylePill("running", "流式探测中");
        Mdl m = findModel(ref);
        statusLine.setText(I18n.t("流式测试中：" + ref));
        showResultRunning(ref, m != null ? m.label : ref,
                "正在以流式方式探测 " + ref + " …", true);
        final Progress cb = partial -> host.post(() -> {
            if (seq != runSeq || !running || !streaming) {
                return;
            }
            applyProgress(partial);
        });
        new Thread(() -> {
            PingRes r = doPing(ref, STREAM_PROMPT, 220, true, cb);
            host.post(() -> {
                if (seq != runSeq) {
                    return;
                }
                finishRun(r, true);
            });
        }, "ping-stream").start();
    }

    private void startBatchTest() {
        if (running) {
            return;
        }
        final List<Mdl> page = pageModels();
        if (page.isEmpty()) {
            I18n.toast(host, "本页没有可测的模型", Toast.LENGTH_SHORT).show();
            return;
        }
        running = true;
        streaming = false;
        batch = true;
        stopRequested = false;
        final int seq = ++runSeq;
        final int n = page.size();
        updateActions();
        stylePill("running", "测本页 0/" + n);
        statusLine.setText(I18n.t("正在逐个测试本页 " + n + " 个模型…"));
        showBatchRunning(n);
        new Thread(() -> {
            int ok = 0;
            int fail = 0;
            int done = 0;
            List<PingRes> doneList = new ArrayList<>();
            for (Mdl m : page) {
                if (stopRequested) {
                    break;
                }
                final int idx = done + 1;
                host.post(() -> {
                    if (seq == runSeq) {
                        stylePill("running", "测本页 " + (idx - 1) + "/" + n);
                        statusLine.setText(I18n.t("正在测 " + m.ref + "（" + idx + "/" + n + "）…"));
                    }
                });
                PingRes r = checkServed(m.ref);
                if ("已停止".equals(r.err)) {
                    break;
                }
                if (r.ok) {
                    ok++;
                } else {
                    fail++;
                }
                done++;
                doneList.add(r);
                final int fDone = done;
                final int fOk = ok;
                final int fFail = fail;
                final PingRes fr = r;
                host.post(() -> {
                    if (seq != runSeq) {
                        return;
                    }
                    results.put(fr.modelRef, fr);
                    stylePill("running", "测本页 " + fDone + "/" + n);
                    renderModelNode();
                    if (modelsOpen) {
                        renderModelDrawer();
                    }
                });
                try {
                    Thread.sleep(250);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            final int fOk = ok;
            final int fFail = fail;
            final int fDone = done;
            final boolean stopped = stopRequested;
            host.post(() -> {
                if (seq != runSeq) {
                    return;
                }
                finishBatch(fDone, n, fOk, fFail, stopped);
            });
        }, "ping-batch").start();
    }

    private void finishRun(PingRes r, boolean stream) {
        running = false;
        streaming = false;
        batch = false;
        updateActions();
        if ("已停止".equals(r.err)) {
            stylePill("idle", "实时探测");
            statusLine.setText(I18n.t("已停止"));
            applyStopped(r);
            renderModelNode();
            if (modelsOpen) {
                renderModelDrawer();
            }
            return;
        }
        results.put(r.modelRef, r);
        renderModelNode();
        if (modelsOpen) {
            renderModelDrawer();
        }
        applyResult(r, false);
        if (r.ok) {
            long ms = r.ttftMs > 0 ? r.ttftMs : r.totalMs;
            if (r.tone == 1) {
                stylePill("warn", "部分可用");
                statusLine.setText(I18n.t((polished ? "" : "⚠️ ") + r.modelRef + " 部分可用 · " + r.note));
            } else {
                stylePill("ok", "首字 " + ms + "ms");
                String okPrefix = polished ? "" : "✅ ";
                statusLine.setText(I18n.t(r.stream
                        ? okPrefix + r.modelRef + " 流式探测完成 · 总耗时 " + r.totalMs + " ms"
                        : okPrefix + r.modelRef
                        + (r.note != null && !r.note.isEmpty() ? " · " + r.note : " 连通正常")
                        + " · 首字 " + ms + "ms"));
            }
        } else {
            stylePill("bad", stream ? "流式异常" : "探测异常");
            statusLine.setText(I18n.t((polished ? "失败：" : "❌ ") + r.modelRef + " · " + r.err));
        }
    }

    private void finishBatch(int done, int total, int ok, int fail, boolean stopped) {
        running = false;
        streaming = false;
        batch = false;
        updateActions();
        renderModelNode();
        if (modelsOpen) {
            renderModelDrawer();
        }
        String title = stopped ? "测本页已停止" : "测本页完成";
        String summary = title + "：✅ " + ok + " 通过，❌ " + fail + " 失败"
                + (done < total ? "（完成 " + done + "/" + total + "）" : "");
        if (fail == 0 && done > 0) {
            stylePill("ok", "本页 " + ok + "/" + total + " 可用");
            applyBatchSummary(title, summary, 0);
        } else if (ok == 0 && fail > 0) {
            stylePill("bad", "本页 0/" + total + " 可用");
            applyBatchSummary(title, summary, 2);
        } else {
            stylePill("warn", "本页 " + ok + "/" + total + " 可用");
            applyBatchSummary(title, summary, 1);
        }
        statusLine.setText(I18n.t(summary));
    }

    // ------------------------------------------------------------------
    // 结果面板
    // ------------------------------------------------------------------

    private void hideResult() {
        resultBox.setVisibility(View.GONE);
    }

    private void showResultRunning(String ref, String label, String text, boolean stream) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t(ref));
        resultStatus.setText(I18n.t("探测中…"));
        metricsRow.setVisibility(View.VISIBLE);
        m1l.setText(I18n.t("首字 TTFT"));
        m2l.setText(I18n.t(stream ? "帧 / 秒" : "输出 tok/s"));
        m3l.setText(I18n.t("总耗时"));
        m1v.setText(I18n.t("—"));
        m2v.setText(I18n.t("—"));
        m3v.setText(I18n.t("—"));
        previewView.setVisibility(View.VISIBLE);
        previewView.setText(I18n.t(text));
        noteView.setVisibility(View.GONE);
        applyResultPanelStyle(-1);
    }

    private void showBatchRunning(int n) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t("测本页 · " + n + " 个模型"));
        resultStatus.setText(I18n.t("测试中…"));
        metricsRow.setVisibility(View.GONE);
        previewView.setVisibility(View.GONE);
        noteView.setVisibility(View.VISIBLE);
        noteView.setText(I18n.t("正在逐个测试当前页的模型，结果会显示在模型列表右侧…"));
        noteView.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        applyResultPanelStyle(-1);
    }

    private void applyStopped(PingRes r) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t(r.modelRef));
        resultStatus.setText(I18n.t("已停止"));
        metricsRow.setVisibility(View.GONE);
        previewView.setVisibility(View.GONE);
        noteView.setVisibility(View.VISIBLE);
        noteView.setText(I18n.t("已停止本次探测，未写入上次结果。"));
        noteView.setTextColor(ui.col(M3.ON_SECONDARY_CONTAINER));
        applyResultPanelStyle(1);
    }

    private void applyProgress(PingRes r) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t(r.modelRef));
        resultStatus.setText(I18n.t("逐字接收中…"));
        metricsRow.setVisibility(View.VISIBLE);
        m1l.setText(I18n.t("首字 TTFT"));
        m2l.setText(I18n.t("帧 / 秒"));
        m3l.setText(I18n.t("总耗时"));
        m1v.setText(I18n.t(r.ttftMs > 0 ? r.ttftMs + "ms" : "—"));
        double rate = r.chunks > 1 && r.spanMs >= 15
                ? (r.chunks - 1) * 1000.0 / r.spanMs : 0;
        m2v.setText(I18n.t(rate > 0 ? I18n.format(Locale.US, "%.1f", rate) : "—"));
        m3v.setText(I18n.t(fmtMs(r.totalMs)));
        previewView.setVisibility(View.VISIBLE);
        previewView.setText(I18n.t(r.text == null ? "" : r.text + "▍"));
        noteView.setVisibility(View.GONE);
        applyResultPanelStyle(-1);
    }

    private void applyResult(PingRes r, boolean live) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t(r.modelRef));
        int tone = r.ok ? r.tone : 2;
        resultStatus.setText(I18n.t(r.ok
                ? (r.stream
                        ? (r.tone == 1 ? "SSE 完成（有提示）" : "SSE 完成")
                        : (r.tone == 1 ? "部分可用" : "连通正常"))
                : (r.stream ? "流式失败" : "连通失败")));
        metricsRow.setVisibility(View.VISIBLE);
        m1l.setText(I18n.t("首字 TTFT"));
        m2l.setText(I18n.t(r.stream ? "帧 / 秒" : "输出 tok/s"));
        m3l.setText(I18n.t("总耗时"));
        m1v.setText(I18n.t(r.ttftMs > 0 ? r.ttftMs + "ms" : "—"));
        double rate = r.chunks > 1 && r.spanMs >= 15
                ? (r.chunks - 1) * 1000.0 / r.spanMs : 0;
        if (!r.stream && r.tps > 0) {
            rate = r.tps;
        }
        m2v.setText(I18n.t(rate > 0 ? I18n.format(Locale.US, "%.1f", rate) : "—"));
        m3v.setText(I18n.t(fmtMs(r.totalMs)));
        boolean hasText = r.text != null && !r.text.isEmpty();
        if (hasText) {
            previewView.setVisibility(View.VISIBLE);
            previewView.setText(I18n.t((r.stream || r.rawText) ? r.text : "模型返回：\"" + r.text + "\""));
        } else {
            previewView.setVisibility(View.GONE);
        }
        String note = !r.ok ? "失败：" + r.err : (r.note == null ? "" : r.note);
        if (note.isEmpty()) {
            noteView.setVisibility(View.GONE);
        } else {
            noteView.setVisibility(View.VISIBLE);
            noteView.setText(I18n.t(note));
            noteView.setTextColor(ui.col(tone == 2 ? M3.ON_ERROR_CONTAINER
                    : tone == 1 ? M3.ON_SECONDARY_CONTAINER : M3.ON_TERTIARY_CONTAINER));
        }
        applyResultPanelStyle(tone);
    }

    private void applyBatchSummary(String title, String summary, int tone) {
        resultBox.setVisibility(View.VISIBLE);
        resultHeader.setText(I18n.t(title));
        resultStatus.setText(I18n.t(tone == 0 ? "全部通过" : tone == 1 ? "部分通过" : "全部失败"));
        metricsRow.setVisibility(View.GONE);
        previewView.setVisibility(View.GONE);
        noteView.setVisibility(View.VISIBLE);
        noteView.setText(I18n.t(summary));
        noteView.setTextColor(ui.col(tone == 2 ? M3.ON_ERROR_CONTAINER
                : tone == 1 ? M3.ON_SECONDARY_CONTAINER : M3.ON_TERTIARY_CONTAINER));
        applyResultPanelStyle(tone);
    }

    private static String fmtMs(long ms) {
        if (ms <= 0) {
            return "—";
        }
        if (ms < 1000) {
            return ms + "ms";
        }
        return I18n.format(Locale.US, "%.2fs", ms / 1000.0);
    }

    private void applyResultPanelStyle(int tone) {
        int bg;
        int border;
        int statusColor;
        if (tone < 0) {
            bg = ui.col(M3.PRIMARY_CONTAINER);
            border = ui.col(M3.PRIMARY);
            statusColor = ui.col(M3.ON_PRIMARY_CONTAINER);
        } else if (tone == 0) {
            bg = ui.col(M3.TERTIARY_CONTAINER);
            border = ui.col(M3.TERTIARY);
            statusColor = ui.col(M3.ON_TERTIARY_CONTAINER);
        } else if (tone == 1) {
            bg = ui.col(M3.SECONDARY_CONTAINER);
            border = ui.col(M3.SECONDARY);
            statusColor = ui.col(M3.ON_SECONDARY_CONTAINER);
        } else {
            bg = ui.col(M3.ERROR_CONTAINER);
            border = ui.col(M3.ERROR);
            statusColor = ui.col(M3.ON_ERROR_CONTAINER);
        }
        resultBox.setBackground(ui.roundStroke(bg, 16, border, 1f));
        resultStatus.setTextColor(statusColor);
    }

    private void stylePill(String state, String text) {
        int bg, border, fg;
        if ("running".equals(state)) {
            bg = ui.col(M3.PRIMARY_CONTAINER);
            border = ui.col(M3.PRIMARY);
            fg = ui.col(M3.ON_PRIMARY_CONTAINER);
        } else if ("ok".equals(state)) {
            bg = ui.col(M3.TERTIARY_CONTAINER);
            border = ui.col(M3.TERTIARY);
            fg = ui.col(M3.ON_TERTIARY_CONTAINER);
        } else if ("warn".equals(state)) {
            bg = ui.col(M3.SECONDARY_CONTAINER);
            border = ui.col(M3.SECONDARY);
            fg = ui.col(M3.ON_SECONDARY_CONTAINER);
        } else if ("bad".equals(state)) {
            bg = ui.col(M3.ERROR_CONTAINER);
            border = ui.col(M3.ERROR);
            fg = ui.col(M3.ON_ERROR_CONTAINER);
        } else {
            bg = polished ? ui.polishedInset() : ui.col(M3.SURFACE_CONTAINER_HIGH);
            border = polished ? ui.polishedLine() : ui.col(M3.OUTLINE_VARIANT);
            fg = ui.col(M3.ON_SURFACE_VARIANT);
        }
        pillBox.setBackground(polished
                ? ui.round(bg, 999) : ui.roundStroke(bg, 999, border, 1f));
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(fg);
        pillDot.setBackground(dg);
        pillText.setTextColor(fg);
        pillText.setText(I18n.t(text));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    // ------------------------------------------------------------------
    // 连通测试：走 magpie 的 /api/served/check（逐账号真实请求；本机和看板都可用）
    // ------------------------------------------------------------------

    private PingRes checkServed(String ref) {
        final PingRes r = new PingRes();
        r.modelRef = ref;
        r.stream = false;
        r.rawText = true;
        Mdl mm = findModel(ref);
        r.modelLabel = mm != null ? mm.label : ref;
        int slash = ref == null ? -1 : ref.indexOf('/');
        if (slash <= 0 || slash >= ref.length() - 1) {
            r.ok = false;
            r.tone = 2;
            r.err = "模型格式无法识别";
            return r;
        }
        final String prov = ref.substring(0, slash);
        final String mid = ref.substring(slash + 1);
        final long t0 = System.nanoTime();
        String body;
        try {
            JSONObject q = new JSONObject();
            q.put("provider", prov);
            q.put("model", mid);
            body = q.toString();
        } catch (Throwable t) {
            r.ok = false;
            r.tone = 2;
            r.err = "请求构造失败";
            return r;
        }
        MagpieApi.Result res = MagpieApi.postDiag(host, "/api/served/check", body, 60000);
        r.totalMs = elapsed(t0);
        if (res == null || res.code != 200) {
            // 老内核没有 /api/served/check：本机模式退回网关短请求
            if (!Prefs.dashboardActive(host) && res != null
                    && (res.code == 404 || res.code == 405)) {
                return doPing(ref, "hi", 8, false, null);
            }
            r.ok = false;
            r.tone = 2;
            String why = res == null ? "请求失败"
                    : (res.error != null && !res.error.isEmpty() ? res.error
                    : "HTTP " + res.code + (res.body != null && !res.body.isEmpty()
                    ? "：" + cap(res.body, 120) : ""));
            r.err = why;
            return r;
        }
        try {
            JSONObject o = res.json();
            if (o == null) {
                r.ok = false;
                r.tone = 2;
                r.err = "返回为空";
                return r;
            }
            String err = errFromJson(o);
            if (!err.isEmpty()) {
                r.ok = false;
                r.tone = 2;
                r.err = err;
                return r;
            }
            JSONArray acc = o.optJSONArray("accounts");
            if (acc == null || acc.length() == 0) {
                // 内核 /api/served/check 只对「有账号」的来源可测（servedCheckable：p.Account==nil
                // 的 key 型来源 accounts 恒为空）。本机模式回退到走网关的真实请求（与流式探测同路）。
                if (!Prefs.dashboardActive(host)) {
                    return doPing(ref, "hi", 8, false, null);
                }
                r.ok = false;
                r.tone = 2;
                r.err = "该来源没有可逐个测试的账号（key 型来源不支持逐账号连通测试）";
                return r;
            }
            int okN = 0;
            int failN = 0;
            double ttftSum = 0;
            double msSum = 0;
            double tpsSum = 0;
            int tpsN = 0;
            String firstErr = "";
            StringBuilder lines = new StringBuilder();
            for (int i = 0; i < acc.length(); i++) {
                JSONObject a = acc.optJSONObject(i);
                if (a == null) {
                    continue;
                }
                String acct = a.optString("account", "账号");
                boolean ok = a.optBoolean("ok", false);
                long ttft = a.optLong("ttft_ms", 0);
                long ms = a.optLong("ms", 0);
                double tps = a.optDouble("tps", 0);
                String line;
                if (ok) {
                    okN++;
                    ttftSum += ttft;
                    msSum += ms;
                    if (tps > 0) {
                        tpsSum += tps;
                        tpsN++;
                    }
                    line = acct + " · 首字 " + (ttft > 0 ? ttft + "ms" : "—")
                            + " · " + fmtMs(ms)
                            + (tps > 0 ? " · " + I18n.format(Locale.US, "%.0f", tps) + " tok/s" : "");
                } else {
                    failN++;
                    String e = cap(a.optString("error", "失败"), 90);
                    if (firstErr.isEmpty()) {
                        firstErr = e;
                    }
                    line = acct + " · 失败：" + e;
                }
                if (lines.length() < 900) {
                    if (lines.length() > 0) {
                        lines.append("\n");
                    }
                    lines.append(line);
                }
            }
            r.ok = okN > 0;
            r.tone = okN == 0 ? 2 : (failN > 0 ? 1 : 0);
            r.ttftMs = okN > 0 ? Math.round(ttftSum / okN) : 0;
            r.totalMs = okN > 0 ? Math.round(msSum / okN) : r.totalMs;
            r.tps = tpsN > 0 ? tpsSum / tpsN : 0;
            r.text = lines.toString();
            if (r.ok) {
                r.note = okN + " / " + (okN + failN) + " 个账号连通正常";
            } else {
                r.err = firstErr.isEmpty() ? "全部账号失败" : firstErr;
            }
            return r;
        } catch (Throwable t) {
            r.ok = false;
            r.tone = 2;
            r.err = "返回解析失败";
            return r;
        }
    }

    // ------------------------------------------------------------------
    // 流式探测：本机网关 SSE，测首字 / 帧速 / 总耗时
    // ------------------------------------------------------------------

    private PingRes doPing(String ref, String prompt, int maxTokens,
                           boolean streamTest, Progress cb) {
        final PingRes r = new PingRes();
        r.modelRef = ref;
        r.stream = streamTest;
        Mdl mm = findModel(ref);
        r.modelLabel = mm != null ? mm.label : ref;
        final long t0 = System.nanoTime();
        HttpURLConnection c = null;
        try {
            int port = GatewayService.gatewayPort(host);
            URL url = new URL("http://127.0.0.1:" + port + "/v1/chat/completions");
            c = (HttpURLConnection) url.openConnection();
            activeConn = c;
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(45000);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "text/event-stream");
            c.setRequestProperty("Authorization", "Bearer magpie");
            JSONObject req = new JSONObject();
            req.put("model", ref);
            req.put("stream", true);
            req.put("max_tokens", maxTokens);
            JSONArray msgs = new JSONArray();
            JSONObject msg = new JSONObject();
            msg.put("role", "user");
            msg.put("content", prompt);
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
                r.ok = false;
                r.tone = 2;
                r.err = "HTTP " + code + (err.isEmpty() ? "" : "：" + err);
                r.totalMs = elapsed(t0);
                return r;
            }
            String ct = c.getContentType();
            if (ct != null && !ct.toLowerCase(Locale.US).contains("event-stream")) {
                String text = readAll(c, 1024 * 1024);
                long total = elapsed(t0);
                if (stopRequested) {
                    r.ok = false;
                    r.tone = 2;
                    r.err = "已停止";
                    r.totalMs = total;
                    return r;
                }
                try {
                    JSONObject o = new JSONObject(text);
                    String err = errFromJson(o);
                    if (!err.isEmpty()) {
                        r.ok = false;
                        r.tone = 2;
                        r.err = err;
                        r.totalMs = total;
                        return r;
                    }
                    JSONArray ch = o.optJSONArray("choices");
                    String reply = "";
                    if (ch != null && ch.length() > 0) {
                        JSONObject c0 = ch.optJSONObject(0);
                        if (c0 != null) {
                            JSONObject m = c0.optJSONObject("message");
                            if (m != null) {
                                reply = m.optString("content", "");
                            }
                            if (reply.isEmpty() && c0.has("text")) {
                                reply = c0.optString("text", "");
                            }
                        }
                    }
                    r.ok = true;
                    r.ttftMs = total;
                    r.totalMs = total;
                    r.chunks = 1;
                    r.spanMs = 0;
                    r.tone = 0;
                    r.text = cap(reply, 400);
                    r.note = "连通正常";
                    return r;
                } catch (Throwable ignored) {
                }
                r.ok = false;
                r.tone = 2;
                r.err = "返回格式异常";
                r.totalMs = total;
                return r;
            }
            long firstAt = -1;
            long lastAt = -1;
            int chunks = 0;
            StringBuilder text = new StringBuilder();
            boolean sawFinish = false;
            boolean sawDone = false;
            long deadline = System.nanoTime() + 60_000_000_000L;
            long lastPost = 0;
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (stopRequested) {
                        r.ok = false;
                        r.tone = 2;
                        r.err = "已停止";
                        r.totalMs = elapsed(t0);
                        return r;
                    }
                    if (System.nanoTime() > deadline) {
                        r.ok = false;
                        r.tone = 2;
                        r.err = "超时";
                        r.totalMs = elapsed(t0);
                        return r;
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
                        sawDone = true;
                        break;
                    }
                    long ms = elapsed(t0);
                    try {
                        JSONObject o = new JSONObject(data);
                        if (o.has("error")) {
                            String err = errFromJson(o);
                            if (!err.isEmpty()) {
                                r.ok = false;
                                r.tone = 2;
                                r.err = err;
                                r.totalMs = ms;
                                return r;
                            }
                        }
                        JSONArray ch = o.optJSONArray("choices");
                        if (ch != null && ch.length() > 0) {
                            JSONObject c0 = ch.optJSONObject(0);
                            if (c0 != null) {
                                if (c0.has("finish_reason") && !c0.isNull("finish_reason")) {
                                    sawFinish = true;
                                }
                                JSONObject d = c0.optJSONObject("delta");
                                String piece = "";
                                if (d != null) {
                                    piece = d.optString("content", "");
                                    if (piece.isEmpty()) {
                                        piece = d.optString("reasoning_content", "");
                                    }
                                    if (piece.isEmpty()) {
                                        piece = d.optString("reasoning", "");
                                    }
                                }
                                if (piece.isEmpty() && c0.has("text")) {
                                    piece = c0.optString("text", "");
                                }
                                if (!piece.isEmpty()) {
                                    if (firstAt < 0) {
                                        firstAt = ms;
                                    }
                                    lastAt = ms;
                                    chunks++;
                                    if (text.length() < 4000) {
                                        text.append(piece);
                                    }
                                    if (streamTest && cb != null) {
                                        long now = System.nanoTime();
                                        if (now - lastPost > 70_000_000L) {
                                            lastPost = now;
                                            PingRes p = new PingRes();
                                            p.modelRef = ref;
                                            p.modelLabel = r.modelLabel;
                                            p.ok = true;
                                            p.ttftMs = firstAt;
                                            p.totalMs = ms;
                                            p.chunks = chunks;
                                            p.spanMs = firstAt >= 0 ? Math.max(0, lastAt - firstAt) : 0;
                                            p.text = cap(text.toString(), 1200);
                                            p.note = "";
                                            p.tone = -1;
                                            cb.onProgress(p);
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                        if (firstAt < 0) {
                            firstAt = ms;
                        }
                        lastAt = ms;
                    }
                }
            }
            long total = elapsed(t0);
            if (stopRequested) {
                r.ok = false;
                r.tone = 2;
                r.err = "已停止";
                r.totalMs = total;
                return r;
            }
            r.totalMs = total;
            r.ttftMs = firstAt >= 0 ? firstAt : total;
            r.chunks = chunks;
            r.spanMs = (firstAt >= 0 && lastAt >= firstAt) ? lastAt - firstAt : 0;
            r.text = cap(text.toString(), streamTest ? 1200 : 300);
            if (chunks == 0 && !sawFinish && !sawDone) {
                r.ok = false;
                r.tone = 2;
                r.err = "没有收到模型返回内容";
                return r;
            }
            r.ok = true;
            if (streamTest) {
                if (!sawFinish || !sawDone) {
                    r.tone = 1;
                    r.note = "已收到 " + chunks + " 个内容帧，但缺少完整流式结束标记";
                } else if (chunks > 1 && r.spanMs >= 15) {
                    r.tone = 0;
                    r.note = "SSE 完整：收到 " + chunks + " 个内容增量帧，首末跨度 "
                            + r.spanMs + "ms";
                } else {
                    r.tone = 1;
                    r.note = "SSE 完整，仅收到 " + chunks
                            + " 个内容帧；无法仅凭帧数判断是否缓冲";
                }
            } else {
                r.tone = 0;
                r.note = "连通正常";
            }
            return r;
        } catch (Throwable t) {
            r.totalMs = elapsed(t0);
            r.ok = false;
            r.tone = 2;
            r.err = stopRequested ? "已停止" : friendly(t);
            return r;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
            if (activeConn == c) {
                activeConn = null;
            }
        }
    }

    private static long elapsed(long t0) {
        return Math.max(0, (System.nanoTime() - t0) / 1_000_000L);
    }

    private static String cap(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.length() <= max) {
            return t;
        }
        return t.substring(0, max) + "…";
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

    private static String readAll(HttpURLConnection c, int limit) throws java.io.IOException {
        try (InputStream in = c.getInputStream()) {
            return readAll(in, limit);
        }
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

    private abstract static class SimpleWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }
    }
}
