package com.magpie.android;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 桌面小部件：显示网关运行状态 + 今日 Token 用量 / 输出速度 / 缓存命中率。
 *
 * <p>数据来自 {@link TodayStats} 的缓存（网关的通知对账线程每约 1 分钟刷新一次，
 * 小部件自己也按系统周期兜底刷新）；点小部件打开 App。点按后不启动网关，
 * 只打开主界面，避免误触拉起服务。
 */
public class MagpieWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        final Context app = context.getApplicationContext();
        refresh(app);
        // 网关在跑时顺手刷一次今日用量（短超时，失败不影响显示）
        if (GatewayService.isAlive() || GatewayService.isReady()) {
            final PendingResult pr = goAsync();
            Thread t = new Thread(() -> {
                try {
                    if (TodayStats.refresh(app)) {
                        refresh(app);
                    }
                } catch (Throwable ignored) {
                } finally {
                    try {
                        pr.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }, "magpie-widget-refresh");
            t.setDaemon(true);
            t.start();
        }
    }

    @Override
    public void onEnabled(Context context) {
        super.onEnabled(context);
        refresh(context);
    }

    /** 把所有已放置的小部件刷新成当前缓存数据。 */
    static void refresh(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            ComponentName cn = new ComponentName(app, MagpieWidgetProvider.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) {
                return;
            }
            for (int id : ids) {
                mgr.updateAppWidget(id, build(app));
            }
        } catch (Throwable ignored) {
        }
    }

    private static RemoteViews build(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_magpie);
        // Widget layouts are inflated by the launcher with the system locale; set the
        // labels from the in-app language preference explicitly so they stay in sync.
        v.setTextViewText(R.id.widget_lbl_tokens, I18n.s(R.string.widget_today_tokens));
        v.setTextViewText(R.id.widget_lbl_total, I18n.s(R.string.widget_token_total));
        v.setTextViewText(R.id.widget_lbl_speed, I18n.s(R.string.widget_output_speed));
        v.setTextViewText(R.id.widget_lbl_unit, I18n.s(R.string.widget_speed_unit));
        v.setTextViewText(R.id.widget_lbl_cache, I18n.s(R.string.widget_cache_hit));
        v.setTextViewText(R.id.widget_lbl_open, I18n.s(R.string.widget_open_hint));
        boolean running = GatewayService.isAlive() || GatewayService.isReady();
        v.setTextViewText(R.id.widget_status, I18n.t(running ? "● 运行中" : "○ 未运行"));
        v.setTextColor(R.id.widget_status, running ? 0xFF0B6B4A : 0xFF6B7688);
        v.setInt(R.id.widget_status, "setBackgroundResource",
                running ? R.drawable.widget_status_bg : R.drawable.widget_status_off_bg);

        TodayStats.Snapshot s = TodayStats.get(ctx);
        if (s.valid()) {
            v.setTextViewText(R.id.widget_tokens, I18n.t(TodayStats.tokensText(ctx)));
            v.setTextViewText(R.id.widget_speed, I18n.t(TodayStats.speedText(ctx)));
            v.setTextViewText(R.id.widget_cache, I18n.t(TodayStats.cacheText(ctx)));
            int prog = (int) Math.round(Math.max(0, Math.min(100, s.cacheHit)) * 10);
            v.setProgressBar(R.id.widget_cache_bar, 1000, prog, false);
            String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(s.at));
            v.setTextViewText(R.id.widget_updated, I18n.t("今日统计 · 更新 " + time));
        } else {
            v.setTextViewText(R.id.widget_tokens, I18n.t("—"));
            v.setTextViewText(R.id.widget_speed, I18n.t("—"));
            v.setTextViewText(R.id.widget_cache, I18n.t("—"));
            v.setProgressBar(R.id.widget_cache_bar, 1000, 0, false);
            v.setTextViewText(R.id.widget_updated,
                    I18n.t(running ? "等待网关同步数据…" : "网关未运行 · 点按查看"));
        }

        Intent open = new Intent(ctx, NativeHome.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        v.setOnClickPendingIntent(R.id.widget_root, pi);
        return v;
    }
}
