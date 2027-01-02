package com.magpie.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Named Cloudflare Tunnel 的前台服务。
 *
 * <p>复用 App 现有的前台服务做法（常驻通知 + START_STICKY + 崩溃后按退避重连），
 * 不另起一套保活。它只在用户打开隧道时存在：关掉就停止进程、撤掉通知，
 * 不做开机常驻（除非用户在页面里另外勾了「开机自启」）。
 *
 * <p>命令用 {@code TUNNEL_TOKEN} 环境变量传 token，不走命令行参数 ——
 * 命令行参数会出现在 /proc/<pid>/cmdline 里，环境变量不会。
 */
public class TunnelService extends Service {

    static final String ACTION_START = "com.magpie.android.tunnel.START";
    static final String ACTION_STOP = "com.magpie.android.tunnel.STOP";

    private static final int NOTIF_ID = 9201;
    private static final String CHANNEL = "magpie_tunnel";
    private static final long LOG_CAP = 256 * 1024;

    private static volatile boolean running;
    /** idle / starting / connected / error */
    private static volatile String state = "idle";
    private static volatile String detail = "";

    private Process proc;
    private Thread pump;
    private Thread watch;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int attempt;
    private volatile boolean stopping;
    /** token 无效这类错误重试也没用：停止重连，避免每分钟白跑一次。 */
    private static volatile boolean fatal;
    private static volatile String lastError = "";

    // ------------------------------------------------------------------
    // 对外入口
    // ------------------------------------------------------------------

