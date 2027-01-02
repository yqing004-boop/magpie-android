package com.magpie.android;

import android.content.Context;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Named Cloudflare Tunnel (cloudflared) as a downloaded, user-controlled helper.
 *
 * <p>为什么是「按需下载」而不是打进 APK：cloudflared 单文件接近 38 MB，
 * 而只有一部分用户需要远程访问。下载动作由用户在隧道页自己点，
 * 不下就不占空间、不装任何东西。
 *
 * <p>为什么能直接 exec：完整版 / 轻量包的 targetSdk 是 28，Android 10 起的
 * W^X 限制（不许从 App 私有目录执行 ELF）按 targetSdk 判定，28 仍可执行。
 * 内置 bun 版是 targetSdk 34，只能从 nativeLibraryDir 执行，所以本功能在那里
 * 明确不支持，而不是留一个「点了没反应」的坑。
 *
 * <p>安全：下载固定版本 + 固定 SHA-256。不是「下到什么跑什么」——
 * 上游二进制一旦被换掉，校验会失败而不是被执行。
 */
final class TunnelManager {

    /** 固定的 cloudflared 版本；换版本时三处常量要一起改。 */
    static final String VERSION = "2026.12.2";
    static final long SIZE = 38129246L;
    static final String SHA256 =
            "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947";

    private static final String ASSET = "cloudflared-linux-arm64";
    static final String DOWNLOAD_URL = "https://github.com/cloudflare/cloudflared/releases/download/"
            + VERSION + "/" + ASSET;

    interface Progress {
        void onProgress(long done, long total);
    }

    interface Callback {
        /** err 为空表示成功。 */
        void done(String err);
    }

