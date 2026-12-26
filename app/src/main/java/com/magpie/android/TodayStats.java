package com.magpie.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 今日用量摘要：桌面小部件和通知栏共用。
 *
 * <p>数据来自本机 magpie 的 {@code /api/usage?period=today}：请求数、错误数、花费
 * （桌面小部件用）以及今日 token 总量、输出速度、缓存命中率（通知栏用）。
 * 结果缓存进 {@code magpie_prefs}，网关重启或进程重建后也能先显示上一次的数字。
 *
 * <p>这里不走 {@link MagpieApi#get}：那条路带 401 自愈（会重启网关），通知线程里
 * 不能触发重启；直接做一个短超时的只读请求，失败就保留旧数据。
 */
final class TodayStats {

    private static final String K_CALLS = "today_calls";
    private static final String K_ERRORS = "today_errors";
    private static final String K_COST = "today_cost";
    private static final String K_TOKENS = "today_tokens";
    private static final String K_SPEED = "today_speed";
    private static final String K_CACHE_HIT = "today_cache_hit";
    private static final String K_AT = "today_stats_at";

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private TodayStats() {
    }

    static final class Snapshot {
        long calls;
        long errors;
        double cost;
        long tokens;
        /** 输出速度（token/秒），0 表示没有计时数据。 */
        double speed;
        /** 缓存命中率（0-100）。 */
        double cacheHit;
        /** 上次成功刷新的时间（毫秒），0 表示还没有数据。 */
        long at;

        boolean valid() {
            return at > 0;
        }
    }

    static Snapshot get(Context ctx) {
        SharedPreferences sp = Prefs.shared(ctx);
        Snapshot s = new Snapshot();
        s.calls = sp.getLong(K_CALLS, 0);
        s.errors = sp.getLong(K_ERRORS, 0);
        s.cost = Double.longBitsToDouble(sp.getLong(K_COST, Double.doubleToLongBits(0)));
        s.tokens = sp.getLong(K_TOKENS, 0);
        s.speed = Double.longBitsToDouble(sp.getLong(K_SPEED, Double.doubleToLongBits(0)));
        s.cacheHit = Double.longBitsToDouble(sp.getLong(K_CACHE_HIT, Double.doubleToLongBits(0)));
        s.at = sp.getLong(K_AT, 0);
        return s;
    }

    private static void save(Context ctx, Snapshot s) {
        Prefs.shared(ctx).edit()
                .putLong(K_CALLS, s.calls)
                .putLong(K_ERRORS, s.errors)
                .putLong(K_COST, Double.doubleToLongBits(s.cost))
                .putLong(K_TOKENS, s.tokens)
                .putLong(K_SPEED, Double.doubleToLongBits(s.speed))
                .putLong(K_CACHE_HIT, Double.doubleToLongBits(s.cacheHit))
                .putLong(K_AT, s.at)
                .apply();
    }

    private static void applyFormats(Context ctx) {
        try {
            NativeData.setUnitMode(Prefs.unitMode(ctx));
            NativeData.setCurrency(Prefs.currencyMode(ctx) == 1 ? "¥" : "$");
        } catch (Throwable ignored) {
        }
    }

    /** 桌面小部件用的请求数（已格式化）。 */
    static String callsText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "—";
        }
        applyFormats(ctx);
        return NativeData.count(s.calls);
    }

    /** 桌面小部件用的费用（已格式化）。 */
    static String costText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "—";
        }
        applyFormats(ctx);
        return NativeData.cost(s.cost);
    }

    /** 桌面小部件用的错误数。 */
    static String errorsText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "—";
        }
        return String.valueOf(s.errors);
    }

    /** 小部件：今日 Token 总量（如 214M）。 */
    static String tokensText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "—";
        }
        applyFormats(ctx);
        return NativeData.tokens(s.tokens);
    }

    /** 小部件：输出速度数值（如 181；无数据显示 —）。 */
    static String speedText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid() || s.speed <= 0) {
            return "—";
        }
        return I18n.format(Locale.US, s.speed >= 100 ? "%.0f" : "%.1f", s.speed);
    }

    /** 小部件：缓存命中率（如 99.9%）。 */
    static String cacheText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "—";
        }
        applyFormats(ctx);
        return NativeData.percent(s.cacheHit);
    }

    /** 通知栏折叠态摘要：今日 token 用量 · 输出速度 · 缓存命中率。没数据返回 ""。 */
    static String notifLine(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "";
        }
        applyFormats(ctx);
        String tok = NativeData.tokens(s.tokens);
        String speed = s.speed > 0
                ? I18n.format(Locale.US, "%.0f", s.speed) + " token/秒"
                : "—";
        String hit = NativeData.percent(s.cacheHit);
        return "今日 " + tok + " token · " + speed + " · 缓存 " + hit;
    }

    /** 通知栏展开态明细。 */
    static String notifBigText(Context ctx) {
        Snapshot s = get(ctx);
        if (!s.valid()) {
            return "";
        }
        applyFormats(ctx);
        String tok = NativeData.tokens(s.tokens);
        String speed = s.speed > 0
                ? I18n.format(Locale.US, "%.0f", s.speed) + " token/秒"
                : "—";
        String hit = NativeData.percent(s.cacheHit);
        return "今日 token 用量 " + tok + "\n输出速度 " + speed + " · 缓存命中率 " + hit;
    }

    /**
     * 后台拉一次今日用量；数字有变化返回 true。失败保留旧数据返回 false。
     */
    static boolean refresh(Context ctx) {
        if (ctx == null || Prefs.dashboardActive(ctx)) {
            return false;
        }
        if (!BUSY.compareAndSet(false, true)) {
            return false;
        }
        HttpURLConnection c = null;
        try {
            int port = GatewayService.webPort(ctx);
            URL url = new URL("http://127.0.0.1:" + port + "/api/usage?period=today");
            c = (HttpURLConnection) MagpieApi.openMaybeLocal(url);
            c.setConnectTimeout(2500);
            c.setReadTimeout(6000);
            c.setRequestProperty("Cookie", "magpie_web_" + port + "=" + Prefs.webKey(ctx));
            c.setRequestProperty("Accept", "application/json");
            if (c.getResponseCode() != 200) {
                return false;
            }
            String body;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 14);
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 4 * 1024 * 1024) {
                        return false;   // 异常大的响应不读
                    }
                    bos.write(buf, 0, n);
                }
                body = bos.toString("UTF-8");
            }
            JSONObject o = new JSONObject(body);
            Snapshot ns = new Snapshot();
            ns.calls = o.optLong("calls", 0);
            ns.errors = o.optLong("errors", 0);
            ns.cost = o.optDouble("cost", 0);
            long in = o.optLong("input", 0);
            long out = o.optLong("output", 0);
            long cr = o.optLong("cache_read", 0);
            long cw = o.optLong("cache_write", 0);
            ns.tokens = in + out + cr + cw;
            ns.cacheHit = NativeData.cacheHit(o);
            double speed = NativePageOverview.medianSpeed(o);
            if (speed <= 0) {
                long decodeMs = o.optLong("decode_ms", 0);
                long decodeOut = o.optLong("decode_out", 0);
                if (decodeMs > 0 && decodeOut > 0) {
                    speed = decodeOut * 1000.0 / decodeMs;
                }
            }
            ns.speed = speed;
            ns.at = System.currentTimeMillis();
            Snapshot old = get(ctx);
            save(ctx, ns);
            return old.at == 0
                    || old.calls != ns.calls
                    || old.errors != ns.errors
                    || old.tokens != ns.tokens
                    || Math.abs(old.cost - ns.cost) > 1e-9
                    || Math.abs(old.speed - ns.speed) > 0.05
                    || Math.abs(old.cacheHit - ns.cacheHit) > 0.005;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
            BUSY.set(false);
        }
    }
}