    static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, TunnelService.class).setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            GatewayService.appendLog("[tunnel] 启动服务失败: " + t.getClass().getSimpleName());
        }
    }

    static void stop(Context ctx) {
        Prefs.setTunnelEnabled(ctx, false);
        try {
            Intent i = new Intent(ctx, TunnelService.class).setAction(ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    static boolean isRunning(Context ctx) {
        return running;
    }

    /** 状态文字（菜单行 / 页面用）。 */
    static String statusText(Context ctx) {
        if (!running) {
            return I18n.alt("未连接", "Disconnected");
        }
        if ("connected".equals(state)) {
            return I18n.alt("已连接", "Connected");
        }
        if ("error".equals(state)) {
            return I18n.alt("连接异常", "Connection error");
        }
        return I18n.alt("正在连接", "Connecting");
    }

    /** 原始状态值：idle / starting / connected / error。 */
    static String stateValue() {
        return state;
    }

    /** 最后一条错误/状态说明，可能为空。 */
    static String detailText() {
        return detail == null ? "" : detail;
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            Prefs.setTunnelEnabled(this, false);
            stopping = true;
            stopChild();
            state = "idle";
            running = false;
            detail = "";
            try {
                stopForeground(true);
            } catch (Throwable ignored) {
            }
            stopSelf();
            GatewayService.appendLog("[tunnel] 已按用户操作停止");
            return START_NOT_STICKY;
        }

        startForegroundCompat(buildNotification());
        Prefs.setTunnelEnabled(this, true);
        if (proc == null || !proc.isAlive()) {
            spawn();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopping = true;
        stopChild();
        running = false;
        state = "idle";
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------------
    // cloudflared 子进程
    // ------------------------------------------------------------------

    private void spawn() {
        final Context ctx = this;
        stopping = false;
        File bin = TunnelManager.binary(this);
        String token = Prefs.tunnelToken(this);
        if (!TunnelManager.supported(this)) {
            fail(TunnelManager.unsupportedReason(this));
            return;
        }
        if (!bin.isFile() || !bin.canExecute()) {
            fail(I18n.alt("隧道程序还没下载", "The tunnel binary isn't downloaded"));
            return;
        }
        if (token == null || token.trim().isEmpty()) {
            fail(I18n.alt("请先填写隧道 token", "Enter the tunnel token first"));
            return;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                    "tunnel", "--no-autoupdate", "--loglevel", "info", "run");
            pb.redirectErrorStream(true);
            pb.directory(TunnelManager.dir(this));
            pb.environment().put("TUNNEL_TOKEN", token.trim());
            pb.environment().put("NO_AUTOUPDATE", "1");
            pb.environment().put("TUNNEL_LOGLEVEL", "info");
            if (proc != null) {
                stopChild();
            }
            proc = pb.start();
            running = true;
            state = "starting";
            fatal = false;
            lastError = "";
            detail = "";
            notifyChanged();
            GatewayService.appendLog("[tunnel] cloudflared 已启动（pid " + pidOf(proc) + "）");
            pump = new Thread(() -> pumpOutput(proc), "tunnel-log");
            pump.setDaemon(true);
            pump.start();
            watch = new Thread(() -> watchExit(proc), "tunnel-watch");
            watch.setDaemon(true);
            watch.start();
        } catch (Throwable t) {
            fail(I18n.alt("启动失败：", "Failed to start: ") + t.getMessage());
        }
    }

    private static long pidOf(Process p) {
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return f.getInt(p);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private void pumpOutput(final Process p) {
        File log = TunnelManager.logFile(this);
        trimLog(log);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (stopping) {
                    break;
                }
                appendLogLine(log, line);
                onLine(line);
            }
        } catch (Throwable ignored) {
        }
    }

    private void onLine(String raw) {
        String line = raw == null ? "" : raw.trim();
        if (line.isEmpty()) {
            return;
        }
        if (line.contains("Registered tunnel connection")) {
            attempt = 0;
            state = "connected";
            detail = "";
            notifyChanged();
            GatewayService.appendLog("[tunnel] 已连上 Cloudflare 边缘");
            return;
        }
        if (isFatal(line)) {
            fatal = true;
            lastError = trimLine(line);
            detail = lastError;
            state = "error";
            notifyChanged();
            return;
        }
        if (line.startsWith("ERR") || line.contains("failed to") || line.contains("error=")) {
            lastError = trimLine(line);
            detail = lastError;
            if (!"connected".equals(state)) {
                state = "error";
            }
            notifyChanged();
        }
    }

    private void watchExit(final Process p) {
        int code;
        try {
            code = p.waitFor();
        } catch (Throwable t) {
            code = -1;
        }
        if (stopping || this.proc != p) {
            return;
        }
        running = false;
        GatewayService.appendLog("[tunnel] cloudflared 退出，code=" + code);
        if (fatal) {
            // token 无效 / 未授权：再试也是同样的结果，停在这里并保留原因。
            state = "error";
            detail = lastError.isEmpty()
                    ? I18n.alt("隧道认证失败，请检查 token", "Tunnel authentication failed; check the token")
                    : lastError;
            notifyChanged();
            main.postDelayed(this::stopSelf, 1200);
            return;
        }
        if (code == 0) {
            state = "idle";
            running = false;
            notifyChanged();
            stopSelf();
            return;
        }
        if (!Prefs.tunnelEnabled(this)) {
            state = "idle";
            notifyChanged();
            stopSelf();
            return;
        }
        // 用户还开着隧道：按退避重连（3s → 10s → 30s → 60s 封顶）
        int[] waits = {3000, 10000, 30000, 60000};
        int wait = waits[Math.min(attempt, waits.length - 1)];
        attempt++;
        state = "error";
        String why = lastError.isEmpty() ? I18n.alt("连接中断", "Disconnected") : lastError;
        detail = why + I18n.alt("，", ", retrying in ") + (wait / 1000)
                + I18n.alt(" 秒后重试", "s");
        notifyChanged();
        main.postDelayed(() -> {
            if (!stopping && Prefs.tunnelEnabled(this)) {
                spawn();
            }
        }, wait);
    }

    private static boolean isFatal(String line) {
        String l = line.toLowerCase(java.util.Locale.US);
        return l.contains("tunnel token is not valid")
                || l.contains("token is not valid")
                || l.contains("invalid tunnel secret")
                || l.contains("failed to parse token")
                || l.contains("unauthorized")
                || l.contains("tunnel credentials");
    }

    private static String trimLine(String line) {
        return line.length() > 180 ? line.substring(0, 180) : line;
    }

    private void fail(String why) {
        running = false;
        state = "error";
        detail = why == null ? "" : why;
        GatewayService.appendLog("[tunnel] " + detail);
        notifyChanged();
        // 配置不全时没有必要常驻一个前台通知：提示一下就收，
        // 原因留在页面和日志里，用户改完再点启动。
        main.postDelayed(this::stopSelf, 1200);
    }

    private void stopChild() {
        Process p = proc;
        proc = null;
        running = false;
        if (p == null) {
            return;
        }
        try {
            p.destroy();
        } catch (Throwable ignored) {
        }
        final Process victim = p;
        // 不用 waitFor(timeout, TimeUnit)：那是 API 26 才有的方法，
        // 这个 App 的 minSdk 是 24，低版本会 NoSuchMethodError。
        new Thread(() -> {
            try {
                Thread.sleep(3000);
                if (victim.isAlive()) {
                    victim.destroyForcibly();
                }
            } catch (Throwable ignored) {
            }
        }, "tunnel-kill").start();
    }

    // ------------------------------------------------------------------
    // 通知
    // ------------------------------------------------------------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                CHANNEL, I18n.alt("Cloudflare 隧道", "Cloudflare Tunnel"),
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(I18n.alt("通过 Cloudflare 隧道把本机网关开放到公网",
                "Expose this phone's gateway through Cloudflare Tunnel"));
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, TunnelActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 11, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stop = new Intent(this, TunnelService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 12, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        String text;
        if ("connected".equals(state)) {
            text = I18n.alt("隧道已连接", "Tunnel connected");
        } else if ("error".equals(state)) {
            text = detail.isEmpty()
                    ? I18n.alt("正在重连…", "Reconnecting…")
                    : detail;
        } else {
            text = I18n.alt("正在连接 Cloudflare…", "Connecting to Cloudflare…");
        }
        b.setContentTitle(I18n.alt("Cloudflare 隧道", "Cloudflare Tunnel"))
                .setContentText(I18n.t(text))
                .setSmallIcon(R.drawable.ic_notification_magpie)
                .setColor(0xFF2B6BF3)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,
                                R.drawable.ic_notification_magpie),
                        I18n.alt("停止隧道", "Stop tunnel"), stopPi).build());
        try {
            b.setStyle(new Notification.BigTextStyle().bigText(I18n.t(text)));
        } catch (Throwable ignored) {
        }
        return b.build();
    }

    private void notifyChanged() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIF_ID, buildNotification());
            } catch (Throwable ignored) {
            }
        }
    }

    private void startForegroundCompat(Notification n) {
        final int specialUse = 0x40000000; // FOREGROUND_SERVICE_TYPE_SPECIAL_USE（API 34 常量）
        try {
            startForeground(NOTIF_ID, n, specialUse);
            return;
        } catch (Throwable ignored) {
            // targetSdk 28 的包不认识三参，退回两参
        }
        startForeground(NOTIF_ID, n);
    }

    // ------------------------------------------------------------------
    // 日志
    // ------------------------------------------------------------------

    private static void trimLog(File f) {
        try {
            if (f.isFile() && f.length() > LOG_CAP) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void appendLogLine(File f, String line) {
        try (OutputStream out = new FileOutputStream(f, true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }
}
