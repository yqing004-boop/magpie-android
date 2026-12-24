package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 原生菜单面板（原生首页与网页宿主共用）：三组数组 + 卡片渲染 + 底部弹层。 */
public final class MenuSheet {

    /** 菜单项点击回调：由宿主分发到具体动作。 */
    public interface Host {
        void onMenuAction(int group, int index, String title);
    }

    private MenuSheet() {
    }

    /**
     * 菜单弹层：3 项固定入口 + 用户在「设置 → 自定义菜单」里勾的项。
     *
     * <p>为什么这么改：原来一打开就是二十多张卡片，常用的那五六项被淹在中间，
     * 每次都要滚。现在固定项只有「打开控制后台 / 赞赏作者 / 设置」，
     * 其余由用户自己挑（默认勾上「关于 / 新手引导」，和改造前一致）。
     *
     * <p>固定三项刻意不可配置：前两个是最常用的动作，第三个是唯一能进到
     * 完整列表的入口，任何一个能删掉都会让用户把自己锁在外面。
     */
    static void show(final android.app.Activity act, final Ui ui, final Host host) {
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        // 拖拽条：整条可点，点一下关闭
        FrameLayout handleWrap = new FrameLayout(act);
        handleWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(44)));
        View handle = new View(act);
        handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 2));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(4));
        hlp.gravity = Gravity.CENTER;
        handleWrap.addView(handle, hlp);
        handleWrap.setOnClickListener(v -> dialog.dismiss());
        Ui.enableSwipeToDismiss(dialog, root, handleWrap);
        root.addView(handleWrap);

        TextView title = ui.text("菜单", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        title.setPadding(ui.dp(4), 0, 0, ui.dp(4));
        root.addView(title);

        TextView sub = ui.text("网关 " + Prefs.browserHost(act) + ":"
                        + GatewayService.gatewayPort(act) + " · 网页 "
                        + GatewayService.webPort(act),
                12.5f, M3.ON_SURFACE_VARIANT, false);
        sub.setPadding(ui.dp(4), 0, 0, ui.dp(12));
        root.addView(sub);

        ScrollView scroll = new ScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 固定三项 ----
        list.addView(menuCard(act, ui, R.drawable.ic_monitor_cog, "打开控制后台",
                MenuAllSheet.desc(MenuAllSheet.KEY_CONSOLE),
                () -> {
                    dialog.dismiss();
                    host.onMenuAction(0, 1, "打开控制后台");
                }));

        list.addView(menuCard(act, ui, R.drawable.ic_hand_heart, "赞赏作者",
                MenuAllSheet.desc(MenuAllSheet.KEY_DONATE),
                () -> {
                    dialog.dismiss();
                    host.onMenuAction(0, 0, "赞赏作者");
                }));

        list.addView(menuCard(act, ui, R.drawable.ic_settings, "设置",
                MenuAllSheet.desc(MenuAllSheet.KEY_SETTINGS),
                () -> {
                    dialog.dismiss();
                    MenuAllSheet.show(act, ui, host);
                }));

        // 固定第 4 项：后台保活中心。和上面三项一样不可自定义去掉 ——
        // 网关被杀是最高频的问题，这一页必须在随手够得到的地方。
        list.addView(menuCard(act, ui, R.drawable.ic_aperture, "后台保活中心",
                MenuAllSheet.desc("kacenter"),
                () -> {
                    dialog.dismiss();
                    KeepAliveCenter.show(act, ui, host);
                }));

        // ---- 用户勾的额外项（按勾选顺序） ----
        for (final MenuAllSheet.Item it : MenuAllSheet.menuExtras(act)) {
            Runnable run = () -> MenuAllSheet.perform(act, ui, host, dialog, it);
            if (it.hasSwitch) {
                Toggle sw = ui.toggle(false);
                // 按 key 读取对应状态，不再统一读 hideFromRecents
                sw.setChecked(switchState(act, it.key));
                sw.setOnClickListener(v -> {
                    // 开关点击直接执行对应动作，不走 group/index 分发
                    handleSwitch(act, ui, host, dialog, it, sw);
                });
                list.addView(menuCard(act, ui, it.icon, it.title,
                        MenuAllSheet.desc(it.key), run, sw));
            } else {
                list.addView(menuCard(act, ui, it.icon, it.title,
                        MenuAllSheet.desc(it.key), run));
            }
        }

        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            // 和 MenuAllSheet 一致：窗口铺到系统栏区域，否则弹层背景到导航条上沿
            // 就断了，露出后面被压暗的页面，看着「下灰上白」两截。
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            // 系统会在透明系统栏底下垫对比度遮罩，白底上显成黑边 —— 关掉。
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            int screenH = Ui.windowHeightPx(act);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, (int) (screenH * 0.88f));
        }
        Ui.setupImmersiveDialog(dialog, ui);
        dialog.show();
        // 系统栏图标跟着弹层底色翻黑白由 Dialog 自己的 Window 处理；
        // 底部用真实 WindowInsets 留白（顶部保持 12dp）。
        Ui.installDialogBottomInset(root, ui, 16, 12, 16);
        // 0.88 屏高的窗口默认只到导航条上沿（还会留一条灰条）。按真实 bottom inset
        // 加高窗口，让弹层背景真的铺到屏幕最底边。
        final int baseH = (int) (Ui.windowHeightPx(act) * 0.88f);
        root.post(() -> {
            try {
                android.view.WindowInsets ins = root.getRootWindowInsets();
                int b = ins == null ? 0 : Ui.systemBarInsets(ins)[3];
                Window ww = dialog.getWindow();
                if (ww != null && b > 0) {
                    ww.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, baseH + b);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /** 菜单里一张可点的卡片：图标底块 + 标题 + 说明，带描边和涟漪。 */
    static View menuCard(android.app.Activity act, Ui ui, int iconRes, String title, String sub, Runnable action) {
        return menuCard(act, ui, iconRes, title, sub, action, null);
    }

    /** 按 key 读取开关当前状态。 */
    private static boolean switchState(android.app.Activity act, String key) {
        switch (key) {
            case "lan": return Prefs.lan(act);
            case "haptic": return Prefs.hapticOn(act);
            case "webbrowser": return Prefs.backendInBrowser(act);
            case "hiderecent": return Prefs.hideFromRecents(act);
            case "dashboard": return Prefs.dashboardActive(act);
            default: return false;
        }
    }

    /** 开关点击：按 key 执行对应动作，不走 group/index 分发。 */
    private static void handleSwitch(android.app.Activity act, Ui ui,
                                     MenuSheet.Host host, Dialog dialog,
                                     MenuAllSheet.Item it, Toggle sw) {
        String key = it.key;
        if ("lan".equals(key)) {
            boolean now = !Prefs.lan(act);
            LanSync.set(act, now);
            try { SkillMcp.sync(act); } catch (Throwable ignored) {}
            sw.setChecked(now);
            android.widget.Toast.makeText(act,
                    now ? "已开启局域网共享，正在重启网关生效"
                            : "已关闭局域网共享，正在重启网关生效",
                    android.widget.Toast.LENGTH_SHORT).show();
            act.getWindow().getDecorView().postDelayed(
                    () -> GatewayService.restart(act), 900);
            return;
        }
        if ("haptic".equals(key)) {
            boolean now = !Prefs.hapticOn(act);
            Prefs.setHapticOn(act, now);
            sw.setChecked(now);
            if (now) { Motion.haptic(sw); }
            return;
        }
        if ("webbrowser".equals(key)) {
            boolean now = !Prefs.backendInBrowser(act);
            Prefs.setBackendInBrowser(act, now);
            sw.setChecked(now);
            android.widget.Toast.makeText(act, now
                            ? "已开启：控制后台改用系统浏览器打开"
                            : "已关闭：控制后台在 App 内打开",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if ("hiderecent".equals(key)) {
            boolean now = !Prefs.hideFromRecents(act);
            Prefs.setHideFromRecents(act, now);
            NativeHome.applyHideFromRecents(act, now);
            sw.setChecked(now);
            return;
        }
        if ("dashboard".equals(key)) {
            if (Prefs.dashboardActive(act)) {
                sw.setChecked(false);
                Prefs.setDashboardMode(act, false);
                android.widget.Toast.makeText(act, "正在关闭看板模式，返回本机模式…",
                        android.widget.Toast.LENGTH_SHORT).show();
                dialog.dismiss();
                AppRestart.restart(act);
            } else {
                sw.setChecked(false);
                dialog.dismiss();
                DashboardSheet.show(act, ui, host);
            }
            return;
        }
        // 未知开关：回退到旧分发
        dialog.dismiss();
        host.onMenuAction(it.group, it.index, it.actionTitle);
    }

    /** 菜单行；trailing 非空时放在最右侧（如「隐藏最近任务」的开关）。 */
    static View menuCard(android.app.Activity act, Ui ui, int iconRes, String title, String sub, Runnable action, View trailing) {
        LinearLayout row = ui.row();
        // 卡片：近白底 + 22dp 圆角 + 不描边（浅色主题），靠明度和阴影分层
        GradientDrawable cardBg = ui.card(22);
        ui.clickable(row, cardBg);
        if (ui.style.elevationDp > 0) {
            row.setElevation(ui.dp(ui.style.elevationDp));
        } else {
            row.setElevation(ui.dp(1));
        }
        row.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = ui.dp(8);
        row.setLayoutParams(rlp);

        // 图标：柔和马卡龙渐变圆底 + 同色相单色符号（按功能语义分配色相）
        View iconBox = Pastel.iconBox(act, ui, iconRes, Pastel.hueFor(title), 40, 20);
        row.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));

        LinearLayout texts = ui.column();
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(12);
        row.addView(texts, tlp);

        TextView t = ui.text(title, Ui.SP_TITLE, M3.ON_SURFACE, true);
        t.setSingleLine(true);
        texts.addView(t);

        TextView st = ui.text(sub, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        st.setLineSpacing(ui.dp(1.5f), 1f);
        st.setLayoutParams(ui.matchWrap(3));
        texts.addView(st);

        if (trailing != null) {
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trlp.leftMargin = ui.dp(8);
            trlp.gravity = Gravity.CENTER_VERTICAL;
            row.addView(trailing, trlp);
        }

        row.setOnClickListener(v -> action.run());
        return row;
    }


}
