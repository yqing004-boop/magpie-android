package com.magpie.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 「自定义界面（HTML 主题包）」的安装与开关。
 *
 * <p>一个主题包是一个 zip：里面有 index.html（入口）以及它用到的 css/js/图片。
 * 导入后解压到 files/html-theme/；开启后 NativeHome 会跳到 HtmlThemeActivity，
 * 用全屏 WebView 画这套页面。数据通过 JS bridge 的 magpie.request(path) 从
 * 本机 magpie 的 /api/ 接口原样取（不维护白名单，内核有的 /api/** 都能用）。
 *
 * <p>实验性功能：用户自己写模板，写坏了只影响自己的主题。加载失败/连续闪退
 * 会退回原生界面（见 beginLaunch/markSuccess）。
 */
final class HtmlTheme {

    static final int REQ_PICK_ZIP = 0x7A21;
    /** 启动失败几次后自动切回原生界面。 */
    static final int FAIL_LIMIT = 3;
    /** 主题包解压后最多 32MB。 */
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final String KEY_ON = "html_theme_on";
    private static final String KEY_ENTRY = "html_theme_entry";
    private static final String KEY_NAME = "html_theme_name";
    private static final String KEY_FAIL = "html_theme_fail";
    private static final String KEY_PENDING = "html_theme_pending";
    /** 临时放行一次 NativeHome 的 html 重定向：用来从自定义界面打开原生菜单。 */
    private static boolean skipRedirectOnce;
    /** 手动放到手机目录的主题包（不用先压缩）：<此目录>/index.html。 */
    static final String EXTERNAL_DIR = "/sdcard/Download/Magpie/自定义界面";

    private HtmlTheme() {
    }

    static File root(Context ctx) {
        return new File(ctx.getFilesDir(), "html-theme");
    }

    static File entry(Context ctx) {
        String rel = Prefs.shared(ctx).getString(KEY_ENTRY, "index.html");
        return new File(root(ctx), rel == null ? "index.html" : rel);
    }

    static String name(Context ctx) {
        return Prefs.shared(ctx).getString(KEY_NAME, "自定义界面");
    }

    /** 是否开启了自定义界面（且入口文件还在）。 */
    static boolean isActive(Context ctx) {
        if (!Prefs.shared(ctx).getBoolean(KEY_ON, false)) return false;
        return entry(ctx).isFile();
    }

    static boolean installed(Context ctx) {
        return entry(ctx).isFile();
    }

    /** 取一次「放行这次 NativeHome 初始化」的令牌（消费后立即清零）。 */
    static boolean consumeSkipRedirect() {
        if (!skipRedirectOnce) return false;
        skipRedirectOnce = false;
        return true;
    }

