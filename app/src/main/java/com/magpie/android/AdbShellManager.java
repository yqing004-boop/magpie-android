package com.magpie.android;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;
import java.util.Random;

import android.sun.security.x509.AlgorithmId;
import android.sun.security.x509.CertificateAlgorithmId;
import android.sun.security.x509.CertificateExtensions;
import android.sun.security.x509.CertificateIssuerName;
import android.sun.security.x509.CertificateSerialNumber;
import android.sun.security.x509.CertificateSubjectName;
import android.sun.security.x509.CertificateValidity;
import android.sun.security.x509.CertificateVersion;
import android.sun.security.x509.CertificateX509Key;
import android.sun.security.x509.KeyIdentifier;
import android.sun.security.x509.PrivateKeyUsageExtension;
import android.sun.security.x509.SubjectKeyIdentifierExtension;
import android.sun.security.x509.X500Name;
import android.sun.security.x509.X509CertImpl;
import android.sun.security.x509.X509CertInfo;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbPairingRequiredException;
import io.github.muntashirakon.adb.AdbStream;

/**
 * 无线调试（ADB over Wi-Fi）授权客户端：基于 libadb-android（Apache-2.0）。
 *
 * <p>不依赖 Shizuku。用户需在开发者选项打开「无线调试」，用配对码配对一次；
 * Android 重启后无线调试通常关闭，需重新开启（普通 App 无法自动开启）。
 * 配对私钥/证书保存在 App 私有目录，配对一次即可长期复用。
 */
final class AdbShellManager {

    private static final String TAG = "MagpieAdbShell";
    private static final String KEY_FILE = "adb_key.pk8";
    private static final String CERT_FILE = "adb_cert.der";

    private static Context appCtx;
    private static AdbConnectionManager manager;
    private static PrivateKey privateKey;
    private static Certificate certificate;

    private AdbShellManager() {
    }

    static void init(Context ctx) {
        appCtx = ctx.getApplicationContext();
    }

