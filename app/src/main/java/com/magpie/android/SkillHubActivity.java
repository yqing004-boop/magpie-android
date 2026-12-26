package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * SKILL技能：原生技能页。
 * <ul>
 *   <li>浏览 magpie 技能商店（内核 /api/library/market/skills），一键安装；</li>
 *   <li>查看已安装技能（内核 /api/library 的 skills 列表）；</li>
 *   <li>GitHub 链接导入：粘贴链接自动调用内核 probe 识别所有 SKILL.md 候选，勾选后安装；</li>
 *   <li>本地导入：选 zip 压缩包（解压到缓存后 probe）或 SAF 文件夹（拷贝到缓存后 probe）。</li>
 * </ul>
 */
public class SkillHubActivity extends Activity {

    private Ui ui;
    private boolean dark;

    private int tab = 0; // 0=商店, 1=已安装
    private TextView tabStore, tabInstalled;
    private EditText searchIn;
    private ScrollView scroll;
    private LinearLayout listBox;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable marketSearchTask = new Runnable() {
        @Override
        public void run() {
            String q = searchIn == null ? "" : searchIn.getText().toString().trim();
            loadMarket(q);
        }
    };

    private final List<Mkt> marketItems = new ArrayList<>();
    private int marketShown = 30;
    private boolean marketLoading;
    private String marketError = "";
    private int mktGen = 0;
    private String marketQueryApplied = null;

    private final List<Inst> installedItems = new ArrayList<>();
    private final Set<String> installedNames = new HashSet<>();
    private boolean installedLoading = false;
    private String installedError = "";
    private final List<String> defaultSkillAgents = new ArrayList<>();

    private static final int REQ_PICK_ZIP = 6101;
    private static final int REQ_PICK_DIR = 6102;

    private static final class Mkt {
        String id = "", source = "", skillId = "", name = "", desc = "", have = "";
        boolean official, featured;
    }

    private static final class Inst {
        String name = "", desc = "", source = "", kind = "", repo = "";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        dark = M3.dark(this);

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.pageBg());
        root.setPadding(ui.dp(14), Ui.statusBarHeight(this) + ui.dp(8), ui.dp(14),
                MainActivity.barHeightOf(this, "navigation_bar_height") + ui.dp(16));

