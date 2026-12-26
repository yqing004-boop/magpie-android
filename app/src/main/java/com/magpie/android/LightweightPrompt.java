package com.magpie.android;

import android.app.Activity;
import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 轻量版（shell 包）首次启动时没有内核和 bun：弹窗询问是否下载。
 *
 * <p>点「下载」后走 {@link Updater} 下载内核并重启网关；内核起来后再让内核
 * 准备 bun 运行时（{@code /api/plugins/check}）。
 */
final class LightweightPrompt {

    private LightweightPrompt() {
    }

    static void maybeShow(final Activity act, final Ui ui) {
        if (Prefs.dashboardActive(act)) {
            return;
        }
        if (!GatewayService.needsKernelDownload(act)) {
            return;
        }
        PopDialogs.centerCard(act, ui, "缺少内核和二进制", null,
                "当前轻量版缺少内核和二进制，是否下载？", "下载",
                null, () -> startDownload(act, ui), "取消", null);
    }

    private static void startDownload(final Activity act, final Ui ui) {
        if (Updater.isRunning()) {
            android.widget.Toast.makeText(act, "已经有一个内核更新在跑",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final TextView[] statusRef = new TextView[1];
        final ProgressBar[] barRef = new ProgressBar[1];
        final Dialog prog = PopDialogs.centerCard(act, ui, "下载内核", null,
                null, null, new PopDialogs.Body() {
                    @Override
                    public void build(LinearLayout into) {
                        ProgressBar pb = new ProgressBar(act, null,
                                android.R.attr.progressBarStyleHorizontal);
                        pb.setMax(100);
                        Ui.tintProgressBar(pb, ui.col(M3.PRIMARY));
                        pb.setProgress(0);
                        into.addView(pb, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(6)));
                        TextView st = ui.text("正在检查最新版本…", 12.5f,
                                M3.ON_SURFACE_VARIANT, false);
                        st.setLineSpacing(ui.dp(2), 1f);
                        st.setLayoutParams(ui.matchWrap(10));
                        into.addView(st);
                        statusRef[0] = st;
                        barRef[0] = pb;
                    }
                }, null, null, null);
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String err = null;
            String version = "";
            try {
                Updater.Release rel = Updater.latest(act);
                version = rel.version;
                final String vv = version;
                h.post(() -> {
                    if (statusRef[0] != null) {
                        statusRef[0].setText("正在下载内核 v" + vv + "…");
                    }
                });
                Updater.install(act, rel, new Updater.Step() {
                    @Override
                    public void status(String text) {
                        h.post(() -> {
                            if (statusRef[0] != null) {
                                statusRef[0].setText(text);
                            }
                        });
                    }

                    @Override
                    public void progress(long done, long total) {
                        if (total <= 0) {
                            return;
                        }
                        final int p = (int) Math.min(100, done * 100 / total);
                        h.post(() -> {
                            if (barRef[0] != null) {
                                barRef[0].setProgress(p);
                            }
                        });
                    }
                });
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final String e = err;
            h.post(() -> {
                if (act.isFinishing() || act.isDestroyed()) {
                    return;
                }
                try {
                    prog.dismiss();
                } catch (Throwable ignored) {
                }
                if (e != null) {
                    PopDialogs.centerCard(act, ui, "下载失败", null,
                            "内核下载失败：" + e, "知道了", null, null);
                } else {
                    android.widget.Toast.makeText(act, "内核已下载，正在重启网关…",
                            android.widget.Toast.LENGTH_SHORT).show();
                    try {
                        GatewayService.restart(act);
                    } catch (Throwable ignored) {
                    }
                    prepareBunAsync(act);
                }
            });
        }, "lightweight-kernel-download").start();
    }

    /** 内核起来后让内核准备 bun 运行时（尽力而为）。 */
    private static void prepareBunAsync(final Activity act) {
        new Thread(() -> {
            try {
                for (int i = 0; i < 30; i++) {
                    Thread.sleep(1000);
                    MagpieApi.Result r = MagpieApi.get(act, "/api/state?last=1", 2000, 3000);
                    if (r != null && r.ok()) {
                        MagpieApi.post(act, "/api/plugins/check", "{}", MagpieApi.READ_SLOW_MS);
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "lightweight-bun-prepare").start();
    }
}
