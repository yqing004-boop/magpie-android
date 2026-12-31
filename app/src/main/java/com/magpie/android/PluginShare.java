package com.magpie.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** 看板本地导入：只在选中的局域网地址上临时提供一个 npm 包，安装结束立即关闭。 */
final class PluginShare {
    // 与 Magpie 的 npm 包名语法一致，禁止把清单中的参数、版本或地址拼进 spec。
    private static final Pattern PACKAGE_NAME = Pattern.compile(
            "(?:@[a-z0-9][a-z0-9._~-]*/)?[a-z0-9][a-z0-9._~-]*");
    private static final int CLIENT_LIMIT = 4;

    private PluginShare() { }

    /** 不显示临时下载地址、代理认证信息或带密钥的查询参数。 */
    static String safeDetail(String text) {
        String s = text.replaceAll("(?i)(?:git\\+)?https?://\\S+", "[URL]")
                .replaceAll("(?i)/p/[0-9a-f]{32}", "/p/…")
                .replaceAll("(?i)(?:authorization|cookie|bearer|token|password|secret|api[_-]?key)\\s*[:= ]+[^\\r\\n]+", "…")
                .replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return s.length() > 360 ? s.substring(0, 360) + "…" : s;
    }

    static Session start(File workDir, File plugin, String name, String host) throws IOException {
        return serve(workDir, plugin, name, lanAddress(host));
    }

    static Session serve(File workDir, File plugin, String name, InetAddress address) throws IOException {
        if (name == null || name.length() > 214 || !PACKAGE_NAME.matcher(name).matches()) {
            throw new IOException("插件的 name 不是有效的 npm 包名");
        }
        if (!(address instanceof Inet4Address) || !(address.isSiteLocalAddress() || address.isLoopbackAddress())) {
            throw new IOException("没有可用的局域网 IPv4 地址");
        }
        File archive = File.createTempFile("npm-", ".tgz", workDir);
        ServerSocket server = null;
        boolean started = false;
        try {
            PluginTarball.pack(plugin, archive);
            server = new ServerSocket(0, CLIENT_LIMIT, address);
            Session session = new Session(server, archive, name);
            Thread listener = new Thread(session::accept, "PluginShare");
            listener.setDaemon(true);
            listener.start();
            started = true;
            return session;
        } finally {
            if (!started) {
                closeQuietly(server);
                archive.delete();
            }
        }
    }

    static final class Session implements AutoCloseable {
        final String spec;
        final String listedSpec;
        private final String path;
        private final ServerSocket server;
        private final File archive;
        private final Set<Socket> clients = new HashSet<>();
        private final ExecutorService workers = Executors.newFixedThreadPool(CLIENT_LIMIT, task -> {
            Thread t = new Thread(task, "PluginShare-download");
            t.setDaemon(true);
            return t;
        });

        private Session(ServerSocket server, File archive, String name) {
            this.server = server;
            this.archive = archive;
            byte[] random = new byte[16];
            new SecureRandom().nextBytes(random);
            StringBuilder token = new StringBuilder(32);
            for (byte b : random) {
                token.append(Character.forDigit((b & 255) >>> 4, 16));
                token.append(Character.forDigit(b & 15, 16));
            }
            path = "/p/" + token + "/plugin.tgz";
            // npm: 避免内核把包名解析成社区插件别名；安装清单只保留后半段。
            listedSpec = name + "@http://" + server.getInetAddress().getHostAddress()
                    + ":" + server.getLocalPort() + path;
            spec = "npm:" + listedSpec;
        }

        boolean matches(String value) {
            return listedSpec.equals(value) || spec.equals(value);
        }

        private void accept() {
            try {
                while (!server.isClosed()) {
                    Socket client = server.accept();
                    synchronized (clients) {
                        if (server.isClosed() || clients.size() >= CLIENT_LIMIT) {
                            closeQuietly(client);
                            continue;
                        }
                        clients.add(client);
                        workers.execute(() -> handle(client));
                    }
                }
            } catch (IOException ignored) {
                // 关闭监听也会使 accept 抛出异常。
            } finally {
                close();
            }
        }

        // 内核可能先预取，再正式安装；安全确认后还要用同一地址，不能首次 GET 就关。
        private void handle(Socket client) {
            try {
                client.setSoTimeout(10000);
                InputStream in = new BufferedInputStream(client.getInputStream());
                OutputStream out = client.getOutputStream();
                String[] request = readLine(in).split(" ", 3);
                for (int i = 0; !readLine(in).isEmpty(); i++) {
                    if (i >= 64) return;
                }
                if (request.length != 3 || !path.equals(request[1])) {
                    headers(out, "404 Not Found", 0);
                } else if (!"HEAD".equals(request[0]) && !"GET".equals(request[0])) {
                    headers(out, "405 Method Not Allowed", 0);
                } else {
                    headers(out, "200 OK", archive.length());
                    if ("GET".equals(request[0])) {
                        try (FileInputStream file = new FileInputStream(archive)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = file.read(buf)) != -1) out.write(buf, 0, n);
                        }
                    }
                }
                out.flush();
            } catch (IOException ignored) {
                // 会话结束或下载端中断。绝不记录带随机路径的请求。
            } finally {
                closeQuietly(client);
                synchronized (clients) { clients.remove(client); }
            }
        }

        @Override public void close() {
            synchronized (clients) {
                if (workers.isShutdown()) return;
                closeQuietly(server);
                for (Socket c : clients) closeQuietly(c);
                workers.shutdownNow();
                archive.delete();
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
        for (int i = 0; i < 8192; i++) {
            int b = in.read();
            if (b == -1) throw new IOException("Incomplete header");
            if (b == '\n') return bytes.toString("ISO-8859-1");
            if (b != '\r') bytes.write(b);
        }
        throw new IOException("Header too long");
    }

    private static void headers(OutputStream out, String status, long length) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: application/gzip\r\nContent-Length: "
                + length + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }

    private static boolean lan(InetAddress address) {
        return address instanceof Inet4Address && address.isSiteLocalAddress();
    }

    private static InetAddress lanAddress(String host) throws IOException {
        // 按到看板目标的实际路由选择源 IP，不假设两端都在 /24。UDP connect 不发包。
        if (host != null && !host.isEmpty()) {
            try (DatagramSocket route = new DatagramSocket()) {
                for (InetAddress peer : InetAddress.getAllByName(host)) {
                    if (!lan(peer)) continue;
                    route.connect(peer, 80);
                    InetAddress local = route.getLocalAddress();
                    if (lan(local)) return local;
                    route.disconnect();
                }
            } catch (IOException ignored) { }
        }
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        InetAddress fallback = null;
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface ni = interfaces.nextElement();
            String name = ni.getName().toLowerCase(Locale.ROOT);
            if (ni.isLoopback() || !ni.isUp() || ni.isVirtual() || ni.isPointToPoint()
                    || name.matches("(rmnet|ccmni|pdp|tun|tap|wg|veth|docker|br-|dummy|clat).*")) continue;
            Enumeration<InetAddress> addresses = ni.getInetAddresses();
            while (addresses.hasMoreElements()) {
                InetAddress a = addresses.nextElement();
                if (!lan(a)) continue;
                if (name.startsWith("wl") || name.startsWith("wifi")) return a;
                if (fallback == null) fallback = a;
            }
        }
        if (fallback != null) return fallback;
        throw new IOException("没有可用的局域网 IPv4 地址");
    }
}
