package com.magpie.android;

import android.content.Context;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通过 Shizuku（ADB shell，uid 2000）执行的保活策略与守护脚本。
 *
 * <p>策略命令参考用户提供的脚本，全部固定写死、不接受界面传入任意命令；
 * 逐条执行并把成功/失败返回给界面。全局开关（缓存应用冻结、phantom 进程限制）
 * 会影响整台手机，撤销时尽量恢复记录下的原值。
 *
 * <p>守护脚本运行在 /data/local/tmp，以 shell 身份每 30 秒检查一次
 * GatewayService，服务不存在时尝试用 am start-foreground-service 拉起。
 * Shizuku 本身停止或重启后脚本会消失，需要重新开启。
 */
final class ShizukuKeepAlive {

    /** 权限执行后端：Shizuku 或无线调试 ADB shell。 */
    interface Shell {
        String name();
        boolean available();
        boolean granted();
        int uid();
        ShizukuShell.Result exec(String cmd);
        String describe();
    }

    static final Shell SHIZUKU = new Shell() {
        public String name() { return "shizuku"; }
        public boolean available() { return ShizukuShell.available(); }
        public boolean granted() { return ShizukuShell.granted(); }
        public int uid() { return ShizukuShell.uid(); }
        public ShizukuShell.Result exec(String cmd) { return ShizukuShell.exec(cmd); }
        public String describe() { return "Shizuku：" + ShizukuShell.describe(); }
    };

    static final Shell ADB = new Shell() {
        public String name() { return "adb"; }
        public boolean available() { return AdbShellManager.supported(); }
        public boolean granted() { return AdbShellManager.isConnected(); }
        public int uid() { return AdbShellManager.uid(); }
        public ShizukuShell.Result exec(String cmd) { return AdbShellManager.exec(cmd); }
        public String describe() { return "无线调试：" + AdbShellManager.describe(); }
    };

    static Shell shellFor(Context ctx) {
        return "adb".equals(Prefs.guardBackend(ctx)) ? ADB : SHIZUKU;
    }

    private static final String SCRIPT = "/data/local/tmp/magpie_shizuku_guard.sh";
    private static final String PID = "/data/local/tmp/magpie_shizuku_guard.pid";
    private static final String BEAT = "/data/local/tmp/magpie_shizuku_guard.beat";
    private static final String LOG = "/data/local/tmp/magpie_shizuku_guard.log";
    private static final String OFF_NAME = "shizuku_guard_off";

    private ShizukuKeepAlive() {
    }

    static final class OpResult {
        boolean ok;
        String report;
        int okCount;
        int failCount;
    }

    static final class Status {
        boolean available;
        boolean granted;
        int uid = -1;
        boolean guardRunning;
        String guardPid = "";
        long guardBeatAgeSec = -1;
        boolean policyApplied;
        String backendDesc = "";
        String lastLog = "";

