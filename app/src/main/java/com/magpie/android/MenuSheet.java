package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 主菜单面板（V1 柔彩莫兰迪 · 方案 B 骨架）：
 * - 「赞赏作者」置顶固定（柔粉卡、不带「已固定」字样，不可移动/隐藏）；
 * - 排序列表前 4 个可见项进 2×2 宫格，其余可见项进「更多」紧凑列表；
 * - 底部吸底「自定义布局」栏：进入编辑态后可拖动六点手柄自由换序、开关控制显隐、恢复默认。
 */
public final class MenuSheet {

    /** 菜单项点击回调：由宿主分发到具体动作。 */
    public interface Host {
        void onMenuAction(int group, int index, String title);
    }

    private static final String K_DONATE = "donate";
    private static final String K_CONSOLE = "console";
    private static final String K_SETTINGS = "settings";
    private static final String K_KEEPALIVE = "kacenter";
    private static final String K_TOOLBOX = "toolbox";

    /** 柔彩莫兰迪五组色对（浅底、深字/图标色），浅色主题使用。 */
    private static final int[][] SOFT_LIGHT = {
            {0xFFE2ECFF, 0xFF3A66D4}, // 雾蓝
            {0xFFECE6FA, 0xFF7453B8}, // 烟紫
            {0xFFDFF2E8, 0xFF1E8254}, // 薄荷绿
            {0xFFFCEBD9, 0xFFC56A22}, // 杏橙
            {0xFFFBE4EC, 0xFFC43B64}, // 柔粉
    };
    /** 深色主题对应的柔彩低亮度色对。 */
    private static final int[][] SOFT_DARK = {
            {0xFF24334E, 0xFF93C5FD},
            {0xFF2F2745, 0xFFC4B5FD},
            {0xFF1C362B, 0xFF6EE7B7},
            {0xFF3B2C1F, 0xFFFDBA74},
            {0xFF3B232D, 0xFFF9A8D4},
    };

    private static final class Entry {
        String key;
        String title;      // 完整名称（列表行显示）
        String shortTitle; // 宫格短标题
        String tileSub;    // 宫格小字
        int icon;
        boolean on;
        MenuAllSheet.Item item; // null = 内置三项之一

        Entry copy() {
            Entry e = new Entry();
            e.key = key;
            e.title = title;
            e.shortTitle = shortTitle;
            e.tileSub = tileSub;
            e.icon = icon;
            e.on = on;
            e.item = item;
            return e;
        }
    }

    private MenuSheet() {
    }

    static void show(final android.app.Activity act, final Ui ui, final Host host) {
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        final boolean dark = M3.dark(act);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(paperBg(act, ui, dark));
        float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);

