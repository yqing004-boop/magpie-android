package com.magpie.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数据层的小工具：把 magpie 的 JSON 取成界面要的那几个数，以及人话格式化。
 *
 * <p>原则：字段一律当「可能没有」处理（{@code optInt} / {@code optDouble}），
 * magpie 改字段时界面最多少显示一块，不会整页崩。
 */
final class NativeData {

    private static final Pattern TZ = Pattern.compile("([+-]\\d{2}):(\\d{2})$");
    private static final SimpleDateFormat ISO;

    static {
        ISO = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
        ISO.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    private NativeData() {
    }

    // ------------------------------------------------------------------
    // 数字单位：英文 K/M/B ↔ 中文 万/亿
    // ------------------------------------------------------------------

    /** 触感反馈总开关（用户可在 设置 → 控制台 里关掉）。默认开。 */
    private static volatile boolean hapticEnabled = true;

    static void setHapticEnabled(boolean on) {
        hapticEnabled = on;
    }

    static boolean hapticEnabled() {
        return hapticEnabled;
    }

    /** 0 = 英文（K/M/B），1 = 中文（万/亿）。 */
    private static int unitMode;

    static void setUnitMode(int mode) {
        unitMode = mode == 1 ? 1 : 0;
    }

    static int unitMode() {
        return unitMode;
    }

    // ------------------------------------------------------------------
    // 取数
    // ------------------------------------------------------------------

    static JSONObject obj(JSONObject o, String key) {
        return o == null ? null : o.optJSONObject(key);
    }

    static JSONArray arr(JSONObject o, String key) {
        JSONArray a = o == null ? null : o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    static JSONObject at(JSONArray a, int i) {
        return a == null ? null : a.optJSONObject(i);
    }

    static String str(JSONObject o, String key, String def) {
        if (o == null) {
            return def;
        }
        String s = o.optString(key, null);
        return s == null || s.isEmpty() ? def : s;
    }

    static int num(JSONObject o, String key) {
        return o == null ? 0 : (int) o.optLong(key, 0);
    }

    /** 取 long 字段：字节数这类累计值会超过 int 上限（int 溢出会变负数）。 */
    static long lng(JSONObject o, String key) {
        return o == null ? 0 : o.optLong(key, 0);
    }

    static double dec(JSONObject o, String key) {
        return o == null ? 0 : o.optDouble(key, 0);
    }

    static boolean flag(JSONObject o, String key) {
        return o != null && o.optBoolean(key, false);
    }

    // ------------------------------------------------------------------
    // 格式化
    // ------------------------------------------------------------------

    /**
     * 大数字缩写，按当前单位模式。
     *
     * <p>英文：1234 → 1.23K，1234567 → 1.23M，1.2e9 → 1.2B
     * <p>中文：12345 → 1.23万，1.2e8 → 1.2亿
     */
    static String tokens(long n) {
        if (n < 0) {
            return "—";
        }
        if (n < 1000) {
            return String.valueOf(n);
        }
        if (unitMode == 1) {
            if (n < 10_000) {
                return String.valueOf(n);   // 不到一万就写原数
            }
            // 俄语不能把已经除过万/亿的数字再接上「10 тыс. / 100 млн」后缀，
            // 否则 10000 会变成错误的「1 10 тыс.」。直接按俄语单位格式化。
            if (I18n.isRussian()) {
                if (n < 100_000_000L) {
                    return trim(n / 1000.0) + " тыс.";
                }
                return trim(n / 1_000_000.0) + " млн";
            }
            if (n < 100_000_000L) {
                return trim(n / 10_000.0) + "万";
            }
            return trim(n / 100_000_000.0) + "亿";
        }
        if (n < 999_950) { // 999.95K 会四舍五入成 1000K，不如直接进位
            return trim(n / 1000.0) + "K";
        }
        if (n < 999_950_000L) {
            return trim(n / 1_000_000.0) + "M";
        }
        return trim(n / 1_000_000_000.0) + "B";
    }

    /** 请求数：跟 token 用同一套单位，读起来才一致。 */
    static String count(long n) {
        return tokens(n);
    }

    /** 请求数单位：避免俄语/英语在 1 次时露出错误复数。 */
    static String requestUnit(long n) {
        String l = I18n.langCode();
        if ("zh".equals(l)) {
            return "次";
        }
        if ("ko".equals(l)) {
            return "회";
        }
        if ("ru".equals(l)) {
            long n100 = Math.abs(n) % 100;
            long n10 = n100 % 10;
            if (n10 == 1 && n100 != 11) {
                return "запрос";
            }
            if (n10 >= 2 && n10 <= 4 && (n100 < 12 || n100 > 14)) {
                return "запроса";
            }
            return "запросов";
        }
        return n == 1 ? "request" : "requests";
    }

    private static String trim(double v) {
        // 整数部分已经有两位数（10 及以上）就不再显示小数：
        // 27.01K → 27K、128.0 → 128。一位数保留小数才有信息量（如 7.2M）。
        if (v >= 10) {
            return String.valueOf(Math.round(v));
        }
        String s = I18n.format(Locale.US, "%.2f", v);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * 币种符号：$ 或 ¥；¥ 模式按内核 /api/state 的 fx.rate 把美元换算成人民币。
     *
     * <p>内核的计价一律是美元；人民币展示用内核同一个汇率（web 端也用它），
     * 拿不到时退回内核自己的 fallback 7.2。
     */
    private static volatile String currencySymbol = "$";
    /** 美元→人民币汇率；内核 /api/state 的 fx.rate。默认 7.2（与内核 fallback 一致）。 */
    private static volatile double currencyRate = 7.2;

    /** 设置币种符号（$ 或 ¥）。由设置页写入，全局生效。 */
    static void setCurrency(String symbol) {
        currencySymbol = (symbol == null || symbol.isEmpty()) ? "$" : symbol;
    }

    /** 写入内核给的美元→人民币汇率（/api/state 的 fx.rate）。 */
    static void setCurrencyRate(double rate) {
        if (rate > 0 && rate < 100) {
            currencyRate = rate;
        }
    }

    static String currency() {
        return currencySymbol;
    }

    /** 费用：按当前币种输出；¥ 模式先把美元乘内核汇率。小于一分也标出来，别显示成 0。 */
    static String cost(double usd) {
        final String sym = currencySymbol;
        double v = "¥".equals(sym) ? usd * currencyRate : usd;
        if (v <= 0) {
            return sym + "0";
        }
        // 全局约定：金额最多两位小数。不足一分不再写一串 0（$0.0001x 会把卡片撑爆），
        // 直接标「<0.01」，既简短又不失真。
        if (v < 0.01) {
            return "<" + sym + "0.01";
        }
        if (v < 10) {
            return I18n.format(Locale.US, "%s%.2f", sym, v);
        }
        if (v < 100) {
            // 两位数：保留一位小数（$12.8）
            return I18n.format(Locale.US, "%s%.1f", sym, v);
        }
        // 三位数及以上不显示小数：$128.0 → $128
        return I18n.format(Locale.US, "%s%.0f", sym, v);
    }

    /** 百分比：0 到 100 的数，一位小数。 */
    static String percent(double v) {
        if (v <= 0) {
            return "0%";
        }
        if (v >= 100) {
            return "100%";
        }
        return I18n.format(Locale.US, "%.1f%%", v);
    }

    /**
     * 缓存命中率：cache_read / (input + cache_read + cache_write)。
     *
     * <p>跟 magpie 网页同一算法：供应商明确说没统计缓存的那些调用
     * （cache_unknown）要从分母里扣掉，否则一律读成「没命中」。
     */
    static double cacheHit(JSONObject totals, JSONObject block) {
        // 这里必须用 lng()：30 天/全部的累计量会超过 int 上限（21.4 亿），
        // 用 num() 会强转成负数，denom <= 0 直接返回 0，命中率就永远是 0%。
        long read = lng(totals, "cache_read");
        long write = lng(totals, "cache_write");
        long input = lng(totals, "input");
        long denom = read + write + input;
        if (block != null) {
            denom -= lng(block, "cache_unknown");
        }
        if (denom <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(100, read * 100.0 / denom));
    }

    /** 缓存命中率（0-100）：对「自身就含 in/input、cache_read、cache_write 的对象」直接算。
     *  单条请求用 in；聚合项用 input；两者都没有时返回 0。（用 lng，累计量可能超 int。） */
    static double cacheHit(JSONObject o) {
        if (o == null) {
            return 0;
        }
        long read = lng(o, "cache_read");
        long write = lng(o, "cache_write");
        long input = lng(o, "input");
        if (input == 0) {
            input = lng(o, "in");
        }
        long denom = read + write + input;
        if (denom <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(100, read * 100.0 / denom));
    }

    /** 字节：438 MB / 66 MB / 1.5 GB（1000 进制，跟网页一致）。 */
    static String bytes(long n) {
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        double v = n;
        int i = 0;
        while (v >= 1000 && i < u.length - 1) {
            v /= 1000;
            i++;
        }
        if (i == 0) {
            return n + " B";
        }
        return (v < 10 ? I18n.format(Locale.US, "%.1f", v)
                : String.valueOf(Math.round(v))) + " " + u[i];
    }

    /**
     * 思考强度标签：`medium → high`。
     *
     * <p>route.effort 是请求要求的档位，tries[最后一条].effort 是网关实际用的档位
     * （会按模型能力抬档/降档，网页上就写成 medium → high）。两个相同只写一个，
     * 都没有返回空串。路由页的请求行和概览页的「实时输出」卡共用这一份。
     */
    static String effortLabel(JSONObject r) {
        if (r == null) {
            return "";
        }
        String asked = str(r, "effort", "");
        String used = "";
        org.json.JSONArray tries = arr(r, "tries");
        if (tries.length() > 0) {
            JSONObject t = tries.optJSONObject(tries.length() - 1);
            if (t != null) {
                used = str(t, "effort", "");
            }
        }
        if (asked.isEmpty() && used.isEmpty()) {
            return "";
        }
        if (used.isEmpty() || used.equals(asked)) {
            return asked.isEmpty() ? used : asked;
        }
        if (asked.isEmpty()) {
            return used;
        }
        return asked + " → " + used;
    }

    /** 毫秒：320ms / 1.4s / 42s / 3m。 */
    static String ms(long v) {
        if (v <= 0) {
            return "—";
        }
        if (v < 1000) {
            return v + "ms";
        }
        double s = v / 1000.0;
        if (s < 10) {
            return I18n.format(Locale.US, "%.1fs", s);
        }
        if (s < 60) {
            return Math.round(s) + "s";
        }
        return Math.round(s / 60) + "m";
    }

    // ------------------------------------------------------------------
    // 时间
    // ------------------------------------------------------------------

    /** 解析 Go 的 RFC3339Nano：2026-11-14T15:04:05.999+08:00 / …Z。 */
    static long parseTime(String s) {
        if (s == null || s.length() < 19) return 0;
        try {
            // Actual offset (including half-hour and negative offsets) and nanosecond precision.
            long ms = java.time.OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli();
            return ms < 0 ? 0 : ms;   // Go zero time has no meaningful expiry
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 「3h20m 后」：离某个时刻还有多久。 */
    static String until(String isoTime) {
        long at = parseTime(isoTime);
        if (at <= 0) {
            return "";
        }
        long ms = at - System.currentTimeMillis();
        if (ms <= 0) {
            return I18n.t("已重置");
        }
        long min = ms / 60000L;
        if (min < 1) {
            return I18n.t("不到 1 分钟后");
        }
        if (min < 60) {
            return I18n.format("%d 分钟后", min);
        }
        long h = min / 60, m2 = min % 60;
        if (h < 24) {
            return m2 == 0 ? I18n.format("%d 小时后", h)
                    : I18n.format("%dh%dm 后", h, m2);
        }
        long d = h / 24;
        return I18n.format("约 %d 天后", d);
    }

    /** 给已本地化的未来时长加上「重置」，已到期时不重复拼接。 */
    static String resetText(String until) {
        if (until == null || until.isEmpty()) {
            return "";
        }
        return I18n.t("已重置").equals(until) ? until : I18n.format("%s重置", until);
    }

    /** 额度过期说明；已到期时只报已过期，避免拼出“已重置过期”。 */
    static String expireText(String until) {
        if (until == null || until.isEmpty()) {
            return "";
        }
        return I18n.t("已重置").equals(until)
                ? I18n.t("额度已过期")
                : I18n.format("额度 %s过期", until);
    }

    /** 暂停恢复说明。 */
    static String resumeText(String until) {
        if (until == null || until.isEmpty()) {
            return "";
        }
        return I18n.t("已重置").equals(until)
                ? I18n.t("已恢复")
                : I18n.format("%s恢复", until);
    }

    /** 「14:32」：某条请求的本地时刻。 */
    static String clock(String isoTime) {
        long at = parseTime(isoTime);
        if (at <= 0) {
            return "";
        }
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.getDefault());
        return f.format(new Date(at));
    }

    /** 「11-14 14:32」：带日期的时刻。 */
    static String stamp(String isoTime) {
        long at = parseTime(isoTime);
        if (at <= 0) {
            return "";
        }
        if (System.currentTimeMillis() - at < 24L * 3600 * 1000) {
            return clock(isoTime);
        }
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        return f.format(new Date(at));
    }

    /** 周期名字。magpie 的周期值是 "today" / "7d" / "30d" / "all"，不是 day/week。 */
    static String periodName(String p) {
        switch (p) {
            case "today":
                return "今天";
            case "7d":
                return "近 7 天";
            case "30d":
                return "近 30 天";
            case "all":
                return "全部";
            default:
                return p;
        }
    }

    /** 供应商 id → 界面用的名字（agent 的 id 也走这张表兜底）。 */
    static String pretty(String id) {
        if (id == null || id.isEmpty()) {
            return "未知";
        }
        switch (id) {
            case "claude":
            case "claude-desktop":
                return "Claude";
            case "codex":
                return "Codex";
            case "gemini":
                return "Gemini";
            case "cursor":
                return "Cursor";
            case "windsurf":
                return "Windsurf";
            case "zed":
                return "Zed";
            case "cline":
                return "Cline";
            case "kilo":
                return "Kilo";
            case "opencode":
                return "OpenCode";
            case "droid":
                return "Droid";
            case "qoder":
                return "Qoder";
            case "trae":
                return "Trae";
            default:
                return id;
        }
    }
}
