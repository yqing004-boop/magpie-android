package com.magpie.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** 两端纯圆头的细进度条（替代系统方形 ProgressBar 塞进圆角槽的效果）。 */
final class RoundBar extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int trackColor = 0xFFEEF1F6;
    private int fillColor = 0xFF2E7CF6;
    private float fillPct;

    RoundBar(Context ctx, int heightDp) {
        super(ctx);
        setMinimumHeight(dp(heightDp));
        setMinimumWidth(dp(20));
    }

    void setColors(int track, int fill) {
        trackColor = track;
        fillColor = fill;
        invalidate();
    }

    void setFill(double pct0to100) {
        fillPct = (float) Math.max(0.0, Math.min(100.0, pct0to100));
        invalidate();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize(dp(120), widthMeasureSpec),
                resolveSize(getMinimumHeight(), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float r = h / 2f;
        paint.setColor(trackColor);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, r, r, paint);
        if (fillPct > 0f) {
            float fw = Math.max(h, w * fillPct / 100f);
            if (fw > w) {
                fw = w;
            }
            paint.setColor(fillColor);
            rect.set(0, 0, fw, h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }
}
