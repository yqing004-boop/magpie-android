package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 壳（APK）自更新流程：查最新 tag → 确认 → 下载 APK → 拉起系统安装器。
 *
 * <p>抽出来是为了让两个入口共用：原生主界面（{@link NativeHome}）和旧的
 * 网页壳（{@link MainActivity}）。两边逻辑一样，只有对话框配色不一样。
 */
final class ShellUpdateFlow {

    private static final String TAG = "MagpieShellUpdate";

    private ShellUpdateFlow() {
    }

    /**
     * 静默检查：24 小时一次，看到新版就问一句要不要装。
     *
     * @param onStyle 给对话框上色的回调，可以是 null
     */
    static void autoCheck(final Activity act, final Style onStyle) {
        if (!Prefs.shellAutoCheck(act)) {
            return;
        }
        if (System.currentTimeMillis() - Prefs.shellLastCheck(act)
                < 24L * 60 * 60 * 1000) {
            return;
        }
        ShellUpdater.check(act, r -> {
            if (!r.ok()) {
                return; // 网络失败这次不算，下次再试
            }
            Prefs.noteShellChecked(act, r.latestTag);
            if (!ShellUpdater.newer(r.latestTag, ShellUpdater.localVersion(act))) {
                return;
            }
            final String mirror = Prefs.shellMirror(act);
            final Ui ui = new Ui(act);
            final Dialog[] holder = new Dialog[1];
            holder[0] = PopDialogs.centerCard(act, ui,
                    act.getString(R.string.shell_update_title), null,
                    act.getString(R.string.shell_update_auto_found, r.latestTag),
                    act.getString(R.string.shell_download_install),
                    updateBody(act, ui, r, holder),
                    new Runnable() {
                        @Override public void run() {
                            if (r.hasApk()) {
                                downloadAndInstall(act, ShellUpdater.mirrored(mirror, r.downloadUrl),
                                        onStyle);
                            } else {
                                openPage(act, r.page);
                            }
                        }
                    },
                    act.getString(android.R.string.cancel), null);
            strictDialog(holder[0]);
        });
    }

    /** 手动检查壳更新（菜单里的「检查 App 更新」）。 */
    /** 检查中弹窗至少显示这么久：结果来得太快时避免「闪一下」。 */
    private static final long MIN_SPIN_MS = 400;

    static void checkNow(final Activity act, final Style onStyle) {
        final String local = ShellUpdater.localVersion(act);

        // 检查要发好几个网络请求（清单→重定向→镜像→API），慢的时候一两秒
        // 才有结果。不给任何反馈的话用户不知道点上了没有，会反复点。
        // 网络连不上时可能卡到超时，连续按两次返回键可取消（不等结果）。
        final boolean[] cancelled = {false};
        final BusyDialog spin = BusyDialog.show(act, onStyle,
                act.getString(R.string.shell_update_title),
                act.getString(R.string.shell_checking), false,
                () -> {
                    cancelled[0] = true;
                    I18n.toast(act, "已取消检查更新", Toast.LENGTH_SHORT).show();
                });
        final long started = System.currentTimeMillis();

        ShellUpdater.check(act, r -> {
            if (cancelled[0]) {
                return; // 用户已取消：结果回来也不弹了
            }
            // 先收转圈，再弹结果 —— 两个对话框不能叠着
            long used = System.currentTimeMillis() - started;
            long wait = Math.max(0L, MIN_SPIN_MS - used);
            final Runnable showResult = () -> {
                if (cancelled[0]) {
                    return;
                }
                spin.dismiss();          // 先收转圈，再弹结果，两个框不叠
                showResultDialog(act, onStyle, local, r);
            };
            if (wait <= 0) {
                showResult.run();
            } else {
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(showResult, wait);
            }
        });
    }

