package com.magpie.android;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * 直接跟本机 magpie 的 HTTP 接口说话，绕开 WebView。
 *
 * <p>magpie 的网页只是它 API 的一个消费方：网页能看到的用量、额度、路由，
 * 原生界面调同一批接口就能拿到，省掉一整个 WebView 的渲染开销。
 *
 * <p>鉴权跟壳里 WebView 用的是同一个 Cookie：{@code magpie_web_<webPort>=<webKey>}
 * （见 magpie internal/gui/web.go 的 webGuard）。
 *
 * <p>这些是 magpie 的内部接口，不是稳定公开 API。所以每个方法都只回
 * {@link Result}，解析失败由调用方自己兜底 —— 界面永远不能因为 magpie
 * 改了字段就整页白屏。
 */
final class MagpieApi {

    private static final String TAG = "MagpieApi";

    /** 401 自愈防抖：30 秒内最多自愈一次，避免多页面并发触发连环重启。 */
    private static final java.util.concurrent.atomic.AtomicLong lastHealAt =
            new java.util.concurrent.atomic.AtomicLong(0);
    /** 连续自愈失败计数：连续 2 次就长退避 5 分钟，避免无限重启。 */
    private static final java.util.concurrent.atomic.AtomicInteger healFails =
            new java.util.concurrent.atomic.AtomicInteger(0);
    /** 自愈成功的时间戳；MainActivity 看到它变化就重新加载 WebView（让 ?k= 用上新 key）。 */
    public static volatile long webHealAt;

    /** 看板登录握手得到的 Cookie：base|key -> Cookie 头（服务端命名，端口/反代无关）。 */
    private static final java.util.Map<String, String> DASH_COOKIE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 单次响应读多大就停。
     *
     * <p>{@code /api/gateway/history?day=<今天>} 在忙碌的一天能到 17 MB
     * （每条请求都带着完整的 order/left 路由池），8 MB 根本不够——截断后
     * JSON 解析失败，页面上就是「没有记录」。给到 64 MB 留足余量。
     */
    private static final int MAX_BODY = 64 << 20;

    // ------------------------------------------------------------------
    // 超时：集中放这里，别每个调用点各写一套
    // ------------------------------------------------------------------

    /** 本机回环，连不上基本就是网关没起来，不用等。 */
    static final int CONNECT_MS = 6000;
    /** 普通 JSON（用量、分组、供应商缓存）。 */
    static final int READ_MS = 25000;
    /** 要问供应商的（额度），本来就慢。 */
    static final int READ_SLOW_MS = 32000;
    /** 长轮询挂住的上限，比网关自己的 25 秒多一点。 */
    static final int READ_POLL_MS = 26000;
    /** 写类操作（保存供应商会顺手拉模型表）。 */
    static final int WRITE_MS = 120000;

    private MagpieApi() {
    }

    static final class Result {
        int code;
        String body;
        String error;
        /** 响应超过 {@link #MAX_BODY} 被截断了。 */
        boolean truncated;
        /** magpie 说「额度正读着，这还只是旧卡」时为 true（X-Magpie-Reading: 1）。 */
        boolean reading;

        /** 失败原因：优先用 error，没有就给一句兜底文案。 */
        String detail() {
            return error == null || error.isEmpty() ? "核心未响应" : error;
        }

        boolean ok() {
            // 截断的响应 body 是残缺串，解析会失败：当成失败走 why() 提示，别让调用方进成功分支后拿到 null。
            return error == null && code == 200 && body != null && !truncated;
        }

        JSONObject json() {
            try {
                return new JSONObject(body);
            } catch (Exception e) {
                return null;
            }
        }

        JSONArray array() {
            try {
                return new JSONArray(body);
            } catch (Exception e) {
                return null;
            }
        }

