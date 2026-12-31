package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 「存储与缓存」整页。
 *
 * <p>统一原则：
 * <ul>
 *   <li>所有确认/输入弹窗走 SheetPanel 底部圆角弹层，绝不用系统默认白框 AlertDialog；</li>
 *   <li>勾选框统一用 {@link RoundCheck} 圆角小方块，不用系统方框 CheckBox；</li>
 *   <li>用量记录与脱敏记录分开勾选、可选「先备份」或「不备份直接清理（5 秒倒计时确认）」；</li>
 *   <li>Ui.text 第三参只传 M3 角色下标；任何直接 ARGB 颜色一律走 ui.textColor。</li>
 * </ul>
 */
public class StorageActivity extends I18nActivity {

    private static final String PREF = "storage_cleaner_ui";
    private static final String K_LAST_INTERVAL = "last_interval_days";
    private static final String K_KEEP_DAYS = "keep_days";
    private static final String K_SEL_USAGE = "hist_sel_usage";
    private static final String K_SEL_MASK = "hist_sel_mask";
    private static final String K_HBACKUP = "hist_backup";

    private Ui ui;
    private LinearLayout content;
    private boolean scanning;
    private boolean cleaning;

    private final List<CacheCleaner.Target> items = new ArrayList<>();
    private final Map<String, Boolean> selMap = new HashMap<>();
    private TextView freeTagTv;
    private TextView heroBtnTv;
    private TextView listSumTv;
    private TextView listBtnTv;
    private LinearLayout listBtnBox;

    // 历史记录（用量/脱敏分开）
    private int keepDays = 90;
    private boolean selUsageHist = true;
    private boolean selMaskHist = true;
    private boolean histBackup = true;
    private long usageTotal, usageClean, maskTotal, maskClean;
    private UsageArchive.Info archInfo;
    private boolean archiveRunning;
    private int pendingScrollY = -1;
    private TextView histSummaryTv;
    private TextView histBtnTv;
    private LinearLayout histBtnBox;
    private TextView histDirectBtnTv;
    private LinearLayout histDirectBtnBox;
    private LinearLayout usageCheckBox, maskCheckBox, choiceBackupBox, choiceDirectBox;

    // 三段占用
    private long totalAll, cacheBucket, kernelBucket, dataBucket;
    private long bunDirBytes, bunCurBytes;
    private String bunCur = "";
    private long kernelBinBytes, bakBytes;
    private boolean kernelInApk;
    private String kernelVer = "";

    // 目录树（懒加载）
    private boolean treeExpanded;
    private List<CacheCleaner.SNode> treeNodes;
    private boolean treeScanning;

    static void open(Activity act) {
        try {
            act.startActivity(new Intent(act, StorageActivity.class));
        } catch (Throwable t) {
            I18n.toast(act, L("打开存储与缓存失败", "Couldn't open Storage & Cache"), android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private static String L(String zh, String en) {
        return I18n.alt(zh, en);
    }

    private SharedPreferences sp() {
        return getSharedPreferences(PREF, MODE_PRIVATE);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        SharedPreferences p = sp();
        keepDays = p.getInt(K_KEEP_DAYS, 90);
        selUsageHist = p.getBoolean(K_SEL_USAGE, true);
        selMaskHist = p.getBoolean(K_SEL_MASK, true);
        histBackup = p.getBoolean(K_HBACKUP, true);

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.pageBg());
        setContentView(root);

        final LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topPx = insets.getSystemWindowInsetTop();
            top.setPadding(ui.dp(14), topPx + ui.dp(8), ui.dp(14), ui.dp(10));
            return insets.consumeSystemWindowInsets();
        });
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(ui.pageBg());
        }

