package com.magpie.android;

import android.app.Dialog;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 签到日志：整页列表，样式参考签到日志截图 —— 每行左边是时间，右边是
 * 「供应商 · 账号 · 状态」；拿到奖励的那行整段显示为绿色并带对应单位。
 *
 * <p>数据由 {@link CheckinLog#sync} 合并内核签到文件、/api/state 与本地累积日志。
 */
final class CheckinLogSheet {

    private CheckinLogSheet() {
    }

    static void show(final NativeHome host) {
        final Ui ui = host.ui;
        final Dialog dlg = new Dialog(host, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.pageBg());

        // 顶栏：返回 + 标题 + 刷新
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(8));
        android.widget.ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 20);
        back.setRotation(180f);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(4), ui.dp(8), ui.dp(12), ui.dp(8));
        backHit.setClickable(true);
        backHit.setFocusable(true);
        backHit.setContentDescription(I18n.t("返回"));
        Motion.press(backHit, 0.94f, false);
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        backHit.setOnClickListener(v -> dlg.dismiss());
        bar.addView(backHit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = ui.text("签到日志", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        bar.addView(title, tlp);
        final TextView refresh = ui.text("刷新", Ui.SP_BODY, M3.PRIMARY, true);
        refresh.setPadding(ui.dp(12), ui.dp(8), ui.dp(6), ui.dp(8));
        refresh.setClickable(true);
        refresh.setFocusable(true);
        Motion.press(refresh, 0.94f, false);
        bar.addView(refresh);
        root.addView(bar);

        TextView sub = ui.text("按北京时间，每天每个账号一条记录",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        sub.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(10));
        root.addView(sub);

        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        final LinearLayout list = ui.column();
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dlg.setContentView(root);
        dlg.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode != android.view.KeyEvent.KEYCODE_BACK) {
                return false;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                d.dismiss();
            }
            return true;
        });
        Window w = dlg.getWindow();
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
        Ui.setupImmersiveDialog(dlg, ui);
        dlg.show();
        Ui.installDialogInsets(root, ui, 16, 10, 16);

        final int[] gen = {0};
        dlg.setOnDismissListener(d -> gen[0]++);
        final Runnable load = () -> {
            final int my = ++gen[0];
            if (list.getChildCount() == 0) {
                showLoading(ui, list);
            }
            refresh.setEnabled(false);
            refresh.setAlpha(0.4f);
            host.bg(() -> {
                JSONObject state = null;
                try {
                    MagpieApi.Result st = MagpieApi.stateLast(host, 4000);
                    if (st.ok() && st.json() != null) {
                        state = st.json();
                    }
                } catch (Throwable ignored) {
                }
                List<CheckinLog.Entry> entries;
                try {
                    entries = CheckinLog.sync(host, state);
                } catch (Throwable t) {
                    entries = new ArrayList<>();
                    AppTrace.add("ui", "checkin log sync !! " + t.getClass().getSimpleName());
                }
                final List<CheckinLog.Entry> fEntries = entries;
                host.post(() -> {
                    refresh.setEnabled(true);
                    refresh.setAlpha(1f);
                    if (my != gen[0] || !dlg.isShowing()) {
                        return;
                    }
                    render(host, ui, list, fEntries);
                });
            });
        };
        refresh.setOnClickListener(v -> load.run());
        load.run();
    }

    private static void showLoading(Ui ui, LinearLayout list) {
        list.removeAllViews();
        LinearLayout box = ui.column();
        box.setBackground(ui.roundStroke(ui.polishedCardFill(), 18f, ui.polishedLine(), 1f));
        box.setPadding(ui.dp(18), ui.dp(32), ui.dp(18), ui.dp(32));
        TextView t = ui.text("正在读取签到记录…", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        list.addView(box, ui.matchWrap(0));
    }

    private static void render(NativeHome host, Ui ui, LinearLayout list,
                               List<CheckinLog.Entry> entries) {
        list.removeAllViews();
        if (entries == null || entries.isEmpty()) {
            LinearLayout box = ui.column();
            box.setBackground(ui.roundStroke(ui.polishedCardFill(), 18f, ui.polishedLine(), 1f));
            box.setPadding(ui.dp(18), ui.dp(36), ui.dp(18), ui.dp(36));
            TextView t = ui.text("还没有签到记录", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
            t.setGravity(Gravity.CENTER);
            box.addView(t);
            TextView s = ui.text("每天自动签到或手动签到后，这里会显示获得积分或额度的记录",
                    Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
            s.setGravity(Gravity.CENTER);
            s.setLineSpacing(ui.dp(2), 1f);
            s.setLayoutParams(ui.matchWrap(8));
            box.addView(s);
            list.addView(box, ui.matchWrap(0));
            return;
        }

        LinearLayout card = ui.column();
        card.setBackground(ui.roundStroke(ui.polishedCardFill(), 18f, ui.polishedLine(), 1f));
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                View line = new View(host);
                line.setBackgroundColor(ui.polishedLine());
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                llp.leftMargin = ui.dp(16);
                llp.rightMargin = ui.dp(16);
                card.addView(line, llp);
            }
            card.addView(buildRow(host, ui, entries.get(i)));
        }
        list.addView(card, ui.matchWrap(0));

        TextView foot = ui.text("同一天同一账号只保留最新一条；最多保留最近 1000 条",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        foot.setLineSpacing(ui.dp(1), 1f);
        LinearLayout.LayoutParams flp = ui.matchWrap(0);
        flp.topMargin = ui.dp(10);
        flp.leftMargin = ui.dp(4);
        flp.rightMargin = ui.dp(4);
        list.addView(foot, flp);
    }

    private static View buildRow(NativeHome host, Ui ui, CheckinLog.Entry e) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(ui.dp(16), ui.dp(13), ui.dp(16), ui.dp(13));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView time = ui.text(CheckinLog.timeText(e), 11f, M3.ON_SURFACE_VARIANT, false);
        time.setSingleLine(true);
        time.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        time.setMinWidth(ui.dp(86));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = ui.dp(10);
        row.addView(time, tlp);

        LinearLayout bodyWrap = ui.column();
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bodyWrap.setLayoutParams(blp);

        String vendor = e.vendorName == null || e.vendorName.isEmpty() ? e.vendor : e.vendorName;
        String acct = CheckinLog.maskAccount(e.account);
        String label = CheckinLog.outcomeLabel(e.outcome);
        boolean ok = CheckinLog.isSuccess(e.outcome);
        String reward = ok ? CheckinLog.rewardText(e.vendor, e.vendorName, e.credit, e.msg) : "";
        String body = vendor + " · " + acct + " · " + label;
        int role;
        if (ok && !reward.isEmpty()) {
            body += "，" + reward;
            role = M3.TERTIARY_TEXT;
        } else if (ok) {
            role = M3.ON_SURFACE;
        } else {
            role = M3.ERROR_TEXT;
        }
        TextView bt = ui.text(body, Ui.SP_BODY, role, false);
        bt.setLineSpacing(ui.dp(2), 1f);
        bodyWrap.addView(bt);
        if (!ok) {
            String msg = e.msg == null ? "" : e.msg.trim();
            if (!msg.isEmpty()) {
                TextView mt = ui.text(msg, 11f, M3.ON_SURFACE_VARIANT, false);
                mt.setLineSpacing(ui.dp(1), 1f);
                mt.setMaxLines(2);
                mt.setEllipsize(TextUtils.TruncateAt.END);
                bodyWrap.addView(mt, ui.matchWrap(4));
            }
        }
        row.addView(bodyWrap);
        return row;
    }
}
