package com.magpie.android;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Calendar;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Move old, complete usage records into the kernel's numbered archive without deleting history. */
final class UsageArchive {
    private static final String PREF = "usage_archive";
    private static final String K_KEEP_DAYS = "keep_days";
    private static final String K_AUTO = "auto_enabled";
    private static final String K_AUTO_INTERVAL = "auto_interval_days";
    private static final String K_AUTO_ANCHOR = "auto_cycle_anchor";
    private static final String K_LAST_AUTO = "last_auto_archive_ts";
    private static final String K_LAST_CHECK = "last_check_ts";
    private static final String K_RETRY = "retry_at";
    private static final String K_FAIL_DAY = "auto_fail_day";
    private static final String K_FAIL_COUNT = "auto_fail_count";
    private static final String K_COMPAT = "compat_issue";
    private static final long DAY_MS = 86_400_000L;
    private static final long RETRY_MS = 30 * 60_000L;
    private static final int MAX_FAILS_PER_DAY = 5;
    private static final int MAX_INTERVAL_DAYS = 730;
    private static final int DEFAULT_KEEP_DAYS = 14;
    /** usage-archive/ 由内核 0.1.6687 起支持读取；更老的内核只读 usage.jsonl。 */
    private static final int[] MIN_ARCHIVE_KERNEL = {0, 1, 6687};
    private static final AtomicBoolean autoRunning = new AtomicBoolean();

    private UsageArchive() {}

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String L(String zh, String en, Object... args) {
        return String.format(Locale.US, I18n.isEnglish() ? en : zh, args);
    }

    private static boolean kernelTooOldForArchive(String version) {
        int[] v = Updater.semver(version);
        if (v == null) return false; // 读不出版本时不拦，交给归档后的总量校验兜底
        for (int i = 0; i < 3; i++) {
            if (v[i] != MIN_ARCHIVE_KERNEL[i]) return v[i] < MIN_ARCHIVE_KERNEL[i];
        }
        return false;
    }

    static int keepDays(Context ctx) {
        int d = sp(ctx).getInt(K_KEEP_DAYS, DEFAULT_KEEP_DAYS);
        return d >= 1 && d <= 365 ? d : DEFAULT_KEEP_DAYS;
    }

    static void setKeepDays(Context ctx, int d) {
        int cur = autoIntervalDays(ctx);
        d = Math.max(1, Math.min(365, d));
        sp(ctx).edit().putInt(K_KEEP_DAYS, d).putInt(K_AUTO_INTERVAL, Math.max(cur, d + 1)).apply();
    }

    static boolean autoEnabled(Context ctx) { return sp(ctx).getBoolean(K_AUTO, true); }

    static void setAutoEnabled(Context ctx, boolean on) {
        sp(ctx).edit().putBoolean(K_AUTO, on).remove(K_AUTO_ANCHOR).remove(K_RETRY)
                .remove(K_FAIL_DAY).remove(K_FAIL_COUNT).remove(K_COMPAT).apply();
    }

    static int autoIntervalDays(Context ctx) {
        return Math.min(MAX_INTERVAL_DAYS, Math.max(keepDays(ctx) + 1,
                sp(ctx).getInt(K_AUTO_INTERVAL, keepDays(ctx) + 1)));
    }

    static boolean setAutoIntervalDays(Context ctx, int d) {
        if (d <= keepDays(ctx) || d > MAX_INTERVAL_DAYS) return false;
        sp(ctx).edit().putInt(K_AUTO_INTERVAL, d).apply();
        return true;
    }

    static long lastAutoArchiveTs(Context ctx) { return sp(ctx).getLong(K_LAST_AUTO, 0L); }
    static long lastCheckTs(Context ctx) { return sp(ctx).getLong(K_LAST_CHECK, 0L); }

    /** Last format-compatibility problem seen by auto archiving, "" when none. */
    static String compatIssue(Context ctx) { return sp(ctx).getString(K_COMPAT, ""); }

