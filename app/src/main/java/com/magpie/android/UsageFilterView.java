package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/**
 * 用量/概览两页共用的「周期胶囊条 + 供应商/模型下拉筛选」构建工具，以及
 * usageFiltered 结果 → 类 /api/usage 形状的适配。
 */
final class UsageFilterView {

    static final String[][] PERIODS = {
            {"today", "今天"},
            {"last:24h0m0s", "24 小时"},
            {"7d", "7 天"},
            {"30d", "30 天"},
            {"all", "全部"},
    };

    /** 每个周期一个固定色相（今天蓝 / 24h 青 / 7天绿 / 30天金 / 全部紫）。 */
    private static final int[] PERIOD_HUES = {
            Pastel.SKY, Pastel.TEAL, Pastel.MINT, Pastel.SAND, Pastel.VIOLET,
    };

    /** 胶囊上的短标签（只影响显示，value 不动）。 */
    private static String periodShortLabel(String value) {
        switch (value) {
            case "today": return "今";
            case "last:24h0m0s": return "24";
            case "7d": return "7";
            case "30d": return "30";
            case "all": return "全";
            default: return value;
        }
    }

    /**
     * 轨道式周期条的标签：用设计稿 magpie-fi.html 的写法（今天 / 24 时 / 7 天 / 30 天 / 全部）。
     *
     * <p>和 {@link #periodShortLabel} 分开是因为轨道式每项等分也有约 70dp，
     * 放得下完整文案；胶囊式要挤图标+描边，只能用单字。
     * 注意「24 时」不是 PERIODS 里的「24 小时」——三个字符会顶到边缘被省略。
     */
    private static String periodTrackLabel(String value) {
        switch (value) {
            case "today": return "今天";
            case "last:24h0m0s": return "24 时";
            case "7d": return "7 天";
            case "30d": return "30 天";
            case "all": return "全部";
            default: return value;
        }
    }

    private static int periodHue(String value) {
        for (int i = 0; i < PERIODS.length; i++) {
            if (PERIODS[i][0].equals(value)) {
                return PERIOD_HUES[i];
            }
        }
        return Pastel.TEAL;
    }

    /** 周期 → 左侧小图标。 */
    private static int periodIcon(String value) {
        switch (value) {
            case "today":
                return R.drawable.ic_period_today;
            case "last:24h0m0s":
                return R.drawable.ic_period_24h;
            case "7d":
                return R.drawable.ic_period_7d;
            case "30d":
                return R.drawable.ic_period_30d;
            case "all":
                return R.drawable.ic_period_all;
            default:
                return R.drawable.ic_period_today;
        }
    }