        // ---- 标题栏 ----
        LinearLayout topBar = ui.row();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout backBox = ui.row();
        backBox.setGravity(Gravity.CENTER);
        backBox.setClickable(true);
        ImageView backIc = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 22);
        backIc.setRotation(180f);
        backBox.addView(backIc, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        backBox.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams bblp = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(40));
        topBar.addView(backBox, bblp);

        TextView title = ui.text("SKILL技能", 19f, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        topBar.addView(title, tlp);

        TextView refresh = ui.text("刷新", 13.5f, M3.PRIMARY, true);
        refresh.setPadding(ui.dp(10), ui.dp(8), ui.dp(6), ui.dp(8));
        refresh.setClickable(true);
        refresh.setOnClickListener(v -> refreshCurrent());
        topBar.addView(refresh);
        root.addView(topBar);

        // ---- 顶部分段切换 ----
        LinearLayout seg = ui.row();
        seg.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        seg.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f));
        tabStore = ui.text("技能商店", 13.5f, M3.PRIMARY, true);
        tabStore.setGravity(Gravity.CENTER);
        tabStore.setBackground(ui.round(ui.col(M3.SURFACE), 11f));
        tabStore.setOnClickListener(v -> switchTab(0));
        seg.addView(tabStore, new LinearLayout.LayoutParams(0, ui.dp(38), 1f));

        tabInstalled = ui.text("已安装", 13.5f, M3.ON_SURFACE_VARIANT, false);
        tabInstalled.setGravity(Gravity.CENTER);
        tabInstalled.setOnClickListener(v -> switchTab(1));
        LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(0, ui.dp(38), 1f);
        tslp.leftMargin = ui.dp(4);
        seg.addView(tabInstalled, tslp);

        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.topMargin = ui.dp(8);
        segLp.bottomMargin = ui.dp(10);
        root.addView(seg, segLp);

        // ---- 搜索框 ----
        searchIn = new EditText(this);
        searchIn.setSingleLine(true);
        searchIn.setInputType(InputType.TYPE_CLASS_TEXT);
        searchIn.setTextSize(13.5f);
        searchIn.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        searchIn.setTextColor(ui.col(M3.ON_SURFACE));
        searchIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        searchIn.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f));
        searchIn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        Drawable sIc = getResources().getDrawable(R.drawable.ic_search, null);
        if (sIc != null) {
            sIc.setBounds(0, 0, ui.dp(15), ui.dp(15));
            sIc.setTint(ui.col(M3.ON_SURFACE_VARIANT));
            searchIn.setCompoundDrawables(sIc, null, null, null);
            searchIn.setCompoundDrawablePadding(ui.dp(8));
        }
        searchIn.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (tab == 1) {
                    renderInstalledList();
                } else {
                    handler.removeCallbacks(marketSearchTask);
                    handler.postDelayed(marketSearchTask, 380);
                }
            }
        });
        LinearLayout.LayoutParams sinLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
        sinLp.bottomMargin = ui.dp(12);
        root.addView(searchIn, sinLp);

        // ---- 两个导入快捷卡 ----
        LinearLayout impRow = ui.row();
        impRow.addView(importCard("GitHub 链接", "粘贴仓库链接自动识别",
                R.drawable.ic_link, 0xFF4F46E5, 0xFFEEF0FF, v -> showGithubInputDialog()), impHalfLp(0));
        impRow.addView(importCard("本地导入", "选 zip 压缩包或文件夹",
                R.drawable.ic_folder, 0xFFC56A22, 0xFFFCEBD9, v -> showLocalImportChooser()), impHalfLp(1));
        LinearLayout.LayoutParams irlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        irlp.bottomMargin = ui.dp(12);
        impRow.setLayoutParams(irlp);
        root.addView(impRow);

        // ---- 列表区 ----
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        listBox = ui.column();
        scroll.addView(listBox, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        Ui.setupImmersiveActivity(this, ui);
        applyTabStyle();
        updateTabCounts();
        searchIn.setHint(tab == 0 ? "搜索技能（如 pdf、react、testing）" : "搜索已安装的技能");

        cleanupOldTempDirs();
        loadMarket("");
        loadInstalled(false);
    }

    private LinearLayout.LayoutParams impHalfLp(int idx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx == 1) {
            lp.leftMargin = ui.dp(10);
        }
        return lp;
    }

    private LinearLayout importCard(String title, String sub, int iconRes, int fgHex, int bgHex,
                                    View.OnClickListener click) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(ui.dp(12), ui.dp(12), ui.dp(10), ui.dp(12));
        c.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 16f,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        c.setClickable(true);
        c.setFocusable(true);
        Motion.press(c);

        LinearLayout ib = new LinearLayout(this);
        ib.setGravity(Gravity.CENTER);
        ib.setBackground(ui.round(dark ? ui.col(M3.SURFACE_CONTAINER_HIGH) : bgHex, 11f));
        ImageView ic = ui.icon(iconRes, M3.PRIMARY, 20);
        ic.setColorFilter(dark ? ui.col(M3.PRIMARY) : fgHex);
        ib.addView(ic, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38));
        iblp.rightMargin = ui.dp(10);
        c.addView(ib, iblp);

        LinearLayout tc = ui.column();
        TextView t = ui.text(title, 13.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        tc.addView(t);
        TextView s = ui.text(sub, 10.5f, M3.ON_SURFACE_VARIANT, false);
        s.setSingleLine(true);
        s.setLayoutParams(ui.matchWrap(2));
        tc.addView(s);
        c.addView(tc, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        c.setOnClickListener(click);
        return c;
    }

    private void switchTab(int t) {
        if (tab == t) {
            return;
        }
        tab = t;
        handler.removeCallbacks(marketSearchTask);
        searchIn.setHint(tab == 0 ? "搜索技能（如 pdf、react、testing）" : "搜索已安装的技能");
        applyTabStyle();
        refreshCurrent();
    }

    private void applyTabStyle() {
        if (tab == 0) {
            tabStore.setBackground(ui.round(ui.col(M3.SURFACE), 11f));
            tabStore.setTextColor(ui.col(M3.PRIMARY));
            tabStore.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
            tabInstalled.setBackground(null);
            tabInstalled.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            tabInstalled.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
        } else {
            tabStore.setBackground(null);
            tabStore.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            tabStore.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
            tabInstalled.setBackground(ui.round(ui.col(M3.SURFACE), 11f));
            tabInstalled.setTextColor(ui.col(M3.PRIMARY));
            tabInstalled.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
        }
    }

    private void refreshCurrent() {
        if (tab == 0) {
            String q = searchIn.getText().toString().trim();
            loadMarket(q);
        } else {
            loadInstalled(true);
        }
    }

    private void updateTabCounts() {
        tabStore.setText(marketItems.isEmpty() ? "技能商店" : "技能商店 · " + marketItems.size());
        tabInstalled.setText("已安装" + (installedItems.isEmpty() ? "" : " · " + installedItems.size()));
    }

    // ==================================================================
    // 技能商店加载与渲染
    // ==================================================================

    private void loadMarket(final String query) {
        final int gen = ++mktGen;
        marketLoading = true;
        marketError = "";
        if (tab == 0) {
            renderMarketList(true);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                String path = "/api/library/market/skills?q="
                        + Uri.encode(query == null ? "" : query);
                MagpieApi.Result r = MagpieApi.get(SkillHubActivity.this, path, 8000, 30000);
                final List<Mkt> out = new ArrayList<>();
                String err = null;
                if (r != null && r.ok()) {
                    JSONObject o = r.json();
                    JSONArray arr = o == null ? null : o.optJSONArray("items");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject j = arr.optJSONObject(i);
                            if (j == null) {
                                continue;
                            }
                            Mkt m = new Mkt();
                            m.id = j.optString("id", "");
                            m.source = j.optString("source", "");
                            m.skillId = j.optString("skillId", "");
                            m.name = j.optString("name", m.skillId);
                            m.desc = j.optString("description", "");
                            m.official = j.optBoolean("official", false);
                            m.featured = j.optBoolean("featured", false);
                            m.have = j.optString("have", "");
                            if (m.name.isEmpty() || m.source.isEmpty()) {
                                continue;
                            }
                            out.add(m);
                        }
                    }
                } else {
                    err = r == null ? "连不上核心" : r.why();
                }
                final String fErr = err;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != mktGen || isFinishing() || isDestroyed()) {
                            return;
                        }
                        marketLoading = false;
                        if (fErr != null) {
                            marketError = fErr;
                        } else {
                            marketError = "";
                            marketItems.clear();
                            marketItems.addAll(out);
                            marketQueryApplied = query;
                            for (Mkt m : marketItems) {
                                if (!m.have.isEmpty()) {
                                    installedNames.add(m.name);
                                }
                            }
                            marketShown = 30;
                            updateTabCounts();
                            describeMissing(out);
                        }
                        if (tab == 0) {
                            renderMarketList(true);
                        }
                    }
                });
            }
        }, "skillhub-market").start();
    }

    /** 补齐商店接口里没附带的描述（与网页版 market/about 一致）。 */
    private void describeMissing(final List<Mkt> items) {
        final List<Mkt> need = new ArrayList<>();
        for (Mkt m : items) {
            if (m.desc.isEmpty() && m.skillId != null && !m.skillId.isEmpty()) {
                need.add(m);
            }
            if (need.size() >= 30) {
                break;
            }
        }
        if (need.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONArray ids = new JSONArray();
                    for (Mkt m : need) {
                        ids.put(m.id);
                    }
                    JSONObject body = new JSONObject();
                    body.put("ids", ids);
                    MagpieApi.Result r = MagpieApi.post(SkillHubActivity.this,
                            "/api/library/market/about", body.toString(), 30000);
                    JSONObject map = r != null && r.ok() ? r.json() : null;
                    if (map != null) {
                        for (Mkt m : need) {
                            String d = map.optString(m.id, "");
                            if (!d.isEmpty()) {
                                m.desc = d;
                            }
                        }
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (tab == 0 && !isFinishing() && !isDestroyed()) {
                                    int y = scroll.getScrollY();
                                    renderMarketList(false);
                                    scroll.post(new Runnable() {
                                        @Override public void run() { scroll.scrollTo(0, y); }
                                    });
                                }
                            }
                        });
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "skillhub-about").start();
    }

    private void renderMarketList(boolean scrollTop) {
        if (tab != 0) {
            return;
        }
        listBox.removeAllViews();

        if (marketLoading && marketItems.isEmpty()) {
            addStatusCard("正在加载技能商店…");
            return;
        }
        if (!marketError.isEmpty() && marketItems.isEmpty()) {
            addErrorCard(marketError, new Runnable() {
                @Override public void run() { loadMarket(searchIn.getText().toString().trim()); }
            });
            return;
        }
        if (marketItems.isEmpty()) {
            addStatusCard("没有找到匹配的技能，换个关键词试试");
            return;
        }

        int end = Math.min(marketShown, marketItems.size());
        for (int i = 0; i < end; i++) {
            addMarketRow(marketItems.get(i));
        }

        if (marketItems.size() > marketShown) {
            final int remaining = marketItems.size() - marketShown;
            TextView more = ui.text("加载更多（剩余 " + remaining + " 条）", 13f, M3.PRIMARY, true);
            more.setGravity(Gravity.CENTER);
            more.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 14f, ui.col(M3.OUTLINE_VARIANT), 1f));
            more.setClickable(true);
            more.setOnClickListener(v -> {
                marketShown += 30;
                int y = scroll.getScrollY();
                renderMarketList(false);
                scroll.post(new Runnable() {
                    @Override public void run() { scroll.scrollTo(0, y); }
                });
            });
            listBox.addView(more, marginLp(10, 4, 10, 0, ui.dp(42)));
        }

        if (marketLoading) {
            TextView loadingHint = ui.text("正在搜索…", 11.5f, M3.ON_SURFACE_VARIANT, false);
            loadingHint.setGravity(Gravity.CENTER);
            listBox.addView(loadingHint, ui.matchWrap(10));
        }

        if (scrollTop) {
            scroll.scrollTo(0, 0);
        }
    }

    private void addMarketRow(final Mkt m) {
        LinearLayout row = ui.column();
        row.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
        row.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 18f, ui.col(M3.OUTLINE_VARIANT), 1f));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout icBox = new LinearLayout(this);
        icBox.setGravity(Gravity.CENTER);
        icBox.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 10f));
        String letter = m.name.isEmpty() ? "S" : m.name.substring(0, 1).toUpperCase(Locale.US);
        TextView lt = ui.text(letter, 15f, M3.ON_PRIMARY_CONTAINER, true);
        icBox.addView(lt);
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36));
        iblp.rightMargin = ui.dp(11);
        top.addView(icBox, iblp);

        TextView name = ui.text(m.name, 14.5f, M3.ON_SURFACE, true);
        name.setSingleLine(true);
        top.addView(name);

        if (isInstalled(m)) {
            top.addView(tagPill("已安装", 0xFFE3F7EE, 0xFF0B6B4A));
        } else if (m.official) {
            top.addView(tagPill("官方", 0xFFFFF3E0, 0xFFB4690E));
        } else if (m.featured) {
            top.addView(tagPill("精选", 0xFFE2ECFF, 0xFF1F5FD0));
        }
        row.addView(top);

        if (m.desc != null && !m.desc.isEmpty()) {
            TextView d = ui.text(m.desc, 12.5f, M3.ON_SURFACE_VARIANT, false);
            d.setMaxLines(2);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            d.setLineSpacing(ui.dp(2), 1f);
            row.addView(d, marginLp(0, 8, 0, 0, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        LinearLayout foot = ui.row();
        foot.setGravity(Gravity.CENTER_VERTICAL);
        TextView src = ui.text(m.source, 11.5f, M3.ON_SURFACE_VARIANT, false);
        src.setSingleLine(true);
        src.setTypeface(android.graphics.Typeface.MONOSPACE);
        src.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        foot.addView(src, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (isInstalled(m)) {
            TextView ok = ui.text("✓ 已安装", 12.5f, M3.TERTIARY, true);
            ok.setPadding(ui.dp(10), ui.dp(6), ui.dp(2), ui.dp(6));
            LinearLayout.LayoutParams olp = ui.wrap();
            olp.leftMargin = ui.dp(8);
            foot.addView(ok, olp);
        } else {
            final TextView btn = ui.text("安装", 12.5f, M3.ON_PRIMARY, true);
            btn.setGravity(Gravity.CENTER);
            btn.setMinWidth(ui.dp(64));
            btn.setPadding(ui.dp(14), ui.dp(7), ui.dp(14), ui.dp(7));
            btn.setBackground(ui.round(ui.col(M3.PRIMARY), 10f));
            btn.setClickable(true);
            btn.setOnClickListener(v -> installMarketItem(m, btn));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = ui.dp(8);
            foot.addView(btn, blp);
        }

        row.addView(foot, ui.matchWrap(10));
        listBox.addView(row, ui.matchWrap(10));
    }

    private TextView tagPill(String text, int bgHex, int fgHex) {
        TextView t = ui.textColor(text, 10f, dark ? ui.col(M3.ON_SURFACE_VARIANT) : fgHex, true);
        t.setSingleLine(true);
        t.setBackground(ui.round(dark ? ui.col(M3.SURFACE_CONTAINER_HIGH) : bgHex, 6f));
        t.setPadding(ui.dp(6), ui.dp(2), ui.dp(6), ui.dp(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private boolean isInstalled(Mkt m) {
        return !m.have.isEmpty() || installedNames.contains(m.name);
    }

    private void installMarketItem(final Mkt m, final TextView btn) {
        if (m.skillId == null || m.skillId.isEmpty() || m.source == null || m.source.isEmpty()) {
            toast("这条商店数据缺少来源信息");
            return;
        }
        btn.setEnabled(false);
        btn.setText("安装中…");
        final JSONObject body = new JSONObject();
        try {
            body.put("source", m.source);
            body.put("id", m.skillId);
            body.put("job", "skhub" + System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                MagpieApi.Result r = MagpieApi.post(SkillHubActivity.this,
                        "/api/library/market/skill", body.toString(), 120000);
                final boolean ok = r != null && r.ok();
                final String err = r == null ? "连接失败" : r.why();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        btn.setEnabled(true);
                        btn.setText("安装");
                        if (ok) {
                            toast("已安装：" + m.name);
                            loadInstalled(false);
                            int y = scroll.getScrollY();
                            renderMarketList(false);
                            scroll.post(new Runnable() {
                                @Override public void run() { scroll.scrollTo(0, y); }
                            });
                        } else {
                            toast("安装失败：" + err);
                        }
                    }
                });
            }
        }, "skillhub-mkt-install").start();
    }

    // ==================================================================
    // 已安装技能列表
    // ==================================================================

    private void loadInstalled(boolean force) {
        if (installedLoading) {
            return;
        }
        if (!force && !installedItems.isEmpty()) {
            if (tab == 1) {
                renderInstalledList();
            }
            return;
        }
        installedLoading = true;
        installedError = "";
        if (tab == 1) {
            renderInstalledList();
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                MagpieApi.Result r = MagpieApi.get(SkillHubActivity.this, "/api/library", 8000, 30000);
                final List<Inst> out = new ArrayList<>();
                final List<String> agentsOut = new ArrayList<>();
                final Set<String> names = new HashSet<>();
                String err = null;
                if (r != null && r.ok()) {
                    JSONObject o = r.json();
                    JSONArray arr = o == null ? null : o.optJSONArray("skills");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject j = arr.optJSONObject(i);
                            if (j == null) {
                                continue;
                            }
                            Inst it = new Inst();
                            it.name = j.optString("name", "");
                            it.desc = j.optString("description", "");
                            it.source = j.optString("source", "");
                            it.kind = j.optString("kind", "");
                            it.repo = j.optString("repo", "");
                            if (!it.name.isEmpty()) {
                                out.add(it);
                                names.add(it.name);
                            }
                        }
                    }
                    JSONArray ag = o == null ? null : o.optJSONArray("agents");
                    if (ag != null) {
                        for (int i = 0; i < ag.length(); i++) {
                            JSONObject a = ag.optJSONObject(i);
                            if (a != null && !a.optString("skills", "").isEmpty()) {
                                agentsOut.add(a.optString("id", ""));
                            }
                        }
                    }
                } else {
                    err = r == null ? "连不上核心" : r.why();
                }
                final String fErr = err;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        installedLoading = false;
                        installedItems.clear();
                        installedItems.addAll(out);
                        installedNames.clear();
                        installedNames.addAll(names);
                        defaultSkillAgents.clear();
                        defaultSkillAgents.addAll(agentsOut);
                        installedError = fErr == null ? "" : fErr;
                        updateTabCounts();
                        if (tab == 1) {
                            renderInstalledList();
                        } else if (fErr == null) {
                            int y = scroll.getScrollY();
                            renderMarketList(false);
                            scroll.post(new Runnable() {
                                @Override public void run() { scroll.scrollTo(0, y); }
                            });
                        }
                    }
                });
            }
        }, "skillhub-installed").start();
    }

    private void renderInstalledList() {
        if (tab != 1) {
            return;
        }
        listBox.removeAllViews();
        String q = searchIn.getText().toString().trim().toLowerCase(Locale.US);

        if (installedLoading && installedItems.isEmpty()) {
            addStatusCard("正在读取已安装技能…");
            return;
        }
        if (!installedError.isEmpty() && installedItems.isEmpty()) {
            addErrorCard(installedError, new Runnable() {
                @Override public void run() { loadInstalled(true); }
            });
            return;
        }

        List<Inst> shown = new ArrayList<>();
        for (Inst it : installedItems) {
            if (q.isEmpty() || it.name.toLowerCase(Locale.US).contains(q)
                    || (it.desc != null && it.desc.toLowerCase(Locale.US).contains(q))) {
                shown.add(it);
            }
        }
        if (shown.isEmpty()) {
            addStatusCard(installedItems.isEmpty()
                    ? "还没有已安装的技能，去「技能商店」或上方导入吧"
                    : "没有匹配「" + searchIn.getText() + "」的已安装技能");
            return;
        }

        TextView head = ui.text("已安装技能（" + shown.size() + "）", 12f, M3.ON_SURFACE_VARIANT, true);
        listBox.addView(head, ui.matchWrap(2));

        for (final Inst it : shown) {
            LinearLayout row = ui.column();
            row.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
            row.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 18f, ui.col(M3.OUTLINE_VARIANT), 1f));

            LinearLayout top = ui.row();
            top.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout icBox = new LinearLayout(this);
            icBox.setGravity(Gravity.CENTER);
            icBox.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 10f));
            icBox.addView(ui.text(it.name.substring(0, 1).toUpperCase(Locale.US), 15f,
                    M3.ON_PRIMARY_CONTAINER, true));
            LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34));
            iblp.rightMargin = ui.dp(10);
            top.addView(icBox, iblp);

            TextView name = ui.text(it.name, 14.5f, M3.ON_SURFACE, true);
            name.setSingleLine(true);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            top.addView(name, nlp);

            String kindLabel = "github".equals(it.kind) ? "GitHub"
                    : "folder".equals(it.kind) ? "本地" : (it.kind.isEmpty() ? "资源库" : it.kind);
            top.addView(tagPill(kindLabel, 0xFFE2ECFF, 0xFF1F5FD0));
            row.addView(top);

            if (it.desc != null && !it.desc.isEmpty()) {
                TextView d = ui.text(it.desc, 12f, M3.ON_SURFACE_VARIANT, false);
                d.setMaxLines(2);
                d.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(d, marginLp(0, 7, 0, 0, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            String srcText = !it.repo.isEmpty() ? ("github.com/" + it.repo) : it.source;
            if (srcText != null && !srcText.isEmpty()) {
                TextView s = ui.text(srcText, 11f, M3.ON_SURFACE_VARIANT, false);
                s.setSingleLine(true);
                s.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                row.addView(s, ui.matchWrap(6));
            }
            listBox.addView(row, ui.matchWrap(10));
        }
    }

    // ==================================================================
    // GitHub 链接导入（粘贴自动识别）
    // ==================================================================

    private void showGithubInputDialog() {
        final Dialog[] holder = new Dialog[1];
        final EditText[] inRef = new EditText[1];
        final boolean[] autoBusy = {false};
        final String[] lastAuto = {""};

        holder[0] = PopDialogs.centerCard(this, ui, "从 GitHub 导入技能", null,
                "支持仓库链接、子目录链接或 owner/repo，粘贴链接后自动识别 SKILL.md。",
                null, new PopDialogs.Body() {
                    @Override
                    public void build(final LinearLayout into) {
                        final EditText in = new EditText(SkillHubActivity.this);
                        in.setSingleLine(true);
                        in.setHint("https://github.com/owner/repo");
                        in.setTextSize(13f);
                        in.setTypeface(android.graphics.Typeface.MONOSPACE);
                        in.setTextColor(ui.col(M3.ON_SURFACE));
                        in.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
                        in.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 12f));
                        in.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
                        in.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
                        inRef[0] = in;

                        final Handler ih = new Handler(Looper.getMainLooper());
                        final Runnable[] autoTask = new Runnable[1];
                        in.addTextChangedListener(new TextWatcher() {
                            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
                            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
                            @Override public void afterTextChanged(Editable s) {
                                final String v = s.toString().trim();
                                if (autoTask[0] != null) { ih.removeCallbacks(autoTask[0]); }
                                if ((v.contains("github.com") || v.startsWith("git@"))
                                        && v.length() >= 18 && !v.equals(lastAuto[0])) {
                                    autoTask[0] = new Runnable() {
                                        @Override public void run() {
                                            if (autoBusy[0] || inRef[0] == null
                                                    || holder[0] == null || !holder[0].isShowing()) {
                                                return;
                                            }
                                            String cur = inRef[0].getText().toString().trim();
                                            if (cur.equals(v) && (cur.contains("github.com") || cur.startsWith("git@"))) {
                                                autoBusy[0] = true;
                                                lastAuto[0] = cur;
                                                if (holder[0] != null) {
                                                    holder[0].dismiss();
                                                }
                                                startProbe(cur, cur);
                                            }
                                        }
                                    };
                                    ih.postDelayed(autoTask[0], 380);
                                }
                            }
                        });
                        into.addView(in, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                        TextView paste = ui.text("从剪贴板粘贴链接", 12.5f, M3.PRIMARY, true);
                        paste.setPadding(0, ui.dp(10), 0, ui.dp(2));
                        paste.setClickable(true);
                        paste.setOnClickListener(v -> {
                            try {
                                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                                        && cm.getPrimaryClip().getItemCount() > 0) {
                                    CharSequence cs = cm.getPrimaryClip().getItemAt(0)
                                            .coerceToText(SkillHubActivity.this);
                                    if (cs != null) {
                                        in.setText(cs.toString().trim());
                                        in.setSelection(in.getText().length());
                                    }
                                } else {
                                    toast("剪贴板是空的");
                                }
                            } catch (Throwable t) {
                                toast("读取剪贴板失败");
                            }
                        });
                        into.addView(paste);

                        LinearLayout btnRow = ui.row();
                        btnRow.setGravity(Gravity.CENTER_VERTICAL);
                        TextView cancel = framedBtn("取消", false);
                        cancel.setOnClickListener(v -> {
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                        });
                        btnRow.addView(cancel, weightBtnLp(1f, 8));

                        TextView go = framedBtn("识别技能", true);
                        go.setOnClickListener(v -> {
                            String s = in.getText().toString().trim();
                            if (s.isEmpty()) {
                                toast("请先粘贴 GitHub 链接");
                                return;
                            }
                            lastAuto[0] = s;
                            autoBusy[0] = true;
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                            startProbe(s, s);
                        });
                        btnRow.addView(go, weightBtnLp(1.6f, 0));
                        into.addView(btnRow, ui.matchWrap(16));
                    }
                }, null, null, null);
    }

    private TextView framedBtn(String text, boolean primary) {
        TextView t = ui.text(text, 13.5f, primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(primary
                ? ui.round(ui.col(M3.PRIMARY), 12f)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 12f,
                        ui.col(M3.OUTLINE_VARIANT), 1f));
        t.setClickable(true);
        return t;
    }

    private LinearLayout.LayoutParams weightBtnLp(float weight, int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ui.dp(40), weight);
        if (rightMarginDp > 0) {
            lp.rightMargin = ui.dp(rightMarginDp);
        }
        return lp;
    }

    // ==================================================================
    // 内核 probe + 候选勾选安装（GitHub 与本地共用）
    // ==================================================================

    private void startProbe(final String source, final String label) {
        final Dialog[] holder = new Dialog[1];
        final TextView[] statusRef = new TextView[1];
        final ProgressBar[] barRef = new ProgressBar[1];
        final boolean[] cancelled = {false};
        final boolean[] done = {false};
        final String jobId = "skhub" + Long.toString(System.currentTimeMillis(), 36)
                + Integer.toString((int) (Math.random() * 10000));

        LinearLayout box = ui.column();
        TextView title = ui.text("正在识别技能", 16f, M3.ON_SURFACE, true);
        box.addView(title);
        final TextView st = ui.text("正在下载并查找 SKILL.md…", 12.5f, M3.ON_SURFACE_VARIANT, false);
        st.setLineSpacing(ui.dp(2), 1f);
        statusRef[0] = st;
        LinearLayout.LayoutParams stlp = ui.matchWrap(10);
        box.addView(st, stlp);

        final ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setIndeterminate(true);
        Ui.tintProgressBar(pb, ui.col(M3.PRIMARY));
        barRef[0] = pb;
        box.addView(pb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(6)));

        TextView cancel = framedBtn("取消", false);
        cancel.setOnClickListener(v -> {
            cancelled[0] = true;
            if (holder[0] != null) {
                holder[0].dismiss();
            }
            toast("已取消识别");
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("job", jobId);
                        MagpieApi.postDiag(SkillHubActivity.this,
                                "/api/library/download/cancel", o.toString(), 5000);
                    } catch (Throwable ignored) {
                    }
                }
            }, "skillhub-cancel").start();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(40));
        clp.topMargin = ui.dp(16);
        box.addView(cancel, clp);

        final Dialog dlg = new Dialog(this);
        dlg.setCancelable(true);
        dlg.setContentView(box);
        box.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));
        box.setBackground(ui.round(ui.col(M3.SURFACE), 22f));
        holder[0] = dlg;
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        Ui.clearSystemBarContrast(w);
        dlg.setOnCancelListener(d -> cancel.performClick());
        dlg.show();

        // 进度轮询线程（查询内核 download job 状态）
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (!done[0] && !cancelled[0]) {
                    try {
                        MagpieApi.Result r = MagpieApi.get(SkillHubActivity.this,
                                "/api/library/download?job=" + Uri.encode(jobId), 3000, 5000);
                        JSONObject j = r != null && r.ok() ? r.json() : null;
                        if (j != null) {
                            final String phase = j.optString("phase", "");
                            final long got = j.optLong("got", 0), total = j.optLong("total", 0);
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (dlg.isShowing()) {
                                        if ("install".equals(phase)) {
                                            statusRef[0].setText("正在写入技能库…");
                                        } else if (total > 0) {
                                            int pct = (int) Math.min(99, got * 100 / total);
                                            barRef[0].setIndeterminate(false);
                                            barRef[0].setProgress(pct);
                                            statusRef[0].setText("正在下载文件… " + pct + "%");
                                        }
                                    }
                                }
                            });
                        }
                        Thread.sleep(450);
                    } catch (Throwable ignored) {
                        try { Thread.sleep(600); } catch (Throwable ignored2) {}
                    }
                }
            }
        }, "skillhub-poll").start();

        // probe 主请求
        new Thread(new Runnable() {
            @Override
            public void run() {
                String bodyStr;
                try {
                    JSONObject b = new JSONObject();
                    b.put("source", source);
                    b.put("job", jobId);
                    bodyStr = b.toString();
                } catch (Throwable t) {
                    bodyStr = "{}";
                }
                MagpieApi.Result r = MagpieApi.post(SkillHubActivity.this,
                        "/api/library/skills/probe", bodyStr, 180000);
                done[0] = true;
                final JSONObject j = r != null && r.ok() ? r.json() : null;
                final String err = r == null ? "连接失败" : r.why();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        try { dlg.dismiss(); } catch (Throwable ignored) {}
                        if (cancelled[0] || isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (j == null) {
                            showErrorDialog("识别失败", err);
                            return;
                        }
                        String foundSource = j.optString("source", source);
                        JSONArray cands = j.optJSONArray("candidates");
                        showCandidatePicker(foundSource, label, cands);
                    }
                });
            }
        }, "skillhub-probe").start();
    }

    private void showCandidatePicker(final String installSource, String label,
                                     final JSONArray candidates) {
        final int n = candidates == null ? 0 : candidates.length();
        final Dialog[] holder = new Dialog[1];
        final TextView[] installBtnRef = new TextView[1];
        final List<CheckBox> boxes = new ArrayList<>();
        final List<String> paths = new ArrayList<>();

        if (n == 0) {
            showErrorDialog("没有找到技能", "在这个来源里没找到 SKILL.md。\n"
                    + "一个技能就是一个含 SKILL.md 文件的文件夹。");
            return;
        }

        holder[0] = PopDialogs.centerCard(this, ui, "发现 " + n + " 个技能", null,
                "来源：" + label + "（默认勾选未安装的）",
                null, new PopDialogs.Body() {
                    @Override
                    public void build(final LinearLayout into) {
                        ScrollView sc = new ScrollView(SkillHubActivity.this);
                        sc.setVerticalScrollBarEnabled(false);
                        LinearLayout list = ui.column();

                        final TextView installBtn = framedBtn("安装选中", true);
                        installBtnRef[0] = installBtn;

                        for (int i = 0; i < n; i++) {
                            JSONObject c = candidates.optJSONObject(i);
                            if (c == null) {
                                continue;
                            }
                            final String path = c.optString("path", "");
                            String name = c.optString("name", path);
                            String desc = c.optString("description", "");
                            final boolean have = c.optBoolean("have", false);

                            paths.add(path);
                            final CheckBox cb = new CheckBox(SkillHubActivity.this);
                            cb.setButtonTintList(ColorStateList.valueOf(ui.col(M3.PRIMARY)));
                            cb.setPadding(0, 0, 0, 0);
                            cb.setChecked(!have);
                            cb.setEnabled(!have);
                            boxes.add(cb);

                            LinearLayout row = ui.row();
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10));
                            row.addView(cb, new LinearLayout.LayoutParams(
                                    ui.dp(34), ui.dp(34)));

                            LinearLayout tc = ui.column();
                            LinearLayout nameRow = ui.row();
                            nameRow.setGravity(Gravity.CENTER_VERTICAL);
                            TextView nt = ui.text(name, 14f, M3.ON_SURFACE, true);
                            nt.setSingleLine(true);
                            nameRow.addView(nt);
                            if (have) {
                                TextView ht = ui.text("已安装", 10.5f, M3.TERTIARY, true);
                                ht.setPadding(ui.dp(8), 0, 0, 0);
                                nameRow.addView(ht);
                            }
                            tc.addView(nameRow);

                            String sub = !desc.isEmpty() ? desc : ("目录：" + (path.isEmpty() ? "(根目录)" : path));
                            TextView st = ui.text(sub, 11.5f, M3.ON_SURFACE_VARIANT, false);
                            st.setMaxLines(1);
                            st.setEllipsize(android.text.TextUtils.TruncateAt.END);
                            st.setLayoutParams(ui.matchWrap(2));
                            tc.addView(st);

                            LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                            tclp.leftMargin = ui.dp(6);
                            row.addView(tc, tclp);

                            if (have) {
                                row.setAlpha(0.6f);
                                cb.setOnClickListener(null);
                            } else {
                                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                                    @Override
                                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                                        updateInstallCount(boxes, paths, installBtn, have);
                                    }
                                });
                                final CheckBox fcb = cb;
                                row.setClickable(true);
                                row.setOnClickListener(v -> fcb.setChecked(!fcb.isChecked()));
                            }

                            list.addView(row);
                            View div = new View(SkillHubActivity.this);
                            div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                            list.addView(div, new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
                        }

                        sc.addView(list, new ScrollView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                        final int maxH = ui.dp(330);
                        sc.getViewTreeObserver().addOnGlobalLayoutListener(
                                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                                    boolean capped;
                                    @Override public void onGlobalLayout() {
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

                        LinearLayout btnRow = ui.row();
                        btnRow.setGravity(Gravity.CENTER_VERTICAL);
                        TextView cancel = framedBtn("取消", false);
                        cancel.setOnClickListener(v -> {
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                        });
                        btnRow.addView(cancel, weightBtnLp(1f, 8));

                        updateInstallCount(boxes, paths, installBtn, false);
                        btnRow.addView(installBtn, weightBtnLp(1.8f, 0));

                        installBtn.setOnClickListener(v -> {
                            final JSONArray pickPaths = new JSONArray();
                            for (int i = 0; i < boxes.size(); i++) {
                                CheckBox b = boxes.get(i);
                                if (b.isEnabled() && b.isChecked()) {
                                    pickPaths.put(paths.get(i));
                                }
                            }
                            if (pickPaths.length() == 0) {
                                toast("请先勾选要安装的技能");
                                return;
                            }
                            installBtn.setEnabled(false);
                            cancel.setEnabled(false);
                            installBtn.setText("安装中…");
                            runInstallPicked(installSource, pickPaths, new Runnable() {
                                @Override public void run() {
                                    if (holder[0] != null) {
                                        holder[0].dismiss();
                                    }
                                }
                            }, new Runnable() {
                                @Override public void run() {
                                    installBtn.setEnabled(true);
                                    cancel.setEnabled(true);
                                    updateInstallCount(boxes, paths, installBtn, false);
                                }
                            });
                        });

                        into.addView(btnRow, ui.matchWrap(16));
                    }
                }, null, null, null);
    }

    private void updateInstallCount(List<CheckBox> boxes, List<String> paths,
                                    TextView btn, boolean ignore) {
        int c = 0;
        for (CheckBox b : boxes) {
            if (b.isEnabled() && b.isChecked()) {
                c++;
            }
        }
        btn.setText("安装选中 (" + c + ")");
    }

    private void runInstallPicked(final String source, final JSONArray paths,
                                  final Runnable onSuccess, final Runnable onFail) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String bodyStr;
                try {
                    JSONObject b = new JSONObject();
                    b.put("source", source);
                    b.put("paths", paths);
                    JSONArray agents = new JSONArray();
                    for (String a : defaultSkillAgents) {
                        agents.put(a);
                    }
                    if (agents.length() > 0) {
                        b.put("agents", agents);
                    }
                    bodyStr = b.toString();
                } catch (Throwable t) {
                    bodyStr = "{}";
                }
                MagpieApi.Result r = MagpieApi.post(SkillHubActivity.this,
                        "/api/library/skills/install", bodyStr, 180000);
                final boolean ok = r != null && r.ok();
                final String err = r == null ? "连接失败" : r.why();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (ok) {
                            toast("技能已安装到资源库");
                            loadInstalled(true);
                            loadMarketQuietRefresh();
                            onSuccess.run();
                        } else {
                            toast("安装失败：" + err);
                            onFail.run();
                        }
                    }
                });
            }
        }, "skillhub-install").start();
    }

    private void loadMarketQuietRefresh() {
        new Thread(new Runnable() {
            @Override public void run() {
                loadInstalled(false);
            }
        }).start();
        String q = tab == 0 ? searchIn.getText().toString().trim() : (marketQueryApplied == null ? "" : marketQueryApplied);
        loadMarket(q);
    }

    // ==================================================================
    // 本地导入（zip 压缩包 / SAF 文件夹）
    // ==================================================================

    private void showLocalImportChooser() {
        final Dialog[] holder = new Dialog[1];
        holder[0] = PopDialogs.centerCard(this, ui, "导入本地技能", null,
                "支持 zip 压缩包或包含 SKILL.md 的技能文件夹", null,
                new PopDialogs.Body() {
                    @Override public void build(LinearLayout into) {
                        TextView zipOpt = optionRow("选择 zip 压缩包", "自动解压并识别里面的全部 SKILL.md",
                                R.drawable.ic_folder_open);
                        zipOpt.setOnClickListener(v -> {
                            if (holder[0] != null) holder[0].dismiss();
                            try {
                                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                                i.addCategory(Intent.CATEGORY_OPENABLE);
                                i.setType("*/*");
                                startActivityForResult(i, REQ_PICK_ZIP);
                            } catch (Throwable t) {
                                toast("打不开文件选择器");
                            }
                        });
                        into.addView(zipOpt, ui.matchWrap(10));

                        TextView dirOpt = optionRow("选择技能文件夹", "选择本机存放技能（含 SKILL.md）的目录",
                                R.drawable.ic_folder);
                        dirOpt.setOnClickListener(v -> {
                            if (holder[0] != null) holder[0].dismiss();
                            try {
                                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivityForResult(i, REQ_PICK_DIR);
                            } catch (Throwable t) {
                                toast("打不开文件夹选择器");
                            }
                        });
                        into.addView(dirOpt, ui.matchWrap(10));

                        LinearLayout btnRow = ui.row();
                        btnRow.setGravity(Gravity.CENTER);
                        TextView cancel = framedBtn("取消", false);
                        cancel.setOnClickListener(v -> {
                            if (holder[0] != null) holder[0].dismiss();
                        });
                        btnRow.addView(cancel, new LinearLayout.LayoutParams(ui.dp(140), ui.dp(40)));
                        into.addView(btnRow, ui.matchWrap(12));
                    }
                }, null, null, null);
    }

    private TextView optionRow(String t, String sub, int icon) {
        TextView tv = ui.text(t + "\n" + sub, 13.5f, M3.ON_SURFACE, true);
        tv.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        tv.setLineSpacing(ui.dp(3), 1f);
        tv.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        tv.setClickable(true);
        return tv;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK_ZIP) {
            handleLocalZip(uri);
        } else if (requestCode == REQ_PICK_DIR) {
            handleLocalDir(uri);
        }
    }

    private File newImportDir() {
        File base = new File(getCacheDir(), "skill-import");
        File d = new File(base, String.valueOf(System.currentTimeMillis()));
        d.mkdirs();
        return d;
    }

    private void cleanupOldTempDirs() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File base = new File(getCacheDir(), "skill-import");
                    File[] kids = base.listFiles();
                    if (kids == null) return;
                    long cutoff = System.currentTimeMillis() - 2 * 3600_000L;
                    for (File k : kids) {
                        if (k.lastModified() < cutoff) {
                            deleteRec(k);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, "skillhub-clean").start();
    }

    private void handleLocalZip(final Uri uri) {
        executeBusyTask("正在解压技能包…", new BusyJob() {
            @Override public String run(File workDir) throws Exception {
                File zipFile = new File(workDir, "package.zip");
                copyUriToFile(uri, zipFile, 256L * 1024 * 1024);
                File dest = new File(workDir, "unzipped");
                dest.mkdirs();
                unzipSafe(zipFile, dest);
                return dest.getAbsolutePath();
            }
        }, "本地 zip");
    }

    private void handleLocalDir(final Uri tree) {
        executeBusyTask("正在读取本地文件夹…", new BusyJob() {
            @Override public String run(File workDir) throws Exception {
                File dest = new File(workDir, "folder");
                dest.mkdirs();
                String rootDocId = DocumentsContract.getTreeDocumentId(tree);
                copySkillTree(SkillHubActivity.this, tree, rootDocId, dest, new long[]{0});
                return dest.getAbsolutePath();
            }
        }, "本地文件夹");
    }

    private interface BusyJob {
        String run(File workDir) throws Exception;
    }

    private void executeBusyTask(String label, final BusyJob job, final String sourceLabel) {
        final ProgressDialogBox busy = showSimpleBusyDialog(label);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String path = null;
                String err = null;
                try {
                    File workDir = newImportDir();
                    path = job.run(workDir);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final String fPath = path;
                final String fErr = err;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        busy.dismiss();
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (fErr != null) {
                            showErrorDialog("本地导入失败", fErr);
                        } else if (fPath != null) {
                            startProbe(fPath, sourceLabel);
                        }
                    }
                });
            }
        }, "skillhub-local-io").start();
    }

    private static final class ProgressDialogBox {
        Dialog dlg;
        void dismiss() { try { if (dlg != null) dlg.dismiss(); } catch (Throwable ignored) {} }
    }

    private ProgressDialogBox showSimpleBusyDialog(String label) {
        LinearLayout box = ui.column();
        box.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));
        box.setBackground(ui.round(ui.col(M3.SURFACE), 22f));
        TextView t = ui.text(label, 14f, M3.ON_SURFACE, true);
        box.addView(t);
        ProgressBar pb = new ProgressBar(this);
        Ui.tintProgressBar(pb, ui.col(M3.PRIMARY));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32));
        plp.topMargin = ui.dp(14);
        box.addView(pb, plp);

        final Dialog dlg = new Dialog(this);
        dlg.setCancelable(false);
        dlg.setContentView(box);
        ProgressDialogBox b = new ProgressDialogBox();
        b.dlg = dlg;
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.8f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
        return b;
    }


    private void copyUriToFile(Uri uri, File dst, long maxBytes) throws IOException {
        InputStream raw = getContentResolver().openInputStream(uri);
        if (raw == null) {
            throw new IOException("打不开所选文件");
        }
        try (InputStream in = raw;
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
            byte[] buf = new byte[32768];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("文件过大（超过 256MB）");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static void unzipSafe(File zip, File destDir) throws IOException {
        try (InputStream fin = new java.io.BufferedInputStream(new FileInputStream(zip));
             ZipInputStream zin = new ZipInputStream(fin)) {
            byte[] buf = new byte[16384];
            ZipEntry e;
            final long MAX_UNPACKED = 512L * 1024 * 1024;
            long unpacked = 0;
            String base = destDir.getCanonicalPath();
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                while (name.startsWith("./")) {
                    name = name.substring(2);
                }
                boolean unsafe = name.isEmpty() || name.startsWith("/")
                        || name.matches("^[A-Za-z]:.*") || name.indexOf('\0') >= 0
                        || name.contains("__MACOSX/");
                File out = name.isEmpty() ? null : new File(destDir, name);
                if (!unsafe) {
                    String target = out.getCanonicalPath();
                    if (!target.equals(base) && !target.startsWith(base + File.separator)) {
                        unsafe = true;
                    }
                }
                if (unsafe) {
                    zin.closeEntry();
                    continue;
                }
                if (e.isDirectory()) {
                    out.mkdirs();
                    zin.closeEntry();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) {
                    parent.mkdirs();
                }
                try (OutputStream fo = new BufferedOutputStream(new FileOutputStream(out))) {
                    int n;
                    while ((n = zin.read(buf)) != -1) {
                        fo.write(buf, 0, n);
                        unpacked += n;
                        if (unpacked > MAX_UNPACKED) {
                            throw new IOException("解压内容超过 512MB，已中止");
                        }
                    }
                }
                zin.closeEntry();
            }
        }
    }

    private static void copySkillTree(Activity act, Uri treeUri, String docId, File dstDir,
                                      long[] totalBytes) throws IOException {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
        Cursor c = act.getContentResolver().query(childrenUri,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE},
                null, null, null);
        if (c == null) {
            throw new IOException("读取目录失败");
        }
        try {
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (name == null || name.isEmpty() || name.indexOf('/') >= 0
                        || ".".equals(name) || "..".equals(name)) {
                    continue;
                }
                // 跳过版本控制与依赖目录，避免复制巨量无关文件
                if (".git".equals(name) || "node_modules".equals(name)) {
                    continue;
                }
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    File sub = new File(dstDir, name);
                    sub.mkdirs();
                    copySkillTree(act, treeUri, childId, sub, totalBytes);
                } else {
                    if (totalBytes[0] > 300L * 1024 * 1024) {
                        throw new IOException("文件夹内容超过 300MB，请只选择技能目录");
                    }
                    Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId);
                    InputStream in = act.getContentResolver().openInputStream(childUri);
                    if (in == null) continue;
                    try (InputStream rin = in;
                         OutputStream out = new BufferedOutputStream(new FileOutputStream(new File(dstDir, name)))) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = rin.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            totalBytes[0] += n;
                        }
                    }
                }
            }
        } finally {
            c.close();
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    // ==================================================================
    // 通用提示
    // ==================================================================

    private void showErrorDialog(String title, String msg) {
        PopDialogs.centerCard(this, ui, title, null, msg, "知道了", null, null);
    }

    private void addStatusCard(String text) {
        TextView t = ui.text(text, 13f, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 18f, ui.col(M3.OUTLINE_VARIANT), 1f));
        listBox.addView(t, marginLp(0, 12, 0, 0, ui.dp(120)));
    }

    private void addErrorCard(String err, final Runnable retry) {
        LinearLayout c = ui.column();
        c.setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(20));
        c.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 18f, ui.col(M3.OUTLINE_VARIANT), 1f));
        TextView t = ui.text(err, 13f, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(Gravity.CENTER);
        c.addView(t);
        TextView btn = framedBtn("重试", true);
        btn.setOnClickListener(v -> retry.run());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui.dp(120), ui.dp(38));
        blp.topMargin = ui.dp(14);
        c.addView(btn, blp);
        listBox.addView(c, ui.matchWrap(8));
    }

    private LinearLayout.LayoutParams marginLp(int l, int t, int r, int b, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                h == ViewGroup.LayoutParams.WRAP_CONTENT ? ViewGroup.LayoutParams.WRAP_CONTENT : h);
        lp.setMargins(ui.dp(l), ui.dp(t), ui.dp(r), ui.dp(b));
        return lp;
    }

    private void toast(String s) {
        try {
            Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }
}
