package com.magpie.android;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 免 root 自动恢复核心：健康检查 + 拉起，JobScheduler / AlarmManager 两种定时器共用。 */
final class AutoRevive {
    static final int JOB_ID = 9301;
    static final int ALARM_REQ = 9302;
    private static final long PERIOD = 15 * 60 * 1000L;
    /** 自动重启冷却：5 分钟内最多自动强杀重启一次，杜绝「慢 → 杀 → 更慢」死循环。 */
    private static final long RESTART_COOLDOWN = 5 * 60 * 1000L;
    /** 内核冷启动/预热宽限期：90 秒内不因 HTTP 探测超时杀进程。 */
    private static final long BOOT_GRACE = 90 * 1000L;
    private static volatile long lastAutoRestartAt;

    private AutoRevive() {
    }

    private static boolean inBootGrace() {
        if (GatewayService.isStartingKernel()) {
            return true;
        }
        long b = GatewayService.lastBootStartedAt();
        long dt = System.currentTimeMillis() - b;
        return b > 0 && dt >= 0 && dt < BOOT_GRACE;
    }

    private static boolean inRestartCooldown() {
        long dt = System.currentTimeMillis() - lastAutoRestartAt;
        return lastAutoRestartAt > 0 && dt >= 0 && dt < RESTART_COOLDOWN;
    }