    private UsageFilterView() {
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 周期胶囊条：自适应（宽屏自然宽度、窄屏等分不溢出）。 */
    static View periodBar(Activity host, Ui ui, String current, Consumer<String> onPick) {
        return trackPeriodBar(host, ui, current, onPick);
    }

    /**
     * 轨道式周期条：整条是一块浅色凹槽（SURFACE_VARIANT + 16dp 圆角），
     * 选中的那项托一颗白色圆角滑块浮起来，未选中的只有灰字。
     *
     * <p>照设计稿 magpie-fi.html 的 .timebar：那边是「一块 #E7EBF2 的轨道 + 一个
     * 绝对定位的白色 .timebar__thumb」。这里不做滑动动画（Android 原生要上自定义
     * onLayout 才顺），改成每项各自挂白色底——落定后的观感和设计稿一致。
     * 文案用完整标签（今天 / 24 时 / 7 天 / 30 天 / 全部），不是简写，
     * 因为轨道式比胶囊式省横向空间。
     */
    private static View trackPeriodBar(Activity host, Ui ui, String current,
                                       Consumer<String> onPick) {
        if (ui.polished) {
            return polishedPeriodBar(host, ui, current, onPick);
        }
        // U04：字大时先隐去 14dp 图标，把宽度让给文字；仍放不下就整条横向滚动。
        final boolean bigText = ui.textScale >= 1.2f
                || host.getResources().getConfiguration().screenWidthDp < 360;
        LinearLayout track = new LinearLayout(host);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setGravity(Gravity.CENTER_VERTICAL);
        track.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int pad = ui.dp(4);
        track.setPadding(pad, pad, pad, pad);
        // 凹槽：底色 SURFACE_VARIANT + 顶部 3dp 内阴影（设计稿把这一行称作「灵魂」）。
        // 全部主题共用这套结构，只把填充/阴影/圆角换成当前主题自己的：
        // 浅色主题内阴影用 on-surface 的淡色，深色主题用黑色（浅色描边在暗底上会发脏）。
        final boolean dk = M3.dark(host);
        int shade = dk ? 0x33000000 : ((ui.col(M3.ON_SURFACE) & 0x00FFFFFF) | 0x12000000);
        final float trackR = ui.style.cardRadius;
        final float thumbR = ui.style.innerRadius;
        // 滑块：浅色用最亮一档（纯白），深色用 CONTAINER_HIGHEST（比 SURFACE_VARIANT 亮一档），
        // 这样「浮起来的那格」在两种明暗下都比凹槽更亮。
        final int thumbFill = ui.col(dk ? M3.SURFACE_CONTAINER_HIGHEST : M3.SURFACE_CONTAINER_LOWEST);
        track.setBackground(new InsetTrackDrawable(
                ui.col(M3.SURFACE_VARIANT), shade, trackR, 3f,
                host.getResources().getDisplayMetrics().density));

        final List<LinearLayout> items = new ArrayList<>();
        final List<android.widget.ImageView> icons = new ArrayList<>();
        final List<TextView> labels = new ArrayList<>();
        final List<String> vals = new ArrayList<>();
        final String[] sel = {current == null ? "" : current};
        // 设计稿 --ink3 介于 ON_SURFACE_VARIANT 和 OUTLINE 之间，取两者中点最接近 #6b7a90
        final int idleInk = Ui.blend(ui.col(M3.ON_SURFACE_VARIANT), ui.col(M3.OUTLINE), 0.5f);

        final Runnable restyle = () -> {
            for (int i = 0; i < items.size(); i++) {
                boolean on = vals.get(i).equals(sel[0]);
                labels.get(i).setTextColor(on ? ui.col(M3.ON_SURFACE) : idleInk);
                android.widget.ImageView iv = icons.get(i);
                if (iv != null) {
                    // 未选中 .7 透明度，选中不透明并转主色（设计稿 .timebar__item svg）
                    iv.setAlpha(on ? 1f : 0.7f);
                    iv.setColorFilter(on ? ui.col(M3.PRIMARY) : idleInk,
                            android.graphics.PorterDuff.Mode.SRC_IN);
                }
                LinearLayout item = items.get(i);
                if (on) {
                    item.setBackground(ui.round(thumbFill, thumbR));
                    // 滑块阴影：0 1px 2px rgba(16,24,40,.09) + 0 8px 18px -10px rgba(16,24,40,.35)
                    item.setElevation(ui.dp(2));
                    if (android.os.Build.VERSION.SDK_INT >= 28) {
                        item.setOutlineAmbientShadowColor(0x2E101828);
                        item.setOutlineSpotShadowColor(0x59101828);
                    }
                } else {
                    item.setBackground(null);
                    item.setElevation(0);
                }
            }
        };

        for (String[] opt : PERIODS) {
            final String value = opt[0];
            // 图标和文字放进一个横向 LinearLayout 里整体居中。
            // 之前用 TextView 的 compoundDrawable + Gravity.CENTER：Android 会先把
            // 文字在「扣掉 drawable 宽度后的区域」里居中，图标却钉在那个区域的左边缘，
            // 于是等分后每项都变成「图标贴左、文字居中」，中间空一大段。
            LinearLayout item = new LinearLayout(host);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER);
            if (bigText) {
                item.setPadding(ui.dp(8), 0, ui.dp(8), 0);
                item.setMinimumWidth(Math.max(ui.dp(48), Math.round(48f * ui.density)));
            }

            android.widget.ImageView iv = null;
            if (!bigText) {
                iv = ui.icon(periodIcon(value), M3.ON_SURFACE_VARIANT, 14f);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        ui.dp(14), ui.dp(14));
                ilp.rightMargin = ui.dp(4); // 设计稿 gap:5px
                item.addView(iv, ilp);
            }

            TextView label = ui.text(periodTrackLabel(value), 12.5f, M3.ON_SURFACE_VARIANT, false);
            // 设计稿 font-weight:600；Android 的 bold=true 是 700 偏重、false 是 400 偏细，
            // sans-serif-medium(500) 最接近。
            label.setTypeface(Ui.sansTypeface(false));
            label.setSingleLine(true);
            label.setMaxLines(1);
            label.setIncludeFontPadding(false);
            item.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(v -> {
                if (value.equals(sel[0])) {
                    return;
                }
                sel[0] = value;
                restyle.run();
                if (onPick != null) {
                    onPick.accept(value);
                }
            });
            LinearLayout.LayoutParams lp = bigText
                    ? new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(36))
                    : new LinearLayout.LayoutParams(0, ui.dp(36), 1f);
            if (items.size() > 0) {
                lp.leftMargin = ui.dp(2); // 设计稿 gap:2px
            }
            track.addView(item, lp);
            items.add(item);
            icons.add(iv);
            labels.add(label);
            vals.add(value);
        }
        restyle.run();

        // 左右留 14dp，和下面 dropdownRow 的白条同一条竖线。
        // 之前轨道是 MATCH_PARENT 直接塞进页面，左右顶到屏幕边，
        // 而筛选条内缩 14dp，两条控件左边缘差一截（用户实测「没和下面的一起对齐」）。
        LinearLayout holder = new LinearLayout(host);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(2));
        if (bigText) {
            // 隐去图标后仍放不下（160% 英文）：整条横向滚动，不截字。
            HorizontalScrollView hs = new HorizontalScrollView(host);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setFillViewport(true);
            hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
            hs.addView(track, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            holder.addView(hs, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            holder.addView(track, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return holder;
    }

    /** 两个下拉：供应商 + 模型（圆角带边框 + ▾）。 */
    static View dropdownRow(final Activity host, final Ui ui,
                            final String provAllLabel, String curProvider, List<String> provOptions,
                            Consumer<String> onProvider,
                            final String modelAllLabel, String curModel, List<String> modelOptions,
                            Consumer<String> onModel) {
        return trackDropdownRow(host, ui, provAllLabel, curProvider, provOptions, onProvider,
                modelAllLabel, curModel, modelOptions, onModel);
    }

    /**
     * 轨道式筛选条：两个下拉共处一块白色圆角条里，中间一根 1dp 竖分割线。
     *
     * <p>照设计稿 magpie-fi.html 的 .filterbar：白底 + 极淡描边 + 圆角 16dp，
     * 每个 .fbtn 左侧是 22dp 圆角的小色块托着图标，右侧一个 chevron。
     * 原来那版是两颗各自带色相的胶囊（供应商淡紫 / 模型紫），观感偏重，
     * 一屏里和上面的周期条抢注意力，所以这里收成一条。
     */
    private static View trackDropdownRow(final Activity host, final Ui ui,
                                         final String provAllLabel, String curProvider,
                                         List<String> provOptions, final Consumer<String> onProvider,
                                         final String modelAllLabel, String curModel,
                                         List<String> modelOptions, final Consumer<String> onModel) {
        if (ui.polished) {
            return polishedDropdownRow(host, ui, provAllLabel, curProvider, provOptions, onProvider,
                    modelAllLabel, curModel, modelOptions, onModel);
        }
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(ui.dp(16), ui.dp(2), ui.dp(16), ui.dp(4));

        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int bp = ui.dp(4);
        bar.setPadding(bp, bp, bp, bp);
        // 6% 的 on-surface 发丝边：设计稿 .filterbar 的 border 就是 rgba(15,23,42,.04)
        int hair = (ui.col(M3.ON_SURFACE) & 0x00FFFFFF) | 0x0F000000;
        int barFill = ui.col(M3.dark(host) ? M3.SURFACE_CONTAINER_HIGH : M3.SURFACE_CONTAINER_LOWEST);
        bar.setBackground(ui.roundStroke(barFill, ui.style.cardRadius, hair, 1f));

        View prov = trackDropdown(host, ui, "选择供应商", provAllLabel,
                curProvider, provOptions, onProvider);
        View model = trackDropdown(host, ui, "选择模型", modelAllLabel,
                curModel, modelOptions, onModel);

        if (ui.textScale > 1.2f) {
            bar.setOrientation(LinearLayout.VERTICAL);
            bar.addView(prov, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View hdiv = new View(host);
            hdiv.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
            hlp.leftMargin = ui.dp(8);
            hlp.rightMargin = ui.dp(8);
            bar.addView(hdiv, hlp);
            bar.addView(model, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            bar.addView(prov, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            View div = new View(host);
            div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    Math.max(1, ui.dp(1)), ui.dp(18));
            bar.addView(div, dlp);
            bar.addView(model, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        row.setOrientation(LinearLayout.VERTICAL);
        row.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout panel = ui.column();
        panel.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = ui.matchWrap(6);
        row.addView(panel, plp);

        final String[] openKind = {""};
        final View fProv = prov, fModel = model;
        final String fCurProv = curProvider == null ? "" : curProvider;
        final String fCurModel = curModel == null ? "" : curModel;

        final Runnable collapse = new Runnable() {
            @Override public void run() {
                openKind[0] = "";
                OutsideTapGuard.detach(host);
                panel.removeAllViews();
                panel.setVisibility(View.GONE);
                setInlineBtnOpen(fProv, false, ui);
                setInlineBtnOpen(fModel, false, ui);
            }
        };

        prov.setOnClickListener(v -> {
            if ("prov".equals(openKind[0])) {
                collapse.run();
                return;
            }
            openKind[0] = "prov";
            setInlineBtnOpen(fProv, true, ui);
            setInlineBtnOpen(fModel, false, ui);
            fillInlinePanel(host, ui, panel, "选择供应商", provAllLabel, provOptions,
                    fCurProv, onProvider, collapse);
            OutsideTapGuard.attach(host, bar, panel, collapse);
        });

        model.setOnClickListener(v -> {
            if ("model".equals(openKind[0])) {
                collapse.run();
                return;
            }
            openKind[0] = "model";
            setInlineBtnOpen(fModel, true, ui);
            setInlineBtnOpen(fProv, false, ui);
            fillInlinePanel(host, ui, panel, "选择模型", modelAllLabel, modelOptions,
                    fCurModel, onModel, collapse);
            OutsideTapGuard.attach(host, bar, panel, collapse);
        });

        return row;
    }

    /** 轨道式筛选条里的单个下拉：色块图标 + 标签 + chevron。 */
    private static View trackDropdown(final Activity host, final Ui ui, final String title,
                                      final String allLabel, String currentValue,
                                      final List<String> options, final Consumer<String> onPick) {
        String display = (currentValue == null || currentValue.isEmpty()) ? allLabel : currentValue;
        boolean isProvider = "选择供应商".equals(title);

        LinearLayout btn = new LinearLayout(host);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));

        // 已筛选态（选了具体值，不是「全部」）：图标块转主色容器、图标与文字转蓝，
        // 对应设计稿 .fbtn.is-active（#e2ecff 底 / #2e7cf6 图标 / #1f5fd0 文字）。
        boolean picked = currentValue != null && !currentValue.isEmpty();

        android.widget.FrameLayout chip = new android.widget.FrameLayout(host);
        chip.setBackground(ui.round(ui.col(picked ? M3.PRIMARY_CONTAINER : M3.SECONDARY_CONTAINER), 8f));
        android.widget.ImageView ic = ui.icon(
                isProvider ? R.drawable.ic_circle_user_round : R.drawable.ic_package,
                picked ? M3.PRIMARY : M3.SECONDARY, 13f);
        chip.addView(ic, new android.widget.FrameLayout.LayoutParams(
                ui.dp(13), ui.dp(13), Gravity.CENTER));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
        clp.rightMargin = ui.dp(8);
        btn.addView(chip, clp);

        TextView label = ui.text(display, Ui.SP_BODY_LG,
                picked ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE_VARIANT, false);
        label.setTypeface(Ui.sansTypeface(false));
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btn.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.ImageView chev = ui.icon(R.drawable.ic_chevron_down,
                picked ? M3.PRIMARY : M3.OUTLINE, 12f);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ui.dp(12), ui.dp(12));
        vlp.leftMargin = ui.dp(4);
        btn.addView(chev, vlp);

        final String curVal = currentValue == null ? "" : currentValue;
        btn.setOnClickListener(v -> showOptions(host, ui, v, title, allLabel, options, curVal, onPick));
        return btn;
    }

    private static View dropdown(final Activity host, final Ui ui, final String title,
                                 final String allLabel, String currentValue,
                                 final List<String> options, final Consumer<String> onPick) {
        String display = (currentValue == null || currentValue.isEmpty()) ? allLabel : currentValue;
        boolean isProvider = "选择供应商".equals(title);
        int hue = isProvider ? Pastel.LAVENDER : Pastel.VIOLET;
        TextView b = ui.text(display + "  \u25BE", Ui.SP_BODY, M3.ON_SURFACE, false);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        // 加深底色（0x42≈26% → 0x75≈46%），并加 1dp 同色描边，浅色背景下边界更清楚
        b.setBackground(ui.roundStroke(Pastel.fill(host, hue, 0x75), 12f,
                Pastel.fill(host, hue, 0x8C), 1f));
        // 左侧图标：供应商=人像，模型=方块，同色相
        android.graphics.drawable.Drawable ic = host.getDrawable(
                isProvider ? R.drawable.ic_circle_user_round : R.drawable.ic_package);
        if (ic != null) {
            int sz = ui.dp(14);
            ic.setBounds(0, 0, sz, sz);
            ic.setColorFilter(Pastel.fgFilter(host, hue));
            b.setCompoundDrawables(ic, null, null, null);
            b.setCompoundDrawablePadding(ui.dp(5));
        }
        final String curVal = currentValue == null ? "" : currentValue;
        b.setOnClickListener(v -> showOptions(host, ui, v, title, allLabel, options, curVal, onPick));
        return b;
    }

    /** 统一卡片式弹窗：标题 + 可滚动的选项卡片，选中项高亮（PRIMARY_CONTAINER）并打 ✓。 */
    static void showOptions(final Activity host, final Ui ui, String title, String allLabel,
                            List<String> options, String currentValue, final Consumer<String> onPick) {
        showOptions(host, ui, null, title, allLabel, options, currentValue, onPick);
    }

    /** 点筛选按钮弹出的下拉卡片：锚定在筛选框正下方（贴近点击位置，不再从底部升起）。 */
    static void showOptions(final Activity host, final Ui ui, final View anchor,
                            final String title, final String allLabel,
                            final List<String> options, final String currentValue,
                            final Consumer<String> onPick) {
        final List<String> values = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        values.add("");
        labels.add(allLabel);
        if (options != null) {
            for (String o : options) {
                if (o == null || o.isEmpty()) {
                    continue;
                }
                values.add(o);
                labels.add(o);
            }
        }
        final String cur = currentValue == null ? "" : currentValue;

        if (anchor != null) {
            PopDialogs.anchorPicker(host, ui, anchor, title, labels, values, cur, onPick);
            return;
        }

        // 兜底（无锚点时）：居中简洁卡
        final android.app.Dialog dlg = new android.app.Dialog(host, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        root.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        root.setBackground(ui.dialogBg());
        root.addView(ui.text(title, Ui.SP_TITLE, M3.ON_SURFACE, true));
        ScrollView sc = new ScrollView(host);
        LinearLayout list = ui.column();
        for (int i = 0; i < labels.size(); i++) {
            final String value = values.get(i);
            TextView row = ui.text(labels.get(i), 13, value.equals(cur) ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE, value.equals(cur));
            row.setBackground(ui.round(ui.col(value.equals(cur) ? M3.PRIMARY_CONTAINER : M3.SURFACE_CONTAINER_HIGH), 11f));
            row.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
            row.setOnClickListener(v -> {
                dlg.dismiss();
                if (onPick != null) {
                    onPick.accept(value);
                }
            });
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = ui.dp(5);
            list.addView(row, ilp);
        }
        sc.addView(list);
        root.addView(sc);
        dlg.setContentView(root);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            android.util.DisplayMetrics dm = host.getResources().getDisplayMetrics();
            w.setLayout(Math.max(ui.dp(240), dm.widthPixels - ui.dp(48)), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
        }
        Ui.clearSystemBarContrast(dlg.getWindow());
        dlg.show();
    }

    /** 从 /api/usage 的 models[] 去重出供应商列表与模型列表（不含「全部」）。 */
    static void collectCandidates(JSONObject usage, List<String> provOut, List<String> modOut) {
        if (provOut != null) {
            provOut.clear();
        }
        if (modOut != null) {
            modOut.clear();
        }
        if (usage == null) {
            return;
        }
        LinkedHashSet<String> ps = new LinkedHashSet<>();
        LinkedHashSet<String> ms = new LinkedHashSet<>();
        JSONArray models = NativeData.arr(usage, "models");
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m == null) {
                continue;
            }
            String provider = NativeData.str(m, "provider", "");
            String model = NativeData.str(m, "model", NativeData.str(m, "id", ""));
            if (!provider.isEmpty()) {
                ps.add(provider);
            }
            if (!model.isEmpty()) {
                ms.add(model);
            }
        }
        if (provOut != null) {
            provOut.addAll(ps);
        }
        if (modOut != null) {
            modOut.addAll(ms);
        }
    }

    /** 把 usageFiltered 的 body 转成类 /api/usage 形状：顶层照抄，by.agent/model/provider → agents/models/providers。 */
    static JSONObject adaptFiltered(JSONObject body) {
        JSONObject out = new JSONObject();
        if (body == null) {
            return out;
        }
        try {
            Iterator<String> it = body.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("by".equals(k)) {
                    continue;
                }
                out.put(k, body.opt(k));
            }
            JSONObject by = body.optJSONObject("by");
            if (by != null) {
                out.put("agents", by.optJSONArray("agent"));
                out.put("models", by.optJSONArray("model"));
                out.put("providers", by.optJSONArray("provider"));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    // ==================================================================
    // 「玻璃」精修版专用：5 段纯文字等分凹槽轨道 + 白底细边双下拉
    // ==================================================================

    private static View polishedPeriodBar(final Activity host, final Ui ui, String current,
                                          final Consumer<String> onPick) {
        LinearLayout track = ui.row();
        track.setGravity(Gravity.CENTER_VERTICAL);
        track.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        track.setBackground(ui.round(M3.dark(host) ? 0xFF232C3D : 0xFFE7EBF2, 999f));

        final java.util.List<LinearLayout> items = new java.util.ArrayList<>();
        final java.util.List<TextView> labels = new java.util.ArrayList<>();
        final java.util.List<String> vals = new java.util.ArrayList<>();
        final String[] sel = {current == null ? "today" : current};

        final Runnable restyle = () -> {
            for (int i = 0; i < items.size(); i++) {
                boolean on = vals.get(i).equals(sel[0]);
                TextView l = labels.get(i);
                l.setTextColor(ui.col(on ? M3.PRIMARY : M3.ON_SURFACE_VARIANT));
                l.setTypeface(Ui.sansTypeface(on));
                LinearLayout item = items.get(i);
                if (on) {
                    item.setBackground(ui.round(ui.polishedCardFill(), 999f));
                    item.setElevation(0);
                } else {
                    item.setBackground(null);
                }
            }
        };

        for (String[] opt : PERIODS) {
            final String value = opt[0];
            LinearLayout item = new LinearLayout(host);
            item.setGravity(Gravity.CENTER);
            TextView label = ui.text(periodTrackLabel(value), 12.5f, M3.ON_SURFACE_VARIANT, false);
            label.setSingleLine(true);
            item.addView(label);
            item.setOnClickListener(v -> {
                if (value.equals(sel[0])) {
                    return;
                }
                sel[0] = value;
                restyle.run();
                if (onPick != null) {
                    onPick.accept(value);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ui.dp(32), 1f);
            if (!items.isEmpty()) {
                lp.leftMargin = ui.dp(2);
            }
            track.addView(item, lp);
            items.add(item);
            labels.add(label);
            vals.add(value);
        }
        restyle.run();

        LinearLayout holder = ui.column();
        holder.setPadding(ui.dp(16), ui.dp(2), ui.dp(16), ui.dp(5));
        holder.addView(track, ui.matchWrap(0));
        return holder;
    }

    private static View polishedDropdownRow(final Activity host, final Ui ui,
                                            final String provAllLabel, String curProvider,
                                            List<String> provOptions, final Consumer<String> onProvider,
                                            final String modelAllLabel, String curModel,
                                            List<String> modelOptions, final Consumer<String> onModel) {
        LinearLayout holder = ui.column();
        holder.setPadding(ui.dp(16), ui.dp(2), ui.dp(16), ui.dp(8));

        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(6), 0, ui.dp(6), 0);
        bar.setBackground(ui.roundStroke(ui.polishedCardFill(), 16f, ui.polishedLine(), 1f));
        bar.setLayoutParams(ui.matchWrap(0));

        View prov = polishedDropItem(host, ui, "选择供应商", provAllLabel, curProvider,
                R.drawable.ic_circle_user_round, provOptions, onProvider);
        View model = polishedDropItem(host, ui, "选择模型", modelAllLabel, curModel,
                R.drawable.ic_package, modelOptions, onModel);

        bar.addView(prov, new LinearLayout.LayoutParams(0, ui.dp(40), 1f));
        View sep = new View(host);
        sep.setBackgroundColor(ui.polishedLine());
        bar.addView(sep, new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(18)));
        bar.addView(model, new LinearLayout.LayoutParams(0, ui.dp(40), 1f));
        holder.addView(bar);

        final LinearLayout panel = ui.column();
        panel.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = ui.matchWrap(6);
        holder.addView(panel, plp);

        final String[] openKind = {""};
        final View fProv = prov, fModel = model;
        final String fCurProv = curProvider == null ? "" : curProvider;
        final String fCurModel = curModel == null ? "" : curModel;

        final Runnable collapse = new Runnable() {
            @Override public void run() {
                openKind[0] = "";
                OutsideTapGuard.detach(host);
                panel.removeAllViews();
                panel.setVisibility(View.GONE);
                setInlineBtnOpen(fProv, false, ui);
                setInlineBtnOpen(fModel, false, ui);
            }
        };

        prov.setOnClickListener(v -> {
            if ("prov".equals(openKind[0])) {
                collapse.run();
                return;
            }
            openKind[0] = "prov";
            setInlineBtnOpen(fProv, true, ui);
            setInlineBtnOpen(fModel, false, ui);
            fillInlinePanel(host, ui, panel, "选择供应商", provAllLabel, provOptions,
                    fCurProv, onProvider, collapse);
            OutsideTapGuard.attach(host, bar, panel, collapse);
        });

        model.setOnClickListener(v -> {
            if ("model".equals(openKind[0])) {
                collapse.run();
                return;
            }
            openKind[0] = "model";
            setInlineBtnOpen(fModel, true, ui);
            setInlineBtnOpen(fProv, false, ui);
            fillInlinePanel(host, ui, panel, "选择模型", modelAllLabel, modelOptions,
                    fCurModel, onModel, collapse);
            OutsideTapGuard.attach(host, bar, panel, collapse);
        });

        return holder;
    }

    /** 内联展开按钮状态：箭头上下翻转 + 展开时图标染主色。 */
    private static void setInlineBtnOpen(View btn, boolean open, Ui ui) {
        try {
            if (btn instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) btn;
                for (int i = g.getChildCount() - 1; i >= 0; i--) {
                    if (g.getChildAt(i) instanceof ImageView) {
                        ImageView iv = (ImageView) g.getChildAt(i);
                        iv.setRotation(open ? 180f : 0f);
                        iv.setColorFilter(ui.col(open ? M3.PRIMARY : M3.OUTLINE));
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 原位向下展开的选择面板（不弹 Dialog、不压暗背景，把下方卡片往下顶）。
     * 最多展示 6 整行（按精确行高计算容器高度，不露半行），行内可滚动。
     */
    private static void fillInlinePanel(Activity host, Ui ui, LinearLayout panel,
                                        String title, String allLabel, List<String> options,
                                        String currentValue, Consumer<String> onPick,
                                        Runnable collapse) {
        panel.removeAllViews();
        panel.setBackground(ui.roundStroke(ui.col(M3.SURFACE), 16f, ui.polishedLine(), 1f));
        panel.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));

        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        head.addView(ui.text(title, 12.5f, M3.ON_SURFACE, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView collapseTv = ui.text("收起 ∧", 11.5f, M3.PRIMARY, true);
        collapseTv.setPadding(ui.dp(8), ui.dp(4), ui.dp(4), ui.dp(4));
        collapseTv.setClickable(true);
        collapseTv.setOnClickListener(v -> collapse.run());
        head.addView(collapseTv);
        panel.addView(head);

        final List<String> values = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        values.add("");
        labels.add(allLabel);
        if (options != null) {
            for (String o : options) {
                if (o == null || o.isEmpty()) continue;
                values.add(o);
                labels.add(o);
            }
        }
        final String cur = currentValue == null ? "" : currentValue;
        final int rowH = ui.dp(40);
        final int gap = ui.dp(4);
        final int visRows = Math.max(1, Math.min(labels.size(), 6));

        ScrollView sc = new ScrollView(host);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout list = ui.column();
        for (int i = 0; i < values.size(); i++) {
            final String val = values.get(i);
            final String lab = labels.get(i);
            boolean sel = val.equals(cur);

            LinearLayout r = ui.row();
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            r.setBackground(ui.round(ui.col(sel ? M3.PRIMARY_CONTAINER : M3.SURFACE_CONTAINER_HIGH), 10f));

            TextView t = ui.text(lab, 12.5f, sel ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE, sel);
            t.setTypeface(Ui.sansTypeface(sel));
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (sel) {
                ImageView ck = ui.icon(R.drawable.ic_check, M3.PRIMARY, 14f);
                LinearLayout.LayoutParams cklp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
                cklp.leftMargin = ui.dp(8);
                r.addView(ck, cklp);
            }

            r.setClickable(true);
            r.setFocusable(true);
            Motion.press(r, 0.985f, false);
            r.setOnClickListener(v -> {
                collapse.run();
                if (onPick != null) onPick.accept(val);
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowH);
            if (i > 0) rlp.topMargin = gap;
            list.addView(r, rlp);
        }
        sc.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 精确整行高度，不露半截行
        int scH = visRows * rowH + (visRows - 1) * gap;
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, scH);
        slp.topMargin = ui.dp(8);
        panel.addView(sc, slp);

        panel.setVisibility(View.VISIBLE);
        panel.setAlpha(0.4f);
        panel.animate().alpha(1f).setDuration(110).start();
    }

    private static View polishedDropItem(final Activity host, final Ui ui, final String title,
                                         final String allLabel, String currentValue, int iconRes,
                                         final List<String> options, final Consumer<String> onPick) {
        String display = (currentValue == null || currentValue.isEmpty()) ? allLabel : currentValue;
        boolean picked = currentValue != null && !currentValue.isEmpty();
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(ui.dp(8), 0, ui.dp(8), 0);

        android.widget.ImageView ic = ui.icon(iconRes, M3.PRIMARY, 14f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
        ilp.rightMargin = ui.dp(6);
        b.addView(ic, ilp);

        TextView label = ui.text(display, 12.5f, picked ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE, false);
        label.setTypeface(Ui.sansTypeface(false));
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.ImageView chev = ui.icon(R.drawable.ic_chevron_down, M3.OUTLINE, 13f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(13), ui.dp(13));
        clp.leftMargin = ui.dp(4);
        b.addView(chev, clp);

        final String curVal = currentValue == null ? "" : currentValue;
        b.setOnClickListener(v -> showOptions(host, ui, v, title, allLabel, options, curVal, onPick));
        return b;
    }
}
