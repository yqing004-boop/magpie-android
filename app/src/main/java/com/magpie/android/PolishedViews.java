package com.magpie.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 「玻璃」主题精修版的通用组件与卡片工厂。
 *
 * <p>只在 {@code ui.polished == true}（即玻璃主题）下被调用，天光主题完全不经过这里。
 * 色值遵循预览稿：页面底 #F2F4F8、纯白卡、主蓝 {@link M3#PRIMARY}、深海军蓝文字，
 * 内嵌面板统一 #F7F9FC / 14dp 圆角。
 */
final class PolishedViews {

    private PolishedViews() {
    }

    // ------------------------------------------------------------------
    // 基础部件
    // ------------------------------------------------------------------

    /** 一张标准外边距（左右 16dp、上下 6dp）的精修卡片。 */
    static LinearLayout card(Ui ui) {
        return card(ui, true);
    }

    static LinearLayout card(Ui ui, boolean outerMargin) {
        LinearLayout c = new LinearLayout(ui.ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        // 用主题自己的卡片底：
        // 玻璃主题返回纯白圆角平底；天光/原版/仪器/墨返回带阴影/描边的 GlassCardDrawable，
        // 避免这些主题里套用精修布局后丢失卡片阴影。
        c.setBackground(ui.cardBg());
        if (ui.polished) {
            int p = ui.dp(18);
            c.setPadding(p, p, p, p);
        } else {
            int ins = Math.round(ui.dp(2.5f));
            int p = ui.dp(ui.style.console ? 18 : 16) + ins;
            c.setPadding(p, p + ins, p, p + ins * 2);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (outerMargin) {
            lp.setMargins(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(6));
        }
        c.setLayoutParams(lp);
        return c;
    }

    static LinearLayout.LayoutParams cardLp(Ui ui, int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(ui.dp(16), ui.dp(topDp), ui.dp(16), ui.dp(bottomDp));
        return lp;
    }

    static LinearLayout inset(Ui ui) {
        LinearLayout l = new LinearLayout(ui.ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(ui.round(ui.polishedInset(), 14f));
        int p = ui.dp(12);
        l.setPadding(p, ui.dp(10), p, ui.dp(10));
        return l;
    }

    static LinearLayout insetBg(Ui ui, int bgColor) {
        LinearLayout l = inset(ui);
        l.setBackground(ui.round(bgColor, 14f));
        return l;
    }

    /** kind: b(浅蓝) / s(次蓝) / g(绿) / a(琥珀) */
    static View badge(Ui ui, int iconRes, String kind) {
        FrameLayout f = new FrameLayout(ui.ctx);
        int bg, fg;
        if ("g".equals(kind)) {
            bg = ui.col(M3.TERTIARY_CONTAINER);
            fg = ui.col(M3.TERTIARY);
        } else if ("a".equals(kind)) {
            fg = ui.col(M3.QUOTA_WARN);
            bg = Ui.blend(fg, ui.polishedCardFill(), 0.84f);
        } else if ("s".equals(kind)) {
            bg = ui.col(M3.SECONDARY_CONTAINER);
            fg = ui.col(M3.PRIMARY);
        } else {
            bg = ui.col(M3.PRIMARY_CONTAINER);
            fg = ui.col(M3.PRIMARY);
        }
        f.setBackground(ui.round(bg, 999f));
        ImageView iv = ui.icon(iconRes, M3.PRIMARY, 17f);
        iv.setColorFilter(fg);
        f.addView(iv, new FrameLayout.LayoutParams(ui.dp(17), ui.dp(17), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)));
        return f;
    }

    /** 卡头左侧：圆徽章 + 标题。 */
    static LinearLayout headLeft(Ui ui, int iconRes, String kind, String title) {
        LinearLayout h = ui.row();
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(badge(ui, iconRes, kind));
        TextView t = ui.text(title, 15.5f, M3.ON_SURFACE, true);
        if (I18n.isRussian()) {
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = ui.dp(9);
        h.addView(t, tlp);
        return h;
    }

    static LinearLayout cardHead(Ui ui, int iconRes, String kind, String title, View right) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(ui.matchWrap(0));
        LinearLayout left = headLeft(ui, iconRes, kind, title);
        row.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) {
            row.addView(right);
        }
        return row;
    }

    /** kind: g(绿浅底) / b(蓝浅底) / n(中性白底细边) */
    static TextView pill(Ui ui, String text, String kind) {
        int bg, fg, stroke = 0;
        if ("g".equals(kind)) {
            bg = ui.col(M3.TERTIARY_CONTAINER);
            fg = ui.col(M3.ON_TERTIARY_CONTAINER);
        } else if ("b".equals(kind)) {
            bg = ui.col(M3.PRIMARY_CONTAINER);
            fg = ui.col(M3.ON_PRIMARY_CONTAINER);
        } else {
            bg = ui.polishedCardFill();
            fg = ui.col(M3.ON_SURFACE_VARIANT);
            stroke = ui.polishedLine();
        }
        TextView t = ui.text(text, 11.5f, M3.ON_SURFACE_VARIANT, true);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
        t.setBackground(stroke != 0
                ? ui.roundStroke(bg, 999f, stroke, 1f)
                : ui.round(bg, 999f));
        return t;
    }

    /** 进度条：纯细轨道无描边，fillRatio 0..1。 */
    static View bar(Ui ui, double ratio, int colorRole) {
        LinearLayout track = new LinearLayout(ui.ctx);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(ui.round(M3.dark(ui.ctx)
                ? ui.col(M3.SURFACE_CONTAINER_HIGHEST)
                : ui.col(M3.SURFACE_CONTAINER_HIGH), 999f));
        float r = (float) Math.max(0, Math.min(1, ratio));
        View fill = new View(ui.ctx);
        fill.setBackground(ui.round(ui.col(colorRole), 999f));
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, r));
        if (r < 1f) {
            View rest = new View(ui.ctx);
            track.addView(rest, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - r));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(5));
        track.setLayoutParams(lp);
        return track;
    }

    static LinearLayout btn(Ui ui, String label, int iconRes, String style, View.OnClickListener click) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(38)));
        int bg, fg, stroke = 0;
        if ("p".equals(style)) {
            bg = ui.col(M3.PRIMARY);
            fg = ui.col(M3.ON_PRIMARY);
        } else if ("ps".equals(style)) {
            bg = ui.col(M3.PRIMARY_CONTAINER);
            fg = ui.col(M3.ON_PRIMARY_CONTAINER);
        } else {
            bg = ui.polishedCardFill();
            fg = ui.col(M3.ON_SURFACE_VARIANT);
            stroke = ui.polishedLine();
        }
        b.setBackground(stroke != 0
                ? ui.roundStroke(bg, 12f, stroke, 1f)
                : ui.round(bg, 12f));
        if (iconRes != 0) {
            ImageView iv = ui.icon(iconRes, M3.PRIMARY, 15f);
            iv.setColorFilter(fg);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
            ilp.rightMargin = ui.dp(5);
            b.addView(iv, ilp);
        }
        TextView t = ui.text(label, 12.5f, M3.ON_SURFACE, true);
        t.setTextColor(fg);
        t.setSingleLine(true);
        b.addView(t);
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        if (click != null) {
            b.setOnClickListener(click);
        }
        return b;
    }

    /**
     * 小号等宽按钮（账号页「签到站 / 设置」这种）：固定宽高、文字居中。
     *
     * <p>最外层是独立 ≥48dp 的透明点击热区；视觉药丸仍按 widthDp×heightDp 画在正中，
     * 不放大。字大时文字允许折行，不再被 setSingleLine 截断。
     */
    static LinearLayout btnFixed(Ui ui, String label, int widthDp, int heightDp,
                                 View.OnClickListener click) {
        final boolean bigText = ui.textScale >= 1.2f
                || ui.ctx.getResources().getConfiguration().screenWidthDp < 360;
        int minHit = Math.max(ui.dp(48), Math.round(48f * ui.density));
        LinearLayout hit = ui.row();
        hit.setGravity(Gravity.CENTER);
        hit.setPadding(0, 0, 0, 0);
        hit.setMinimumWidth(minHit);
        hit.setMinimumHeight(minHit);

        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setPadding(bigText ? ui.dp(6) : ui.dp(8), 0, bigText ? ui.dp(6) : ui.dp(8), 0);
        b.setBackground(ui.roundStroke(ui.polishedCardFill(), 10f, ui.polishedLine(), 1f));
        TextView t = ui.text(label, 12f, M3.ON_SURFACE_VARIANT, false);
        t.setTypeface(Ui.sansTypeface(false));
        if (bigText) {
            t.setSingleLine(false);
            t.setMaxLines(2);
            t.setGravity(Gravity.CENTER);
        } else {
            t.setSingleLine(true);
        }
        b.addView(t);
        hit.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ui.dp(heightDp)));
        hit.setClickable(true);
        hit.setFocusable(true);
        Motion.press(hit, 0.97f, false);
        if (click != null) {
            hit.setOnClickListener(click);
        }
        return hit;
    }

    static LinearLayout.LayoutParams lpW(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    static View divider(Ui ui) {
        View v = new View(ui.ctx);
        v.setBackgroundColor(ui.polishedLine());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        lp.topMargin = ui.dp(10);
        lp.bottomMargin = ui.dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    static void copyText(Context ctx, String s) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", s));
            }
            I18n.toast(ctx, "已复制", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 概览：四格 Hero / 输出速度 / 趋势 / 网关卡
    // ------------------------------------------------------------------

    private static View statCell(Ui ui, String label, String big,
                                 String sub1, String sub2, boolean sub1Green) {
        LinearLayout c = new LinearLayout(ui.ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(ui.round(ui.polishedCardFill(), 20f));
        int p = ui.dp(16);
        c.setPadding(p, ui.dp(15), p, ui.dp(15));
        c.setMinimumHeight(ui.dp(124));

        TextView l = ui.text(label, 12.5f, M3.ON_SURFACE_VARIANT, false);
        l.setTypeface(Ui.sansTypeface(false));
        c.addView(l);

        TextView b = ui.text(big, 33, M3.ON_SURFACE, true);
        b.setTypeface(Ui.sansTypeface(true));
        b.setFontFeatureSettings("tnum");
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setLayoutParams(ui.matchWrap(6));
        c.addView(b);

        if (sub1 != null) {
            TextView s1 = ui.text(sub1, 11.5f, sub1Green ? M3.TERTIARY : M3.ON_SURFACE_VARIANT, sub1Green);
            s1.setSingleLine(true);
            s1.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(s1);
        }
        if (sub2 != null) {
            TextView s2 = ui.text(sub2, 11f, M3.ON_SURFACE_VARIANT, false);
            s2.setSingleLine(true);
            s2.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(s2, ui.matchWrap(1));
        }
        return c;
    }

    static View overviewHero(Ui ui, JSONObject usage) {
        long in = NativeData.lng(usage, "input");
        long out = NativeData.lng(usage, "output");
        long cr = NativeData.lng(usage, "cache_read");
        long cw = NativeData.lng(usage, "cache_write");
        long calls = NativeData.num(usage, "calls");
        long errors = NativeData.num(usage, "errors");
        long retried = NativeData.num(usage, "retried");
        long canceled = NativeData.num(usage, "canceled");
        double cost = NativeData.dec(usage, "cost");
        double hit = NativeData.cacheHit(usage, usage);
        long total = in + out + cr + cw;
        double okPct = calls > 0 ? Math.max(0, (calls - errors) * 100.0 / calls) : 100;
        long saved = Math.round(cr * hit / Math.max(1, 100 - hit) * 0.15);
        if (cr > 0 && saved <= 0) {
            saved = Math.round(cr / 220000.0);
        }

        LinearLayout wrap = new LinearLayout(ui.ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setLayoutParams(cardLp(ui, 2, 8));

        LinearLayout r1 = ui.row();
        r1.setBaselineAligned(false);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l1.rightMargin = ui.dp(5);
        r1.addView(statCell(ui, "Token 用量", NativeData.tokens(total),
                "输入 " + NativeData.tokens(in) + " · 输出 " + NativeData.tokens(out),
                "缓存读取 " + NativeData.tokens(cr), false), l1);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l2.leftMargin = ui.dp(5);
        r1.addView(statCell(ui, "请求数量", NativeData.count(calls),
                calls == 0 ? "暂无请求" : "成功率 " + I18n.format(Locale.US, "%.1f%%", okPct),
                errors + " 失败 · " + retried + " 重试" + (canceled > 0 ? " · " + canceled + " 取消" : ""),
                errors == 0), l2);
        wrap.addView(r1);

        LinearLayout r2 = ui.row();
        r2.setBaselineAligned(false);
        LinearLayout.LayoutParams r2p = ui.matchWrap(10);
        r2.setLayoutParams(r2p);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l3.rightMargin = ui.dp(5);
        r2.addView(statCell(ui, "费用", NativeData.cost(cost),
                "模型调用费用", null, false), l3);
        LinearLayout.LayoutParams l4 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l4.leftMargin = ui.dp(5);
        String hitSub = cr > 0 ? "节省缓存读取开销" : "缓存命中占比";
        r2.addView(statCell(ui, "缓存命中率", NativeData.percent(hit),
                hitSub, null, false), l4);
        wrap.addView(r2);
        return wrap;
    }

    static View speedCard(Ui ui, JSONObject usage) {
        long decodeMs = NativeData.num(usage, "decode_ms");
        long decodeOut = NativeData.lng(usage, "decode_out");
        long decodeN = NativeData.lng(usage, "decode_n");
        long timed = NativeData.num(usage, "timed");
        long ttftMs = NativeData.num(usage, "ttft_ms");
        double actual = decodeMs > 0 ? decodeOut * 1000.0 / decodeMs : 0;
        double median = NativePageOverview.medianSpeed(usage);
        String rightText;
        if (timed > 0) {
            rightText = I18n.format("首字平均 %s · %d 次计时",
                    NativeData.ms(ttftMs / Math.max(1, timed)), timed);
        } else if (decodeN > 0) {
            rightText = I18n.format("%d 次计时", decodeN);
        } else {
            rightText = I18n.t("没有计时数据");
        }
        return speedCardInner(ui, actual, median, rightText, true);
    }

    /** 输出速度卡片（玻璃主题与天光主题共用）：两列并排 + 右上角计时信息。 */
    static LinearLayout speedCardInner(Ui ui, double actual, double median,
                                       String rightText, boolean outerMargin) {
        LinearLayout card;
        if (outerMargin) {
            card = card(ui, true);
        } else {
            // 天光主题：只改卡片内部布局，外层仍用该主题原生卡片底/阴影材质
            card = ui.card();
            card.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16));
        }
        boolean ru = I18n.isRussian();
        // 俄语计时说明过长，放在卡头右侧会把左侧徽标/标题压成一条窄缝；改为标题独占卡头，
        // 计时说明移到下一行并允许两行。其它语言保持原来的同排卡头。
        View timing = rightText == null || rightText.isEmpty() ? null
                : ui.text(rightText, ru ? 10.5f : 11.5f, M3.ON_SURFACE_VARIANT, false);
        card.addView(cardHead(ui, R.drawable.ic_gauge, "b", "输出速度",
                ru ? null : timing));
        if (ru && timing instanceof TextView) {
            TextView t = (TextView) timing;
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = ui.matchWrap(4);
            tlp.leftMargin = ui.dp(43); // 徽标宽度 + 标题间距，对齐标题文字而非卡边
            card.addView(t, tlp);
        }
        LinearLayout row = ui.row();
        LinearLayout.LayoutParams lp = ui.matchWrap(12);
        row.setLayoutParams(lp);

        LinearLayout left = inset(ui);
        left.addView(ui.text(I18n.t("平均输出速度"),
                11.5f, M3.ON_SURFACE_VARIANT, false));
        left.addView(speedNum(ui, actual, M3.ON_SURFACE), ui.matchWrap(4));
        LinearLayout.LayoutParams llp = lpW(1f);
        llp.rightMargin = ui.dp(5);
        row.addView(left, llp);

        LinearLayout right = insetBg(ui, ui.col(M3.SECONDARY_CONTAINER));
        right.addView(ui.text(I18n.t("典型输出速度"),
                11.5f, M3.ON_PRIMARY_CONTAINER, false));
        right.addView(speedNum(ui, median, M3.PRIMARY), ui.matchWrap(4));
        LinearLayout.LayoutParams rlp = lpW(1f);
        rlp.leftMargin = ui.dp(5);
        row.addView(right, rlp);
        card.addView(row);
        return card;
    }

    private static TextView speedNum(Ui ui, double v, int role) {
        String num = v <= 0 ? "—" : (v >= 100 ? String.valueOf(Math.round(v))
                : I18n.format(Locale.US, "%.1f", v));
        TextView t = ui.text(num, 25, role, true);
        t.setSingleLine(true);
        if (v > 0) {
            String unit = I18n.t(" tok/秒");
            android.text.SpannableString ss = new android.text.SpannableString(num + unit);
            ss.setSpan(new android.text.style.AbsoluteSizeSpan(Math.round(ui.spPx(11f)), false),
                    num.length(), num.length() + unit.length(), 0);
            ss.setSpan(new android.text.style.ForegroundColorSpan(ui.col(M3.ON_SURFACE_VARIANT)),
                    num.length(), num.length() + unit.length(), 0);
            t.setText(ss);
        }
        return t;
    }

    static View trendCard(Ui ui, Activity host, JSONObject usage, Ui.AreaChart.TooltipSource ts) {
        LinearLayout card = card(ui);
        String bucket = NativeData.str(usage, "bucket", "hour");
        card.addView(cardHead(ui, R.drawable.ic_chart_column, "a", "用量趋势",
                ui.text("hour".equals(bucket) ? "按小时" : "按天", 11.5f, M3.ON_SURFACE_VARIANT, false)));
        JSONArray series = NativeData.arr(usage, "series");
        if (series.length() == 0) {
            TextView t = ui.text("这个周期还没有记录，去跟 agent 聊两句就有了。",
                    Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(12));
            card.addView(t);
            return card;
        }
        int n = series.length();
        float[] values = new float[n];
        String[] labels = new String[n];
        long peak = 0, sum = 0;
        String peakLabel = "";
        for (int i = 0; i < n; i++) {
            JSONObject p = NativeData.at(series, i);
            long tok = NativeData.lng(p, "input") + NativeData.lng(p, "output")
                    + NativeData.lng(p, "cache_read") + NativeData.lng(p, "cache_write");
            values[i] = tok;
            sum += tok;
            labels[i] = NativeData.str(p, "label", "");
            if (tok > peak) {
                peak = tok;
                peakLabel = labels[i];
            }
        }
        Ui.AreaChart chart = ui.areaChart();
        chart.style(ui.col(M3.PRIMARY), ui.polishedLine(),
                ui.col(M3.ON_SURFACE_VARIANT), ui.polishedCardFill());
        chart.setLayoutParams(ui.matchWrap(12));
        chart.setData(values, labels);
        if (ts != null) {
            chart.setTooltipSource(ts);
        }
        card.addView(chart);

        LinearLayout foot = ui.row();
        foot.setLayoutParams(ui.matchWrap(8));
        foot.addView(ui.text("共 " + NativeData.tokens(sum) + " token", 11.5f, M3.ON_SURFACE_VARIANT, false), lpW(1f));
        if (peak > 0) {
            foot.addView(ui.text("峰值 " + NativeData.tokens(peak)
                    + (peakLabel.isEmpty() ? "" : "（" + peakLabel + "）"),
                    11.5f, M3.ON_SURFACE_VARIANT, false));
        }
        card.addView(foot);
        return card;
    }

    /** 概览网关卡：OpenAI 兼容 / 本机密钥 / 网页界面 / 局域网 / 局域网 URL / 局域网密钥。 */
    static View gatewayCard(Ui ui, NativeHome host, String lanUrl, String lanKey,
                            boolean lanLoaded, TextView[] outRefs, Runnable onOpenWeb,
                            Runnable onOpenDashboard, Runnable onOpenSettings,
                            String dashGatewayUrl, boolean dashLanOn,
                            boolean dashInfoLoaded, String dashLanSecret) {
        LinearLayout card = card(ui);
        boolean ready = host.gatewayReady;
        boolean dash = Prefs.dashboardActive(host);
        card.addView(cardHead(ui, R.drawable.ic_plug, "b", "网关",
                pill(ui, dash ? (ready ? "已连接" : "未连接") : (ready ? "运行中" : "未就绪"),
                        ready ? "g" : "n")));

        if (dash) {
            String remote = MagpieApi.base(host);
            String gw = dashGatewayUrl == null || dashGatewayUrl.isEmpty()
                    ? "读取中…" : dashGatewayUrl;
            String web = remote.endsWith("/") ? remote : remote + "/";
            String lanUrlText = !dashInfoLoaded ? "读取中…"
                    : (dashLanOn ? gw : "未开启");
            final String lanKeyFull = dashLanSecret == null ? "" : dashLanSecret;
            String lanKeyShown = !dashInfoLoaded ? "读取中…"
                    : (dashLanOn ? (lanKeyFull.isEmpty()
                    ? "未设置" : (lanKeyFull.contains("…") || lanKeyFull.contains("••")
                    ? lanKeyFull
                    : (lanKeyFull.startsWith("sk-") && lanKeyFull.length() > 16
                    ? lanKeyFull.substring(0, 12) + "••••••••••••" : lanKeyFull))) : "未开启");
            LinearLayout panel = inset(ui);
            panel.setLayoutParams(ui.matchWrap(10));
            panel.addView(kvRow(ui, "看板地址", remote, true, () -> copyText(ui.ctx, remote)));
            panel.addView(kvRow(ui, "模式", "看板（远程）", false, onOpenDashboard));
            panel.addView(kvRow(ui, "OpenAI 兼容", gw, true, () -> copyText(ui.ctx, gw)));
            panel.addView(kvRow(ui, "本机密钥", "magpie", true, () -> copyText(ui.ctx, "magpie")));
            panel.addView(kvRow(ui, "网页界面", web, true, onOpenWeb));
            panel.addView(kvRow(ui, "局域网",
                    !dashInfoLoaded ? "读取中…" : (dashLanOn ? "已开启" : "仅本机"),
                    false, onOpenDashboard));
            panel.addView(kvRow(ui, "局域网 URL", lanUrlText, true, () -> {
                if (lanUrlText.startsWith("http")) {
                    copyText(ui.ctx, lanUrlText);
                } else {
                    I18n.toast(ui.ctx, lanUrlText, Toast.LENGTH_SHORT).show();
                }
            }));
            panel.addView(kvRow(ui, "局域网密钥", lanKeyShown, true, () -> {
                if (lanKeyFull.startsWith("sk-")) {
                    Clip.clipSensitive(ui.ctx, lanKeyFull);
                    I18n.toast(ui.ctx, "已复制密钥", Toast.LENGTH_SHORT).show();
                } else {
                    I18n.toast(ui.ctx, lanKeyShown, Toast.LENGTH_SHORT).show();
                }
            }));
            card.addView(panel);
            return card;
        }

        String gw = "http://" + Prefs.browserHost(host) + ":" + GatewayService.gatewayPort(host) + "/v1";
        String web = "http://127.0.0.1:" + GatewayService.webPort(host) + "/";
        boolean lanOn = Prefs.lan(host);
        String lanUrlText = !lanOn ? "未开启" : (lanUrl == null ? "读取中…" : lanUrl);
        String lanKeyText = !lanOn ? "未开启" : (lanKey == null ? "读取中…" : lanKey);

        LinearLayout panel = inset(ui);
        panel.setLayoutParams(ui.matchWrap(10));
        panel.addView(kvRow(ui, "OpenAI 兼容", gw, true, () -> copyText(ui.ctx, gw)));
        panel.addView(kvRow(ui, "本机密钥", "magpie", true, () -> copyText(ui.ctx, "magpie")));
        panel.addView(kvRow(ui, "网页界面", web, true, onOpenWeb));

        LinearLayout lanRow = kvRow(ui, "局域网", lanOn ? "已开启" : "仅本机", false, onOpenSettings);
        if (lanOn) {
            TextView val = (TextView) ((ViewGroup) lanRow.getChildAt(1)).getChildAt(0);
            val.setTextColor(ui.col(M3.TERTIARY));
        }
        panel.addView(lanRow);

        TextView[] refs = new TextView[2];
        LinearLayout r5 = kvRow(ui, "局域网 URL", lanUrlText, true, () -> {
            String s = refs[0] == null ? "" : refs[0].getText().toString();
            if (s.startsWith("http")) {
                copyText(ui.ctx, s);
            } else {
                I18n.toast(ui.ctx, s, Toast.LENGTH_SHORT).show();
            }
        });
        refs[0] = (TextView) ((ViewGroup) r5.getChildAt(1)).getChildAt(0);
        panel.addView(r5);

        LinearLayout r6 = kvRow(ui, "局域网密钥", lanKeyText, true, () -> {
            String s = refs[1] == null ? "" : refs[1].getText().toString();
            if (s.startsWith("sk-")) {
                Clip.clipSensitive(ui.ctx, s);
            } else {
                I18n.toast(ui.ctx, s, Toast.LENGTH_SHORT).show();
            }
        });
        refs[1] = (TextView) ((ViewGroup) r6.getChildAt(1)).getChildAt(0);
        panel.addView(r6);
        card.addView(panel);

        if (outRefs != null && outRefs.length >= 2) {
            outRefs[0] = refs[0];
            outRefs[1] = refs[1];
        }
        return card;
    }

    /** 一行键值：固定宽标签（顶对齐）+ 中间 mono 值 + 右侧小复制按钮。返回整行。 */
    static LinearLayout kvRow(Ui ui, String k, String v, boolean copyable, Runnable onTap) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));
        if (onTap != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(view -> onTap.run());
        }

        TextView key = ui.text(k, 12f, M3.ON_SURFACE_VARIANT, true);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ui.dp(78), ViewGroup.LayoutParams.WRAP_CONTENT);
        key.setLayoutParams(klp);
        row.addView(key);

        LinearLayout mid = new LinearLayout(ui.ctx);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(lpW(1f));
        TextView val = ui.text(v, 11.5f, M3.ON_SURFACE, false);
        if (copyable) {
            val.setTypeface(Typeface.MONOSPACE);
        }
        val.setTextSize(11.5f);
        val.setLineSpacing(ui.dp(1), 1f);
        mid.addView(val);
        row.addView(mid);

        FrameLayout btnWrap = new FrameLayout(ui.ctx);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26));
        blp.leftMargin = ui.dp(8);
        btnWrap.setLayoutParams(blp);
        if (copyable) {
            btnWrap.setBackground(ui.roundStroke(ui.polishedCardFill(), 8f, ui.polishedLine(), 1f));
            ImageView ic = ui.icon(R.drawable.ic_copy, M3.ON_SURFACE_VARIANT, 13f);
            ic.setColorFilter(ui.col(M3.OUTLINE));
            btnWrap.addView(ic, new FrameLayout.LayoutParams(ui.dp(13), ui.dp(13), Gravity.CENTER));
        } else {
            btnWrap.setBackground(null);
        }
        row.addView(btnWrap);
        return row;
    }

    private static final class Clip {
        static void clipSensitive(Context ctx, String s) {
            try {
                com.magpie.android.Clip.sensitive(ctx, "magpie", s);
            } catch (Throwable t) {
                copyText(ctx, s);
            }
        }
    }

    // ------------------------------------------------------------------
    // 用量页：指标 3x2 + 模型排行
    // ------------------------------------------------------------------

    static View usageSummary(Ui ui, String periodTitle, String sinceText, JSONObject usage) {
        LinearLayout card = card(ui);
        card.addView(cardHead(ui, R.drawable.ic_gauge, "b", periodTitle,
                sinceText == null || sinceText.isEmpty() ? null
                        : ui.text("自 " + sinceText, 11.5f, M3.ON_SURFACE_VARIANT, false)));

        long in = NativeData.lng(usage, "input");
        long out = NativeData.lng(usage, "output");
        long cr = NativeData.lng(usage, "cache_read");
        long calls = NativeData.num(usage, "calls");
        long errors = NativeData.num(usage, "errors");
        long retried = NativeData.num(usage, "retried");
        long canceled = NativeData.num(usage, "canceled");
        double cost = NativeData.dec(usage, "cost");
        double hit = NativeData.cacheHit(usage, usage);

        // 3x2 网格：外框圆角 14dp 内嵌面板，内格用白色 LinearLayout 排布
        LinearLayout gridBox = new LinearLayout(ui.ctx);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setBackground(ui.round(ui.polishedInset(), 14f));
        gridBox.setPadding(ui.dp(1), ui.dp(1), ui.dp(1), ui.dp(1));
        gridBox.setLayoutParams(ui.matchWrap(12));

        String[][] labels = {
                {"输入", "输出", "缓存读"},
                {"请求", "费用", "缓存命中"},
        };
        String[] vals = {
                NativeData.tokens(in), NativeData.tokens(out), NativeData.tokens(cr),
                NativeData.count(calls), NativeData.cost(cost), NativeData.percent(hit),
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = ui.row();
            for (int c = 0; c < 3; c++) {
                LinearLayout cell = new LinearLayout(ui.ctx);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setBackgroundColor(ui.polishedCardFill());
                cell.setPadding(ui.dp(12), ui.dp(11), ui.dp(8), ui.dp(11));
                TextView l = ui.text(labels[r][c], 11.5f, M3.ON_SURFACE_VARIANT, false);
                cell.addView(l);
                TextView v = ui.text(vals[r * 3 + c], 20, M3.ON_SURFACE, true);
                v.setSingleLine(true);
                v.setEllipsize(TextUtils.TruncateAt.END);
                v.setLayoutParams(ui.matchWrap(3));
                cell.addView(v);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) {
                    clp.leftMargin = Math.max(1, ui.dp(1));
                }
                row.addView(cell, clp);
            }
            LinearLayout.LayoutParams rlp = ui.matchWrap(r == 0 ? 0 : 1);
            row.setLayoutParams(rlp);
            gridBox.addView(row);
        }
        card.addView(gridBox);

        LinearLayout foot = ui.row();
        foot.setLayoutParams(ui.matchWrap(11));
        StringBuilder sb = new StringBuilder();
        if (errors > 0) {
            sb.append(I18n.format("%d 次失败", errors));
        }
        if (retried > 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(retried).append(" 次重试成功");
        }
        if (canceled > 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(canceled).append(" 次已取消");
        }
        foot.addView(ui.text(sb.length() == 0 ? "本周期没有失败记录" : sb.toString(),
                11.5f, M3.ON_SURFACE_VARIANT, false), lpW(1f));
        double okPct = calls > 0 ? Math.max(0, (calls - errors) * 100.0 / calls) : 100;
        TextView ok = ui.text(calls > 0 ? "成功率 " + I18n.format(Locale.US, "%.1f%%", okPct) : "",
                11.5f, M3.TERTIARY, true);
        foot.addView(ok);
        card.addView(foot);
        return card;
    }

    static View modelsRank(Ui ui, JSONObject usage) {
        LinearLayout card = card(ui);
        JSONArray models = NativeData.arr(usage, "models");
        card.addView(cardHead(ui, R.drawable.ic_chart_column, "a", "模型排行",
                ui.text(models.length() + " 个", 11.5f, M3.ON_SURFACE_VARIANT, false)));
        if (models.length() == 0) {
            TextView t = ui.text("这个周期没有调用。", 12.5f, M3.ON_SURFACE_VARIANT, false);
            t.setLayoutParams(ui.matchWrap(10));
            card.addView(t);
            return card;
        }
        long top = 1;
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = NativeData.at(models, i);
            top = Math.max(top, NativeData.lng(m, "input") + NativeData.lng(m, "output"));
        }
        for (int i = 0; i < models.length() && i < 8; i++) {
            JSONObject m = NativeData.at(models, i);
            if (m == null) {
                continue;
            }
            String model = NativeData.str(m, "model", NativeData.str(m, "id", "?"));
            String provider = NativeData.str(m, "provider", "");
            long tokens = NativeData.lng(m, "input") + NativeData.lng(m, "output");
            long calls = NativeData.num(m, "calls");
            double cost = NativeData.dec(m, "cost");

            LinearLayout box = ui.column();
            LinearLayout row = ui.row();
            TextView name = ui.text(provider.isEmpty() ? model : model + " · " + NativeData.pretty(provider),
                    12.5f, M3.ON_SURFACE, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(name, lpW(1f));
            TextView val = ui.text(NativeData.tokens(tokens), 12f, M3.ON_SURFACE, true);
            val.setTypeface(Typeface.MONOSPACE);
            LinearLayout.LayoutParams vlp = ui.wrap();
            vlp.leftMargin = ui.dp(8);
            row.addView(val, vlp);
            box.addView(row);

            box.addView(bar(ui, (double) tokens / top, M3.PRIMARY));
            ((ViewGroup.MarginLayoutParams) box.getChildAt(box.getChildCount() - 1).getLayoutParams()).topMargin = ui.dp(6);
            TextView sub = ui.text(I18n.format("%s 次", NativeData.count(calls))
                    + (cost > 0 ? " · " + NativeData.cost(cost) : ""),
                    11f, M3.ON_SURFACE_VARIANT, false);
            box.addView(sub, ui.matchWrap(4));
            card.addView(box, ui.matchWrap(i == 0 ? 10 : 8));
        }
        if (models.length() > 8) {
            card.addView(ui.text(I18n.format("还有 %d 个模型没列出来", models.length() - 8),
                    11, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(10));
        }
        return card;
    }

    // ------------------------------------------------------------------
    // 账号页：汇总卡 + 三按钮工具条
    // ------------------------------------------------------------------

    static View accountSummary(Ui ui, JSONArray accounts, int providers, String totValue, String totNote,
                               boolean anyCheckinOn, Runnable onWbCenter, Runnable onCheckinSettings,
                               Runnable onAccountMask) {
        return accountSummary(ui, accounts, providers, totValue, totNote, "总积分", anyCheckinOn,
                onWbCenter, onCheckinSettings, onAccountMask);
    }

    static View accountSummary(Ui ui, JSONArray accounts, int providers, String totValue, String totNote,
                               String totLabel, boolean anyCheckinOn, Runnable onWbCenter,
                               Runnable onCheckinSettings, Runnable onAccountMask) {
        LinearLayout card = card(ui);
        LinearLayout row = ui.row();
        row.setBaselineAligned(false);

        LinearLayout c1 = ui.column();
        TextView n1 = ui.text(String.valueOf(accounts.length()), 27, M3.ON_SURFACE, true);
        n1.setTypeface(Ui.sansTypeface(true));
        c1.addView(n1);
        c1.addView(ui.text("个账号", 12f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(5));
        row.addView(c1, lpW(1f));

        LinearLayout c2 = ui.column();
        TextView n2 = ui.text(String.valueOf(providers), 27, M3.ON_SURFACE, true);
        n2.setTypeface(Ui.sansTypeface(true));
        c2.addView(n2);
        c2.addView(ui.text("家供应商", 12f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(5));
        LinearLayout.LayoutParams c2lp = lpW(1f);
        c2lp.leftMargin = ui.dp(8);
        row.addView(c2, c2lp);

        LinearLayout c3 = ui.column();
        float thirdSize = totValue != null && totValue.length() > 8 ? 19f : 23f;
        TextView n3 = ui.text(totValue, thirdSize, M3.ON_SURFACE, true);
        n3.setTypeface(Ui.sansTypeface(true));
        n3.setSingleLine(true);
        n3.setEllipsize(TextUtils.TruncateAt.END);
        c3.addView(n3);
        c3.addView(ui.text(totLabel == null ? "总积分" : totLabel, 12f, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(5));
        LinearLayout.LayoutParams c3lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f);
        c3lp.leftMargin = ui.dp(8);
        row.addView(c3, c3lp);
        card.addView(row);

        // 余额 chips：把「剩余：A · B · C · 另有 N 家」拆成小胶囊，不再一行省略号
        String clean = totNote == null ? "" : totNote.trim();
        if (clean.startsWith("剩余：")) {
            clean = clean.substring(3).trim();
        } else if (clean.startsWith("剩余:")) {
            clean = clean.substring(3).trim();
        }
        LinearLayout chipsWrap = ui.column();
        if (!clean.isEmpty()) {
            String[] parts = clean.split("\\s*·\\s*");
            LinearLayout chipRow = ui.row();
            int shown = 0;
            for (String p : parts) {
                if (p == null || p.trim().isEmpty()) {
                    continue;
                }
                if (p.contains("另有")) {
                    continue;
                }
                if (p.trim().equals(totValue)) {
                    continue;   // 第一项通常就是上面的总积分，不重复占胶囊位
                }
                if (shown >= 3) {
                    break;
                }
                TextView chip = ui.text(p.trim(), 11f, M3.ON_SURFACE_VARIANT, false);
                chip.setTypeface(Typeface.MONOSPACE);
                chip.setSingleLine(true);
                chip.setBackground(ui.roundStroke(ui.polishedInset(), 8f, ui.polishedLine(), 1f));
                chip.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
                LinearLayout.LayoutParams chlp = ui.wrap();
                if (shown > 0) {
                    chlp.leftMargin = ui.dp(6);
                }
                chipRow.addView(chip, chlp);
                shown++;
            }
            if (clean.contains("另有")) {
                String moreTxt = "展开全部 ›";
                java.util.regex.Matcher mch = java.util.regex.Pattern.compile("另有\\s*(\\d+)\\s*(?:家|个账号)").matcher(clean);
                if (mch.find()) {
                    moreTxt = I18n.format("另有 %d 个账号 ›", Integer.parseInt(mch.group(1)));
                }
                TextView more = ui.text(moreTxt, 11f, M3.ON_PRIMARY_CONTAINER, true);
                more.setSingleLine(true);
                more.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 8f));
                more.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
                LinearLayout.LayoutParams mlp = ui.wrap();
                mlp.leftMargin = ui.dp(6);
                chipRow.addView(more, mlp);
                more.setOnClickListener(v -> showNoteDialog(ui, totNote));
            }
            if (chipRow.getChildCount() > 0) {
                chipsWrap.addView(chipRow);
            }
        }
        if (chipsWrap.getChildCount() > 0) {
            chipsWrap.setLayoutParams(ui.matchWrap(11));
            card.addView(chipsWrap);
        }

        // 签到状态行：状态文字独占一行（可换行），操作另起一行 ——
        // 原来状态、眼睛和两个按钮挤一行，320dp + 160% 英文时状态只剩 ~44dp。
        LinearLayout barRow = ui.row();
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setLayoutParams(ui.matchWrap(12));
        View dot = ui.dot(anyCheckinOn ? M3.TERTIARY : M3.OUTLINE, 7);
        barRow.addView(dot);
        TextView st = ui.text(anyCheckinOn ? "自动签到已开启" : "自动签到未开启",
                12.5f, M3.ON_SURFACE_VARIANT, false);
        st.setSingleLine(false);
        LinearLayout.LayoutParams stlp = lpW(1f);
        stlp.leftMargin = ui.dp(7);
        barRow.addView(st, stlp);

        // 操作行：打码 / 签到日志 / 设置 三枚同高同样式胶囊，等宽均分整行（不再无框眼睛漂在左边）
        final boolean maskedNow = Prefs.accountsMasked(ui.ctx);
        LinearLayout maskHit = ui.row();
        maskHit.setGravity(Gravity.CENTER);
        maskHit.setMinimumHeight(Math.max(ui.dp(48), Math.round(48f * ui.density)));
        LinearLayout maskBtn = ui.row();
        maskBtn.setGravity(Gravity.CENTER);
        maskBtn.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        maskBtn.setBackground(ui.roundStroke(ui.polishedCardFill(), 10f, ui.polishedLine(), 1f));
        android.widget.ImageView maskIc = ui.icon(maskedNow ? R.drawable.ic_eye_off : R.drawable.ic_eye,
                maskedNow ? M3.PRIMARY : M3.ON_SURFACE_VARIANT, 15);
        maskIc.setColorFilter(ui.col(maskedNow ? M3.PRIMARY : M3.ON_SURFACE_VARIANT),
                android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
        iclp.rightMargin = ui.dp(4);
        maskBtn.addView(maskIc, iclp);
        TextView mt = ui.text("打码", 12f, M3.ON_SURFACE_VARIANT, false);
        mt.setTypeface(Ui.sansTypeface(false));
        mt.setSingleLine(true);
        maskBtn.addView(mt);
        maskHit.addView(maskBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(38)));
        maskHit.setClickable(true);
        maskHit.setFocusable(true);
        maskHit.setContentDescription(I18n.t("账号打码"));
        Motion.press(maskHit, 0.97f, false);
        maskHit.setOnClickListener(v -> { if (onAccountMask != null) onAccountMask.run(); });

        LinearLayout wb = btnFixed(ui, I18n.isRussian() ? "Журнал" : "签到日志", 68, 38,
                v -> onWbCenter.run());
        LinearLayout set = btnFixed(ui, "设置", 68, 38, v -> onCheckinSettings.run());
        LinearLayout actRow = ui.row();
        actRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams a0 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a1.leftMargin = ui.dp(8);
        LinearLayout.LayoutParams a2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a2.leftMargin = ui.dp(8);
        LinearLayout.LayoutParams actRowLp = ui.matchWrap(8);
        actRow.setLayoutParams(actRowLp);
        actRow.addView(maskHit, a0);
        actRow.addView(wb, a1);
        actRow.addView(set, a2);

        View div = new View(ui.ctx);
        div.setBackgroundColor(ui.polishedLine());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        dlp.topMargin = ui.dp(12);
        card.addView(div, dlp);
        card.addView(barRow);
        card.addView(actRow);
        return card;
    }

    /** 账户余额汇总弹窗：主题底部卡片弹层（不再用系统白框 AlertDialog）。 */
    private static boolean showNoteDialog(final Ui ui, final String text) {
        try {
            if (!(ui.ctx instanceof android.app.Activity)) {
                new android.app.AlertDialog.Builder(ui.ctx)
                        .setTitle(I18n.t("账户余额汇总")).setMessage(I18n.t(text))
                        .setPositiveButton(I18n.t("知道了"), null).show();
                return true;
            }
            final android.app.Activity act = (android.app.Activity) ui.ctx;
            SheetPanel.show(act, ui, "账户余额汇总", "各币种与积分分开统计，不混合相加",
                    new SheetPanel.Body() {
                        @Override
                        public void build(LinearLayout list, final android.app.Dialog dlg) {
                            String clean = text == null ? "" : text.trim();
                            if (clean.startsWith("剩余：")) {
                                clean = clean.substring(3).trim();
                            } else if (clean.startsWith("剩余:")) {
                                clean = clean.substring(3).trim();
                            }
                            java.util.List<String[]> rows = new java.util.ArrayList<>();
                            String otherNote = "";
                            String[] parts = clean.split("\\s*·\\s*");
                            boolean first = true;
                            for (String p : parts) {
                                String v = p == null ? "" : p.trim();
                                if (v.isEmpty()) {
                                    continue;
                                }
                                if (v.contains("另有")) {
                                    java.util.regex.Matcher om =
                                            java.util.regex.Pattern.compile("另有\\s*(\\d+)\\s*(?:家|个账号)").matcher(v);
                                    otherNote = om.find()
                                            ? I18n.format(" · 另有 %d 个账号的令牌或货币额度未计入",
                                                    Integer.parseInt(om.group(1))).trim()
                                            : I18n.t(v);
                                    continue;
                                }
                                String name;
                                int colorRole;
                                if (first) {
                                    name = "积分合计";
                                    colorRole = M3.PRIMARY;
                                    first = false;
                                } else if (v.startsWith("$")) {
                                    name = "美元余额";
                                    colorRole = M3.TERTIARY;
                                } else if (v.startsWith("¥")) {
                                    name = "人民币余额";
                                    colorRole = M3.QUOTA_WARN;
                                } else if (v.startsWith("€")) {
                                    name = "欧元余额";
                                    colorRole = M3.PRIMARY;
                                } else if (v.startsWith("£")) {
                                    name = "英镑余额";
                                    colorRole = M3.OUTLINE;
                                } else if (v.startsWith("USD") || v.startsWith("usd")) {
                                    name = "USD 额度";
                                    colorRole = M3.OUTLINE;
                                } else {
                                    name = "其它额度";
                                    colorRole = M3.OUTLINE;
                                }
                                rows.add(new String[]{name, v, String.valueOf(colorRole)});
                            }
                            if (rows.isEmpty()) {
                                TextView t = ui.text(text == null ? "" : text, 12.5f,
                                        M3.ON_SURFACE_VARIANT, false);
                                t.setLineSpacing(ui.dp(2), 1f);
                                list.addView(t);
                            } else {
                                LinearLayout box = ui.column();
                                box.setBackground(ui.round(ui.polishedCardFill(), 18f));
                                for (int i = 0; i < rows.size(); i++) {
                                    String[] r = rows.get(i);
                                    LinearLayout row = ui.row();
                                    row.setGravity(Gravity.CENTER_VERTICAL);
                                    row.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
                                    if (i < rows.size() - 1) {
                                        GradientDrawable bg = new GradientDrawable();
                                        bg.setColor(ui.polishedCardFill());
                                        bg.setCornerRadii(new float[]{
                                                0, 0, 0, 0, 0, 0, 0, 0});
                                        row.setBackground(bg);
                                    }
                                    View dot = new View(ui.ctx);
                                    GradientDrawable dd = new GradientDrawable();
                                    dd.setShape(GradientDrawable.OVAL);
                                    dd.setColor(ui.col(Integer.parseInt(r[2])));
                                    dot.setBackground(dd);
                                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(8), ui.dp(8));
                                    dlp.rightMargin = ui.dp(8);
                                    row.addView(dot, dlp);
                                    TextView k = ui.text(r[0], 13f, M3.ON_SURFACE_VARIANT, false);
                                    row.addView(k, lpW(1f));
                                    TextView val = ui.text(r[1], 15f, M3.ON_SURFACE, true);
                                    val.setTypeface(Typeface.MONOSPACE);
                                    val.setSingleLine(true);
                                    row.addView(val);
                                    box.addView(row);
                                    if (i < rows.size() - 1) {
                                        View line = new View(ui.ctx);
                                        line.setBackgroundColor(Ui.blend(ui.polishedLine(),
                                                ui.polishedCardFill(), 0.5f));
                                        box.addView(line, new LinearLayout.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
                                    }
                                }
                                list.addView(box, ui.matchWrap(0));
                            }
                            if (!otherNote.isEmpty()) {
                                LinearLayout note = ui.row();
                                note.setGravity(Gravity.CENTER_VERTICAL);
                                note.setPadding(ui.dp(14), ui.dp(11), ui.dp(14), ui.dp(11));
                                note.setBackground(ui.round(ui.polishedInset(), 14f));
                                note.setLayoutParams(ui.matchWrap(10));
                                ImageView info = ui.icon(R.drawable.ic_info, M3.ON_SURFACE_VARIANT, 15f);
                                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
                                ilp.rightMargin = ui.dp(8);
                                note.addView(info, ilp);
                                TextView nt = ui.text(otherNote, 12f, M3.ON_SURFACE_VARIANT, false);
                                nt.setLineSpacing(ui.dp(1), 1f);
                                note.addView(nt, lpW(1f));
                                list.addView(note);
                            }
                            LinearLayout ok = ui.row();
                            ok.setGravity(Gravity.CENTER);
                            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
                            olp.topMargin = ui.dp(16);
                            ok.setLayoutParams(olp);
                            ok.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14f));
                            TextView okt = ui.text("知道了", 14f, M3.ON_PRIMARY_CONTAINER, true);
                            ok.addView(okt);
                            ok.setClickable(true);
                            ok.setFocusable(true);
                            Motion.press(ok);
                            ok.setOnClickListener(v -> dlg.dismiss());
                            list.addView(ok);
                        }
                    });
        } catch (Throwable t) {
            try {
                new android.app.AlertDialog.Builder(ui.ctx)
                        .setTitle(I18n.t("账户余额汇总")).setMessage(I18n.t(text))
                        .setPositiveButton(I18n.t("知道了"), null).show();
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    static View accountToolbar(Ui ui, Runnable onRefresh, Runnable onAll, Runnable onAdd) {
        LinearLayout strip = ui.row();
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackground(ui.round(ui.polishedCardFill(), 18f));
        strip.setPadding(ui.dp(4), ui.dp(5), ui.dp(4), ui.dp(5));
        strip.setLayoutParams(cardLp(ui, 6, 8));

        strip.addView(toolBtn(ui, R.drawable.ic_rotate_cw, "刷新模型", onRefresh), lpW(1f));
        View s1 = new View(ui.ctx);
        s1.setBackgroundColor(ui.polishedLine());
        strip.addView(s1, new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(20)));
        strip.addView(toolBtn(ui, R.drawable.ic_layout_dashboard, "全部模型", onAll), lpW(1f));
        View s2 = new View(ui.ctx);
        s2.setBackgroundColor(ui.polishedLine());
        strip.addView(s2, new LinearLayout.LayoutParams(Math.max(1, ui.dp(1)), ui.dp(20)));
        strip.addView(toolBtn(ui, R.drawable.ic_link, "添加供应商", onAdd), lpW(1f));
        return strip;
    }

    private static View toolBtn(Ui ui, int iconRes, String text, Runnable run) {
        LinearLayout b = ui.row();
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b, 0.98f, false);
        ImageView ic = ui.icon(iconRes, M3.PRIMARY, 15f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15));
        ilp.rightMargin = ui.dp(5);
        b.addView(ic, ilp);
        TextView t = ui.text(text, 12.5f, M3.ON_SURFACE, true);
        t.setTypeface(Ui.sansTypeface(false));
        t.setSingleLine(true);
        b.addView(t);
        b.setOnClickListener(v -> run.run());
        return b;
    }
}