    /** 按当前 prefs 开关，调度或取消两种定时器。开关变化时调它。 */
    static void apply(Context ctx) {
        // 看板模式不跑本机网关，也就没有「定时自检拉起」这回事
        if (Prefs.dashboardActive(ctx)) {
            cancelJob(ctx);
            cancelAlarm(ctx);
            return;
        }
        try {
            if (Prefs.autoReviveJob(ctx)) {
                scheduleJob(ctx);
            } else {
                cancelJob(ctx);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Job 调度失败：" + t);
        }
        try {
            if (Prefs.autoReviveAlarm(ctx)) {
                scheduleAlarmNext(ctx);
            } else {
                cancelAlarm(ctx);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Alarm 调度失败：" + t);
        }
    }

    /**
     * 健康检查 + 必要时恢复。JobService 和 AlarmReceiver 共用这一份。
     *
     * <p><b>必须在后台线程调用</b>：里面有一次同步 HTTP（{@code /api/state}，
     * 最长等 3.7 秒）。主线程调会直接抛 {@code NetworkOnMainThreadException}，
     * 被外层 catch 吞掉之后会被当成「网关没响应」而误重启。
     *
     * <p>恢复分三档，按「能做到什么」递进：
     * <ol>
     *   <li>内核进程还活着，只是不响应（被冻住 / 卡死）→ 重启内核；</li>
     *   <li>内核进程已经没了 → 重新拉起服务（会走一遍清扫 + 启动）；</li>
     *   <li>重启后仍然不通 → 发一条通知告诉用户，不静默失败。</li>
     * </ol>
     *
     * @return true = 网关健康（或已恢复）；false = 没救回来
     */
    static boolean checkAndRevive(Context ctx) {
        if (Prefs.dashboardActive(ctx)) {
            return true;
        }
        return checkAndRevive(ctx, 20);
    }

    /**
     * 闹钟通道专用：快速探一次，不通就把恢复交给前台服务，**不等结果**。
     *
     * <p>为什么不能在这里等：{@code goAsync()} 的广播必须在 10 秒内 finish()，
     * 否则 ANR。而「探测两次（各 3.7s）+ 等重启（8s）」最坏要 16 秒，必然超。
     * 恢复本身交给 {@link GatewayService}（前台服务没有这个时限），
     * 它内部会走清扫 + 启动 + 端口归属校验。
     *
     * @return true = 探测时是健康的
     */
    static boolean quickCheckAndTrigger(Context ctx) {
        if (Prefs.dashboardActive(ctx)) {
            return false;
        }
        if (stoppedByUser(ctx)) {
            return false;   // 用户主动停的，不自作聪明
        }
        int web = GatewayService.webPort(ctx);
        if (probe(ctx, web)) {
            return true;
        }
        if (inBootGrace()) {
            GatewayService.appendLog("[自动恢复] 内核启动/预热宽限期内，闹钟自检不重启");
            return false;
        }
        GatewayService.appendLog("[自动恢复] 闹钟探测无响应，交给服务自检");
        try {
            Intent i = new Intent(ctx, GatewayService.class);
            boolean portUp = GatewayService.portOpen("127.0.0.1", web);
            if (GatewayService.isAlive() && !portUp && !inRestartCooldown()) {
                // 只有进程活着且 TCP 端口都连不上时才强杀重启；端口在监听时交由服务按归属自检复用
                lastAutoRestartAt = System.currentTimeMillis();
                i.setAction(GatewayService.ACTION_RESTART);
            } else if (portUp) {
                GatewayService.appendLog("[自动恢复] 网页端口仍在监听，交由服务自检（不强制杀内核）");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] 交给服务失败：" + t);
            notifyUser(ctx, "自动恢复失败", "网关没有响应，也没能重新拉起：" + t);
        }
        return false;
    }

    /**
     * @param waitSeconds 重启后最多等几秒。Alarm 通道要压到 8 秒以内：
     *                    {@code goAsync()} 的广播有 10 秒上限，超了会 ANR。
     */
    /**
     * 用户是否手动停过网关（存在 gateway.off 标记）。
     *
     * <p>自动恢复必须尊重这个标记：磁贴/设置里点「停止」之后，如果 15 分钟后又
     * 被自检拉起来，用户会觉得「这软件停不掉」。
     */
    private static boolean stoppedByUser(Context ctx) {
        try {
            return new java.io.File(ctx.getFilesDir(), "gateway.off").exists();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean checkAndRevive(Context ctx, int waitSeconds) {
        if (Prefs.dashboardActive(ctx)) {
            return true;
        }
        if (stoppedByUser(ctx)) {
            return false;   // 用户主动停的，不自作聪明
        }
        int web = GatewayService.webPort(ctx);
        // ① 健康就什么都不做。
        //
        // 探两次再判死：单次探测的连接/读取超时是 1.2s + 2.5s，手机在
        // 内存吃紧、或者刚被冻结醒来时很容易一次超时。只探一次会把「慢」误判成
        // 「死」，然后白重启一遍（用户那边表现为网关无故断一下）。
        if (probe(ctx, web)) {
            return true;
        }
        try {
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (probe(ctx, web)) {
            GatewayService.appendLog("[自动恢复] 首次探测超时但网关仍在，不重启");
            return true;
        }
        GatewayService.appendLog("[自动恢复] 连续两次 HTTP 探测未通过（" + GatewayService.lastProbeWhy() + "）");

        boolean kernelAlive = GatewayService.isAlive();
        if (kernelAlive) {
            if (inBootGrace()) {
                GatewayService.appendLog("[自动恢复] 内核仍在启动/预热宽限期，不重启");
                return true;
            }
            if (GatewayService.portOpen("127.0.0.1", web)) {
                // TCP 端口仍接受连接、进程也活着：说明内核没死，只是 HTTP 忙/鉴权同步中，绝不杀进程
                GatewayService.appendLog("[自动恢复] 内核进程在、端口在监听，判定为繁忙而非假死，不重启");
                return true;
            }
            if (inRestartCooldown()) {
                GatewayService.appendLog("[自动恢复] 距上次自动重启不足 5 分钟，跳过本次强杀");
                return false;
            }
        }

        // ② 只有确认「进程在且端口也不通、非冷启动、不在冷却期」才重启它
        try {
            Intent i = new Intent(ctx, GatewayService.class);
            if (kernelAlive) {
                GatewayService.appendLog("[自动恢复] 内核进程还在且端口不通，重启它");
                lastAutoRestartAt = System.currentTimeMillis();
                i.setAction(GatewayService.ACTION_RESTART);
            } else {
                GatewayService.appendLog("[自动恢复] 内核进程已不在，重新拉起");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] 拉起失败：" + t);
            notifyUser(ctx, "自动恢复失败", "网关没有响应，也没能重新拉起：" + t);
            return false;
        }

        // ③ 等它起来（冷启动要解压 + 起插件宿主，正常 3~8 秒）
        for (int i = 0; i < waitSeconds; i++) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (probe(ctx, web)) {
                GatewayService.appendLog("[自动恢复] 已恢复（用时 " + (i + 1) + " 秒）");
                return true;
            }
        }
        GatewayService.appendLog("[自动恢复] 重启后仍无响应");
        notifyUser(ctx, "网关仍未恢复",
                "自动重启后网关还是连不上。可以打开 magpie 看看状态，或在设置里手动重启。");
        return false;
    }

    /** 打一次 /api/state 看它是不是我们的网关；任何异常都算不健康。 */
    private static boolean probe(Context ctx, int web) {
        try {
            return GatewayService.gatewayIsOursPublic(ctx, web);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自愈失败时的可见提示：静默失败会让用户以为软件坏了。 */
    private static void notifyUser(Context ctx, String title, String text) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new android.app.Notification.Builder(ctx, GatewayService.channelId())
                    : new android.app.Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(I18n.t(title))
                    .setContentText(I18n.t(text))
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(I18n.t(text)))
                    .setAutoCancel(true);
            nm.notify(9303, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleJob(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) {
            return;
        }
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID,
                new ComponentName(ctx, ReviveJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setPersisted(true)
                .setPeriodic(PERIOD);
        int result = js.schedule(b.build());
        if (result == JobScheduler.RESULT_SUCCESS) {
            GatewayService.appendLog("[自动恢复] JobScheduler 已登记（周期约 15 分钟，系统可延迟执行）");
        } else {
            GatewayService.appendLog("[自动恢复] JobScheduler 登记失败，result=" + result);
        }
    }

    private static void cancelJob(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) {
            js.cancel(JOB_ID);
        }
    }

    /** 排下一次精确唤醒（alarm 是一次性的，Receiver 收到后自己排下一次）。 */
    static void scheduleAlarmNext(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = alarmPi(ctx);
        long at = System.currentTimeMillis() + PERIOD;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
            }
            GatewayService.appendLog("[自动恢复] Alarm 已登记下一次（约 15 分钟；系统仍可能合并或延迟）");
        } catch (Throwable t) {
            GatewayService.appendLog("[自动恢复] Alarm 排程失败：" + t);
        }
    }

    private static void cancelAlarm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = alarmPi(ctx);
        am.cancel(pi);
        pi.cancel();
    }

    private static PendingIntent alarmPi(Context ctx) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, ALARM_REQ,
                new Intent(ctx, ReviveAlarmReceiver.class), flags);
    }

