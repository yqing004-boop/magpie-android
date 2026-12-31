package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 看板模式设置：填电脑上部署的 magpie 网页地址 + 密钥，切换为只读看板。
 *
 * <p>开启后 App 不再启动本机网关/内核，所有原生页面的数据都从远端 magpie 读取；
 * 修改类操作（POST）一律拒绝，避免误改电脑上的配置。
 */
final class DashboardSheet {

    private DashboardSheet() {
    }

    static void show(final Activity act, final Ui ui, final MenuSheet.Host host) {
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        root.setBackground(bg);
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 标题行 + 返回
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, ui.dp(2), 0, ui.dp(8));
        android.widget.ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 20);
        back.setRotation(180f);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(4), ui.dp(8), ui.dp(12), ui.dp(8));
        backHit.setClickable(true);
        backHit.setFocusable(true);
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        backHit.setOnClickListener(v -> {
            dialog.dismiss();
            MenuAllSheet.show(act, ui, host);
        });
        bar.addView(backHit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = ui.text("看板模式", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        bar.addView(title, tlp);
        root.addView(bar);

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView desc = ui.text(
                "看板模式不启动手机上的网关和内核，只读查看电脑或别处部署的 magpie 数据。\n"
                        + "在部署 magpie 的那台设备上打开「局域网访问」，把它的网页地址填到下面。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        desc.setLineSpacing(ui.dp(2), 1f);
        desc.setLayoutParams(ui.matchWrap(12));
        body.addView(desc);

        body.addView(sectionLabel(ui, "magpie 地址（电脑或别处部署）"));
        final EditText urlIn = new EditText(act);
        urlIn.setHint(I18n.t("http://192.168.1.5:3430 或带 ?k= 的链接"));
        urlIn.setSingleLine(true);
        urlIn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        urlIn.setTextColor(ui.col(M3.ON_SURFACE));
        urlIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        urlIn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        urlIn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        urlIn.setText(Prefs.dashboardUrl(act));
        LinearLayout.LayoutParams ulp = ui.matchWrap(10);
        body.addView(urlIn, ulp);

        body.addView(sectionLabel(ui, "密钥（magpie 网页的 k 值）"));
        final EditText keyIn = new EditText(act);
        keyIn.setHint(I18n.t("粘贴带 ?k= 的链接会自动提取；也可手动填"));
        keyIn.setSingleLine(true);
        keyIn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(13.5f));
        keyIn.setTextColor(ui.col(M3.ON_SURFACE));
        keyIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        keyIn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        keyIn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        keyIn.setText(Prefs.dashboardKey(act));
        body.addView(keyIn, ui.matchWrap(10));

        final TextView status = ui.text("", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        status.setPadding(ui.dp(4), ui.dp(8), 0, 0);

        // 一键读剪贴板里的链接：自动拆出地址和 k
        TextView paste = ui.text("从剪贴板粘贴链接（自动提取 k）", Ui.SP_BODY,
                M3.PRIMARY, true);
        paste.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(2));
        paste.setClickable(true);
        paste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            String text = "";
            try {
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                        && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
                    text = cs == null ? "" : cs.toString().trim();
                }
            } catch (Throwable ignored) {
            }
            if (text.isEmpty()) {
                status.setText(I18n.t("剪贴板是空的"));
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            String[] parsed = parseLink(text);
            if (parsed[0].isEmpty()) {
                status.setText(I18n.t("剪贴板里没有可用的地址"));
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            urlIn.setText(parsed[0]);
            if (!parsed[1].isEmpty()) {
                keyIn.setText(parsed[1]);
                status.setText(I18n.t("已粘贴链接并提取出密钥，可以点「测试连接」"));
            } else {
                status.setText(I18n.t("已粘贴地址（链接里没带 k=，请手动填密钥）"));
            }
            status.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        });
        body.addView(paste);
        body.addView(status);

        // ===== 看板省流选项（穿透/反代慢时用，立即生效）=====
        body.addView(sectionLabel(ui, "看板省流（可选）"));
        body.addView(ui.text("下载限速", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(6));
        int kb = Prefs.dashboardRateLimitKb(act);
        int rateSel = kb == 300 ? 1 : (kb == 1024 ? 2 : 0);
        body.addView(ui.segmented(new String[]{"不限", "300 KB/s", "1 MB/s"}, rateSel, idx ->
                Prefs.setDashboardRateLimitKb(act, idx == 1 ? 300 : (idx == 2 ? 1024 : 0))),
                ui.matchWrap(8));

        final TextView lowBtn = footButton(ui, lowFreqLabel(Prefs.dashboardLowFreq(act)), false);
        lowBtn.setOnClickListener(v -> {
            boolean on = !Prefs.dashboardLowFreq(act);
            Prefs.setDashboardLowFreq(act, on);
            lowBtn.setText(I18n.t(lowFreqLabel(on)));
        });
        body.addView(lowBtn, ui.matchWrap(8));
        TextView lowHint = ui.text(
                "低频刷新：自动刷新 40 秒 → 120 秒，实时路由改为每 10 秒拉一次；"
                        + "限速和默认周期会在下次保存并启用后生效。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        lowHint.setLayoutParams(ui.matchWrap(6));
        body.addView(lowHint);

        body.addView(ui.text("概览默认周期", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false), ui.matchWrap(10));
        String per = Prefs.dashboardPeriod(act);
        int perSel = "last:24h0m0s".equals(per) ? 1 : ("7d".equals(per) ? 2 : 0);
        body.addView(ui.segmented(new String[]{"今天", "24 小时", "7 天"}, perSel, idx ->
                Prefs.setDashboardPeriod(act, idx == 1 ? "last:24h0m0s"
                        : (idx == 2 ? "7d" : "today"))), ui.matchWrap(6));

        // 操作按钮
        LinearLayout btns = ui.row();
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = ui.matchWrap(16);
        blp.topMargin = ui.dp(8);
        btns.setLayoutParams(blp);

        final TextView test = footButton(ui, "测试连接", false);
        test.setOnClickListener(v -> {
            String[] parsed = parseLink(urlIn.getText().toString());
            String url = parsed[0];
            String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
            status.setText(I18n.t("正在测试连接…"));
            status.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            new Thread(() -> {
                String err = MagpieApi.testDashboard(url, key);
                final String fe = err;
                act.runOnUiThread(() -> {
                    if (act.isFinishing()) {
                        return;
                    }
                    if (fe == null) {
                        status.setText(I18n.t("连接成功，可以保存并启用看板模式"));
                        status.setTextColor(ui.col(M3.TERTIARY));
                    } else if (fe.contains("密钥") || fe.contains("401")) {
                        status.setText(I18n.t("连接失败：" + fe
                                + "。k 每次重启 magpie 可能会变，看下面的「怎么找 k / 固定 k」"));
                        status.setTextColor(ui.col(M3.ERROR));
                    } else {
                        status.setText(I18n.t("连接失败：" + fe));
                        status.setTextColor(ui.col(M3.ERROR));
                    }
                });
            }, "magpie-dashboard-test").start();
        });
        btns.addView(test, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)));

        btns.addView(new View(act), new LinearLayout.LayoutParams(0, ui.dp(1), 1f));

        final TextView save = footButton(ui, Prefs.dashboardActive(act) ? "保存" : "保存并启用", true);
        save.setOnClickListener(v -> {
            String[] parsed = parseLink(urlIn.getText().toString());
            String url = parsed[0];
            String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
            if (url.isEmpty()) {
                status.setText(I18n.t("请先填写电脑 magpie 的地址"));
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            if (key.isEmpty()) {
                status.setText(I18n.t("请填写密钥（或粘贴带 ?k= 的链接）"));
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            Prefs.setDashboardUrl(act, url);
            Prefs.setDashboardKey(act, key);
            MagpieApi.clearDashboardAuth();
            Prefs.setDashboardMode(act, true);
            Prefs.rememberDashboardConnection(act, url, key);
            try { AutoRevive.apply(act); } catch (Throwable ignored) {}
            // 先停掉本机网关，再冷重启进入看板模式
            try {
                GatewayService.stop(act);
            } catch (Throwable ignored) {
            }
            dialog.dismiss();
            I18n.toast(act, "正在重启以应用看板模式…", Toast.LENGTH_SHORT).show();
            AppRestart.restart(act);
        });
        btns.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)));
        body.addView(btns);

        // ===== 历史连接：保留最近连接的远端地址+密钥，点一下填入切换，右侧删除 =====
        final LinearLayout historyWrap = ui.column();
        body.addView(historyWrap, ui.matchWrap(0));
        final Runnable[] renderHistory = new Runnable[1];
        renderHistory[0] = () -> {
            historyWrap.removeAllViews();
            java.util.List<org.json.JSONObject> hist = Prefs.dashboardHistory(act);
            if (hist.isEmpty()) {
                return;
            }
            historyWrap.addView(divider(act, ui));
            historyWrap.addView(sectionLabel(ui, "历史连接（点一下填入，右侧可删除）"));
            final String cur = Prefs.dashboardUrl(act);
            for (org.json.JSONObject o : hist) {
                final String hu = NativeData.str(o, "url", "");
                final String hk = NativeData.str(o, "key", "");
                if (hu.isEmpty()) {
                    continue;
                }
                LinearLayout row = ui.row();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(ui.dp(12), ui.dp(10), ui.dp(6), ui.dp(10));
                row.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                        ui.col(M3.OUTLINE_VARIANT), 1f));
                LinearLayout texts = ui.column();
                TextView name = ui.text(hu, Ui.SP_BODY, M3.ON_SURFACE, true);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(name);
                String sub = hk.isEmpty() ? I18n.t("未保存密钥") : I18n.t("密钥已保存");
                if (cur.equals(hu)) {
                    sub = I18n.t("当前连接") + " · " + sub;
                }
                TextView subv = ui.text(sub, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                subv.setSingleLine(true);
                texts.addView(subv, ui.matchWrap(2));
                row.addView(texts, ui.weight(1f));
                TextView del = ui.text("删除", Ui.SP_CAPTION, M3.ERROR, true);
                del.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
                del.setClickable(true);
                del.setFocusable(true);
                del.setOnClickListener(v -> {
                    Prefs.removeDashboardConnection(act, hu);
                    renderHistory[0].run();
                    status.setText(I18n.t("已从历史删除"));
                    status.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
                });
                row.addView(del);
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    urlIn.setText(hu);
                    keyIn.setText(hk);
                    status.setText(I18n.t("已填入历史连接，点「保存并启用」切换"));
                    status.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
                });
                historyWrap.addView(row, ui.matchWrap(8));
            }
        };
        renderHistory[0].run();

        if (Prefs.dashboardActive(act)) {
            final TextView off = footButton(ui, "关闭看板模式（回到本机网关）", false);
            off.setOnClickListener(v -> {
                Prefs.setDashboardMode(act, false);
                try { AutoRevive.apply(act); } catch (Throwable ignored) {}
                dialog.dismiss();
                I18n.toast(act, "正在切换回本机模式…", Toast.LENGTH_SHORT).show();
                AppRestart.restart(act);
            });
            LinearLayout.LayoutParams olp = ui.matchWrap(12);
            olp.topMargin = ui.dp(8);
            body.addView(off, olp);
        }

        // ===== 教程：怎么找 k / 怎么固定 k =====
        body.addView(divider(act, ui));
        body.addView(sectionLabel(ui, "怎么找 k"));
        body.addView(tutorialText(ui,
                "• 部署 magpie 的设备上启动时会打印一行带链接的地址：http://...:3430/?k=xxxx，"
                        + "k= 后面那串就是密钥（整条链接复制过来也行）。\n"
                        + "• Docker 用 docker logs 看容器日志；作为服务运行的看 magpie daemon web 的输出。\n"
                        + "• 电脑桌面版一般在「打开控制后台 / 复制链接」里。"));

        body.addView(sectionLabel(ui, "怎么固定 k（以后不用每次重新找）"));
        body.addView(tutorialText(ui,
                "• 启动 magpie 前设置环境变量 MAGPIE_WEB_KEY=你的密钥（至少 16 位，"
                        + "只能用字母、数字和 - . _ ~），再重启 magpie。\n"
                        + "• Windows（PowerShell）：setx MAGPIE_WEB_KEY \"你的密钥\"，"
                        + "重开终端并重启 magpie。\n"
                        + "• Linux/macOS：MAGPIE_WEB_KEY=\"你的密钥\" magpie serve ...；"
                        + "systemd 服务加 Environment=MAGPIE_WEB_KEY=你的密钥；"
                        + "Docker 加 -e MAGPIE_WEB_KEY=你的密钥。\n"
                        + "• 固定后把电脑地址和这个固定 k 填到上面保存，以后就不用再改。"));

        // 教程最后：一键复制给 AI 的文案
        TextView aiTip = ui.text(
                "觉得自己操作太麻烦？也可以让 AI 直接帮你固定，点下面按钮复制文案，"
                        + "发给电脑上的 AI 即可：",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        aiTip.setLineSpacing(ui.dp(2), 1f);
        aiTip.setLayoutParams(ui.matchWrap(10));
        body.addView(aiTip);

        TextView promptBox = ui.text(aiPrompt(), Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        promptBox.setLineSpacing(ui.dp(2), 1f);
        promptBox.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        promptBox.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        body.addView(promptBox, ui.matchWrap(8));

        final TextView copyPrompt = footButton(ui, "复制文案发给 AI", false);
        copyPrompt.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("magpie", aiPrompt()));
            }
            I18n.toast(act, "已复制，粘贴给电脑上的 AI 即可", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams cplp = ui.matchWrap(12);
        cplp.bottomMargin = ui.dp(12);
        body.addView(copyPrompt, cplp);

        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode != android.view.KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                d.dismiss();
            }
            return true;
        });

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        Ui.setupImmersiveDialog(dialog, ui);
        dialog.show();
        Ui.installDialogInsets(root, ui, 16, 10, 16);
    }

    private static String aiPrompt() {
        return I18n.isEnglish() ? AI_PROMPT_EN : AI_PROMPT;
    }

    private static final String AI_PROMPT_EN = ""
            + "Help me pin the web access key (k value) of magpie on my computer, and tell me the connection details:\n"
            + "1. Find out how magpie is started on the computer (desktop app / command line / system service / Docker).\n"
            + "2. Pin the web key with the MAGPIE_WEB_KEY environment variable: at least 16 chars, letters, digits and - . _ ~ only"
            + " (you can generate one with openssl rand -hex 16).\n"
            + "3. Restart magpie with this pinned key, and make sure it allows LAN access (listen on 0.0.0.0, web port 3430).\n"
            + "4. Confirm the k= in the magpie web link printed in the startup log matches the pinned value.\n"
            + "5. Finally tell me: the web address (e.g. http://192.168.1.5:3430) and the k value.";

    /** 复制给 AI、让它帮忙固定 k 的文案。 */
    private static final String AI_PROMPT = ""
            + "帮我固定电脑上 magpie 的网页访问密钥（k 值），并把连接信息告诉我：\n"
            + "1. 找到电脑上 magpie 是怎么启动的（桌面版 / 命令行 / 系统服务 / Docker）。\n"
            + "2. 用环境变量 MAGPIE_WEB_KEY 固定网页密钥：至少 16 位，只能用字母、数字和 - . _ ~"
            + "（可以用 openssl rand -hex 16 生成一个）。\n"
            + "3. 用这个固定密钥重启 magpie，并确认它允许局域网访问（监听 0.0.0.0，网页端口 3430）。\n"
            + "4. 确认启动日志里打印的 magpie web 链接中的 k= 和固定值一致。\n"
            + "5. 最后告诉我：网页地址（例如 http://192.168.1.5:3430）和 k 值。";

    private static String lowFreqLabel(boolean on) {
        return on ? I18n.alt("低频刷新：开", "Low-frequency refresh: On")
                : I18n.alt("低频刷新：关", "Low-frequency refresh: Off");
    }

    private static View divider(Activity act, Ui ui) {
        View v = new View(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        lp.topMargin = ui.dp(18);
        lp.bottomMargin = ui.dp(6);
        v.setLayoutParams(lp);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        return v;
    }

    private static TextView tutorialText(Ui ui, String s) {
        TextView t = ui.text(s, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setLineSpacing(ui.dp(2), 1f);
        t.setPadding(ui.dp(4), ui.dp(2), ui.dp(4), ui.dp(6));
        return t;
    }

    private static TextView sectionLabel(Ui ui, String s) {
        TextView t = ui.text(s, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, true);
        t.setLetterSpacing(ui.track(0.04f));
        t.setPadding(ui.dp(4), ui.dp(8), 0, ui.dp(6));
        return t;
    }

    private static TextView footButton(Ui ui, String label, boolean primary) {
        TextView b = ui.text(label, Ui.SP_BODY_LG,
                primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        b.setBackground(primary
                ? ui.round(ui.col(M3.PRIMARY), 999)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999,
                        ui.col(M3.OUTLINE), 1f));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        return b;
    }

    /** 从粘贴的链接里拆出基础地址和 k 密钥。 */
    private static String[] parseLink(String raw) {
        String s = raw == null ? "" : raw.trim();
        String key = "";
        int q = s.indexOf('?');
        if (q >= 0) {
            String query = s.substring(q + 1);
            int hash = query.indexOf('#');
            if (hash >= 0) {
                query = query.substring(0, hash);
            }
            for (String pair : query.split("&")) {
                if (pair.startsWith("k=")) {
                    key = android.net.Uri.decode(pair.substring(2));
                    break;
                }
            }
            s = s.substring(0, q);
        }
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        return new String[]{s.trim(), key.trim()};
    }
}
