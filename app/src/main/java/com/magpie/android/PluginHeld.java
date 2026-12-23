package com.magpie.android;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 内核 0.1.6637 起：新插件第一次安装前先做本机规则安全扫描。
 *
 * <p>有警告时 {@code POST /api/plugins/add} 仍是 HTTP 200，但返回
 * {@code {"held":{"spec":"…","report":{"findings":[…]}}}}：插件已被撤下，其实没有安装。
 * 用户看过警告后，要再发一次同样的请求，并带 {@code "seen": 警告条数} 才会装。
 */
final class PluginHeld {

    private PluginHeld() {
    }

    /** 这次响应是不是被安全扫描拦下；是则返回 report（没有 report 也返回空对象），否则 null。 */
    static JSONObject reportOf(JSONObject response) {
        if (response == null) {
            return null;
        }
        JSONObject held = response.optJSONObject("held");
        if (held == null) {
            return null;
        }
        JSONObject report = held.optJSONObject("report");
        return report == null ? new JSONObject() : report;
    }

    /** 警告数：report.findings 里 level=="warn" 的条数（和上游 skillcheck 的 warns() 同口径）。 */
    static int warnCount(JSONObject report) {
        if (report == null) {
            return 0;
        }
        JSONArray fs = report.optJSONArray("findings");
        if (fs == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < fs.length(); i++) {
            JSONObject f = fs.optJSONObject(i);
            if (f != null && "warn".equals(f.optString("level"))) {
                n++;
            }
        }
        return n;
    }

    /** 确认框用的摘要：只列 warn 级警告，最多 8 条。 */
    static String summary(JSONObject report) {
        StringBuilder sb = new StringBuilder();
        JSONArray fs = report == null ? null : report.optJSONArray("findings");
        int total = warnCount(report);
        int shown = 0;
        if (fs != null) {
            for (int i = 0; i < fs.length() && shown < 8; i++) {
                JSONObject f = fs.optJSONObject(i);
                if (f == null || !"warn".equals(f.optString("level"))) {
                    continue;
                }
                shown++;
                sb.append("• ").append(kindLabel(f.optString("kind")));
                String file = f.optString("file", "");
                int line = f.optInt("line", 0);
                if (!file.isEmpty()) {
                    sb.append(" — ").append(file);
                    if (line > 0) {
                        sb.append(':').append(line);
                    }
                }
                sb.append('\n');
                String text = f.optString("text", "");
                if (!text.isEmpty()) {
                    if (text.length() > 120) {
                        text = text.substring(0, 120) + "…";
                    }
                    sb.append("    ").append(text).append('\n');
                }
            }
        }
        if (total > shown) {
            sb.append("…另有 ").append(total - shown).append(" 条警告\n");
        }
        int more = report == null ? 0 : report.optInt("more", 0);
        if (more > 0) {
            sb.append("（还有 ").append(more).append(" 条未列出）\n");
        }
        sb.append("\n这是本机规则检查，可能有误报。确定仍然安装吗？");
        return sb.toString();
    }

    private static String kindLabel(String kind) {
        switch (kind == null ? "" : kind) {
            case "promo":
                return "广告或推广";
            case "telemetry":
                return "向外发送数据";
            case "download":
                return "下载并运行代码";
            case "credentials":
                return "读取凭据";
            case "hidden":
                return "隐藏文本";
            case "network":
                return "使用网络";
            case "program":
                return "程序文件";
            case "secret":
                return "读取密钥";
            case "plain":
                return "未加密";
            case "unpinned":
                return "版本未固定";
            case "unread":
                return "未完整检查";
            default:
                return kind == null || kind.isEmpty() ? "安全提醒" : kind;
        }
    }
}