        // 顶部拖拽条：点一下或下滑关闭（只挂在这个横条上，不影响列表拖拽）
        FrameLayout handleWrap = new FrameLayout(act);
        LinearLayout.LayoutParams hwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(30));
        handleWrap.setLayoutParams(hwlp);
        View handle = new View(act);
        handle.setBackground(ui.round(0xFFD0D4DE, 2f));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ui.dp(36), ui.dp(4));
        hlp.gravity = Gravity.CENTER;
        handleWrap.addView(handle, hlp);
        Ui.enableSwipeToDismiss(dialog, root, handleWrap);
        root.addView(handleWrap);

        // pageBox 随「浏览态 / 编辑态」切换整体重绘
        final LinearLayout pageBox = new LinearLayout(act);
        pageBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(pageBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Map<String, Entry> pool = buildPool(act);
        final List<Entry> model = loadLayout(act, pool);

        final boolean[] editMode = {false};
        final int[] savedScrollY = {0};
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            pageBox.removeAllViews();
            pageBox.setPadding(ui.dp(16), 0, ui.dp(16),
                    ui.dp(12) + MainActivity.barHeightOf(act, "navigation_bar_height"));

            LinearLayout headerArea = ui.column();
            pageBox.addView(headerArea, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // ---- 标题行 ----
            LinearLayout hRow = ui.row();
            hRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = ui.text(editMode[0] ? "自定义布局" : "菜单", 20, M3.ON_SURFACE, true);
            hRow.addView(title, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (!editMode[0]) {
                boolean alive = GatewayService.isAlive() || Prefs.dashboardActive(act);
                TextView st = ui.pill(alive ? "运行中" : "未启动",
                        alive ? M3.TERTIARY_CONTAINER : M3.SURFACE_CONTAINER_HIGH,
                        alive ? M3.ON_TERTIARY_CONTAINER : M3.ON_SURFACE_VARIANT);
                st.setTextSize(11.5f);
                st.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
                hRow.addView(st);
            } else {
                TextView reset = ui.text("恢复默认", 13f, M3.ON_SURFACE_VARIANT, false);
                reset.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
                reset.setClickable(true);
                reset.setOnClickListener(v -> {
                    model.clear();
                    model.addAll(defaultOrder(act, pool));
                    renderPageInPlace(pageBox, act, ui, host, dialog, pool, model,
                            editMode, savedScrollY, render);
                });
                hRow.addView(reset);

                TextView done = ui.text("完成", 14f, M3.ON_PRIMARY, true);
                done.setGravity(Gravity.CENTER);
                done.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));
                done.setBackground(ui.round(ui.col(M3.PRIMARY), 12f));
                done.setClickable(true);
                Motion.press(done);
                done.setOnClickListener(v -> {
                    saveLayout(act, model);
                    editMode[0] = false;
                    render[0].run();
                    toastQuiet(act, "已保存菜单布局");
                });
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.leftMargin = ui.dp(6);
                hRow.addView(done, dlp);
            }
            headerArea.addView(hRow);

            // ---- 副标题 / 提示 ----
            if (!editMode[0]) {
                String subStr = Prefs.dashboardActive(act)
                        ? "看板模式 · 只读"
                        : "网关 " + Prefs.browserHost(act) + ":"
                        + GatewayService.gatewayPort(act) + " · 网页 "
                        + GatewayService.webPort(act);
                TextView sub = ui.text(subStr, 12f, M3.ON_SURFACE_VARIANT, false);
                sub.setPadding(ui.dp(2), 0, 0, 0);
                sub.setLayoutParams(ui.matchWrap(4));
                headerArea.addView(sub);
            } else {
                TextView tip = ui.text("按住右侧六点手柄拖动排序：前 4 项显示在上方宫格，其余显示在下方列表；点开关可隐藏不想看的项。",
                        11.5f, M3.ON_PRIMARY_CONTAINER, false);
                tip.setLineSpacing(ui.dp(2), 1f);
                tip.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
                tip.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 12f));
                tip.setLayoutParams(ui.matchWrap(10));
                headerArea.addView(tip);
            }

            // ---- 中部容器（浏览态/编辑态各自放单层 ScrollView，不嵌套滚动） ----
            final android.widget.FrameLayout bodyHolder = new android.widget.FrameLayout(act);
            pageBox.addView(bodyHolder, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // ---- 底部吸底栏 ----
            LinearLayout bottomBar = ui.column();
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = ui.dp(10);
            bottomBar.setLayoutParams(blp);

            if (!editMode[0]) {
                LinearLayout customBtn = ui.row();
                customBtn.setGravity(Gravity.CENTER);
                customBtn.setMinimumHeight(ui.dp(44));
                customBtn.setBackground(ui.roundStroke(cardFill(ui, dark), 14f,
                        dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFE2E1DA, 1f));
                customBtn.setClickable(true);
                customBtn.setFocusable(true);
                Motion.press(customBtn);
                ImageView sIc = ui.icon(R.drawable.ic_sliders_horizontal, M3.PRIMARY, 17);
                customBtn.addView(sIc, new LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)));
                TextView ct = ui.text("自定义布局", 14.5f, M3.PRIMARY, true);
                LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ctlp.leftMargin = ui.dp(8);
                customBtn.addView(ct, ctlp);
                customBtn.setOnClickListener(v -> {
                    editMode[0] = true;
                    render[0].run();
                });
                bottomBar.addView(customBtn, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44)));
            } else {
                TextView note = ui.text("赞赏作者固定在菜单最上方，不会出现在下方排序列表里，也不会重复",
                        11.5f, M3.ON_PRIMARY_CONTAINER, false);
                note.setGravity(Gravity.CENTER);
                note.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
                note.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 12f));
                bottomBar.addView(note);
            }
            pageBox.addView(bottomBar);

            // ---- 填中部内容 ----
            if (!editMode[0]) {
                final ScrollView scroll = new ScrollView(act);
                scroll.setVerticalScrollBarEnabled(false);
                LinearLayout scrollContent = ui.column();
                scroll.addView(scrollContent, new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                bodyHolder.addView(scroll, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                buildBrowseBody(scrollContent, act, ui, host, dialog, model, dark);
            } else {
                final ScrollView scroll = new ScrollView(act);
                scroll.setVerticalScrollBarEnabled(false);
                bodyHolder.addView(scroll, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                buildEditBody(scroll, act, ui, model, dark);
            }
        };

        render[0].run();

        dialog.setContentView(root);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK
                    && event.getAction() == KeyEvent.ACTION_UP && editMode[0]) {
                editMode[0] = false;
                render[0].run();
                return true;
            }
            return false;
        });

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            int screenH = Ui.windowHeightPx(act);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.88f));
        }
        Ui.setupImmersiveDialog(dialog, ui);
        dialog.show();

        final int baseH = (int) (Ui.windowHeightPx(act) * 0.88f);
        root.post(() -> {
            try {
                android.view.WindowInsets ins = root.getRootWindowInsets();
                int b = ins == null ? 0 : Ui.systemBarInsets(ins)[3];
                Window ww = dialog.getWindow();
                if (ww != null) {
                    int padB = Math.max(Ui.systemBarInsets(ins)[3], ui.dp(16));
                    root.setPadding(ui.dp(0), 0, ui.dp(0), 0);
                    pageBox.setPadding(ui.dp(16), 0, ui.dp(16), padB);
                    if (b > 0) {
                        ww.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, baseH + b);
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /** Host 多数是 NativeHome / MainActivity / 匿名实现，Toast 安全弹一下即可。 */
    private static void toastQuiet(Activity act, String s) {
        try {
            android.widget.Toast.makeText(act, s, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private static void renderPageInPlace(LinearLayout pageBox, Activity act, Ui ui,
                                          Host host, Dialog dialog, Map<String, Entry> pool,
                                          List<Entry> model, boolean[] editMode,
                                          int[] savedScrollY, Runnable[] render) {
        // 仅重置内存模型后整页重画（不保存，直到点「完成」）
        render[0].run();
    }

    // ------------------------------------------------------------------
    // 浏览态内容
    // ------------------------------------------------------------------

    private static void buildBrowseBody(LinearLayout into, Activity act, Ui ui,
                                        Host host, Dialog dialog, List<Entry> model, boolean dark) {
        // 1) 赞赏作者：固定置顶柔粉卡（不写「已固定」字样）
        LinearLayout donate = new LinearLayout(act);
        donate.setOrientation(LinearLayout.HORIZONTAL);
        donate.setGravity(Gravity.CENTER_VERTICAL);
        donate.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        GradientDrawable dbg;
        if (dark) {
            dbg = ui.round(0xFF2D1F27, 20f);
        } else {
            dbg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xFFFFF0F4, 0xFFFDE3EB});
            dbg.setCornerRadius(ui.dp(20));
        }
        dbg.setStroke(Math.max(1, ui.dp(1)), dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFF8CFDC);
        donate.setBackground(dbg);
        donate.setClickable(true);
        Motion.press(donate, 0.99f, false);

        LinearLayout dIcBox = new LinearLayout(act);
        dIcBox.setGravity(Gravity.CENTER);
        dIcBox.setBackground(ui.round(dark ? 0xFF4A2836 : 0xFFF9D3DF, 12f));
        ImageView heartIv = ui.icon(R.drawable.ic_heart, M3.TERTIARY, 22);
        heartIv.setColorFilter(dark ? 0xFFF472B6 : 0xFFC43B64);
        dIcBox.addView(heartIv, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        donate.addView(dIcBox, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));

        LinearLayout dt = ui.column();
        TextView dTitle = ui.textColor("赞赏作者", 16f, dark ? 0xFFF9A8C9 : 0xFF9B2C50, true);
        dt.addView(dTitle);
        TextView dSub = ui.textColor("感谢支持移植与持续更新", 11.5f,
                dark ? 0xFFD4A0B2 : 0xFFB4536E, false);
        dSub.setLayoutParams(ui.matchWrap(2));
        dt.addView(dSub);
        LinearLayout.LayoutParams dtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dtlp.leftMargin = ui.dp(12);
        donate.addView(dt, dtlp);

        donate.setOnClickListener(v -> {
            dialog.dismiss();
            host.onMenuAction(0, 0, "赞赏作者");
        });
        into.addView(donate, ui.matchWrap(14));

        List<Entry> vis = new ArrayList<>();
        for (Entry e : model) {
            if (e.on) {
                vis.add(e);
            }
        }

        // 2) 宫格：前 4 个可见项
        int gridCount = Math.min(4, vis.size());
        if (gridCount > 0) {
            LinearLayout gridWrap = ui.column();
            for (int r = 0; r < gridCount; r += 2) {
                LinearLayout rowL = ui.row();
                for (int c = 0; c < 2; c++) {
                    int idx = r + c;
                    LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (c > 0) {
                        glp.leftMargin = ui.dp(10);
                    }
                    if (idx < gridCount) {
                        rowL.addView(tileView(act, ui, host, dialog, vis.get(idx), idx, dark), glp);
                    } else {
                        View empty = new View(act);
                        rowL.addView(empty, glp);
                    }
                }
                LinearLayout.LayoutParams rlp = ui.matchWrap(10);
                gridWrap.addView(rowL, rlp);
            }
            into.addView(gridWrap, ui.matchWrap(0));
        }

        // 3) 更多列表：第 5 个起的可见项
        if (vis.size() > 4) {
            TextView moreLabel = ui.text("更多", 12f, M3.ON_SURFACE_VARIANT, true);
            moreLabel.setLayoutParams(ui.matchWrap(14));
            into.addView(moreLabel);

            LinearLayout card = new LinearLayout(act);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(ui.roundStroke(cardFill(ui, dark), 20f,
                    dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFECEBE6, 1f));

            for (int i = 4; i < vis.size(); i++) {
                final Entry e = vis.get(i);
                if (i > 4) {
                    View div = new View(act);
                    div.setBackgroundColor(dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFF0EFEA);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                    dlp.leftMargin = ui.dp(58);
                    card.addView(div, dlp);
                }
                card.addView(listRow(act, ui, host, dialog, e, dark));
            }
            into.addView(card, ui.matchWrap(0));
        }

        if (vis.isEmpty()) {
            TextView empty = ui.text("下方暂时没有显示项，点底部「自定义布局」开启。",
                    12.5f, M3.ON_SURFACE_VARIANT, false);
            into.addView(empty, ui.matchWrap(16));
        }
    }

    private static LinearLayout tileView(Activity act, Ui ui, Host host, Dialog dialog,
                                         final Entry e, int index, boolean dark) {
        LinearLayout tile = new LinearLayout(act);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(13));
        tile.setMinimumHeight(ui.dp(94));
        tile.setBackground(ui.roundStroke(cardFill(ui, dark), 20f,
                dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFECEBE6, 1f));
        tile.setClickable(true);
        tile.setFocusable(true);
        Motion.press(tile);

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(iconBox(ui, e, index, dark, 36, 19),
                new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));

        boolean isSw = e.item != null && e.item.hasSwitch;
        Toggle tileSw = null;
        if (isSw) {
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            top.addView(new View(act), sp);
            Toggle sw = ui.toggle(switchState(act, e.key));
            sw.setOnClickListener(v -> handleSwitch(act, ui, host, dialog, e.item, sw));
            top.addView(sw, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(24)));
            tileSw = sw;
        } else {
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            top.addView(new View(act), sp);
            TextView arrow = ui.text("↗", 15f, M3.ON_SURFACE_VARIANT, false);
            top.addView(arrow);
        }
        tile.addView(top);

        TextView t = ui.text(e.shortTitle, 15.5f, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setLayoutParams(ui.matchWrap(10));
        tile.addView(t);

        if (e.tileSub != null && !e.tileSub.isEmpty()) {
            TextView s = ui.text(e.tileSub, 11.5f, M3.ON_SURFACE_VARIANT, false);
            s.setSingleLine(true);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setLayoutParams(ui.matchWrap(3));
            tile.addView(s);
        }

        if (isSw && tileSw != null) {
            final Toggle fsw = tileSw;
            tile.setOnClickListener(v -> fsw.performClick());
        } else {
            tile.setOnClickListener(v -> runEntry(act, ui, host, dialog, e, null));
        }
        return tile;
    }

    private static LinearLayout listRow(Activity act, Ui ui, Host host, Dialog dialog,
                                        final Entry e, boolean dark) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(14), ui.dp(11), ui.dp(14), ui.dp(11));
        row.setClickable(true);
        row.setFocusable(true);
        Motion.press(row, 0.99f, false);

        row.addView(iconBox(ui, e, e.key.hashCode(), dark, 32, 17),
                new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

        TextView t = ui.text(e.title, 14.5f, M3.ON_SURFACE, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        row.addView(t, tlp);

        if (e.item != null && e.item.hasSwitch) {
            Toggle sw = ui.toggle(switchState(act, e.key));
            sw.setOnClickListener(v -> handleSwitch(act, ui, host, dialog, e.item, sw));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ui.dp(46), ui.dp(27));
            slp.leftMargin = ui.dp(8);
            row.addView(sw, slp);
            row.setOnClickListener(v -> sw.performClick());
        } else {
            ImageView chev = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE_VARIANT, 17);
            chev.setAlpha(0.6f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(17), ui.dp(17));
            clp.leftMargin = ui.dp(8);
            row.addView(chev, clp);
            row.setOnClickListener(v -> runEntry(act, ui, host, dialog, e, null));
        }
        return row;
    }

    private static void runEntry(Activity act, Ui ui, Host host, Dialog dialog,
                                 Entry e, Toggle switchRef) {
        if (e.item != null && e.item.hasSwitch) {
            if (switchRef != null) {
                switchRef.performClick();
                return;
            }
        }
        if (K_CONSOLE.equals(e.key)) {
            dialog.dismiss();
            host.onMenuAction(0, 1, "打开控制后台");
            return;
        }
        if (K_SETTINGS.equals(e.key)) {
            dialog.dismiss();
            MenuAllSheet.show(act, ui, host);
            return;
        }
        if (K_KEEPALIVE.equals(e.key)) {
            dialog.dismiss();
            KeepAliveCenter.show(act, ui, host);
            return;
        }
        if (e.item != null) {
            MenuAllSheet.perform(act, ui, host, dialog, e.item);
            return;
        }
        dialog.dismiss();
        host.onMenuAction(e.item == null ? 4 : e.item.group,
                e.item == null ? 3 : e.item.index, e.title);
    }

    // ------------------------------------------------------------------
    // 自定义布局编辑态（可拖动换序 + 显隐开关）
    // ------------------------------------------------------------------

    private static void buildEditBody(final ScrollView outerScroll, final Activity act,
                                      final Ui ui, final List<Entry> model, final boolean dark) {
        final LinearLayout editCard = new LinearLayout(act);
        editCard.setOrientation(LinearLayout.VERTICAL);
        editCard.setBackground(ui.roundStroke(cardFill(ui, dark), 20f,
                dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFECEBE6, 1f));
        outerScroll.addView(editCard, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable[] refreshRows = new Runnable[1];
        refreshRows[0] = new Runnable() {
            @Override
            public void run() {
                int keepY = outerScroll.getScrollY();
                rebuildEditRows(editCard, model, act, ui, dark, outerScroll, new Runnable() {
                    @Override
                    public void run() {
                        saveLayout(act, model);
                        refreshRows[0].run();
                    }
                });
                outerScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        outerScroll.scrollTo(0, keepY);
                    }
                });
            }
        };
        refreshRows[0].run();
    }

    private static void rebuildEditRows(final LinearLayout editCard,
                                        final List<Entry> model,
                                        final Activity act, final Ui ui,
                                        final boolean dark,
                                        final ScrollView outerScroll,
                                        final Runnable onDropCommit) {
        editCard.removeAllViews();

        // 锁定行：赞赏作者（第 0 个子 View，永远不能被拖到它上面）
        LinearLayout locked = new LinearLayout(act);
        locked.setOrientation(LinearLayout.HORIZONTAL);
        locked.setGravity(Gravity.CENTER_VERTICAL);
        locked.setTag("LOCKED");
        locked.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        locked.setBackground(ui.round(dark ? 0xFF2D1F27 : 0xFFFDF1F5, 18f));

        LinearLayout lIc = new LinearLayout(act);
        lIc.setGravity(Gravity.CENTER);
        lIc.setBackground(ui.round(dark ? 0xFF4A2836 : 0xFFF9D3DF, 10f));
        ImageView lHeart = ui.icon(R.drawable.ic_heart, M3.TERTIARY, 18);
        lHeart.setColorFilter(dark ? 0xFFF472B6 : 0xFFC43B64);
        lIc.addView(lHeart, new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        locked.addView(lIc, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

        LinearLayout ltx = ui.column();
        ltx.addView(ui.textColor("赞赏作者", 14.5f, dark ? 0xFFF9A8C9 : 0xFF9B2C50, true));
        TextView lsub = ui.textColor("固定在菜单最上方 · 不可移动", 11f,
                dark ? 0xFFD4A0B2 : 0xFFB4536E, false);
        lsub.setLayoutParams(ui.matchWrap(2));
        ltx.addView(lsub);
        LinearLayout.LayoutParams ltxlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ltxlp.leftMargin = ui.dp(12);
        locked.addView(ltx, ltxlp);
        locked.addView(new LockIconView(act, dark ? 0xFFF472B6 : 0xFFB04363),
                new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        editCard.addView(locked);

        // 分隔虚线感的细线
        View sep = new View(act);
        sep.setBackgroundColor(dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFF0C3D2);
        editCard.addView(sep, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));

        // 计算每个可见项的可见序号（决定「宫格 n / 列表」标签）
        int[] visRank = new int[model.size()];
        int rank = 0;
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).on) {
                visRank[i] = rank++;
            } else {
                visRank[i] = -1;
            }
        }

        for (int i = 0; i < model.size(); i++) {
            final Entry e = model.get(i);
            LinearLayout row = ui.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            row.setTag(e.key);
            if (!e.on) {
                row.setAlpha(0.55f);
            }

            int idx = i;
            String tagStr = !e.on ? "隐藏" : (visRank[idx] < 4 ? "格" + (visRank[idx] + 1) : "列表");
            TextView tag = ui.textColor(tagStr, 10.5f,
                    (e.on && visRank[idx] < 4) ? (dark ? 0xFF93C5FD : 0xFF3A66D4) : ui.col(M3.ON_SURFACE_VARIANT), true);
            tag.setGravity(Gravity.CENTER);
            tag.setPadding(ui.dp(6), ui.dp(3), ui.dp(6), ui.dp(3));
            tag.setBackground(ui.round((e.on && visRank[idx] < 4)
                    ? (dark ? 0xFF24334E : 0xFFE2ECFF) : ui.col(M3.SURFACE_CONTAINER_HIGH), 6f));
            LinearLayout.LayoutParams taglp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            taglp.rightMargin = ui.dp(10);
            row.addView(tag, taglp);

            row.addView(iconBox(ui, e, e.key.hashCode(), dark, 32, 17),
                    new LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)));

            TextView name = ui.text(e.title, 14f, M3.ON_SURFACE, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            nlp.leftMargin = ui.dp(12);
            row.addView(name, nlp);

            // 显隐开关：只改 model，不重绘整页（仅刷新当前卡片行以更新「宫格/列表」标签）
            Toggle visSw = ui.toggle(e.on);
            visSw.setOnClickListener(v -> {
                e.on = visSw.isChecked();
                if (onDropCommit != null) {
                    onDropCommit.run();
                }
            });
            LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(26));
            swlp.leftMargin = ui.dp(6);
            row.addView(visSw, swlp);

            // 六点拖动手柄
            GripView grip = new GripView(act, ui.col(M3.ON_SURFACE_VARIANT));
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ui.dp(32), ui.dp(40));
            glp.leftMargin = ui.dp(6);
            grip.setContentDescription("按住拖动排序：" + e.title);
            grip.setOnTouchListener((v, ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    try {
                        v.startDragAndDrop(ClipData.newPlainText("menu-item", e.key),
                                new View.DragShadowBuilder(row), e.key, 0);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                return false;
            });
            row.addView(grip, glp);

            if (i > 0) {
                View div = new View(act);
                div.setBackgroundColor(dark ? ui.col(M3.OUTLINE_VARIANT) : 0xFFF0EFEA);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                dlp.leftMargin = ui.dp(12);
                editCard.addView(div, dlp);
            }
            editCard.addView(row);
        }

        // 拖拽落点监听（只处理一次：子 View 也挂同一个监听器但只由 editCard 统一处理 Y 计算）
        final View.OnDragListener dl = new View.OnDragListener() {
            int lastHover = -2;

            private void clearHl() {
                for (int k = 0; k < editCard.getChildCount(); k++) {
                    View c = editCard.getChildAt(k);
                    Object tg = c.getTag();
                    if (tg instanceof String && !"LOCKED".equals(tg)) {
                        c.setBackground(null);
                    }
                }
            }

            private int targetModelIndex(float localY) {
                // 遍历子 View，找到第一个中心点比 localY 靠下的可排序行
                int modelIdx = 0;
                for (int k = 0; k < editCard.getChildCount(); k++) {
                    View c = editCard.getChildAt(k);
                    Object tg = c.getTag();
                    if (!(tg instanceof String) || "LOCKED".equals(tg)) {
                        continue;
                    }
                    float mid = c.getTop() + c.getHeight() / 2f;
                    if (localY < mid) {
                        return modelIdx;
                    }
                    modelIdx++;
                }
                return modelIdx;
            }

            @Override
            public boolean onDrag(View v, DragEvent ev) {
                switch (ev.getAction()) {
                    case DragEvent.ACTION_DRAG_STARTED:
                        return ev.getLocalState() instanceof String;
                    case DragEvent.ACTION_DRAG_ENTERED:
                    case DragEvent.ACTION_DRAG_LOCATION: {
                        float yInCard = ev.getY();
                        if (v != editCard) {
                            // 把监听器挂到 editCard 上，Y 坐标以 editCard 为准
                            int[] locC = new int[2];
                            int[] locV = new int[2];
                            editCard.getLocationOnScreen(locC);
                            v.getLocationOnScreen(locV);
                            yInCard = ev.getY() + (locV[1] - locC[1]);
                        }
                        int t = targetModelIndex(yInCard);
                        if (t != lastHover) {
                            lastHover = t;
                            clearHl();
                            // 找到第 t 个可排序行（model 下标 t）高亮提示插在它前面
                            int seen = 0;
                            for (int k = 0; k < editCard.getChildCount(); k++) {
                                View c = editCard.getChildAt(k);
                                Object tg = c.getTag();
                                if (tg instanceof String && !"LOCKED".equals(tg)) {
                                    if (seen == t) {
                                        c.setBackground(ui.round(0xFFDCE9FF, 10f));
                                        break;
                                    }
                                    seen++;
                                }
                            }
                        }
                        return true;
                    }
                    case DragEvent.ACTION_DROP: {
                        Object ls = ev.getLocalState();
                        clearHl();
                        if (!(ls instanceof String)) {
                            return true;
                        }
                        String key = (String) ls;
                        int from = -1;
                        for (int i = 0; i < model.size(); i++) {
                            if (model.get(i).key.equals(key)) {
                                from = i;
                                break;
                            }
                        }
                        if (from < 0) {
                            return true;
                        }
                        float yInCard = ev.getY();
                        if (v != editCard) {
                            int[] locC = new int[2];
                            int[] locV = new int[2];
                            editCard.getLocationOnScreen(locC);
                            v.getLocationOnScreen(locV);
                            yInCard = ev.getY() + (locV[1] - locC[1]);
                        }
                        int to = targetModelIndex(yInCard);
                        Entry moved = model.remove(from);
                        if (from < to) {
                            to--;
                        }
                        if (to < 0) {
                            to = 0;
                        }
                        if (to > model.size()) {
                            to = model.size();
                        }
                        model.add(to, moved);
                        if (onDropCommit != null) {
                            onDropCommit.run();
                        }
                        lastHover = -2;
                        return true;
                    }
                    case DragEvent.ACTION_DRAG_ENDED:
                        clearHl();
                        lastHover = -2;
                        return true;
                    default:
                        return true;
                }
            }
        };
        editCard.setOnDragListener(dl);
        for (int k = 0; k < editCard.getChildCount(); k++) {
            Object tg = editCard.getChildAt(k).getTag();
            if (tg instanceof String && !"LOCKED".equals(tg)) {
                editCard.getChildAt(k).setOnDragListener(dl);
            }
        }
    }

    // ------------------------------------------------------------------
    // 数据模型：候选池 + 默认顺序 + 持久化
    // ------------------------------------------------------------------

    private static Map<String, Entry> buildPool(Activity act) {
        Map<String, Entry> pool = new LinkedHashMap<>();
        pool.put(K_CONSOLE, mk(K_CONSOLE, "打开控制后台", "控制后台", "网页完整功能",
                R.drawable.ic_monitor_cog, null));
        pool.put(K_SETTINGS, mk(K_SETTINGS, "设置", "设置", "全部功能入口",
                R.drawable.ic_settings, null));
        pool.put(K_KEEPALIVE, mk(K_KEEPALIVE, "后台保活中心", "保活中心", "防杀后台守护",
                R.drawable.ic_shield_check, null));

        List<MenuAllSheet.Item> cat = MenuAllSheet.catalog(act);
        for (MenuAllSheet.Item it : cat) {
            if (it == null || it.key == null || pool.containsKey(it.key) || K_DONATE.equals(it.key)) {
                continue;
            }
            String title = it.title == null ? it.key : it.title;
            String sub = MenuAllSheet.desc(it.key);
            String tileSub = shortSub(sub);
            String shortT = title.length() > 6 ? title.substring(0, 6) : title;
            pool.put(it.key, mk(it.key, title, shortT, tileSub, it.icon, it));
        }
        return pool;
    }

    private static Entry mk(String key, String title, String shortT, String tileSub,
                            int icon, MenuAllSheet.Item item) {
        Entry e = new Entry();
        e.key = key;
        e.title = title;
        e.shortTitle = shortT;
        e.tileSub = tileSub;
        e.icon = icon != 0 ? icon : R.drawable.ic_package;
        e.item = item;
        e.on = true;
        return e;
    }

    private static String shortSub(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        String t = s.trim();
        int cut = t.indexOf('：');
        if (cut < 0) {
            cut = t.indexOf('，');
        }
        if (cut < 0) {
            cut = t.indexOf('(');
        }
        if (cut > 0) {
            t = t.substring(0, cut);
        }
        return t.length() > 10 ? t.substring(0, 10) : t;
    }

    /** 默认可见顺序：前 4 个常用进宫格，其余跟用户原来在「自定义菜单」里勾选的项对齐。 */
    private static List<Entry> defaultOrder(Activity act, Map<String, Entry> pool) {
        List<Entry> out = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        addDef(out, used, pool, K_CONSOLE, true);
        addDef(out, used, pool, K_SETTINGS, true);
        addDef(out, used, pool, K_KEEPALIVE, true);
        addDef(out, used, pool, K_TOOLBOX, true);
        for (MenuAllSheet.Item it : MenuAllSheet.menuExtras(act)) {
            if (it != null && it.key != null) {
                addDef(out, used, pool, it.key, true);
            }
        }
        // 其余候选默认不显示（on=false），放在列表底部供用户在自定义布局里打开
        for (Entry p : pool.values()) {
            if (!used.contains(p.key)) {
                Entry c = p.copy();
                c.on = false;
                out.add(c);
                used.add(p.key);
            }
        }
        return out;
    }

    private static void addDef(List<Entry> out, Set<String> used, Map<String, Entry> pool,
                               String key, boolean on) {
        Entry p = pool.get(key);
        if (p != null && !used.contains(key)) {
            Entry c = p.copy();
            c.on = on;
            out.add(c);
            used.add(key);
        }
    }

    private static List<Entry> loadLayout(Activity act, Map<String, Entry> pool) {
        String json = Prefs.menuLayoutV2(act);
        if (json == null || json.isEmpty()) {
            return defaultOrder(act, pool);
        }
        try {
            JSONArray arr = new JSONArray(json);
            List<Entry> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String k = o.optString("k", "");
                Entry p = pool.get(k);
                if (p != null && !seen.contains(k) && !K_DONATE.equals(k)) {
                    Entry c = p.copy();
                    c.on = o.optBoolean("on", true);
                    out.add(c);
                    seen.add(k);
                }
            }
            if (out.isEmpty()) {
                return defaultOrder(act, pool);
            }
            // 候选池里新增的项（例如后续版本加的「工具箱」）补上，默认不打扰（已勾过则在 menuExtra 里）
            Set<String> extras = Prefs.menuExtra(act);
            for (Entry p : pool.values()) {
                if (!seen.contains(p.key)) {
                    Entry c = p.copy();
                    c.on = extras.contains(p.key);
                    out.add(c);
                }
            }
            return out;
        } catch (Throwable t) {
            return defaultOrder(act, pool);
        }
    }

    private static void saveLayout(Activity act, List<Entry> model) {
        JSONArray arr = new JSONArray();
        Set<String> extraKeys = new LinkedHashSet<>();
        for (Entry e : model) {
            try {
                JSONObject o = new JSONObject();
                o.put("k", e.key);
                o.put("on", e.on);
                arr.put(o);
                boolean isBuiltIn = K_CONSOLE.equals(e.key) || K_SETTINGS.equals(e.key)
                        || K_KEEPALIVE.equals(e.key);
                if (e.on && !isBuiltIn) {
                    extraKeys.add(e.key);
                }
            } catch (Throwable ignored) {
            }
        }
        Prefs.setMenuLayoutV2(act, arr.toString());
        // 同步旧的「自定义菜单」勾选集合，两边保持一致不打架
        Prefs.setMenuExtra(act, extraKeys);
    }

    // ------------------------------------------------------------------
    // 视觉小件与配色
    // ------------------------------------------------------------------

    private static int paperBg(Activity act, Ui ui, boolean dark) {
        return dark ? ui.pageBg() : 0xFFF6F5F1;
    }

    private static int cardFill(Ui ui, boolean dark) {
        return dark ? ui.col(M3.SURFACE_CONTAINER_LOW) : 0xFFFFFFFF;
    }

    private static LinearLayout iconBox(Ui ui, Entry e, int colorSeed, boolean dark,
                                        int boxDp, int iconDp) {
        int pairIdx;
        switch (e.key) {
            case K_CONSOLE:
                pairIdx = 0;
                break;
            case K_SETTINGS:
                pairIdx = 1;
                break;
            case K_KEEPALIVE:
                pairIdx = 2;
                break;
            case K_TOOLBOX:
                pairIdx = 3;
                break;
            default:
                pairIdx = Math.abs(colorSeed % SOFT_LIGHT.length);
                break;
        }
        int bg = dark ? SOFT_DARK[pairIdx][0] : SOFT_LIGHT[pairIdx][0];
        int fg = dark ? SOFT_DARK[pairIdx][1] : SOFT_LIGHT[pairIdx][1];

        LinearLayout box = new LinearLayout(ui.ctx);
        box.setGravity(Gravity.CENTER);
        box.setBackground(ui.round(bg, boxDp * 0.3f));
        ImageView ic = ui.icon(e.icon, M3.ON_SURFACE, iconDp);
        ic.setColorFilter(fg);
        box.addView(ic, new LinearLayout.LayoutParams(ui.dp(iconDp), ui.dp(iconDp)));
        return box;
    }

    private static boolean switchState(Activity act, String key) {
        switch (key) {
            case "lan":
                return Prefs.lan(act);
            case "haptic":
                return Prefs.hapticOn(act);
            case "webbrowser":
                return Prefs.backendInBrowser(act);
            case "hiderecent":
                return Prefs.hideFromRecents(act);
            case "dashboard":
                return Prefs.dashboardActive(act);
            default:
                return false;
        }
    }

    private static void handleSwitch(Activity act, Ui ui,
                                     Host host, Dialog dialog,
                                     MenuAllSheet.Item it, Toggle sw) {
        String key = it.key;
        if ("lan".equals(key)) {
            if (Prefs.dashboardActive(act)) {
                sw.setChecked(false);
                toastQuiet(act, "看板模式只读，不能修改网关设置");
                return;
            }
            boolean now = !Prefs.lan(act);
            LanSync.set(act, now);
            try {
                SkillMcp.sync(act);
            } catch (Throwable ignored) {
            }
            sw.setChecked(now);
            toastQuiet(act, now ? "已开启局域网共享，正在重启网关生效" : "已关闭局域网共享，正在重启网关生效");
            act.getWindow().getDecorView().postDelayed(
                    () -> GatewayService.restart(act), 900);
            return;
        }
        if ("haptic".equals(key)) {
            boolean now = !Prefs.hapticOn(act);
            Prefs.setHapticOn(act, now);
            sw.setChecked(now);
            if (now) {
                Motion.haptic(sw);
            }
            return;
        }
        if ("webbrowser".equals(key)) {
            boolean now = !Prefs.backendInBrowser(act);
            Prefs.setBackendInBrowser(act, now);
            sw.setChecked(now);
            toastQuiet(act, now ? "已开启：控制后台改用系统浏览器打开" : "已关闭：控制后台在 App 内打开");
            return;
        }
        if ("hiderecent".equals(key)) {
            boolean now = !Prefs.hideFromRecents(act);
            Prefs.setHideFromRecents(act, now);
            NativeHome.applyHideFromRecents(act, now);
            sw.setChecked(now);
            return;
        }
        if ("dashboard".equals(key)) {
            if (Prefs.dashboardActive(act)) {
                sw.setChecked(false);
                Prefs.setDashboardMode(act, false);
                toastQuiet(act, "正在关闭看板模式，返回本机模式…");
                dialog.dismiss();
                AppRestart.restart(act);
            } else {
                sw.setChecked(false);
                dialog.dismiss();
                DashboardSheet.show(act, ui, host);
            }
            return;
        }
        dialog.dismiss();
        host.onMenuAction(it.group, it.index, it.actionTitle);
    }

    /** 六点拖动手柄圆点（自绘，避免 6 个 View 子项）。 */
    private static final class GripView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        GripView(Activity act, int color) {
            super(act);
            p.setColor(color);
            p.setAlpha(170);
            d = act.getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = 1.8f * d;
            for (int row = -1; row <= 1; row++) {
                cv.drawCircle(cx - 3f * d, cy + row * 6f * d, r, p);
                cv.drawCircle(cx + 3f * d, cy + row * 6f * d, r, p);
            }
        }
    }

    /** 小锁图标（编辑态锁定行右侧用）。 */
    private static final class LockIconView extends View {
        private final int color;
        private final float d;

        LockIconView(Activity act, int color) {
            super(act);
            this.color = color;
            d = act.getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onDraw(Canvas cv) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(color);
            p.setStyle(Paint.Style.FILL);
            float w = getWidth(), h = getHeight();
            RectF body = new RectF(w * 0.2f, h * 0.44f, w * 0.8f, h * 0.9f);
            cv.drawRoundRect(body, 2.5f * d, 2.5f * d, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f * d);
            RectF shackle = new RectF(w * 0.31f, h * 0.12f, w * 0.69f, h * 0.62f);
            cv.drawArc(shackle, 180f, 180f, false, p);
        }
    }
}
