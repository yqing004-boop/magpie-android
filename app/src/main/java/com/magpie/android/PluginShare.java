package com.magpie.android;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;

/**
 * Exposes a local plugin directory as a temporary read-only bare Git repository
 * over an unauthenticated LAN HTTP server (dumb HTTP protocol).
 *
 * <p>Pure {@code java.*}; can be compiled and exercised outside Android.
 */
final class PluginShare {

    private static final int MAX_FILES = 10_000;
    private static final long MAX_TOTAL_BYTES = 200L * 1024L * 1024L;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_HTTP_LINE = 8192;
    private static final int MAX_HTTP_HEADERS = 64;
    private static final int WORKER_THREADS = 8;

    private static final Set<String> IGNORED_NAMES = new HashSet<String>();
    static {
        IGNORED_NAMES.add(".git");
        IGNORED_NAMES.add("node_modules");
        IGNORED_NAMES.add(".DS_Store");
        IGNORED_NAMES.add("Thumbs.db");
        IGNORED_NAMES.add("__MACOSX");
    }

    private static final String COMMIT_IDENT = "Magpie Share <share@local>";
    private static final String COMMIT_MESSAGE = "Magpie plugin share";

    private PluginShare() {
    }

    static final class Session implements AutoCloseable {
        public final String spec;
        public final String httpUrl;
        public final int port;
        public final String token;

        private final ServerSocket server;
        private final ExecutorService pool;
        private final File tokenDir;
        private final File repoDir;
        private final Set<Socket> clients = Collections.synchronizedSet(new HashSet<Socket>());
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Session(String spec, String httpUrl, int port, String token,
                        ServerSocket server, ExecutorService pool,
                        File tokenDir, File repoDir) {
            this.spec = spec;
            this.httpUrl = httpUrl;
            this.port = port;
            this.token = token;
            this.server = server;
            this.pool = pool;
            this.tokenDir = tokenDir;
            this.repoDir = repoDir;
        }

        private void startAcceptLoop() {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "PluginShare-accept-" + port);
            t.setDaemon(true);
            t.start();
        }