    /** Only the explicit "Not now" choice starts a cycle without first checking. */
    static void markAutoCycleStart(Context ctx) {
        sp(ctx).edit().putLong(K_AUTO_ANCHOR, System.currentTimeMillis()).remove(K_RETRY)
                .remove(K_FAIL_DAY).remove(K_FAIL_COUNT).apply();
    }

    static long nextAutoDueTs(Context ctx) {
        if (!autoEnabled(ctx)) return 0;
        long retry = sp(ctx).getLong(K_RETRY, 0L);
        if (retry > 0) return retry;
        long anchor = sp(ctx).getLong(K_AUTO_ANCHOR, 0L);
        return anchor <= 0 ? 1 : anchor + (long) autoIntervalDays(ctx) * DAY_MS;
    }

    static final class Info {
        long activeBytes, cutoffBytes, archiveSizeOnDisk;
        int partCount;
    }

    static Info scan(Context ctx, int days) throws IOException {
        Info info = new Info();
        File data = GatewayService.dataDir(ctx);
        File active = new File(data, "usage.jsonl");
        info.activeBytes = active.length();
        File dir = new File(data, "usage-archive");
        if (dir.exists()) {
            File[] files = dir.listFiles();
            if (files == null) throw new IOException("Cannot list usage archive");
            HashSet<Long> ids = new HashSet<>();
            for (File f : files) {
                long id = UsageJournal.partNumber(f.getName());
                if (id > 0 && f.isFile()) { ids.add(id); info.archiveSizeOnDisk += f.length(); }
            }
            info.partCount = ids.size();
        }
        if (active.exists()) info.cutoffBytes = estimate(active, days).bytes;
        return info;
    }

    private static UsageJournal.Stats estimate(File active, int days) throws IOException {
        return UsageJournal.estimate(active, System.currentTimeMillis() - days * DAY_MS, CacheCleaner::parseLineTime);
    }

    static void syncDirectory(File directory) throws IOException {
        try {
            FileDescriptor fd = android.system.Os.open(directory.getAbsolutePath(),
                    android.system.OsConstants.O_RDONLY, 0);
            try { android.system.Os.fsync(fd); } finally { android.system.Os.close(fd); }
        } catch (android.system.ErrnoException e) {
            throw new IOException("Cannot sync " + directory.getName(), e);
        }
    }

    /** Caller holds the same maintenance lease as the startup path; never guess on mismatch. */
    static void recoverPending(File dataDir) throws IOException {
        UsageJournal.recover(dataDir, UsageArchive::syncDirectory,
                () -> invalidateCaches(dataDir, App.context()));
    }

    static boolean invalidateCaches(File data, Context ctx) {
        boolean ok = true;
        File[] caches = {new File(data, "cache/log-v1.bin"), new File(data, "cache/page-v1.json"),
                ctx == null ? null : new File(ctx.getCacheDir(), "usage-cache"),
                ctx == null ? null : new File(ctx.getCacheDir(), "page-cache")};
        for (File f : caches) {
            if (f == null) { ok = false; continue; }
            try {
                CacheCleaner.delete(f);
                if (f.exists()) ok = false;
            } catch (RuntimeException failure) { ok = false; }
        }
        if (!ok) AppTrace.add("storage", "Usage cache invalidation incomplete");
        return ok;
    }

    interface Callback { void done(boolean ok, String message, long movedBytes); }

    static void runArchive(Activity act, int days, boolean automatic, Callback cb) {
        start(act, days, automatic, false, cb);
    }

    /** The last day key (local) an auto-archive failure count belongs to. */
    private static String failDayKey(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        return c.get(Calendar.YEAR) + "-" + c.get(Calendar.DAY_OF_YEAR);
    }