        TextView back = ui.text("‹", 30, M3.PRIMARY, true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(ui.dp(2), 0, ui.dp(10), ui.dp(2));
        back.setOnClickListener(v -> finish());
        top.addView(back);

        TextView title = ui.text(L("存储与缓存", "Storage & Cache"), 20, M3.ON_SURFACE, true);
        top.addView(title, ui.weight(1));

        TextView rescan = ui.pill(L("重新扫描", "Rescan"), M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
        rescan.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        rescan.setOnClickListener(v -> scanAndRender());
        top.addView(rescan);

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        content = ui.column();
        content.setPadding(ui.dp(14), ui.dp(2), ui.dp(14), ui.dp(28));
        sc.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        renderLoading();
        scanAndRender();
    }

    // ==================================================================
    // 扫描
    // ==================================================================

    private void renderLoading() {
        content.removeAllViews();
        LinearLayout c = card();
        c.addView(ui.text(L("正在统计磁盘占用…", "Calculating storage usage…"), 14, M3.ON_SURFACE_VARIANT, false));
        content.addView(c);
    }

    private void scanAndRender() {
        if (scanning) return;
        scanning = true;
        final int kd = keepDays;
        new Thread(() -> {
            try {
                File dataDir = GatewayService.dataDir(this);
                File cacheDir = new File(dataDir, "cache");
                File bunDir = new File(cacheDir, "bun");
                long totalCacheDir = CacheCleaner.sizeOf(cacheDir);
                bunDirBytes = CacheCleaner.sizeOf(bunDir);
                long totalDataDir = CacheCleaner.sizeOf(dataDir);

                File kernelBin = new File(GatewayService.rootDir(this), "magpie");
                File libBin = GatewayService.nativeLib(this, "libmagpie.so");
                if (GatewayService.isBundledBun(this) && libBin != null) {
                    kernelInApk = true;
                    kernelBinBytes = libBin.length();
                } else {
                    kernelInApk = false;
                    kernelBinBytes = kernelBin.isFile() ? kernelBin.length()
                            : (libBin != null ? libBin.length() : 0);
                }
                File bak = new File(GatewayService.rootDir(this), "magpie.bak");
                bakBytes = bak.isFile() ? bak.length() : 0;

                bunCur = readBunCurrent(bunDir);
                File curDir = new File(bunDir, bunCur);
                bunCurBytes = (!bunCur.isEmpty() && curDir.isDirectory())
                        ? CacheCleaner.sizeOf(curDir) : 0;
                kernelVer = fetchKernelVersion();

                cacheBucket = Math.max(0, totalCacheDir - bunDirBytes);
                kernelBucket = kernelBinBytes + bakBytes + bunDirBytes;
                dataBucket = Math.max(0, totalDataDir - totalCacheDir);
                totalAll = cacheBucket + kernelBucket + dataBucket;

                try {
                    archInfo = UsageArchive.scan(this, UsageArchive.keepDays(this));
                } catch (Throwable t) {
                    archInfo = null;
                }
                long[] us = CacheCleaner.historySizeForKind(this, 1, kd);
                usageTotal = us[0]; usageClean = us[1];
                long[] ms = CacheCleaner.historySizeForKind(this, 2, kd);
                maskTotal = ms[0]; maskClean = ms[1];

                List<CacheCleaner.Target> ts = CacheCleaner.targets(this, -1);
                for (CacheCleaner.Target t : ts) {
                    t.size = CacheCleaner.sizeOf(t.path);
                }
                Collections.sort(ts, (a, b) -> Long.compare(b.size, a.size));

                runOnUiThread(() -> {
                    synchronized (selMap) {
                        for (CacheCleaner.Target t : ts) {
                            String k = t.path.getAbsolutePath();
                            if (selMap.containsKey(k)) {
                                t.selected = selMap.get(k);
                            } else {
                                t.selected = t.autoClean;
                            }
                            selMap.put(k, t.selected);
                        }
                    }
                    items.clear();
                    items.addAll(ts);
                    treeNodes = null;
                    scanning = false;
                    renderAll();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    scanning = false;
                    I18n.toast(this, L("扫描失败：", "Scan failed: ") + t.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                });
            }
        }, "storage-page-scan").start();
    }

    private static String readBunCurrent(File bunDir) {
        try {
            File st = new File(bunDir, "state.json");
            if (!st.isFile()) return "";
            byte[] b = new byte[(int) Math.min(st.length(), 4096)];
            try (java.io.FileInputStream in = new java.io.FileInputStream(st)) {
                int n = in.read(b);
                if (n <= 0) return "";
            }
            String s = new String(b, java.nio.charset.StandardCharsets.UTF_8);
            int i = s.indexOf("\"current\"");
            if (i < 0) return "";
            int q1 = s.indexOf('"', s.indexOf(':', i));
            int q2 = q1 < 0 ? -1 : s.indexOf('"', q1 + 1);
            return (q1 >= 0 && q2 > q1) ? s.substring(q1 + 1, q2) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private String fetchKernelVersion() {
        HttpURLConnection c = null;
        try {
            int webPort = GatewayService.webPort(this);
            URL u = new URL("http://127.0.0.1:" + webPort + "/boot.js");
            c = GatewayService.openLoopback(u);
            c.setConnectTimeout(600);
            c.setReadTimeout(1500);
            c.setRequestProperty("Cookie", "magpie_web_" + webPort + "=" + Prefs.webKey(this));
            if (c.getResponseCode() != 200) return "";
            java.io.InputStream in = c.getInputStream();
            byte[] buf = new byte[4096];
            int n = in.read(buf);
            if (n <= 0) return "";
            String s = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"").matcher(s);
            if (m.find()) {
                String v = m.group(1);
                return v.startsWith("v") ? v : "v" + v;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return "";
    }

    // ==================================================================
    // 页面渲染
    // ==================================================================

    private void renderAll() {
        content.removeAllViews();
        content.addView(buildOverviewCard());
        content.addView(buildArchiveCard());
        content.addView(buildAutoCard());
        content.addView(buildCacheListCard());
        content.addView(buildHistoryCard());
        content.addView(buildKernelCard());
        content.addView(buildTreeCard());
        updateSummaryViews();
        if (pendingScrollY >= 0) {
            final int y = pendingScrollY;
            pendingScrollY = -1;
            content.post(() -> {
                if (content.getParent() instanceof ScrollView) {
                    ((ScrollView) content.getParent()).scrollTo(0, y);
                }
            });
        }
    }

    private LinearLayout buildOverviewCard() {
        LinearLayout c = card();
        c.addView(ui.text(L("Magpie 总占用", "Total Magpie storage"), 11.5f, M3.ON_SURFACE_VARIANT, false));
        TextView big = ui.text(CacheCleaner.human(totalAll), 29, M3.ON_SURFACE, true);
        c.addView(big, ui.matchWrap(6));

        // 可安全释放：独立一行胶囊，永不与大数字抢宽度被裁切
        freeTagTv = ui.text("", 11.5f, M3.ON_TERTIARY_CONTAINER, true);
        freeTagTv.setSingleLine(true);
        freeTagTv.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 999f));
        freeTagTv.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        c.addView(freeTagTv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) {{
            bottomMargin = ui.dp(10);
        }});

        LinearLayout bar = ui.row();
        GradientDrawable barBg = ui.round(0xFFEEF1F8, 999f);
        bar.setBackground(barBg);
        long sum = Math.max(1, cacheBucket + kernelBucket + dataBucket);
        int[] ws = {0xFF2F66F5, 0xFF8B5CF6, 0xFFCBD5E6};
        long[] vals = {cacheBucket, kernelBucket, dataBucket};
        for (int i = 0; i < 3; i++) {
            View seg = new View(this);
            seg.setBackgroundColor(ws[i]);
            bar.addView(seg, new LinearLayout.LayoutParams(0, ui.dp(8), (float) vals[i] / sum));
        }
        c.addView(bar);

        c.addView(legendRow(0xFF2F66F5, L("缓存（可重建）", "Cache (rebuildable)"), cacheBucket), ui.matchWrap(10));
        c.addView(legendRow(0xFF8B5CF6, L("内核与运行库", "Kernel & runtime"), kernelBucket), ui.matchWrap(2));
        c.addView(legendRow(0xFFCBD5E6, L("账号与数据", "Accounts & data"), dataBucket), ui.matchWrap(2));

        c.addView(ui.text(L("三段相加＝总占用。「缓存」是可重新下载或重建的文件；「内核与运行库」是核心程序；「账号与数据」含账号配置、插件与历史记录。",
                "The three add up to the total. Cache is re-downloadable; kernel & runtime is the core program; accounts & data includes accounts, plugins and history."),
                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(6));

        LinearLayout heroBtn = primaryBtn("", M3.PRIMARY, v -> onHeroClean());
        heroBtnTv = (TextView) heroBtn.getChildAt(0);
        c.addView(heroBtn, btnLp(8));
        TextView heroHint = ui.text(L("只清可再生的自动类缓存，不清账号、配置和历史记录，不重启网关",
                "Only cleans auto-class re-downloadable cache; never touches accounts, config or history; no gateway restart"),
                11, M3.ON_SURFACE_VARIANT, false);
        heroHint.setGravity(Gravity.CENTER);
        c.addView(heroHint, ui.matchWrap(4));
        return c;
    }

    private LinearLayout legendRow(int colorArgb, String label, long bytes) {
        LinearLayout r = ui.row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(ui.round(colorArgb, 999f));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
        dlp.rightMargin = ui.dp(7);
        r.addView(dot, dlp);
        r.addView(ui.text(label, 12, M3.ON_SURFACE_VARIANT, false), ui.weight(1));
        r.addView(ui.text(CacheCleaner.human(bytes), 12.5f, M3.ON_SURFACE, true));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(4);
        r.setLayoutParams(lp);
        return r;
    }

    private long autoCleanBytes() {
        long sum = 0;
        for (CacheCleaner.Target t : items) if (t.autoClean && t.kind == 0) sum += Math.max(0, t.size);
        return sum;
    }

    private long selectedCacheBytes() {
        long sum = 0;
        for (CacheCleaner.Target t : items) if (t.selected && t.kind == 0) sum += Math.max(0, t.size);
        return sum;
    }

    private void updateSummaryViews() {
        long auto = autoCleanBytes();
        long sel = selectedCacheBytes();
        int autoCnt = 0, selCnt = 0;
        for (CacheCleaner.Target t : items) {
            if (t.autoClean && t.kind == 0) autoCnt++;
            if (t.selected && t.kind == 0) selCnt++;
        }
        if (freeTagTv != null) {
            freeTagTv.setText(auto > 0 ? L("可安全释放 ", "Can free ") + CacheCleaner.human(auto) : L("缓存很干净，无需清理", "Cache is clean"));
        }
        if (heroBtnTv != null && heroBtnTv.getParent() instanceof View) {
            View box = (View) heroBtnTv.getParent();
            heroBtnTv.setText(auto > 0
                    ? L("一键安全清理（释放约 ", "Safe clean (free about ") + CacheCleaner.human(auto) + (I18n.isEnglish() ? ")" : "）")
                    : L("当前没有自动类缓存要清理", "No automatic cache to clean"));
            box.setEnabled(auto > 0 && !cleaning);
            box.setAlpha(auto > 0 ? 1f : 0.5f);
        }
        if (listSumTv != null) {
            listSumTv.setText(L("已勾选 ", "Selected ") + CacheCleaner.human(sel));
        }
        if (listBtnTv != null && listBtnBox != null) {
            boolean can = selCnt > 0 && !cleaning;
            listBtnTv.setText(selCnt > 0
                    ? L("清理勾选的缓存（", "Clean selected cache (") + selCnt + L(" 项，不重启网关）", " items, no restart)")
                    : L("未勾选任何缓存项", "No cache items selected"));
            listBtnBox.setAlpha(can ? 1f : 0.45f);
            listBtnBox.setEnabled(can);
        }
        updateHistorySummary();
    }

    private LinearLayout buildArchiveCard() {
        LinearLayout c = card();
        final int kd = UsageArchive.keepDays(this);
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text(L("用量日志按时间归档", "Time-based usage archiving"), 14.5f, M3.ON_SURFACE, true), ui.weight(1));
        TextView tag = ui.text(L("不删数据", "No data loss"), 10.5f, M3.ON_TERTIARY_CONTAINER, true);
        tag.setBackground(ui.round(ui.col(M3.TERTIARY_CONTAINER), 6f));
        tag.setPadding(ui.dp(7), ui.dp(2), ui.dp(7), ui.dp(2));
        head.addView(tag);
        c.addView(head);

        c.addView(ui.text(L("把超过保留天数的旧用量记录移入内核官方归档目录 usage-archive/，不写入 Download，也不删除任何记录。",
                "Moves records older than retention into the kernel's official usage-archive/ folder — never written to Download and nothing is deleted."),
                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(8));

        TextView keepLabel = ui.text(L("保留最近（更早的进归档）", "Keep active for (older moves to archive)"), 11.5f, M3.ON_SURFACE, true);
        c.addView(keepLabel, ui.matchWrap(2));
        LinearLayout segs = ui.row();
        int[] vals = {3, 7, 14, 30, 0};
        String[] labels = {L("3 天", "3d"), L("7 天", "7d"), L("14 天", "14d"), L("30 天", "30d"), L("自定义", "Custom")};
        for (int i = 0; i < vals.length; i++) {
            final int v = vals[i];
            boolean on = v > 0 ? kd == v : (kd != 3 && kd != 7 && kd != 14 && kd != 30);
            TextView seg = segPill(v == 0 && on ? kd + L(" 天", "d") : labels[i], on);
            seg.setOnClickListener(x -> {
                if (archiveRunning) return;
                if (v > 0) {
                    UsageArchive.setKeepDays(this, v);
                    rescanKeepPosition();
                } else {
                    showArchiveDaysSheet(kd);
                }
            });
            segs.addView(seg, segLp(i));
        }
        c.addView(segs, ui.matchWrap(8));

        final int curInterval = UsageArchive.autoIntervalDays(this);
        LinearLayout intRow = ui.row();
        intRow.setGravity(Gravity.CENTER_VERTICAL);
        intRow.addView(ui.text(L("自动归档间隔", "Auto-archive interval"), 12, M3.ON_SURFACE_VARIANT, false), ui.weight(1));
        TextView intPill = ui.pill(L("每 " + curInterval + " 天 ›", "Every " + curInterval + "d ›"), M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        intPill.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));
        intPill.setOnClickListener(v -> {
            if (archiveRunning) return;
            showAutoIntervalSheet(curInterval);
        });
        intRow.addView(intPill);
        LinearLayout.LayoutParams irlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        irlp.topMargin = ui.dp(6);
        intRow.setLayoutParams(irlp);
        c.addView(intRow);

        UsageArchive.Info inf = archInfo;
        long activeB = inf != null ? inf.activeBytes : 0;
        long cutB = inf != null ? inf.cutoffBytes : 0;
        long partB = inf != null ? inf.archiveSizeOnDisk : 0;
        int partN = inf != null ? inf.partCount : 0;

        c.addView(kvRow(L("当前活跃文件 usage.jsonl", "Active file usage.jsonl"), CacheCleaner.human(activeB)));
        c.addView(kvRow(L("已有归档分片 usage-archive/", "Existing archive parts"), partN + L(" 个 · ", " parts · ") + CacheCleaner.human(partB)));
        c.addView(kvRow(L("本次预计归档（早于保留天数）", "Estimated to archive"), cutB > 0 ? "≈ " + CacheCleaner.human(cutB) : "0 B", M3.PRIMARY));

        LinearLayout runBtn = primaryBtn("", M3.PRIMARY, v -> {
            if (archiveRunning) return;
            showRunArchiveConfirm(kd);
        });
        ((TextView) runBtn.getChildAt(0)).setText(archiveRunning
                ? L("正在归档（网关短暂重启中）…", "Archiving (gateway restarting)…")
                : (cutB > 0 ? L("立即按 ", "Archive now · keep ") + kd + L(" 天归档（可移 ", "d (" )
                    + CacheCleaner.human(cutB) + L("）", ")") + (I18n.isEnglish() ? "" : "") : L("立即按 ", "Archive now · keep ") + kd + L(" 天归档（不删数据）", "d (no data loss)")));
        runBtn.setEnabled(!archiveRunning);
        runBtn.setAlpha(archiveRunning ? 0.55f : 1f);
        c.addView(runBtn, btnLp(10));

        // 自动按时间归档
        LinearLayout autoRow = ui.row();
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout mid = ui.column();
        mid.addView(ui.text(L("自动按时间归档", "Auto time-based archiving"), 12.5f, M3.ON_SURFACE, true));
        mid.addView(ui.text(L("默认开启；每「自动归档间隔」天最多自动归档一次，失败每天最多重试 5 次", "On by default; at most once per auto-archive interval, at most 5 failed retries per day"), 10.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
        autoRow.addView(mid, ui.weight(1));
        Switch sw = new Switch(this);
        boolean autoOn = UsageArchive.autoEnabled(this);
        sw.setChecked(autoOn);
        sw.setOnCheckedChangeListener((b, on) -> {
            if (archiveRunning) {
                sw.setChecked(!on);
                return;
            }
            if (on) {
                // 先不真正开启：等弹窗里选择「立即归档」或「暂不归档」后才打开；
                // 返回键/点空白/下滑关闭 = 取消开启。
                showEnableAutoArchivePrompt(kd, UsageArchive.autoIntervalDays(this));
            } else {
                UsageArchive.setAutoEnabled(this, false);
                refreshAllKeepPosition();
            }
        });
        autoRow.addView(sw);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = ui.dp(10);
        autoRow.setLayoutParams(alp);
        c.addView(autoRow);

        c.addView(kvRow(L("上次自动归档", "Last auto archive"),
                UsageArchive.lastAutoArchiveTs(this) == 0 ? L("还没执行过", "Never")
                        : new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(UsageArchive.lastAutoArchiveTs(this)))));
        long nextTs = UsageArchive.nextAutoDueTs(this);
        String nextS;
        if (!autoOn) {
            nextS = L("当前关闭", "Off");
        } else if (nextTs <= System.currentTimeMillis() + 60_000L) {
            nextS = L("下次回原生主页即可检查", "Next time you return to home");
        } else {
            nextS = new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(nextTs))
                    + L(" 之后回原生主页时", " (when returning to home)");
        }
        c.addView(kvRow(L("下次可自动归档", "Next auto archive"), nextS));

        c.addView(noteBox(new String[][]{
                {L("放哪", "Where"), "info", L("移到 data/usage-archive/ 成为下一号分片（内核会自动压缩成 .gz）。", "Becomes the next numbered part in data/usage-archive/ (the kernel compresses it to .gz automatically).")},
                {L("能看吗", "Visible"), "ok", L("能。概览「30 天 / 全部」会自动连归档一起读，统计不减少；平时看「今天 / 7 天」时只读活跃数据，速度更快。", "Yes. \u201c30 days / All\u201d reads archive too so stats stay complete; \u201cToday / 7 days\u201d only reads active data, faster.")},
                {L("区别", "Diff"), "warn", L("与下方「历史记录」不同：那里是按天删数据；这里只是搬家归档，数据永远还在。", "Unlike history cleanup below which deletes records, this only moves them — data is never deleted.")},
                {L("注意", "Note"), "no", L("归档时需短暂停止并重启网关（约几秒），期间请求会中断一下，建议避开正在运行的任务。", "Archiving briefly stops and restarts the gateway (a few seconds), interrupting requests briefly.")},
                {L("何时跑", "When"), "info", L("手动：点上方按钮立即执行。自动：开启时询问是否立即归档，之后每「自动归档间隔」天在回到原生主页时检查一次；查到确有超期旧数据才归档，没有则不重启网关。", "Manual: tap the button above. Auto: asks once when enabled whether to archive now, then checks every auto-archive interval when returning to the native home; only archives (restarts gateway) when older data exists.")}
        }));
        return c;
    }

    /** 自动归档间隔输入（必须大于保留天数，上限 730 天）。 */
    private void showAutoIntervalSheet(final int curInterval) {
        final int keep = UsageArchive.keepDays(this);
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(curInterval));
        input.setSelection(input.getText().length());
        input.setTextColor(ui.col(M3.ON_SURFACE));
        input.setTextSize(18);
        input.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        input.setBackground(ui.roundStroke(ui.polishedCardFill(), 12f, ui.col(M3.PRIMARY), 1.4f));
        input.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

        SheetPanel.show(this, ui, L("自动归档间隔", "Auto-archive interval"),
                L("每多少天自动归档一次（必须大于保留天数 ", "Days between auto archives (must exceed retention of ")
                        + keep + L(" 天，范围 ", " days; range ") + (keep + 1) + L("–730 天）", "–730 days)"),
                (list, dlg) -> {
                    LinearLayout wrap = ui.column();
                    wrap.addView(ui.text(L("间隔（天）· 至少 ", "Interval (days) · at least ") + (keep + 1), 12, M3.ON_SURFACE_VARIANT, true), ui.matchWrap(6));
                    wrap.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    list.addView(wrap);
                    list.addView(sheetButtons(L("取消", "Cancel"), L("保存", "Save"), false, dlg, () -> {
                        int v;
                        try {
                            v = Integer.parseInt(input.getText().toString().trim());
                        } catch (Exception e) {
                            v = 0;
                        }
                        if (!UsageArchive.setAutoIntervalDays(this, v)) {
                            I18n.toast(this, L("间隔必须大于保留天数（至少 ", "Interval must exceed retention (at least ") + (keep + 1)
                                    + L(" 天），且不超过 730 天", " days) and be no more than 730 days"),
                                    android.widget.Toast.LENGTH_LONG).show();
                            return;
                        }
                        refreshAllKeepPosition();
                    }));
                });
    }

    /** 打开自动归档开关后的询问：选「立即归档」或「暂不归档」才真正开启，直接关闭弹窗=不开启。 */
    private void showEnableAutoArchivePrompt(final int kd, final int interval) {
        long cutB = archInfo != null ? archInfo.cutoffBytes : 0;
        final boolean[] chosen = {false};
        Dialog d0 = SheetPanel.show(this, ui, L("开启自动归档？", "Enable auto archiving?"),
                L("保留最近 ", "Keep ") + kd + L(" 天 · 每 ", " days · every ") + interval + L(" 天自动归档一次", " days"),
                (list, dlg) -> {
                    LinearLayout info = innerCard();
                    info.addView(ui.text(L("是否立即自动归档一次？", "Archive now?"), 12.5f, M3.ON_SURFACE, true));
                    String stateLine = cutB > 0
                            ? L("当前有约 ", "About ") + CacheCleaner.human(cutB) + L(" 的记录早于保留天数，可以立即归档。", " of records are older than retention and can be archived now.")
                            : L("当前没有早于保留天数的旧记录，立即归档不会移动数据也不会重启网关，只把今天记为周期起点。",
                                    "No records older than retention right now; archiving now moves nothing and won't restart the gateway, it just sets today as the cycle start.");
                    info.addView(ui.text(stateLine, 11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(4));
                    info.addView(ui.text(L("选「暂不归档」同样从今天开始计算间隔，", "Choosing \"Not now\" also starts the interval today, ")
                            + interval + L(" 天后才会再次自动归档。", " days from now before the next auto archive."),
                            11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(4));
                    list.addView(info, cardInSheetLp());

                    LinearLayout btnRow = ui.row();
                    TextView later = sheetHalfBtn(L("暂不归档", "Not now"), false);
                    later.setOnClickListener(v -> {
                        chosen[0] = true;
                        UsageArchive.setAutoEnabled(this, true);
                        UsageArchive.markAutoCycleStart(this);
                        dlg.dismiss();
                        refreshAllKeepPosition();
                    });
                    btnRow.addView(later, halfLp(false));

                    TextView now = sheetHalfBtn(L("立即归档", "Archive now"), true);
                    now.setOnClickListener(v -> {
                        chosen[0] = true;
                        UsageArchive.setAutoEnabled(this, true);
                        UsageArchive.markAutoCycleStart(this);
                        dlg.dismiss();
                        archiveRunning = true;
                        refreshAllKeepPosition();
                        UsageArchive.runArchive(this, kd, true, (ok, msg, moved) -> {
                            archiveRunning = false;
                            I18n.toast(this, ok ? msg : (L("归档未完成：", "Archive failed: ") + msg),
                                    android.widget.Toast.LENGTH_LONG).show();
                            scanAndRender();
                        });
                    });
                    btnRow.addView(now, halfLp(true));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = ui.dp(12);
                    list.addView(btnRow, rlp);
                });
        // 返回键/点空白/下滑关闭弹窗：没有选择 → 不开启，把开关恢复为关闭
        d0.setOnDismissListener(d -> {
            if (!chosen[0]) {
                refreshAllKeepPosition();
            }
        });
    }

    private void showArchiveDaysSheet(int curDays) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(curDays));
        input.setSelection(input.getText().length());
        input.setTextColor(ui.col(M3.ON_SURFACE));
        input.setTextSize(18);
        input.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        input.setBackground(ui.roundStroke(ui.polishedCardFill(), 12f, ui.col(M3.PRIMARY), 1.4f));
        input.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

        SheetPanel.show(this, ui, L("自定义归档保留天数", "Custom archive retention"),
                L("设置 usage.jsonl 保留最近多少天的记录（1–365 天），更早的移入 usage-archive，不删数据。",
                        "Days to keep active in usage.jsonl (1–365). Older records move to usage-archive without being deleted."),
                (list, dlg) -> {
                    list.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    list.addView(sheetButtons(L("取消", "Cancel"), L("保存", "Save"), false, dlg, () -> {
                        try {
                            int v = Integer.parseInt(input.getText().toString().trim());
                            v = Math.max(1, Math.min(365, v));
                            UsageArchive.setKeepDays(this, v);
                        } catch (Exception ignored) {
                        }
                        rescanKeepPosition();
                    }));
                });
    }

    private void showRunArchiveConfirm(final int kd) {
        long cutB = archInfo != null ? archInfo.cutoffBytes : 0;
        SheetPanel.show(this, ui, L("按 ", "Archive by ") + kd + L(" 天执行归档", " days retention"),
                L("不删数据 · 记录移入 usage-archive · 30 天/全部统计仍能读到",
                        "No data deleted · moved to usage-archive · still counted in 30-day / All stats"),
                (list, dlg) -> {
                    LinearLayout info = innerCard();
                    info.addView(kvRow(L("本次预计移入归档", "To move into archive"), cutB > 0 ? "≈ " + CacheCleaner.human(cutB) : "0 B"));
                    info.addView(ui.text(L("超过 ", "Older than ") + kd + L(" 天的记录会移入 data/usage-archive/，剩下的保留在 usage.jsonl。",
                            "Records older than " + kd + " days move to data/usage-archive/; the rest stays in usage.jsonl."),
                            11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
                    list.addView(info, cardInSheetLp());
                    list.addView(plainTipBox(L("执行时需要短暂停止并重启网关（约几秒），期间模型请求会中断一下。完成后索引会自动重建（首次读取略慢几秒）。",
                            "The gateway stops and restarts briefly (a few seconds), interrupting requests briefly. Indexes rebuild automatically."), false));
                    list.addView(sheetButtons(L("取消", "Cancel"), L("立即归档", "Archive now"), false, dlg, () -> {
                        archiveRunning = true;
                        refreshAllKeepPosition();
                        UsageArchive.runArchive(this, kd, false, (ok, msg, moved) -> {
                            archiveRunning = false;
                            I18n.toast(this, ok ? msg : ("归档未完成：" + msg), android.widget.Toast.LENGTH_LONG).show();
                            scanAndRender();
                        });
                    }), cardInSheetLp(12));
                });
    }

    private LinearLayout buildAutoCard() {
        LinearLayout c = card();
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text(L("自动清理", "Automatic cleanup"), 14.5f, M3.ON_SURFACE, true), ui.weight(1));
        final int days = CacheCleaner.intervalDays(this);
        TextView stTxt = ui.text(days > 0 ? L("已开启", "On") : L("已关闭", "Off"), 11.5f, M3.ON_SURFACE_VARIANT, false);
        stTxt.setPadding(0, 0, ui.dp(6), 0);
        head.addView(stTxt);
        Switch sw = new Switch(this);
        sw.setChecked(days > 0);
        sw.setOnCheckedChangeListener((b, on) -> {
            if (cleaning) { sw.setChecked(days > 0); return; }
            SharedPreferences.Editor ed = sp().edit();
            if (on) {
                int last = sp().getInt(K_LAST_INTERVAL, 7);
                if (last < 1) last = 7;
                ed.putInt(K_LAST_INTERVAL, last);
                CacheCleaner.setIntervalDays(this, last);
            } else {
                ed.putInt(K_LAST_INTERVAL, Math.max(1, days));
                CacheCleaner.setIntervalDays(this, 0);
            }
            ed.apply();
            refreshAllKeepPosition();
        });
        head.addView(sw);
        c.addView(head);

        LinearLayout segs = ui.row();
        int[] vals = {7, 14, 30, 0};
        String[] labels = {L("每 7 天", "7 days"), L("每 14 天", "14 days"), L("每 30 天", "30 days"), L("自定义", "Custom")};
        for (int i = 0; i < vals.length; i++) {
            final int v = vals[i];
            boolean on = v > 0 ? (days > 0 && days == v) : (days > 0 && days != 7 && days != 14 && days != 30);
            TextView seg = segPill(labels[i], on);
            seg.setOnClickListener(x -> {
                if (v > 0) {
                    sp().edit().putInt(K_LAST_INTERVAL, v).apply();
                    CacheCleaner.setIntervalDays(this, v);
                    refreshAllKeepPosition();
                } else {
                    showCustomIntervalSheet();
                }
            });
            segs.addView(seg, segLp(i));
        }
        c.addView(segs, ui.matchWrap(8));

        String lastS = CacheCleaner.lastRun(this) == 0 ? L("还没自动清理过", "Never")
                : new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(CacheCleaner.lastRun(this)));
        c.addView(kvRow(L("上次自动清理", "Last automatic cleanup"), lastS));

        String nextS;
        if (days <= 0) {
            nextS = L("未开启（开启后按设定天数执行）", "Off");
        } else {
            long last = CacheCleaner.lastRun(this);
            if (last == 0) {
                nextS = L("下次网关启动时（尚未跑过）", "Next gateway start (not run yet)");
            } else {
                long dueAt = last + days * 86_400_000L;
                nextS = dueAt <= System.currentTimeMillis()
                        ? L("已到时间：下次网关启动时", "Due: on next gateway start")
                        : new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(dueAt)) + L(" 之后的网关启动时", " (on gateway start)");
            }
        }
        c.addView(kvRow(L("下次预计清理", "Next estimated cleanup"), nextS));

        c.addView(noteBox(new String[][]{
                {L("清什么", "Cleans"), "ok", L("旧版 Bun 运行库、更新下载残留、可重建的模型/插件索引、用量页快照与日志索引", "Old Bun runtimes, update leftovers, re-downloadable model/plugin indexes, usage-page snapshot indexes")},
                {L("不清什么", "Keeps"), "no", L("账号与配置、用量/脱敏记录、AI 生成图片/视频、脱敏模型、图标缓存", "Accounts & config, usage/masking history, AI images/videos, masking model, icon cache")},
                {L("何时跑", "When"), "info", L("每次网关启动时检查一次：距上次满设定天数就在后台清。不在后台定时唤醒、不重启网关。", "Checks once on each gateway start: cleans in the background once N days have passed since the last run. Never wakes in background, never restarts gateway.")}
        }));
        return c;
    }

