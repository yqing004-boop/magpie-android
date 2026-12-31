package com.magpie.android;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 签到日志：把内核每天落盘的签到结果（当天的记录 + 最近 7 天的 past）累积到本地，
 * 供账号页「签到日志」查看。
 *
 * <p>数据来源：
 * <ul>
 *   <li>内核 data 目录下的 workbuddy-checkin.json / trae-checkin.json /
 *       minimax-checkin.json / qoder-checkin.json / plugin-checkin.json /
 *       relay-checkin.json（每个账号一条当前记录，past 里是最近几天）；</li>
 *   <li>/api/state 的 workbuddyCheckins、traeCheckins、minimaxCheckins、
 *       qoderCheckins、checkinPlugins[].checkins、checkinRelays[].checkins
 *       以及 checkinAccounts（文件键 → 账号名/供应商）。</li>
 * </ul>
 *
 * <p>本地只保留能读懂的签到结果：claimed/done 是已签到，failed/captcha 等是失败；
 * inactive/ineligible 不是一次真正的签到（没有活动/不符合条件），不写进日志。
 * 同一天同一账号只保留最新一条，最多保留 {@link #MAX_ENTRIES} 条。
 */
final class CheckinLog {

    private static final String TAG = "MagpieCheckinLog";
    private static final int MAX_ENTRIES = 1000;

    /** 本地日志里的一条签到结果。 */
    static final class Entry {
        String vendor = "";
        String key = "";
        String vendorName = "";
        String account = "";
        String day = "";
        long at;
        String outcome = "";
        double credit;
        String msg = "";
    }

    private CheckinLog() {
    }

    /** 内核签到文件 → 内置 vendor；插件/中转站文件 vendor 从 key 前缀取。 */
    private static final String[][] FILES = {
            {"workbuddy-checkin.json", "workbuddy"},
            {"trae-checkin.json", "trae"},
            {"minimax-checkin.json", "minimax"},
            {"qoder-checkin.json", "qoder"},
            {"plugin-checkin.json", ""},
            {"relay-checkin.json", ""},
    };

    private static final Comparator<Entry> NEWEST_FIRST = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            int c = safe(b == null ? "" : b.day).compareTo(safe(a == null ? "" : a.day));
            if (c != 0) {
                return c;
            }
            c = Long.compare(b == null ? 0 : b.at, a == null ? 0 : a.at);
            if (c != 0) {
                return c;
            }
            c = safe(a == null ? "" : a.vendorName).compareTo(safe(b == null ? "" : b.vendorName));
            if (c != 0) {
                return c;
            }
            return safe(a == null ? "" : a.account).compareTo(safe(b == null ? "" : b.account));
        }
    };

    /**
     * 合并内核签到文件、当前 /api/state 和本地所有记录，返回最新的日志列表。
     * 可在后台线程调用；state 可以为 null（网关没就绪时只读文件和本地日志）。
     */
    static List<Entry> sync(Context ctx, JSONObject state) {
        LinkedHashMap<String, Entry> map = new LinkedHashMap<>();
        String saved = "";
        try {
            saved = Prefs.checkinLog(ctx);
        } catch (Throwable ignored) {
        }
        loadSaved(map, saved);
        Meta meta = Meta.of(state);
        readFiles(ctx, meta, map);
        if (state != null) {
            readState(state, meta, map);
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : map.values()) {
            if (e != null && keepOutcome(e.outcome)) {
                out.add(e);
            }
        }
        Collections.sort(out, NEWEST_FIRST);
        if (out.size() > MAX_ENTRIES) {
            out = new ArrayList<>(out.subList(0, MAX_ENTRIES));
        }
        String json = toJson(out);
        if (!json.equals(saved)) {
            try {
                Prefs.setCheckinLog(ctx, json);
            } catch (Throwable t) {
                Log.w(TAG, "save: " + t);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // /api/state 元数据：文件键 → 账号名 / 供应商名
    // ------------------------------------------------------------------

    private static final class Meta {
        final Map<String, String> userByKey = new HashMap<>();
        final Map<String, String> nameByVendor = new HashMap<>();
        /** vendorId + "|" + user → 内核签到文件里的 key。 */
        final Map<String, String> keyByVendorUser = new HashMap<>();

        static Meta of(JSONObject state) {
            Meta m = new Meta();
            if (state == null) {
                return m;
            }
            try {
                JSONArray accounts = state.optJSONArray("checkinAccounts");
                if (accounts != null) {
                    for (int i = 0; i < accounts.length(); i++) {
                        JSONObject a = NativeData.at(accounts, i);
                        if (a == null) {
                            continue;
                        }
                        String key = NativeData.str(a, "key", "").trim();
                        String user = NativeData.str(a, "user", "").trim();
                        String by = normVendor(NativeData.str(a, "by", ""));
                        if (key.isEmpty()) {
                            continue;
                        }
                        m.userByKey.put(key, user);
                        if (!user.isEmpty()) {
                            m.keyByVendorUser.put(by + "|" + user, key);
                        }
                    }
                }
                JSONArray plugins = state.optJSONArray("checkinPlugins");
                if (plugins != null) {
                    for (int i = 0; i < plugins.length(); i++) {
                        JSONObject p = NativeData.at(plugins, i);
                        if (p == null) {
                            continue;
                        }
                        String id = NativeData.str(p, "id", "").trim();
                        String name = NativeData.str(p, "name", "").trim();
                        if (!id.isEmpty() && !name.isEmpty()) {
                            m.nameByVendor.put("plugin:" + id, name);
                        }
                    }
                }
                JSONArray relays = state.optJSONArray("checkinRelays");
                if (relays != null) {
                    for (int i = 0; i < relays.length(); i++) {
                        JSONObject p = NativeData.at(relays, i);
                        if (p == null) {
                            continue;
                        }
                        String id = NativeData.str(p, "id", "").trim();
                        String name = NativeData.str(p, "name", "").trim();
                        if (!id.isEmpty() && !name.isEmpty()) {
                            m.nameByVendor.put("relay:" + id, name);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "meta: " + t);
            }
            return m;
        }
    }

    private static void readFiles(Context ctx, Meta meta, Map<String, Entry> map) {
        File dir;
        try {
            dir = GatewayService.dataDir(ctx);
        } catch (Throwable t) {
            return;
        }
        if (dir == null) {
            return;
        }
        for (String[] spec : FILES) {
            JSONObject obj = readObject(new File(dir, spec[0]));
            if (obj == null) {
                continue;
            }
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String fileKey = it.next();
                JSONObject rec = obj.optJSONObject(fileKey);
                if (rec == null) {
                    continue;
                }
                String vendorId;
                if (!spec[1].isEmpty()) {
                    vendorId = spec[1];
                } else {
                    String id = prefixOf(fileKey);
                    if (id.isEmpty()) {
                        continue;
                    }
                    vendorId = ("plugin-checkin.json".equals(spec[0]) ? "plugin:" : "relay:") + id;
                }
                String account = meta.userByKey.get(fileKey);
                if (account == null || account.isEmpty()) {
                    account = suffixOf(fileKey);
                }
                addRecord(map, vendorId, vendorName(vendorId, meta), fileKey, account, rec);
            }
        }
    }

    private static void readState(JSONObject state, Meta meta, Map<String, Entry> map) {
        String[][] builtins = {
                {"workbuddyCheckins", "workbuddy"},
                {"traeCheckins", "trae"},
                {"minimaxCheckins", "minimax"},
                {"qoderCheckins", "qoder"},
        };
        for (String[] b : builtins) {
            JSONArray arr = state.optJSONArray(b[0]);
            if (arr == null) {
                continue;
            }
            String vendorId = b[1];
            String vName = vendorName(vendorId, meta);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = NativeData.at(arr, i);
                if (r == null) {
                    continue;
                }
                String user = NativeData.str(r, "user", "").trim();
                String fileKey = meta.keyByVendorUser.get(vendorId + "|" + user);
                if (fileKey == null || fileKey.isEmpty()) {
                    fileKey = user;
                }
                if (fileKey.isEmpty()) {
                    continue;
                }
                addRecord(map, vendorId, vName, fileKey, user, r);
            }
        }
        JSONArray plugins = state.optJSONArray("checkinPlugins");
        if (plugins != null) {
            for (int i = 0; i < plugins.length(); i++) {
                JSONObject p = NativeData.at(plugins, i);
                if (p == null) {
                    continue;
                }
                String id = NativeData.str(p, "id", "").trim();
                if (id.isEmpty()) {
                    continue;
                }
                String vendorId = "plugin:" + id;
                String name = NativeData.str(p, "name", "").trim();
                if (name.isEmpty()) {
                    name = vendorName(vendorId, meta);
                }
                JSONArray arr = p.optJSONArray("checkins");
                if (arr == null) {
                    continue;
                }
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject r = NativeData.at(arr, j);
                    if (r == null) {
                        continue;
                    }
                    String user = NativeData.str(r, "user", "").trim();
                    String fileKey = meta.keyByVendorUser.get(vendorId + "|" + user);
                    if (fileKey == null || fileKey.isEmpty()) {
                        fileKey = user;
                    }
                    if (fileKey.isEmpty()) {
                        continue;
                    }
                    addRecord(map, vendorId, name, fileKey, user, r);
                }
            }
        }
        JSONArray relays = state.optJSONArray("checkinRelays");
        if (relays != null) {
            for (int i = 0; i < relays.length(); i++) {
                JSONObject p = NativeData.at(relays, i);
                if (p == null) {
                    continue;
                }
                String id = NativeData.str(p, "id", "").trim();
                if (id.isEmpty()) {
                    continue;
                }
                String vendorId = "relay:" + id;
                String name = NativeData.str(p, "name", "").trim();
                if (name.isEmpty()) {
                    name = vendorName(vendorId, meta);
                }
                JSONArray arr = p.optJSONArray("checkins");
                if (arr == null) {
                    continue;
                }
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject r = NativeData.at(arr, j);
                    if (r == null) {
                        continue;
                    }
                    String user = NativeData.str(r, "user", "").trim();
                    String fileKey = meta.keyByVendorUser.get(vendorId + "|" + user);
                    if (fileKey == null || fileKey.isEmpty()) {
                        fileKey = user;
                    }
                    if (fileKey.isEmpty()) {
                        continue;
                    }
                    addRecord(map, vendorId, name, fileKey, user, r);
                }
            }
        }
    }

    private static void addRecord(Map<String, Entry> map, String vendorId, String vendorName,
                                  String fileKey, String account, JSONObject rec) {
        if (rec == null) {
            return;
        }
        String day = NativeData.str(rec, "day", "").trim();
        if (day.isEmpty()) {
            return;
        }
        String outcome = NativeData.str(rec, "outcome", "").trim();
        if (!keepOutcome(outcome)) {
            return;
        }
        merge(map, vendorId, vendorName, fileKey, account, day,
                NativeData.parseTime(NativeData.str(rec, "at", "")),
                outcome, NativeData.dec(rec, "credit"), NativeData.str(rec, "msg", ""));
        JSONArray past = rec.optJSONArray("past");
        if (past != null) {
            for (int i = 0; i < past.length(); i++) {
                JSONObject p = NativeData.at(past, i);
                if (p == null) {
                    continue;
                }
                String pd = NativeData.str(p, "day", "").trim();
                String po = NativeData.str(p, "outcome", "").trim();
                if (pd.isEmpty() || !keepOutcome(po)) {
                    continue;
                }
                merge(map, vendorId, vendorName, fileKey, account, pd, 0,
                        po, NativeData.dec(p, "credit"), NativeData.str(p, "msg", ""));
            }
        }
    }

    private static void merge(Map<String, Entry> map, String vendorId, String vendorName,
                              String fileKey, String account, String day, long at,
                              String outcome, double credit, String msg) {
        String id = vendorId + "|" + fileKey + "|" + day;
        Entry e = map.get(id);
        if (e == null) {
            e = new Entry();
            e.vendor = safe(vendorId);
            e.key = safe(fileKey);
            e.day = safe(day);
            e.vendorName = safe(vendorName);
            e.account = safe(account);
            e.at = at;
            e.outcome = safe(outcome);
            e.credit = credit;
            e.msg = safe(msg);
            map.put(id, e);
            return;
        }
        if (!isBlank(vendorName)) {
            e.vendorName = vendorName;
        }
        if (!isBlank(account)) {
            e.account = account;
        }
        if (at > 0) {
            if (e.at == 0 || at >= e.at) {
                e.at = at;
                e.outcome = safe(outcome);
                e.credit = credit;
                e.msg = safe(msg);
            }
        } else if (e.at == 0) {
            // past 里的历史记录没有时间戳；只有当前也没有当天时间记录时才覆盖。
            e.outcome = safe(outcome);
            e.credit = credit;
            e.msg = safe(msg);
        }
    }

    private static void loadSaved(Map<String, Entry> map, String saved) {
        if (saved == null || saved.isEmpty()) {
            return;
        }
        try {
            JSONArray arr = new JSONArray(saved);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Entry e = new Entry();
                e.vendor = NativeData.str(o, "vendor", "");
                e.key = NativeData.str(o, "key", "");
                e.vendorName = NativeData.str(o, "vendorName", "");
                e.account = NativeData.str(o, "account", "");
                e.day = NativeData.str(o, "day", "");
                e.at = o.optLong("at", 0L);
                e.outcome = NativeData.str(o, "outcome", "");
                e.credit = o.optDouble("credit", 0);
                e.msg = NativeData.str(o, "msg", "");
                if (e.vendor.isEmpty() || e.day.isEmpty() || !keepOutcome(e.outcome)) {
                    continue;
                }
                if (e.key.isEmpty()) {
                    e.key = e.account;
                }
                map.put(e.vendor + "|" + e.key + "|" + e.day, e);
            }
        } catch (Throwable t) {
            Log.w(TAG, "loadSaved: " + t);
        }
    }

    private static String toJson(List<Entry> list) {
        JSONArray arr = new JSONArray();
        for (Entry e : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("vendor", e.vendor);
                o.put("key", e.key);
                o.put("vendorName", e.vendorName);
                o.put("account", e.account);
                o.put("day", e.day);
                if (e.at > 0) {
                    o.put("at", e.at);
                }
                o.put("outcome", e.outcome);
                if (e.credit != 0) {
                    o.put("credit", e.credit);
                }
                if (!isBlank(e.msg)) {
                    o.put("msg", e.msg);
                }
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr.toString();
    }

    // ------------------------------------------------------------------
    // 读文件 / 小工具
    // ------------------------------------------------------------------

    private static JSONObject readObject(File f) {
        if (f == null || !f.isFile()) {
            return null;
        }
        BufferedReader r = null;
        try {
            StringBuilder sb = new StringBuilder();
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f),
                    StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (sb.length() > 2 * 1024 * 1024) {
                    return null;
                }
                sb.append(line).append('\n');
            }
            if (sb.length() == 0) {
                return null;
            }
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String normVendor(String by) {
        String b = by == null ? "" : by.trim();
        // 内核里 WorkBuddy 的 by 是空串，其它内置是 trae / minimax / qoder，
        // 插件是 plugin:<id>，中转站是 relay:<id>。
        return b.isEmpty() ? "workbuddy" : b;
    }

    private static String vendorName(String vendorId, Meta meta) {
        if (meta != null) {
            String n = meta.nameByVendor.get(vendorId);
            if (n != null && !n.isEmpty()) {
                return n;
            }
        }
        if ("workbuddy".equals(vendorId)) {
            return "WorkBuddy";
        }
        if ("trae".equals(vendorId)) {
            return "Trae CN";
        }
        if ("minimax".equals(vendorId)) {
            return "MiniMax Code";
        }
        if ("qoder".equals(vendorId)) {
            return "Qoder";
        }
        if (vendorId.startsWith("plugin:")) {
            return NativeData.pretty(vendorId.substring("plugin:".length()));
        }
        if (vendorId.startsWith("relay:")) {
            return NativeData.pretty(vendorId.substring("relay:".length()));
        }
        return vendorId;
    }

    private static String prefixOf(String key) {
        if (key == null) {
            return "";
        }
        int bar = key.indexOf('|');
        return bar > 0 ? key.substring(0, bar) : "";
    }

    private static String suffixOf(String key) {
        if (key == null) {
            return "";
        }
        int bar = key.indexOf('|');
        return bar >= 0 && bar + 1 < key.length() ? key.substring(bar + 1) : key;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    // ------------------------------------------------------------------
    // 展示用：状态 / 奖励 / 时间 / 账号打码
    // ------------------------------------------------------------------

    static boolean keepOutcome(String outcome) {
        String o = outcome == null ? "" : outcome.trim().toLowerCase(Locale.US);
        if (o.isEmpty()) {
            return false;
        }
        // 没有活动 / 不符合条件：不是一次真正的签到，不写进日志。
        return !"inactive".equals(o) && !"ineligible".equals(o) && !"none".equals(o);
    }

    static boolean isSuccess(String outcome) {
        String o = outcome == null ? "" : outcome.trim().toLowerCase(Locale.US);
        return "claimed".equals(o) || "done".equals(o) || "success".equals(o);
    }

    /** 状态文案（中文原文；ui.text / I18n.t 会按语言翻译）。 */
    static String outcomeLabel(String outcome) {
        String o = outcome == null ? "" : outcome.trim().toLowerCase(Locale.US);
        switch (o) {
            case "claimed":
            case "done":
            case "success":
                return "已签到";
            case "failed":
                return "签到失败";
            case "captcha":
                return "需验证码";
            case "own-app":
                return "需在官方 App 签到";
            case "action_required":
                return "需手动处理";
            case "expired":
                return "登录已过期";
            case "need-session":
                return "需重新登录";
            case "ineligible":
                return "不符合条件";
            case "inactive":
                return "未开放";
            default:
                return o.isEmpty() ? "未知" : outcome.trim();
        }
    }

    /** 奖励文案：按签到来源/文案显示积分、额度、token、次数或金额。 */
    static String rewardText(String vendorId, String vendorName, double credit, String msg) {
        if (credit <= 0.000001) {
            return "";
        }
        String n = trimNumber(credit);
        String unit = CheckinReward.unit(vendorId, vendorName, msg, credit);
        if ("$".equals(unit)) {
            return "+$" + n;
        }
        if ("¥".equals(unit)) {
            return "+¥" + n;
        }
        return "+" + n + " " + I18n.t(unit);
    }

    static String trimNumber(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.000001) {
            return String.valueOf((long) Math.rint(v));
        }
        String s = String.format(Locale.US, "%.2f", v);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** 时间列：有 at 显示「MM-dd HH:mm:ss」，只有 day（历史 past）显示「MM-dd」。 */
    static String timeText(Entry e) {
        if (e == null) {
            return "";
        }
        if (e.at > 0) {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(e.at));
        }
        String d = e.day == null ? "" : e.day;
        if (d.length() >= 10) {
            return d.substring(5, 10);
        }
        return d;
    }

    /** 账号打码：11 位手机号 → 189****5195；邮箱保留域名前缀；内核已打码的不再套。 */
    static String maskAccount(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) {
            return "—";
        }
        if (t.indexOf('*') >= 0) {
            return t;
        }
        int at = t.indexOf('@');
        if (at > 0) {
            String local = t.substring(0, at);
            String domain = t.substring(at + 1);
            if (local.length() <= 2) {
                return "***@" + domain;
            }
            return local.substring(0, 2) + "***@" + domain;
        }
        int n = t.length();
        if (n >= 11) {
            return t.substring(0, 3) + "****" + t.substring(n - 4);
        }
        if (n >= 7) {
            return t.substring(0, 2) + "****" + t.substring(n - 3);
        }
        if (n >= 3) {
            return t.charAt(0) + "***" + t.charAt(n - 1);
        }
        return "***";
    }
}
