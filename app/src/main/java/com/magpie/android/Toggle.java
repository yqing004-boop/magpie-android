package com.magpie.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.animation.DecelerateInterpolator;
import android.widget.CompoundButton;

/**
 * 全站统一的开关：药丸轨道 + 圆钮 + 轨道里的 ON / OFF 字。
 *
 * <p><b>为什么不用平台 {@code Switch}</b>：系统 Switch 的轨道和圆钮是固有 drawable，
 * 画不出「轨道里写 ON / OFF」，圆钮也不能一边蓝一边白。当设置项很多、每行右边都是
 * 一根看不出状态的滑块时，整页读起来很累 —— 带字之后一眼就能认出开还是关。
 *
 * <p><b>继承 {@link CompoundButton}</b>，所以行为和原来的 Switch 完全一致：
 * 点按自动翻状态，{@code setChecked} / {@code isChecked} /
 * {@code setOnCheckedChangeListener} / {@code setEnabled} 都照旧，
 * 各处只要把构造换成 {@link Ui#toggle} 即可，其它代码一行不动。
 *
 * <p><b>视觉参数</b>（与参考实现逐项对齐，改之前先确认整体协调）：
 * <ul>
 *   <li>轨道 54dp × 29dp，圆钮直径 23dp（上下各留 3dp）</li>
 *   <li>ON / OFF 字 9sp 粗体，各占圆钮对面那半边</li>
 *   <li>开：蓝色纵向渐变（#57AAEF → #4A9DE8 → #3E93E5），白字白钮</li>
 *   <li>关：主题浅底 + 细描边，穷时回退白底 + #E1E4E8 边，蓝字蓝钮</li>
 *   <li>动画 160ms 减速收尾，不带过冲</li>
 * </ul>
 *
 * <p>蓝色刻意不跟主题种子色走：深浅主题下都是同一个蓝，开关在两种主题里
 * 观感一致（跟随种子色会让某些主题下变成灰绿，认不出是开关）。
 */
public final class Toggle extends CompoundButton {

    /** 轨道宽。 */
    private static final int TRACK_W_DP = 46;
    /** 轨道高。 */
    private static final int TRACK_H_DP = 27;
    /** 圆钮直径。 */
    private static final int THUMB_D_DP = 21;
    /** 文字标签字号兜底。 */
    private static final float LABEL_SP = 13f;
    /** 轨道内圆钮左右各留的空。 */
    private static final int INSET_DP = 3;
    /** 左侧文字标签与轨道之间的间距。 */
    private static final int LABEL_GAP_DP = 10;
    /** 滑动动画时长。 */
    private static final int ANIM_MS = 160;

    private static final int BLUE = 0xFF4A9DE8;
    private static final int BLUE_TOP = 0xFF57AAEF;
    private static final int BLUE_BOTTOM = 0xFF3E93E5;
    private static final int WHITE = 0xFFFFFFFF;
    /** 关态轨道底色（浅色主题下由宿主注入，缺省纯白）。 */
    private static final int OFF_TRACK_FALLBACK = 0xFFFFFFFF;
    /** 关态描边（缺省极浅灰）。 */
    private static final int OFF_BORDER_FALLBACK = 0xFFE1E4E8;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF trackInner = new RectF();

    private float progress;
    private ValueAnimator anim;
    private int offTrack = OFF_TRACK_FALLBACK;
    private int offBorder = OFF_BORDER_FALLBACK;

    private final float density;

    public Toggle(Context ctx) {
        super(ctx);
        // Use the same layout scale as the parent; physical dp alone cropped the
        // track whenever the App's small layout mode gave this view less space.
        density = ctx.getResources().getDisplayMetrics().density * Ui.uiScaleOf(ctx);
        // 去掉系统自带的按钮图形与背景：全部由 onDraw 自绘。
        setButtonDrawable(null);
        setBackground(null);
        setPadding(0, 0, 0, 0);
        setClickable(true);
        setFocusable(true);
        // 不设 OnClickListener：CompoundButton 自带 performClick() → toggle()，
        // 再设一个会翻两次，表现成「点不动」。
        textPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(sp(LABEL_SP));
        progress = isChecked() ? 1f : 0f;
    }

    /** 关态轨道与描边跟随主题：调用方在构造后立刻设置，避免白底主题下刺眼。 */
    void style(int trackColor, int borderColor) {
        this.offTrack = trackColor;
        this.offBorder = borderColor;
        invalidate();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }

