package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 缓存清理：把 magpie 攒下来但已经不用的东西删掉。
 *
 * <p>为什么需要：magpie 自己的 cache 目录从不清理，实测在手机上能长到 350 MB+。
 * 里面主要是：
 * <ul>
 *   <li>{@code bun/<旧版本>/} —— Bun 升级后旧版本整个目录留着，每个约 108 MB</li>
 *   <li>{@code update/<hash>/} —— 内核更新包下载完的残留，几十 MB</li>
 *   <li>{@code astrlink-guard/<hash>/} —— 脱敏模型文件，关掉脱敏后仍在</li>
 *   <li>{@code models.json}、{@code plugin-github.json} —— 可重新下载的索引</li>
 * </ul>
 *
 * <p>这些都是**可再生**的：删了 magpie 下次用到会重新下载/重建。
 * 不碰 {@code data/} 下的配置、日志、使用记录。
 *
 * <p>面板分三块：当前占用、可清理项（带大小）、清理按钮。
 */
final class CacheCleaner {

    private static final String TAG = "MagpieCache";
    private static final String PREF = "cache_cleaner";
    private static final String KEY_INTERVAL_DAYS = "interval_days";   // 0=关
    private static final String KEY_LAST_RUN = "last_run";

    private CacheCleaner() {
    }

    // ==================================================================
    // 定时清理
    // ==================================================================

    /** 自动清理间隔（天），0=关。 */
    static int intervalDays(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getInt(KEY_INTERVAL_DAYS, 0);
    }