        String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(backendDesc == null || backendDesc.isEmpty() ? "连接状态未知" : backendDesc);
            sb.append("\n守护脚本：");
            if (!available || !granted) {
                sb.append("无法查询（需要 Shizuku 授权）");
            } else if (guardRunning) {
                sb.append("运行中（PID ").append(guardPid);
                if (guardBeatAgeSec >= 0) {
                    sb.append("，").append(guardBeatAgeSec).append(" 秒前心跳");
                }
                sb.append("）");
            } else {
                sb.append("未运行");
            }
            sb.append("\n后台策略：").append(policyApplied ? "已应用（可点关闭撤销）" : "未应用");
            if (lastLog != null && !lastLog.isEmpty()) {
                sb.append("\n最近日志：").append(lastLog);
            }
            return sb.toString();
        }
    }

    /** 写入“已停止网关”标记，避免 Shizuku 守护脚本在用户主动停止后反复拉起。 */
    static File offMarker(Context ctx) {
        File base = null;
        try {
            base = ctx.getExternalFilesDir(null);
        } catch (Throwable ignored) {
        }
        if (base == null) {
            base = new File("/sdcard/Android/data/" + ctx.getPackageName() + "/files");
        }
        return new File(base, OFF_NAME);
    }

    static void writeOffMarker(Context ctx) {
        try {
            File f = offMarker(ctx);
            File p = f.getParentFile();
            if (p != null && !p.isDirectory()) {
                p.mkdirs();
            }
            //noinspection ResultOfMethodCallIgnored
            f.createNewFile();
        } catch (Throwable ignored) {
        }
    }

    static void clearOffMarker(Context ctx) {
        try {
            //noinspection ResultOfMethodCallIgnored
            offMarker(ctx).delete();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    static Status query(Context ctx) {
        return query(ctx, SHIZUKU);
    }

    static Status query(Context ctx, Shell sh) {
        Status s = new Status();
        s.backendDesc = sh.describe();
        s.available = sh.available();
        s.granted = s.available && sh.granted();
        s.uid = s.granted ? sh.uid() : -1;
        s.policyApplied = Prefs.shizukuKeepAliveApplied(ctx);
        if (!s.granted) {
            return s;
        }
        ShizukuShell.Result r = sh.exec(
                "pid=$(cat " + PID + " 2>/dev/null); "
                        + "if [ -n \"$pid\" ] && kill -0 \"$pid\" 2>/dev/null; then echo RUNNING:$pid; "
                        + "else echo STOPPED; fi; "
                        + "beat=$(cat " + BEAT + " 2>/dev/null); now=$(date +%s); "
                        + "if [ -n \"$beat\" ] && [ -n \"$now\" ]; then echo AGE:$((now - beat)); fi; "
                        + "log=$(tail -n 1 " + LOG + " 2>/dev/null); if [ -n \"$log\" ]; then echo LOG:$log; fi");
        if (r != null && r.ok()) {
            for (String line : r.out.split("\\n")) {
                line = line.trim();
                if (line.startsWith("RUNNING:")) {
                    s.guardRunning = true;
                    s.guardPid = line.substring("RUNNING:".length()).trim();
                } else if (line.startsWith("AGE:")) {
                    try {
                        s.guardBeatAgeSec = Long.parseLong(line.substring(4).trim());
                    } catch (Throwable ignored) {
                    }
                } else if (line.startsWith("LOG:")) {
                    s.lastLog = line.substring(4).trim();
                }
            }
        }
        return s;
    }

    // ------------------------------------------------------------------
    // 一键开启 / 关闭
    // ------------------------------------------------------------------

    /** 必须在后台线程调用。 */
    static OpResult startAll(Context ctx) {
        return startAll(ctx, SHIZUKU);
    }

    static OpResult startAll(Context ctx, Shell sh) {
        OpResult out = applyPolicy(ctx, sh);
        if (!sh.available() || !sh.granted()) {
            out.report = out.report + "\n守护脚本：跳过（权限未授权）";
            return out;
        }
        String guard = startGuardNow(ctx, sh);
        out.report = out.report + "\n" + guard;
        if (!guard.startsWith("守护脚本：已启动")) {
            out.okCount = Math.max(0, out.okCount);
            out.failCount++;
            out.ok = false;
        }
        return out;
    }

    /** 必须在后台线程调用。 */
    static OpResult stopAll(Context ctx) {
        return stopAll(ctx, SHIZUKU);
    }

    static OpResult stopAll(Context ctx, Shell sh) {
        OpResult out = new OpResult();
        StringBuilder sb = new StringBuilder();
        int[] cnt = new int[2];
        writeOffMarker(ctx);
        Prefs.setShizukuGuardOn(ctx, false);
        if (!sh.available() || !sh.granted()) {
            sb.append("已写入停止标记（当前权限后端未连接，无法发送停止命令；守护脚本将不再拉起网关，但系统策略尚未撤销；请先连接权限后端再点一次关闭并撤销）");
            out.report = sb.toString();
            out.ok = false;
            return out;
        }
        step(sb, cnt, "停止守护脚本", sh.exec(
                "pid=$(cat " + PID + " 2>/dev/null); "
                        + "if [ -n \"$pid\" ]; then kill \"$pid\" 2>/dev/null; fi; "
                        + "for p in $(pgrep -f 'magpie_shizuku_guard[.]sh' 2>/dev/null); do kill \"$p\" 2>/dev/null; done; "
                        + "rm -f " + PID + " " + BEAT + "; echo STOPPED"));
        OpResult rev = revertPolicy(ctx, sh);
        sb.append('\n').append(rev.report);
        out.okCount = cnt[0] + rev.okCount;
        out.failCount = cnt[1] + rev.failCount;
        out.ok = out.failCount == 0;
        out.report = sb.toString();
        Prefs.setShizukuGuardOn(ctx, false);
        return out;
    }

    /** 后台线程：App 启动时如果之前开启过守护且 Shizuku 可用，恢复脚本。 */
    static void resumeGuardAsync(Context ctx) {
        if (!Prefs.shizukuGuardOn(ctx)) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        final Shell sh = shellFor(ctx);
        new Thread(() -> {
            try {
                if (!sh.available() || !sh.granted()) {
                    return;
                }
                Status st = query(app, sh);
                if (!st.guardRunning) {
                    startGuardNow(app, sh);
                }
            } catch (Throwable ignored) {
            }
        }, "magpie-shizuku-resume").start();
    }

    /** 用户停止网关时调用：写停止标记并异步停止守护，避免和用户对着干。 */
    static void onGatewayStopped(Context ctx) {
        writeOffMarker(ctx);
        final Shell sh = pickAvailableShell(ctx);
        if (sh == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                sh.exec(
                        "pid=$(cat " + PID + " 2>/dev/null); "
                                + "if [ -n \"$pid\" ]; then kill \"$pid\" 2>/dev/null; fi; "
                                + "for p in $(pgrep -f 'magpie_shizuku_guard[.]sh' 2>/dev/null); do kill \"$p\" 2>/dev/null; done; "
                                + "rm -f " + PID + " " + BEAT);
            } catch (Throwable ignored) {
            }
        }, "magpie-shizuku-stop").start();
    }

    private static Shell pickAvailableShell(Context ctx) {
        Shell preferred = shellFor(ctx);
        if (preferred.available() && preferred.granted()) {
            return preferred;
        }
        Shell other = preferred == ADB ? SHIZUKU : ADB;
        if (other.available() && other.granted()) {
            return other;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 守护脚本
    // ------------------------------------------------------------------

    private static String shQuote(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String buildGuardScript(Context ctx) {
        String pkg = ctx.getPackageName();
        String off = offMarker(ctx).getAbsolutePath();
        return "#!/system/bin/sh\n"
                + "PKG=" + shQuote(pkg) + "\n"
                + "SERVICE=" + shQuote(pkg + "/.GatewayService") + "\n"
                + "BEAT=" + shQuote(BEAT) + "\n"
                + "LOG=" + shQuote(LOG) + "\n"
                + "PID=" + shQuote(PID) + "\n"
                + "OFF=" + shQuote(off) + "\n"
                + "echo $$ > \"$PID\"\n"
                + "while true; do\n"
                + "  date +%s > \"$BEAT\" 2>/dev/null\n"
                + "  if [ ! -f \"$OFF\" ]; then\n"
                + "    if ! dumpsys activity services \"$SERVICE\" 2>/dev/null | grep -q 'GatewayService'; then\n"
                + "      echo \"$(date '+%F %T') start GatewayService\" >> \"$LOG\" 2>/dev/null\n"
                + "      am start-foreground-service -n \"$SERVICE\" >> \"$LOG\" 2>&1\n"
                + "    fi\n"
                + "  fi\n"
                + "  sleep 30\n"
                + "done\n";
    }

    /** 必须在后台线程调用；返回给用户看的说明。 */
    static String startGuardNow(Context ctx, Shell sh) {
        if (!sh.available()) {
            return "守护脚本：当前权限后端不可用";
        }
        if (!sh.granted()) {
            return "守护脚本：尚未授权";
        }
        clearOffMarker(ctx);
        String script = buildGuardScript(ctx);
        String cmd = "cat > " + SCRIPT + " <<'MAGPIE_GUARD_EOF'\n" + script + "\nMAGPIE_GUARD_EOF\n"
                + "chmod 700 " + SCRIPT + "\n"
                + "rm -f " + PID + " " + BEAT + "\n"
                + "if command -v setsid >/dev/null 2>&1; then "
                + "setsid /system/bin/sh " + SCRIPT + " </dev/null >/dev/null 2>&1 & "
                + "else /system/bin/sh " + SCRIPT + " </dev/null >/dev/null 2>&1 & fi\n"
                + "sleep 1\n"
                + "pid=$(cat " + PID + " 2>/dev/null); "
                + "if [ -n \"$pid\" ] && kill -0 \"$pid\" 2>/dev/null; then echo OK:$pid; else echo FAIL; fi";
        ShizukuShell.Result r = sh.exec(cmd);
        String outp = r == null ? "" : r.out;
        if (r != null && r.ok() && outp.contains("OK:")) {
            String pid = outp.substring(outp.indexOf("OK:") + 3).trim();
            int nl = pid.indexOf('\n');
            if (nl > 0) {
                pid = pid.substring(0, nl).trim();
            }
            Prefs.setShizukuGuardOn(ctx, true);
            Prefs.setGuardBackend(ctx, sh.name());
            return "守护脚本：已启动（PID " + pid + "，每 30 秒检查一次）";
        }
        return "守护脚本：启动失败" + (r != null && r.error != null ? "：" + r.error : "");
    }

    // ------------------------------------------------------------------
    // 系统策略
    // ------------------------------------------------------------------

    static OpResult applyPolicy(Context ctx) {
        return applyPolicy(ctx, SHIZUKU);
    }

    static OpResult applyPolicy(Context ctx, Shell sh) {
        OpResult out = new OpResult();
        StringBuilder sb = new StringBuilder();
        int[] cnt = new int[2];
        if (!sh.available()) {
            out.ok = false;
            out.report = "当前权限后端不可用";
            return out;
        }
        if (!sh.granted()) {
            out.ok = false;
            out.report = "尚未授权";
            return out;
        }
        String pkg = ctx.getPackageName();
        boolean already = Prefs.shizukuKeepAliveApplied(ctx);
        if (!already) {
            saveOriginal(ctx, "bucket", readValue(sh, "am get-standby-bucket " + pkg));
            saveOriginal(ctx, "inactive", boolValue(readValue(sh, "am get-inactive " + pkg)));
            saveOriginal(ctx, "cached_freezer", readValue(sh, "settings get global cached_apps_freezer"));
            saveOriginal(ctx, "phantom_monitor", readValue(sh, "settings get global settings_enable_monitor_phantom_procs"));
            saveOriginal(ctx, "phantom_max", readValue(sh, "device_config get activity_manager max_phantom_processes"));
            if (FreezeGuard.isMiui()) {
                saveOriginal(ctx, "miui_greezer", readValue(sh, "settings get system cloud_greezer_enable"));
                saveOriginal(ctx, "miui_mem", readValue(sh, "settings get system cloud_memFreeze_control"));
                saveOriginal(ctx, "miui_sleep", readValue(sh, "settings get system cloud_sleepmode_networkpolicy_enabled"));
            }
            Prefs.setShizukuKeepAliveApplied(ctx, true);
        }

        step(sb, cnt, "Doze / 电池优化白名单", sh.exec("dumpsys deviceidle whitelist +" + pkg));
        for (String op : new String[]{"RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND",
                "START_ACTIVITIES_FROM_BACKGROUND", "WAKE_LOCK"}) {
            step(sb, cnt, "AppOps " + op + "=allow",
                    sh.exec("cmd appops set " + pkg + " " + op + " allow"));
        }
        step(sb, cnt, "待机桶 active", sh.exec("am set-standby-bucket " + pkg + " active"));
        step(sb, cnt, "inactive=false", sh.exec("am set-inactive " + pkg + " false"));
        step(sb, cnt, "后台限制等级 exempted",
                sh.exec("am set-bg-restriction-level " + pkg + " exempted"));

        String uid = uidOf(sh, pkg);
        if (uid != null) {
            step(sb, cnt, "流量节省白名单",
                    sh.exec("cmd netpolicy add restrict-background-whitelist " + uid));
        } else {
            step(sb, cnt, "流量节省白名单", fail("读不到应用 UID"));
        }

        // 全局加强：用户明确要求关闭 phantom 进程限制；缓存应用冻结同属原脚本全局项。
        step(sb, cnt, "全局缓存应用冻结关",
                sh.exec("settings put global cached_apps_freezer disabled"));
        step(sb, cnt, "全局 phantom 查杀关",
                sh.exec("settings put global settings_enable_monitor_phantom_procs false"));
        step(sb, cnt, "全局 phantom 进程上限最大",
                sh.exec("device_config put activity_manager max_phantom_processes 2147483647"));
        if (FreezeGuard.isMiui()) {
            step(sb, cnt, "MIUI cloud_greezer_enable=false",
                    sh.exec("settings put system cloud_greezer_enable false"));
            step(sb, cnt, "MIUI cloud_memFreeze_control=0",
                    sh.exec("settings put system cloud_memFreeze_control 0"));
            step(sb, cnt, "MIUI 睡眠省电网络策略=off",
                    sh.exec("settings put system cloud_sleepmode_networkpolicy_enabled off"));
        }
        if (sh.uid() == 0) {
            step(sb, cnt, "root oom_score_adj=-1000",
                    sh.exec("for p in $(pidof " + pkg + " 2>/dev/null); do echo -1000 > /proc/$p/oom_score_adj 2>/dev/null; done; echo done"));
        }
        out.okCount = cnt[0];
        out.failCount = cnt[1];
        out.ok = cnt[1] == 0;
        out.report = sb.toString().trim();
        return out;
    }

    static OpResult revertPolicy(Context ctx) {
        return revertPolicy(ctx, SHIZUKU);
    }

    static OpResult revertPolicy(Context ctx, Shell sh) {
        OpResult out = new OpResult();
        StringBuilder sb = new StringBuilder();
        int[] cnt = new int[2];
        if (!sh.available() || !sh.granted()) {
            out.ok = false;
            out.report = "当前权限后端不可用，无法撤销系统策略";
            return out;
        }
        if (!Prefs.shizukuKeepAliveApplied(ctx)) {
            out.ok = true;
            out.report = "后台策略未应用，无需撤销";
            return out;
        }
        String pkg = ctx.getPackageName();
        step(sb, cnt, "移出 Doze 白名单",
                sh.exec("dumpsys deviceidle whitelist -" + pkg));
        for (String op : new String[]{"RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND",
                "START_ACTIVITIES_FROM_BACKGROUND", "WAKE_LOCK"}) {
            step(sb, cnt, "AppOps " + op + "=default",
                    sh.exec("cmd appops set " + pkg + " " + op + " default"));
        }
        String bucket = Prefs.shizukuOriginal(ctx, "bucket");
        if (bucket == null) {
            bucket = "";
        }
        bucket = bucket.replaceAll("[^0-9]", "");
        step(sb, cnt, "恢复待机桶",
                sh.exec("am set-standby-bucket " + pkg + " "
                        + (bucket.isEmpty() ? "working_set" : bucket)));
        String inactive = Prefs.shizukuOriginal(ctx, "inactive");
        if ("true".equals(inactive) || "false".equals(inactive)) {
            step(sb, cnt, "恢复 inactive",
                    sh.exec("am set-inactive " + pkg + " " + inactive));
        }
        step(sb, cnt, "恢复后台限制等级",
                sh.exec("am set-bg-restriction-level " + pkg + " adaptive_bucket"));
        String uid = uidOf(sh, pkg);
        if (uid != null) {
            step(sb, cnt, "移除流量节省白名单",
                    sh.exec("cmd netpolicy remove restrict-background-whitelist " + uid));
        }
        restoreGlobal(ctx, sh, sb, cnt, "cached_freezer",
                "settings delete global cached_apps_freezer",
                "settings put global cached_apps_freezer ");
        restoreGlobal(ctx, sh, sb, cnt, "phantom_monitor",
                "settings delete global settings_enable_monitor_phantom_procs",
                "settings put global settings_enable_monitor_phantom_procs ");
        restoreGlobal(ctx, sh, sb, cnt, "phantom_max",
                "device_config delete activity_manager max_phantom_processes",
                "device_config put activity_manager max_phantom_processes ");
        if (FreezeGuard.isMiui()) {
            restoreGlobal(ctx, sh, sb, cnt, "miui_greezer",
                    "settings delete system cloud_greezer_enable",
                    "settings put system cloud_greezer_enable ");
            restoreGlobal(ctx, sh, sb, cnt, "miui_mem",
                    "settings delete system cloud_memFreeze_control",
                    "settings put system cloud_memFreeze_control ");
            restoreGlobal(ctx, sh, sb, cnt, "miui_sleep",
                    "settings delete system cloud_sleepmode_networkpolicy_enabled",
                    "settings put system cloud_sleepmode_networkpolicy_enabled ");
        }
        if (cnt[1] == 0) {
            Prefs.setShizukuKeepAliveApplied(ctx, false);
        }
        out.okCount = cnt[0];
        out.failCount = cnt[1];
        out.ok = cnt[1] == 0;
        out.report = sb.toString().trim();
        return out;
    }

    private static void restoreGlobal(Context ctx, Shell sh, StringBuilder sb, int[] cnt, String key,
                                      String deleteCmd, String putPrefix) {
        String orig = Prefs.shizukuOriginal(ctx, key);
        if (orig == null || orig.isEmpty()) {
            step(sb, cnt, "恢复全局设置 " + key, fail("未记录原值，未改动"));
            return;
        }
        if ("null".equalsIgnoreCase(orig.trim())) {
            step(sb, cnt, "恢复全局设置 " + key, sh.exec(deleteCmd));
        } else {
            step(sb, cnt, "恢复全局设置 " + key,
                    sh.exec(putPrefix + shQuote(orig.trim())));
        }
    }

    private static void saveOriginal(Context ctx, String key, String value) {
        if (value != null && !value.trim().isEmpty()) {
            Prefs.setShizukuOriginal(ctx, key, value.trim());
        }
    }

    private static String readValue(Shell sh, String cmd) {
        ShizukuShell.Result r = sh.exec(cmd);
        if (r == null || !r.ok()) {
            return null;
        }
        String s = r.out == null ? "" : r.out.trim();
        return s.isEmpty() ? null : s;
    }

    private static String boolValue(String out) {
        if (out == null) {
            return null;
        }
        String l = out.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("true")) {
            return "true";
        }
        if (l.contains("false")) {
            return "false";
        }
        return null;
    }

    private static String uidOf(Shell sh, String pkg) {
        try {
            ShizukuShell.Result r = sh.exec(
                    "cmd package list packages -U " + pkg + " 2>/dev/null; "
                            + "dumpsys package " + pkg + " 2>/dev/null | grep -m1 userId=");
            if (r == null || r.out == null) {
                return null;
            }
            Matcher m = Pattern.compile("(?:uid:|userId=)(\\d+)").matcher(r.out);
            if (m.find()) {
                return m.group(1);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ShizukuShell.Result fail(String msg) {
        return new ShizukuShell.Result(1, "", msg);
    }

    private static void step(StringBuilder sb, int[] cnt, String label, ShizukuShell.Result r) {
        boolean ok = r != null && r.ok() && !denied(r.out) && !denied(r.error);
        if (ok) {
            cnt[0]++;
            sb.append("✓ ").append(label).append('\n');
        } else {
            cnt[1]++;
            String why = r == null ? "无结果"
                    : (r.error != null && !r.error.isEmpty() ? r.error
                    : (r.out != null && !r.out.isEmpty() ? r.out : ("退出码 " + r.code)));
            if (why.length() > 100) {
                why = why.substring(0, 100) + "…";
            }
            sb.append("✗ ").append(label).append("：").append(why).append('\n');
        }
    }

    private static boolean denied(String s) {
        if (s == null) {
            return false;
        }
        String l = s.toLowerCase(java.util.Locale.ROOT);
        return l.contains("securityexception") || l.contains("permission denial")
                || l.contains("not allowed") || l.contains("unknown command")
                || l.contains("error:");
    }
}
