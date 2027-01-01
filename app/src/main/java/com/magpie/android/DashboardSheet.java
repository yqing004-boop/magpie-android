package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.text.SpannableString;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 看板模式设置：填电脑或服务器上部署的 Magpie 网页地址 + 密钥，切换为只读看板。
 *
 * <p>开启后 App 不启动本机网关/内核，所有原生页面的数据都从远端读取；修改类 POST
 * 一律拒绝。已开启看板模式下保存新地址只原地重连，不杀进程重启。
 */
final class DashboardSheet {

    private DashboardSheet() {
    }

    static void show(final Activity act, final Ui ui, final MenuSheet.Host host) {
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        root.setBackground(ui.round(ui.pageBg(), 0));
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 标题行：返回 + 标题 + 右侧状态胶囊
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, ui.dp(2), 0, ui.dp(10));
        android.widget.ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 20);
        back.setRotation(180f);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(4), ui.dp(8), ui.dp(10), ui.dp(8));
        backHit.setClickable(true);
        backHit.setFocusable(true);
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        backHit.setOnClickListener(v -> {
            dialog.dismiss();
            MenuAllSheet.show(act, ui, host);
        });
        bar.addView(backHit);
        TextView title = ui.text("看板模式", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        bar.addView(title, tlp);

        boolean active = Prefs.dashboardActive(act);
        LinearLayout statePill = pillRow(ui, active ? "已启用" : "未启用", active);
        bar.addView(statePill);
        root.addView(bar);

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(0, 0, 0, ui.dp(8));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ===== 1. 顶部说明卡 =====
        LinearLayout intro = card(ui);
        LinearLayout introHead = headerRow(ui, R.drawable.ic_globe, "连接远端 Magpie",
                "查看并管理电脑、NAS 或服务器上的 Magpie", false);
        intro.addView(introHead);
        TextView introDesc = ui.text(
                "开启后手机不启动本地网关和内核，读取和修改都走远端网页接口："
                        + "供应商、路由、脱敏、插件等配置可直接修改；只有重启本机网关、日志、备份、测速、本地归档这些本机功能不可用。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        introDesc.setLineSpacing(ui.dp(2), 1f);
        intro.addView(introDesc, ui.matchWrap(12));
        body.addView(intro, ui.matchWrap(12));

        // ===== 2. 远端连接卡 =====
        LinearLayout conn = card(ui);
        conn.addView(cardTitle(ui, "远端连接"), ui.wrap());

        conn.addView(fieldLabel(ui, "Magpie 网页地址"), ui.matchWrap(10));
        final EditText urlIn = input(ui, "http://192.168.1.5:3430 或 https://域名");
        urlIn.setText(Prefs.dashboardUrl(act));
        LinearLayout.LayoutParams ulp = ui.matchWrap(8);
        conn.addView(urlIn, ulp);

        // 粘贴按钮（浅蓝底横条）
        LinearLayout pasteBtn = ui.row();
        pasteBtn.setGravity(Gravity.CENTER);
        pasteBtn.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14));
        pasteBtn.setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(11));
        pasteBtn.addView(ui.icon(R.drawable.ic_link, M3.PRIMARY, 18),
                new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        TextView pasteText = ui.text("粘贴带 ?k= 的链接（自动填入地址和密钥）",
                Ui.SP_CAPTION, M3.PRIMARY, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = ui.dp(8);
        pasteBtn.addView(pasteText, plp);
        pasteBtn.setClickable(true);
        pasteBtn.setFocusable(true);
        Motion.press(pasteBtn);
        conn.addView(pasteBtn, ui.matchWrap(12));

        conn.addView(fieldLabel(ui, "访问密钥（k）"), ui.matchWrap(4));
        final EditText keyIn = input(ui, "粘贴带 ?k= 的链接会自动提取；也可手动填");
        keyIn.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyIn.setTransformationMethod(
                android.text.method.PasswordTransformationMethod.getInstance());
        keyIn.setText(Prefs.dashboardKey(act));

        LinearLayout keyWrap = ui.row();
        keyWrap.setGravity(Gravity.CENTER_VERTICAL);
        keyWrap.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        keyIn.setBackground(null);
        keyWrap.addView(keyIn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final ImageView eye = ui.icon(R.drawable.ic_eye_off, M3.ON_SURFACE_VARIANT, 20);
        LinearLayout eyeHit = ui.row();
        eyeHit.setGravity(Gravity.CENTER);
        eyeHit.setPadding(ui.dp(10), ui.dp(10), ui.dp(12), ui.dp(10));
        eyeHit.addView(eye, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        eyeHit.setClickable(true);
        eyeHit.setFocusable(true);
        final boolean[] showKey = {false};
        eyeHit.setOnClickListener(v -> {
            showKey[0] = !showKey[0];
            keyIn.setTransformationMethod(showKey[0]
                    ? android.text.method.HideReturnsTransformationMethod.getInstance()
                    : android.text.method.PasswordTransformationMethod.getInstance());
            eye.setImageResource(showKey[0] ? R.drawable.ic_eye : R.drawable.ic_eye_off);
            eye.setColorFilter(ui.col(M3.ON_SURFACE_VARIANT));
            keyIn.setSelection(keyIn.getText().length());
        });
        keyWrap.addView(eyeHit);
        conn.addView(keyWrap, ui.matchWrap(12));

        final TextView status = ui.text("", Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        status.setLineSpacing(ui.dp(2), 1f);

        // 按钮：测试连接 + 保存（若未启用则「保存并启用」）
        LinearLayout btns = ui.row();
        btns.setGravity(Gravity.CENTER_VERTICAL);
        final TextView test = footButton(ui, "测试连接", false);
        btns.addView(test, new LinearLayout.LayoutParams(ui.dp(118), ui.dp(44)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ui.dp(44), 1f);
        slp.leftMargin = ui.dp(10);
        final TextView save = footButton(ui, active ? "保存修改" : "保存并启用", true);
        btns.addView(save, slp);
        conn.addView(btns);

        status.setPadding(ui.dp(2), ui.dp(10), ui.dp(2), 0);
        LinearLayout.LayoutParams stlp = ui.matchWrap(2);
        status.setVisibility(View.GONE);
        conn.addView(status, stlp);

        // 保存行为提示条
        LinearLayout noteBox = ui.row();
        noteBox.setGravity(Gravity.CENTER_VERTICAL);
        noteBox.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        noteBox.setBackground(ui.round(active ? 0xFFE8F7EF : ui.col(M3.PRIMARY_CONTAINER), 12));
        noteBox.addView(ui.icon(active ? R.drawable.ic_check : R.drawable.ic_info,
                active ? M3.TERTIARY : M3.PRIMARY, 18),
                new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        TextView noteText = ui.text(active
                        ? "已开启看板模式：保存后立即重连新地址并刷新页面，不会重启 App。"
                        : "保存后会停掉本机网关并平滑切换到看板模式，不会杀掉 App 进程。",
                Ui.SP_TINY, active ? M3.TERTIARY_TEXT : M3.ON_PRIMARY_CONTAINER, false);
        noteText.setLineSpacing(ui.dp(1), 1f);
        LinearLayout.LayoutParams ntlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ntlp.leftMargin = ui.dp(8);
        noteBox.addView(noteText, ntlp);
        conn.addView(noteBox, ui.matchWrap(14));
        body.addView(conn, ui.matchWrap(12));

        pasteBtn.setOnClickListener(v -> {
            String text = readClipboard(act);
            if (text.isEmpty()) {
                showStatus(status, "剪贴板是空的", true);
                return;
            }
            String[] parsed = parseLink(text);
            if (parsed[0].isEmpty()) {
                showStatus(status, "剪贴板里没有可用的地址", true);
                return;
            }
            urlIn.setText(parsed[0]);
            if (!parsed[1].isEmpty()) {
                keyIn.setText(parsed[1]);
                showStatus(status, "已粘贴链接并提取出密钥，可以点「测试连接」", false);
            } else {
                showStatus(status, "已粘贴地址（链接里没带 k=，请手动填密钥）", false);
            }
        });

        test.setOnClickListener(v -> {
            String[] parsed = parseLink(urlIn.getText().toString());
            String url = parsed[0];
            String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
            if (url.isEmpty()) {
                showStatus(status, "请先填写远端 magpie 的地址", true);
                return;
            }
            status.setVisibility(View.VISIBLE);
            showStatus(status, "正在测试连接…", false);
            new Thread(() -> {
                String err = MagpieApi.testDashboard(url, key);
                act.runOnUiThread(() -> {
                    if (act.isFinishing() || act.isDestroyed()) {
                        return;
                    }
                    if (err == null) {
                        showStatus(status, "连接成功，可以保存", false, true);
                    } else if (err.contains("密钥") || err.contains("401")) {
                        showStatus(status, "连接失败：" + err
                                + "（密钥不对或已变，展开下面「连接帮助」看看）", true);
                    } else {
                        showStatus(status, "连接失败：" + err, true);
                    }
                });
            }, "magpie-dashboard-test").start();
        });

        save.setOnClickListener(v -> {
            String[] parsed = parseLink(urlIn.getText().toString());
            String url = parsed[0];
            String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
            if (url.isEmpty()) {
                showStatus(status, "请先填写远端 magpie 的地址", true);
                return;
            }
            if (key.isEmpty()) {
                showStatus(status, "请填写密钥（或粘贴带 ?k= 的链接）", true);
                return;
            }
            boolean alreadyDashboard = Prefs.dashboardActive(act);
            Prefs.setDashboardUrl(act, url);
            Prefs.setDashboardKey(act, key);
            MagpieApi.clearDashboardAuth();
            Prefs.setDashboardMode(act, true);
            Prefs.setModeChosen(act, true);
            Prefs.rememberDashboardConnection(act, url, key);
            dialog.dismiss();
            if (alreadyDashboard) {
                // 已开启看板：原地重连新远端，不重启 App
                I18n.toast(act, "已保存，正在连接新地址…", Toast.LENGTH_SHORT).show();
                if (act instanceof NativeHome) {
                    ((NativeHome) act).reloadDashboardConnection();
                } else {
                    ThemeSwitch.recreate(act);
                }
            } else {
                // 本地 → 看板：停本机网关，进程内重建界面（不杀进程）
                try { GatewayService.stop(act); } catch (Throwable ignored) {}
                try { AutoRevive.apply(act); } catch (Throwable ignored) {}
                I18n.toast(act, "已切换到看板模式", Toast.LENGTH_SHORT).show();
                ThemeSwitch.recreate(act);
            }
        });

        // ===== 3. 省流与刷新卡 =====
        LinearLayout saveFlow = card(ui);
        saveFlow.addView(cardTitle(ui, "省流与刷新"), ui.wrap());
        TextView sfSub = ui.text(
                "内网穿透、Cloudflare 隧道卡顿或占满带宽时使用；这里所有改动立即生效，无需保存或重启。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        sfSub.setLineSpacing(ui.dp(2), 1f);
        saveFlow.addView(sfSub, ui.matchWrap(4));

        saveFlow.addView(divider(act, ui));

        // 下载限速
        LinearLayout rateHead = ui.row();
        rateHead.setGravity(Gravity.CENTER_VERTICAL);
        rateHead.addView(ui.icon(R.drawable.ic_download, M3.PRIMARY, 20),
                new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        TextView rateTitle = ui.text("下载限速", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams rtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rtlp.leftMargin = ui.dp(8);
        rateHead.addView(rateTitle, rtlp);
        TextView tagLive = ui.text("立即生效", Ui.SP_TINY, M3.PRIMARY, true);
        tagLive.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
        tagLive.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 8));
        LinearLayout.LayoutParams tgl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tgl.leftMargin = ui.dp(8);
        rateHead.addView(tagLive, tgl);
        saveFlow.addView(rateHead);

        TextView rateDesc = ui.text(
                "限制每次下载的速度，避免几 MB 的用量数据瞬间占满隧道带宽。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        rateDesc.setLineSpacing(ui.dp(2), 1f);
        saveFlow.addView(rateDesc, ui.matchWrap(8));

        int kb = Prefs.dashboardRateLimitKb(act);
        int rateSel = kb == 300 ? 1 : (kb == 1024 ? 2 : 0);
        saveFlow.addView(ui.segmented(new String[]{"不限", "300 KB/s", "1 MB/s"}, rateSel, idx ->
                Prefs.setDashboardRateLimitKb(act, idx == 1 ? 300 : (idx == 2 ? 1024 : 0))),
                ui.matchWrap(6));
        TextView rateFoot = ui.text(
                "限速后大页面加载会变慢，但能留给隧道内其它连接带宽。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        rateFoot.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(11f));
        saveFlow.addView(rateFoot);

        saveFlow.addView(divider(act, ui));

        // 低频刷新（右侧统一 Toggle）
        LinearLayout lowHead = ui.row();
        lowHead.setGravity(Gravity.CENTER_VERTICAL);
        lowHead.addView(ui.icon(R.drawable.ic_clock, M3.PRIMARY, 20),
                new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        TextView lowTitle = ui.text("低频刷新", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams ltl = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ltl.leftMargin = ui.dp(8);
        lowHead.addView(lowTitle, ltl);
        Toggle lowToggle = ui.toggle(Prefs.dashboardLowFreq(act));
        lowHead.addView(lowToggle, new LinearLayout.LayoutParams(ui.dp(52), ui.dp(34)));
        saveFlow.addView(lowHead);
        lowToggle.setOnCheckedChangeListener((b, on) -> {
            Prefs.setDashboardLowFreq(act, on);
            if (act instanceof NativeHome) {
                ((NativeHome) act).rescheduleAutoRefresh();
            }
        });
        TextView lowDesc = ui.text(
                "自动刷新由 40 秒延长到 120 秒；实时路由由 25 秒长连接改为每 10 秒拉取一次，减少长连接被隧道掐断后反复重连。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        lowDesc.setLineSpacing(ui.dp(2), 1f);
        saveFlow.addView(lowDesc, ui.matchWrap(10));

        saveFlow.addView(divider(act, ui));

        // 概览默认周期
        LinearLayout perHead = ui.row();
        perHead.setGravity(Gravity.CENTER_VERTICAL);
        perHead.addView(ui.icon(R.drawable.ic_period_today, M3.PRIMARY, 20),
                new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        TextView perTitle = ui.text("概览默认周期", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptl.leftMargin = ui.dp(8);
        perHead.addView(perTitle, ptl);
        saveFlow.addView(perHead);

        TextView perDesc = ui.text(
                "概览页默认统计范围。周期越短返回的数据越小、加载越快；在概览页手动切换周期时以手动选择为准。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        perDesc.setLineSpacing(ui.dp(2), 1f);
        saveFlow.addView(perDesc, ui.matchWrap(8));
        String per = Prefs.dashboardPeriod(act);
        int perSel = "last:24h0m0s".equals(per) ? 1 : ("7d".equals(per) ? 2 : 0);
        saveFlow.addView(ui.segmented(new String[]{"今天", "24 小时", "7 天"}, perSel, idx -> {
            String val = idx == 1 ? "last:24h0m0s" : (idx == 2 ? "7d" : "today");
            Prefs.setDashboardPeriod(act, val);
            if (act instanceof NativeHome) {
                ((NativeHome) act).applyDashboardPeriod(val);
            }
        }), ui.matchWrap(4));
        body.addView(saveFlow, ui.matchWrap(12));

        // ===== 4. 历史连接卡 =====
        final LinearLayout historyCard = card(ui);
        body.addView(historyCard, ui.matchWrap(12));
        final Runnable[] renderHistory = new Runnable[1];
        renderHistory[0] = new Runnable() {
            @Override
            public void run() {
                historyCard.removeAllViews();
                java.util.List<org.json.JSONObject> hist = Prefs.dashboardHistory(act);
                if (hist.isEmpty()) {
                    historyCard.setVisibility(View.GONE);
                    return;
                }
                historyCard.setVisibility(View.VISIBLE);
                historyCard.addView(cardTitle(ui, "历史连接"), ui.wrap());
                TextView histSub = ui.text("点一下切换连接，点「编辑」可改名或删除",
                        Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                historyCard.addView(histSub, ui.matchWrap(4));
                final String cur = Prefs.dashboardUrl(act);
                int added = 0;
                for (final org.json.JSONObject o : hist) {
                    final String hu = NativeData.str(o, "url", "");
                    final String hk = NativeData.str(o, "key", "");
                    final String hn = NativeData.str(o, "name", "");
                    if (hu.isEmpty()) {
                        continue;
                    }
                    if (added > 0) {
                        View dv = new View(act);
                        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                        dv.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                        historyCard.addView(dv, dlp);
                    }
                    LinearLayout row = ui.row();
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, ui.dp(12), 0, ui.dp(10));
                    LinearLayout texts = ui.column();
                    boolean named = !hn.trim().isEmpty();
                    TextView u = ui.text(named ? hn : hu, Ui.SP_CAPTION, M3.ON_SURFACE, true);
                    u.setSingleLine(true);
                    u.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(u);
                    String subText = (named ? hu + " · " : "")
                            + (hk.isEmpty() ? "未保存密钥" : "密钥已保存");
                    TextView sub = ui.text(subText,
                            Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                    sub.setSingleLine(true);
                    sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    texts.addView(sub, ui.matchWrap(2));
                    row.addView(texts, ui.weight(1f));

                    if (cur.equals(hu)) {
                        TextView now = ui.text("当前连接", Ui.SP_TINY, M3.PRIMARY, true);
                        now.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
                        now.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 8));
                        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        nlp.leftMargin = ui.dp(8);
                        row.addView(now, nlp);
                    }
                    // 编辑标签：铅笔 + 「编辑」，点开可自定义名称或删除
                    LinearLayout editTag = ui.row();
                    editTag.setGravity(Gravity.CENTER_VERTICAL);
                    editTag.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 9,
                            ui.col(M3.OUTLINE_VARIANT), 1f));
                    editTag.setPadding(ui.dp(9), ui.dp(6), ui.dp(9), ui.dp(6));
                    editTag.addView(ui.icon(R.drawable.ic_edit, M3.ON_SURFACE_VARIANT, 15),
                            new LinearLayout.LayoutParams(ui.dp(15), ui.dp(15)));
                    TextView editTxt = ui.text("编辑", Ui.SP_TINY, M3.ON_SURFACE, true);
                    LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    etlp.leftMargin = ui.dp(4);
                    editTag.addView(editTxt, etlp);
                    LinearLayout.LayoutParams etagLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    etagLp.leftMargin = ui.dp(8);
                    editTag.setClickable(true);
                    editTag.setFocusable(true);
                    editTag.setOnClickListener(v -> showEditConnection(act, ui, hu, hn, new Runnable() {
                        @Override
                        public void run() {
                            renderHistory[0].run();
                        }
                    }));
                    row.addView(editTag, etagLp);

                    row.setClickable(true);
                    row.setFocusable(true);
                    row.setOnClickListener(v -> {
                        urlIn.setText(hu);
                        keyIn.setText(hk);
                        showStatus(status, "已填入历史连接，核对后点「保存」生效", false);
                        scroll.smoothScrollTo(0, 0);
                    });
                    historyCard.addView(row);
                    added++;
                }
                if (added == 0) {
                    historyCard.setVisibility(View.GONE);
                } else {
                    TextView tip = ui.text(
                            "点一条历史连接只会填入上方输入框，不会直接切换或重启；核对后点「保存修改」生效。",
                            Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
                    tip.setLineSpacing(ui.dp(2), 1f);
                    historyCard.addView(tip, ui.matchWrap(10));
                }
            }
        };
        renderHistory[0].run();

        // ===== 5. 连接帮助（默认折叠） =====
        LinearLayout helpCard = card(ui);
        LinearLayout helpHead = ui.row();
        helpHead.setGravity(Gravity.CENTER_VERTICAL);
        View iconBox = iconTile(ui, R.drawable.ic_info);
        helpHead.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        LinearLayout helpTitleBox = ui.column();
        helpTitleBox.addView(cardTitle(ui, "连接帮助：怎么找 k / 固定 k"));
        TextView helpSub = ui.text("点开查看详细步骤，平时收起不占地方",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        helpTitleBox.addView(helpSub, ui.matchWrap(3));
        LinearLayout.LayoutParams htl = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        htl.leftMargin = ui.dp(12);
        helpHead.addView(helpTitleBox, htl);
        final ImageView helpChev = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 22);
        helpHead.addView(helpChev, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        helpCard.addView(helpHead);

        final LinearLayout helpDetail = ui.column();
        helpDetail.setVisibility(View.GONE);
        helpDetail.addView(divider(act, ui));
        helpDetail.addView(helpBullet(ui, "找 k：",
                "在部署 Magpie 的设备上看启动日志，形如 http://...:3430/?k=xxxx，"
                        + "整条复制粘贴即可；Docker 用 docker logs 查看。"));
        helpDetail.addView(helpBullet(ui, "固定 k：",
                "重启 Magpie 后 k 可能会变。设置环境变量 MAGPIE_WEB_KEY（至少 16 位，"
                        + "字母数字或 - . _ ~）后重启即可固定。"));
        helpDetail.addView(helpBullet(ui, "Cloudflare 隧道 / 反代：",
                "直接填 https://你的域名（建议带 https://）。App 会自动按服务端下发的 "
                        + "Cookie 鉴权，不再因 443 与 3430 端口不同报 401。"));
        helpDetail.addView(helpBullet(ui, "提示 401：",
                "多半是密钥不对或远端重启换了 k；隧道刚建立时也可能首次握手超时，点「测试连接」重试一次。"));

        TextView copyAi = footButton(ui, "复制「让 AI 帮我固定 k」的操作说明", false);
        copyAi.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 999));
        copyAi.setTextColor(ui.col(M3.PRIMARY));
        copyAi.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Magpie", aiPrompt()));
            }
            I18n.toast(act, "已复制，粘贴给电脑上的 AI 即可", Toast.LENGTH_SHORT).show();
        });
        helpDetail.addView(copyAi, ui.matchWrap(16));
        helpCard.addView(helpDetail);

        helpHead.setClickable(true);
        helpHead.setFocusable(true);
        helpHead.setOnClickListener(v -> {
            boolean show = helpDetail.getVisibility() != View.VISIBLE;
            helpDetail.setVisibility(show ? View.VISIBLE : View.GONE);
            helpChev.setRotation(show ? 180f : 0f);
            helpSub.setText(I18n.t(show ? "展开查看，平时收起不占地方" : "点开查看详细步骤，平时收起不占地方"));
        });
        body.addView(helpCard, ui.matchWrap(12));

        // ===== 6. 关闭看板模式（仅已开启时显示） =====
        if (Prefs.dashboardActive(act)) {
            final TextView off = ui.text("关闭看板模式（切回本地网关）",
                    Ui.SP_BODY_LG, M3.ERROR, true);
            off.setTextColor(Color.rgb(214, 52, 48));
            off.setGravity(Gravity.CENTER);
            off.setBackground(ui.roundStroke(0xFFFFF8F8, 999, 0xFFF3C2C4, 1f));
            off.setClickable(true);
            off.setFocusable(true);
            Motion.press(off);
            off.setOnClickListener(v -> {
                Prefs.setDashboardMode(act, false);
                Prefs.setModeChosen(act, true);
                try { AutoRevive.apply(act); } catch (Throwable ignored) {}
                dialog.dismiss();
                I18n.toast(act, "正在切回本地网关…", Toast.LENGTH_SHORT).show();
                // 进程内重建，onCreate 会启动本机网关；不杀进程
                ThemeSwitch.recreate(act);
            });
            body.addView(off, ui.matchWrap(4));
        }

        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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

    /** 历史连接编辑：自定义名称或删除这条连接。 */
    static void showEditConnection(final Activity act, final Ui ui, final String url,
                                   String curName, final Runnable onChanged) {
        final Dialog d = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        root.setBackground(ui.round(ui.pageBg(), 0));
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16),
                ui.dp(20) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(10));
        bar.addView(ui.text("编辑连接", Ui.SP_SUBTITLE, M3.ON_SURFACE, true),
                ui.weight(1f));
        ImageView close = ui.icon(R.drawable.ic_chevron_down, M3.ON_SURFACE_VARIANT, 22);
        LinearLayout closeHit = ui.row();
        closeHit.setGravity(Gravity.CENTER);
        closeHit.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        closeHit.addView(close, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        closeHit.setClickable(true);
        closeHit.setFocusable(true);
        closeHit.setOnClickListener(v -> d.dismiss());
        bar.addView(closeHit);
        root.addView(bar);

        LinearLayout card = card(ui);
        card.addView(fieldLabel(ui, "连接名称"), ui.matchWrap(10));
        final EditText nameIn = input(ui, "给这条连接起个名字（可留空）");
        nameIn.setText(curName == null ? "" : curName);
        card.addView(nameIn, ui.matchWrap(8));
        TextView nameHint = ui.text("自定义名称只保存在手机本地，用来区分多条连接，不会同步到远端。",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        nameHint.setLineSpacing(ui.dp(2), 1f);
        card.addView(nameHint);

        card.addView(fieldLabel(ui, "地址"), ui.matchWrap(16));
        TextView addr = ui.text(url, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        addr.setLineSpacing(ui.dp(2), 1f);
        addr.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        addr.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12));
        card.addView(addr, ui.matchWrap(6));

        LinearLayout btns = ui.row();
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = ui.matchWrap(18);
        blp.topMargin = ui.dp(8);
        btns.setLayoutParams(blp);
        final TextView cancel = footButton(ui, "取消", false);
        cancel.setOnClickListener(v -> d.dismiss());
        btns.addView(cancel, new LinearLayout.LayoutParams(ui.dp(110), ui.dp(44)));
        final TextView save = footButton(ui, "保存名称", true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        slp.leftMargin = ui.dp(10);
        save.setOnClickListener(v -> {
            String name = nameIn.getText().toString().trim();
            Prefs.renameDashboardConnection(act, url, name);
            d.dismiss();
            I18n.toast(act, name.isEmpty() ? "已清除自定义名称" : "已保存连接名称",
                    Toast.LENGTH_SHORT).show();
            if (onChanged != null) {
                onChanged.run();
            }
        });
        btns.addView(save, slp);
        card.addView(btns);

        final TextView del = ui.text("删除这条连接", Ui.SP_BODY_LG, M3.ERROR, true);
        del.setTextColor(Color.rgb(214, 52, 48));
        del.setGravity(Gravity.CENTER);
        del.setBackground(ui.roundStroke(0xFFFFF8F8, 999, 0xFFF3C2C4, 1f));
        del.setPadding(ui.dp(16), ui.dp(11), ui.dp(16), ui.dp(11));
        del.setClickable(true);
        del.setFocusable(true);
        Motion.press(del);
        del.setOnClickListener(v -> {
            Prefs.removeDashboardConnection(act, url);
            d.dismiss();
            I18n.toast(act, "已删除这条连接", Toast.LENGTH_SHORT).show();
            if (onChanged != null) {
                onChanged.run();
            }
        });
        LinearLayout.LayoutParams dlp = ui.matchWrap(14);
        dlp.topMargin = ui.dp(14);
        card.addView(del, dlp);

        root.addView(card, ui.matchWrap(10));

        d.setContentView(root);
        Window w = d.getWindow();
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
        Ui.setupImmersiveDialog(d, ui);
        d.show();
        Ui.installDialogInsets(root, ui, 16, 10, 16);
    }

    // ------------------------------------------------------------------
    // 共享小工具（ModeSelectActivity 也复用）
    // ------------------------------------------------------------------

    static String[] parseLink(String raw) {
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

    static String readClipboard(Activity act) {
        String text = "";
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
                text = cs == null ? "" : cs.toString().trim();
            }
        } catch (Throwable ignored) {
        }
        return text;
    }

    static EditText input(Ui ui, String hint) {
        EditText e = new EditText(ui.ctx);
        e.setHint(I18n.t(hint));
        e.setSingleLine(true);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.spPx(14f));
        e.setTextColor(ui.col(M3.ON_SURFACE));
        e.setHintTextColor(ui.col(M3.ON_SURFACE_VARIANT));
        e.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 12,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        e.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));
        return e;
    }

    static LinearLayout card(Ui ui) {
        LinearLayout c = ui.card();
        c.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));
        return c;
    }

    static TextView cardTitle(Ui ui, String s) {
        return ui.text(s, Ui.SP_BODY_LG, M3.ON_SURFACE, true);
    }

    static TextView fieldLabel(Ui ui, String s) {
        TextView t = ui.text(s, Ui.SP_CAPTION, M3.ON_SURFACE, true);
        t.setPadding(0, 0, 0, 0);
        return t;
    }

    static View iconTile(Ui ui, int res) {
        LinearLayout box = ui.row();
        box.setGravity(Gravity.CENTER);
        box.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 13));
        box.addView(ui.icon(res, M3.PRIMARY, 22),
                new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        return box;
    }

    static LinearLayout headerRow(Ui ui, int iconRes, String title, String sub, boolean badge) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(iconTile(ui, iconRes), new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        TextView t = ui.text(title, Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        texts.addView(t);
        TextView s = ui.text(sub, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        texts.addView(s, ui.matchWrap(3));
        row.addView(texts, tlp);
        return row;
    }

    private static LinearLayout pillRow(Ui ui, String label, boolean green) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(ui.round(green ? 0xFFE8F7EF : ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999));
        row.setPadding(ui.dp(12), ui.dp(5), ui.dp(12), ui.dp(5));
        View dot = new View(ui.ctx);
        dot.setBackground(ui.round(green ? 0xFF18A058 : ui.col(M3.ON_SURFACE_VARIANT), 999));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(7), ui.dp(7));
        dlp.rightMargin = ui.dp(6);
        row.addView(dot, dlp);
        TextView t = ui.text(label, Ui.SP_TINY, green ? M3.TERTIARY_TEXT : M3.ON_SURFACE_VARIANT, true);
        if (green) {
            t.setTextColor(Color.rgb(24, 160, 88));
        }
        row.addView(t);
        return row;
    }

    private static TextView helpBullet(Ui ui, String boldHead, String rest) {
        // 标题与正文分开翻译：SpannableString 直接 setText，不会走 ui.text 的 I18n.t
        String head = I18n.t(boldHead);
        String body = I18n.t(rest);
        String all = "•  " + head + body;
        SpannableString ss = new SpannableString(all);
        ss.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 3, 3 + head.length(),
                SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView t = ui.text("", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        t.setText(ss);
        t.setLineSpacing(ui.dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ui.dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private static void showStatus(TextView status, String msg, boolean error) {
        showStatus(status, msg, error, false);
    }

    private static void showStatus(TextView status, String msg, boolean error, boolean ok) {
        status.setVisibility(View.VISIBLE);
        status.setText(I18n.t(msg));
        status.setTextColor(status.getContext().getApplicationContext() != null
                ? (error ? statusColor(status, M3.ERROR)
                    : (ok ? statusColor(status, M3.TERTIARY) : statusColor(status, M3.ON_SURFACE_VARIANT)))
                : Color.GRAY);
    }

    private static int statusColor(TextView t, int role) {
        // 使用当前页面 M3 令牌（同 Activity 主题）
        return t.getContext() instanceof Activity
                ? new Ui((Activity) t.getContext()).col(role) : Color.GRAY;
    }

    private static TextView footButton(Ui ui, String label, boolean primary) {
        TextView b = ui.text(label, Ui.SP_BODY_LG,
                primary ? M3.ON_PRIMARY : M3.ON_SURFACE, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        b.setBackground(primary
                ? ui.round(ui.col(M3.PRIMARY), 999)
                : ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_LOWEST), 999,
                        ui.col(M3.OUTLINE_VARIANT), 1f));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        return b;
    }

    static View divider(Activity act, Ui ui) {
        View v = new View(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        lp.topMargin = ui.dp(16);
        lp.bottomMargin = ui.dp(16);
        v.setLayoutParams(lp);
        v.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        return v;
    }

    private static String aiPrompt() {
        return I18n.isEnglish() ? AI_PROMPT_EN : AI_PROMPT;
    }

    private static final String AI_PROMPT_EN = ""
            + "Help me pin the web access key (k value) of Magpie on my computer, and tell me the connection details:\n"
            + "1. Find out how Magpie is started on the computer (desktop app / command line / system service / Docker).\n"
            + "2. Pin the web key with the MAGPIE_WEB_KEY environment variable: at least 16 chars, letters, digits and - . _ ~ only"
            + " (you can generate one with openssl rand -hex 16).\n"
            + "3. Restart Magpie with this pinned key, and make sure it allows LAN access (listen on 0.0.0.0, web port 3430).\n"
            + "4. Confirm the k= in the Magpie web link printed in the startup log matches the pinned value.\n"
            + "5. Finally tell me: the web address (e.g. http://192.168.1.5:3430) and the k value.";

    private static final String AI_PROMPT = ""
            + "帮我固定电脑上 Magpie 的网页访问密钥（k 值），并把连接信息告诉我：\n"
            + "1. 找到电脑上 Magpie 是怎么启动的（桌面版 / 命令行 / 系统服务 / Docker）。\n"
            + "2. 用环境变量 MAGPIE_WEB_KEY 固定网页密钥：至少 16 位，只能用字母、数字和 - . _ ~"
            + "（可以用 openssl rand -hex 16 生成一个）。\n"
            + "3. 用这个固定密钥重启 Magpie，并确认它允许局域网访问（监听 0.0.0.0，网页端口 3430）。\n"
            + "4. 确认启动日志里打印的 Magpie web 链接中的 k= 和固定值一致。\n"
            + "5. 最后告诉我：网页地址（例如 http://192.168.1.5:3430）和 k 值。";
}