        /** 给界面看的一句话：连不上 / 401 / 500 / 解析失败。 */
        String why() {
            if (error != null) {
                return error;
            }
            if (code == 401) {
                return "密钥不对（magpie 拒绝了这次请求）";
            }
            if (code != 200) {
                // 非 200 的响应体里常有具体原因（captcha / own-app / 上游报错），
                // 原来只报状态码，真正的原因到不了 UI
                String detail = bodyError(body);
                return detail.isEmpty() ? ("magpie 返回 " + code)
                        : ("magpie 返回 " + code + "：" + detail);
            }
            if (truncated) {
                return "返回内容超过 " + (MAX_BODY >> 20) + "MB 被截断";
            }
            return "返回内容读不出来";
        }
    }

    /**
     * 从响应体里抠出人可读的错误信息。
     *
     * <p>magpie 的错误体有多种形状：{@code {"error":"..."}}、
     * {@code {"msg":"..."}}、{@code {"message":"..."}}、
     * 或者 {@code {"ok":false,"message":"..."}}。只在前 4KB 里找，
     * 不解析整棵大树。
     */
    static String bodyError(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        String head = body.length() > 4096 ? body.substring(0, 4096) : body;
        try {
            org.json.JSONObject o = new org.json.JSONObject(head);
            for (String k : new String[]{"error", "msg", "message", "detail"}) {
                String v = o.optString(k, "");
                if (!v.isEmpty() && !"null".equals(v)) {
                    return v;
                }
            }
            if (o.has("ok") && !o.optBoolean("ok", true)) {
                return "操作未成功";
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static String base(Context ctx) {
        if (Prefs.dashboardActive(ctx)) {
            return normalizeBase(Prefs.dashboardUrl(ctx));
        }
        return "http://" + Prefs.browserHost(ctx) + ":" + GatewayService.webPort(ctx);
    }

    private static String normalizeBase(String url) {
        String u = url == null ? "" : url.trim();
        if (u.isEmpty()) {
            return "";
        }
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            u = "http://" + u;
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    /** 从看板地址里取端口（远端 magpie 的网页端口）；没写端口时按协议默认。 */
    static int dashboardPort(Context ctx) {
        try {
            java.net.URI uri = java.net.URI.create(normalizeBase(Prefs.dashboardUrl(ctx)));
            int p = uri.getPort();
            if (p > 0) {
                return p;
            }
            return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        } catch (Throwable ignored) {
            return GatewayService.webPort(ctx);
        }
    }

    static String cookie(Context ctx) {
        if (Prefs.dashboardActive(ctx)) {
            return dashboardCookie(ctx);
        }
        return "magpie_web_" + GatewayService.webPort(ctx) + "=" + Prefs.webKey(ctx);
    }

    /**
     * 看板 Cookie：优先用服务端握手下发的 cookie。
     *
     * <p>本地直连时 cookie 名是 {@code magpie_web_<端口>}，和网关自己的端口一致。
     * 走 Cloudflare 隧道 / 反向代理后，URL 端口变成 443，而网关仍按自己的本地端口
     * 认 cookie，名字对不上就会 401（浏览器能用、App 不能用）。所以先访问
     * {@code /?k=} 让服务端下发它自己命名的 cookie，再复用。
     */
    private static String dashboardCookie(Context ctx) {
        String base = base(ctx);
        String key = Prefs.dashboardKey(ctx);
        String cacheKey = base + "|" + key;
        String hit = DASH_COOKIE.get(cacheKey);
        if (hit != null) {
            return hit;
        }
        String login = loginCookies(base, key);
        String out = login != null ? login : fallbackDashboardCookie(dashboardPort(ctx), key);
        // 握手失败也缓存回退值：避免每个请求都先多打一次登录页；401 时清掉重试。
        DASH_COOKIE.put(cacheKey, out);
        return out;
    }

    /** 远端地址/密钥变了，重新握手。 */
    static void clearDashboardAuth() {
        DASH_COOKIE.clear();
    }

    /**
     * 访问 {@code /?k=<key>}，收集 Set-Cookie 里 {@code magpie_web_*} 的条目。
     * 最多跟 3 次重定向；拿不到返回 null。
     */
    static String loginCookies(String base, String key) {
        String k = key == null ? "" : key.trim();
        if (base == null || base.isEmpty() || k.isEmpty()) {
            return null;
        }
        HttpURLConnection c = null;
        try {
            URL u = new URL(base + "/?k=" + URLEncoder.encode(k, "UTF-8"));
            for (int hop = 0; hop < 4; hop++) {
                c = openMaybeLocal(u);
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(CONNECT_MS);
                c.setReadTimeout(8000);
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml");
                int code = c.getResponseCode();
                String cookies = cookiesFrom(c);
                if (cookies != null) {
                    return cookies;
                }
                if (code < 300 || code >= 400) {
                    return null;
                }
                String loc = c.getHeaderField("Location");
                if (loc == null || loc.isEmpty()) {
                    return null;
                }
                u = new URL(u, loc);
                c.disconnect();
                c = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "dashboard login failed: " + t);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return null;
    }

    /** 从响应头里拼出所有 {@code magpie_web_*=...}（Android 会把多值放进列表）。 */
    private static String cookiesFrom(HttpURLConnection c) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, java.util.List<String>> e : c.getHeaderFields().entrySet()) {
            String name = e.getKey();
            if (name == null || !"Set-Cookie".equalsIgnoreCase(name)) {
                continue;
            }
            for (String raw : e.getValue()) {
                if (raw == null) {
                    continue;
                }
                int semi = raw.indexOf(';');
                String pair = (semi >= 0 ? raw.substring(0, semi) : raw).trim();
                if (pair.startsWith("magpie_web_") && pair.indexOf('=') > 0) {
                    if (sb.length() > 0) {
                        sb.append("; ");
                    }
                    sb.append(pair);
                }
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 服务端没下发 cookie 时，按常见端口各带一份（网关默认 3430；反代可能是 80/443）。 */
    private static String fallbackDashboardCookie(int urlPort, String key) {
        String k = key == null ? "" : key.trim();
        StringBuilder sb = new StringBuilder();
        int[] ports = {urlPort, 3430, 80, 443};
        for (int p : ports) {
            if (p <= 0) {
                continue;
            }
            String pair = "magpie_web_" + p + "=" + k;
            if (sb.indexOf(pair) >= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(pair);
        }
        return sb.toString();
    }

    /** 页面缓存键：看板模式下带上远端地址，避免和本机缓存混用。 */
    static String cacheKey(Context ctx, String path) {
        if (Prefs.dashboardActive(ctx)) {
            return "dash|" + base(ctx) + "|" + path;
        }
        return path;
    }

    /** 看板模式测试连接：直接探测远端 /api/state?last=1，返回 null=成功，否则错误文案。 */
    static String testDashboard(String url, String key) {
        String b = normalizeBase(url);
        if (b.isEmpty()) {
            return "请填写地址";
        }
        String k = key == null ? "" : key.trim();
        int port = 443;
        try {
            java.net.URI uri = java.net.URI.create(b);
            port = uri.getPort() > 0 ? uri.getPort()
                    : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
        } catch (Throwable ignored) {
        }
        // 先用常见端口拼 cookie（本地直连时端口本来就对）；被拒再走登录页握手，
        // 这样 Cloudflare 隧道/反向代理（URL 是 443、网关实际在 3430）也能连上。
        String why = probeDashboard(b, fallbackDashboardCookie(port, k));
        if (why != null && why.contains("HTTP 401")) {
            String login = loginCookies(b, k);
            if (login != null) {
                String again = probeDashboard(b, login);
                if (again == null) {
                    return null;
                }
                why = again;
            }
        }
        return why;
    }

    /** 用指定 Cookie 探测一次；成功返回 null。 */
    private static String probeDashboard(String b, String cookie) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(b + "/api/state?last=1");
            c = openMaybeLocal(u);
            c.setRequestMethod("GET");
            c.setRequestProperty("Cookie", cookie);
            c.setRequestProperty("Accept", "application/json");
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            int code = c.getResponseCode();
            if (code == 200) {
                return null;
            }
            if (code == 401 || code == 403) {
                return "密钥不对或没填（HTTP " + code + "）";
            }
            return "远端返回 HTTP " + code;
        } catch (Throwable t) {
            String m = t.getMessage();
            return "连不上：" + (m == null || m.isEmpty() ? t.getClass().getSimpleName() : m);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    // ------------------------------------------------------------------
    // 具体接口
    // ------------------------------------------------------------------

    /** 一个周期的用量总览：总量、时间序列、按 agent/模型/账号分组。 */
    static Result usage(Context ctx, String period) {
        return get(ctx, "/api/usage?period=" + period, CONNECT_MS, READ_MS);
    }

    /** 带自定义读超时（有缓存时用快超时，尽快结束等待）。 */
    static Result usage(Context ctx, String period, int readMs) {
        return get(ctx, "/api/usage?period=" + period, CONNECT_MS, readMs);
    }

    /** 请求明细（账本）：rows / total / by / through / direct。 */
    static Result requests(Context ctx, String period, int limit) {
        return get(ctx, "/api/usage/requests?period=" + period + "&limit=" + limit,
                CONNECT_MS, READ_MS);
    }

    static Result requests(Context ctx, String period, int limit, int readMs) {
        return get(ctx, "/api/usage/requests?period=" + period + "&limit=" + limit,
                CONNECT_MS, readMs);
    }

    /** Filtered recent-request rows (same provider/model parameters as usageFiltered). */
    static Result requestsFiltered(Context ctx, String period, String provider, String model,
                                  int limit, int readMs) {
        StringBuilder q = new StringBuilder("/api/usage/requests?period=");
        q.append(android.net.Uri.encode(period));
        if (provider != null && !provider.isEmpty()) q.append("&provider=").append(android.net.Uri.encode(provider));
        if (model != null && !model.isEmpty()) q.append("&model=").append(android.net.Uri.encode(model));
        q.append("&limit=").append(limit);
        return get(ctx, q.toString(), CONNECT_MS, readMs);
    }

    /**
     * 按供应商/模型筛选的用量聚合：走 {@code /api/usage/requests}（limit=1，只取顶层聚合，不含明细行）。
     *
     * <p>provider/model 传空串表示「全部」。返回的 Result.body 顶层结构与 {@code /api/usage} 类似：
     * calls/errors/retried/canceled/input/output/cache_read/cache_write/reasoning/cost/unpriced/
     * timed/ttft_ms/decode_ms/decode_out/decode_n/rates/up_bytes/down_bytes… + series[] + by{...}。
     */
    public static Result usageFiltered(Context ctx, String period, String provider, String model) {
        return usageFiltered(ctx, period, provider, model, READ_MS);
    }

    public static Result usageFiltered(Context ctx, String period, String provider, String model,
                                       int readMs) {
        StringBuilder q = new StringBuilder("/api/usage/requests?period=");
        q.append(android.net.Uri.encode(period));
        if (provider != null && !provider.isEmpty()) {
            q.append("&provider=").append(android.net.Uri.encode(provider));
        }
        if (model != null && !model.isEmpty()) {
            q.append("&model=").append(android.net.Uri.encode(model));
        }
        q.append("&limit=1");
        return get(ctx, q.toString(), CONNECT_MS, readMs);
    }

    /**
     * 额度卡。magpie 读供应商要十几秒：第一次问往往先给旧卡，并在
     * X-Magpie-Reading: 1 里说「正在读」。这里不等它读完 —— 先把手上的画出来，
     * 页面看到 {@link Result#reading} 自己再排一次延后重取。
     */
    static Result quotas(Context ctx) {
        return get(ctx, "/api/usage/quotas", CONNECT_MS, READ_SLOW_MS);
    }

    static Result quotas(Context ctx, int readMs) {
        return get(ctx, "/api/usage/quotas", CONNECT_MS, readMs);
    }

    /** 路由组：成员顺序、会话保持、首字超时。 */
    static Result groups(Context ctx) {
        return get(ctx, "/api/groups", CONNECT_MS, READ_MS);
    }

    /** 网关 + 供应商（很大，只在账号页需要启停标记时才拉）。 */
    static Result providersLast(Context ctx) {
        return get(ctx, "/api/providers?last=1", CONNECT_MS, READ_MS);
    }

    static Result providersLast(Context ctx, int readMs) {
        return get(ctx, "/api/providers?last=1", CONNECT_MS, readMs);
    }

    /**
     * 供应商全量列表。
     *
     * <p>为什么要有这个：{@code ?last=1} 返回的是「上一次读到的缓存」，
     * 如果这台手机从来没打开过网页的供应商页，缓存就是 {@code null}，
     * 原生界面于是拿不到任何 keyList —— 启停按钮就永远找不到账号
     * （抖「这个账号没在供应商列表里找到」）。所以找不到时用这个兜底。
     *
     * <p>这个响应比 last=1 大（含模型表），所以只在必要时用。
     */
    static Result providersFull(Context ctx) {
        return get(ctx, "/api/providers", CONNECT_MS, READ_SLOW_MS);
    }

    /**
     * 全量供应商列表 + 强制拉一次新模型。
     *
     * <p>{@code ?wait} 会让 magpie 同步执行 {@code provider.FetchNew}（最多等
     * 8 秒），所以返回的模型表是**刚向各家供应商要过的**，而不是上次缓存。
     * 这是「手动刷新模型」按钮背后的那个接口。
     */
    static Result providersWait(Context ctx) {
        return get(ctx, "/api/providers?wait", CONNECT_MS, WRITE_MS);
    }

    /** 一条请求的原文：{@code {headers, requestBody, responseBody, …}}。 */
    static Result gatewayCall(Context ctx, long routeId) {
        return get(ctx, "/api/gateway/call?route=" + routeId, CONNECT_MS, READ_SLOW_MS);
    }

    /** 设置与网关状态（?last=1 是上次缓存，秒回）。 */
    static Result stateLast(Context ctx) {
        return get(ctx, "/api/state?last=1", CONNECT_MS, READ_MS);
    }

    static Result stateLast(Context ctx, int readMs) {
        return get(ctx, "/api/state?last=1", CONNECT_MS, readMs);
    }

    /**
     * 从 /api/caller-keys 的响应里取密钥数组。
     *
     * <p>内核返回的是 JSON 对象 {@code {"keys":[...],...}}，不是顶层数组；
     * 旧代码用 {@code Result.array()} 永远解析成 null。这里兼容两种格式。
     */
    static JSONArray callerKeys(Result r) {
        if (r == null || !r.ok()) {
            return null;
        }
        JSONObject o = r.json();
        if (o != null) {
            JSONArray keys = o.optJSONArray("keys");
            if (keys != null) {
                return keys;
            }
        }
        return r.array();
    }

    // ------------------------------------------------------------------
    // 传输层
    // ------------------------------------------------------------------

    /** 原始 GET：不做 401 自愈（自愈/探活内部用它，避免递归）。 */
    private static Result getOnce(Context ctx, String path, int connectMs, int readMs) {
        warnIfMainThread("GET", path);
        Result r = req(ctx, "GET", path, null, connectMs, readMs);
        // 成功的 GET 自动写页面缓存（供「先缓存后刷新」）；失败/异常不影响返回。
        // 但「额度还在读」的部分响应不能写：它带 X-Magpie-Reading:1，
        // 内容只填了一部分账号，原来会覆盖掉上一次的完整缓存。
        try {
            if (r != null && r.ok() && r.body != null && !r.reading) {
                PageCache.put(ctx, cacheKey(ctx, path), r.body);
                // /api/state 带内核的美元→人民币汇率（fx.rate），缓存给 NativeData.cost 换算
                if (path != null && path.startsWith("/api/state") && r.body.contains("\"fx\"")) {
                    JSONObject o = new JSONObject(r.body);
                    JSONObject fx = o.optJSONObject("fx");
                    double rate = fx == null ? 0 : fx.optDouble("rate", 0);
                    if (rate > 0 && rate < 100) {
                        NativeData.setCurrencyRate(rate);
                        Prefs.setFxRate(ctx, rate);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return r;
    }

    /** GET + 401 自愈：检测到 401 就重启网关对齐 key，然后只重试一次。 */
    static Result get(Context ctx, String path, int connectMs, int readMs) {
        Result r = getOnce(ctx, path, connectMs, readMs);
        // req 在异常时返回 null（见 req 末尾的 catch）。以前这里直接摸
        // r.code，网络一抖就 NPE —— 调用方的 catch 又把异常吞掉，
        // 表现为「请求没发出去、界面没反应」，极难定位。
        if (r == null) {
            Result fail = new Result();
            fail.code = -1;
            fail.error = "连不上核心（网关可能没起）";
            return fail;
        }
        if (r.code != 401) {
            return r;
        }
        // 看板模式读的是远端 magpie：401 不能重启本机网关去「自愈」
        if (Prefs.dashboardActive(ctx)) {
            r.error = "远端 magpie 拒绝访问（密钥不对，HTTP 401）";
            return r;
        }
        // 端口被别人占着 → 重启自己的网关不可能成功，别再自愈循环
        if (GatewayService.portConflict != 0) {
            return r;
        }
        if (!claimHeal()) {
            return r; // 30 秒防抖内：不再自愈，原结果返回
        }
        final Context app = ctx.getApplicationContext();
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            // 主线程绝不 sleep：异步自愈，本次直接返回原结果
            new Thread(() -> heal(app), "magpie-key-heal").start();
            return r;
        }
        if (heal(app)) {
            r = getOnce(ctx, path, connectMs, readMs); // 只重试一次
        }
        return r;
    }

    /** 抢占一次自愈名额（30 秒一个）。 */
    private static boolean claimHeal() {
        long now = System.currentTimeMillis();
        long prev = lastHealAt.get();
        if (now - prev < 30_000) {
            return false;
        }
        return lastHealAt.compareAndSet(prev, now);
    }

    /** 重启网关并等它就绪（最多 15s）。成功返回 true。只能在后台线程调用（会 sleep）。 */
    private static boolean heal(Context ctx) {
        try {
            GatewayService.appendLog("检测到 401（密钥不同步），重启网关对齐 key");
            GatewayService.restart(ctx);
            long end = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < end) {
                Thread.sleep(600);
                Result probe = getOnce(ctx, "/api/state?last=1", 1500, 2500);
                if (probe.code == 200) {
                    GatewayService.appendLog("密钥自愈完成");
                    webHealAt = System.currentTimeMillis();
                    healFails.set(0);
                    return true;
                }
            }
            GatewayService.appendLog("密钥自愈超时（15 秒）");
        } catch (Throwable t) {
            GatewayService.appendLog("密钥自愈失败：" + t);
        }
        try {
            String lk = Prefs.webKey(ctx);
            GatewayService.appendLog("密钥自愈失败，本地 key="
                    + (lk != null && lk.length() >= 8 ? lk.substring(0, 8) + "…" : "?"));
        } catch (Throwable ignored) {
        }
        // 连续失败 2 次 → 长退避 5 分钟，避免无限重启循环
        if (healFails.incrementAndGet() >= 2) {
            lastHealAt.set(System.currentTimeMillis() + 5 * 60_000L);
            GatewayService.appendLog("密钥自愈连续失败 2 次，暂停 5 分钟再试");
        }
        return false;
    }

    /** 取某个 path 的缓存 Result（ok=true、body=缓存）；没有缓存返回 null。 */
    static Result cached(Context ctx, String path) {
        try {
            String b = PageCache.get(ctx, cacheKey(ctx, path));
            if (b == null || b.isEmpty()) {
                return null;
            }
            Result r = new Result();
            r.code = 200;
            r.body = b;
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 诊断类 POST（如 /api/served/check）：看板模式也允许，因为不改远端配置；
     * 不做 401 自愈重启（远端 401 只会是密钥不对）。
     */
    static Result postDiag(Context ctx, String path, String json, int readMs) {
        Result r = req(ctx, "POST", path, json, CONNECT_MS, readMs);
        if (r == null) {
            Result fail = new Result();
            fail.code = -1;
            fail.error = "连不上核心（网关可能没起）";
            return fail;
        }
        return r;
    }

    static Result post(Context ctx, String path, String json, int readMs) {
        // 看板模式：写接口同样放行，直接作用到远端 magpie（和本机模式一致）。
        // 只读限制只剩「操作本机」的功能（重启本机网关、日志、备份、测速、本地归档）。
        Result r = req(ctx, "POST", path, json, CONNECT_MS, readMs);
        if (r == null) {
            Result fail = new Result();
            fail.code = -1;
            fail.error = "连不上核心（网关可能没起）";
            return fail;
        }
        if (r.code == 401 && GatewayService.portConflict == 0 && claimHeal()) {
            final Context app = ctx.getApplicationContext();
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                new Thread(() -> heal(app), "magpie-key-heal").start();
            } else if (heal(app)) {
                r = req(ctx, "POST", path, json, CONNECT_MS, readMs); // 只重试一次
            }
        }
        return r;
    }

    /** 主线程调用记一次（不抛，避免把已有调用方直接打断）。 */
    private static void warnIfMainThread(String method, String path) {
        try {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                AppTrace.add("api", "主线程发起网络请求: " + method + " " + path);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 访问本机回环端口时禁用系统代理，防止 VPN/全局 HTTP 代理把本地 API 请求转走。 */
    static HttpURLConnection openMaybeLocal(URL u) {
        try {
            String h = u.getHost();
            if ("127.0.0.1".equals(h) || "localhost".equalsIgnoreCase(h) || "::1".equals(h)) {
                return (HttpURLConnection) u.openConnection(java.net.Proxy.NO_PROXY);
            }
        } catch (Throwable ignored) {
        }
        try {
            return (HttpURLConnection) u.openConnection();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static Result req(Context ctx, String method, String path, String body,
                              int connectMs, int readMs) {
        Result r = reqOnce(ctx, method, path, body, connectMs, readMs);
        // 看板模式 401：可能是 Cookie 名不符（穿透/反代）或远端换了 k，
        // 重新握手后只重试一次；本地 401 仍走网关自愈，不在这里重试。
        if (r != null && (r.code == 401 || r.code == 403) && Prefs.dashboardActive(ctx)) {
            clearDashboardAuth();
            Result again = reqOnce(ctx, method, path, body, connectMs, readMs);
            if (again != null) {
                return again;
            }
        }
        return r;
    }

    private static Result reqOnce(Context ctx, String method, String path, String body,
                                  int connectMs, int readMs) {
        Result r = new Result();
        long t0 = System.nanoTime();
        HttpURLConnection c = null;
        try {
            URL url = new URL(base(ctx) + path);
            c = openMaybeLocal(url);
            c.setRequestMethod(method);
            c.setRequestProperty("Cookie", cookie(ctx));
            c.setRequestProperty("Accept", "application/json");
            // 让隧道/反代用 gzip 传 JSON：受限带宽下体积能小好几倍；
            // 服务端不支持时不会带 Content-Encoding，读取逻辑不受影响。
            c.setRequestProperty("Accept-Encoding", "gzip");
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            r.code = c.getResponseCode();
            r.reading = "1".equals(c.getHeaderField("X-Magpie-Reading"));
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                in = maybeGzip(c, in);
                ByteArrayOutputStream buf = new ByteArrayOutputStream(1 << 16);
                r.truncated = readInto(in, buf, ctx);
                // 直接从缓冲解出字符串，省掉 toByteArray() 的那份整块拷贝（峰值内存减半）。
                r.body = buf.toString(StandardCharsets.UTF_8.name());
            } else {
                r.body = "";
            }
            AppTrace.add("api", method + " " + path + " -> " + r.code + " "
                    + AppTrace.msSince(t0) + "ms");
        } catch (Throwable t) {
            // 兜住 OOM 等 Error：大响应（history 一天可达 17MB）解析时可能抛 OutOfMemoryError，
            // 之前只 catch(Exception) 接不住会让整页崩掉。这里转成一句可读错误。
            r.error = t instanceof OutOfMemoryError
                    ? "内容太大，内存不足（可减少 history 天数或稍后重试）"
                    : message(t);
            Log.w(TAG, method + " " + path + " 失败: " + r.error);
            AppTrace.add("api", method + " " + path + " !! " + t.getClass().getSimpleName()
                    + " " + AppTrace.msSince(t0) + "ms (" + r.error + ")");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return r;
    }

    /**
     * 把 in 读完塞进 buf；超过上限就停并返回 true。
     *
     * <p>看板模式可选限速（KB/s）：按已读字节数把速度压在设定值附近，
     * 避免一次大响应把内网穿透的带宽吃满。
     */
    private static boolean readInto(InputStream in, ByteArrayOutputStream buf, Context ctx)
            throws Exception {
        int limitKb = ctx != null && Prefs.dashboardActive(ctx)
                ? Prefs.dashboardRateLimitKb(ctx) : 0;
        long bytesPerSec = limitKb * 1024L;
        long started = System.currentTimeMillis();
        long total = 0;
        byte[] b = new byte[1 << 15];
        int n;
        try {
            while ((n = in.read(b)) != -1) {
                buf.write(b, 0, n);
                total += n;
                if (buf.size() > MAX_BODY) {
                    return true;
                }
                if (bytesPerSec > 0) {
                    long shouldTake = total * 1000L / bytesPerSec;
                    long spent = System.currentTimeMillis() - started;
                    if (shouldTake > spent) {
                        Thread.sleep(Math.min(200L, shouldTake - spent));
                    }
                }
            }
            return false;
        } finally {
            in.close();
        }
    }

    /**
     * 按需解 gzip。
     *
     * <p>只有响应头声明 gzip 且开头真的是 gzip 魔数才解压；代理谎报编码时
     * 原样返回，不会因为“解不开”把正常数据丢掉。
     */
    private static InputStream maybeGzip(HttpURLConnection c, InputStream in) throws IOException {
        String enc = c.getContentEncoding();
        if (enc == null || !enc.toLowerCase(Locale.US).contains("gzip")) {
            return in;
        }
        PushbackInputStream pin = new PushbackInputStream(in, 2);
        byte[] magic = new byte[2];
        int n = pin.read(magic);
        if (n > 0) {
            pin.unread(magic, 0, n);
        }
        if (n == 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b) {
            return new GZIPInputStream(pin);
        }
        return pin;
    }

    private static String message(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) {
            m = e.getClass().getSimpleName();
        }
        if (m.contains("Connection refused") || m.contains("ECONNREFUSED")) {
            return "网关没在运行";
        }
        if (m.contains("timed out") || m.contains("timeout")) {
            return "网关响应超时";
        }
        return m;
    }
}
