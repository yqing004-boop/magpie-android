package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 统一规范的两类弹窗：
 * <ul>
 *   <li>{@link #anchorPicker}：点筛选条按钮时，紧贴筛选框下方弹出的下拉卡片
 *       （不再从底部升起、不写死高度、不露半截卡片，选中行蓝字蓝勾同色）。</li>
 *   <li>{@link #centerCard}：居中圆角 24 白卡弹窗（更新说明、自动签到等），
 *       高度随内容自适应，主按钮为满宽圆角矩形（修掉系统弹窗的椭圆蛋按钮）。</li>
 * </ul>
 */
final class PopDialogs {

    interface Body {
        void build(LinearLayout into);
    }

    private PopDialogs() {
    }

    // ------------------------------------------------------------------
    // 无字 on/off 滑动开关（继承 CompoundButton，setChecked/监听器/失败回拨全部原生兼容）
    // ------------------------------------------------------------------

    static final class SwitchPill extends CompoundButton {
        private final Ui ui;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();

        SwitchPill(Context ctx, Ui ui, boolean on) {
            // 注意：super(ctx) 内部（CompoundButton 构造器）会调用 setChecked()，
            // 此时子类字段（ui、trackPaint）尚未初始化。因此字段初始化、setChecked 放在 super 之后，
            // 并且重写的 setChecked 里绝不碰这些字段。
            super(ctx);
            this.ui = ui;
            setButtonDrawable(null);
            setBackground(null);
            setMinWidth(0);
            setMinimumWidth(0);
            setMinHeight(0);
            setMinimumHeight(0);
            // 代码 new 的 CompoundButton 子类没有 XML 样式带来的 android:clickable，
            // 不显式设的话点击没反应（1.8.516 修）。
            setClickable(true);
            setFocusable(true);
            super.setChecked(on);
            knobPaint.setColor(0xFFFFFFFF);
            trackPaint.setColor(on ? ui.col(M3.PRIMARY) : offTrackColor());
        }

        private int offTrackColor() {
            if (ui == null) {
                return 0xFFDCE2EC;
            }
            return ui.col(M3.SURFACE_CONTAINER_HIGH);
        }

        @Override
        public void setChecked(boolean checked) {
            super.setChecked(checked);
            // 颜色在 onDraw 里统一按 isChecked() 设置；构造期间 ui/trackPaint 可能未就绪，这里只做重绘
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(ui.dp(46), ui.dp(27));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) {
                return;
            }
            float r = h / 2f;
            trackRect.set(0, 0, w, h);
            trackPaint.setColor(isChecked() ? ui.col(M3.PRIMARY) : offTrackColor());
            canvas.drawRoundRect(trackRect, r, r, trackPaint);
            float pad = ui.dp(3);
            float kr = r - pad;
            float kx = isChecked() ? (w - pad - kr) : (pad + kr);
            canvas.drawCircle(kx, r, kr, knobPaint);
        }
    }

    // ------------------------------------------------------------------
    // 下拉卡片：锚定在筛选框下方 8dp，左右与筛选框对齐
    // ------------------------------------------------------------------

    static Dialog anchorPicker(final Activity act, final Ui ui, final View anchor,
                               final String title, final List<String> labels,
                               final List<String> values, final String currentValue,
                               final Consumer<String> onPick) {
        final Dialog dlg = new Dialog(act);
        dlg.setCancelable(true);
        dlg.setCanceledOnTouchOutside(true);

        LinearLayout root = ui.column();
        root.setBackground(ui.cardBg());
        root.setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(10));

        // 顶部小标题行
        LinearLayout head = ui.row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(ui.dp(6), 0, ui.dp(6), ui.dp(8));
        TextView t = ui.text(title, 13f, M3.ON_SURFACE_VARIANT, true);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView meta = ui.text(labels.size() + " 个选项", 11f, M3.ON_SURFACE_VARIANT, false);
        head.addView(meta);
        root.addView(head);

        final int rowH = ui.dp(42);
        final int gap = ui.dp(4);

        ScrollView sc = new ScrollView(act);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout list = ui.column();
        String cur = currentValue == null ? "" : currentValue;

        for (int i = 0; i < labels.size(); i++) {
            final String value = values.get(i);
            final String label = labels.get(i);
            final boolean on = value.equals(cur);

            LinearLayout item = ui.row();
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(12));

            GradientDrawable bg = on
                    ? ui.round(ui.col(M3.PRIMARY_CONTAINER), 11f)
                    : ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 11f);
            item.setBackground(bg);
            item.setClickable(true);
            item.setFocusable(true);
            Motion.press(item, 0.985f, false);

            TextView name = ui.text(label, 13f, on ? M3.ON_PRIMARY_CONTAINER : M3.ON_SURFACE, on);
            if (!on) {
                name.setTypeface(Ui.sansTypeface(false));
            }
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            item.addView(name, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (on) {
                ImageView ck = ui.icon(R.drawable.ic_check, M3.PRIMARY, 16f);
                LinearLayout.LayoutParams cklp = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
                cklp.leftMargin = ui.dp(8);
                item.addView(ck, cklp);
            }

            item.setOnClickListener(v -> {
                dlg.dismiss();
                if (onPick != null) {
                    onPick.accept(value);
                }
            });

            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowH);
            if (i < labels.size() - 1) {
                ilp.bottomMargin = gap;
            }
            list.addView(item, ilp);
        }
        sc.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams wa = w.getAttributes();
            wa.dimAmount = 0.36f;
            w.setAttributes(wa);
            w.setWindowAnimations(android.R.style.Animation_Dialog);
        }

        dlg.setContentView(root);
        dlg.setOnShowListener(d -> applyPickerPosition(act, ui, dlg, root, sc, list, anchor, rowH, gap));
        dlg.show();
        applyPickerPosition(act, ui, dlg, root, sc, list, anchor, rowH, gap);
        return dlg;
    }

    private static void applyPickerPosition(Activity act, Ui ui, Dialog dlg, View root,
                                            ScrollView sc, ViewGroup list, View anchor,
                                            int rowH, int gap) {
        try {
            Window w = dlg.getWindow();
            if (w == null || anchor == null) {
                return;
            }
            android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
            int screenW = dm.widthPixels;
            int screenH = dm.heightPixels;

            // 优先对齐整个筛选条（下拉按钮的父容器 bar）；太小则退回按钮本身
            View bar = anchor;
            if (anchor.getParent() instanceof View
                    && !(anchor.getParent() instanceof android.widget.ScrollView)) {
                View p = (View) anchor.getParent();
                if (p.getWidth() >= ui.dp(180)) {
                    bar = p;
                }
            }
            int[] loc = new int[2];
            bar.getLocationInWindow(loc);
            int barW = bar.getWidth();
            int barH = bar.getHeight();

            int minW = Math.min(screenW - ui.dp(32), ui.dp(250));
            int widthPx = Math.max(minW, barW);
            widthPx = Math.min(widthPx, screenW - ui.dp(32));
            int x = loc[0];
            x = Math.max(ui.dp(16), Math.min(x, screenW - ui.dp(16) - widthPx));

            // 高度按 ScrollView 里的 list 行数算：sc 只有一个直接子项（list 容器），
            // 数 sc 的子项永远只得到 1 行 → 限高失效。子项已测量就用实测高度，否则按 rowH 兜底。
            int contentRowsH = childListHeight(list, rowH, gap);
            int rowPitch = rowH + gap;

            // 分别算锚点下 / 上的可用列表高度（扣掉弹窗固定 chrome 与屏幕边缘留白）
            int chromeH = ui.dp(12) + ui.dp(24) + ui.dp(8) + ui.dp(10);
            int edgeH = ui.dp(44);
            int belowY = loc[1] + barH + ui.dp(8);
            int aboveBottom = loc[1] - ui.dp(8);
            int belowAvail = screenH - belowY - chromeH - edgeH;
            int aboveAvail = aboveBottom - chromeH - edgeH;

            // 下方放不下整份列表时，比较锚点上下哪边空间大，决定向下还是向上弹
            boolean up = contentRowsH > belowAvail && aboveAvail > belowAvail;
            int availListH = up ? aboveAvail : belowAvail;
            int maxRows = Math.max(3, Math.min(8, (availListH + gap) / rowPitch));
            int maxRowsH = maxRows * rowH + (maxRows - 1) * gap;

            LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) sc.getLayoutParams();
            if (slp != null) {
                slp.height = contentRowsH > maxRowsH ? maxRowsH : ViewGroup.LayoutParams.WRAP_CONTENT;
                sc.setLayoutParams(slp);
            }

            int gravity = up ? Gravity.BOTTOM : Gravity.TOP;
            w.setGravity(gravity | Gravity.START);
            w.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.gravity = gravity | Gravity.START;
            lp.x = x;
            // BOTTOM 重力时 y 是距屏底的偏移：窗口底边停在锚点上方 8dp。
            lp.y = up ? screenH - aboveBottom : belowY;
            w.setAttributes(lp);
            if (w.getWindowManager() != null) {
                w.getWindowManager().updateViewLayout(w.getDecorView(), lp);
            }
        } catch (Throwable ignored) {
        }
    }

    private static int childListHeight(ViewGroup list, int rowH, int gap) {
        int n = list.getChildCount();
        if (n <= 0) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < n; i++) {
            int h = list.getChildAt(i).getMeasuredHeight();
            total += h > 0 ? h : rowH;
            if (i < n - 1) {
                total += gap;
            }
        }
        return total;
    }

    // ------------------------------------------------------------------
    // 居中圆角卡片弹窗：宽 88%、圆角 24、高度随内容、满宽圆角矩形按钮
    // ------------------------------------------------------------------

    static Dialog centerCard(final Activity act, final Ui ui, String title, String tagText,
                             String sub, String btnLabel, final Body bodyBuilder,
                             final Runnable onPrimary) {
        return centerCard(act, ui, title, tagText, sub, btnLabel, bodyBuilder, onPrimary,
                null, null);
    }

    /** 同上，但多一颗次要文字按钮（如「取消」）。 */
    static Dialog centerCard(final Activity act, final Ui ui, String title, String tagText,
                             String sub, String btnLabel, final Body bodyBuilder,
                             final Runnable onPrimary, String secondaryLabel,
                             final Runnable onSecondary) {
        final Dialog dlg = new Dialog(act);
        dlg.setCancelable(true);
        dlg.setCanceledOnTouchOutside(true);

        LinearLayout root = ui.column();
        root.setBackground(ui.round(ui.polishedCardFill(), 24f));
        root.setPadding(ui.dp(20), ui.dp(22), ui.dp(20), ui.dp(18));

        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = ui.text(title, 19f, M3.ON_SURFACE, true);
        top.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (tagText != null && !tagText.isEmpty()) {
            TextView tag = ui.text(tagText, 12f, M3.ON_PRIMARY_CONTAINER, true);
            tag.setTypeface(android.graphics.Typeface.MONOSPACE);
            tag.setSingleLine(true);
            tag.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 999f));
            tag.setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.leftMargin = ui.dp(8);
            top.addView(tag, tlp);
        }
        root.addView(top);

        if (sub != null && !sub.isEmpty()) {
            TextView s = ui.text(sub, 12.5f, M3.ON_SURFACE_VARIANT, false);
            s.setLineSpacing(ui.dp(2), 1f);
            s.setLayoutParams(ui.matchWrap(5));
            root.addView(s);
        }

        final LinearLayout bodyBox = ui.column();
        LinearLayout.LayoutParams blp = ui.matchWrap(sub != null && !sub.isEmpty() ? 14 : 12);
        bodyBox.setLayoutParams(blp);
        if (bodyBuilder != null) {
            try {
                bodyBuilder.build(bodyBox);
            } catch (Throwable t) {
                android.util.Log.e("PopDialogs", "centerCard body build failed", t);
                AppTrace.add("ui", "centerCard body !! " + t);
                TextView err = ui.text("内容加载异常：" + t.getClass().getSimpleName(),
                        12.5f, M3.ERROR, false);
                bodyBox.addView(err);
            }
        }
        root.addView(bodyBox);

        if (btnLabel != null && !btnLabel.isEmpty()) {
            LinearLayout btn = ui.row();
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(ui.round(ui.col(M3.PRIMARY), 14f));
            TextView bt = ui.text(btnLabel, 14.5f, M3.ON_PRIMARY, true);
            btn.addView(bt);
            btn.setClickable(true);
            btn.setFocusable(true);
            Motion.press(btn);
            btn.setOnClickListener(v -> {
                try {
                    if (onPrimary != null) {
                        onPrimary.run();
                    }
                } finally {
                    dlg.dismiss();
                }
            });
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
            btnLp.topMargin = ui.dp(16);
            root.addView(btn, btnLp);
        }

        if (secondaryLabel != null && !secondaryLabel.isEmpty()) {
            TextView sec = ui.text(secondaryLabel, 14f, M3.ON_SURFACE, false);
            sec.setGravity(Gravity.CENTER);
            sec.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f,
                    ui.col(M3.OUTLINE_VARIANT), 1f));
            sec.setClickable(true);
            sec.setFocusable(true);
            Motion.press(sec);
            sec.setOnClickListener(v -> {
                try {
                    if (onSecondary != null) {
                        onSecondary.run();
                    }
                } finally {
                    dlg.dismiss();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44));
            slp.topMargin = ui.dp(10);
            root.addView(sec, slp);
        }

        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams wa = w.getAttributes();
            wa.dimAmount = 0.42f;
            w.setAttributes(wa);
            w.setGravity(Gravity.CENTER);
        }

        dlg.setContentView(root);
        final int widthPx = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.88f);
        dlg.setOnShowListener(d -> applyCenterSize(w, widthPx));
        dlg.show();
        applyCenterSize(dlg.getWindow(), widthPx);
        return dlg;
    }

    private static void applyCenterSize(Window w, int widthPx) {
        try {
            if (w == null) {
                return;
            }
            w.setGravity(Gravity.CENTER);
            w.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT);
        } catch (Throwable ignored) {
        }
    }
}