    /** 供后台保活中心和诊断包展示；只说明登记状态，不代表系统一定按时执行。 */
    static String scheduleSummary(Context ctx) {
        StringBuilder out = new StringBuilder();
        boolean jobOn = Prefs.autoReviveJob(ctx);
        out.append("JobScheduler=");
        if (!jobOn) {
            out.append("关");
        } else {
            try {
                JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
                out.append(js != null && js.getPendingJob(JOB_ID) != null ? "已登记" : "未登记");
            } catch (Throwable t) {
                out.append("查询失败");
            }
        }

        out.append("；Alarm=");
        if (!Prefs.autoReviveAlarm(ctx)) {
            out.append("关");
        } else {
            if (Build.VERSION.SDK_INT >= 31 && !KeepAliveCenter.canScheduleExact(ctx)) {
                out.append("精确闹钟权限未授权");
            } else {
                try {
                    int flags = PendingIntent.FLAG_NO_CREATE;
                    if (Build.VERSION.SDK_INT >= 23) {
                        flags |= PendingIntent.FLAG_IMMUTABLE;
                    }
                    PendingIntent pi = PendingIntent.getBroadcast(ctx, ALARM_REQ,
                            new Intent(ctx, ReviveAlarmReceiver.class), flags);
                    out.append(pi != null ? "请求已登记" : "未登记");
                } catch (Throwable t) {
                    out.append("查询失败");
                }
            }
        }
        out.append("（系统可能延迟执行，不是存活保证）");
        return out.toString();
    }
}