    static void setIntervalDays(Context ctx, int days) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putInt(KEY_INTERVAL_DAYS, days).apply();
    }

    /** 上次自动清理时间（毫秒），0=从没跑过。 */
    static long lastRun(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong(KEY_LAST_RUN, 0);
    }

    /**
     * 网关起来后调一次：到点了就静默清一轮「可再生」项（索引/残留/旧 Bun），
     * 不动生成的图/视频（可能唯一副本）。清完记时间。
     *
     * @return 实际清理的项数；-1=没到时间或功能关着
     */
    static int autoCleanIfDue(Context ctx) {
        int days = intervalDays(ctx);
        if (days <= 0) {
            return -1;
        }
        long last = lastRun(ctx);
        long now = System.currentTimeMillis();
        if (last != 0 && now - last < days * 86_400_000L) {
            return -1;
        }
        List<Target> ts = targets(ctx, -1);
        // 双保险：bun 当前版本读不到时，绝不自动删任何 bun 目录。
        String bunCurrent = readBunCurrent(new File(cacheRoot(ctx), "bun"));
        int n = 0;
        long freed = 0;
        for (Target t : ts) {
            // 只清标记为 autoClean 的可再生项：绝不动 usage/脱敏历史、
            // 生成图/视频、识图缓存、脱敏模型、图标缓存、安装包缓存。
            if (t.kind != 0 || !t.autoClean) {
                continue;
            }
            if (t.label.startsWith("旧版 Bun") && bunCurrent.isEmpty()) {
                continue;
            }
            long sz = sizeOf(t.path);
            delete(t.path);
            if (!t.path.exists()) {
                freed += sz;
                n++;
            }
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_RUN, now).apply();
        android.util.Log.i(TAG, "定时清理: " + n + " 项, 释放 " + human(freed));
        return n;
    }

    // ==================================================================
    // 清什么
    // ==================================================================

    /** 一个可清理的目标。 */
    static final class Target {
        final String label;
        final String note;
        final File path;
        final boolean dir;
        /** 0=直接删除可再生项；1=用量流水按天裁剪；2=脱敏日文件按天清理。 */
        final int kind;
        final int keepDays;
        /** 是否属于「自动清理」范围。 */
        final boolean autoClean;
        long size = -1;
        /** 勾选状态：只有 autoClean 项默认勾选，手动项默认不勾，防误删。 */
        boolean selected;

        Target(String label, String note, File path, boolean dir, boolean autoClean) {
            this(label, note, path, dir, 0, 0, autoClean);
        }

        Target(String label, String note, File path, boolean dir, int kind, int keepDays, boolean autoClean) {
            this.label = label;
            this.note = note;
            this.path = path;
            this.dir = dir;
            this.kind = kind;
            this.keepDays = keepDays;
            this.autoClean = autoClean;
            this.selected = autoClean;
        }
    }

    /** magpie 的 cache 根：filesDir/magpie/data/cache。 */
    private static File cacheRoot(Context ctx) {
        return new File(GatewayService.dataDir(ctx), "cache");
    }

    /**
     * 列出所有可清理项。每次都重新扫，因为 Bun 版本号会变。
     */
    static List<Target> targets(Context ctx, int keepDays) {
        File root = cacheRoot(ctx);
        List<Target> out = new ArrayList<>();

        // 1. 旧版 Bun 运行库（自动）
        File bunRoot = new File(root, "bun");
        String current = readBunCurrent(bunRoot);
        File[] buns = bunRoot.listFiles();
        if (buns != null && !current.isEmpty()) {
            for (File d : buns) {
                if (!d.isDirectory()) {
                    continue;
                }
                if (d.getName().equals(current) || d.getName().equals("install-cache")) {
                    continue;
                }
                out.add(new Target("旧版 Bun 运行库",
                        "bun/" + d.getName() + " · 升级后留下的旧运行库，当前用的是 v" + current + "（自动清理包含）",
                        d, true, true));
            }
        }

        // 2. 更新下载残留（自动）
        File update = new File(root, "update");
        File[] ups = update.listFiles();
        if (ups != null) {
            for (File d : ups) {
                out.add(new Target("更新下载残留",
                        "cache/update/" + d.getName() + " · 内核更新下载后留下的临时文件（自动清理包含）",
                        d, true, true));
            }
        }

        // 3. 脱敏离线模型：只有脱敏总闸关闭时才列出，且绝不放进自动清理。
        //    以前不管开没开脱敏都默认勾选，会删掉正在使用的脱敏模型。
        if (!Prefs.maskMaster(ctx)) {
            File guard = new File(root, "astrlink-guard");
            File[] gs = guard.listFiles();
            if (gs != null) {
                for (File d : gs) {
                    if (d.getName().startsWith("found-")) {
                        continue;
                    }
                    String shortId = d.getName().substring(0, Math.min(6, d.getName().length()));
                    out.add(new Target("脱敏离线模型（" + shortId + "）",
                            "当前脱敏已关闭；再开脱敏会在设置里重新下载（手动项，不参与自动清理）",
                            d, d.isDirectory(), false));
                }
            }
        }

        // 4. 可重建的索引/缓存文件（自动）
        String[][] files = {
                {"models.json", "模型目录缓存", "models.json · 模型列表索引，下次用到时自动重新下载（自动清理包含）"},
                {"plugin-github.json", "插件 GitHub 索引", "plugin-github.json · 打开插件市场时重新拉取（自动清理包含）"},
                {"plugin-npm.json", "插件 npm 索引", "plugin-npm.json · 打开插件市场时重新拉取（自动清理包含）"},
                {"labs.json", "实验室数据缓存", "labs.json · 下次使用时自动重新下载（自动清理包含）"},
                {"page-v1.json", "用量页快照", "page-v1.json · 下次打开用量页时自动重建（自动清理包含）"},
                {"log-v1.bin", "用量日志索引", "log-v1.bin · 从请求记录重建，下次打开用量页可能慢几秒（自动清理包含）"},
        };
        for (String[] f : files) {
            File p = new File(root, f[0]);
            if (p.exists() && p.isFile()) {
                out.add(new Target(f[1], f[2], p, false, true));
            }
        }

        // 5. Bun 安装包缓存（手动）：install-cache 常有好几十 MB，但不是运行库本体
        File bunInstallCache = new File(bunRoot, "install-cache");
        if (bunInstallCache.isDirectory() && sizeOf(bunInstallCache) > 1024 * 1024) {
            out.add(new Target("Bun 安装包缓存",
                    "bun/install-cache · 安装/更新运行库时的下载缓存，删后重装会重新下载（不参与自动清理）",
                    bunInstallCache, true, false));
        }

        // 生成的图片/视频可能是唯一副本，不属于可重建缓存，绝不列入普通删除清单。
        // 用户作品请到文件管理器自行导出或处理。

        // 6. 插件工作目录（手动）
        File pw = new File(root.getParentFile(), "plugin-work");
        if (pw.isDirectory()) {
            long sz = sizeOf(pw);
            if (sz > 1024 * 1024) {
                out.add(new Target("插件临时工作目录",
                        "插件运行时留下的临时工作区，超过 1MB 才列出（不参与自动清理）", pw, true, false));
            }
        }

        // 8. 图标缓存（手动，不进自动清理）
        File icons = new File(root.getParentFile(), "icons");
        if (icons.isDirectory()) {
            long sz = sizeOf(icons);
            if (sz > 5 * 1024 * 1024) {
                out.add(new Target("供应商图标缓存",
                        "icons · 清了下次进账号页会重新拉图标（不参与自动清理）", icons, true, false));
            }
        }

        // 9. 识图缓存（手动）
        File vc = new File(root.getParentFile(), "vision-cache.jsonl");
        if (vc.isFile()) {
            long sz = vc.length();
            if (sz > 1024 * 1024) {
                out.add(new Target("图片识别结果缓存",
                        "vision-cache.jsonl · 清了下次识图会重新算（不参与自动清理）", vc, false, false));
            }
        }

        // 历史记录（用量/脱敏）不再混进缓存 targets：由 StorageActivity 独立卡片处理。
        return out;
    }

    /** 计算「用量 + 脱敏」历史总大小、保留 keepDays 天后可清理的大小。只读不写。 */
    static long[] historySizes(Context ctx, int keepDays) {
        long total = 0;
        long clean = 0;
        File usageFile = new File(GatewayService.dataDir(ctx), "usage.jsonl");
        if (usageFile.isFile()) {
            long sz = usageFile.length();
            total += sz;
            if (keepDays > 0) {
                Target t = new Target("用量记录", "", usageFile, false, 1, keepDays, false);
                clean += Math.max(0, cleanableSize(t));
            }
        }
        File maskingDir = new File(GatewayService.dataDir(ctx), "masking");
        if (maskingDir.isDirectory()) {
            File[] fs = maskingDir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.isFile() && f.getName().matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")) {
                        total += f.length();
                    }
                }
            }
            if (keepDays > 0) {
                Target t = new Target("脱敏记录", "", maskingDir, true, 2, keepDays, false);
                clean += Math.max(0, cleanableSize(t));
            }
        }
        return new long[]{total, clean};
    }

    /**
     * 历史记录清理目标（kind 1/2）。useUsage / useMask 分别控制是否包含用量 / 脱敏。
     *
     * <p>这里只构造目标、不预扫大小：调用方在界面线程调用，不能再全读 usage.jsonl。
     * 真正清理时 cleanUsage/cleanMasking 自己流式处理；预计大小已在后台扫描里算好。
     */
    static List<Target> historyTargets(Context ctx, int keepDays, boolean useUsage, boolean useMask) {
        List<Target> out = new ArrayList<>();
        // keepDays == 0 表示「不按时间，全部清理」（仅 StorageActivity 的直接清理按钮使用）
        if (keepDays < 0) {
            return out;
        }
        if (useUsage) {
            File usageFile = new File(GatewayService.dataDir(ctx), "usage.jsonl");
            if (usageFile.isFile()) {
                out.add(new Target("用量记录", "", usageFile, false, 1, keepDays, false));
            }
        }
        if (useMask) {
            File maskingDir = new File(GatewayService.dataDir(ctx), "masking");
            if (maskingDir.isDirectory()) {
                out.add(new Target("脱敏记录", "", maskingDir, true, 2, keepDays, false));
            }
        }
        return out;
    }

    /** 单独统计某一种历史记录（kind 1=用量 / 2=脱敏）的总大小与按 keepDays 可清理大小。 */
    static long[] historySizeForKind(Context ctx, int kind, int keepDays) {
        long total = 0, clean = 0;
        try {
            File dataDir = GatewayService.dataDir(ctx);
            if (kind == 1) {
                File f = new File(dataDir, "usage.jsonl");
                if (f.isFile()) {
                    total = f.length();
                    if (keepDays > 0) {
                        clean = cleanableSize(new Target("用量记录", "", f, false, 1, keepDays, false));
                    }
                }
            } else {
                File dir = new File(dataDir, "masking");
                File[] fs = dir.isDirectory() ? dir.listFiles() : null;
                if (fs != null) {
                    for (File f : fs) {
                        if (f.isFile() && f.getName().matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")) {
                            total += f.length();
                        }
                    }
                }
                if (keepDays > 0) {
                    clean = cleanableSize(new Target("脱敏记录", "", dir, true, 2, keepDays, false));
                }
            }
        } catch (Throwable ignored) {
        }
        return new long[]{total, clean};
    }

    interface CleanCallback {
        void done(String summary);
    }

    static void runCleanAsync(final Activity act, final List<Target> picked, final CleanCallback cb) {
        runCleanAsync(act, picked, true, cb);
    }

    /** 上次备份实际写入的目录（供完成提示告诉用户具体位置）。 */
    static volatile String lastBackupDir = "";

    /**
     * 统一的后台清理执行器。
     *
     * @param backup true = 先备份（备份失败绝不删原数据）；false = 不备份直接清理（永久删除）。
     */
    static void runCleanAsync(final Activity act, final List<Target> picked, final boolean backup,
                              final CleanCallback cb) {
        boolean hasUsage = false;
        for (Target t : picked) if (t.kind == 1) { hasUsage = true; break; }
        final boolean fk1 = hasUsage;
        new Thread(() -> {
            long freed = 0;
            int m = 0;
            boolean backupFailed = false;
            boolean aborted = false;
            GatewayMaintenance lease = null;
            try {
                if (fk1) lease = GatewayMaintenance.open(act, true);
                for (Target t : picked) {
                    if (t.kind == 0) {
                        long sz = sizeOf(t.path);
                        delete(t.path);
                        if (!t.path.exists()) { freed += sz; m++; }
                    } else if (t.kind == 1) {
                        long[] r = cleanUsage(act, t.keepDays, backup);
                        freed += r[0];
                        if (r[1] == 1) m++;
                        if (r[1] == 0) backupFailed = true;
                    } else if (t.kind == 2) {
                        long[] r = cleanMasking(act, t.keepDays, backup);
                        freed += r[0];
                        if (r[1] == 1) m++;
                        if (r[1] == 0) backupFailed = true;
                    }
                }
                if (fk1) {
                    UsageArchive.invalidateCaches(GatewayService.dataDir(act), act);
                }
            } catch (java.io.IOException e) {
                aborted = true;
            } finally {
                if (lease != null) lease.close();
            }
            StringBuilder sb = new StringBuilder();
            if (aborted) {
                sb.append(I18n.alt("清理未执行：网关没有安全停止，原文件未改动。",
                        "Cleanup not started: the gateway could not be stopped safely."));
            } else if (m == 0 && freed == 0) {
                sb.append(backupFailed ? "备份失败，未删除任何原记录" : "没有可清理的旧记录（0 B）");
            } else {
                sb.append("已清理 ").append(m).append(" 项，释放 ").append(human(freed));
            }
            if (backupFailed && m > 0) sb.append("（部分项备份失败已保留原文件）");
            if (backup && freed > 0 && lastBackupDir.length() > 0) sb.append("\n备份位置：").append(lastBackupDir);
            if (fk1 && !aborted) sb.append("；网关已重启");
            final String msg = sb.toString();
            act.runOnUiThread(() -> {
                if (!act.isFinishing()) {
                    I18n.toast(act, msg, android.widget.Toast.LENGTH_LONG).show();
                    if (cb != null) cb.done(msg);
                }
            });
        }, "magpie-clean-run").start();
    }

    /** 从 bun/state.json 读当前版本，读不到返回 ""。 */
    private static String readBunCurrent(File bunRoot) {
        File st = new File(bunRoot, "state.json");
        if (!st.isFile()) {
            return "";
        }
        try {
            String s = readAll(st);
            int i = s.indexOf("\"current\"");
            if (i < 0) {
                return "";
            }
            int q1 = s.indexOf('"', s.indexOf(':', i));
            if (q1 < 0) {
                return "";
            }
            int q2 = s.indexOf('"', q1 + 1);
            if (q2 < 0) {
                return "";
            }
            return s.substring(q1 + 1, q2);
        } catch (Exception e) {
            return "";
        }
    }

    private static String readAll(File f) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) {
                bos.write(b, 0, n);
            }
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 递归算目录大小。 */
    static long sizeOf(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        if (f.isFile()) {
            return f.length();
        }
        long total = 0;
        File[] kids = f.listFiles();
        if (kids == null) {
            return 0;
        }
        for (File k : kids) {
            total += sizeOf(k);
        }
        return total;
    }

    /** 是不是符号链接。Java 的 isDirectory() 会跟随链接，递归删除前必须单独判。 */
    private static boolean isSymlink(File f) {
        try {
            android.system.StructStat st = android.system.Os.lstat(f.getAbsolutePath());
            return st != null && android.system.OsConstants.S_ISLNK(st.st_mode);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 删除一个节点。
     *
     * <p><b>最后一道闸</b>：受保护的关键配置（providers.json / logins.json /
     * plugin-auth.json / settings.json 等）在这里被硬拦下 —— 调用方即使漏了
     * {@link #isProtected} 判断也删不掉，防止「误传一个目录把用户配置全删光」。
     */
    static void delete(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        // 拿不到 Context 时一律不删：isProtected 在 ctx 为 null 时会因异常返回
        // false（等于「不受保护」），那就成了闸门失效。清理任务都在 App 初始化
        // 之后才跑，正常情况不会走到这里。
        Context app = App.context();
        if (app == null) {
            AppTrace.add("clean", "skip (no context) " + f.getName());
            return;
        }
        if (isProtected(app, f)) {
            AppTrace.add("clean", "skip protected " + f.getName());
            return;
        }
        if (isSymlink(f)) {
            // 只删链接本身，绝不跟进目标
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    delete(k);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    static String human(long bytes) {
        boolean ru = I18n.isRussian();
        if (bytes < 1024) {
            return bytes + (ru ? " Б" : " B");
        }
        double v = bytes;
        String[] u = ru ? new String[]{"КБ", "МБ", "ГБ"} : new String[]{"KB", "MB", "GB"};
        int i = -1;
        do {
            v /= 1024;
            i++;
        } while (v >= 1024 && i < u.length - 1);
        return I18n.format(ru ? java.util.Locale.GERMANY : java.util.Locale.US, "%.1f %s", v, u[i]);
    }

    // ==================================================================
    // 面板
    // ==================================================================

    /** 兼容旧入口：统一跳转到整页「存储与缓存」，不再弹小窗。 */
    static void show(final Activity act, final Ui ui) {
        StorageActivity.open(act);
    }

    static void showLegacyDialog(final Activity act, final Ui ui) {
        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = ui.dp(18);
        root.setPadding(pad, ui.dp(8), pad, pad);
        scroll.addView(root, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // ---- 标题 ----
        root.addView(ui.text("存储分析", Ui.SP_SUBTITLE, M3.ON_SURFACE, true));
        final TextView overview = ui.text("正在统计…", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        overview.setPadding(0, ui.dp(8), 0, ui.dp(2));
        root.addView(overview);
        final int[] keepDays = {7};
        final Runnable[] loadRef = new Runnable[1];
        final Runnable[] reloadStorageRef = new Runnable[1];

        root.addView(ui.banner(R.drawable.ic_trash_2,
                "magpie 的缓存从不自动清理，实测能长到 350 MB 以上。"
                        + "下面这些都可以安全删掉——都是能重新下载或重建的东西，"
                        + "不会动你的配置、日志、使用记录。"));

        // ---- 一、当前占用 ----
        root.addView(ui.groupTitle(R.drawable.ic_chart_column, "当前占用"));
        final LinearLayout statusBox = ui.column();
        statusBox.setLayoutParams(ui.matchWrap(4));
        root.addView(statusBox);

        TextView refresh = ui.pill("重新扫描", M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        refresh.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        refresh.setLayoutParams(ui.matchWrap(8));
        root.addView(refresh);

        // ---- 保留最近（按时间清理用）----
        root.addView(ui.groupTitle(R.drawable.ic_clock, "保留最近"));
        final int[] keepVals = {1, 3, 7, 30, 0};
        final String[] keepLabels = {"1 天", "3 天", "7 天", "30 天", "全部"};
        final List<TextView> keepBtns = new ArrayList<>();
        final Runnable[] paintKeep = new Runnable[1];
        paintKeep[0] = () -> {
            for (int i = 0; i < keepBtns.size(); i++) {
                boolean on = keepVals[i] == keepDays[0];
                TextView b = keepBtns.get(i);
                b.setTextColor(ui.col(on ? M3.ON_PRIMARY : M3.ON_SURFACE_VARIANT));
                b.setBackground(on ? ui.round(ui.col(M3.PRIMARY), 999)
                        : ui.roundStroke(android.graphics.Color.TRANSPARENT, 999,
                        ui.col(M3.OUTLINE), 1f));
            }
        };
        LinearLayout keepRow = ui.row();
        for (int i = 0; i < keepVals.length; i++) {
            final int v = keepVals[i];
            TextView b = ui.text(keepLabels[i], Ui.SP_BODY, M3.ON_SURFACE_VARIANT, true);
            b.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
            b.setOnClickListener(x -> {
                keepDays[0] = v;
                paintKeep[0].run();
                if (loadRef[0] != null) {
                    loadRef[0].run();
                }
            });
            LinearLayout.LayoutParams lp = ui.wrap();
            lp.rightMargin = ui.dp(8);
            keepRow.addView(b, lp);
            keepBtns.add(b);
        }
        paintKeep[0].run();
        root.addView(keepRow, ui.matchWrap(10));
        TextView keepHint = ui.text("用量/脱敏记录只保留最近所选天数，更早的移入 Download 备份；「全部」则不清这两类。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        keepHint.setLineSpacing(ui.dp(2), 1f);
        keepHint.setLayoutParams(ui.matchWrap(8));
        root.addView(keepHint);

        // ---- 二、可清理项 ----
        root.addView(ui.groupTitle(R.drawable.ic_trash_2, "可清理项"));
        final LinearLayout listBox = ui.column();
        listBox.setLayoutParams(ui.matchWrap(4));
        root.addView(listBox);

        // ---- 存储分析（目录树）----
        root.addView(ui.groupTitle(R.drawable.ic_folder_open, "存储分析"));
        final LinearLayout storageBox = ui.column();
        storageBox.setLayoutParams(ui.matchWrap(4));
        root.addView(storageBox);
        final java.util.Map<String, Long> sizeCache = new java.util.HashMap<>();
        final java.util.List<SNode>[] treeRef = new java.util.List[1];
        final TextView[] delBtnRef = new TextView[1];
        final Runnable[] renderStorage = new Runnable[1];
        renderStorage[0] = () -> {
            storageBox.removeAllViews();
            if (treeRef[0] == null) {
                storageBox.addView(ui.text("扫描中…", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false));
                return;
            }
            renderStorageRows(act, ui, storageBox, treeRef[0], 0, renderStorage[0]);
            java.util.List<SNode> sel = new java.util.ArrayList<>();
            boolean[] bak = {false};
            collectSelected(treeRef[0], sel, false, bak);
            long total = 0;
            for (SNode n : sel) {
                total += n.size;
            }
            if (delBtnRef[0] != null) {
                delBtnRef[0].setText(I18n.t("删除选中（" + sel.size() + " 项，共 " + human(total) + "）"));
            }
        };
        final Runnable[] reloadStorage = new Runnable[1];
        reloadStorage[0] = () -> {
            storageBox.removeAllViews();
            storageBox.addView(ui.text("扫描中…", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false));
            new Thread(() -> {
                java.util.List<SNode> t = buildStorageTree(act, sizeCache);
                long dataS = 0, cacheS = 0;
                if (t.size() >= 3) {
                    dataS = t.get(0).size + t.get(1).size;
                    cacheS = t.get(2).size;
                }
                final long fd = dataS;
                final long fc = cacheS;
                final java.util.List<SNode> ft = t;
                act.runOnUiThread(() -> {
                    treeRef[0] = ft;
                    overview.setText(I18n.t("总占用 " + human(fd + fc) + "    缓存 " + human(fc)
                            + " · 数据 " + human(fd)));
                    renderStorage[0].run();
                });
            }, "magpie-storage-scan").start();
        };
        TextView delBtn = ui.pill("删除选中（0 项，共 0 B）", M3.PRIMARY, M3.ON_PRIMARY);
        delBtn.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        delBtn.setLayoutParams(ui.matchWrap(10));
        delBtnRef[0] = delBtn;
        root.addView(delBtn);
        delBtn.setOnClickListener(v -> {
            java.util.List<SNode> sel = new java.util.ArrayList<>();
            boolean[] bak = {false};
            collectSelected(treeRef[0], sel, false, bak);
            if (sel.isEmpty()) {
                I18n.toast(act, "先勾选要删除的项",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            long total = 0;
            for (SNode n : sel) {
                total += n.size;
            }
            String msg = "将删除 " + sel.size() + " 项，共 " + human(total)
                    + "，不可恢复（账号配置不在其中）。"
                    + (bak[0] ? "\n\n含 magpie.bak：删了就少一个内核回滚点。" : "");
            AlertDialog dd = new AlertDialog.Builder(act)
                    .setTitle(I18n.t("删除选中"))
                    .setMessage(I18n.t(msg))
                    .setNegativeButton(I18n.t("取消"), null)
                    .setPositiveButton(I18n.t("删除"), (d, w) -> new Thread(() -> {
                        long freed = 0;
                        int n = 0;
                        for (SNode node : sel) {
                            freed += deleteNode(node.file);
                            n++;
                        }
                        final long ff = freed;
                        final int fn = n;
                        act.runOnUiThread(() -> {
                            I18n.toast(act,
                                    "已删除 " + fn + " 项，释放 " + human(ff),
                                    android.widget.Toast.LENGTH_LONG).show();
                            sizeCache.clear();
                            reloadStorage[0].run();
                        });
                    }, "magpie-storage-del").start())
                    .create();
            styleDialog(act, ui, dd);
            dd.show();
        });
        reloadStorageRef[0] = reloadStorage[0];
        reloadStorage[0].run();

        // ---- 定时清理 ----
        root.addView(ui.groupTitle(R.drawable.ic_clock, "定时清理"));
        final android.widget.TextView autoHint = ui.text("", Ui.SP_CAPTION,
                M3.ON_SURFACE_VARIANT, false);
        autoHint.setLineSpacing(ui.dp(2), 1f);
        autoHint.setLayoutParams(ui.matchWrap(6));
        root.addView(autoHint);

        Runnable updateAutoHint = () -> {
            int days = intervalDays(act);
            if (days <= 0) {
                autoHint.setText(I18n.t("当前：关闭。开启后每隔设定天数自动清一轮可再生项"
                        + "（索引/残留/旧 Bun），不碰生成的图和识图缓存。"));
            } else {
                long last = lastRun(act);
                String lastS = last == 0 ? "还没跑过"
                        : new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                                .format(new java.util.Date(last));
                autoHint.setText(I18n.t("当前：每 " + days + " 天自动清一轮（上次 " + lastS + "）。"));
            }
        };
        updateAutoHint.run();

        LinearLayout autoRow = ui.row();
        final Toggle autoSw = ui.toggle(false);
        autoSw.setText(I18n.t("开启定时清理"));
        autoSw.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        autoSw.setTextColor(ui.col(M3.ON_SURFACE));
        autoSw.setChecked(intervalDays(act) > 0);
        autoRow.addView(autoSw, ui.weight(1));

        final android.widget.TextView daysBtn = ui.pill(
                intervalDays(act) > 0 ? intervalDays(act) + " 天" : "间隔",
                M3.SURFACE_CONTAINER_HIGH, M3.ON_SURFACE);
        daysBtn.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        daysBtn.setOnClickListener(v -> {
            final android.widget.EditText input = new android.widget.EditText(act);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setHint(I18n.t("天数（1-90）"));
            input.setText(String.valueOf(Math.max(1, intervalDays(act))));
            input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13f));
            AlertDialog dd = new AlertDialog.Builder(act)
                    .setTitle(I18n.t("自动清理间隔（天）"))
                    .setView(input)
                    .setPositiveButton(I18n.t("保存"), (d, w) -> {
                        try {
                            int days = Integer.parseInt(input.getText().toString().trim());
                            days = Math.max(1, Math.min(90, days));
                            setIntervalDays(act, days);
                            autoSw.setChecked(true);
                            updateAutoHint.run();
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton(I18n.t("取消"), null)
                    .create();
            styleDialog(act, ui, dd);
            dd.show();
        });
        autoRow.addView(daysBtn);
        root.addView(autoRow);
        autoSw.setOnCheckedChangeListener((b, checked) -> {
            setIntervalDays(act, checked ? 7 : 0);
            daysBtn.setText(I18n.t(checked ? "7 天" : "间隔"));
            updateAutoHint.run();
        });

        // ---- 三、清理（勾选式）----
        root.addView(ui.groupTitle(R.drawable.ic_check, "清理"));
        TextView hint = ui.text("打勾选择要清的项，取消勾选的会保留。"
                + "清理过程中界面会卡一下，属正常。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        hint.setLineSpacing(ui.dp(2), 1f);
        hint.setLayoutParams(ui.matchWrap(4));
        root.addView(hint);

        final TextView clean = ui.pill("清理勾选项", M3.PRIMARY_CONTAINER, M3.ON_PRIMARY_CONTAINER);
        clean.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8));
        clean.setLayoutParams(ui.matchWrap(10));
        root.addView(clean);

        Ui.capScrollHeight(act, scroll, 0.60f);
        AlertDialog dlg = new AlertDialog.Builder(act)
                .setView(scroll)
                .setPositiveButton(I18n.t("关闭"), null)
                .create();
        styleDialog(act, ui, dlg);
        dlg.show();

        // ---- 行为 ----
        final List<Target> liveTargets = new ArrayList<>();
        loadRef[0] = () -> {
            statusBox.removeAllViews();
            listBox.removeAllViews();
            statusBox.addView(ui.text("正在扫描…", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false));

            new Thread(() -> {
                File cacheDir = cacheRoot(act);
                long total = sizeOf(cacheDir);
                List<Target> ts = targets(act, keepDays[0]);
                long junk = 0;
                for (Target t : ts) {
                    t.size = (t.kind == 0) ? sizeOf(t.path) : cleanableSize(t);
                    junk += t.size;
                }
                Collections.sort(ts, (a, b) -> Long.compare(b.size, a.size));
                synchronized (liveTargets) {
                    liveTargets.clear();
                    liveTargets.addAll(ts);
                }

                final long fTotal = total;
                final long fJunk = junk;
                final List<Target> fTs = ts;
                act.runOnUiThread(() -> {
                    statusBox.removeAllViews();
                    statusBox.addView(row(act, ui, "缓存目录总计", human(fTotal)));
                    statusBox.addView(row(act, ui, "可清理", human(fJunk)));
                    statusBox.addView(row(act, ui, "清理后剩余", human(Math.max(0, fTotal - fJunk))));

                    listBox.removeAllViews();
                    if (fTs.isEmpty()) {
                        listBox.addView(ui.text("没有可清理的东西。", Ui.SP_CAPTION,
                                M3.ON_SURFACE_VARIANT, false));
                        clean.setEnabled(false);
                        return;
                    }
                    clean.setEnabled(true);
                    for (Target t : fTs) {
                        listBox.addView(checkableItem(act, ui, t));
                    }
                });
            }, "magpie-cache-scan").start();
        };

        refresh.setOnClickListener(v -> { loadRef[0].run(); if (reloadStorageRef[0] != null) reloadStorageRef[0].run(); });
        loadRef[0].run();

        clean.setOnClickListener(v -> {
            List<Target> picked = new ArrayList<>();
            synchronized (liveTargets) {
                for (Target t : liveTargets) {
                    if (t.selected && t.size >= 0) {
                        picked.add(t);
                    }
                }
            }
            if (picked.isEmpty()) {
                I18n.toast(act, "先勾选要清理的项",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            confirmClean(act, ui, dlg, loadRef[0], picked);
        });
    }

    private static void confirmClean(final Activity act, final Ui ui,
                                     final AlertDialog parent, final Runnable after,
                                     final List<Target> picked) {
        long willFree = 0;
        boolean hasKind1 = false;
        boolean hasTime = false;
        int timeDays = 0;
        for (Target t : picked) {
            willFree += t.size;
            if (t.kind == 1) {
                hasKind1 = true;
            }
            if (t.kind != 0) {
                hasTime = true;
                timeDays = Math.max(timeDays, t.keepDays);
            }
        }
        final boolean fk1 = hasKind1;
        final int ftimeDays = timeDays;
        StringBuilder msg = new StringBuilder();
        msg.append("清掉勾选的 ").append(picked.size()).append(" 项（约 ")
                .append(human(willFree)).append("）？\n\n");
        if (hasTime) {
            msg.append("用量/脱敏记录只保留最近 ").append(ftimeDays)
                    .append(" 天，更早的移入 Download 备份；清理用量会重启网关。\n\n");
        } else {
            msg.append("这些都是可再生数据。配置、日志、使用记录不受影响。\n\n");
        }
        msg.append("确认清理？");

        AlertDialog c = new AlertDialog.Builder(act)
                .setTitle(I18n.t("清理缓存"))
                .setMessage(I18n.t(msg.toString()))
                .setNegativeButton(I18n.t("取消"), null)
                .setPositiveButton(I18n.t("清理"), (d, w) -> {
                    new Thread(() -> {
                        long freed = 0;
                        int m = 0;
                        boolean backupFailed = false;
                        boolean gwNotExited = false;
                        // 需要动 usage.jsonl：先停网关并等进程退出（最多约 8s）
                        if (fk1) {
                            try {
                                GatewayService.stop(act);
                                // stop() 会把 process 置 null（isAlive 立刻 false），改用探测端口是否停止监听
                                String host = Prefs.browserHost(act);
                                int port = GatewayService.gatewayPort(act);
                                boolean exited = false;
                                for (int i = 0; i < 40; i++) {
                                    if (!GatewayService.portOpen(host, port)) {
                                        exited = true;
                                        break;
                                    }
                                    try {
                                        Thread.sleep(200);
                                    } catch (InterruptedException ignored) {
                                    }
                                }
                                if (!exited) {
                                    gwNotExited = true;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        for (Target t : picked) {
                            if (t.kind == 0) {
                                long sz = sizeOf(t.path);
                                delete(t.path);
                                if (!t.path.exists()) {
                                    freed += sz;
                                    m++;
                                }
                            } else if (t.kind == 1) {
                                long[] r = cleanUsage(act, t.keepDays, true);
                                freed += r[0];
                                m++;
                                if (r[1] == 0) {
                                    backupFailed = true;
                                }
                            } else if (t.kind == 2) {
                                long[] r = cleanMasking(act, t.keepDays, true);
                                freed += r[0];
                                m++;
                                if (r[1] == 0) {
                                    backupFailed = true;
                                }
                            }
                        }
                        if (fk1) {
                            try {
                                File root = cacheRoot(act);
                                delete(new File(root, "log-v1.bin"));
                                delete(new File(root, "page-v1.json"));
                            } catch (Throwable ignored) {
                            }
                            try {
                                delete(new File(act.getCacheDir(), "page-cache"));
                                delete(new File(act.getCacheDir(), "usage-cache"));
                            } catch (Throwable ignored) {
                            }
                            try {
                                GatewayService.restart(act);
                            } catch (Throwable ignored) {
                            }
                        }
                        final long fFreed = freed;
                        final int fN = m;
                        final boolean fBackupFailed = backupFailed;
                        final boolean fHasKind1 = fk1;
                        final boolean fGwNotExited = gwNotExited;
                        act.runOnUiThread(() -> {
                            String s = "已清理 " + fN + " 项，释放 " + human(fFreed);
                            if (fBackupFailed) {
                                s += "（备份失败，部分旧记录可能未备份）";
                            }
                            if (fHasKind1) {
                                s += "；已重启网关";
                            }
                            if (fGwNotExited) {
                                s += "（网关可能未完全退出）";
                            }
                            I18n.toast(act, s,
                                    android.widget.Toast.LENGTH_LONG).show();
                            if (after != null) {
                                after.run();
                            }
                        });
                    }, "magpie-cache-clean").start();
                })
                .create();
        styleDialog(act, ui, c);
        c.show();
    }

    /** 一个可清理项（带勾选框）：勾选状态写回 target.selected。 */
    private static LinearLayout checkableItem(Activity act, Ui ui, Target t) {
        LinearLayout box = item(act, ui, t.label, t.note + " · " + human(t.size));
        android.widget.CheckBox cb = new android.widget.CheckBox(act);
        cb.setChecked(t.selected);
        cb.setOnCheckedChangeListener((b, checked) -> t.selected = checked);
        // 整卡可点切换勾选
        box.setOnClickListener(v -> cb.toggle());
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setLayoutParams(ui.matchWrap(6));
        cb.setLayoutParams(new LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(cb);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        box.setLayoutParams(clp);
        wrap.addView(box);
        return wrap;
    }

    // ==================================================================
    // 小部件
    // ==================================================================

    private static TextView sectionTitle(Activity act, Ui ui, String s) {
        TextView t = ui.text(s, Ui.SP_BODY, M3.PRIMARY, true);
        t.setLayoutParams(ui.matchWrap(14));
        return t;
    }

    /** 一行「标签 —— 值」。 */
    private static LinearLayout row(Activity act, Ui ui, String label, String value) {
        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setLayoutParams(ui.matchWrap(4));

        TextView l = ui.text(label, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        r.addView(l, lp);

        TextView v = ui.text(value, Ui.SP_BODY, M3.ON_SURFACE, true);
        r.addView(v);
        return r;
    }

    /** 一个可清理项：标题 + 说明。 */
    private static LinearLayout item(Activity act, Ui ui, String title, String sub) {
        LinearLayout box = ui.column();
        box.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER), 12,
                ui.col(M3.OUTLINE_VARIANT), 1));
        int p = ui.dp(10);
        box.setPadding(p, p, p, p);
        box.setLayoutParams(ui.matchWrap(6));

        box.addView(ui.text(title, Ui.SP_BODY, M3.ON_SURFACE, true));
        TextView s = ui.text(sub, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        s.setPadding(0, ui.dp(2), 0, 0);
        box.addView(s);
        return box;
    }

    // ---- 按时间清理的辅助 ----

    /** kind 1/2 的「将清理掉的字节数」。kind 1 流式扫描，不把整个 usage.jsonl 读进内存。 */
    static long cleanableSize(Target t) {
        try {
            long cutoff = System.currentTimeMillis() - (long) t.keepDays * 86_400_000L;
            if (t.kind == 1) {
                if (!t.path.isFile()) {
                    return 0;
                }
                return UsageJournal.estimate(t.path, cutoff, CacheCleaner::parseLineTime).bytes;
            } else if (t.kind == 2) {
                File[] fs = t.path.listFiles();
                if (fs == null) {
                    return 0;
                }
                long sum = 0;
                for (File f : fs) {
                    String n = f.getName();
                    if (!n.matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")) {
                        continue;
                    }
                    long day = parseDay(n);
                    if (day > 0 && day < cutoff) {
                        sum += f.length();
                    }
                }
                return sum;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** 备份根目录候选：优先公共 Download/magpie-backup，写不了退回 App 专属外部目录，再不行退回私有 files 目录。 */
    private static File resolveBackupDir(Context ctx) {
        File[] cands = {
                new File("/sdcard/Download/magpie-backup"),
                ctx.getExternalFilesDir("Download") != null
                        ? new File(ctx.getExternalFilesDir("Download"), "magpie-backup") : null,
                new File(ctx.getFilesDir(), "magpie-backup")
        };
        for (File d : cands) {
            if (d == null) continue;
            try {
                if (!d.isDirectory() && !d.mkdirs()) continue;
                File probe = new File(d, ".wprobe");
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(probe)) {
                    o.write(1);
                }
                //noinspection ResultOfMethodCallIgnored
                probe.delete();
                lastBackupDir = d.getAbsolutePath().replace("/storage/emulated/0/", "内部存储/");
                return d;
            } catch (Throwable ignored) {
            }
        }
        lastBackupDir = "";
        return null;
    }

    /** kind=1：裁剪 usage.jsonl 里早于 cutoff 的行。backup=true 时先备份成功才写回（备份失败保留原文件）。 */
    private static long[] cleanUsage(Context act, int keepDays, boolean backup) {
        try {
            File f = new File(GatewayService.dataDir(act), "usage.jsonl");
            if (!f.isFile()) return new long[]{0, 1};
            File backupFile = null;
            if (backup) {
                File bdir = resolveBackupDir(act);
                if (bdir == null) return new long[]{0, 0};
                backupFile = new File(bdir, "usage-archive-" + stamp() + ".jsonl");
            }
            long cutoff = System.currentTimeMillis() - (long) keepDays * 86_400_000L;
            // keepDays==0 is the explicit all-dates cleanup; otherwise only dated old lines.
            long freed = UsageJournal.trim(f, cutoff, keepDays == 0, CacheCleaner::parseLineTime,
                    backupFile, UsageArchive::syncDirectory);
            return new long[]{freed, 1};
        } catch (Exception e) {
            return new long[]{0, 0};
        }
    }

    /** kind=2：处理 masking/ 下早于 cutoff 的 YYYY-MM-DD.jsonl。backup=true 时备份成功才删源文件。 */
    private static long[] cleanMasking(Context act, int keepDays, boolean backup) {
        long freed = 0;
        boolean ok = true;
        try {
            File dir = new File(GatewayService.dataDir(act), "masking");
            File[] fs = dir.listFiles();
            if (fs == null) {
                return new long[]{0, 1};
            }
            long cutoff = System.currentTimeMillis() - (long) keepDays * 86_400_000L;
            File bdir = null;
            if (backup) {
                for (File f : fs) {
                    String n = f.getName();
                    if (f.isFile() && n.matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")
                            && parseDay(n) > 0 && parseDay(n) < cutoff) {
                        if (bdir == null) {
                            bdir = resolveBackupDir(act);
                        }
                        if (bdir == null) {
                            return new long[]{0, 0};   // 备份目录都建不起来，一律不动
                        }
                        break;
                    }
                }
            }
            for (File f : fs) {
                if (!f.isFile()) continue;
                String n = f.getName();
                if (!n.matches("\\d{4}-\\d{2}-\\d{2}\\.jsonl")) continue;
                long day = parseDay(n);
                if (day <= 0 || day >= cutoff) continue;
                long len = f.length();
                if (backup) {
                    File dst = new File(bdir, "masking-" + stamp() + "-" + n);
                    if (copyFile(f, dst)) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                if (!f.exists()) {
                    freed += len;
                } else {
                    ok = false;
                }
            }
        } catch (Exception e) {
            ok = false;
        }
        return new long[]{freed, ok ? 1 : 0};
    }

    private static String stamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
    }

    private static boolean writeText(File f, String s) {
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
            o.write(s.getBytes("UTF-8"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 从 jsonl 一行里抠 "t":"ISO" 的时间，失败返回 0。 */
    static long parseLineTime(String line) {
        int i = line.indexOf("\"t\"");
        if (i < 0) {
            return 0;
        }
        int c = line.indexOf(':', i);
        if (c < 0) {
            return 0;
        }
        int q1 = line.indexOf('"', c);
        if (q1 < 0) {
            return 0;
        }
        int q2 = line.indexOf('"', q1 + 1);
        if (q2 < 0) {
            return 0;
        }
        return NativeData.parseTime(line.substring(q1 + 1, q2));
    }

    /** 从文件名 YYYY-MM-DD.jsonl 解析当天 0 点的毫秒；失败 0。 */
    private static long parseDay(String name) {
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(name.substring(0, 10));
            return d.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 复制文件（8k 缓冲，finally close），成功返回 true。 */
    private static boolean copyFile(File src, File dst) {
        java.io.FileInputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            in = new java.io.FileInputStream(src);
            out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 把一段文本写到 /sdcard/Download/magpie-backup/<prefix>-<时间>.jsonl，成功 true。 */
    private static boolean backupToDownload(String prefix, String content) {
        try {
            File dir = new File("/sdcard/Download/magpie-backup");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(new java.util.Date());
            File f = new File(dir, prefix + "-" + ts + ".jsonl");
            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
            try {
                o.write(content.getBytes("UTF-8"));
            } finally {
                o.close();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ==================================================================
    // 存储分析：目录树扫描 / 保护名单 / 删除
    // ==================================================================

    static final class SNode {
        final java.io.File file;
        final String name;
        final String rel;
        final boolean dir;
        final boolean prot;
        long size;
        boolean expanded;
        boolean selected;
        final java.util.List<SNode> children = new java.util.ArrayList<>();

        SNode(java.io.File f, String name, String rel, boolean dir, boolean prot) {
            this.file = f;
            this.name = name;
            this.rel = rel;
            this.dir = dir;
            this.prot = prot;
        }
    }

    /** 保护名单：账号/配置/内核，禁止删除。 */
    private static boolean isProtected(Context ctx, java.io.File f) {
        try {
            String abs = f.getAbsolutePath();
            java.io.File data = GatewayService.dataDir(ctx).getAbsoluteFile();
            String dp = data.getAbsolutePath();
            // 根目录本身必须保护：以前这里直接去 substring(dp.length()+1)，
            // abs 恰好等于 dp 时越界抛异常、被 catch 吞掉，于是返回「不受保护」，
            // 用户勾上「magpie 数据」就能把整个 data 删光。
            if (abs.equals(dp)) {
                return true;
            }
            if (abs.startsWith(dp + java.io.File.separator)) {
                String rel = abs.substring(dp.length() + 1);
                String base = f.getName();
                if (base.equals("plugin-auth.json") || base.startsWith("plugin-auth.json.")) return true;
                if (base.startsWith("logins.json")) return true;
                if (base.startsWith("providers.json")) return true;
                if (base.startsWith("settings.json")) return true;
                if (base.startsWith("plugins.json")) return true;
                if (base.startsWith("plugins.yml")) return true;
                if (base.startsWith("caller-keys.json")) return true;
                if (base.equals("redact.key")) return true;
                if (base.equals("usage.jsonl")) return true;
                if (base.equals("quota-history.json")) return true;
                if (base.equals("affinity.json")) return true;
                if (base.equals("plugin-providers.json")) return true;
                if (base.equals("plugins-local")) return true;
            }
            java.io.File root = GatewayService.rootDir(ctx).getAbsoluteFile();
            if (abs.equals(root.getAbsolutePath())) return true;
            if (abs.equals(GatewayService.homeDir(ctx).getAbsoluteFile().getAbsolutePath())) return true;
            if (abs.equals(new java.io.File(root, "magpie").getAbsolutePath())) return true;
            // magpie.bak 允许删除（删前单独二次确认，见删除逻辑），不列入保护
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 递归算体积（千进制显示用 human），带文件数预算防卡。 */
    private static long computeSize(java.io.File f, java.util.Map<String, Long> cache, int[] budget) {
        if (f == null || !f.exists()) return 0;
        String key = f.getAbsolutePath();
        Long c = cache.get(key);
        if (c != null) return c;
        if (budget[0] <= 0) return 0;
        long total = 0;
        try {
            if (f.isFile()) {
                total = f.length();
            } else {
                java.io.File[] kids = f.listFiles();
                if (kids != null) {
                    for (java.io.File k : kids) {
                        if (budget[0]-- <= 0) break;
                        total += computeSize(k, cache, budget);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        cache.put(key, total);
        return total;
    }

    private static SNode buildNode(Context ctx, java.io.File f, String name, String rel,
                                   int depth, int maxDepth, java.util.Map<String, Long> cache,
                                   int[] budget) {
        boolean dir = f.isDirectory();
        SNode n = new SNode(f, name, rel, dir, isProtected(ctx, f));
        if (dir && depth < maxDepth) {
            java.io.File[] kids = f.listFiles();
            if (kids != null) {
                java.util.Arrays.sort(kids, (a, b) -> {
                    boolean ad = a.isDirectory(), bd = b.isDirectory();
                    if (ad != bd) return ad ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                for (java.io.File k : kids) {
                    if (budget[0] <= 0) break;
                    n.children.add(buildNode(ctx, k, k.getName(), rel + "/" + k.getName(),
                            depth + 1, maxDepth, cache, budget));
                }
            }
        }
        n.size = computeSize(f, cache, budget);
        return n;
    }

    static java.util.List<SNode> buildStorageTree(Context ctx, java.util.Map<String, Long> cache) {
        java.util.List<SNode> roots = new java.util.ArrayList<>();
        try {
            int[] b1 = {20000};
            roots.add(buildNode(ctx, GatewayService.dataDir(ctx), "magpie 数据", "magpie/data",
                    0, 3, cache, b1));
            int[] b2 = {20000};
            roots.add(buildNode(ctx, GatewayService.homeDir(ctx), "Agent 工作目录", "home",
                    0, 2, cache, b2));
            int[] b3 = {20000};
            roots.add(buildNode(ctx, ctx.getCacheDir(), "App 缓存", "cache", 0, 3, cache, b3));
        } catch (Throwable t) {
            AppTrace.add("ui", "storage scan !! " + t.getClass().getSimpleName());
        }
        return roots;
    }

    /** 递归渲染存储树（默认收起，只列第 1 层；展开的才渲染子项）。 */
    static void renderStorageRows(final Activity act, final Ui ui, final LinearLayout parent,
                                          final java.util.List<SNode> nodes, final int depth,
                                          final Runnable rerender) {
        if (nodes == null) return;
        for (final SNode n : nodes) {
            try {
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(ui.dp(depth * 12), ui.dp(2), 0, ui.dp(2));
                row.setLayoutParams(rlp);

                RoundCheck cb = RoundCheck.make(act, ui, n.selected);
                if (n.prot) cb.setAlpha(0.35f);
                cb.setOnClickListener(v -> {
                    if (!n.prot) {
                        n.selected = !n.selected;
                        cb.setChecked(n.selected);
                        rerender.run();
                    }
                });
                LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20));
                cblp.rightMargin = ui.dp(8);
                row.addView(cb, cblp);

                if (n.dir && !n.children.isEmpty()) {
                    TextView arrow = ui.text(n.expanded ? "\u25BE" : "\u25B8", Ui.SP_BODY,
                            M3.ON_SURFACE_VARIANT, false);
                    arrow.setPadding(0, 0, ui.dp(8), 0);
                    arrow.setOnClickListener(v -> {
                        n.expanded = !n.expanded;
                        rerender.run();
                    });
                    row.addView(arrow);
                }

                LinearLayout texts = new LinearLayout(act);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(texts, tlp);
                TextView name = ui.text(n.name + (n.prot ? "（账号/配置，禁止删除）" : ""), 12.5f,
                        n.prot ? M3.ON_SURFACE_VARIANT : M3.ON_SURFACE, false);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                texts.addView(name);
                TextView rel = ui.text(n.rel, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                rel.setSingleLine(true);
                rel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                texts.addView(rel);

                TextView size = ui.text(human(n.size), 11.5f, M3.ON_SURFACE_VARIANT, false);
                row.addView(size);

                parent.addView(row);
                if (n.dir && n.expanded) {
                    renderStorageRows(act, ui, parent, n.children, depth + 1, rerender);
                }
            } catch (Throwable t) {
                AppTrace.add("ui", "storage row !! " + t.getClass().getSimpleName());
            }
        }
    }

    /** 这棵子树里有没有受保护的项（自己算一个）。 */
    private static boolean hasProtectedChild(SNode n) {
        if (n == null) {
            return false;
        }
        if (n.prot) {
            return true;
        }
        if (n.children == null) {
            return false;
        }
        for (SNode c : n.children) {
            if (hasProtectedChild(c)) {
                return true;
            }
        }
        return false;
    }

    /** 收集“最上层”被勾选且未保护的文件/目录（选中父项就跳过其子项）。 */
    static void collectSelected(java.util.List<SNode> nodes, java.util.List<SNode> out,
                                        boolean hasBak, boolean[] bak) {
        if (nodes == null) return;
        for (SNode n : nodes) {
            // 选中的父目录里只要有一个受保护的子项，就不能整块删 ——
            // 退化成逐个子项判断，把安全的那些选出来。
            if (n.selected && !n.prot && !hasProtectedChild(n)) {
                out.add(n);
                if (n.file.getName().equals("magpie.bak")) bak[0] = true;
            } else {
                collectSelected(n.children, out, hasBak, bak);
            }
        }
    }

    static long deleteNode(java.io.File f) {
        if (f == null || !f.exists()) return 0;
        long sz = 0;
        try {
            if (isSymlink(f)) {
                sz = f.length();
                f.delete();
                return sz;
            }
            if (f.isDirectory()) {
                java.io.File[] kids = f.listFiles();
                if (kids != null) {
                    for (java.io.File k : kids) sz += deleteNode(k);
                }
            } else {
                sz = f.length();
            }
            f.delete();
        } catch (Throwable ignored) {
        }
        return sz;
    }

    private static void styleDialog(Activity act, Ui ui, AlertDialog dlg) {
        try {
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawable(ui.dialogBg());
            }
        } catch (Exception ignored) {
        }
    }
}
