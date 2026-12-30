package com.magpie.android;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 「玻璃」主题精修版的脱敏页「没让厂商看到的」卡片。
 * 仅由 {@link NativePageMasking} 在 {@code ui.polished} 下调用。
 */
final class PolishedMasking {

    interface ToggleCb {
        void onToggle(boolean next);
    }

    interface DaysCb {
        void onPick(int days);
    }

    private PolishedMasking() {
    }

    static View summaryCard(Ui ui, NativeHome host, JSONObject sum, boolean on, String why,
                            JSONObject maskSettings, ToggleCb toggleCb, DaysCb daysCb, int curDays) {
        LinearLayout card = PolishedViews.card(ui);
        card.addView(summaryInner(ui, host, sum, on, why, maskSettings, toggleCb, daysCb, curDays));
        return card;
    }

    private static View summaryInner(Ui ui, NativeHome host, JSONObject sum, boolean on, String why,
                                     JSONObject maskSettings, ToggleCb toggleCb, DaysCb daysCb, int curDays) {
        LinearLayout body = ui.column();

        // ---- 标题独占一行，开关另起一行靠右（小屏/大字不再把标题挤成省略）----
        LinearLayout left = PolishedViews.headLeft(ui, R.drawable.ic_shield_check, "g", "没让厂商看到的");
        body.addView(left, ui.matchWrap(0));

        LinearLayout right = ui.row();
        right.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        View sw = makeSwitch(ui, on);
        sw.setContentDescription(I18n.t(on ? "脱敏已开启，点按关闭" : "脱敏已关闭，点按开启"));
        if (maskSettings != null) {
            sw.setOnClickListener(v -> {
                sw.setEnabled(false);
                toggleCb.onToggle(!on);
            });
        }
        right.addView(sw, new LinearLayout.LayoutParams(ui.dp(42), ui.dp(24)));
        ui.expandTouch(sw, 12); // 42x24 视觉不变，热区至少 48dp 高
        TextView st = ui.text(on ? "已开启" : "已关闭", 12f, on ? M3.TERTIARY : M3.ON_SURFACE_VARIANT, true);
        LinearLayout.LayoutParams stlp = ui.wrap();
        stlp.leftMargin = ui.dp(7);
        right.addView(st, stlp);
        body.addView(right, ui.matchWrap(0));

        // ---- 说明文字独占整行 ----
        TextView sub = ui.text(on
                        ? "每个请求离开这台手机前在本机脱敏，回复里再自动换回原样。"
                        : "脱敏现在是关的：请求原样发往厂商",
                12.5f, M3.ON_SURFACE_VARIANT, false);
        sub.setLineSpacing(ui.dp(2), 1f);
        body.addView(sub, ui.matchWrap(10));

        // ---- 按钮行 ----
        LinearLayout btnRow = ui.row();
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout b1 = PolishedViews.btn(ui, "脱敏设置 ›", 0, "ps", v -> host.post(() -> {
            // 通过 host 找回调：直接由原类传入的反射不必要，改用 Runnable 存在 host tag 太绕，下面用外层设置点击
        }));
        // 点击行为由外部覆盖（见 summaryCard 后的 attachActions）
        b1.setTag("mask_settings_btn");
        LinearLayout.LayoutParams b1lp = ui.wrap();
        b1lp.height = ui.dp(34);
        b1.setLayoutParams(b1lp);
        btnRow.addView(b1);
        body.addView(btnRow, ui.matchWrap(11));

        if (why != null && sum == null) {
            TextView e = ui.text("读不到脱敏汇总：" + why, 12f, M3.ERROR, false);
            body.addView(e, ui.matchWrap(8));
            return body;
        }

        // ---- 统计范围分段 ----
        LinearLayout dayRow = ui.row();
        dayRow.setGravity(Gravity.CENTER_VERTICAL);
        dayRow.addView(ui.text("统计范围", 12.5f, M3.ON_SURFACE_VARIANT, false), PolishedViews.lpW(1f));
        LinearLayout seg = ui.row();
        seg.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        seg.setBackground(ui.round(ui.col(M3.SURFACE_VARIANT), 999f));
        int[] opts = {7, 30};
        for (int i = 0; i < opts.length; i++) {
            final int d = opts[i];
            boolean sel = curDays == d;
            TextView b = ui.text(d + " 天", 12f, sel ? M3.PRIMARY : M3.ON_SURFACE_VARIANT, sel);
            b.setGravity(Gravity.CENTER);
            b.setBackground(sel ? ui.round(ui.polishedCardFill(), 999f) : null);
            b.setOnClickListener(v -> {
                if (curDays != d) {
                    daysCb.onPick(d);
                }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui.dp(72), ui.dp(28));
            if (i > 0) {
                blp.leftMargin = ui.dp(2);
            }
            seg.addView(b, blp);
        }
        LinearLayout.LayoutParams seglp = ui.wrap();
        seglp.height = ui.dp(34);
        seg.setLayoutParams(seglp);
        dayRow.addView(seg);
        body.addView(dayRow, ui.matchWrap(12));

        // ---- 大数字 ----
        long n = sum == null ? 0 : NativeData.lng(sum, "n");
        long distinct = sum == null ? 0 : NativeData.lng(sum, "distinct");
        long requests = sum == null ? 0 : NativeData.lng(sum, "requests");
        LinearLayout bigRow = ui.row();
        bigRow.setGravity(Gravity.BOTTOM);
        TextView big = ui.text(NativeData.count(n), 40, M3.ON_SURFACE, true);
        big.setTypeface(Ui.sansTypeface(true));
        big.setLetterSpacing(-0.03f);
        bigRow.addView(big);
        TextView unit = ui.text("处已脱敏", 13f, M3.ON_SURFACE_VARIANT, true);
        LinearLayout.LayoutParams ulp = ui.wrap();
        ulp.leftMargin = ui.dp(8);
        ulp.bottomMargin = ui.dp(6);
        bigRow.addView(unit, ulp);
        body.addView(bigRow, ui.matchWrap(6));

        if (I18n.isRussian()) {
            // 俄语统计说明较长：上下两行全宽显示，避免两列彼此挤压或断成碎词。
            LinearLayout meta = ui.column();
            TextView types = ui.text(NativeData.count(distinct) + " типов чувствительных данных",
                    11.5f, M3.ON_SURFACE_VARIANT, false);
            types.setMaxLines(2);
            types.setEllipsize(android.text.TextUtils.TruncateAt.END);
            meta.addView(types, ui.matchWrap(0));
            TextView covered = ui.text("Охват запросов: " + NativeData.count(requests),
                    11.5f, M3.ON_SURFACE_VARIANT, false);
            covered.setMaxLines(1);
            covered.setEllipsize(android.text.TextUtils.TruncateAt.END);
            meta.addView(covered, ui.matchWrap(3));
            body.addView(meta, ui.matchWrap(4));
        } else {
            LinearLayout meta = ui.row();
            meta.addView(ui.text(NativeData.count(distinct) + " 种不同的敏感值", 12f,
                    M3.ON_SURFACE_VARIANT, false), PolishedViews.lpW(1f));
            meta.addView(ui.text("覆盖 " + NativeData.count(requests) + " 次请求", 12f,
                    M3.ON_SURFACE_VARIANT, false));
            body.addView(meta, ui.matchWrap(4));
        }

        // ---- 按天柱状图（统一柱宽、虚线网格） ----
        JSONArray dayArr = sum == null ? null : NativeData.arr(sum, "days");
        if (dayArr != null && dayArr.length() > 0) {
            View chart = new MaskBars(ui, dayArr);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(136));
            clp.topMargin = ui.dp(10);
            body.addView(chart, clp);
        }

        // ---- 流向图 ----
        JSONArray agents = sum == null ? null : NativeData.arr(sum, "agents");
        JSONArray providers = sum == null ? null : NativeData.arr(sum, "providers");
        if (agents != null && agents.length() > 0 && providers != null && providers.length() > 0) {
            body.addView(PolishedViews.divider(ui));
            if (I18n.isRussian()) {
                LinearLayout flHead = ui.column();
                flHead.setLayoutParams(ui.matchWrap(4));
                flHead.addView(ui.text("Поток чувствительных данных", 12f,
                        M3.ON_SURFACE_VARIANT, true), ui.matchWrap(0));
                flHead.addView(ui.text("От приложения к провайдеру", 10.5f,
                        M3.ON_SURFACE_VARIANT, false), ui.matchWrap(3));
                body.addView(flHead);
            } else {
                LinearLayout flHead = ui.row();
                flHead.setLayoutParams(ui.matchWrap(4));
                flHead.addView(ui.text("敏感数据流向", 12.5f, M3.ON_SURFACE_VARIANT, true),
                        PolishedViews.lpW(1f));
                flHead.addView(ui.text("来源应用 → 去向供应商", 11f,
                        M3.ON_SURFACE_VARIANT, false));
                body.addView(flHead);
            }

            View flow = new MaskFlow(ui, agents, providers);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(206));
            flp.topMargin = ui.dp(8);
            body.addView(flow, flp);
        }
        return body;
    }

    static void attachActions(View cardRoot, final Ui ui, final Runnable onSettings, final Runnable onOpenDetail) {
        View b1 = findTag(cardRoot, "mask_settings_btn");
        if (b1 != null) {
            b1.setOnClickListener(v -> onSettings.run());
        }
    }

    private static View findTag(View v, String tag) {
        if (tag.equals(v.getTag())) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findTag(g.getChildAt(i), tag);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private static View makeSwitch(Ui ui, boolean on) {
        FrameLayout track = new FrameLayout(ui.ctx);
        track.setBackground(ui.round(on ? ui.col(M3.TERTIARY) : ui.col(M3.OUTLINE_VARIANT), 999f));
        View knob = new View(ui.ctx);
        knob.setBackground(ui.round(0xFFFFFFFF, 999f));
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER_VERTICAL);
        klp.leftMargin = on ? ui.dp(20) : ui.dp(2);
        track.addView(knob, klp);
        track.setClickable(true);
        track.setFocusable(true);
        return track;
    }

    /** 统一样式柱状图：7 根等宽柱 + 顶部圆角 + 虚线基准 + 底部日期。 */
    private static final class MaskBars extends View {
        private final Ui ui;
        private final float[] vals;
        private final String[] labels;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);

        MaskBars(Ui ui, JSONArray arr) {
            super(ui.ctx);
            this.ui = ui;
            int n = arr.length();
            vals = new float[n];
            labels = new String[n];
            String today = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
            for (int i = 0; i < n; i++) {
                JSONObject d = NativeData.at(arr, i);
                vals[i] = d == null ? 0 : (float) NativeData.lng(d, "n");
                String day = d == null ? "" : NativeData.str(d, "day", "");
                if (day.equals(today)) {
                    labels[i] = "今天";
                } else if (day.length() >= 10) {
                    labels[i] = day.substring(5, 7) + "/" + day.substring(8, 10);
                } else {
                    labels[i] = "";
                }
            }
            textP.setTextSize(ui.spPx(10f));
            textP.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float bottom = h - ui.dp(22);
            float top = ui.dp(10);
            float maxV = 1f;
            int peak = 0;
            for (int i = 0; i < vals.length; i++) {
                maxV = Math.max(maxV, vals[i]);
                if (vals[i] > vals[peak]) {
                    peak = i;
                }
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, ui.dp(1)));
            p.setColor(ui.polishedLine());
            p.setPathEffect(new DashPathEffect(new float[]{ui.dp(3), ui.dp(4)}, 0));
            canvas.drawLine(0, top, w, top, p);
            canvas.drawLine(0, (top + bottom) / 2f, w, (top + bottom) / 2f, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            canvas.drawLine(0, bottom, w, bottom, p);

            float step = w / vals.length;
            float barW = Math.min(ui.dp(24), step * 0.42f);
            for (int i = 0; i < vals.length; i++) {
                float ratio = vals[i] / maxV;
                float bh = vals[i] > 0 ? Math.max(ui.dp(4), (bottom - top) * ratio) : 0f;
                float left = step * i + (step - barW) / 2f;
                float right = left + barW;
                boolean isToday = "今天".equals(labels[i]);
                boolean hi = (i == peak || isToday) && vals[i] > 0;
                p.setColor(hi ? ui.col(M3.PRIMARY)
                        : Ui.blend(ui.col(M3.PRIMARY), ui.polishedCardFill(), 0.45f));
                if (vals[i] > 0) canvas.drawRoundRect(new android.graphics.RectF(left, bottom - bh, right, bottom),
                        ui.dp(6), ui.dp(6), p);
                textP.setColor(isToday ? ui.col(M3.PRIMARY) : ui.col(M3.ON_SURFACE_VARIANT));
                textP.setTypeface(Typeface.create(android.graphics.Typeface.DEFAULT,
                        isToday ? Typeface.BOLD : Typeface.NORMAL));
                canvas.drawText(I18n.t(labels[i]), left + barW / 2f, h - ui.dp(4), textP);
            }
        }
    }

    /** 左来源(≤4) → 中脱敏胶囊 → 右供应商(≤5) 平滑贝塞尔流向图，文字与圆点零重叠。 */
    private static final class MaskFlow extends View {
        private final Ui ui;
        private final JSONArray agents, providers;
        private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint nameP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint numP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private static final int[] HUES = {0xFF22C55E, 0xFF2E7CF6, 0xFFF59E0B, 0xFF8B5CF6};

        MaskFlow(Ui ui, JSONArray a, JSONArray p) {
            super(ui.ctx);
            this.ui = ui;
            this.agents = a;
            this.providers = p;
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeCap(Paint.Cap.ROUND);
            nameP.setColor(ui.col(M3.ON_SURFACE));
            nameP.setTypeface(Ui.sansTypeface(true));
            numP.setColor(ui.col(M3.PRIMARY));
            numP.setTypeface(Typeface.MONOSPACE);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            int an = Math.min(agents.length(), 4);
            int pn = Math.min(providers.length(), 5);
            float midX = w * 0.5f;
            float midY = h * 0.5f;
            // 中间胶囊文字：俄语用短词 «Маски»，并按实际文字宽度撑开胶囊，避免溢出。
            String capLabel = I18n.isRussian() ? "Маски" : I18n.t("脱敏");
            Paint capTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
            capTxt.setColor(ui.col(M3.ON_PRIMARY_CONTAINER));
            capTxt.setTextSize(Ui.spPxOf(ui.ctx, 11f));
            capTxt.setTextAlign(Paint.Align.CENTER);
            capTxt.setTypeface(Ui.sansTypeface(true));
            float pillW = ui.dp(46);
            if (I18n.isRussian()) {
                // 仅俄语按实际文字宽度撑开（中文/英文/韩语保持原来的固定宽度）
                pillW = Math.max(pillW, capTxt.measureText(capLabel) + ui.dp(18));
            }
            float pillH = ui.dp(34);

            nameP.setTextSize(Ui.spPxOf(ui.ctx, 11f));
            numP.setTextSize(Ui.spPxOf(ui.ctx, 9.5f));

            float[] ay = new float[an];
            float[] py = new float[pn];
            for (int i = 0; i < an; i++) {
                ay[i] = h * (i + 0.5f) / an;
            }
            for (int i = 0; i < pn; i++) {
                py[i] = h * (i + 0.5f) / pn;
            }

            // 先画线（在文字下层）
            for (int i = 0; i < an; i++) {
                float startX = ui.dp(74);
                lineP.setStrokeWidth(ui.dp(1.4f));
                lineP.setColor(HUES[i % HUES.length]);
                lineP.setAlpha(95);
                path.reset();
                path.moveTo(startX, ay[i] - ui.dp(3));
                path.cubicTo(startX + ui.dp(34), ay[i] - ui.dp(3),
                        midX - pillW / 2f - ui.dp(24), midY - (an - 1) * ui.dp(3) + i * ui.dp(6),
                        midX - pillW / 2f, midY - (an - 1) * ui.dp(3) + i * ui.dp(6));
                canvas.drawPath(path, lineP);
            }
            lineP.setColor(ui.col(M3.PRIMARY));
            lineP.setAlpha(95);
            for (int i = 0; i < pn; i++) {
                float endX = w - ui.dp(108);
                lineP.setStrokeWidth(ui.dp(1.5f) - (i * 0.12f));
                path.reset();
                float oy = midY - (pn - 1) * ui.dp(3.2f) + i * ui.dp(6.4f);
                path.moveTo(midX + pillW / 2f, oy);
                path.cubicTo(midX + pillW / 2f + ui.dp(26), oy,
                        endX - ui.dp(30), py[i] - ui.dp(3), endX, py[i] - ui.dp(3));
                canvas.drawPath(path, lineP);
            }
            lineP.setAlpha(255);

            // 左标签
            for (int i = 0; i < an; i++) {
                JSONObject a = NativeData.at(agents, i);
                String name = NativeData.str(a, "name", NativeData.str(a, "id", "?"));
                long n = NativeData.lng(a, "n");
                float y = ay[i];
                Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
                dot.setColor(HUES[i % HUES.length]);
                canvas.drawCircle(ui.dp(5), y - ui.dp(4), ui.dp(3.2f), dot);
                canvas.drawText(I18n.t(fitText(nameP, name, ui.dp(60))), ui.dp(13), y - ui.dp(1), nameP);
                canvas.drawText(I18n.t(NativeData.tokens(n)), ui.dp(13), y + ui.dp(12), numP);
            }

            // 右标签（色点在左、名称在右）
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            for (int i = 0; i < pn; i++) {
                JSONObject p = NativeData.at(providers, i);
                String name = NativeData.pretty(NativeData.str(p, "name",
                        NativeData.str(p, "id", NativeData.str(p, "provider", "?"))));
                long n = NativeData.lng(p, "n");
                float y = py[i];
                dot.setColor(HUES[(i + 1) % HUES.length]);
                canvas.drawCircle(w - ui.dp(106), y - ui.dp(4), ui.dp(3.2f), dot);
                canvas.drawText(I18n.t(fitText(nameP, name, w - ui.dp(100))), w - ui.dp(97), y - ui.dp(1), nameP);
                canvas.drawText(I18n.t(NativeData.tokens(n)), w - ui.dp(97), y + ui.dp(12), numP);
            }

            // 中间脱敏胶囊（最后画，盖住线头）
            Paint capBg = new Paint(Paint.ANTI_ALIAS_FLAG);
            capBg.setColor(ui.col(M3.PRIMARY_CONTAINER));
            Paint capStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
            capStroke.setStyle(Paint.Style.STROKE);
            capStroke.setStrokeWidth(ui.dp(1.4f));
            capStroke.setColor(ui.col(M3.PRIMARY));
            android.graphics.RectF r = new android.graphics.RectF(midX - pillW / 2f, midY - pillH / 2f,
                    midX + pillW / 2f, midY + pillH / 2f);
            canvas.drawRoundRect(r, pillH / 2f, pillH / 2f, capBg);
            canvas.drawRoundRect(r, pillH / 2f, pillH / 2f, capStroke);
            canvas.drawText(capLabel, midX, midY + ui.dp(4), capTxt);
        }

        private String fitText(Paint paint, String s, float maxW) {
            if (s == null) {
                return "";
            }
            if (paint.measureText(s) <= maxW) {
                return s;
            }
            String out = s;
            while (out.length() > 2 && paint.measureText(out + "…") > maxW) {
                out = out.substring(0, out.length() - 1);
            }
            return out + "…";
        }
    }
}