    static boolean isConnected() {
        try {
            return manager != null && manager.isConnected();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前连接是否支持无线调试（Android 11+）。 */
    static boolean supported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    static String describe() {
        if (!supported()) {
            return "无线调试需要 Android 11+";
        }
        if (isConnected()) {
            return "无线调试已连接（ADB shell 身份）";
        }
        return "无线调试未连接（需在开发者选项打开无线调试并配对）";
    }

    static int uid() {
        return isConnected() ? 2000 : -1;
    }

    static final class PairResult {
        final boolean ok;
        final String message;

        PairResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private static synchronized AdbConnectionManager manager(Context ctx) throws Exception {
        if (ctx != null) {
            appCtx = ctx.getApplicationContext();
        }
        if (appCtx == null) {
            throw new IllegalStateException("AdbShellManager 未初始化");
        }
        if (manager == null) {
            manager = new AdbConnectionManager(appCtx);
        }
        return manager;
    }

    /** 配对并连接；pairPort 来自「使用配对码配对设备」弹窗。 */
    static PairResult pairAndConnect(Context ctx, int pairPort, String pairingCode, int connectPort) {
        if (!supported()) {
            return new PairResult(false, "无线调试需要 Android 11 及以上");
        }
        if (pairPort <= 0 || pairingCode == null || pairingCode.trim().isEmpty()) {
            return new PairResult(false, "请填写配对端口和配对码");
        }
        try {
            AdbConnectionManager m = manager(ctx);
            if (m.isConnected()) {
                try {
                    m.disconnect();
                } catch (Throwable ignored) {
                }
            }
            // 与 libadb 示例一致：同机配对用 127.0.0.1 直连本机 adbd
            boolean paired = m.pair("127.0.0.1", pairPort, pairingCode.trim());
            if (!paired) {
                return new PairResult(false, "配对失败：配对码或端口不正确");
            }
            String connectedMsg = connectAfterPair(ctx, connectPort);
            if (connectedMsg != null) {
                return new PairResult(true, "配对成功，" + connectedMsg);
            }
            return new PairResult(true, "配对成功，但连接失败：请回无线调试主页面确认开关已打开，"
                    + "或把主页面显示的「IP 地址和端口」中的端口填入连接端口再点「仅自动连接」/重新配对");
        } catch (Throwable t) {
            Log.w(TAG, "pairAndConnect: " + t);
            return new PairResult(false, "配对失败：" + msg(t));
        }
    }

    /** 已配对过：自动通过 mDNS 查找无线调试端口并连接。 */
    static PairResult autoConnect(Context ctx) {
        if (!supported()) {
            return new PairResult(false, "无线调试需要 Android 11 及以上");
        }
        try {
            AdbConnectionManager m = manager(ctx);
            if (m.isConnected()) {
                return new PairResult(true, "无线调试已连接");
            }
            boolean ok;
            try {
                ok = m.autoConnect(ctx, 8000);
            } catch (AdbPairingRequiredException e) {
                return new PairResult(false, "尚未配对：请点「无线调试授权」输入配对码");
            }
            return ok ? new PairResult(true, "无线调试已连接")
                    : new PairResult(false, "自动连接失败：请确认无线调试已打开并已配对");
        } catch (Throwable t) {
            Log.w(TAG, "autoConnect: " + t);
            return new PairResult(false, "自动连接失败：" + msg(t));
        }
    }

    /** 手动用无线调试主页显示的端口连接（已配对时可用）。 */
    static PairResult connectPort(Context ctx, int port) {
        if (port <= 0) {
            return new PairResult(false, "请填写连接端口");
        }
        try {
            AdbConnectionManager m = manager(ctx);
            if (m.isConnected()) {
                return new PairResult(true, "无线调试已连接");
            }
            boolean ok = m.connect("127.0.0.1", port);
            return ok ? new PairResult(true, "无线调试已连接")
                    : new PairResult(false, "连接失败：端口不对或无线调试未开启");
        } catch (Throwable t) {
            return new PairResult(false, "连接失败：" + msg(t));
        }
    }

    private static String connectAfterPair(Context ctx, int connectPort) {
        try {
            AdbConnectionManager m = manager(ctx);
            try {
                if (m.autoConnect(ctx, 6000)) {
                    return "已连接";
                }
            } catch (AdbPairingRequiredException e) {
                // 配对刚完成仍未授权，尝试端口直连
            } catch (Throwable ignored) {
            }
            if (connectPort > 0) {
                try {
                    if (m.connect("127.0.0.1", connectPort)) {
                        return "已连接";
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static void disconnect() {
        try {
            if (manager != null) {
                manager.disconnect();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 以无线调试 ADB shell 身份执行命令。
     * 单行命令附带退出码标记；多行命令（heredoc）直接执行。
     */
    static ShizukuShell.Result exec(String cmd) {
        if (!isConnected()) {
            return new ShizukuShell.Result(-1, "", "无线调试未连接");
        }
        boolean wrapped = cmd != null && cmd.indexOf('\n') < 0;
        String command = wrapped
                ? "{ " + cmd + "; } 2>&1; echo __MAGPIE_RC:$?"
                : cmd;
        AdbStream stream = null;
        try {
            AdbConnectionManager m = manager(null);
            stream = m.openStream("shell:" + command);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream is = stream.openInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = is.read(b)) != -1) {
                    buf.write(b, 0, n);
                    if (buf.size() > 512 * 1024) {
                        break;
                    }
                }
            }
            String out = new String(buf.toByteArray(), "UTF-8");
            int code = 0;
            if (wrapped) {
                String marker = "__MAGPIE_RC:";
                int idx = out.lastIndexOf(marker);
                if (idx >= 0) {
                    String tail = out.substring(idx + marker.length()).trim();
                    int nl = tail.indexOf('\n');
                    if (nl >= 0) {
                        tail = tail.substring(0, nl).trim();
                    }
                    try {
                        code = Integer.parseInt(tail);
                    } catch (Throwable ignored) {
                        code = 0;
                    }
                    out = out.substring(0, idx).trim();
                }
            }
            String err = code != 0 ? (out.isEmpty() ? ("退出码 " + code) : out) : null;
            return new ShizukuShell.Result(code, out.trim(), err);
        } catch (Throwable t) {
            Log.w(TAG, "exec: " + t);
            return new ShizukuShell.Result(-1, "", "ADB 命令失败：" + msg(t));
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String msg(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------
    // 密钥 / 证书
    // ------------------------------------------------------------------

    private static final class AdbConnectionManager extends AbsAdbConnectionManager {
        private final PrivateKey key;
        private final Certificate cert;

        AdbConnectionManager(Context ctx) throws Exception {
            setApi(Build.VERSION.SDK_INT);
            setTimeout(8000, java.util.concurrent.TimeUnit.MILLISECONDS);
            setHostAddress("127.0.0.1");
            loadOrCreateKey(ctx);
            key = privateKey;
            cert = certificate;
        }

        @Override
        protected PrivateKey getPrivateKey() {
            return key;
        }

        @Override
        protected Certificate getCertificate() {
            return cert;
        }

        @Override
        protected String getDeviceName() {
            return "上游服务ADB";
        }
    }

    private static synchronized void loadOrCreateKey(Context ctx) throws Exception {
        if (privateKey != null && certificate != null) {
            return;
        }
        File dir = ctx.getFilesDir();
        File kf = new File(dir, KEY_FILE);
        File cf = new File(dir, CERT_FILE);
        if (kf.isFile() && cf.isFile()) {
            try {
                byte[] kb = readAll(kf);
                byte[] cb = readAll(cf);
                privateKey = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(kb));
                certificate = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(cb));
                return;
            } catch (Throwable t) {
                Log.w(TAG, "读取已有 ADB 密钥失败，重新生成: " + t);
            }
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        java.security.KeyPair kp = kpg.generateKeyPair();
        PublicKey pub = kp.getPublic();
        PrivateKey pri = kp.getPrivate();
        String subject = "CN=上游服务 ADB";
        String alg = "SHA256withRSA";
        Date notBefore = new Date(System.currentTimeMillis() - 24L * 3600 * 1000);
        Date notAfter = new Date(System.currentTimeMillis() + 3650L * 24 * 3600 * 1000);
        CertificateExtensions ext = new CertificateExtensions();
        ext.set("SubjectKeyIdentifier",
                new SubjectKeyIdentifierExtension(new KeyIdentifier(pub).getIdentifier()));
        X500Name name = new X500Name(subject);
        ext.set("PrivateKeyUsage", new PrivateKeyUsageExtension(notBefore, notAfter));
        X509CertInfo info = new X509CertInfo();
        info.set("version", new CertificateVersion(2));
        info.set("serialNumber",
                new CertificateSerialNumber(new Random().nextInt() & Integer.MAX_VALUE));
        info.set("algorithmID", new CertificateAlgorithmId(AlgorithmId.get(alg)));
        info.set("subject", new CertificateSubjectName(name));
        info.set("key", new CertificateX509Key(pub));
        info.set("validity", new CertificateValidity(notBefore, notAfter));
        info.set("issuer", new CertificateIssuerName(name));
        info.set("extensions", ext);
        X509CertImpl certImpl = new X509CertImpl(info);
        certImpl.sign(pri, alg);
        privateKey = pri;
        certificate = certImpl;
        try {
            writeAll(kf, pri.getEncoded());
            writeAll(cf, certImpl.getEncoded());
        } catch (Throwable t) {
            Log.w(TAG, "保存 ADB 密钥失败: " + t);
        }
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) != -1) {
                out.write(b, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }
}
