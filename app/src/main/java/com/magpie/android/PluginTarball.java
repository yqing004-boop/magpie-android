package com.magpie.android;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;

/** 以 npm 的 package/ 为根，流式写入 tar.gz。只写普通文件，不跟随链接。 */
final class PluginTarball {
    private static final long LIMIT = 200L * 1024 * 1024;
    private static final byte[] ZERO = new byte[1024];
    private final byte[] buffer = new byte[65536];
    private final OutputStream out;
    private long total;
    private int files;

    private PluginTarball(OutputStream out) { this.out = out; }

    static void pack(File root, File archive) throws IOException {
        File dir = root.getCanonicalFile();
        File manifest = new File(dir, "package.json");
        if (!manifest.isFile() || !manifest.getCanonicalFile().equals(manifest)) {
            throw new IOException("Invalid package.json");
        }
        try (FileOutputStream file = new FileOutputStream(archive);
             GZIPOutputStream gz = new GZIPOutputStream(new BufferedOutputStream(file), 32768)) {
            new PluginTarball(gz).walk(dir, "package/", 0);
            gz.write(ZERO);
        }
    }

    private void walk(File dir, String prefix, int depth) throws IOException {
        if (depth > 64) throw new IOException("Plugin directory is nested too deeply");
        File[] items = dir.listFiles();
        if (items == null) throw new IOException("Cannot read plugin directory");
        Arrays.sort(items);
        for (File child : items) {
            String name = child.getName();
            if (name.equals(".git") || name.equals("node_modules") || name.equals("__MACOSX")
                    || name.equals(".DS_Store") || name.equals("Thumbs.db") || name.equals(".npmrc")
                    || name.equals(".env") || name.startsWith(".env.")) continue;
            if (!child.getCanonicalFile().equals(child)) continue;
            if (name.indexOf('\\') >= 0 || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
                throw new IOException("Invalid plugin file name");
            }
            if (child.isDirectory()) walk(child, prefix + name + "/", depth + 1);
            else if (child.isFile()) write(child, prefix + name);
        }
    }

    private void write(File file, String path) throws IOException {
        if (++files > 10000) throw new IOException("Plugin has more than 10000 files");
        long size = file.length();
        if (size > LIMIT - total) throw new IOException("Plugin exceeds 200 MB");
        total += size;
        byte[] name = path.getBytes(StandardCharsets.UTF_8);
        if (name.length > 100) {
            // POSIX pax 长路径记录的长度包含它自己的十进制长度和空格，按字节计。
            byte[] field = (" path=" + path + "\n").getBytes(StandardCharsets.UTF_8);
            int n = field.length;
            while (n != field.length + Integer.toString(n).length()) {
                n = field.length + Integer.toString(n).length();
            }
            header("PaxHeader".getBytes(StandardCharsets.US_ASCII), n, 'x', 0644);
            out.write(Integer.toString(n).getBytes(StandardCharsets.US_ASCII));
            out.write(field);
            pad(n);
            name = ("package/entry-" + files).getBytes(StandardCharsets.US_ASCII);
        }
        header(name, size, '0', file.canExecute() ? 0755 : 0644);
        try (FileInputStream in = new FileInputStream(file)) {
            long left = size;
            while (left > 0) {
                int n = in.read(buffer, 0, (int) Math.min(left, buffer.length));
                if (n < 0) throw new IOException("Incomplete plugin file");
                out.write(buffer, 0, n);
                left -= n;
            }
        }
        pad(size);
    }

    private void pad(long n) throws IOException {
        out.write(ZERO, 0, (int) ((512 - n % 512) % 512));
    }

    private void header(byte[] name, long size, char type, int mode) throws IOException {
        byte[] h = new byte[512];
        System.arraycopy(name, 0, h, 0, name.length);
        octal(h, 100, 8, mode);
        octal(h, 108, 8, 0);
        octal(h, 116, 8, 0);
        octal(h, 124, 12, size);
        octal(h, 136, 12, 0);
        Arrays.fill(h, 148, 156, (byte) ' ');
        h[156] = (byte) type;
        System.arraycopy("ustar\00000".getBytes(StandardCharsets.US_ASCII), 0, h, 257, 8);
        int sum = 0;
        for (byte b : h) sum += b & 255;
        octal(h, 148, 7, sum);
        out.write(h);
    }

    private static void octal(byte[] h, int start, int width, long value) {
        h[start + width - 1] = 0;
        for (int i = start + width - 2; i >= start; i--) {
            h[i] = (byte) ('0' + (value & 7));
            value >>>= 3;
        }
    }
}
