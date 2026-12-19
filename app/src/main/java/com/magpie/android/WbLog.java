package com.magpie.android;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 签到站的任务执行记录（本地，按天）。
 *
 * <p>记录「哪个账号、什么时候、做了什么任务、成功没有、拿到多少奖励」，
 * 用于「任务积分明细」页。只保留最近 3 天，避免无限增长。
 */
final class WbLog {

    private static final int KEEP_DAYS = 3;

    /** 条数上限：正常用 3 天远到不了，只防异常情况下（一直失败重试）无限涨。 */
    private static final int MAX_ITEMS = 400;

    /**
     * 读-改-写共用这把锁。自动任务线程和面板上的手动操作会同时 add，
     * 不锁的话两边的「读旧 → 写新」互相覆盖，记录会丢。
     */
    private static final Object LOCK = new Object();

    static final class Item {
        String account, task, time;
        boolean ok;
        int reward;
    }

    private WbLog() {
    }

    private static String key() {
        return "day";
    }

    static void add(Context ctx, String account, String task, boolean ok, int reward) {
        synchronized (LOCK) {
            try {
                JSONArray old = read(ctx);
                String day = today();
                JSONObject o = new JSONObject();
                o.put("day", day);
                o.put("ts", System.currentTimeMillis());
                o.put("account", account == null ? "" : account);
                o.put("task", task == null ? "" : task);
                o.put("ok", ok);
                o.put("reward", reward);
                JSONArray arr = new JSONArray();
                arr.put(o);
                // 写的时候顺手清掉过期条目：以前只按条数截断，从没按天清过
                // （每个账号每天 6 条，400 条能存两个多月），而判重每次都要
                // 把整份 JSON 解析一遍，越用越慢。
                String floor = dayShift(day, -(KEEP_DAYS - 1));
                int kept = 0;
                for (int i = 0; i < old.length() && kept < MAX_ITEMS - 1; i++) {
                    JSONObject it = old.optJSONObject(i);
                    // 旧格式留下的坏条目直接丢
                    if (it == null) {
                        continue;
                    }
                    String d = it.optString("day", "");
                    if (!d.isEmpty() && d.compareTo(floor) < 0) {
                        continue;
                    }
                    arr.put(it);
                    kept++;
                }
                Prefs.setWbLog(ctx, arr.toString());
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 某一天往前/往后挪 n 天，仍是 yyyyMMdd。
     * 解析不了时返回空串 —— 调用方拿空串当下限会一条都不清，宁可多留也不误删。
     */
    private static String dayShift(String day, int n) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTime(f.parse(day));
            c.add(java.util.Calendar.DAY_OF_MONTH, n);
            return f.format(c.getTime());
        } catch (Throwable t) {
            return "";
        }
    }

    static List<Item> today(Context ctx) {
        List<Item> out = new ArrayList<Item>();
        String d = today();
        JSONArray arr = read(ctx);
        SimpleDateFormat f = new SimpleDateFormat("HH:mm", Locale.getDefault());
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                if (!d.equals(o.optString("day", ""))) {
                    continue;
                }
                Item it = new Item();
                it.account = o.optString("account", "");
                it.task = o.optString("task", "");
                it.ok = o.optBoolean("ok", false);
                it.reward = o.optInt("reward", 0);
                it.time = f.format(new Date(o.optLong("ts", 0)));
                out.add(it);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 今天是否已经成功做过某个任务（用于自动模式判重）。 */
    static boolean doneToday(Context ctx, String account, String task) {
        String d = today();
        JSONArray arr = read(ctx);
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                if (d.equals(o.optString("day", ""))
                        && account.equals(o.optString("account", ""))
                        && task.equals(o.optString("task", ""))
                        && o.optBoolean("ok", false)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static JSONArray read(Context ctx) {
        try {
            String s = Prefs.wbLog(ctx);
            if (s == null || s.isEmpty()) {
                return new JSONArray();
            }
            return new JSONArray(s);
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
    }
}
