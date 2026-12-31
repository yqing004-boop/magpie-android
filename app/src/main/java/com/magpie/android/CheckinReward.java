package com.magpie.android;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 签到奖励单位推断（纯 Java，可脱离 Android 单测）。
 *
 * <p>内核的签到结果只有数值 {@code credit}，没有单位；插件自己的签到文案
 * （msg）通常带单位（如「获得 40 额度」「+500 积分」「0.5 美元」「300 tokens」），
 * 优先从文案识别；文案缺失时按已知来源兜底：内置签到和大多数插件是积分，
 * 星驰/APIFULI/豆包是额度，中转站 {@code relay:} 是美元金额。
 */
final class CheckinReward {

    private static final Pattern NUM_UNIT = Pattern.compile(
            "(?i)(\\d[\\d,]*\\.?\\d*)\\s*(积分|credits?|额度|quota|tokens?|token|令牌|点数|点|次|元|人民币|cny|rmb|美元|usd)");
    private static final Pattern UNIT_NUM = Pattern.compile(
            "(?i)(积分|credits?|额度|quota|tokens?|token|令牌|元|人民币|cny|rmb|美元|usd|\\$|¥|￥)\\s*[:：]?\\s*(\\d[\\d,]*\\.?\\d*)");
    private static final Pattern CURRENCY_PREFIX = Pattern.compile(
            "(?i)(\\$|¥|￥)\\s*(\\d[\\d,]*\\.?\\d*)");

    private CheckinReward() {
    }

    /** 返回规范单位：积分 / 额度 / tokens / 次 / $ / ¥。 */
    static String unit(String vendorId, String vendorName, String msg, double credit) {
        String v = vendorId == null ? "" : vendorId.trim().toLowerCase(Locale.ROOT);
        if (v.startsWith("relay:")) {
            return "$";
        }
        if ("workbuddy".equals(v) || "trae".equals(v)
                || "minimax".equals(v) || "qoder".equals(v)) {
            return "积分";
        }
        String fromMsg = fromMessage(msg, credit);
        if (fromMsg != null) {
            return fromMsg;
        }
        String hint = (v + " " + (vendorName == null ? "" : vendorName)).toLowerCase(Locale.ROOT);
        if (hint.contains("apifuli") || hint.contains("doubao")
                || hint.contains("xingchi") || hint.contains("豆包")
                || hint.contains("星驰")) {
            return "额度";
        }
        return "积分";
    }

    private static String fromMessage(String msg, double credit) {
        if (msg == null || msg.trim().isEmpty()) {
            return null;
        }
        String m = msg.trim();
        String first = null;
        Matcher nu = NUM_UNIT.matcher(m);
        while (nu.find()) {
            String unit = normalize(nu.group(2));
            if (unit == null) {
                continue;
            }
            if (first == null) {
                first = unit;
            }
            if (near(number(nu.group(1)), credit)) {
                return unit;
            }
        }
        Matcher un = UNIT_NUM.matcher(m);
        while (un.find()) {
            String unit = normalize(un.group(1));
            if (unit == null) {
                continue;
            }
            if (first == null) {
                first = unit;
            }
            if (near(number(un.group(2)), credit)) {
                return unit;
            }
        }
        Matcher cp = CURRENCY_PREFIX.matcher(m);
        while (cp.find()) {
            String unit = normalize(cp.group(1));
            if (unit == null) {
                continue;
            }
            if (first == null) {
                first = unit;
            }
            if (near(number(cp.group(2)), credit)) {
                return unit;
            }
        }
        if (first != null) {
            return first;
        }
        String low = m.toLowerCase(Locale.ROOT);
        if (low.contains("积分") || low.contains("credit")) {
            return "积分";
        }
        if (low.contains("额度") || low.contains("quota")) {
            return "额度";
        }
        if (low.contains("token") || low.contains("令牌")) {
            return "tokens";
        }
        if (low.contains("美元") || low.contains("usd") || low.contains("dollar") || low.contains("$")) {
            return "$";
        }
        if (low.contains("元") || low.contains("人民币") || low.contains("cny")
                || low.contains("rmb") || low.contains("¥") || low.contains("￥")) {
            return "¥";
        }
        if (low.contains("次")) {
            return "次";
        }
        return null;
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String u = raw.trim().toLowerCase(Locale.ROOT);
        if (u.isEmpty()) {
            return null;
        }
        if (u.contains("积分") || u.startsWith("credit") || u.contains("点数") || "点".equals(u)) {
            return "积分";
        }
        if (u.contains("额度") || u.contains("quota")) {
            return "额度";
        }
        if (u.contains("token") || u.contains("令牌")) {
            return "tokens";
        }
        if (u.contains("美元") || "usd".equals(u) || u.contains("dollar") || "$".equals(u)) {
            return "$";
        }
        if (u.contains("元") || "cny".equals(u) || "rmb".equals(u)
                || "¥".equals(u) || "￥".equals(u)) {
            return "¥";
        }
        if ("次".equals(u)) {
            return "次";
        }
        return null;
    }

    private static double number(String s) {
        if (s == null) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(s.replace(",", ""));
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static boolean near(double a, double b) {
        if (Double.isNaN(a)) {
            return false;
        }
        return Math.abs(a - b) <= Math.max(0.011, Math.abs(b) * 1e-6);
    }
}