    /** 自定义界面里长按底栏 → 回 NativeHome 弹原生菜单（只临时放行这一下）。 */
    static void openNativeMenu(Activity act) {
        try {
            skipRedirectOnce = true;
            android.content.Intent i = new android.content.Intent(act, NativeHome.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra(NativeHome.EXTRA_OPEN_MENU, true);
            i.putExtra(NativeHome.EXTRA_NONCE, NativeHome.issueNonce());
            act.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    static void setActive(Context ctx, boolean on) {
        Prefs.shared(ctx).edit().putBoolean(KEY_ON, on)
                .putBoolean(KEY_PENDING, false).putInt(KEY_FAIL, 0).commit();
    }

    /** 启动 HtmlThemeActivity 时调用：累计「上次没走到成功」的次数，满 3 次自动回原生。 */
    static boolean beginLaunch(Context ctx) {
        android.content.SharedPreferences sp = Prefs.shared(ctx);
        boolean pending = sp.getBoolean(KEY_PENDING, false);
        int fail = sp.getInt(KEY_FAIL, 0);
        if (pending) fail++;
        if (fail >= FAIL_LIMIT) {
            sp.edit().putBoolean(KEY_ON, false).putBoolean(KEY_PENDING, false)
                    .putInt(KEY_FAIL, 0).commit();
            try { Toast.makeText(ctx, "自定义界面连续启动失败，已切回原生界面", Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
            return false;
        }
        sp.edit().putInt(KEY_FAIL, fail).putBoolean(KEY_PENDING, true).commit();
        return true;
    }

    /** 页面加载完成：本次启动成功，清计数。 */
    static void markSuccess(Context ctx) {
        Prefs.shared(ctx).edit().putBoolean(KEY_PENDING, false).putInt(KEY_FAIL, 0).commit();
    }

    /** 正常退出自定义界面：不算失败。 */
    static void exitToNative(Activity act) {
        markSuccess(act);
        Prefs.shared(act).edit().putBoolean(KEY_ON, false).commit();
        Intent i = new Intent(act, NativeHome.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        act.startActivity(i);
        act.finish();
    }

    // ------------------------------------------------------------------
    // 导入
    // ------------------------------------------------------------------

    /** 导入 zip；成功返回主题名（写进 prefs），失败抛异常给调用方 toast。 */
    static String installZip(Context ctx, Uri uri) throws Exception {
        // 显示名取自系统的 DISPLAY_NAME（用户选的 zip 原名），不是我们缓存临时名
        String display = null;
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) display = c.getString(0);
        } catch (Throwable ignored) {
        }
        if (display == null || display.isEmpty()) {
            String last = uri.getLastPathSegment();
            display = last == null ? "html-theme-import.zip" : last;
        }
        File tmp = new File(ctx.getCacheDir(), "html-theme-import.zip");
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("读不到这个文件");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                copy(in, out, MAX_BYTES);
            }
        }
        try {
            return installZipFile(ctx, tmp, display);
        } finally {
            tmp.delete();
        }
    }

    private static String installZipFile(Context ctx, File zip, String displayName) throws Exception {
        File tmpDir = new File(ctx.getCacheDir(), "html-theme-unzip");
        deleteTree(tmpDir);
        if (!tmpDir.mkdirs()) throw new IOException("建不了临时目录");
        int total = 0;
        String foundIndex = null;
        try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName().replace('\\', '/');
                if (n.startsWith("/") || n.contains("../") || n.contains("/..")) throw new IOException("zip 里有非法路径：" + n);
                if (e.isDirectory() || n.endsWith("/")) continue;
                if (n.startsWith("__MACOSX/") || n.endsWith(".DS_Store")) continue;
                File out = new File(tmpDir, n);
                if (!out.getCanonicalPath().startsWith(tmpDir.getCanonicalPath() + File.separator)) throw new IOException("zip 路径越界");
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("建不了目录");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    total += copy(zin, fo, MAX_BYTES - total);
                }
                if (foundIndex == null && (n.equals("index.html") || n.endsWith("/index.html"))) foundIndex = n;
            }
        }
        if (foundIndex == null) throw new IOException("zip 里没有 index.html（入口）");
        if (total <= 0) throw new IOException("zip 是空的");
        File dst = root(ctx);
        deleteTree(dst);
        if (!tmpDir.renameTo(dst)) {
            copyTree(tmpDir, dst);
            deleteTree(tmpDir);
        }
        String nm = displayName == null || displayName.isEmpty()
                ? zip.getName() : displayName;
        Prefs.shared(ctx).edit().putString(KEY_ENTRY, foundIndex)
                .putString(KEY_NAME, nm.replaceAll("(?i)\\.zip$", "")).commit();
        setActive(ctx, false);
        return name(ctx);
    }

    /** 从 /sdcard/Download/Magpie/自定义界面 拷一份同样的目录（用户直接改文件夹也能用）。 */
    static String installExternalDir(Context ctx) throws Exception {
        File src = new File(EXTERNAL_DIR);
        File idx = new File(src, "index.html");
        if (!idx.isFile()) throw new IOException("没找到 " + EXTERNAL_DIR + "/index.html");
        File dst = root(ctx);
        deleteTree(dst);
        copyTree(src, dst);
        Prefs.shared(ctx).edit().putString(KEY_ENTRY, "index.html")
                .putString(KEY_NAME, "自定义界面（文件夹）").commit();
        setActive(ctx, false);
        return name(ctx);
    }

    static void handlePickResult(Activity act, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        try {
            String nm = installZip(act, data.getData());
            Toast.makeText(act, "已导入主题包：" + nm, Toast.LENGTH_SHORT).show();
            setActive(act, true);
            ThemeSwitch.recreate(act);
        } catch (Exception e) {
            Toast.makeText(act, "导入失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // 入口弹窗（ThemeSheet 的「自定义界面（HTML 主题包）…」）
    // ------------------------------------------------------------------

    static void showDialog(final Activity act, final Ui ui) {
        LinearLayout root = ui.column();
        int pad = ui.dp(20);
        root.setPadding(pad, ui.dp(10), pad, pad);

        TextView intro = ui.text("把主页 5 个页面（含顶栏和底栏）换成你自己写的 HTML/CSS/JS 页面（实验性）。"
                + "菜单、设置等页面保持原生，不受影响。\n"
                + "主题包 = 一个 .zip：里面放 index.html + 你用的 css/js/图片。\n"
                + "页面里可以用 window.magpie.request(path) 取 Magpie 的 /api/ 数据。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        intro.setLineSpacing(ui.dp(2), 1f);
        root.addView(intro, ui.matchWrap(10));

        TextView status = ui.text(installed(act)
                ? "已安装：" + name(act) + "（" + entry(act).getAbsolutePath() + "）"
                : "还没有安装主题包。", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        root.addView(status, ui.matchWrap(8));

        final AlertDialog[] dlg = new AlertDialog[1];

        TextView importBtn = ui.text("导入主题包（.zip）…", Ui.SP_BODY_LG, M3.PRIMARY, true);
        importBtn.setPadding(ui.dp(14), ui.dp(11), ui.dp(14), ui.dp(11));
        importBtn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 12f, ui.col(M3.OUTLINE), 1f));
        importBtn.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            act.startActivityForResult(i, REQ_PICK_ZIP);
        });
        root.addView(importBtn, ui.matchWrap(8));

        if (installed(act)) {
            TextView use = ui.text("使用自定义界面", Ui.SP_BODY_LG, M3.ON_PRIMARY, true);
            use.setGravity(Gravity.CENTER);
            use.setPadding(ui.dp(14), ui.dp(11), ui.dp(14), ui.dp(11));
            use.setBackground(ui.round(ui.col(M3.PRIMARY), 12f));
            use.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                setActive(act, true);
                ThemeSwitch.recreate(act);
            });
            root.addView(use);
        }

        TextView folderBtn = ui.text("从 /sdcard/Download/Magpie/自定义界面 文件夹载入", Ui.SP_BODY, M3.PRIMARY, true);
        folderBtn.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        folderBtn.setOnClickListener(v -> {
            try {
                String nm = installExternalDir(act);
                Toast.makeText(act, "已载入：" + nm, Toast.LENGTH_SHORT).show();
                if (dlg[0] != null) dlg[0].dismiss();
                setActive(act, true);
                ThemeSwitch.recreate(act);
            } catch (Exception e) {
                Toast.makeText(act, "载入失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(folderBtn, ui.matchWrap(6));

        TextView export = ui.text("导出示例模板到 /sdcard/Download/Magpie/自定义界面 ↗", Ui.SP_BODY, M3.PRIMARY, true);
        export.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        export.setOnClickListener(v -> {
            try {
                File f = exportSample(act);
                Toast.makeText(act, "已导出：" + f.getAbsolutePath(), Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(act, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(export, ui.matchWrap(0));

        TextView tip = ui.text("写好可以直接改这个文件夹里的 index.html，再点「从…文件夹载入」。", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        tip.setLineSpacing(ui.dp(1), 1f);
        root.addView(tip, ui.matchWrap(8));

        dlg[0] = new AlertDialog.Builder(act).setView(root).create();
        try { if (dlg[0].getWindow() != null) dlg[0].getWindow().setBackgroundDrawable(ui.dialogBg()); } catch (Exception ignored) { }
        dlg[0].show();
    }

    /** 把示例模板写到 /sdcard/Download/Magpie/自定义界面/ 或 MediaStore 的 Downloads 下。 */
    static File exportSample(Activity act) throws Exception {
        byte[] data;
        try (InputStream in = act.getAssets().open("html-theme-sample.html")) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            copy(in, bos, MAX_BYTES);
            data = bos.toByteArray();
        }
        File dir = new File(EXTERNAL_DIR);
        File f = new File(dir, "index.html");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("建不了 " + dir);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(data);
            }
            return f;
        } catch (Throwable directFail) {
            // 目录/文件是别的 uid 建的（老版本用 adb 放进去的），App 写不进 → 走 MediaStore
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, "index.html");
                    v.put(MediaStore.Downloads.MIME_TYPE, "text/html");
                    v.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/Magpie/自定义界面");
                    v.put(MediaStore.Downloads.IS_PENDING, 1);
                    Uri uri = act.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri != null) {
                        try (OutputStream os = act.getContentResolver().openOutputStream(uri)) {
                            if (os == null) throw new IOException("openOutputStream null");
                            os.write(data);
                        }
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Downloads.IS_PENDING, 0);
                        act.getContentResolver().update(uri, done, null, null);
                        String path = null;
                        try (Cursor c = act.getContentResolver().query(uri,
                                new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
                            if (c != null && c.moveToFirst()) path = c.getString(0);
                        } catch (Throwable ignored) {
                        }
                        return path != null ? new File(path) : new File("/sdcard/Download/Magpie/自定义界面/index.html");
                    }
                } catch (Throwable ignored) {
                }
            }
            throw new IOException("没权限写 " + f + "（" + directFail.getMessage() + "）");
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static void copyTree(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) throw new IOException("建不了目录");
            File[] fs = src.listFiles();
            if (fs != null) for (File f : fs) copyTree(f, new File(dst, f.getName()));
        } else {
            File p = dst.getParentFile();
            if (p != null && !p.isDirectory()) p.mkdirs();
            try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                copy(in, out, MAX_BYTES);
            }
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteTree(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static int copy(InputStream in, OutputStream out, int limit) throws IOException {
        byte[] buf = new byte[8192];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) throw new IOException("太大了（>" + (limit >> 20) + "MB）");
            out.write(buf, 0, n);
        }
        return total;
    }
}