        private void acceptLoop() {
            while (!closed.get()) {
                final Socket socket;
                try {
                    socket = server.accept();
                } catch (IOException e) {
                    if (closed.get() || server.isClosed()) {
                        break;
                    }
                    // Transient accept failure: avoid spinning hot.
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                if (closed.get()) {
                    closeQuietly(socket);
                    break;
                }
                clients.add(socket);
                try {
                    pool.execute(new Runnable() {
                        @Override
                        public void run() {
                            handleClient(socket);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    clients.remove(socket);
                    closeQuietly(socket);
                }
            }
        }

        private void handleClient(Socket socket) {
            try {
                socket.setSoTimeout(15000);
                InputStream in = new BufferedInputStream(socket.getInputStream(), 4096);
                OutputStream out = socket.getOutputStream();

                String requestLine = readHttpLine(in, MAX_HTTP_LINE);
                if (requestLine == null) {
                    return;
                }
                int headerCount = 0;
                while (true) {
                    String header = readHttpLine(in, MAX_HTTP_LINE);
                    if (header == null) {
                        return;
                    }
                    if (header.isEmpty()) {
                        break;
                    }
                    if (++headerCount > MAX_HTTP_HEADERS) {
                        sendBytes(out, 431, "Request Header Fields Too Large",
                                "text/plain; charset=utf-8",
                                "Request Header Fields Too Large\n".getBytes(StandardCharsets.UTF_8),
                                false, null);
                        return;
                    }
                }

                int sp1 = requestLine.indexOf(' ');
                if (sp1 <= 0) {
                    sendBytes(out, 400, "Bad Request", "text/plain; charset=utf-8",
                            "Bad Request\n".getBytes(StandardCharsets.UTF_8), false, null);
                    return;
                }
                int sp2 = requestLine.indexOf(' ', sp1 + 1);
                String method = requestLine.substring(0, sp1);
                String target = sp2 < 0
                        ? requestLine.substring(sp1 + 1)
                        : requestLine.substring(sp1 + 1, sp2);
                boolean head = "HEAD".equals(method);
                boolean get = "GET".equals(method);
                if (!get && !head) {
                    sendBytes(out, 405, "Method Not Allowed", "text/plain; charset=utf-8",
                            "Method Not Allowed\n".getBytes(StandardCharsets.UTF_8), false,
                            "Allow: GET, HEAD");
                    return;
                }
                if (target.isEmpty()) {
                    sendBytes(out, 400, "Bad Request", "text/plain; charset=utf-8",
                            "Bad Request\n".getBytes(StandardCharsets.UTF_8), head, null);
                    return;
                }
                int q = target.indexOf('?');
                String path = q >= 0 ? target.substring(0, q) : target;
                route(out, path, head);
            } catch (SocketTimeoutException ignored) {
                // Client did not finish its request; just drop it.
            } catch (IOException ignored) {
                // Connection dropped / session closing.
            } catch (RuntimeException ignored) {
                // Never let a malformed request kill the worker thread silently.
            } finally {
                clients.remove(socket);
                closeQuietly(socket);
            }
        }

        private void route(OutputStream out, String path, boolean head) throws IOException {
            if (!isSafeRequestPath(path)) {
                sendNotFound(out, head);
                return;
            }
            String prefix = "/p/" + token + "/plugin.git";
            if (!path.startsWith(prefix)) {
                sendNotFound(out, head);
                return;
            }
            String rest = path.substring(prefix.length());
            if (!rest.startsWith("/")) {
                sendNotFound(out, head);
                return;
            }
            if (rest.equals("/HEAD")) {
                byte[] body = readRepoFile("HEAD");
                if (body == null) {
                    sendNotFound(out, head);
                } else {
                    sendBytes(out, 200, "OK", "text/plain; charset=utf-8", body, head, null);
                }
                return;
            }
            if (rest.equals("/info/refs")) {
                byte[] body = readRepoFile("info/refs");
                if (body == null) {
                    sendNotFound(out, head);
                } else {
                    sendBytes(out, 200, "OK", "text/plain; charset=utf-8", body, head, null);
                }
                return;
            }
            if (rest.equals("/refs/heads/main")) {
                byte[] body = readRepoFile("refs/heads/main");
                if (body == null) {
                    sendNotFound(out, head);
                } else {
                    sendBytes(out, 200, "OK", "text/plain; charset=utf-8", body, head, null);
                }
                return;
            }
            if (rest.equals("/objects/info/packs")) {
                sendBytes(out, 200, "OK", "text/plain; charset=utf-8", new byte[0], head, null);
                return;
            }
            if (rest.startsWith("/objects/")) {
                String tail = rest.substring("/objects/".length());
                if (tail.length() == 41 && tail.charAt(2) == '/'
                        && isLowerHex(tail.substring(0, 2))
                        && isLowerHex(tail.substring(3))) {
                    String dirName = tail.substring(0, 2);
                    String fileName = tail.substring(3);
                    File objectsDir = new File(repoDir, "objects");
                    File obj = new File(new File(objectsDir, dirName), fileName);
                    if (isInside(obj, objectsDir) && obj.isFile()) {
                        sendFile(out, obj, head);
                        return;
                    }
                }
            }
            sendNotFound(out, head);
        }

        private byte[] readRepoFile(String relativePath) {
            File f = new File(repoDir, relativePath);
            if (!isInside(f, repoDir) || !f.isFile()) {
                return null;
            }
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } catch (IOException e) {
                return null;
            } finally {
                closeQuietly(in);
            }
        }

        private void sendNotFound(OutputStream out, boolean head) throws IOException {
            sendBytes(out, 404, "Not Found", "text/plain; charset=utf-8",
                    "Not Found\n".getBytes(StandardCharsets.UTF_8), head, null);
        }

        private void sendFile(OutputStream out, File file, boolean head) throws IOException {
            FileInputStream in = null;
            try {
                in = new FileInputStream(file);
                long size = file.length();
                StringBuilder headers = new StringBuilder(256);
                headers.append("HTTP/1.1 200 OK\r\n");
                headers.append("Content-Type: application/octet-stream\r\n");
                headers.append("Content-Length: ").append(size).append("\r\n");
                headers.append("Connection: close\r\n");
                headers.append("Cache-Control: no-store\r\n");
                headers.append("\r\n");
                out.write(headers.toString().getBytes(StandardCharsets.ISO_8859_1));
                if (!head) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                    }
                }
                out.flush();
            } catch (IOException e) {
                // If we failed before sending headers, report 404; otherwise drop.
                if (in == null) {
                    sendNotFound(out, head);
                } else {
                    throw e;
                }
            } finally {
                closeQuietly(in);
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                server.close();
            } catch (IOException ignored) {
            }
            Socket[] active;
            synchronized (clients) {
                active = clients.toArray(new Socket[0]);
                clients.clear();
            }
            for (int i = 0; i < active.length; i++) {
                closeQuietly(active[i]);
            }
            try {
                pool.shutdownNow();
            } catch (RuntimeException ignored) {
            }
            try {
                pool.awaitTermination(1L, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            deleteRecursivelyQuietly(tokenDir);
        }
    }

    static Session start(File cacheDir, File pluginDir, String remoteHostHint) throws IOException {
        if (cacheDir == null) {
            throw new IOException("cacheDir is null");
        }
        validatePluginDir(pluginDir);

        String ip = selectLanIp(remoteHostHint);
        String token = randomToken();

        File shareRoot = new File(cacheDir, "plugin-share");
        File tokenDir = new File(shareRoot, token);
        File repoDir = new File(tokenDir, "plugin.git");
        boolean ok = false;
        try {
            if (!repoDir.exists() && !repoDir.mkdirs()) {
                throw new IOException("cannot create share repo dir: " + repoDir);
            }
            if (!repoDir.isDirectory()) {
                throw new IOException("share repo path is not a directory: " + repoDir);
            }
            String commitSha = buildRepository(pluginDir, repoDir);
            writeTextFile(new File(repoDir, "config"),
                    "[core]\n\trepositoryformatversion = 0\n\tfilemode = true\n\tbare = true\n");
            writeTextFile(new File(repoDir, "HEAD"), "ref: refs/heads/main\n");
            writeTextFile(new File(repoDir, "refs/heads/main"), commitSha + "\n");
            writeTextFile(new File(repoDir, "info/refs"),
                    commitSha + "\trefs/heads/main\n");
            // objects/info/packs must exist (empty means no packs, all loose objects).
            File packs = new File(repoDir, "objects/info/packs");
            if (!packs.getParentFile().isDirectory() && !packs.getParentFile().mkdirs()) {
                throw new IOException("cannot create objects/info");
            }
            writeBytes(packs, new byte[0]);

            ServerSocket server = new ServerSocket();
            try {
                server.setReuseAddress(true);
                server.bind(new java.net.InetSocketAddress(
                        InetAddress.getByName("0.0.0.0"), 0), 50);
            } catch (IOException e) {
                closeQuietly(server);
                throw e;
            }
            int port = server.getLocalPort();
            ThreadFactory tf = new ThreadFactory() {
                private final AtomicInteger seq = new AtomicInteger(1);
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "PluginShare-worker-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            };
            ExecutorService pool = Executors.newFixedThreadPool(WORKER_THREADS, tf);
            String httpUrl = "http://" + ip + ":" + port + "/p/" + token + "/plugin.git";
            String spec = "git+" + httpUrl;
            Session session = new Session(spec, httpUrl, port, token,
                    server, pool, tokenDir, repoDir);
            try {
                session.startAcceptLoop();
            } catch (RuntimeException e) {
                session.close();
                throw new IOException("cannot start share server thread", e);
            }
            ok = true;
            return session;
        } finally {
            if (!ok) {
                deleteRecursivelyQuietly(tokenDir);
            }
        }
    }

    private static void validatePluginDir(File pluginDir) throws IOException {
        if (pluginDir == null) {
            throw new IOException("pluginDir is null");
        }
        if (!pluginDir.exists() || !pluginDir.isDirectory()) {
            throw new IOException("plugin directory does not exist: " + pluginDir);
        }
        File pkg = new File(pluginDir, "package.json");
        if (!pkg.exists() || !pkg.isFile() || !pkg.canRead()) {
            throw new IOException("package.json missing or unreadable in " + pluginDir);
        }
        if (isSymbolicLink(pkg)) {
            throw new IOException("package.json must not be a symbolic link");
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(pkg);
            in.read();
        } catch (IOException e) {
            throw new IOException("package.json is not readable: " + e.getMessage(), e);
        } finally {
            closeQuietly(in);
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return hexLower(bytes);
    }

    private static String buildRepository(File pluginDir, File repoDir) throws IOException {
        File objectsDir = new File(repoDir, "objects");
        if (!objectsDir.isDirectory() && !objectsDir.mkdirs()) {
            throw new IOException("cannot create objects dir");
        }
        BuildContext ctx = new BuildContext();
        ctx.repoDir = repoDir;
        ctx.objectsDir = objectsDir;
        String treeSha = buildTree(pluginDir, ctx, 0);
        if (treeSha == null || ctx.fileCount == 0) {
            throw new IOException("plugin directory has no files to share");
        }
        long epoch = System.currentTimeMillis() / 1000L;
        String commit = "tree " + treeSha + "\n"
                + "author " + COMMIT_IDENT + " " + epoch + " +0000\n"
                + "committer " + COMMIT_IDENT + " " + epoch + " +0000\n"
                + "\n"
                + COMMIT_MESSAGE + "\n";
        return putObject(ctx, "commit", commit.getBytes(StandardCharsets.UTF_8));
    }

    private static final class BuildContext {
        File repoDir;
        File objectsDir;
        int fileCount;
        long totalBytes;
    }

    private static final class TreeEntry {
        final byte[] nameBytes;
        final byte[] sortKey;
        final String mode;
        final String shaHex;
        final byte[] shaRaw;

        TreeEntry(String name, boolean directory, String mode, String shaHex) throws IOException {
            this.nameBytes = name.getBytes(StandardCharsets.UTF_8);
            this.sortKey = (name + (directory ? "/" : "")).getBytes(StandardCharsets.UTF_8);
            this.mode = mode;
            this.shaHex = shaHex;
            this.shaRaw = parseHex(shaHex);
        }
    }

    private static final Comparator<TreeEntry> TREE_ORDER = new Comparator<TreeEntry>() {
        @Override
        public int compare(TreeEntry a, TreeEntry b) {
            byte[] x = a.sortKey;
            byte[] y = b.sortKey;
            int n = Math.min(x.length, y.length);
            for (int i = 0; i < n; i++) {
                int xv = x[i] & 0xff;
                int yv = y[i] & 0xff;
                if (xv != yv) {
                    return xv - yv;
                }
            }
            return x.length - y.length;
        }
    };

    private static String buildTree(File dir, BuildContext ctx, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("plugin directory is nested too deeply");
        }
        File[] children = dir.listFiles();
        if (children == null) {
            throw new IOException("cannot list directory: " + dir);
        }
        List<TreeEntry> entries = new ArrayList<TreeEntry>();
        for (int i = 0; i < children.length; i++) {
            File child = children[i];
            String name = child.getName();
            if (IGNORED_NAMES.contains(name)) {
                continue;
            }
            if (isSymbolicLink(child)) {
                continue;
            }
            if (child.isDirectory()) {
                String subSha = buildTree(child, ctx, depth + 1);
                if (subSha != null) {
                    entries.add(new TreeEntry(name, true, "40000", subSha));
                }
            } else if (child.isFile()) {
                ctx.fileCount++;
                if (ctx.fileCount > MAX_FILES) {
                    throw new IOException("too many files (limit " + MAX_FILES + ")");
                }
                long size = child.length();
                if (size < 0) {
                    throw new IOException("cannot read size of " + name);
                }
                ctx.totalBytes += size;
                if (ctx.totalBytes > MAX_TOTAL_BYTES) {
                    throw new IOException("plugin directory too large (limit "
                            + MAX_TOTAL_BYTES + " bytes)");
                }
                String blobSha = putBlobFile(ctx, child, size);
                String mode = child.canExecute() ? "100755" : "100644";
                entries.add(new TreeEntry(name, false, mode, blobSha));
            }
            // Other filesystem entry types (sockets, FIFOs, devices) are skipped.
        }
        if (entries.isEmpty()) {
            return null;
        }
        Collections.sort(entries, TREE_ORDER);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (int i = 0; i < entries.size(); i++) {
            TreeEntry e = entries.get(i);
            content.write(e.mode.getBytes(StandardCharsets.US_ASCII));
            content.write(' ');
            content.write(e.nameBytes);
            content.write(0);
            content.write(e.shaRaw);
        }
        return putObject(ctx, "tree", content.toByteArray());
    }

    private static String putBlobFile(BuildContext ctx, File file, long size) throws IOException {
        MessageDigest md = sha1();
        byte[] header = ("blob " + size + "\0").getBytes(StandardCharsets.US_ASCII);
        md.update(header);

        File temp = File.createTempFile("tmp-", ".obj", ctx.objectsDir);
        String sha;
        try {
            FileInputStream in = null;
            OutputStream raw = null;
            DeflaterOutputStream zout = null;
            try {
                in = new FileInputStream(file);
                raw = new FileOutputStream(temp);
                zout = new DeflaterOutputStream(raw);
                zout.write(header);
                byte[] buf = new byte[64 * 1024];
                long remaining = size;
                while (remaining > 0) {
                    int want = (int) Math.min(buf.length, remaining);
                    int n = in.read(buf, 0, want);
                    if (n < 0) {
                        throw new IOException("file changed while reading: " + file.getName());
                    }
                    md.update(buf, 0, n);
                    zout.write(buf, 0, n);
                    remaining -= n;
                }
            } finally {
                closeQuietly(zout);
                closeQuietly(raw);
                closeQuietly(in);
            }
            sha = hexLower(md.digest());
            File target = objectFile(ctx.objectsDir, sha);
            File parent = target.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create object dir");
            }
            if (target.exists()) {
                if (!temp.delete()) {
                    temp.deleteOnExit();
                }
            } else if (!temp.renameTo(target)) {
                if (!temp.delete()) {
                    temp.deleteOnExit();
                }
                throw new IOException("cannot store blob object");
            }
            return sha;
        } catch (IOException e) {
            if (temp.exists() && !temp.delete()) {
                temp.deleteOnExit();
            }
            throw e;
        } catch (RuntimeException e) {
            if (temp.exists() && !temp.delete()) {
                temp.deleteOnExit();
            }
            throw e;
        }
    }

    private static String putObject(BuildContext ctx, String type, byte[] content)
            throws IOException {
        byte[] header = (type + " " + content.length + "\0")
                .getBytes(StandardCharsets.US_ASCII);
        MessageDigest md = sha1();
        md.update(header);
        md.update(content);
        String sha = hexLower(md.digest());
        File target = objectFile(ctx.objectsDir, sha);
        if (target.isFile()) {
            return sha;
        }
        File parent = target.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create object dir");
        }
        File temp = File.createTempFile("tmp-", ".obj", parent);
        boolean moved = false;
        try {
            FileOutputStream raw = null;
            DeflaterOutputStream zout = null;
            try {
                raw = new FileOutputStream(temp);
                zout = new DeflaterOutputStream(raw);
                zout.write(header);
                zout.write(content);
                zout.finish();
            } finally {
                closeQuietly(zout);
                closeQuietly(raw);
            }
            if (target.exists() || temp.renameTo(target)) {
                moved = target.exists();
            }
            if (!moved) {
                throw new IOException("cannot store " + type + " object");
            }
            return sha;
        } finally {
            if (temp.exists()) {
                if (!temp.delete()) {
                    temp.deleteOnExit();
                }
            }
        }
    }

    private static File objectFile(File objectsDir, String sha) {
        return new File(new File(objectsDir, sha.substring(0, 2)), sha.substring(2));
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    private static String hexLower(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = digits[v >>> 4];
            out[i * 2 + 1] = digits[v & 0x0f];
        }
        return new String(out);
    }

    private static byte[] parseHex(String hex) throws IOException {
        if (hex == null || hex.length() % 2 != 0) {
            throw new IOException("bad sha hex");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IOException("bad sha hex");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static boolean isLowerHex(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    private static String selectLanIp(String remoteHostHint) throws IOException {
        Inet4Address hint = resolvePrivateIpv4(remoteHostHint);
        List<LanCandidate> candidates = new ArrayList<LanCandidate>();
        Enumeration<NetworkInterface> nis = null;
        try {
            nis = NetworkInterface.getNetworkInterfaces();
        } catch (SocketException e) {
            throw new IOException("cannot enumerate network interfaces", e);
        }
        if (nis != null) {
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null) {
                    continue;
                }
                try {
                    String name = ni.getName() == null ? "" : ni.getName();
                    if (isExcludedInterfaceName(name)
                            || ni.isLoopback()
                            || !ni.isUp()
                            || ni.isVirtual()
                            || ni.isPointToPoint()) {
                        continue;
                    }
                    List<InterfaceAddress> addrs = ni.getInterfaceAddresses();
                    if (addrs == null) {
                        continue;
                    }
                    for (int i = 0; i < addrs.size(); i++) {
                        InetAddress addr = addrs.get(i).getAddress();
                        if (!(addr instanceof Inet4Address)) {
                            continue;
                        }
                        if (addr.isLoopbackAddress()
                                || addr.isLinkLocalAddress()
                                || addr.isAnyLocalAddress()
                                || addr.isMulticastAddress()
                                || !addr.isSiteLocalAddress()) {
                            continue;
                        }
                        candidates.add(new LanCandidate(name, (Inet4Address) addr));
                    }
                } catch (SocketException ignored) {
                }
            }
        }
        if (candidates.isEmpty()) {
            throw new IOException("no LAN IPv4 address available");
        }
        Collections.sort(candidates, new Comparator<LanCandidate>() {
            @Override
            public int compare(LanCandidate a, LanCandidate b) {
                int sa = interfaceScore(a.name);
                int sb = interfaceScore(b.name);
                if (sa != sb) {
                    return sa - sb;
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        if (hint != null) {
            byte[] hb = hint.getAddress();
            for (int i = 0; i < candidates.size(); i++) {
                Inet4Address a = candidates.get(i).address;
                byte[] ab = a.getAddress();
                if (ab[0] == hb[0] && ab[1] == hb[1] && ab[2] == hb[2]) {
                    return a.getHostAddress();
                }
            }
        }
        return candidates.get(0).address.getHostAddress();
    }

    private static final class LanCandidate {
        final String name;
        final Inet4Address address;

        LanCandidate(String name, Inet4Address address) {
            this.name = name;
            this.address = address;
        }
    }

    private static int interfaceScore(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("wlan") || n.startsWith("wifi") || n.startsWith("wl")) {
            return 0;
        }
        if (n.startsWith("eth") || n.startsWith("en") || n.startsWith("rndis")
                || n.startsWith("usb")) {
            return 1;
        }
        return 2;
    }

    private static boolean isExcludedInterfaceName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.equals("lo")) {
            return true;
        }
        String[] prefixes = {
                "docker", "veth", "br-", "virbr", "tun", "tap", "wg", "tailscale",
                "utun", "dummy", "sit", "gre", "ip6tnl", "ppp", "rmnet", "ccmni",
                "pdp", "v4-", "clat", "ifb"
        };
        for (int i = 0; i < prefixes.length; i++) {
            if (n.startsWith(prefixes[i])) {
                return true;
            }
        }
        return false;
    }

    private static Inet4Address resolvePrivateIpv4(String hint) {
        if (hint == null) {
            return null;
        }
        String s = hint.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.startsWith("[") && s.endsWith("]") && s.length() > 2) {
            s = s.substring(1, s.length() - 1);
        }
        if (!s.matches("[A-Za-z0-9._-]+")) {
            return null;
        }
        try {
            InetAddress[] all = InetAddress.getAllByName(s);
            for (int i = 0; i < all.length; i++) {
                InetAddress a = all[i];
                if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                    return (Inet4Address) a;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static boolean isSafeRequestPath(String path) {
        if (path == null || !path.startsWith("/")) {
            return false;
        }
        if (path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
            return false;
        }
        int start = 1;
        while (start <= path.length()) {
            int slash = path.indexOf('/', start);
            String seg = slash < 0 ? path.substring(start) : path.substring(start, slash);
            if (seg.equals(".") || seg.equals("..")) {
                return false;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return true;
    }

    private static boolean isInside(File file, File root) {
        try {
            String rootPath = root.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            return filePath.equals(rootPath)
                    || filePath.startsWith(rootPath + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isSymbolicLink(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent == null) {
            return false;
        }
        File expected = new File(parent.getCanonicalFile(), file.getName());
        File actual = file.getCanonicalFile();
        return !expected.equals(actual);
    }

    private static String readHttpLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        boolean any = false;
        while (true) {
            int b = in.read();
            if (b == -1) {
                if (!any) {
                    return null;
                }
                break;
            }
            any = true;
            if (b == '\n') {
                break;
            }
            if (b == '\r') {
                continue;
            }
            if (buf.size() >= maxLen) {
                throw new IOException("HTTP header line too long");
            }
            buf.write(b);
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void sendBytes(OutputStream out, int code, String reason,
                                  String contentType, byte[] body, boolean head,
                                  String extraHeader) throws IOException {
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n");
        }
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: close\r\n");
        sb.append("Cache-Control: no-store\r\n");
        if (extraHeader != null) {
            sb.append(extraHeader).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!head && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static void writeTextFile(File file, String text) throws IOException {
        writeBytes(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(File file, byte[] bytes) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create dir: " + parent);
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            out.write(bytes);
            out.flush();
        } finally {
            closeQuietly(out);
        }
    }

    private static void deleteRecursivelyQuietly(File file) {
        if (file == null) {
            return;
        }
        try {
            if (file.isDirectory() && !isSymbolicLink(file)) {
                File[] children = file.listFiles();
                if (children != null) {
                    for (int i = 0; i < children.length; i++) {
                        deleteRecursivelyQuietly(children[i]);
                    }
                }
            }
            file.delete();
        } catch (RuntimeException ignored) {
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
