package com.magpie.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** 路由页 B 方案的轻量动画 View（流光线、均衡器、脉冲点），离开窗口自动停。 */
final class RouteAnim {

    private RouteAnim() {
    }

    /** 水平流光轨道：深色底的进度条里有一条蓝绿渐变光带循环流过。 */
    static final class FlowTrackView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private ValueAnimator anim;
        private float phase;
        private int trackColor = 0xFFDCE6F2;

        FlowTrackView(Context ctx) {
            super(ctx);
            bg.setColor(trackColor);
            fg.setAntiAlias(true);
        }

        void setTrackColor(int c) {
            trackColor = c;
            bg.setColor(c);
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start();
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        private void start() {
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1600L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        private void stop() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            rect.set(0, 0, w, h);
            float r = h / 2f;
            canvas.drawRoundRect(rect, r, r, bg);
            float band = Math.max(w * 0.32f, dp(26f));
            float left = phase * (w + band * 2f) - band;
            fg.setShader(new LinearGradient(left, 0, left + band, 0,
                    new int[]{0x002E7CF6, 0xFF2E7CF6, 0xFF38D9A9, 0x0038D9A9},
                    new float[]{0f, 0.3f, 0.72f, 1f}, Shader.TileMode.CLAMP));
            canvas.save();
            canvas.clipPath(roundClip(w, h, r));
            canvas.drawRect(left, 0, left + band, h, fg);
            canvas.restore();
        }

        private Path roundClip(float w, float h, float r) {
            Path p = new Path();
            p.addRoundRect(0, 0, w, h, r, r, Path.Direction.CW);
            return p;
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** 6 根跳动的速度均衡器柱。 */
    static final class EqView extends View {
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private float phase;
        private int colorA = 0xFF38D9A9;
        private int colorB = 0xFF2E7CF6;

        EqView(Context ctx) {
            super(ctx);
        }

        void setColors(int a, int b) {
            colorA = a;
            colorB = b;
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start();
        }

        @Override
        protected void onDetachedFromWindow() {
            stop();
            super.onDetachedFromWindow();
        }

        private void start() {
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1100L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        private void stop() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = 6;
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float gap = w * 0.09f;
            float bw = (w - gap * (n - 1)) / n;
            for (int i = 0; i < n; i++) {
                double s = 0.35 + 0.65 * Math.abs(Math.sin(
                        phase * Math.PI * 2.0 + i * 1.05));
                float bh = (float) (h * s);
                float x = i * (bw + gap);
                bar.setColor(i % 2 == 0 ? colorA : colorB);
                float rr = Math.min(bw / 2f, dp(4f));
                canvas.drawRoundRect(new RectF(x, h - bh, x + bw, h), rr, rr, bar);
            }
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** 方案 C 的竖向时间线：淡蓝虚线沿时间线向下流动。 */
    static final class TimelineView extends View {
        private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private float phase;

        TimelineView(Context ctx) {
            super(ctx);
            base.setStyle(Paint.Style.STROKE);
            base.setStrokeWidth(dp(2f));
            base.setColor(0xFFDCE7F7);
            dash.setStyle(Paint.Style.STROKE);
            dash.setStrokeWidth(dp(2.5f));
            dash.setStrokeCap(Paint.Cap.ROUND);
            dash.setColor(0xFF7FB0FF);
        }

        void setColors(int baseColor, int dashColor) {
            base.setColor(baseColor);
            dash.setColor(dashColor);
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1300L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float x = w / 2f;
            canvas.drawLine(x, 0, x, h, base);
            float step = dp(18f);
            float off = phase * step;
            float len = dp(9f);
            for (float y = -step + off; y < h + step; y += step) {
                canvas.drawLine(x, y, x, Math.min(h, y + len), dash);
            }
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** 两个节点之间的横向流动虚线：细虚线沿水平方向循环流动。 */
    static final class DashLineView extends View {
        private final Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private float phase;
        private int color = 0xFF7FB0FF;

        DashLineView(Context ctx) {
            super(ctx);
            dash.setStyle(Paint.Style.STROKE);
            dash.setStrokeWidth(dp(2.5f));
            dash.setStrokeCap(Paint.Cap.ROUND);
            dash.setColor(color);
        }

        void setColor(int c) {
            color = c;
            dash.setColor(c);
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1100L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float y = h / 2f;
            float dashLen = dp(8f);
            float gap = dp(6f);
            float period = dashLen + gap;
            float start = -period + phase * period;
            for (float x = start; x < w; x += period) {
                float x0 = Math.max(0, x);
                float x1 = Math.min(w, x + dashLen);
                if (x1 > x0) {
                    canvas.drawLine(x0, y, x1, y, dash);
                }
            }
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }
    }

    /** 节点图标之间的短流光连接条：整条渐变 + 白色高光循环扫过。 */
    static final class ConnectorBarView extends View {
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path clip = new Path();
        private ValueAnimator anim;
        private float phase;

        ConnectorBarView(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1900L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float r = h / 2f;
            rect.set(0, 0, w, h);
            bar.setShader(new LinearGradient(0, 0, w, 0,
                    new int[]{0xFF93C5FD, 0xFF2E7CF6, 0xFF34D399, 0xFF8B5CF6},
                    new float[]{0f, 0.42f, 0.74f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, bar);

            clip.reset();
            clip.addRoundRect(rect, r, r, Path.Direction.CW);
            float band = w * 0.42f;
            float left = phase * (w + band * 2f) - band;
            shine.setShader(new LinearGradient(left, 0, left + band, 0,
                    new int[]{0x00FFFFFF, 0xB8FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.save();
            canvas.clipPath(clip);
            canvas.drawRect(left, 0, left + band, h, shine);
            canvas.restore();
        }
    }

    /** 呼吸脉冲圆点（用于「回答中」）。 */
    static final class PulseDotView extends View {
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator anim;
        private float phase;
        private int color = 0xFF38D9A9;

        PulseDotView(Context ctx) {
            super(ctx);
        }

        void setColor(int c) {
            color = c;
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (anim != null) {
                return;
            }
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(1400L);
            anim.setInterpolator(new LinearInterpolator());
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                phase = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = Math.min(getWidth(), getHeight());
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = w * 0.16f;
            float haloR = r + (w * 0.5f - r) * phase;
            halo.setColor(color);
            halo.setAlpha((int) (70 * (1f - phase)));
            canvas.drawCircle(cx, cy, haloR, halo);
            dot.setColor(color);
            canvas.drawCircle(cx, cy, r, dot);
        }
    }
}
