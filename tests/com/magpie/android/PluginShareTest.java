package com.magpie.android;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

/** JVM 测试，无需 Android。可选参数：暂存根目录、插件目录、清单包名，供内核联测。 */
public final class PluginShareTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static HttpURLConnection request(String url, String method, int status) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
        c.setConnectTimeout(2000);
        c.setReadTimeout(3000);
        c.setRequestMethod(method);
        check(c.getResponseCode() == status);
        return c;
    }

    public static void main(String[] args) throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        if (args.length == 3) {
            try (PluginShare.Session share = PluginShare.serve(new File(args[0]), new File(args[1]), args[2], local)) {
                System.out.println(share.spec);
                System.in.read();
            }
            return;
        }
        Path tmp = Files.createTempDirectory("plugin-share-test");
        Path plugin = Files.createDirectory(tmp.resolve("magpie-m-0.5.1(1)"));
        Path manifest = Files.writeString(plugin.resolve("package.json"), "{\"name\":\"@demo/test\",\"version\":\"1.0.0\"}");
        Path entry = Files.writeString(plugin.resolve("index.js"), "export default async () => ({})");
        Path secret = Files.writeString(plugin.resolve(".npmrc"), "not-for-export");
        Path link = Files.createSymbolicLink(plugin.resolve("link"), secret);
        Path longFile = Files.writeString(plugin.resolve("中文".repeat(30) + ".txt"), "long path data");
        Path empty = Files.createFile(plugin.resolve("empty"));
        try {
            for (String name : new String[]{"", "../demo", "foo@1.0", "-bad", "@a/b/c", "foo\nbar"}) {
                try (PluginShare.Session unexpected = PluginShare.serve(tmp.toFile(), plugin.toFile(), name, local)) {
                    throw new AssertionError("accepted invalid name");
                } catch (IOException expected) { check(expected.getMessage().contains("npm")); }
            }
            String url;
            try (PluginShare.Session s = PluginShare.serve(tmp.toFile(), plugin.toFile(), "@demo/test", local)) {
                check(s.spec.startsWith("npm:@demo/test@http://127.0.0.1:"));
                check(s.matches(s.spec.substring(4)) && s.matches(s.spec) && !s.matches("@demo/test@1.0.0"));
                url = s.spec.substring(s.spec.indexOf("http://"));
                check(PluginShare.safeDetail("400: " + url + "?token=private").equals("400: [URL]"));
                check(!PluginShare.safeDetail("Authorization: Bearer private").contains("private"));
                request(url + "/other", "GET", 404).disconnect();
                request(url.replaceFirst("/p/[^/]+/", "/p/incorrect/"), "GET", 404).disconnect();
                request(url, "POST", 405).disconnect();
                HttpURLConnection head = request(url, "HEAD", 200);
                check(head.getContentLengthLong() > 0 && head.getInputStream().read() == -1);
                head.disconnect();
                byte[] previous = null;
                for (int i = 0; i < 3; i++) {
                    HttpURLConnection get = request(url, "GET", 200);
                    try (GZIPInputStream input = new GZIPInputStream(get.getInputStream())) {
                        byte[] tar = input.readAllBytes();
                        check(previous == null || Arrays.equals(tar, previous));
                        previous = tar;
                        String text = new String(tar, StandardCharsets.UTF_8);
                        check(text.contains("package/package.json") && text.contains("package/index.js"));
                        check(text.contains("package/empty") && text.contains(" path=package/" + longFile.getFileName()));
                        check(!text.contains("not-for-export") && !text.contains("package/link"));
                    } finally { get.disconnect(); }
                }
            }
            try { request(url, "GET", 200); throw new AssertionError("share still running"); }
            catch (IOException expected) { /* 已停止监听 */ }
            check(tmp.toFile().list().length == 1);
            Files.delete(manifest);
            try (PluginShare.Session unexpected = PluginShare.serve(tmp.toFile(), plugin.toFile(), "demo", local)) {
                throw new AssertionError("missing manifest");
            } catch (IOException expected) { check(tmp.toFile().list().length == 1); }
            System.out.println("PluginShare: name, spec, GET/HEAD, repeat, long path, exclusions, redaction and cleanup passed");
        } finally {
            for (Path p : new Path[]{link, secret, entry, empty, manifest, longFile, plugin, tmp}) Files.deleteIfExists(p);
        }
    }
}
