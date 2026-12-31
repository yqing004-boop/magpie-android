package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 「导入插件」二级面板：通过 GitHub 链接导入 / 本地导入。
 *
 * <p>样式与 {@link MenuAllSheet#showSub} 一致（底部圆角面板），但两个选项带图标和说明，
 * 方便用户分清两条来源；两种来源都直接交给当前连接的 Magpie 安装（看板模式同样可用）。
 */
final class PluginImportSheet {

    private PluginImportSheet() {
    }

    static void show(final Activity act, final Ui ui) {
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            return;
        }
        final Dialog dialog = new Dialog(act, R.style.Theme_Magpie_Sheet);
        LinearLayout root = ui.column();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ui.pageBg());
        float r = ui.dp(28);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(ui.dp(20), ui.dp(10), ui.dp(20),
                ui.dp(16) + MainActivity.barHeightOf(act, "navigation_bar_height"));

        FrameLayout handleWrap = new FrameLayout(act);
        handleWrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(24)));
        View handle = new View(act);
        handle.setBackground(ui.round(ui.col(M3.OUTLINE_VARIANT), 2));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(4));
        hlp.gravity = Gravity.CENTER;
        handleWrap.addView(handle, hlp);
        handleWrap.setOnClickListener(v -> dialog.dismiss());
        root.addView(handleWrap);

        TextView title = ui.text(I18n.t("导入插件"), Ui.SP_SUBTITLE, M3.ON_SURFACE, true);
        title.setPadding(ui.dp(4), ui.dp(2), 0, ui.dp(8));
        root.addView(title);

        TextView note = ui.text(I18n.t("选择一种导入方式，安装由当前连接的 Magpie 完成；看板模式同样可用。"),
                Ui.SP_CAPTION, M3.ON_SURFACE_VARIANT, false);
        note.setLineSpacing(ui.dp(1), 1f);
        note.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(12));
        root.addView(note);

        root.addView(option(act, ui, R.drawable.ic_link,
                I18n.t("通过 GitHub 链接导入"),
                I18n.t("输入 GitHub 仓库地址，如 https://github.com/owner/repo 或 github:owner/repo"),
                v -> {
                    dialog.dismiss();
                    PluginTools.promptGithubImport(act, ui, null);
                }), ui.matchWrap(0));

        LinearLayout.LayoutParams second = ui.matchWrap(14);
        root.addView(option(act, ui, R.drawable.ic_folder,
                I18n.t("本地导入"),
                I18n.t("选择手机里的插件文件夹或 .zip，自动处理并交给 Magpie 安装"),
                v -> {
                    dialog.dismiss();
                    PluginTools.pickFolder(act);
                }), second);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setGravity(Gravity.BOTTOM);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
    }

    private static LinearLayout option(final Activity act, final Ui ui, int iconRes,
                                       String labelText, String descText,
                                       final View.OnClickListener click) {
        LinearLayout opt = ui.row();
        opt.setGravity(Gravity.CENTER_VERTICAL);
        opt.setPadding(ui.dp(16), ui.dp(16), ui.dp(12), ui.dp(16));
        opt.setBackground(ui.card(20));
        opt.setClickable(true);
        opt.setFocusable(true);
        ui.rippleForeground(opt, false);

        FrameLayout iconBox = new FrameLayout(act);
        iconBox.setBackground(ui.round(ui.col(M3.PRIMARY_CONTAINER), 16f));
        ImageView icon = ui.icon(iconRes, M3.PRIMARY, 26f);
        iconBox.addView(icon, new FrameLayout.LayoutParams(
                ui.dp(26), ui.dp(26), Gravity.CENTER));
        opt.addView(iconBox, new LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)));

        LinearLayout meta = ui.column();
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = ui.dp(14);
        opt.addView(meta, mlp);

        TextView title = ui.text(labelText, 16.5f, M3.ON_SURFACE, true);
        title.setSingleLine(false);
        meta.addView(title);

        TextView desc = ui.text(descText, 12.5f, M3.ON_SURFACE_VARIANT, false);
        desc.setLineSpacing(ui.dp(1), 1f);
        LinearLayout.LayoutParams dlp = ui.matchWrap(5);
        meta.addView(desc, dlp);

        ImageView chev = ui.icon(R.drawable.ic_chevron_right,
                M3.ON_SURFACE_VARIANT, 16f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
        clp.leftMargin = ui.dp(8);
        opt.addView(chev, clp);

        opt.setOnClickListener(click);
        return opt;
    }
}
