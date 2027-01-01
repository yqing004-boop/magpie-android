package com.magpie.android;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 首次使用时的模式选择（只出现一次）：
 * 第 1 步在「本地模式 / 看板模式」之间选；选看板进入第 2 步填远端地址与 k。
 *
 * <p>只有从未进入过主界面的全新安装会触发（见 {@link Prefs#modeChosen}）；
 * 老用户升级不会弹。选完写入 {@code mode_chosen=true} 再进 {@link NativeHome}。
 */
public final class ModeSelectActivity extends I18nActivity {

    private Ui ui;
    private int step = 1;
    private boolean dashSelected;
    private int navH;

    private LinearLayout localCard;
    private LinearLayout dashCard;
    private View localDot;
    private View dashDot;
    private TextView continueBtn;

    private EditText urlIn;
    private EditText keyIn;
    private TextView status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Ui(this);
        ThemeSwitch.paintWindow(this);
        setupImmersive();
        navH = MainActivity.barHeightOf(this, "navigation_bar_height");
        if (savedInstanceState != null) {
            step = savedInstanceState.getInt("step", 1);
            dashSelected = savedInstanceState.getBoolean("dash", false);
        } else {
            // 已经开着看板模式的用户升级后先看到引导：默认选中看板，下一步预填原来的地址
            dashSelected = Prefs.dashboardActive(this);
        }
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("step", step);
        out.putBoolean("dash", dashSelected);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : ui.dp(24);
    }

    private void setupImmersive() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            w.setNavigationBarContrastEnforced(false);
            w.setStatusBarContrastEnforced(false);
        }
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        boolean light = !M3.dark(this);
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (light && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private void render() {
        LinearLayout root = ui.column();
        root.setBackgroundColor(ui.pageBg());
        root.setPadding(0, statusBarHeight(), 0, 0);
        if (step == 1) {
            root.addView(buildStepOne(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            root.addView(buildStepTwo(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        setContentView(root);
        if (step == 1) {
            refreshSelection();
        }
    }

    // ------------------------------------------------------------------
    // 第 1 步：模式选择
    // ------------------------------------------------------------------

    private View buildStepOne() {
        LinearLayout wrap = ui.column();
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(14), ui.dp(22), ui.dp(12));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher_legacy);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setClipToOutline(true);
        logo.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ui.dp(18));
            }
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ui.dp(62), ui.dp(62));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(logo, llp);

        TextView title = ui.text("欢迎使用 Magpie", 24f, M3.ON_SURFACE, true);
        title.setGravity(Gravity.CENTER);
        body.addView(title, ui.matchWrap(14));

        TextView sub = ui.text("第一次使用，请先选择运行方式", Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        sub.setGravity(Gravity.CENTER);
        body.addView(sub, ui.matchWrap(24));

        // 本地模式卡
        LinearLayout local = modeCard(true);
        LinearLayout lh = cardHead(local, R.drawable.ic_server, "本地模式", true,
                "完整功能 · 网关运行在这台手机上", true);
        localDot = (View) lh.getTag();
        local.addView(featureRow("在手机上直接启动 Magpie 网关和内核，可给手机上的 AI 工具提供 API", 0), ui.matchWrap(10));
        local.addView(featureRow("功能完整：添加/管理供应商、路由、插件、签到、测速、用量归档都能用", 1), ui.matchWrap(10));
        local.addView(featureRow("需要后台保活（通知、电池优化豁免），比看板模式更耗电", 2), ui.matchWrap(6));
        local.setOnClickListener(v -> {
            dashSelected = false;
            refreshSelection();
        });
        localCard = local;
        body.addView(local, ui.matchWrap(16));

        // 看板模式卡
        LinearLayout dash = modeCard(false);
        LinearLayout dh = cardHead(dash, R.drawable.ic_layout_dashboard, "看板模式", false,
                "远程连接 · 可读写管理远端 Magpie", false);
        dashDot = (View) dh.getTag();
        dash.addView(featureRow("不在手机上运行网关和内核，更省电、不发热", 1), ui.matchWrap(10));
        dash.addView(featureRow("查看并管理远端：用量、额度、路由、上下文，供应商、脱敏、插件等配置也能改；支持局域网和内网穿透（Cloudflare 隧道等）", 0), ui.matchWrap(10));
        dash.addView(featureRow("这些是本机功能、看板不可用：重启本机网关、日志、备份、测速、本地归档", 3), ui.matchWrap(10));
        dash.addView(featureRow("下一步需要填远端网页地址和密钥 k", 3), ui.matchWrap(6));
        dash.setOnClickListener(v -> {
            dashSelected = true;
            refreshSelection();
        });
        dashCard = dash;
        body.addView(dash, ui.matchWrap(16));

        TextView tip = ui.text("以后想换，可随时在「菜单 → 看板模式」里切换",
                Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        tip.setGravity(Gravity.CENTER);
        body.addView(tip);
        wrap.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 底部固定按钮
        LinearLayout bottom = bottomBar();
        continueBtn = primaryButton("使用本地模式，继续");
        continueBtn.setOnClickListener(v -> {
            if (!dashSelected) {
                Prefs.setDashboardMode(this, false);
                Prefs.setModeChosen(this, true);
                openHome();
            } else {
                step = 2;
                render();
            }
        });
        bottom.addView(continueBtn);
        wrap.addView(bottom);
        return wrap;
    }

    private void refreshSelection() {
        if (localCard == null || dashCard == null) {
            return;
        }
        styleModeCard(localCard, !dashSelected);
        styleModeCard(dashCard, dashSelected);
        if (localDot != null) {
            localDot.setVisibility(dashSelected ? View.GONE : View.VISIBLE);
        }
        if (dashDot != null) {
            dashDot.setVisibility(dashSelected ? View.VISIBLE : View.GONE);
        }
        if (continueBtn != null) {
            continueBtn.setText(I18n.t(dashSelected ? "使用看板模式，继续" : "使用本地模式，继续"));
        }
    }

    private LinearLayout modeCard(boolean sel) {
        LinearLayout c = ui.column();
        styleModeCard(c, sel);
        c.setClickable(true);
        c.setFocusable(true);
        Motion.pressQuiet(c, 0.99f);
        return c;
    }

    private void styleModeCard(LinearLayout c, boolean sel) {
        c.setBackground(ui.roundStroke(
                sel ? 0xFFF5F9FF : ui.col(M3.SURFACE_CONTAINER_LOWEST), 20,
                sel ? ui.col(M3.PRIMARY) : ui.col(M3.OUTLINE_VARIANT), sel ? 1.5f : 1f));
        c.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20));
    }

    private LinearLayout cardHead(LinearLayout parent, int iconRes, String title,
                                  boolean localStyle, String sub, boolean recommend) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(DashboardSheet.iconTile(ui, iconRes),
                new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)));
        LinearLayout texts = ui.column();
        LinearLayout titleLine = ui.row();
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        titleLine.addView(ui.text(title, Ui.SP_SUBTITLE, M3.ON_SURFACE, true));
        if (recommend) {
            TextView badge = ui.text("推荐", Ui.SP_TINY, M3.ON_PRIMARY, true);
            badge.setPadding(ui.dp(8), ui.dp(2), ui.dp(8), ui.dp(2));
            badge.setBackground(ui.round(ui.col(M3.PRIMARY), 7));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = ui.dp(8);
            titleLine.addView(badge, blp);
        }
        texts.addView(titleLine);
        TextView st = ui.text(sub, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        texts.addView(st, ui.matchWrap(4));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        row.addView(texts, tlp);

        // 单选圈：外圈 + 内点
        FrameLayout ring = new FrameLayout(this);
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(Color.WHITE);
        outer.setStroke(ui.dp(2), ui.col(M3.PRIMARY));
        ring.setBackground(outer);
        View inner = new View(this);
        inner.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
        inner.setTag(Boolean.TRUE);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(ui.dp(10), ui.dp(10));
        ilp.gravity = Gravity.CENTER;
        ring.addView(inner, ilp);
        ring.setTag(inner);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
        row.addView(ring, rlp);
        row.setTag(inner);
        parent.addView(row);
        return row;
    }

    private View featureRow(String text, int tone) {
        LinearLayout row = ui.row();
        row.setGravity(android.view.Gravity.TOP);
        View dot = new View(this);
        int color = tone == 2 ? 0xFFF79009 : (tone == 3 ? ui.col(M3.ON_SURFACE_VARIANT) : ui.col(M3.PRIMARY));
        dot.setBackground(ui.round(color, 999));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ui.dp(6), ui.dp(6));
        dlp.topMargin = ui.dp(9);
        dlp.rightMargin = ui.dp(10);
        row.addView(dot, dlp);
        TextView t = ui.text(text, Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        t.setLineSpacing(ui.dp(2), 1f);
        row.addView(t, ui.weight(1f));
        return row;
    }

    // ------------------------------------------------------------------
    // 第 2 步：看板连接配置
    // ------------------------------------------------------------------

    private View buildStepTwo() {
        LinearLayout wrap = ui.column();

        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(ui.dp(16), ui.dp(10), ui.dp(20), ui.dp(10));
        ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 22);
        back.setRotation(180f);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(6), ui.dp(8), ui.dp(12), ui.dp(8));
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        backHit.setClickable(true);
        backHit.setFocusable(true);
        backHit.setOnClickListener(v -> {
            step = 1;
            render();
        });
        bar.addView(backHit);
        LinearLayout bt = ui.column();
        bt.addView(ui.text("连接远端 Magpie", Ui.SP_SUBTITLE, M3.ON_SURFACE, true));
        TextView bts = ui.text("看板模式 · 返回可重选模式", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        bt.addView(bts, ui.matchWrap(2));
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btlp.leftMargin = ui.dp(6);
        bar.addView(bt, btlp);
        TextView stepPill = ui.text("2 / 2", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        stepPill.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4));
        stepPill.setBackground(ui.round(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999));
        bar.addView(stepPill);
        wrap.addView(bar);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(22), ui.dp(8), ui.dp(22), ui.dp(12));
        scroll.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout form = DashboardSheet.card(ui);
        form.addView(DashboardSheet.cardTitle(ui, "填写远端地址和密钥"));
        TextView d = ui.text("连接成功后直接进入看板首页，不会在手机上启动网关。",
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        d.setLineSpacing(ui.dp(2), 1f);
        form.addView(d, ui.matchWrap(8));
        form.addView(DashboardSheet.fieldLabel(ui, "Magpie 网页地址"), ui.matchWrap(12));
        urlIn = DashboardSheet.input(ui, "http://192.168.1.5:3430 或 https://域名");
        urlIn.setText(Prefs.dashboardUrl(this));
        form.addView(urlIn, ui.matchWrap(10));

        LinearLayout pasteBtn = ui.row();
        pasteBtn.setGravity(Gravity.CENTER);
        pasteBtn.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14));
        pasteBtn.setPadding(ui.dp(10), ui.dp(11), ui.dp(10), ui.dp(11));
        pasteBtn.addView(ui.icon(R.drawable.ic_link, M3.PRIMARY, 18),
                new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)));
        TextView pt = ui.text("从剪贴板粘贴链接（自动提取 k）", Ui.SP_CAPTION, M3.PRIMARY, true);
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptlp.leftMargin = ui.dp(8);
        pasteBtn.addView(pt, ptlp);
        pasteBtn.setClickable(true);
        pasteBtn.setFocusable(true);
        Motion.press(pasteBtn);
        form.addView(pasteBtn, ui.matchWrap(12));

        form.addView(DashboardSheet.fieldLabel(ui, "访问密钥（k）"), ui.matchWrap(10));
        keyIn = DashboardSheet.input(ui, "粘贴带 ?k= 的链接会自动填入");
        keyIn.setText(Prefs.dashboardKey(this));
        form.addView(keyIn, ui.matchWrap(12));

        LinearLayout btnRow = ui.row();
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView test = ui.text("测试连接", Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        test.setGravity(Gravity.CENTER);
        test.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        test.setBackground(ui.roundStroke(ui.col(M3.SURFACE_CONTAINER_HIGHEST), 999,
                ui.col(M3.OUTLINE_VARIANT), 1f));
        test.setClickable(true);
        test.setFocusable(true);
        Motion.press(test);
        btnRow.addView(test, new LinearLayout.LayoutParams(ui.dp(126), ui.dp(44)));
        TextView hint = ui.text("建议先测一下，确认地址和 k 正确", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        hint.setPadding(ui.dp(10), 0, 0, 0);
        btnRow.addView(hint, ui.weight(1f));
        form.addView(btnRow);

        status = ui.text("", Ui.SP_TINY, M3.ON_SURFACE_VARIANT, false);
        status.setVisibility(View.GONE);
        form.addView(status, ui.matchWrap(10));
        body.addView(form, ui.matchWrap(14));

        LinearLayout help = DashboardSheet.card(ui);
        help.addView(DashboardSheet.cardTitle(ui, "去哪里找这两个值？"));
        help.addView(stepBullet("局域网电脑/NAS：",
                "在那台设备的 Magpie 里开启「局域网访问」，启动日志会打印 http://...:3430/?k=xxxx。"), ui.matchWrap(12));
        help.addView(stepBullet("内网穿透（Cloudflare 隧道等）：",
                "填穿透后的域名，例如 https://xxx.example.com，密钥填远端的固定 k。"), ui.matchWrap(12));
        help.addView(stepBullet("k 固定方法：",
                "在部署端设置环境变量 MAGPIE_WEB_KEY，重启后 k 就不会再变。"), ui.matchWrap(6));
        body.addView(help, ui.matchWrap(14));

        TextView note = ui.text(
                "内网穿透网络不稳定？进入看板后可在「菜单 → 看板模式」开启低频刷新、下载限速和省流默认周期。",
                Ui.SP_TINY, M3.PRIMARY, false);
        note.setLineSpacing(ui.dp(2), 1f);
        note.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        note.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14));
        body.addView(note);
        wrap.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        TextView save = primaryButton("保存并进入看板");
        save.setOnClickListener(v -> saveDashboardAndEnter());
        bottom.addView(save);
        wrap.addView(bottom);

        pasteBtn.setOnClickListener(v -> {
            String text = DashboardSheet.readClipboard(this);
            if (text.isEmpty()) {
                setStatus("剪贴板是空的", true);
                return;
            }
            String[] parsed = DashboardSheet.parseLink(text);
            if (parsed[0].isEmpty()) {
                setStatus("剪贴板里没有可用的地址", true);
                return;
            }
            urlIn.setText(parsed[0]);
            if (!parsed[1].isEmpty()) {
                keyIn.setText(parsed[1]);
                setStatus("已粘贴链接并提取出密钥，可以点「测试连接」", false);
            } else {
                setStatus("已粘贴地址（链接里没带 k=，请手动填密钥）", false);
            }
        });

        test.setOnClickListener(v -> {
            String[] parsed = DashboardSheet.parseLink(urlIn.getText().toString());
            String url = parsed[0];
            String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
            if (url.isEmpty()) {
                setStatus("请先填写远端 Magpie 的地址", true);
                return;
            }
            setStatus("正在测试连接…", false);
            new Thread(() -> {
                String err = MagpieApi.testDashboard(url, key);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (err == null) {
                        setStatus("连接成功，可以进入看板", false);
                    } else if (err.contains("密钥") || err.contains("401")) {
                        setStatus("连接失败：" + err + "（请核对密钥或展开重试）", true);
                    } else {
                        setStatus("连接失败：" + err, true);
                    }
                });
            }, "mode-select-test").start();
        });
        return wrap;
    }

    private void saveDashboardAndEnter() {
        String[] parsed = DashboardSheet.parseLink(urlIn.getText().toString());
        String url = parsed[0];
        String key = parsed[1].isEmpty() ? keyIn.getText().toString().trim() : parsed[1];
        if (url.isEmpty()) {
            setStatus("请先填写远端 Magpie 的地址", true);
            return;
        }
        if (key.isEmpty()) {
            setStatus("请填写密钥（或粘贴带 ?k= 的链接）", true);
            return;
        }
        Prefs.setDashboardUrl(this, url);
        Prefs.setDashboardKey(this, key);
        MagpieApi.clearDashboardAuth();
        Prefs.setDashboardMode(this, true);
        Prefs.setModeChosen(this, true);
        Prefs.rememberDashboardConnection(this, url, key);
        try { GatewayService.stop(this); } catch (Throwable ignored) {}
        try { AutoRevive.apply(this); } catch (Throwable ignored) {}
        openHome();
    }

    private void openHome() {
        Intent i = new Intent(this, NativeHome.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (step == 2) {
            step = 1;
            render();
        } else {
            super.onBackPressed();
        }
    }

    private LinearLayout bottomBar() {
        LinearLayout bar = ui.column();
        bar.setBackgroundColor(ui.col(M3.SURFACE_CONTAINER_LOWEST));
        bar.setPadding(ui.dp(22), ui.dp(12), ui.dp(22), ui.dp(14) + navH);
        View top = new View(this);
        top.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
        bar.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
        View space = new View(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(1, ui.dp(10));
        bar.addView(space, slp);
        return bar;
    }

    private TextView primaryButton(String label) {
        TextView b = ui.text(label, Ui.SP_BODY_LG, M3.ON_PRIMARY, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.round(ui.col(M3.PRIMARY), 999));
        b.setClickable(true);
        b.setFocusable(true);
        Motion.press(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48));
        b.setLayoutParams(lp);
        return b;
    }

    private TextView stepBullet(String head, String rest) {
        String trHead = I18n.t(head);
        String trRest = I18n.t(rest);
        String all = "•  " + trHead + trRest;
        SpannableString ss = new SpannableString(all);
        ss.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 3, 3 + trHead.length(),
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

    private void setStatus(String msg, boolean error) {
        if (status == null) {
            return;
        }
        status.setVisibility(View.VISIBLE);
        status.setText(I18n.t(msg));
        status.setTextColor(ui.col(error ? M3.ERROR : M3.TERTIARY));
    }
}
