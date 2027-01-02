package com.magpie.android;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Cloudflare 隧道（命名隧道）整页。
 *
 * <p>入口在「设置 → 看板模式」下面。设计上只做三件事：
 * <ul>
 *   <li>告诉用户现在是什么状态：程序下没下、隧道连没连；</li>
 *   <li>让用户自己决定要不要下载那 38 MB 的 cloudflared；</li>
 *   <li>把 token / 目标端口 / 开机自启收在一页里，改完就能启停。</li>
 * </ul>
 *
 * <p>为什么不在安装包里带这个程序：绝大多数人不需要公网访问，
 * 白占 38 MB 且每次升级都要跟着动。下载前会明确提示体积和来源。
 *
 * <p>安全：Cloudflare 控制台里的 Service URL 要填 {@code http://localhost:3425}
 * （纯接口）或 {@code 3430}（含控制台）。cloudflared 会补 X-Forwarded-For，
 * 内核因此把这些请求当外部请求，必须凭 caller key 放行 —— 开隧道前会检查
 * 有没有启用的 key，没有就提醒。
 */
public class TunnelActivity extends I18nActivity {

    private Ui ui;
    private LinearLayout content;

    private TextView statusText;
    private TextView statusSub;
    private TextView detailText;
    private TextView logText;
    private TextView downloadLabel;
    private LinearLayout startBtn;

    private EditText tokenField;
    private EditText hostField;
    private Switch autoStart;

    private int port = 3425;
    private boolean downloading;
    private final Handler tick = new Handler(Looper.getMainLooper());
    private final Runnable refreshLoop = new Runnable() {
        @Override
        public void run() {
            refresh();
            tick.postDelayed(this, 1200);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        port = Prefs.tunnelPort(this);

        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.pageBg());
        setContentView(root);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(ui.pageBg());
        }

        // 顶栏：返回 + 标题
        LinearLayout top = ui.row();
        top.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(8));
        root.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        top.setOnApplyWindowInsetsListener((v, insets) -> {
            int topPx = insets.getSystemWindowInsetTop();
            top.setPadding(ui.dp(14), topPx + ui.dp(8), ui.dp(14), ui.dp(8));
            return insets.consumeSystemWindowInsets();
        });

        TextView back = ui.text("‹", 30, M3.PRIMARY, true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(ui.dp(2), 0, ui.dp(10), ui.dp(2));
        back.setOnClickListener(v -> finish());
        top.addView(back);

        TextView title = ui.text(I18n.alt("Cloudflare 隧道", "Cloudflare Tunnel"),
                20, M3.ON_SURFACE, true);
        top.addView(title, ui.weight(1));

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        content = ui.column();
        content.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(28));
        sc.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        buildStatusCard();
        buildConfigCard();
        buildSecurityCard();
        buildLogCard();
    }

    // ------------------------------------------------------------------
    // 卡片
    // ------------------------------------------------------------------

    private void buildStatusCard() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.cardTitle(R.drawable.ic_globe,
                I18n.alt("隧道状态", "Tunnel status"), null));

        statusText = ui.text("", 26, M3.ON_SURFACE, true);
        statusText.setPadding(0, ui.dp(10), 0, 0);
        card.addView(statusText);

        statusSub = ui.text("", 12, M3.ON_SURFACE_VARIANT, false);
        statusSub.setLineSpacing(ui.dp(2), 1f);
        statusSub.setPadding(0, ui.dp(4), 0, 0);
        card.addView(statusSub);

        detailText = ui.text("", 11, M3.ON_SURFACE_VARIANT, false);
        detailText.setPadding(0, ui.dp(6), 0, 0);
        detailText.setVisibility(View.GONE);
        card.addView(detailText);

        // 按钮行：启动/停止 + 下载/删除
        LinearLayout buttons = ui.row();
        buttons.setPadding(0, ui.dp(12), 0, 0);
        card.addView(buttons);

        startBtn = ui.actionButton(R.drawable.ic_plug,
                I18n.alt("启动隧道", "Start tunnel"), 0);
        startBtn.setOnClickListener(v -> onStartStop());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        buttons.addView(startBtn, slp);

        LinearLayout downloadBtn = ui.actionButton(R.drawable.ic_download,
                I18n.alt("下载程序", "Download"), 1);
        downloadLabel = Ui.labelOf(downloadBtn);
        downloadBtn.setOnClickListener(v -> onDownloadOrDelete());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = ui.dp(8);
        buttons.addView(downloadBtn, dlp);

        content.addView(card);
    }

    private void buildConfigCard() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.cardTitle(R.drawable.ic_sliders_horizontal,
                I18n.alt("配置", "Configuration"), null));

        // token
        TextView tokenLabel = ui.text(I18n.alt("隧道 token", "Tunnel token"), 12,
                M3.ON_SURFACE_VARIANT, false);
        tokenLabel.setPadding(0, ui.dp(12), 0, ui.dp(6));
        card.addView(tokenLabel);

        tokenField = new EditText(this);
        tokenField.setHint(I18n.alt("从 Cloudflare 控制台复制的一整串 token",
                "Paste the token from the Cloudflare dashboard"));
        tokenField.setText(Prefs.tunnelToken(this));
        tokenField.setSingleLine(true);
        tokenField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        styleField(tokenField);
        card.addView(tokenField, ui.matchWrap());

        // 端口
        TextView portLabel = ui.text(I18n.alt("本机目标端口", "Local target port"), 12,
                M3.ON_SURFACE_VARIANT, false);
        portLabel.setPadding(0, ui.dp(14), 0, ui.dp(6));
        card.addView(portLabel);

        LinearLayout portSlot = ui.column();
        card.addView(portSlot);
        portSlot.addView(ui.segmented(
                new String[]{"3425 · " + I18n.alt("仅模型接口", "API only"),
                        "3430 · " + I18n.alt("含控制台", "With console")},
                port == 3430 ? 1 : 0,
                idx -> {
                    port = idx == 1 ? 3430 : 3425;
                    Prefs.setTunnelPort(this, port);
                    refresh();
                }));

        TextView portHint = ui.text(I18n.alt(
                "Cloudflare 控制台里的 Service URL 要填 http://localhost:" + port,
                "In Cloudflare, set the Service URL to http://localhost:" + port), 10.5f,
                M3.ON_SURFACE_VARIANT, false);
        portHint.setLineSpacing(ui.dp(1), 1f);
        portHint.setPadding(0, ui.dp(6), 0, 0);
        card.addView(portHint);

        // 公网地址（只用于显示）
        TextView hostLabel = ui.text(I18n.alt("公网地址（可选）", "Public hostname (optional)"),
                12, M3.ON_SURFACE_VARIANT, false);
        hostLabel.setPadding(0, ui.dp(14), 0, ui.dp(6));
        card.addView(hostLabel);

        hostField = new EditText(this);
        hostField.setHint("api.example.com");
        hostField.setText(Prefs.tunnelHost(this));
        hostField.setSingleLine(true);
        hostField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        styleField(hostField);
        card.addView(hostField, ui.matchWrap());

        // 开机自启
        LinearLayout autoRow = ui.row();
        autoRow.setPadding(0, ui.dp(14), 0, 0);
        card.addView(autoRow);
        LinearLayout autoTexts = ui.column();
        autoRow.addView(autoTexts, ui.weight(1));
        autoTexts.addView(ui.text(I18n.alt("开机自启", "Start on boot"), 13,
                M3.ON_SURFACE, false));
        autoTexts.addView(ui.text(I18n.alt("手机重启后自动连上隧道；默认关闭以省电",
                        "Reconnect after a reboot; off by default to save power"),
                10.5f, M3.ON_SURFACE_VARIANT, false));

        autoStart = new Switch(this);
        autoStart.setChecked(Prefs.tunnelAutoStart(this));
        tintSwitch(autoStart);
        autoStart.setOnCheckedChangeListener((b, checked) -> {
            Prefs.setTunnelAutoStart(this, checked);
            saveFields();
        });
        autoRow.addView(autoStart);

        content.addView(card);
    }

    private void buildSecurityCard() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.cardTitle(R.drawable.ic_shield_check,
                I18n.alt("开之前先看这三条", "Read before exposing"), null));

        addBullet(card, I18n.alt(
                "隧道会把网关放到公网。Cloudflare 转发过来的请求会被内核当成外部请求，"
                        + "必须凭 caller key 才能用。没有启用的 key 时，外部请求会被拒绝。",
                "The tunnel puts your gateway on the public internet. Requests arriving "
                        + "through Cloudflare count as external, so they need a caller key; "
                        + "without an enabled key they are refused."));
        addBullet(card, I18n.alt(
                "key 放在 Authorization: Bearer 头里，不要拼进 URL。Cloudflare 会记录完整请求地址，"
                        + "写在 URL 里的 key 会进它的日志。",
                "Send the key as Authorization: Bearer, never in the URL: Cloudflare logs "
                        + "full request URLs, so a key there ends up in its logs."));
        addBullet(card, I18n.alt(
                "3425 只暴露模型接口；3430 还带控制后台。除非确实要远程管理，否则用 3425。",
                "3425 exposes the model API only; 3430 also serves the admin console. "
                        + "Use 3425 unless you really need remote management."));

        content.addView(card);
    }

    private void addBullet(LinearLayout card, String text) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, ui.dp(10), 0, 0);
        View dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(ui.col(M3.PRIMARY));
        dot.setBackground(d);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(6), ui.dp(6));
        dlp.topMargin = ui.dp(5);
        dlp.rightMargin = ui.dp(8);
        row.addView(dot, dlp);
        TextView t = ui.text(text, 11.5f, M3.ON_SURFACE_VARIANT, false);
        t.setLineSpacing(ui.dp(2), 1f);
        row.addView(t, ui.weight(1));
        card.addView(row);
    }

    private void buildLogCard() {
        LinearLayout card = ui.cardWithMargin();
        card.addView(ui.cardTitle(R.drawable.ic_terminal,
                I18n.alt("最近日志", "Recent log"), null));
        logText = ui.mono("", 9.5f, M3.ON_SURFACE_VARIANT);
        logText.setPadding(0, ui.dp(8), 0, 0);
        logText.setLineSpacing(ui.dp(1), 1f);
        card.addView(logText);
        content.addView(card);
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    private void onStartStop() {
        if (TunnelService.isRunning(this)) {
            TunnelService.stop(this);
            tick.postDelayed(this::refresh, 400);
            return;
        }
        saveFields();
        if (!TunnelManager.supported(this)) {
            alert(I18n.alt("不支持", "Not supported"), TunnelManager.unsupportedReason(this));
            return;
        }
        if (!TunnelManager.downloaded(this)) {
            alert(I18n.alt("还没下载隧道程序", "The tunnel binary isn't downloaded yet"),
                    I18n.alt("先点下面的「下载程序」，下载完成后才能启动。",
                            "Tap Download first; the tunnel can't start without it."));
            return;
        }
        final String token = Prefs.tunnelToken(this);
        if (token.isEmpty()) {
            alert(I18n.alt("缺少 token", "Missing token"),
                    I18n.alt("请先填写 Cloudflare 隧道 token（控制台 → Networks → Tunnels → 你的隧道）。",
                            "Enter the Cloudflare tunnel token first "
                                    + "(Dashboard → Networks → Tunnels → your tunnel)."));
            return;
        }
        int keys = TunnelManager.enabledKeyCount(this);
        if (keys == 0) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t(I18n.alt("还没有启用的 caller key",
                            "No enabled caller key")))
                    .setMessage(I18n.t(I18n.alt(
                            "隧道连上后，外部请求会被内核当成外部请求，必须凭 caller key 放行。"
                                    + "现在一个启用的 key 都没有，连上后所有请求都会被拒绝。\n\n"
                                    + "建议先去控制后台 → 网关 → 创建一个 key，再回来开隧道。",
                            "Once connected, external requests need a caller key, and none is "
                                    + "enabled right now, so every request would be refused.\n\n"
                                    + "Create a key in Console → Gateway first, then come back.")))
                    .setPositiveButton(I18n.t(I18n.alt("仍然启动", "Start anyway")),
                            (d, w) -> startTunnel())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        if (port == 3430 && !Prefs.lan(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t(I18n.alt("3430 需要局域网共享", "3430 needs LAN sharing")))
                    .setMessage(I18n.t(I18n.alt(
                            "控制台端口只在开启「局域网共享」后才响应外部请求。"
                                    + "要现在开启并重启网关吗？",
                            "The console port only answers external requests while LAN sharing "
                                    + "is on. Enable it and restart the gateway now?")))
                    .setPositiveButton(I18n.t(I18n.alt("开启并继续", "Enable and continue")),
                            (d, w) -> {
                                LanSync.set(this, true);
                                GatewayService.restart(this);
                                startTunnel();
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        startTunnel();
    }

    private void startTunnel() {
        Prefs.setTunnelEnabled(this, true);
        TunnelService.start(this);
        tick.postDelayed(this::refresh, 600);
    }

    private void onDownloadOrDelete() {
        if (downloading) {
            return;
        }
        if (TunnelManager.downloaded(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(I18n.t(I18n.alt("删除隧道程序？", "Delete the tunnel binary?")))
                    .setMessage(I18n.t(I18n.alt(
                            "会先停止隧道并删掉下载的 cloudflared（约 38 MB），下次要用需要重新下载。",
                            "The tunnel stops and the downloaded cloudflared (~38 MB) is removed; "
                                    + "you can download it again later.")))
                    .setPositiveButton(I18n.t(I18n.alt("删除", "Delete")), (d, w) -> {
                        TunnelService.stop(this);
                        TunnelManager.delete(this);
                        refresh();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        if (!TunnelManager.supported(this)) {
            alert(I18n.alt("不支持", "Not supported"), TunnelManager.unsupportedReason(this));
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(I18n.alt("下载隧道程序", "Download the tunnel binary")))
                .setMessage(I18n.t(I18n.alt(
                        "将从 GitHub 下载 cloudflared " + TunnelManager.VERSION
                                + "（约 38 MB），并校验 SHA-256。\n\n"
                                + "只在你想从别的设备或外网访问这台手机的网关时才需要。",
                        "Downloads cloudflared " + TunnelManager.VERSION
                                + " from GitHub (~38 MB) and verifies its SHA-256.\n\n"
                                + "Only needed if you want to reach this phone's gateway from "
                                + "another device or from outside your network.")))
                .setPositiveButton(I18n.t(I18n.alt("下载", "Download")), (d, w) -> doDownload())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void doDownload() {
        downloading = true;
        refresh();
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(I18n.t(I18n.alt("正在下载…", "Downloading…")))
                .setMessage(I18n.t(I18n.alt("0%", "0%")))
                .setNegativeButton(I18n.t(I18n.alt("后台继续", "Run in background")), null)
                .create();
        dlg.show();
        final TextView msg = dlg.findViewById(android.R.id.message);
        TunnelManager.download(this, (done, total) -> {
            if (msg != null && total > 0) {
                int pct = (int) Math.min(100, done * 100 / total);
                msg.setText(pct + "%  ·  " + (done >> 20) + " / " + (total >> 20) + " MB");
            }
        }, err -> {
            downloading = false;
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
            if (err == null) {
                refresh();
                ToastCompat(I18n.alt("下载完成", "Download complete"));
            } else {
                alert(I18n.alt("下载失败", "Download failed"), err);
            }
        });
    }

    private void saveFields() {
        Prefs.setTunnelToken(this, tokenField == null ? "" : tokenField.getText().toString());
        Prefs.setTunnelHost(this, hostField == null ? "" : hostField.getText().toString());
        Prefs.setTunnelPort(this, port);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        tick.removeCallbacks(refreshLoop);
        tick.postDelayed(refreshLoop, 1200);
    }

    @Override
    protected void onPause() {
        saveFields();
        tick.removeCallbacks(refreshLoop);
        super.onPause();
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    private void refresh() {
        if (statusText == null) {
            return;
        }
        boolean running = TunnelService.isRunning(this);
        boolean has = TunnelManager.downloaded(this);
        boolean ok = TunnelManager.supported(this);

        if (!ok) {
            statusText.setText(I18n.t(I18n.alt("不支持", "Unsupported")));
        } else if (running) {
            statusText.setText(I18n.t(TunnelService.statusText(this)));
        } else if (!has) {
            statusText.setText(I18n.t(I18n.alt("未下载", "Not downloaded")));
        } else {
            statusText.setText(I18n.t(I18n.alt("未连接", "Disconnected")));
        }
        statusText.setTextColor(ui.col("connected".equals(TunnelService.stateValue())
                ? M3.PRIMARY : M3.ON_SURFACE));

        String host = Prefs.tunnelHost(this);
        String where = "localhost:" + Prefs.tunnelPort(this);
        String pub = host.isEmpty() ? where : "https://" + host + "  →  " + where;
        statusSub.setText(I18n.t(pub));

        String d = TunnelService.detailText();
        detailText.setVisibility(d.isEmpty() ? View.GONE : View.VISIBLE);
        detailText.setText(d);

        if (startBtn != null) {
            TextView l = Ui.labelOf(startBtn);
            if (l != null) {
                l.setText(I18n.t(running
                        ? I18n.alt("停止隧道", "Stop tunnel")
                        : I18n.alt("启动隧道", "Start tunnel")));
            }
            startBtn.setAlpha(ok ? 1f : 0.5f);
        }
        if (downloadLabel != null) {
            downloadLabel.setText(I18n.t(downloading
                    ? I18n.alt("下载中…", "Downloading…")
                    : has ? I18n.alt("删除程序", "Delete")
                    : I18n.alt("下载程序", "Download")));
        }
        if (logText != null) {
            logText.setText(tail(TunnelManager.logFile(this), 8));
        }
    }

    private static String tail(java.io.File f, int lines) {
        if (!f.isFile()) {
            return I18n.alt("（还没有日志）", "(no log yet)");
        }
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            int want = 4096;
            long start = Math.max(0, len - want);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String all = new String(buf, "UTF-8");
            String[] parts = all.split("\n");
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, parts.length - lines);
            for (int i = from; i < parts.length; i++) {
                String p = parts[i].trim();
                if (p.isEmpty()) {
                    continue;
                }
                if (p.length() > 140) {
                    p = p.substring(0, 140) + "…";
                }
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(p);
            }
            return sb.length() == 0 ? I18n.alt("（还没有日志）", "(no log yet)") : sb.toString();
        } catch (Throwable t) {
            return I18n.alt("（读不到日志）", "(can't read the log)");
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private void alert(String title, String message) {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t(title))
                .setMessage(I18n.t(message))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void ToastCompat(String s) {
        android.widget.Toast.makeText(this, I18n.t(s), android.widget.Toast.LENGTH_SHORT).show();
    }

    private void styleField(EditText e) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.col(M3.SURFACE_CONTAINER_HIGHEST));
        bg.setCornerRadius(ui.dp(12));
        bg.setStroke(Math.max(1, ui.dp(1)), ui.col(M3.OUTLINE_VARIANT));
        e.setBackground(bg);
        e.setTextColor(ui.col(M3.ON_SURFACE));
        e.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        e.setTextSize(13f);
        e.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
    }

    private void tintSwitch(Switch sw) {
        ColorStateList thumb = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {-android.R.attr.state_checked}},
                new int[]{ui.col(M3.ON_PRIMARY), ui.col(M3.OUTLINE)});
        ColorStateList track = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {-android.R.attr.state_checked}},
                new int[]{ui.col(M3.PRIMARY), ui.col(M3.SURFACE_CONTAINER_HIGHEST)});
        sw.setThumbTintList(thumb);
        sw.setTrackTintList(track);
    }
}