    private static void dismissQuietly(android.app.Dialog d) {
        try {
            if (d != null && d.isShowing()) {
                d.dismiss();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把结果（有新版 / 已最新 / 检查失败）弹出来。 */
    private static void showResultDialog(final Activity act, final Style onStyle,
                                         final String local, final ShellUpdater.Result r) {
        if (act.isFinishing() || act.isDestroyed()) {
            return;
        }
        final Ui ui = new Ui(act);

        // ① 检查失败
        if (!r.ok()) {
            Dialog dlg = PopDialogs.centerCard(act, ui,
                    act.getString(R.string.shell_update_title), null,
                    act.getString(R.string.shell_update_failed, r.error)
                            + "\n可换一个更新源（镜像）后重试。",
                    act.getString(android.R.string.ok), null, null,
                    act.getString(R.string.update_change_source),
                    new Runnable() {
                        @Override public void run() {
                            UpdateMirror.showPicker(act, null);
                        }
                    });
            strictDialog(dlg);
            return;
        }

        // ② 已是最新
        if (!ShellUpdater.newer(r.latestTag, local)) {
            Dialog dlg = PopDialogs.centerCard(act, ui,
                    act.getString(R.string.shell_update_title), null,
                    act.getString(R.string.shell_update_latest, local),
                    act.getString(android.R.string.ok), null, null, null, null);
            strictDialog(dlg);
            return;
        }

        // ③ 有新版本：没有可下 APK 就直接开网页
        final String mirror = Prefs.shellMirror(act);
        if (!r.hasApk()) {
            openPage(act, r.page);
            return;
        }
        final String url = ShellUpdater.mirrored(mirror, r.downloadUrl);
        String mirrorName = mirror == null || mirror.isEmpty()
                ? act.getString(R.string.shell_mirror_official) : mirror;
        final Dialog[] holder = new Dialog[1];
        holder[0] = PopDialogs.centerCard(act, ui,
                act.getString(R.string.shell_update_title), null,
                act.getString(R.string.shell_update_available_download,
                        r.latestTag, mirrorName),
                act.getString(R.string.shell_download_install),
                updateBody(act, ui, r, holder),
                new Runnable() {
                    @Override public void run() {
                        downloadAndInstall(act, url, onStyle);
                    }
                },
                act.getString(android.R.string.cancel), null);
        strictDialog(holder[0]);
    }

    private static void strictDialog(Dialog dlg) {
        if (dlg == null) {
            return;
        }
        dlg.setCanceledOnTouchOutside(false);
        dlg.setCancelable(false);
        dlg.show();
    }

    private static void showStrict(AlertDialog dlg, final Style onStyle) {
        if (onStyle != null) {
            onStyle.apply(dlg);
        }
        dlg.setCanceledOnTouchOutside(false);
        dlg.setCancelable(false);
        dlg.show();
    }

    /** 更新弹窗正文：小技巧提示 + 本次下载 + 打开发布页按钮。 */
    private static PopDialogs.Body updateBody(final Activity act, final Ui ui,
                                              final ShellUpdater.Result r, final Dialog[] holder) {
        return new PopDialogs.Body() {
            @Override
            public void build(LinearLayout into) {
                into.addView(tipView(ui));
                if (r.hasApk()) {
                    TextView pkg = ui.text("本次下载：" + pkgKindLabel(r.downloadUrl),
                            12.5f, M3.ON_SURFACE_VARIANT, false);
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    plp.topMargin = ui.dp(10);
                    into.addView(pkg, plp);
                    String fileName = fileNameOf(r.downloadUrl);
                    if (!fileName.isEmpty()) {
                        TextView file = ui.text("发布页对应文件名：" + fileName,
                                11f, M3.ON_SURFACE_VARIANT, false);
                        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                        flp.topMargin = ui.dp(4);
                        into.addView(file, flp);
                    }
                }
                TextView openPageBtn = ui.text(act.getString(R.string.shell_open_page),
                        13.5f, M3.PRIMARY, true);
                openPageBtn.setGravity(android.view.Gravity.CENTER);
                openPageBtn.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11));
                openPageBtn.setBackground(ui.roundStroke(
                        ui.col(M3.SURFACE_CONTAINER_HIGH), 12f,
                        ui.col(M3.OUTLINE_VARIANT), 1f));
                openPageBtn.setClickable(true);
                openPageBtn.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    openPage(act, r.page);
                });
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(42));
                olp.topMargin = ui.dp(14);
                into.addView(openPageBtn, olp);
            }
        };
    }

    /** 小技巧提示条（浅蓝底圆角，前缀主色加粗）。 */
    private static TextView tipView(Ui ui) {
        String head = I18n.t("小技巧：");
        String body = I18n.t("大陆用户如果下载慢，打开发布页然后复制发布页链接发给豆包，打开豆包工作模式让豆包下载发给你！");
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(head);
        sb.setSpan(new ForegroundColorSpan(ui.col(M3.PRIMARY)), 0, head.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), 0, head.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(body);
        TextView tv = ui.text("", 11.5f, M3.ON_SURFACE_VARIANT, false);
        tv.setText(sb);
        tv.setLineSpacing(ui.dp(2), 1f);
        tv.setBackground(ui.round(ui.col(M3.SECONDARY_CONTAINER), 12f));
        tv.setPadding(ui.dp(13), ui.dp(11), ui.dp(13), ui.dp(11));
        return tv;
    }

    private static boolean isShellApk(String url) {
        return url != null && url.toLowerCase(java.util.Locale.US).endsWith("-shell.apk");
    }

    private static String pkgKindLabel(String url) {
        return isShellApk(url) ? "轻量包（不换内核）" : "完整包";
    }

    /** 从下载直链里取文件名（去掉查询串），例如 magpie-android-1.8.543-shell.apk。 */
    private static String fileNameOf(String url) {
        if (url == null) {
            return "";
        }
        String u = url;
        int q = u.indexOf('?');
        if (q >= 0) {
            u = u.substring(0, q);
        }
        int slash = u.lastIndexOf('/');
        return slash >= 0 ? u.substring(slash + 1) : u;
    }

    private static void openPage(Activity act, String url) {
        // 统一走 Warn.open：http 明文链接会先提示一句（NSC 为了局域网
        // 没法全域收紧，见 network_security_config.xml 的说明）
        Warn.open(act, url);
    }

    /** 下载到 cacheDir/apk/ 再拉起安装器。 */
    static void downloadAndInstall(final Activity act, final String url, final Style onStyle) {
        // 明文源直接把安装权交给同网段任何人：拒绝，并告诉用户换官方源。
        if (!ShellUpdater.safeDownloadUrl(url)) {
            AlertDialog bad = new AlertDialog.Builder(act)
                    .setTitle(R.string.shell_update_title)
                    .setMessage(I18n.t("这个下载地址不是 https，为了安全不会下载：\n\n" + url
                            + "\n\n请在更新设置里换回官方源，或到 Release 页手动下载。"))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.shell_open_page,
                            (d, w) -> openPage(act, ShellUpdater.releasesPage()))
                    .create();
            if (onStyle != null) {
                onStyle.apply(bad);
            }
            bad.setCanceledOnTouchOutside(false);
            bad.show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            AlertDialog dlg = new AlertDialog.Builder(act)
                    .setTitle(R.string.shell_update_title)
                    .setMessage(R.string.shell_need_unknown_source)
                    .setPositiveButton(R.string.shell_go_settings, (d, w) -> {
                        try {
                            act.startActivity(new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + act.getPackageName())));
                        } catch (Exception e) {
                            I18n.toast(act, R.string.shell_install_failed,
                                    Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .create();
            if (onStyle != null) {
                onStyle.apply(dlg);
            }
                        // 更新提醒要用户明确表态：点外部或返回键不再静默关掉。
            // 六个提示都带按钮，不会出现「关不掉」。
            dlg.setCanceledOnTouchOutside(false);
            dlg.setCancelable(false);
            dlg.show();
            return;
        }
        // 下载能算出进度：横条 + 百分比，比一直转圈清楚得多。
        // 网络慢或断网时可能一直卡着，连续按两次返回键取消下载并删掉临时文件。
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final HttpURLConnection[] connRef = {null};
        final Thread[] workerRef = {null};
        final BusyDialog busy = BusyDialog.show(act, onStyle,
                act.getString(R.string.shell_update_title),
                act.getString(R.string.shell_downloading), true,
                () -> {
                    cancelled.set(true);
                    try {
                        if (connRef[0] != null) {
                            connRef[0].disconnect();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (workerRef[0] != null) {
                        workerRef[0].interrupt();
                    }
                    deleteQuietly(new File(new File(act.getCacheDir(), "apk"),
                            "magpie-update.apk.tmp"));
                    I18n.toast(act, "已取消下载", Toast.LENGTH_SHORT).show();
                });
        Thread worker = new Thread(() -> {
            File apk = null;
            String error = null;
            boolean aborted = false;
            try {
                File dir = new File(act.getCacheDir(), "apk");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("无法创建下载目录");
                }
                apk = new File(dir, "magpie-update.apk");
                download(url, apk, busy::progress, cancelled, connRef);
            } catch (IOException e) {
                if (cancelled.get()) {
                    aborted = true; // 用户取消，不算下载失败
                } else {
                    error = e.getMessage();
                    Log.w(TAG, "下载 APK 失败: " + e);
                    logUpdate("download failed: " + e);
                }
            }
            final File file = apk;
            final String why = error;
            final boolean wasAborted = aborted || cancelled.get();
            act.runOnUiThread(() -> {
                if (wasAborted) {
                    deleteQuietly(new File(new File(act.getCacheDir(), "apk"),
                            "magpie-update.apk.tmp"));
                    return;
                }
                // 下载可能几十秒，用户早退出了：这时再 dismiss/show 会 BadTokenException
                if (act.isFinishing()
                        || (android.os.Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                    return;
                }
                busy.dismiss();
                if (why != null || file == null) {
                    AlertDialog dlg = new AlertDialog.Builder(act)
                            .setTitle(R.string.shell_update_title)
                            .setMessage(I18n.t(act.getString(R.string.shell_download_failed, why)
                                    + "\n\n可到 Release 页手动下载完整包（没装内核、或轻量包不适用时，请下完整包）。"))
                            .setPositiveButton(android.R.string.ok, null)
                            .setNeutralButton(R.string.shell_open_page,
                                    (d, w) -> openPage(act, ShellUpdater.releasesPage()))
                            .create();
                    if (onStyle != null) {
                        onStyle.apply(dlg);
                    }
                                // 更新提醒要用户明确表态：点外部或返回键不再静默关掉。
            // 六个提示都带按钮，不会出现「关不掉」。
            dlg.setCanceledOnTouchOutside(false);
            dlg.setCancelable(false);
            dlg.show();
                    return;
                }
                // 安装前必须验包：更新地址可能来自第三方镜像或用户自填的源，
                // 而 Android 安装器只对「包名相同」强制同签名 —— 不验的话，
                // 攻击者能塞不同包名的恶意包让用户点装、或塞旧版诱导降级。
                ApkVerify.Result vr = ApkVerify.check(act, file);
                if (!vr.ok) {
                    Log.w(TAG, "更新包校验不通过: " + vr.reason);
                    logUpdate("verify failed: " + vr.reason);
                    deleteQuietly(file);
                    AlertDialog bad = new AlertDialog.Builder(act)
                            .setTitle(I18n.t("更新包校验不通过"))
                            .setMessage(I18n.t("下载到的安装包没有通过校验，已丢弃：\n\n"
                                    + vr.reason
                                    + "\n\n这通常说明下载源被替换或文件损坏。"
                                    + "建议改用官方源，或到 Release 页手动下载。"))
                            .setPositiveButton(android.R.string.ok, null)
                            .setNeutralButton(R.string.shell_open_page,
                                    (d, w) -> openPage(act, ShellUpdater.releasesPage()))
                            .create();
                    if (onStyle != null) {
                        onStyle.apply(bad);
                    }
                    bad.setCanceledOnTouchOutside(false);
                    bad.show();
                    return;
                }
                I18n.toast(act, "已下载" + pkgKindLabel(url) + "，正在打开安装器…",
                        Toast.LENGTH_SHORT).show();
                install(act, file);
            });
        }, "magpie-apk-download");
        workerRef[0] = worker;
        worker.start();
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void install(Activity act, File apk) {
        try {
            // 走 "apk/<名>" 路径分段（ApkFileProvider 按第一段分发到 cacheDir/apk）。
            Uri uri = Uri.parse("content://" + ApkFileProvider.AUTHORITY + "/apk/" + apk.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Log.w(TAG, "拉起安装器失败: " + e);
            logUpdate("install failed: " + e);
            I18n.toast(act, R.string.shell_install_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static void logUpdate(String msg) {
        AppTrace.add("update", msg);
        GatewayService.appendLog("[update] " + msg);
    }

    /** 下载进度回调（have/total，total<=0 表示长度未知）。 */
    interface Progress {
        void on(long have, long total);
    }

    private static void download(String url, File dest, Progress progress,
                                 java.util.concurrent.atomic.AtomicBoolean cancelled,
                                 HttpURLConnection[] connRef) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestProperty("User-Agent", "magpie-android-shell");
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15_000);
        c.setReadTimeout(60_000);
        if (connRef != null) {
            connRef[0] = c;
        }
        try {
            if (cancelled != null && cancelled.get()) {
                throw new IOException("已取消");
            }
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            File tmp = new File(dest.getAbsolutePath() + ".tmp");
            final long total = c.getContentLength();   // -1 表示服务器没给
            // 上限 400MB：正常包最大 209MB（bun 版），超过就是异常。
            // 不设上限时，一个被劫持/伪造的源可以持续写盘把手机塞满（S24）。
            final long MAX = 400L * 1024 * 1024;
            if (total > MAX) {
                throw new IOException("安装包异常大（" + total + " 字节），已中止");
            }
            long have = 0;
            long lastPost = 0;
            if (progress != null) {
                progress.on(0, total);
            }
            try (InputStream in = c.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancelled != null && cancelled.get()) {
                        throw new IOException("已取消");
                    }
                    out.write(buf, 0, n);
                    have += n;
                    if (have > MAX) {
                        throw new IOException("下载超过 400MB，已中止");
                    }
                    // 每 1% 或每 300ms 报一次就够了 —— 每读一块就刷 UI 反而卡
                    if (progress != null
                            && (have - lastPost) * 100L >= Math.max(total, 1)
                            || (progress != null && total <= 0 && have - lastPost >= 512 * 1024)) {
                        lastPost = have;
                        progress.on(have, total);
                    }
                }
                out.flush();
            }
            if (cancelled != null && cancelled.get()) {
                throw new IOException("已取消");
            }
            if (progress != null) {
                progress.on(have, have > 0 ? have : total);
            }
            if (!tmp.renameTo(dest)) {
                throw new IOException("写不出目标文件");
            }
        } finally {
            if (connRef != null) {
                connRef[0] = null;
            }
            c.disconnect();
        }
    }

    /** 对话框上色的回调（原生界面按 M3 令牌，旧壳也按令牌）。 */
    interface Style {
        void apply(AlertDialog dlg);
    }

    /** 给原生界面用的一份现成配色。 */
    static Style m3(final Context ctx, final Ui ui) {
        return dlg -> {
            try {
                if (dlg.getWindow() != null) {
                    dlg.getWindow().setBackgroundDrawable(ui.dialogBg());
                }
                dlg.setOnShowListener(x -> {
                    for (int id : new int[]{AlertDialog.BUTTON_POSITIVE,
                            AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE}) {
                        android.widget.Button b = dlg.getButton(id);
                        if (b != null) {
                            b.setTextColor(ui.col(M3.PRIMARY));
                            b.setBackground(ui.dialogBtnBg());
                            ViewGroup.LayoutParams blp0 = b.getLayoutParams();
                            if (blp0 instanceof LinearLayout.LayoutParams) {
                                LinearLayout.LayoutParams blp =
                                        (LinearLayout.LayoutParams) blp0;
                                blp.setMargins(ui.dp(8), 0, ui.dp(8), 0);
                                b.setLayoutParams(blp);
                            }
                        }
                    }
                });
            } catch (Exception ignored) {
            }
        };
    }
}