    /** First millisecond of the day after now, local time. */
    private static long nextDayStart(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.add(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() + 1;
    }

    /**
     * Cheap, read-only check that the on-disk usage archive still looks like the layout this App writes.
     * Null when it looks familiar; a short reason otherwise (unknown archive part name, no "t" time).
     */
    private static String formatProblem(Context ctx, File data, File active) {
        try {
            if (active.exists() && active.isFile() && active.length() > 0) {
                int[] scan = UsageJournal.timeScan(active);
                if (scan[0] > 0 && scan[1] == 0) {
                    return L("usage.jsonl 里没有可识别的 t 时间字段", "usage.jsonl has no recognizable t timestamp field");
                }
            }
        } catch (IOException e) {
            return L("读取 usage.jsonl 失败：", "cannot read usage.jsonl: ") + e.getMessage();
        }
        File dir = new File(data, "usage-archive");
        if (dir.exists()) {
            if (!dir.isDirectory()) return L("usage-archive 不是目录", "usage-archive is not a directory");
            File[] fs = dir.listFiles();
            if (fs == null) return L("无法读取 usage-archive", "cannot list usage-archive");
            for (File f : fs) {
                if (f.isFile() && UsageJournal.partNumber(f.getName()) == 0) {
                    return L("无法识别的归档分片：", "unknown archive part: ") + f.getName();
                }
            }
        }
        return null;
    }

    /** The totals /api/usage (all time) must not shrink after archiving: calls and token sums. */
    private static boolean usageAtLeast(JSONObject before, JSONObject after) {
        String[] keys = {"calls", "errors", "retried", "canceled", "loops", "input", "output",
                "cache_read", "cache_write", "cache_write_1h", "cache_unknown", "cache_unknown_calls",
                "reasoning", "unpriced", "timed", "ttft_ms", "decode_ms", "decode_out", "decode_n",
                "floor_out", "floor_ms", "floor_n", "up_bytes", "down_bytes", "up_calls",
                "up_measured", "up_system", "up_tools", "up_images", "system", "tools", "images"};
        for (String k : keys) {
            if (after.optLong(k, 0L) < before.optLong(k, 0L)) return false;
        }
        return after.optDouble("cost", 0.0) + 1e-9 >= before.optDouble("cost", 0.0);
    }

    /** One /api/usage?period=all read, null if the gateway cannot answer. */
    private static JSONObject usageSnapshotNow(Context ctx) {
        try {
            MagpieApi.Result r = MagpieApi.usage(ctx, "all", 30000);
            if (r == null || !r.ok() || r.json() == null) return null;
            return r.json();
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject waitUsageSnapshot(Context ctx, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (true) {
            JSONObject s = usageSnapshotNow(ctx);
            if (s != null) return s;
            if (System.currentTimeMillis() >= end) return null;
            try { Thread.sleep(700); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
        }
    }

    private static void copyForRollback(File src, File dst) throws IOException {
        try (java.io.FileInputStream in = new java.io.FileInputStream(src);
             java.io.FileOutputStream out = new java.io.FileOutputStream(dst)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.getFD().sync();
        }
    }

    /** Undo an archive that the kernel-readback check did not accept: put the old usage.jsonl byte-for-byte back. */
    private static boolean rollbackArchive(Context ctx, File data, long partId, File backup) {
        try (GatewayMaintenance lease = GatewayMaintenance.open(ctx, true)) {
            File dir = new File(data, "usage-archive");
            if (partId > 0) {
                new File(dir, String.format(Locale.US, "usage-%06d.jsonl", partId)).delete();
                new File(dir, String.format(Locale.US, "usage-%06d.jsonl.gz", partId)).delete();
            }
            if (backup != null && backup.isFile()) {
                copyForRollback(backup, new File(data, "usage.jsonl"));
                invalidateCaches(data, ctx);
                return true;
            }
            return false;
        } catch (Throwable t) {
            AppTrace.add("storage", "archive rollback failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    static void autoCheckIfDue(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed() || Prefs.dashboardActive(act)
                || !autoEnabled(act) || System.currentTimeMillis() < nextAutoDueTs(act)) return;
        start(act, keepDays(act), true, true, (ok, msg, bytes) -> {
            if (!ok || bytes > 0) I18n.toast(act, msg, android.widget.Toast.LENGTH_LONG).show();
        });
    }

    private static void start(Activity act, int days, boolean automatic, boolean scheduled, Callback cb) {
        if (automatic && !autoRunning.compareAndSet(false, true)) {
            cb.done(false, L("已有自动归档在进行。", "Auto-archiving is already in progress."), 0);
            return;
        }
        Context ctx = act.getApplicationContext();
        new Thread(() -> {
            boolean success = false;
            long moved = 0;
            String message;
            String stage = L("读取用量日志", "reading the usage log");
            String compatFailure = null;
            File backup = null;
            try {
                File data = GatewayService.dataDir(ctx);
                File active = new File(data, "usage.jsonl");
                // No stop for a successful empty check. A pending journal always requires recovery.
                boolean pending = UsageJournal.pending(data);
                long estimate = pending || !active.exists() ? 0 : estimate(active, days).bytes;
                if (automatic && (act.isFinishing() || act.isDestroyed() || !autoEnabled(ctx)
                        || days != keepDays(ctx) || Prefs.dashboardActive(ctx))) {
                    stage = L("检查自动归档状态", "checking auto-archive settings");
                    throw new IOException("Archive cancelled");
                }
                String period = days == 1 ? "1 day" : days + " days";
                message = L("没有超过 %d 天的旧记录，无需归档。", "No records are older than %2$s. Nothing to archive.", days, period);

                // Read-only format reconnaissance before touching the files. If the kernel's usage file shape
                // (its "t" field, the archive part names) no longer looks like what this App writes, skip.
                if (!pending && active.exists()) {
                    String bad = formatProblem(ctx, data, active);
                    if (bad != null) {
                        compatFailure = bad;
                        throw new IOException("usage archive format looks incompatible: " + bad);
                    }
                }

                boolean kernelOld = false;
                if (pending || estimate > 0) {
                    String kv = Updater.localVersion(ctx);
                    if (kernelTooOldForArchive(kv)) {
                        kernelOld = true;
                        success = true;
                        message = L("当前内核版本 %s 不支持用量归档（需要 0.1.6687 及以上），已跳过。",
                                "Kernel %s does not support usage archiving (0.1.6687+ required); skipped.", kv);
                    }
                }

                if ((pending || estimate > 0) && !kernelOld) {
                    JSONObject beforeUsage = null;
                    if (!pending) {
                        beforeUsage = waitUsageSnapshot(ctx, 12000);
                        if (beforeUsage == null) throw new IOException("cannot read usage totals before archiving");
                        backup = new File(data, ".usage-archive.verify");
                        copyForRollback(active, backup);
                    }
                    if (scheduled && estimate > 0) {
                        String notice = L("自动归档：正在归档超过 %2$d 天的 %1$s 记录，网关可能短暂中断。",
                                "Auto-archiving %1$s of records older than %3$s. The gateway may pause briefly.",
                                CacheCleaner.human(estimate), days, period);
                        act.runOnUiThread(() -> {
                            if (!act.isFinishing() && !act.isDestroyed()) I18n.toast(act, notice, android.widget.Toast.LENGTH_LONG).show();
                        });
                    }
                    stage = L("等待网关停写", "waiting for the gateway to stop writing");
                    long partId = -1;
                    try (GatewayMaintenance lease = GatewayMaintenance.open(ctx, true)) {
                        stage = L("恢复上次归档", "recovering the previous archive");
                        recoverPending(data);
                        if (active.exists()) {
                            stage = L("写入归档分片", "writing the archive part");
                            boolean[] invalidated = {true};
                            UsageJournal.Stats result = UsageJournal.archive(data, System.currentTimeMillis() - days * DAY_MS,
                                    CacheCleaner::parseLineTime, UsageArchive::syncDirectory,
                                    () -> invalidated[0] = invalidateCaches(data, ctx));
                            moved = result.bytes;
                            partId = result.partId;
                            if (moved > 0) {
                                message = L(automatic ? "已自动归档 %1$,d 条记录（%2$s），活跃日志保留 %3$,d 条。统计仍包含归档。"
                                                : "已归档 %1$,d 条记录（%2$s），活跃日志保留 %3$,d 条。统计仍包含归档。",
                                        (automatic ? "Auto-archived " : "Archived ") + (result.moved == 1 ? "1 record" : "%1$,d records")
                                                + " (%2$s). " + (result.kept == 1 ? "1 remains" : "%3$,d remains")
                                                + " in the active log. Statistics still include archived records.",
                                        result.moved, CacheCleaner.human(moved), result.kept);
                                if (!invalidated[0]) message += L(" 部分快照未清空。", " Some cached snapshots could not be cleared.");
                            }
                        }
                        stage = L("恢复网关状态", "restoring the gateway state");
                    }

                    // Ask the kernel itself: /api/usage?period=all must give the same numbers before and after.
                    // If the API errors or the totals changed (e.g. a new kernel no longer reads this layout),
                    // put the original usage.jsonl back before reporting failure.
                    if (!pending && moved > 0 && beforeUsage != null) {
                        JSONObject afterUsage = waitUsageSnapshot(ctx, 20000);
                        if (afterUsage == null || !usageAtLeast(beforeUsage, afterUsage)) {
                            boolean ok = rollbackArchive(ctx, data, partId, backup);
                            moved = 0;
                            compatFailure = L("归档后用量统计与归档前不一致", "usage totals changed after archiving");
                            message = ok
                                    ? L("归档后用量统计与归档前不一致，已回滚，原数据未动。",
                                    "Usage totals did not match after archiving; rolled back, data unchanged.")
                                    : L("归档后用量统计与归档前不一致，回滚失败，请检查存储。",
                                    "Usage totals did not match after archiving; rollback failed — check storage.");
                            throw new IOException("usage totals mismatch after archive");
                        }
                    }
                    if (backup != null) { backup.delete(); backup = null; }
                }
                success = true;
            } catch (Exception e) {
                AppTrace.add("storage", "archive: " + e.getClass().getSimpleName());
                GatewayService.appendLog("[archive] "
                        + (automatic ? "auto" : "manual")
                        + " failed: " + e.getClass().getSimpleName()
                        + " stage=" + stage);
                if (compatFailure != null) {
                    message = L("用量归档格式与当前 App 不兼容，已跳过自动归档：", "Usage archive format is incompatible; auto-archiving skipped: ") + compatFailure;
                    try { sp(ctx).edit().putString(K_COMPAT, compatFailure).apply(); } catch (Throwable ignored) {}
                } else if (UsageJournal.pending(GatewayService.dataDir(ctx))) {
                    message = L("归档提交未完成，已保留事务文件，需恢复后才能继续。",
                            "Archive commit is incomplete. Transaction files were preserved for recovery.");
                } else if (moved > 0) {
                    message = L("记录已归档，网关状态恢复未确认。", "Records were archived. Gateway restoration could not be confirmed.");
                } else {
                    message = L("归档未完成：%s失败。", "Archive failed while %s.", stage);
                }
            } finally {
                if (backup != null && backup.exists()) backup.delete();
                if (automatic) {
                    long now = System.currentTimeMillis();
                    SharedPreferences.Editor ed = sp(ctx).edit().putLong(K_LAST_CHECK, now);
                    if (moved > 0) ed.putLong(K_LAST_AUTO, now);
                    if (autoEnabled(ctx)) {
                        if (success || moved > 0) {
                            ed.putLong(K_AUTO_ANCHOR, now).remove(K_RETRY)
                                    .remove(K_FAIL_DAY).remove(K_FAIL_COUNT).remove(K_COMPAT);
                        } else {
                            // Cap failed attempts at 5 per local day: retry every 30 min up to the 5th,
                            // then wait for the next day (a changed kernel may be worth another probe).
                            String day = failDayKey(now);
                            int n = day.equals(sp(ctx).getString(K_FAIL_DAY, ""))
                                    ? sp(ctx).getInt(K_FAIL_COUNT, 0) + 1 : 1;
                            ed.putString(K_FAIL_DAY, day).putInt(K_FAIL_COUNT, n);
                            ed.putLong(K_RETRY, n < MAX_FAILS_PER_DAY ? now + RETRY_MS : nextDayStart(now));
                        }
                    }
                    ed.apply();
                    autoRunning.set(false);
                }
            }
            final boolean ok = success;
            final long bytes = moved;
            final String text = message;
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) cb.done(ok, text, bytes);
            });
        }, automatic ? "usage-auto-archive" : "usage-manual-archive").start();
    }
}