    private LinearLayout buildCacheListCard() {
        LinearLayout c = card();
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text(L("可清理的缓存", "Cleanable cache"), 14.5f, M3.ON_SURFACE, true), ui.weight(1));
        listSumTv = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, false);
        head.addView(listSumTv);
        c.addView(head);
        c.addView(ui.text(L("「自动」属于自动清理范围、默认勾选；「手动」需要你主动勾，不参与自动清理。",
                "'Auto' items are included in auto-cleanup and pre-checked; 'Manual' items are only cleaned if you tick them."),
                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(8));

        if (items.isEmpty()) {
            c.addView(ui.text(L("暂时没有可清理的缓存。", "No cleanable cache right now."), 12, M3.ON_SURFACE_VARIANT, false));
        }
        for (CacheCleaner.Target t : items) {
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, ui.dp(10), 0, ui.dp(10));

            RoundCheck cb = RoundCheck.make(this, ui, t.selected);
            LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
            cblp.rightMargin = ui.dp(10);
            row.addView(cb, cblp);

            LinearLayout mid = ui.column();
            LinearLayout titleRow = ui.row();
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.addView(ui.text(t.label, 12.5f, M3.ON_SURFACE, true));
            TextView tag = ui.text(t.autoClean ? L("自动", "Auto") : L("手动", "Manual"), 10,
                    t.autoClean ? M3.ON_TERTIARY_CONTAINER : M3.ON_SURFACE_VARIANT, true);
            tag.setBackground(ui.round(ui.col(t.autoClean ? M3.TERTIARY_CONTAINER : M3.SURFACE_CONTAINER_HIGH), 5f));
            tag.setPadding(ui.dp(5), ui.dp(1), ui.dp(5), ui.dp(1));
            LinearLayout.LayoutParams tlp = ui.wrap();
            tlp.leftMargin = ui.dp(6);
            tag.setLayoutParams(tlp);
            titleRow.addView(tag);
            mid.addView(titleRow);

            mid.addView(ui.text(t.note, 10.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.rightMargin = ui.dp(6);
            row.addView(mid, mlp);

            row.addView(ui.text(CacheCleaner.human(t.size), 12, M3.ON_SURFACE, true));

            Runnable toggle = () -> {
                t.selected = !t.selected;
                cb.setChecked(t.selected);
                synchronized (selMap) { selMap.put(t.path.getAbsolutePath(), t.selected); }
                updateSummaryViews();
            };
            cb.setOnClickListener(v -> toggle.run());
            row.setOnClickListener(v -> toggle.run());
            c.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        listBtnBox = outlineBtn("", v -> onCleanSelectedCache());
        listBtnTv = (TextView) listBtnBox.getChildAt(0);
        c.addView(listBtnBox, btnLp(8));
        return c;
    }

    // ==================================================================
    // 用量与脱敏历史记录（分开勾选 + 备份方式可选）
    // ==================================================================

    private LinearLayout buildHistoryCard() {
        LinearLayout c = card();
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text(L("用量与脱敏历史记录", "Usage & masking history"), 14.5f, M3.ON_SURFACE, true), ui.weight(1));
        histSummaryTv = ui.text(L("合计 ", "Total ") + CacheCleaner.human(usageTotal + maskTotal), 11.5f, M3.ON_SURFACE_VARIANT, false);
        head.addView(histSummaryTv);
        c.addView(head);
        c.addView(ui.text(L("不是缓存，自动清理永远不会碰。勾选要清的类别（可只勾一项），再选保留天数与删除方式。",
                "Not cache — never touched by auto-cleanup. Pick which kinds to clean, then retention days and whether to back up."),
                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(8));

        // 用量勾选行
        usageCheckBox = ui.column();
        usageCheckBox.setOnClickListener(v -> {
            selUsageHist = !selUsageHist;
            sp().edit().putBoolean(K_SEL_USAGE, selUsageHist).apply();
            refreshAllKeepPosition();
        });
        usageCheckBox.addView(histCheckRow(selUsageHist, L("清理用量记录", "Clean usage records"),
                usageClean, usageTotal,
                L("保留天数之前的请求流水可清理 · 清理需短暂重启网关", "Cleans older request logs · briefly restarts gateway")));
        c.addView(usageCheckBox);

        maskCheckBox = ui.column();
        maskCheckBox.setOnClickListener(v -> {
            selMaskHist = !selMaskHist;
            sp().edit().putBoolean(K_SEL_MASK, selMaskHist).apply();
            refreshAllKeepPosition();
        });
        maskCheckBox.addView(histCheckRow(selMaskHist, L("清理脱敏记录", "Clean masking records"),
                maskClean, maskTotal,
                L("保留天数之前的脱敏日文件可清理 · 不重启网关", "Cleans older masking files · no gateway restart")));
        c.addView(maskCheckBox);

        TextView keepLabel = ui.text(L("只保留最近", "Keep only the last"), 11.5f, M3.ON_SURFACE, true);
        c.addView(keepLabel, ui.matchWrap(2));
        LinearLayout segs = ui.row();
        int[] vals = {7, 30, 90, 0};
        String[] labels = {L("7 天", "7 days"), L("30 天", "30 days"), L("90 天", "90 days"), L("不清", "Keep all")};
        for (int i = 0; i < vals.length; i++) {
            final int v = vals[i];
            TextView seg = segPill(labels[i], keepDays == v);
            seg.setOnClickListener(x -> {
                keepDays = v;
                sp().edit().putInt(K_KEEP_DAYS, v).apply();
                scanAndRender(); // recompute history estimates for the new retention
            });
            segs.addView(seg, segLp(i));
        }
        c.addView(segs, ui.matchWrap(8));

        TextView modeLabel = ui.text(L("删除方式", "Deletion mode"), 11.5f, M3.ON_SURFACE, true);
        c.addView(modeLabel, ui.matchWrap(4));

        choiceBackupBox = choiceCard(
                L("先备份再清理（推荐）", "Back up first (recommended)"),
                L("先复制到备份目录，备份成功才删原文件；失败则保留原文件",
                        "Copies to a backup folder first; originals are only removed after backup succeeds"),
                histBackup, false, v -> {
                    histBackup = true;
                    sp().edit().putBoolean(K_HBACKUP, true).apply();
                    refreshAllKeepPosition();
                });
        c.addView(choiceBackupBox);

        choiceDirectBox = choiceCard(
                L("不备份，直接清理", "No backup, delete directly"),
                L("永久删除、不可恢复；确认前需等 5 秒倒计时",
                        "Permanently deletes without recovery; requires a 5-second countdown"),
                !histBackup, true, v -> {
                    histBackup = false;
                    sp().edit().putBoolean(K_HBACKUP, false).apply();
                    refreshAllKeepPosition();
                });
        c.addView(choiceDirectBox, ui.matchWrap(4));

        histBtnBox = histBackup
                ? primaryBtn("", M3.PRIMARY, v -> onHistoryCleanClicked())
                : primaryBtn("", M3.ERROR, v -> onHistoryCleanClicked());
        histBtnTv = (TextView) histBtnBox.getChildAt(0);
        c.addView(histBtnBox, btnLp(10));

        // 直接清理按钮：不管「只保留最近」选了什么，按当前勾选类别清掉全部历史（5 秒倒计时确认）
        histDirectBtnBox = dangerOutlineBtn("", v -> onHistoryDirectAllClicked());
        histDirectBtnTv = (TextView) histDirectBtnBox.getChildAt(0);
        c.addView(histDirectBtnBox, btnLp(8));

        updateHistorySummary();
        return c;
    }

    private LinearLayout histCheckRow(boolean on, String title, long clean, long total, String sub) {
        LinearLayout r = ui.row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        RoundCheck cb = RoundCheck.make(this, ui, on);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
        cblp.rightMargin = ui.dp(10);
        r.addView(cb, cblp);

        LinearLayout mid = ui.column();
        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(ui.text(title, 13, M3.ON_SURFACE, true), ui.weight(1));
        top.addView(ui.text(CacheCleaner.human(clean) + (I18n.isEnglish() ? " / " : " / 共 ") + CacheCleaner.human(total),
                11.5f, M3.ON_SURFACE, true));
        mid.addView(top);
        mid.addView(ui.text(sub, 10.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
        r.addView(mid, ui.weight(1));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    private LinearLayout choiceCard(String title, String sub, boolean on, boolean danger, View.OnClickListener click) {
        LinearLayout box = ui.column();
        int bg = on ? (danger ? 0xFFFFF5F5 : 0xFFF2F6FF) : Color.TRANSPARENT;
        int stroke = on ? (danger ? 0xFFD5484F : ui.col(M3.PRIMARY)) : ui.col(M3.OUTLINE_VARIANT);
        box.setBackground(ui.roundStroke(bg, 11f, stroke, 1.4f));
        int p = ui.dp(10);
        box.setPadding(p, p, p, p);
        box.setClickable(true);
        box.setOnClickListener(click);

        LinearLayout tRow = ui.row();
        tRow.setGravity(Gravity.CENTER_VERTICAL);
        // 单选圈：外圈 16dp 细描边 + 内点 8dp 实心
        android.widget.FrameLayout ringWrap = new android.widget.FrameLayout(this);
        View ring = new View(this);
        ring.setBackground(ui.roundStroke(Color.TRANSPARENT, 999f,
                on ? (danger ? 0xFFD5484F : ui.col(M3.PRIMARY)) : ui.col(M3.OUTLINE), 1.5f));
        android.widget.FrameLayout.LayoutParams rolp = new android.widget.FrameLayout.LayoutParams(ui.dp(16), ui.dp(16));
        ringWrap.addView(ring, rolp);
        View innerDot = new View(this);
        innerDot.setBackground(ui.round(danger ? 0xFFD5484F : ui.col(M3.PRIMARY), 999f));
        android.widget.FrameLayout.LayoutParams idlp = new android.widget.FrameLayout.LayoutParams(ui.dp(8), ui.dp(8));
        idlp.gravity = Gravity.CENTER;
        ringWrap.addView(innerDot, idlp);
        innerDot.setVisibility(on ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
        rlp.rightMargin = ui.dp(8);
        tRow.addView(ringWrap, rlp);
        tRow.addView(ui.textColor(title, 12.5f, danger && on ? 0xFFD5484F : ui.col(M3.ON_SURFACE), true), ui.weight(1));
        box.addView(tRow);

        TextView s = ui.text(sub, 11, M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams slp = ui.wrap();
        slp.leftMargin = ui.dp(23);
        slp.topMargin = ui.dp(3);
        box.addView(s, slp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(6);
        box.setLayoutParams(lp);
        return box;
    }

    private void updateHistorySummary() {
        if (histBtnTv == null || histBtnBox == null) return;
        long est = (selUsageHist ? usageClean : 0) + (selMaskHist ? maskClean : 0);
        boolean hasSel = selUsageHist || selMaskHist;
        boolean valid = keepDays > 0 && hasSel;
        if (keepDays <= 0) {
            histBtnTv.setText(L("当前设为「不清」，请选择保留天数", "Keep all is selected — choose retention days"));
        } else if (!hasSel) {
            histBtnTv.setText(L("请勾选要清理的用量或脱敏记录", "Tick usage or masking records to clean"));
        } else if (est <= 0) {
            histBtnTv.setText(L("所选范围没有更早的记录可清理（0 B）", "No older records to clean (0 B)"));
        } else if (histBackup) {
            histBtnTv.setText(L("备份并清理（预计释放 ", "Back up & clean (frees ") + CacheCleaner.human(est) + (I18n.isEnglish() ? ")" : "）"));
        } else {
            histBtnTv.setText(L("直接清理勾选的历史记录（", "Delete directly (") + CacheCleaner.human(est) + L("，不可恢复）", ", irreversible)"));
        }
        boolean can = valid && est > 0 && !cleaning;
        histBtnBox.setEnabled(can);
        histBtnBox.setAlpha(can ? 1f : 0.5f);

        if (histDirectBtnTv != null && histDirectBtnBox != null) {
            long all = (selUsageHist ? usageTotal : 0) + (selMaskHist ? maskTotal : 0);
            if (!hasSel) {
                histDirectBtnTv.setText(L("直接清理全部历史记录（请先勾选类别）", "Delete all history (tick a type first)"));
            } else if (all <= 0) {
                histDirectBtnTv.setText(L("直接清理全部历史记录（没有可清理的记录）", "Delete all history (no records)"));
            } else {
                histDirectBtnTv.setText(L("直接清理全部历史记录（", "Delete all history (")
                        + CacheCleaner.human(all) + L("，不按所选时间，5 秒倒计时）", ", ignores retention, 5s countdown)"));
            }
            boolean canAll = hasSel && all > 0 && !cleaning;
            histDirectBtnBox.setEnabled(canAll);
            histDirectBtnBox.setAlpha(canAll ? 1f : 0.5f);
        }
    }

    /** 直接清理：不按「只保留最近」的所选时间，按当前勾选类别清掉全部历史记录。 */
    private void onHistoryDirectAllClicked() {
        if (!selUsageHist && !selMaskHist) {
            I18n.toast(this, L("请先勾选要清理的类别", "Tick a record type first"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        long all = (selUsageHist ? usageTotal : 0) + (selMaskHist ? maskTotal : 0);
        if (all <= 0) {
            I18n.toast(this, L("没有可清理的历史记录", "No history to clean"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        showHistoryDirectAllSheet(all);
    }

    private void onHistoryCleanClicked() {
        long est = (selUsageHist ? usageClean : 0) + (selMaskHist ? maskClean : 0);
        if (keepDays <= 0 || (!selUsageHist && !selMaskHist) || est <= 0) {
            updateHistorySummary();
            return;
        }
        showHistoryConfirmSheet(est);
    }

    // ==================================================================
    // 底部圆角弹层（替代全部系统 AlertDialog）
    // ==================================================================

    private void showCustomIntervalSheet() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        int cur = CacheCleaner.intervalDays(this) > 0 ? CacheCleaner.intervalDays(this) : sp().getInt(K_LAST_INTERVAL, 7);
        input.setText(String.valueOf(cur));
        input.setSelection(input.getText().length());
        input.setTextColor(ui.col(M3.ON_SURFACE));
        input.setTextSize(18);
        input.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        input.setBackground(ui.roundStroke(ui.polishedCardFill(), 12f, ui.col(M3.PRIMARY), 1.4f));
        input.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));

        SheetPanel.show(this, ui, L("自定义自动清理间隔", "Custom auto-cleanup interval"),
                L("每隔多少天，在网关启动时自动清理一轮可再生缓存（范围 1–90 天）",
                        "How often to clean re-downloadable cache on gateway start (1–90 days)"),
                (list, dlg) -> {
                    LinearLayout wrap = ui.column();
                    TextView lab = ui.text(L("清理间隔（天）", "Interval (days)"), 12, M3.ON_SURFACE_VARIANT, true);
                    wrap.addView(lab, ui.matchWrap(6));
                    wrap.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    list.addView(wrap);
                    list.addView(sheetButtons(L("取消", "Cancel"), L("保存", "Save"), false, dlg, () -> {
                        try {
                            int v = Integer.parseInt(input.getText().toString().trim());
                            v = Math.max(1, Math.min(90, v));
                            sp().edit().putInt(K_LAST_INTERVAL, v).apply();
                            CacheCleaner.setIntervalDays(this, v);
                        } catch (Exception ignored) {
                        }
                        refreshAllKeepPosition();
                    }));
                });
    }

    private void showHistoryConfirmSheet(long est) {
        final boolean doBackup = histBackup;
        final int days = keepDays;
        final boolean u = selUsageHist, m = selMaskHist;
        final long uEst = u ? usageClean : 0;
        final long mEst = m ? maskClean : 0;

        SheetPanel.show(this, ui,
                doBackup ? L("备份并清理历史记录", "Back up & clean history")
                        : L("直接清理历史记录（不备份）", "Delete history (no backup)"),
                L("保留最近 ", "Keep the last ") + days + L(" 天 · ", " days · ")
                        + (doBackup ? L("先备份再删除", "back up before deleting") : L("不备份，永久删除", "no backup, permanent delete")),
                (list, dlg) -> {
                    // 明细卡
                    LinearLayout info = innerCard();
                    info.addView(kvRow(L("预计释放空间", "Space to free"), "≈ " + CacheCleaner.human(est), M3.ON_TERTIARY_CONTAINER));
                    if (u) {
                        info.addView(kvRow(L("用量记录（" + days + " 天前）", "Usage (" + days + "d ago)"), CacheCleaner.human(uEst)));
                        info.addView(ui.text(L("执行时会先停止网关，清理后自动重启（约几秒）", "Stops gateway first and restarts it after cleaning"),
                                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
                    }
                    if (m) {
                        info.addView(kvRow(L("脱敏记录（" + days + " 天前）", "Masking (" + days + "d ago)"), CacheCleaner.human(mEst)));
                        info.addView(ui.text(L("删除后直接生效，不需要重启网关", "Effective immediately, no gateway restart needed"),
                                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
                    }
                    list.addView(info, cardInSheetLp());

                    if (doBackup) {
                        list.addView(plainTipBox(L("备份位置：", "Backup folder: ") +
                                L("优先存到 Download/magpie-backup；若系统限制写入公共目录，自动改存到 App 专属目录 Android/data/com.magpie.android/files/Download/magpie-backup（免存储权限），清理完成后提示具体路径。备份成功才会删除原文件。",
                                        "Tries Download/magpie-backup first; if the system blocks public folders it falls back to Android/data/com.magpie.android/files/Download/magpie-backup (no permission needed) and tells you the path after. Originals are deleted only after backup succeeds."), false));
                    } else {
                        list.addView(plainTipBox(L("⚠ 本次不创建备份，删除后无法找回。请确认你不需要这些历史统计。",
                                "No backup will be created. Deleted records cannot be recovered. Confirm you no longer need them."), true));
                    }

                    if (doBackup) {
                        list.addView(sheetButtons(L("取消", "Cancel"), L("备份并清理", "Back up & clean"), false, dlg, () ->
                                runHistoryClean(u, m, days, true)), cardInSheetLp(12));
                    } else {
                        list.addView(sheetCountdownButtons(dlg, () -> runHistoryClean(u, m, days, false)), cardInSheetLp(12));
                    }
                });
    }

    /** 不按保留天数、按勾选类别清掉全部历史记录的 5 秒倒计时确认弹层。 */
    private void showHistoryDirectAllSheet(final long est) {
        final boolean u = selUsageHist, m = selMaskHist;
        final long uEst = u ? usageTotal : 0;
        final long mEst = m ? maskTotal : 0;

        SheetPanel.show(this, ui,
                L("直接清理全部历史记录（不按所选时间）", "Delete all history (ignores retention)"),
                L("不备份 · 永久删除 · 5 秒倒计时确认", "No backup · permanent delete · 5-second countdown"),
                (list, dlg) -> {
                    LinearLayout info = innerCard();
                    info.addView(kvRow(L("预计释放空间", "Space to free"), "≈ " + CacheCleaner.human(est), M3.ON_TERTIARY_CONTAINER));
                    if (u) {
                        info.addView(kvRow(L("用量记录（全部日期）", "Usage (all dates)"), CacheCleaner.human(uEst)));
                        info.addView(ui.text(L("执行时会先停止网关，清理后自动重启（约几秒）", "Stops gateway first and restarts it after cleaning"),
                                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
                    }
                    if (m) {
                        info.addView(kvRow(L("脱敏记录（全部日期）", "Masking (all dates)"), CacheCleaner.human(mEst)));
                        info.addView(ui.text(L("删除后直接生效，不需要重启网关", "Effective immediately, no gateway restart needed"),
                                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
                    }
                    list.addView(info, cardInSheetLp());

                    list.addView(plainTipBox(L("⚠ 本次不创建备份，将删除所选类别的全部历史记录（不只是所选天数之前的）。删除后无法找回。",
                            "No backup will be created. ALL history in the ticked types will be deleted (not just older than retention). Cannot be recovered."), true));
                    list.addView(sheetCountdownButtons(dlg, () -> runHistoryCleanAll(u, m)), cardInSheetLp(12));
                });
    }

    /** 底部弹层 5 秒倒计时确认：取消始终可点；确认按钮倒数到 0 才可点。 */
    private LinearLayout sheetCountdownButtons(final Dialog dlg, final Runnable onConfirmed) {
        final LinearLayout btnRow = ui.row();
        final TextView cancel = sheetHalfBtn(L("取消", "Cancel"), false);
        cancel.setOnClickListener(v -> dlg.dismiss());
        btnRow.addView(cancel, halfLp(false));

        final TextView confirm = sheetHalfBtn("", true);
        confirm.setEnabled(false);
        btnRow.addView(confirm, halfLp(true));

        final Handler h = new Handler(Looper.getMainLooper());
        final int[] left = {5};
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!dlg.isShowing()) return;
                if (left[0] > 0) {
                    confirm.setText(L("等待确认（" + left[0] + "s）", "Please wait (" + left[0] + "s)"));
                    confirm.setEnabled(false);
                    confirm.setBackground(ui.round(0xFFF3C9CB, 12f));
                    confirm.setTextColor(0xFF9E2A30);
                    left[0]--;
                    h.postDelayed(this, 1000);
                } else {
                    confirm.setText(L("确认永久删除", "Confirm permanent delete"));
                    confirm.setEnabled(true);
                    confirm.setBackground(ui.round(ui.col(M3.ERROR), 12f));
                    confirm.setTextColor(ui.col(M3.ON_ERROR));
                }
            }
        };
        // Body is built before Dialog.show(); the first sync tick would see !isShowing().
        dlg.setOnShowListener(d -> tick.run());
        confirm.setOnClickListener(v -> {
            if (!confirm.isEnabled()) return;
            h.removeCallbacks(tick);
            dlg.dismiss();
            onConfirmed.run();
        });
        dlg.setOnDismissListener(d -> h.removeCallbacks(tick));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(4);
        btnRow.setLayoutParams(lp);
        return btnRow;
    }

    private void runHistoryCleanAll(boolean u, boolean m) {
        List<CacheCleaner.Target> ht = CacheCleaner.historyTargets(this, 0, u, m);
        if (ht.isEmpty()) {
            I18n.toast(this, L("没有可清理的记录", "No records to clean"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        cleaning = true;
        updateSummaryViews();
        CacheCleaner.runCleanAsync(this, ht, false, summary -> {
            cleaning = false;
            scanAndRender();
        });
    }

    private void runHistoryClean(boolean u, boolean m, int days, boolean backup) {
        List<CacheCleaner.Target> ht = CacheCleaner.historyTargets(this, days, u, m);
        if (ht.isEmpty()) {
            I18n.toast(this, L("没有可清理的记录", "No records to clean"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        cleaning = true;
        updateSummaryViews();
        CacheCleaner.runCleanAsync(this, ht, backup, summary -> {
            cleaning = false;
            scanAndRender();
        });
    }

    private void onHeroClean() {
        List<CacheCleaner.Target> picked = new ArrayList<>();
        for (CacheCleaner.Target t : items) if (t.kind == 0 && t.autoClean && t.size >= 0) picked.add(t);
        if (picked.isEmpty()) {
            I18n.toast(this, L("当前没有需要清理的自动类缓存", "No automatic cache to clean"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        showCacheConfirmSheet(picked, L("一键安全清理", "Safe cleanup"),
                L("只清可再生的自动类缓存，不动账号、配置、历史记录，不需要重启网关。", "Only re-downloadable auto-class cache. Accounts, config and history are untouched; no gateway restart."));
    }

    private void onCleanSelectedCache() {
        List<CacheCleaner.Target> picked = new ArrayList<>();
        for (CacheCleaner.Target t : items) if (t.kind == 0 && t.selected && t.size >= 0) picked.add(t);
        if (picked.isEmpty()) {
            I18n.toast(this, L("先勾选要清理的缓存项", "Tick at least one cache item first"), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        showCacheConfirmSheet(picked, L("清理勾选的缓存", "Clean selected cache"),
                L("这些都是可再生文件，删后会在用到时自动重新下载或重建，不重启网关。", "All selected files are re-downloadable/rebuildable; no gateway restart."));
    }

    private void showCacheConfirmSheet(List<CacheCleaner.Target> picked, String title, String note) {
        long sum = 0;
        for (CacheCleaner.Target t : picked) sum += Math.max(0, t.size);
        final long fsum = sum;
        SheetPanel.show(this, ui, title,
                L("勾选了 ", "Selected ") + picked.size() + L(" 项缓存，预计释放 ", " cache items, frees about ") + CacheCleaner.human(sum),
                (list, dlg) -> {
                    LinearLayout box = innerCard();
                    int limit = Math.min(picked.size(), 8);
                    for (int i = 0; i < limit; i++) {
                        CacheCleaner.Target t = picked.get(i);
                        box.addView(kvRow(t.label, CacheCleaner.human(t.size)));
                    }
                    if (picked.size() > limit) {
                        box.addView(ui.text(L("… 另外还有 ", "… and ") + (picked.size() - limit) + L(" 项", " more items"),
                                11.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(4));
                    }
                    list.addView(box, cardInSheetLp());
                    list.addView(plainTipBox(note, false));

                    LinearLayout row = sheetButtons(L("取消", "Cancel"), L("清理（释放 ", "Clean (free ") + CacheCleaner.human(fsum) + (I18n.isEnglish() ? ")" : "）"), false, dlg, () -> {
                        cleaning = true;
                        updateSummaryViews();
                        CacheCleaner.runCleanAsync(this, picked, true, summary -> {
                            cleaning = false;
                            scanAndRender();
                        });
                    });
                    list.addView(row, cardInSheetLp(12));
                });
    }

    private void confirmDeleteBak(long size) {
        SheetPanel.show(this, ui, L("删除上一版内核备份？", "Delete previous kernel backup?"),
                "magpie.bak · " + CacheCleaner.human(size),
                (list, dlg) -> {
                    list.addView(plainTipBox(L("当前正在运行的内核不受影响，但以后不支持回退到上一版内核。",
                            "The currently running kernel is unaffected, but rollback to the previous kernel won't be possible."), true));
                    list.addView(sheetButtons(L("取消", "Cancel"), L("删除", "Delete"), true, dlg, () -> new Thread(() -> {
                        File bak = new File(GatewayService.rootDir(this), "magpie.bak");
                        CacheCleaner.delete(bak);
                        runOnUiThread(() -> {
                            I18n.toast(this, L("已删除内核备份", "Kernel backup deleted"), android.widget.Toast.LENGTH_SHORT).show();
                            scanAndRender();
                        });
                    }, "storage-del-bak").start()), cardInSheetLp(12));
                });
    }

    private void confirmDeleteTree(List<CacheCleaner.SNode> sel, long total) {
        SheetPanel.show(this, ui, L("删除选中的内容", "Delete selected items"),
                sel.size() + L(" 项 · 共约 ", " items · about ") + CacheCleaner.human(total),
                (list, dlg) -> {
                    list.addView(plainTipBox(L("此操作不可恢复（受保护的账号配置文件已禁止勾选，不在其中）。",
                            "Cannot be undone (protected account config files cannot be selected)."), true));
                    list.addView(sheetButtons(L("取消", "Cancel"), L("删除", "Delete"), true, dlg, () -> new Thread(() -> {
                        long freed = 0;
                        int n = 0;
                        for (CacheCleaner.SNode node : sel) {
                            freed += CacheCleaner.deleteNode(node.file);
                            n++;
                        }
                        final long ff = freed;
                        final int fn = n;
                        runOnUiThread(() -> {
                            I18n.toast(this, L("已删除 ", "Deleted ") + fn + L(" 项，释放 ", " items, freed ")
                                    + CacheCleaner.human(ff), android.widget.Toast.LENGTH_LONG).show();
                            treeNodes = null;
                            treeScanning = false;
                            scanAndRender();
                        });
                    }, "storage-tree-del").start()), cardInSheetLp(12));
                });
    }

    // ==================================================================
    // 内核 & 目录树
    // ==================================================================

    private LinearLayout buildKernelCard() {
        LinearLayout c = card();
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.text(L("内核与运行环境", "Kernel & runtime"), 14.5f, M3.ON_SURFACE, true), ui.weight(1));
        TextView tag = ui.textColor(L("核心程序，不自动清", "Core, not auto-cleaned"), 10.5f, 0xFF7444D8, true);
        tag.setBackground(ui.round(0xFFF3EDFF, 6f));
        tag.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        head.addView(tag);
        c.addView(head);

        LinearLayout hero = ui.row();
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setBackground(ui.round(0xFFF5F2FF, 11f));
        hero.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        TextView kIcon = ui.textColor(L("核", "K"), 14, Color.WHITE, true);
        kIcon.setGravity(Gravity.CENTER);
        kIcon.setBackground(ui.round(0xFF8B5CF6, 10f));
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34));
        klp.rightMargin = ui.dp(10);
        kIcon.setLayoutParams(klp);
        hero.addView(kIcon);
        LinearLayout heroText = ui.column();
        heroText.addView(ui.text(L("「内核」是什么？", "What is the 'kernel'?"), 12.5f, M3.ON_SURFACE, true));
        heroText.addView(ui.text(L("Magpie 的核心程序（跑网关、模型路由、供应商与插件的本体），与 App 外壳分开更新。它是运行必需的程序，不是缓存，不能删。",
                "Magpie's core program (gateway, model routing, providers & plugins), updated separately from the app shell. Required to run — not cache, cannot be deleted."),
                11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(2));
        hero.addView(heroText, ui.weight(1));
        c.addView(hero, ui.matchWrap(8));

        String ver = kernelVer.isEmpty() ? L("未读到（网关未启动）", "Not read (gateway off)") : kernelVer;
        c.addView(kvRow(L("当前内核版本", "Current kernel version"), ver));
        String kSize = CacheCleaner.human(kernelBinBytes) + (kernelInApk ? L("（内置于安装包）", " (in APK)") : "");
        c.addView(kvRow(L("内核主程序（正在使用）", "Kernel binary (active)"), kSize));
        String bunS = bunCur.isEmpty() ? L("未安装", "Not installed") : ("v" + bunCur);
        c.addView(kvRow(L("Bun 插件运行库（当前版本）", "Bun runtime (current)"), CacheCleaner.human(bunCurBytes) + " · " + bunS));

        if (bakBytes > 0) {
            View div = new View(this);
            div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
            dlp.topMargin = ui.dp(8);
            c.addView(div, dlp);

            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout mid = ui.column();
            mid.addView(ui.text(L("上一版内核备份（magpie.bak）", "Previous kernel backup (magpie.bak)"), 12.5f, M3.ON_SURFACE, true));
            mid.addView(ui.text(L("更新内核时自动留的上一版。确认当前版本稳定可删，删后不支持回退到上一版（不影响当前运行）。",
                    "Saved during kernel updates. Safe to delete once stable; rollback won't be available."),
                    10.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(3));
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            mlp.rightMargin = ui.dp(8);
            row.addView(mid, mlp);

            LinearLayout right = ui.column();
            TextView sz = ui.text(CacheCleaner.human(bakBytes), 12, M3.ON_SURFACE, true);
            sz.setGravity(Gravity.RIGHT);
            right.addView(sz);
            TextView del = ui.text(L("删除 ›", "Delete ›"), 11.5f, M3.PRIMARY, true);
            del.setPadding(0, ui.dp(4), 0, 0);
            del.setGravity(Gravity.RIGHT);
            del.setOnClickListener(v -> confirmDeleteBak(bakBytes));
            right.addView(del);
            row.addView(right);
            LinearLayout.LayoutParams rlp = ui.wrap();
            rlp.topMargin = ui.dp(8);
            row.setLayoutParams(rlp);
            c.addView(row);
        }
        return c;
    }

    private LinearLayout buildTreeCard() {
        LinearLayout c = card();
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = ui.column();
        left.addView(ui.text(L("存储明细（按文件夹）", "Storage breakdown (folders)"), 13.5f, M3.ON_SURFACE, true));
        left.addView(ui.text(L("高级选项：展开看每个目录占用并手动删除（账号配置强制保护不可删）",
                "Advanced: inspect folder sizes and delete manually (account config is protected)"),
                10.5f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(3));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = ui.dp(8);
        head.addView(left, llp);
        TextView arrow = ui.text(treeExpanded ? L("收起 ‹", "Hide ‹") : L("展开 ›", "Expand ›"), 12, M3.PRIMARY, true);
        head.addView(arrow);
        c.addView(head);
        head.setClickable(true);
        head.setOnClickListener(v -> { treeExpanded = !treeExpanded; refreshAllKeepPosition(); });

        if (treeExpanded) {
            LinearLayout box = ui.column();
            box.setPadding(0, ui.dp(10), 0, 0);
            c.addView(box);
            LinearLayout treeRowsBox = ui.column();
            box.addView(treeRowsBox);
            LinearLayout delBox = primaryBtn("", M3.PRIMARY, null);
            TextView delTv = (TextView) delBox.getChildAt(0);
            delBox.setVisibility(View.GONE);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
            blp.topMargin = ui.dp(8);
            box.addView(delBox, blp);

            final Runnable[] render = new Runnable[1];
            render[0] = () -> {
                treeRowsBox.removeAllViews();
                CacheCleaner.renderStorageRows(this, ui, treeRowsBox, treeNodes, 0, render[0]);
                List<CacheCleaner.SNode> sel = new ArrayList<>();
                boolean[] bak = {false};
                CacheCleaner.collectSelected(treeNodes, sel, false, bak);
                long total = 0;
                for (CacheCleaner.SNode n : sel) total += n.size;
                delBox.setVisibility(View.VISIBLE);
                delTv.setText(L("删除选中（", "Delete selected (") + sel.size() + L(" 项，共 ", " items, ") + CacheCleaner.human(total) + "）");
                delBox.setAlpha(sel.isEmpty() ? 0.45f : 1f);
                delBox.setOnClickListener(v -> {
                    List<CacheCleaner.SNode> s2 = new ArrayList<>();
                    boolean[] b2 = {false};
                    CacheCleaner.collectSelected(treeNodes, s2, false, b2);
                    if (s2.isEmpty()) {
                        I18n.toast(this, L("先勾选要删除的目录或文件", "Select items first"), android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    long t2 = 0;
                    for (CacheCleaner.SNode n : s2) t2 += n.size;
                    confirmDeleteTree(s2, t2);
                });
            };
            if (treeNodes == null) {
                treeRowsBox.addView(ui.text(L("正在扫描目录大小…", "Scanning folder sizes…"), 12, M3.ON_SURFACE_VARIANT, false));
                if (!treeScanning) {
                    treeScanning = true;
                    new Thread(() -> {
                        List<CacheCleaner.SNode> t = CacheCleaner.buildStorageTree(this, new HashMap<>());
                        runOnUiThread(() -> {
                            treeNodes = t;
                            treeScanning = false;
                            if (treeExpanded && box.getParent() != null) render[0].run();
                        });
                    }, "storage-tree-scan").start();
                }
            } else {
                render[0].run();
            }
        }
        return c;
    }

    /** 保留天数变了：重新扫描（更新「本次预计归档」等数据）并保持滚动位置。 */
    private void rescanKeepPosition() {
        View sc = (View) content.getParent();
        pendingScrollY = sc instanceof ScrollView ? ((ScrollView) sc).getScrollY() : -1;
        scanAndRender();
    }

    private void refreshAllKeepPosition() {
        View sc = (View) content.getParent();
        int y = sc != null ? ((ScrollView) sc).getScrollY() : 0;
        renderAll();
        content.post(() -> {
            if (content.getParent() instanceof ScrollView) {
                ((ScrollView) content.getParent()).scrollTo(0, y);
            }
        });
    }

    // ==================================================================
    // 小部件辅助
    // ==================================================================

    private LinearLayout card() {
        LinearLayout c = ui.column();
        c.setBackground(ui.round(ui.polishedCardFill(), 16f));
        int p = ui.dp(14);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ui.dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout innerCard() {
        LinearLayout c = ui.column();
        c.setBackground(ui.round(ui.polishedCardFill(), 12f));
        int p = ui.dp(12);
        c.setPadding(p, p, p, p);
        return c;
    }

    private LinearLayout.LayoutParams cardInSheetLp() {
        return cardInSheetLp(0);
    }

    private LinearLayout.LayoutParams cardInSheetLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(topDp);
        return lp;
    }

    private LinearLayout plainTipBox(String text, boolean danger) {
        LinearLayout box = ui.column();
        box.setBackground(danger ? ui.round(0xFFFFF2F2, 12f) : ui.round(ui.col(M3.PRIMARY_CONTAINER), 12f));
        int p = ui.dp(10);
        box.setPadding(p, p, p, p);
        box.addView(ui.textColor(text, 11.5f, danger ? 0xFFB23239 : ui.col(M3.ON_PRIMARY_CONTAINER), false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(10);
        box.setLayoutParams(lp);
        return box;
    }

    private TextView sheetHalfBtn(String text, boolean primary) {
        TextView t = ui.text(text, 13.5f, primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        t.setSingleLine(true);
        t.setBackground(ui.round(ui.col(primary ? M3.PRIMARY : M3.SURFACE_CONTAINER_HIGH), 12f));
        t.setClickable(true);
        t.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        t.setLayoutParams(lp);
        // 包进 LinearLayout 返回不方便，这里返回 TextView 的包装用重载
        return t;
    }

    private LinearLayout.LayoutParams halfLp(boolean isSecond) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        if (isSecond) lp.leftMargin = ui.dp(10);
        return lp;
    }

    /** 底部弹层标准双按钮行：返回 LinearLayout，内部左右两个 44dp 胶囊按钮。 */
    private LinearLayout sheetButtons(String cancelText, String okText, boolean danger,
                                      final Dialog dlg, final Runnable onOk) {
        LinearLayout row = ui.row();
        TextView cancel = sheetHalfBtn(cancelText, false);
        cancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(cancel, halfLp(false));

        TextView ok = sheetHalfBtn(okText, true);
        if (danger) {
            ok.setBackground(ui.round(ui.col(M3.ERROR), 12f));
            ok.setTextColor(ui.col(M3.ON_ERROR));
        }
        ok.setOnClickListener(v -> {
            dlg.dismiss();
            if (onOk != null) onOk.run();
        });
        row.addView(ok, halfLp(true));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = ui.dp(4);
        row.setLayoutParams(rlp);
        return row;
    }

    private LinearLayout kvRow(String k, String v) {
        return kvRow(k, v, 0);
    }

    private LinearLayout kvRow(String k, String v, int valRole) {
        LinearLayout r = ui.row();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(ui.text(k, 12, M3.ON_SURFACE_VARIANT, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(valRole != 0 ? ui.text(v, 12.5f, valRole, true) : ui.text(v, 12.5f, M3.ON_SURFACE, true));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = ui.dp(5);
        r.setLayoutParams(rlp);
        return r;
    }

    private LinearLayout noteBox(String[][] rows) {
        LinearLayout box = ui.column();
        box.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 10f));
        int p = ui.dp(10);
        box.setPadding(p, p, p, p);
        for (int i = 0; i < rows.length; i++) {
            String[] r = rows[i];
            LinearLayout line = ui.row();
            int col;
            switch (r[1]) {
                case "ok": col = 0xFF16855A; break;
                case "no": col = 0xFFD5484F; break;
                case "warn": col = 0xFFD98A00; break;
                default: col = 0xFF2F66F5; break;
            }
            TextView tag = ui.textColor(r[0], 11.5f, col, true);
            tag.setMinWidth(ui.dp(50));
            line.addView(tag);
            TextView body = ui.text(r[2], 11.5f, M3.ON_SURFACE_VARIANT, false);
            body.setLineSpacing(ui.dp(2), 1f);
            line.addView(body, ui.weight(1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = ui.dp(5);
            box.addView(line, lp);
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = ui.dp(9);
        box.setLayoutParams(blp);
        return box;
    }

    private TextView segPill(String text, boolean on) {
        TextView seg = ui.text(text, 11.5f, on ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT, true);
        seg.setGravity(Gravity.CENTER);
        seg.setBackground(on ? ui.round(ui.col(M3.PRIMARY), 999f)
                : ui.roundStroke(Color.TRANSPARENT, 999f, ui.col(M3.OUTLINE_VARIANT), 1f));
        return seg;
    }

    private LinearLayout.LayoutParams segLp(int idx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ui.dp(30), 1f);
        if (idx > 0) lp.leftMargin = ui.dp(6);
        return lp;
    }

    private LinearLayout primaryBtn(String text, int role, View.OnClickListener click) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.round(ui.col(role), 11f));
        b.setClickable(true);
        b.setFocusable(true);
        TextView t = ui.text(text, 13.5f, role == M3.ERROR ? M3.ON_ERROR : (role == M3.PRIMARY ? M3.ON_PRIMARY : M3.ON_SURFACE), true);
        t.setSingleLine(true);
        b.addView(t);
        Motion.press(b);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private LinearLayout dangerOutlineBtn(String text, View.OnClickListener click) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.roundStroke(0xFFFFF2F2, 10f, ui.col(M3.ERROR), 1.2f));
        b.setClickable(true);
        b.setFocusable(true);
        TextView t = ui.textColor(text, 12.5f, ui.col(M3.ERROR), true);
        t.setSingleLine(true);
        b.addView(t);
        Motion.press(b, 0.985f, false);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private LinearLayout outlineBtn(String text, View.OnClickListener click) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 10f));
        b.setClickable(true);
        b.setFocusable(true);
        TextView t = ui.text(text, 12.5f, M3.ON_PRIMARY_CONTAINER, true);
        b.addView(t);
        Motion.press(b, 0.985f, false);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams btnLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        lp.topMargin = ui.dp(topDp);
        return lp;
    }
}
