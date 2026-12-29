package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 界面主题：明暗模式 + 界面风格，选中立刻整页重建。
 *
 * <p>为什么单独做一个面板而不是塞进设置页：设置页那套是
 * 「改完点保存 → 重启进程」的重流程，而主题是随点随看的，混在一起会让
 * 用户以为还得点保存。这里选完直接 {@code recreate()}，一秒钟看到效果。
 *
 * <p>风格预览是用当前主题的令牌临时画的一小块样品，不是截图 —— 所以
 * 深浅色切换时预览也跟着变，不会出现「预览是深色、界面变浅色」的错位。
 */
final class ThemeSheet {

    private ThemeSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        // 供点击回调先关掉本弹窗，再交给 ThemeSwitch 做「淡出→重建→淡入」，
        // 不然弹窗会一直盖在淡出动画上面，看起来还是「啪一下变了」。
        final Dialog[] dlgHolder = new Dialog[1];
        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = ui.dp(18);
        root.setPadding(pad, ui.dp(8), pad, pad);
        scroll.addView(root, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        root.addView(ui.text("界面主题", Ui.SP_SUBTITLE, M3.ON_SURFACE, true));

        TextView intro = ui.text("选完立刻生效，不用重启。"
                        + "「玻璃」是当前的样子，「原版」是最早那版整卡布局，"
                        + "「仪器」是近黑底、炭灰发丝面板、等宽读数的仪器盘风，"
                        + "「天光」是冷调灰蓝底配亮蓝强调、数字更醒目的清爽款。"
                        + "「仪器」「墨」是固定暗色，不受下面「明暗」设置影响。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        intro.setLineSpacing(ui.dp(2), 1f);
        intro.setLayoutParams(ui.matchWrap(10));
        root.addView(intro);

        // ---- 零、界面模式（切换需冷重启 App） ----
        root.addView(ui.groupTitle(R.drawable.ic_layout_dashboard, "界面模式"));
        final boolean curMinimal = Prefs.minimalMode(act);
        TextView modeDesc = ui.text(
                "完整模式：保留全部页面和主题配色。\n"
                        + "极简模式：独立四页界面（概览 / 路由 / 用量 / 请求），其余功能在右上角菜单里。\n"
                        + "切换后会自动重启 App 生效。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        modeDesc.setLineSpacing(ui.dp(2), 1f);
        modeDesc.setLayoutParams(ui.matchWrap(10));
        root.addView(modeDesc);

        LinearLayout appModeRow = ui.row();
        appModeRow.setLayoutParams(ui.matchWrap(10));
        String[] appModeNames = {"完整模式", "极简模式"};
        for (int i = 0; i < 2; i++) {
            final boolean wantMinimal = i == 1;
            final String modeName = appModeNames[i];
            boolean on = curMinimal == wantMinimal;
            final TextView chip = optionButton(ui, appModeNames[i], on);
            LinearLayout.LayoutParams lp = ui.wrap();
            if (i > 0) {
                lp.leftMargin = ui.dp(8);
            }
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (curMinimal == wantMinimal) {
                        return;
                    }
                    // 切换界面模式要冷重启 App：先确认，避免误触丢失未保存输入
                    new AlertDialog.Builder(act)
                            .setTitle(I18n.t("切换到" + modeName + "？"))
                            .setMessage(I18n.t("切换后会自动重启 App 生效。"))
                            .setPositiveButton(I18n.t("切换并重启"), (d, w) -> {
                                Prefs.setMinimalMode(act, wantMinimal);
                                if (dlgHolder[0] != null) {
                                    dlgHolder[0].dismiss();
                                }
                                I18n.toast(act, "正在重启 App 以应用界面模式…",
                                        Toast.LENGTH_SHORT).show();
                                AppRestart.restart(act);
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                }
            });
            appModeRow.addView(chip);
        }
        root.addView(appModeRow);
        if (curMinimal) {
            TextView mHint = ui.text("当前是极简模式：使用独立配色，下方「界面风格」对它不生效；「明暗」仍然有效。",
                    11, M3.ON_SURFACE_VARIANT, false);
            mHint.setLayoutParams(ui.matchWrap(4));
            root.addView(mHint);
        }

        // ---- 一、明暗 ----
        root.addView(ui.groupTitle(R.drawable.ic_battery, "明暗"));

        LinearLayout modeRow = ui.row();
        modeRow.setLayoutParams(ui.matchWrap(12));
        final int curMode = Prefs.themeMode(act);
        String[] modeNames = {"跟随系统", "深色", "浅色"};
        for (int i = 0; i < 3; i++) {
            final int mode = i;
            boolean on = curMode == mode;
            final TextView chip = optionButton(ui, modeNames[i], on);
            LinearLayout.LayoutParams lp = ui.wrap();
            if (i > 0) {
                lp.leftMargin = ui.dp(8);
            }
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (mode == Prefs.themeMode(act)) {
                        return;
                    }
                    Prefs.setThemeMode(act, mode);
                    if (dlgHolder[0] != null) {
                        dlgHolder[0].dismiss();
                    }
                    ThemeSwitch.recreate(act);
                }
            });
            modeRow.addView(chip);
        }
        root.addView(modeRow);

        // 当前主题是固定暗色时，「明暗」对它无效——给一句提示，免得用户点了没反应以为坏了。
        if (M3.theme(act).fixedDark) {
            TextView mHint = ui.text("当前「" + M3.theme(act).name
                            + "」是固定暗色，明暗设置对它无效（切到玻璃/原版/天光才生效）",
                    11, M3.ON_SURFACE_VARIANT, false);
            mHint.setLayoutParams(ui.matchWrap(4));
            root.addView(mHint);
        }

        // ---- 二、风格 ----
        root.addView(ui.groupTitle(R.drawable.ic_layout_dashboard, "界面风格"));

        final int cur = M3.themeIndex(act);
        for (int i = 0; i < M3.THEMES.length; i++) {
            final int index = i;
            root.addView(themeRow(act, ui, M3.THEMES[i], cur == i, new Runnable() {
                @Override
                public void run() {
                    if (index == M3.themeIndex(act)) {
                        return;
                    }
                    M3.setThemeIndex(act, index);
                    if (dlgHolder[0] != null) {
                        dlgHolder[0].dismiss();
                    }
                    ThemeSwitch.recreate(act);
                }
            }));
        }

        TextView foot = ui.text("主题只管观感和排版，不影响网关、数据和任何功能设置。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        foot.setLineSpacing(ui.dp(2), 1f);
        LinearLayout.LayoutParams flp = ui.matchWrap(0);
        flp.topMargin = ui.dp(12);
        foot.setLayoutParams(flp);
        root.addView(foot);

        // ---- 三、自定义界面（HTML 主题包，实验性） ----
        root.addView(ui.groupTitle(R.drawable.ic_layout_dashboard, "自定义界面（HTML）"));
        TextView customDesc = ui.text(
                "会写 HTML/CSS 的可以把主页 5 个页面（含顶栏和底栏）换成自己做的主题包（实验性）。"
                        + "菜单、设置等页面保持原生，不受影响。\n"
                        + "主题包 = 一个 zip，里面放 index.html 和它用到的文件；"
                        + "页面里用 window.magpie.request('/api/…') 读 Magpie 的数据。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        customDesc.setLineSpacing(ui.dp(1), 1f);
        customDesc.setLayoutParams(ui.matchWrap(8));
        root.addView(customDesc);
        if (HtmlTheme.installed(act)) {
            TextView saved = ui.text("已保存的主题包：" + HtmlTheme.name(act) + "（不用重新导入）",
                    Ui.SP_CAPTION, M3.TERTIARY, false);
            saved.setLayoutParams(ui.matchWrap(6));
            root.addView(saved);
            TextView contBtn = optionButton(ui, "继续使用自定义界面", true);
            contBtn.setOnClickListener(v -> {
                if (dlgHolder[0] != null) {
                    dlgHolder[0].dismiss();
                }
                HtmlTheme.setActive(act, true);
                ThemeSwitch.recreate(act);
            });
            root.addView(contBtn, ui.matchWrap(6));
        }
        TextView customBtn = optionButton(ui, "自定义界面（HTML 主题包）…", false);
        customBtn.setOnClickListener(v -> {
            if (dlgHolder[0] != null) {
                dlgHolder[0].dismiss();
            }
            HtmlTheme.showDialog(act, ui);
        });
        root.addView(customBtn, ui.matchWrap(6));

        // 关闭按钮放在内容末尾（不再用 AlertDialog 底部按钮栏）：
        // 内容较高时底部按钮会被窗口边缘裁掉一半，放进滚动内容里就不会裁切。
        LinearLayout closeRow = ui.row();
        closeRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = ui.dp(16);
        closeRow.setLayoutParams(crlp);
        TextView closeBtn = optionButton(ui, "关闭", false);
        closeBtn.setOnClickListener(v -> {
            if (dlgHolder[0] != null) {
                dlgHolder[0].dismiss();
            }
        });
        closeRow.addView(closeBtn);
        root.addView(closeRow);

        // 全屏：外层容器铺满整屏（状态栏 → 导航条），内容区可滚动。
        LinearLayout screen = new LinearLayout(act);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(ui.pageBg());
        screen.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        dlg.setContentView(screen);
        dlgHolder[0] = dlg;
        try {
            Window w = dlg.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(ui.pageBg()));
                w.setGravity(Gravity.TOP);
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
            }
        } catch (Exception ignored) {
        }
        Ui.setupImmersiveDialog(dlg, ui);
        dlg.show();
        Ui.installDialogInsets(screen, ui, 0, 0, 0);
    }

    /** 面板里的选项按钮：带描边和轻微阴影，按下有缩放，不再像平铺色片。 */
    private static TextView optionButton(Ui ui, String label, boolean on) {
        TextView chip = ui.text(label, Ui.SP_BODY_LG,
                on ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE, true);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), ui.dp(10));
        int fill = ui.col(on ? M3.PRIMARY_CONTAINER : M3.SURFACE_CONTAINER_HIGHEST);
        int stroke = ui.col(on ? M3.PRIMARY : M3.OUTLINE);
        chip.setBackground(ui.roundStroke(fill, 14f, stroke, on ? 1.5f : 1f));
        chip.setElevation(ui.dp(on ? 2 : 1));
        chip.setClickable(true);
        chip.setFocusable(true);
        Motion.press(chip);
        return chip;
    }

    /** 一套主题的选择行：左边名称+说明，右边一块真实令牌画出来的样品。 */
    private static View themeRow(Activity act, Ui ui, final M3.Theme theme,
                                 boolean on, final Runnable pick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = on
                ? ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), ui.style.innerRadius,
                ui.col(M3.PRIMARY), ui.style.borderWidth)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOW), ui.style.innerRadius,
                ui.col(M3.OUTLINE_VARIANT), ui.style.borderWidth);
        ui.clickable(row, bg);
        row.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = ui.dp(8);
        row.setLayoutParams(rlp);

        LinearLayout texts = ui.column();
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleRow = ui.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(ui.text(theme.name, Ui.SP_TITLE,
                on ? M3.PRIMARY : M3.ON_SURFACE, true));
        if (on) {
            TextView badge = ui.pill("使用中", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
            badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(10f));
            badge.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
            LinearLayout.LayoutParams blp = ui.wrap();
            blp.leftMargin = ui.dp(8);
            titleRow.addView(badge, blp);
        }
        texts.addView(titleRow);

        TextView desc = ui.text(theme.desc, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        desc.setLineSpacing(ui.dp(1), 1f);
        desc.setLayoutParams(ui.matchWrap(0));
        texts.addView(desc);
        row.addView(texts);

        row.addView(preview(act, ui, theme));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pick.run();
            }
        });
        return row;
    }

    /**
     * 一块小样品：用目标主题自己的令牌画「页面底 + 一张卡 + 一个大数字」，
     * 圆角、描边、底色三样都能一眼看出差别。
     */
    private static View preview(Activity act, Ui ui, M3.Theme theme) {
        boolean dk = theme.fixedDark || M3.dark(act);
        final int[] t = dk ? theme.dark : theme.light;
        final M3.Style st = theme.style;

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable pageBg = new GradientDrawable();
        pageBg.setColor(t[M3.SURFACE]);
        pageBg.setCornerRadius(ui.dp(st.innerRadius));
        box.setBackground(pageBg);
        box.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        LinearLayout.LayoutParams blp = ui.wrap();
        blp.leftMargin = ui.dp(12);
        box.setLayoutParams(blp);

        // 卡内一块：卡片底色 + 该主题的描边策略
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(t[M3.SURFACE_CONTAINER_LOW]);
        cardBg.setCornerRadius(ui.dp(st.cardRadius * 0.5f));
        if (st.accentBorder) {
            cardBg.setStroke(Math.max(1, ui.dp(st.borderWidth)),
                    (t[M3.PRIMARY] & 0x00FFFFFF) | 0x52000000);
        } else {
            cardBg.setStroke(Math.max(1, ui.dp(st.borderWidth)), t[M3.OUTLINE_VARIANT]);
        }
        LinearLayout card = new LinearLayout(act);
        card.setBackground(cardBg);
        card.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        if (st.elevationDp > 0) {
            card.setElevation(ui.dp(st.elevationDp * 0.5f));
        }

        TextView num = new TextView(act);
        num.setText(I18n.t("93.6"));
        num.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13f));
        num.setTextColor(t[M3.ON_SURFACE]);
        num.setIncludeFontPadding(false);
        num.setTypeface(num.getTypeface(), android.graphics.Typeface.BOLD);
        if (st.monoNum) {
            num.setFontFeatureSettings("tnum");
        }
        card.addView(num);
        box.addView(card);

        // 第二块：卡内块底色，用来体现「三档底色」的第三层
        LinearLayout chip = new LinearLayout(act);
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(t[M3.SURFACE_CONTAINER_HIGH]);
        chipBg.setCornerRadius(ui.dp(st.innerRadius * 0.5f));
        chip.setBackground(chipBg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(5));
        clp.topMargin = ui.dp(4);
        box.addView(chip, clp);

        // 预览是装饰样品：读屏只读主题行本身，不要逐字念「93.6」
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return box;
    }
}