    private TunnelManager() {
    }

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "tunnel");
    }

    static File binary(Context ctx) {
        return new File(dir(ctx), "cloudflared");
    }

    static File logFile(Context ctx) {
        return new File(GatewayService.logDir(ctx), "tunnel.log");
    }

    /** 这台设备 / 这个安装包能不能跑外部二进制。 */
    static boolean supported(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) {
            return true;
        }
        int target = 28;
        try {
            target = ctx.getApplicationInfo().targetSdkVersion;
        } catch (Throwable ignored) {
        }
        return target < 29;
    }

    /** 不支持时给用户的准确原因。 */
    static String unsupportedReason(Context ctx) {
        if (!isArm64()) {
            return I18n.alt("这个安装包只带 arm64 的隧道程序，当前设备架构不支持。",
                    "This build only ships an arm64 tunnel binary; this device is not arm64.");
        }
        return I18n.alt("内置 bun 版不能运行外部程序（系统限制）。请换完整版或轻量包使用隧道。",
                "The bundled-bun build can't run external binaries (Android restriction). "
                        + "Use the full or shell build for tunnels.");
    }

    static boolean isArm64() {
        try {
            for (String abi : Build.SUPPORTED_ABIS) {
                if (abi != null && abi.toLowerCase(java.util.Locale.US).contains("arm64")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean downloaded(Context ctx) {
        File f = binary(ctx);
        return f.isFile() && f.length() == SIZE && f.canExecute();
    }

    static void delete(Context ctx) {
        File f = binary(ctx);
        if (f.exists()) {
            f.delete();
        }
        File part = new File(dir(ctx), "cloudflared.part");
        if (part.exists()) {
            part.delete();
        }
    }

    /** 有 token 且二进制就绪。 */
    static boolean ready(Context ctx) {
        return downloaded(ctx) && !Prefs.tunnelToken(ctx).isEmpty();
    }

    /** 菜单行右侧的状态字。 */
    static String statusLabel(Context ctx) {
        if (!supported(ctx)) {
            return I18n.alt("不支持", "Unsupported");
        }
        if (TunnelService.isRunning(ctx)) {
            return TunnelService.statusText(ctx);
        }
        if (!downloaded(ctx)) {
            return I18n.alt("未下载", "Not downloaded");
        }
        return I18n.alt("未连接", "Disconnected");
    }

    /**
     * 已经启用的 caller key 数量。
     *
     * <p>隧道把网关暴露到公网后，Cloudflare 转发过来的请求会被内核当成
     * 「外部请求」，必须凭 caller key 才放行。所以没有 key 时隧道能连上，
     * 但任何请求都会被拒 —— 开之前先提醒，而不是让人对着 401 猜。
     */
    static int enabledKeyCount(Context ctx) {
        File f = GatewayService.callerKeysFile(ctx);
        if (!f.isFile()) {
            return 0;
        }
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), 1 << 20)];
            int read = 0;
            while (read < buf.length) {
                int n = in.read(buf, read, buf.length - read);
                if (n <= 0) {
                    break;
                }
                read += n;
            }
            in.close();
            org.json.JSONArray arr = new org.json.JSONArray(new String(buf, 0, read, "UTF-8"));
            int n = 0;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null && !o.optBoolean("off", false)) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 目标端口：3425 只服务模型接口，3430 还带控制台。 */
    static int targetPort(Context ctx) {
        int p = Prefs.tunnelPort(ctx);
        return p == 3430 ? 3430 : 3425;
    }

    // ------------------------------------------------------------------
    // 下载
    // ------------------------------------------------------------------

    static void download(final Context ctx, final Progress progress, final Callback cb) {
        new Thread(() -> {
            String err = null;
            try {
                if (!supported(ctx)) {
                    throw new IOException(unsupportedReason(ctx));
                }
                if (!isArm64()) {
                    throw new IOException(unsupportedReason(ctx));
                }
                File dst = binary(ctx);
                File parent = dst.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException(I18n.alt("无法创建目录 ", "Can't create ") + parent);
                }
                File part = new File(parent, "cloudflared.part");
                if (part.exists() && !part.delete()) {
                    throw new IOException(I18n.alt("无法删除旧文件", "Can't delete the old file"));
                }
                String last = null;
                for (String url : candidateUrls(ctx)) {
                    try {
                        fetch(url, part, progress);
                        last = null;
                        break;
                    } catch (IOException e) {
                        last = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                if (last != null) {
                    throw new IOException(last);
                }
                long got = part.length();
                if (got != SIZE) {
                    part.delete();
                    throw new IOException(I18n.alt("文件大小不对（", "Wrong size (")
                            + got + " / " + SIZE + "）");
                }
                String hash = sha256(part);
                if (!SHA256.equalsIgnoreCase(hash)) {
                    part.delete();
                    throw new IOException(I18n.alt("校验失败，已删除下载的文件",
                            "Checksum mismatch; the download was deleted"));
                }
                dst.delete();
                if (!part.renameTo(dst)) {
                    part.delete();
                    throw new IOException(I18n.alt("无法写入 ", "Can't write ") + dst);
                }
                dst.setReadable(true, false);
                dst.setExecutable(true, false);
                GatewayService.appendLog("[tunnel] cloudflared " + VERSION + " 已就绪");
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final String e = err;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> cb.done(e));
        }, "cloudflared-download").start();
    }

    /** 先试用户在「更新设置」里配的镜像前缀，再直连 GitHub。 */
    private static String[] candidateUrls(Context ctx) {
        java.util.List<String> urls = new java.util.ArrayList<>();
        String mirror = Prefs.shellMirror(ctx);
        if (mirror != null && !mirror.isEmpty()) {
            urls.add(ShellUpdater.mirrored(mirror, DOWNLOAD_URL));
        }
        urls.add(DOWNLOAD_URL);
        return urls.toArray(new String[0]);
    }

    private static void fetch(String url, File part, Progress progress) throws IOException {
        if (!url.startsWith("https://")) {
            throw new IOException(I18n.alt("只接受 https 下载地址", "Only https downloads are allowed"));
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(20_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("User-Agent", "magpie-android-shell");
            c.setRequestProperty("Accept", "application/octet-stream");
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IOException(I18n.alt("下载失败：HTTP ", "Download failed: HTTP ") + code);
            }
            long total = c.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(c.getInputStream(), 1 << 16);
                 OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[1 << 16];
                long done = 0;
                int n;
                int tick = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if ((++tick & 15) == 0 && progress != null) {
                        progress.onProgress(done, total > 0 ? total : SIZE);
                    }
                }
                out.flush();
                if (progress != null) {
                    progress.onProgress(done, total > 0 ? total : SIZE);
                }
            }
        } finally {
            c.disconnect();
        }
    }

    private static String sha256(File f) throws IOException {
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(f), 1 << 16)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder(64);
            for (byte b : md.digest()) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e.toString());
        }
    }
}
