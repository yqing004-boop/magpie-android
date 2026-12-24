package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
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
                "看板模式不启动手机上的网关和内核，只读查看电脑上部署的 magpie 数据。\n"
                        + "在电脑上打开 magpie 的「局域网访问」，把它的网页地址填到下面。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        desc.setLineSpacing(ui.dp(2), 1f);
        desc.setLayoutParams(ui.matchWrap(12));
        body.addView(desc);

        body.addView(sectionLabel(ui, "电脑 magpie 地址"));
        final EditText urlIn = new EditText(act);
        urlIn.setHint("http://192.168.1.5:3430 或带 ?k= 的链接");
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

        body.addView(sectionLabel(ui, "密钥（电脑 magpie 网页的 k 值）"));
        final EditText keyIn = new EditText(act);
        keyIn.setHint("粘贴带 ?k= 的链接会自动提取；也可手动填");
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
        body.addView(status);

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
            status.setText("正在测试连接…");
            status.setTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            new Thread(() -> {
                String err = MagpieApi.testDashboard(url, key);
                final String fe = err;
                act.runOnUiThread(() -> {
                    if (act.isFinishing()) {
                        return;
                    }
                    if (fe == null) {
                        status.setText("连接成功，可以保存并启用看板模式");
                        status.setTextColor(ui.col(M3.TERTIARY));
                    } else {
                        status.setText("连接失败：" + fe);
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
                status.setText("请先填写电脑 magpie 的地址");
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            if (key.isEmpty()) {
                status.setText("请填写密钥（或粘贴带 ?k= 的链接）");
                status.setTextColor(ui.col(M3.ERROR));
                return;
            }
            Prefs.setDashboardUrl(act, url);
            Prefs.setDashboardKey(act, key);
            Prefs.setDashboardMode(act, true);
            // 先停掉本机网关，再冷重启进入看板模式
            try {
                GatewayService.stop(act);
            } catch (Throwable ignored) {
            }
            dialog.dismiss();
            Toast.makeText(act, "正在重启以应用看板模式…", Toast.LENGTH_SHORT).show();
            AppRestart.restart(act);
        });
        btns.addView(save, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)));
        body.addView(btns);

        if (Prefs.dashboardActive(act)) {
            final TextView off = footButton(ui, "关闭看板模式（回到本机网关）", false);
            off.setOnClickListener(v -> {
                Prefs.setDashboardMode(act, false);
                dialog.dismiss();
                Toast.makeText(act, "正在切换回本机模式…", Toast.LENGTH_SHORT).show();
                AppRestart.restart(act);
            });
            LinearLayout.LayoutParams olp = ui.matchWrap(12);
            olp.topMargin = ui.dp(8);
            body.addView(off, olp);
        }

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

    private static TextView sectionLabel(Ui ui, String s) {
        TextView t = ui.text(s, Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, true);
        t.setLetterSpacing(0.04f);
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