    @Override
    public void setChecked(boolean checked) {
        if (isChecked() == checked) {
            super.setChecked(checked);
            progress = checked ? 1f : 0f;
            invalidate();
            return;
        }
        super.setChecked(checked);
        animateTo(checked ? 1f : 0f);
    }

    private void animateTo(float target) {
        if (anim != null) {
            anim.cancel();
        }
        if (!isAttachedToWindow()) {
            // 还没上屏（批量构建 UI 时）直接落位，不播动画。
            progress = target;
            invalidate();
            return;
        }
        anim = ValueAnimator.ofFloat(progress, target);
        anim.setDuration(ANIM_MS);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.start();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int trackW = dp(TRACK_W_DP);
        int trackH = dp(TRACK_H_DP);
        CharSequence label = getText();
        int labelW = 0;
        if (label != null && label.length() > 0) {
            textPaint.setTextSize(getTextSize());
            labelW = (int) Math.ceil(textPaint.measureText(label.toString())) + dp(LABEL_GAP_DP);
        }
        // 给了 MATCH_PARENT 就用满，不给才退回「文字 + 轨道」的自然宽度。
        int wantW = getPaddingLeft() + labelW + trackW + getPaddingRight() + dp(2);
        int specW = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY
                && specW > wantW) {
            wantW = specW;
        }
        int wantH = trackH + getPaddingTop() + getPaddingBottom() + dp(2);
        if (label != null && label.length() > 0) {
            wantH = Math.max(wantH, (int) Math.ceil(getTextSize() * 1.4f)
                    + getPaddingTop() + getPaddingBottom());
        }
        setMeasuredDimension(
                resolveSize(wantW, widthSpec), resolveSize(wantH, heightSpec));
    }

    private int primaryColor() {
        return M3.current(getContext())[M3.PRIMARY];
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float alpha = isEnabled() ? 1f : 0.45f;
        if (isPressed() && isEnabled()) {
            alpha *= 0.92f;
        }

        float margin = dp(1);
        float contentW = Math.max(0, w - getPaddingLeft() - getPaddingRight());
        float contentH = Math.max(0, h - getPaddingTop() - getPaddingBottom());
        float scale = UiBounds.trackScale(contentW - 2 * margin, contentH - 2 * margin,
                dp(TRACK_W_DP), dp(TRACK_H_DP));
        if (scale <= 0f) return;
        float trackW = dp(TRACK_W_DP) * scale;
        float trackH = dp(TRACK_H_DP) * scale;
        float trackLeft = w - getPaddingRight() - margin - trackW;
        float trackTop = getPaddingTop() + (contentH - trackH) / 2f;
        trackRect.set(trackLeft, trackTop, trackLeft + trackW, trackTop + trackH);
        float radius = trackH / 2f;

        // 干净无字滑动开关：关态浅灰实底，开态主题主色按 progress 叠加，无描边、无 ON/OFF 字。
        trackPaint.setShader(null);
        trackPaint.setStyle(Paint.Style.FILL);
        trackPaint.setColor(offTrack);
        trackPaint.setAlpha((int) (255 * alpha));
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

        if (progress > 0.01f) {
            trackPaint.setColor(primaryColor());
            trackPaint.setAlpha((int) (255 * alpha * progress));
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint);
        }

        // 白色圆钮
        float thumbR = dp(THUMB_D_DP) * scale / 2f;
        float inset = dp(INSET_DP) * scale;
        float offCx = trackLeft + inset + thumbR;
        float onCx = trackLeft + trackW - inset - thumbR;
        float cx = offCx + (onCx - offCx) * progress;
        float cy = trackTop + trackH / 2f;
        thumbPaint.setColor(WHITE);
        thumbPaint.setAlpha((int) (255 * alpha));
        canvas.drawCircle(cx, cy, thumbR, thumbPaint);

        // 左侧文字标签（调用方给 Toggle 自己 setText 时保留支持）：无衬线字体
        CharSequence label = getText();
        if (label != null && label.length() > 0) {
            textPaint.setColor(getCurrentTextColor());
            textPaint.setAlpha((int) (255 * (isEnabled() ? 1f : 0.45f)));
            textPaint.setTextSize(getTextSize());
            textPaint.setTextAlign(Paint.Align.LEFT);
            android.graphics.Typeface tf = getTypeface();
            textPaint.setTypeface(tf != null ? tf
                    : Ui.sansTypeface(false));
            float labelY = cy - (textPaint.descent() + textPaint.ascent()) / 2f;
            canvas.drawText(label.toString(), getPaddingLeft(), labelY, textPaint);
        }
    }

}
