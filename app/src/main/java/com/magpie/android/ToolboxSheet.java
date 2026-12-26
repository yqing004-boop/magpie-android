package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 工具箱：列出 magpie 网页侧边栏「插件」分组里的页面（GET /api/plugin-pages），
 * 点一下跳到对应的插件页面（走 {@link NativeHome#openWebViewFor(String)}，
 * App 内 WebView 自动落到 ?view=<key>，或按设置交给浏览器）。
 */
final class ToolboxSheet {

    private static final class Item {
        String key = "";
        String name = "";
        String spec = "";
        String title = "";
        String icon = "";
        boolean service;
    }

    private ToolboxSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        final Dialog dlg = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        GradientDrawable bg = ui.round(ui.pageBg(), 26f);
        root.setBackground(bg);
        int pad = ui.dp(16);
        root.setPadding(pad, ui.dp(14), pad, ui.dp(20));

        // 顶部标题栏
        LinearLayout bar = ui.row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout backHit = ui.row();
        backHit.setGravity(Gravity.CENTER);
        backHit.setPadding(ui.dp(4), ui.dp(6), ui.dp(12), ui.dp(6));
        backHit.setClickable(true);
        ImageView back = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE, 20);
        back.setRotation(180f);
        backHit.addView(back, new LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)));
        backHit.setOnClickListener(v -> dlg.dismiss());
        bar.addView(backHit);

        TextView title = ui.text("工具箱", Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = ui.dp(4);
        bar.addView(title, tlp);

        TextView refresh = ui.text("刷新", Ui.SP_BODY, M3.PRIMARY, true);
        refresh.setPadding(ui.dp(10), ui.dp(6), ui.dp(6), ui.dp(6));
        refresh.setClickable(true);
        bar.addView(refresh);
        root.addView(bar);

        TextView desc = ui.text("magpie 侧边栏「插件」分组里的工具页面，点击直接打开。",
                Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        desc.setLayoutParams(ui.matchWrap(2));
        root.addView(desc);

        final LinearLayout list = ui.column();
        list.setLayoutParams(ui.matchWrap(12));

        final ScrollView sc = new ScrollView(act);
        sc.setVerticalScrollBarEnabled(false);
        sc.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final int maxH = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.72f);
        sc.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    boolean capped;

                    @Override
                    public void onGlobalLayout() {
                        if (capped) {
                            return;
                        }
                        if (sc.getHeight() > maxH) {
                            capped = true;
                            ViewGroup.LayoutParams lp = sc.getLayoutParams();
                            lp.height = maxH;
                            sc.setLayoutParams(lp);
                        }
                    }
                });

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable[] loader = new Runnable[1];
        loader[0] = () -> {
            list.removeAllViews();
            TextView loading = ui.text("正在读取插件页面…", Ui.SP_BODY,
                    M3.ON_SURFACE_VARIANT, false);
            loading.setPadding(ui.dp(4), ui.dp(20), ui.dp(4), ui.dp(20));
            list.addView(loading);

            new Thread(() -> {
                List<Item> items = new ArrayList<>();
                String err = null;
                try {
                    MagpieApi.Result r = MagpieApi.get(act, "/api/plugin-pages",
                            MagpieApi.CONNECT_MS, MagpieApi.READ_MS);
                    JSONArray arr = r != null && r.ok() ? r.array() : null;
                    if (arr == null) {
                        err = r == null ? "读取失败" : r.why();
                    } else {
                        String lang = Locale.getDefault().getLanguage();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject e = arr.optJSONObject(i);
                            if (e == null) {
                                continue;
                            }
                            // 与网页侧边栏「插件」分组一致：替换内置页的插件不在「插件」组里重复列出
                            if (!e.optString("replaces", "").isEmpty()) {
                                continue;
                            }
                            Item it = new Item();
                            it.key = e.optString("key", "");
                            it.name = e.optString("name", "");
                            it.spec = e.optString("spec", "");
                            it.icon = e.optString("icon", "");
                            it.service = e.optString("service", "").length() > 0;
                            String fallbackTitle = e.optString("title", it.name);
                            JSONObject titles = e.optJSONObject("titles");
                            String localized = "";
                            if (titles != null) {
                                localized = titles.optString(lang, "");
                                if (localized.isEmpty()) {
                                    localized = titles.optString("zh", "");
                                }
                                if (localized.isEmpty()) {
                                    localized = titles.optString("en", "");
                                }
                            }
                            it.title = !localized.isEmpty() ? localized
                                    : (fallbackTitle.isEmpty() ? it.name : fallbackTitle);
                            if (!it.key.isEmpty()) {
                                items.add(it);
                            }
                        }
                    }
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final List<Item> fItems = items;
                final String fErr = err;
                h.post(() -> {
                    if (!dlg.isShowing()) {
                        return;
                    }
                    list.removeAllViews();
                    if (fErr != null) {
                        addEmpty(act, ui, list, "暂时读不到插件页面",
                                fErr, "重试", v -> loader[0].run());
                        return;
                    }
                    if (fItems.isEmpty()) {
                        addEmpty(act, ui, list, "还没有侧边栏插件页面",
                                "安装带「页面」能力的 magpie 插件（比如模型指纹检测）并启用后，就会出现在这里。",
                                "去插件页看看", v -> {
                                    dlg.dismiss();
                                    openWebPage(act, "plugins");
                                });
                        return;
                    }

                    LinearLayout card = ui.column();
                    card.setBackground(ui.card(18));
                    for (int i = 0; i < fItems.size(); i++) {
                        if (i > 0) {
                            View div = new View(act);
                            div.setBackgroundColor(ui.col(M3.OUTLINE_VARIANT));
                            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
                            dlp.leftMargin = ui.dp(68);
                            card.addView(div, dlp);
                        }
                        final Item item = fItems.get(i);
                        card.addView(buildRow(act, ui, item, () -> {
                            dlg.dismiss();
                            openWebPage(act, item.key);
                        }));
                    }
                    list.addView(card, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));

                    TextView foot = ui.text("共 " + fItems.size()
                                    + " 个侧边栏插件 · 点条目进入对应页面",
                            Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
                    foot.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), 0);
                    list.addView(foot);
                });
            }, "toolbox-load").start();
        };

        refresh.setOnClickListener(v -> loader[0].run());
        dlg.show();
        loader[0].run();
    }

    private static View buildRow(final Activity act, final Ui ui, final Item it,
                                 final Runnable onClick) {
        LinearLayout row = ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14));
        row.setClickable(true);
        row.setFocusable(true);
        Motion.press(row, 0.985f, false);
        row.setOnClickListener(v -> onClick.run());

        // 图标：优先尝试加载位图（png/webp/jpg），svg 或失败用统一图标兜底
        final ImageView icon = ui.icon(R.drawable.ic_package, M3.PRIMARY, 22);
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout iconBox = new LinearLayout(act);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 12f));
        iconBox.addView(icon, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(ui.dp(42), ui.dp(42));
        iblp.rightMargin = ui.dp(12);
        row.addView(iconBox, iblp);

        if (it.icon != null && !it.icon.isEmpty()
                && !it.icon.toLowerCase(Locale.US).contains(".svg")) {
            final String iconUrl = it.icon.startsWith("http")
                    ? it.icon : (MagpieApi.base(act) + it.icon);
            new Thread(() -> {
                Bitmap bmp = fetchBitmap(iconUrl);
                if (bmp != null) {
                    new Handler(Looper.getMainLooper()).post(() -> {
                        try {
                            icon.setImageBitmap(bmp);
                            icon.clearColorFilter();
                            icon.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
                        } catch (Throwable ignored) {
                        }
                    });
                }
            }, "toolbox-icon").start();
        }

        LinearLayout textCol = ui.column();
        TextView name = ui.text(it.title, Ui.SP_BODY_LG, M3.ON_SURFACE, true);
        textCol.addView(name);

        StringBuilder sub = new StringBuilder();
        sub.append(it.name.isEmpty() ? it.spec : it.name);
        if (it.service) {
            sub.append(" · 页面插件");
        }
        TextView subTv = ui.text(sub.toString(), Ui.SP_CAPTION,
                M3.ON_SURFACE_VARIANT, false);
        subTv.setSingleLine(true);
        subTv.setLayoutParams(ui.matchWrap(2));
        textCol.addView(subTv);
        row.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView chev = ui.icon(R.drawable.ic_chevron_right, M3.ON_SURFACE_VARIANT, 18);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ui.dp(18), ui.dp(18));
        clp.leftMargin = ui.dp(8);
        row.addView(chev, clp);
        return row;
    }

    private static void addEmpty(Activity act, Ui ui, LinearLayout into,
                                 String title, String body, String btnLabel,
                                 View.OnClickListener onBtn) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(ui.dp(20), ui.dp(24), ui.dp(20), ui.dp(20));
        box.setBackground(ui.card(18));

        TextView t = ui.text(title, Ui.SP_TITLE, M3.ON_SURFACE, true);
        box.addView(t);
        TextView b = ui.text(body, Ui.SP_BODY, M3.ON_SURFACE_VARIANT, false);
        b.setGravity(Gravity.CENTER);
        b.setLineSpacing(ui.dp(3), 1f);
        b.setLayoutParams(ui.matchWrap(8));
        box.addView(b);

        TextView btn = ui.text(btnLabel, Ui.SP_BODY_LG, M3.PRIMARY, true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(10));
        btn.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 14f));
        btn.setClickable(true);
        btn.setOnClickListener(onBtn);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = ui.dp(16);
        box.addView(btn, blp);

        into.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 打开 magpie 网页的某个 view：本机优先 App 内 WebView，看板/浏览器开关走系统浏览器。 */
    private static void openWebPage(Activity act, String viewKey) {
        try {
            if (act instanceof NativeHome) {
                ((NativeHome) act).openWebViewFor(viewKey);
                return;
            }
            if (Prefs.dashboardActive(act)) {
                String base = MagpieApi.base(act);
                String key = Prefs.dashboardKey(act);
                String u = (base.endsWith("/") ? base.substring(0, base.length() - 1) : base)
                        + "/?k=" + Uri.encode(key == null ? "" : key)
                        + "&view=" + Uri.encode(viewKey);
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
                return;
            }
            if (Prefs.backendInBrowser(act)) {
                act.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(MainActivity.withView(act, viewKey))));
                return;
            }
            Intent i = new Intent(act, MainActivity.class);
            i.putExtra(MainActivity.EXTRA_VIEW, viewKey);
            act.startActivity(i);
        } catch (Throwable t) {
            try {
                String u = MainActivity.withView(act, viewKey);
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Throwable ignored) {
            }
        }
    }

    private static Bitmap fetchBitmap(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            if (c.getResponseCode() == 200) {
                try (InputStream in = c.getInputStream()) {
                    return BitmapFactory.decodeStream(in);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        return null;
    }
}
