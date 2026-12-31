package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 现代的「端口与局域网」小弹窗：网关卡点「局域网」行时打开这里，
 * 不再跳进老 XML 的 SettingsActivity。老设置页里独有的「内存释放 / 单位 / 货币 /
 * App 自更新」通过一个明确的小入口打开（老页本身也已统一字体与圆角按钮）。
 */
final class PortLanDialog {

    private PortLanDialog() {
    }

    private static void toast(Activity act, String msg) {
        I18n.toast(act, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    static void show(final Activity act, final Ui ui) {
        final boolean[] lanNow = {Prefs.lan(act)};
        final EditText[] portRef = new EditText[1];
        final Toggle[] lanRef = new Toggle[1];
        final Dialog[] holder = new Dialog[1];

        Dialog dlg = PopDialogs.centerCard(act, ui, "端口与局域网", null,
                null, null, body -> {
            // 短窗口优先保留操作行，表单在剩余区域内滚动。
            android.widget.ScrollView scroll = new android.widget.ScrollView(act);
            LinearLayout into = ui.column();
            scroll.addView(into);
            body.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    0, 1f));
            TextView portLabel = ui.text("网关端口", 13f, M3.ON_SURFACE, true);
            into.addView(portLabel);

            EditText portIn = new EditText(act);
            portIn.setInputType(InputType.TYPE_CLASS_NUMBER);
            portIn.setSingleLine(true);
            portIn.setText(String.valueOf(Prefs.port(act)));
            portIn.setTextSize(14f);
            portIn.setTypeface(Ui.sansTypeface(false));
            portIn.setTextColor(ui.col(M3.ON_SURFACE));
            portIn.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
            portIn.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 12f, 0x00000000, 0f));
            portIn.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
            LinearLayout.LayoutParams plp = ui.matchWrap(8);
            into.addView(portIn, plp);
            portRef[0] = portIn;

            TextView hint = ui.text("默认 3425 · 修改端口后网关会重启生效（1024–65535）",
                    11.5f, M3.ON_SURFACE_VARIANT, false);
            into.addView(hint, ui.matchWrap(6));

            LinearLayout lanRow = ui.row();
            lanRow.setGravity(Gravity.CENTER_VERTICAL);
            lanRow.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
            lanRow.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGH), 14f));
            LinearLayout lt = ui.column();
            lt.addView(ui.text("允许局域网访问", 13.5f, M3.ON_SURFACE, true));
            TextView ls = ui.text("同一 Wi-Fi 下电脑和其它设备可调用", 11f, M3.ON_SURFACE_VARIANT, false);
            ls.setLayoutParams(ui.matchWrap(2));
            lt.addView(ls);
            lanRow.addView(lt, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Toggle lanSw = ui.toggle(lanNow[0]);
            lanRow.addView(lanSw, ui.wrap());
            lanRef[0] = lanSw;
            LinearLayout.LayoutParams llp = ui.matchWrap(12);
            into.addView(lanRow, llp);

            TextView more = ui.text("更多 App 设置（内存释放 / 单位 / 自更新） ›",
                    12f, M3.PRIMARY, false);
            more.setPadding(0, ui.dp(4), 0, ui.dp(4));
            more.setClickable(true);
            more.setOnClickListener(v -> {
                try {
                    act.startActivity(new Intent(act, SettingsActivity.class));
                } catch (Throwable ignored) {
                }
            });
            into.addView(more, ui.matchWrap(8));

            // 自定义底部按钮行：校验失败时不关弹窗，让用户改端口
            LinearLayout btns = ui.row();
            btns.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

            TextView cancel = ui.text("取消", 14f, M3.ON_SURFACE, false);
            cancel.setGravity(Gravity.CENTER);
            cancel.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
            cancel.setMinHeight(ui.dp(40));
            cancel.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGH), 12f,
                    ui.col(M3.OUTLINE_VARIANT), 1f));
            cancel.setClickable(true);
            cancel.setOnClickListener(v -> {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            });
            LinearLayout.LayoutParams clp = ui.weight(1);
            clp.rightMargin = ui.dp(10);
            btns.addView(cancel, clp);

            TextView ok = ui.text("保存", 14f, M3.ON_PRIMARY, true);
            ok.setGravity(Gravity.CENTER);
            ok.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
            ok.setMinHeight(ui.dp(40));
            ok.setBackground(ui.round(ui.col(M3.PRIMARY), 12f));
            ok.setClickable(true);
            ok.setOnClickListener(v -> {
                String raw = portRef[0] == null ? "" : portRef[0].getText().toString().trim();
                int p;
                try {
                    p = Integer.parseInt(raw);
                } catch (NumberFormatException e) {
                    toast(act, "端口请填 1024–65535 的数字");
                    return;
                }
                if (p < 1024 || p > 65535) {
                    toast(act, "端口需在 1024–65535 之间");
                    return;
                }
                int oldPort = Prefs.port(act);
                boolean portChanged = p != oldPort;
                boolean lanChanged = lanRef[0] != null && lanRef[0].isChecked() != lanNow[0];

                if (portChanged) {
                    Prefs.setPort(act, String.valueOf(p));
                }
                if (lanChanged) {
                    LanSync.set(act, lanRef[0].isChecked());
                    try {
                        SkillMcp.sync(act);
                    } catch (Throwable ignored) {
                    }
                }

                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (portChanged || lanChanged) {
                    toast(act, "已保存，正在重启网关生效…");
                    applyRestart(act, portChanged);
                } else {
                    toast(act, "没有改动");
                }
            });
            btns.addView(ok, ui.weight(1));
            body.addView(btns, ui.matchWrap(16));
        }, null, null, null);
        holder[0] = dlg;
    }

    private static void applyRestart(final Activity act, boolean portChanged) {
        try {
            if (portChanged) {
                GatewayService.stop(act);
                Intent i = new Intent(act, NativeHome.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                        act, 0, i, android.app.PendingIntent.FLAG_CANCEL_CURRENT
                                | android.app.PendingIntent.FLAG_IMMUTABLE);
                android.app.AlarmManager am =
                        (android.app.AlarmManager) act.getSystemService(Activity.ALARM_SERVICE);
                if (am != null) {
                    am.set(android.app.AlarmManager.RTC,
                            System.currentTimeMillis() + 500, pi);
                } else {
                    act.startActivity(i);
                }
            } else {
                GatewayService.restart(act);
            }
        } catch (Throwable t) {
            try {
                GatewayService.restart(act);
            } catch (Throwable ignored) {
            }
        }
    }
}
