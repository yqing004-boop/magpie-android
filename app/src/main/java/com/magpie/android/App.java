package com.magpie.android;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;

/**
 * Holds an application context for the static helpers in {@link GatewayService}
 * (the log ring, the log file) that have no Activity to ask for one.
 *
 * <p>另外维持一个「本 App 当前有几个 Activity 在启动态」的计数：
 * {@link FreezeGuard} 靠它区分「真的退到后台」和「只是在 App 内部跳了个页面」。
 * 后者进程仍在前台，系统不会冻结，不能当后台计时。
 */
public class App extends Application {

    /** 本版「后台释放页面内存」的默认值（分钟）。 */
    public static final int SHELL_DEFAULT_WEBC_RELEASE = 5;

    /** 处于 started（可见）状态的 Activity 个数。 */
    private static int started;

    private static Context ctx;
    /** 上一次刷新系统界面时的语言代码（zh/en/ru/ko），换语言才需要重建通知与小组件。 */
    private static String surfacesLang;

    @Override
    public void onCreate() {
        super.onCreate();
        ctx = getApplicationContext();
        I18n.init(this);
        surfacesLang = I18n.langCode();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity a, Bundle b) {
            }

            @Override
            public void onActivityStarted(Activity a) {
                started++;
            }

            @Override
            public void onActivityResumed(Activity a) {
            }

            @Override
            public void onActivityPaused(Activity a) {
            }

            @Override
            public void onActivityStopped(Activity a) {
                started--;
            }

            @Override
            public void onActivitySaveInstanceState(Activity a, Bundle b) {
            }

            @Override
            public void onActivityDestroyed(Activity a) {
            }
        });
        // the Web UI's signing key is generated before anything else, so the
        // first process magpie starts already has one to carry
        Prefs.webKey(this);
        // 大数字的单位（英文 K/M/B 还是中文 万/亿）在这里读一次，
        // 之后全 App 的数字格式化都按它走
        NativeData.setUnitMode(Prefs.unitMode(this));
        // 币种是静态字段，进程重建会丢，启动时从偏好灌回去
        Prefs.applyCurrency(this);
        // 触感开关同样是静态字段
        Prefs.applyHaptic(this);
        // 本版把「后台释放页面内存」的默认改成 5 分钟，并对老用户强制覆盖一次
        // （只做一次，之后用户在设置里改的值照样保留）
        Prefs.migrateWebReleaseOnce(this, SHELL_DEFAULT_WEBC_RELEASE);
        // 设置里开过 MCP 技能服务的话，进程起来就把它拉起来（只监听 127.0.0.1）
        try {
            SkillMcp.sync(this);
        } catch (Throwable ignored) {
        }
        // 之前开启过 Shizuku 守护脚本且 Shizuku 仍可用：恢复守护
        AdbShellManager.init(this);
        try {
            ShizukuKeepAlive.resumeGuardAsync(this);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        // 只有后台服务在运行时不会有 Activity.attachBaseContext 来同步语言。
        I18n.refresh(this);
        if (!I18n.langCode().equals(surfacesLang)) {
            refreshLanguageSurfaces(this);
        }
    }

    /** 手选语言和系统切换共用；只刷新系统界面，不启动服务或重新发提醒。 */
    static void refreshLanguageSurfaces(Context context) {
        Context app = context.getApplicationContext();
        surfacesLang = I18n.langCode();
        // 一个系统组件不可用时，不能让其它组件也停在旧语言。
        try {
            GatewayService.refreshLanguage(app);
        } catch (RuntimeException ignored) {
        }
        try {
            FreezeGuard.refreshLanguage(app);
        } catch (RuntimeException ignored) {
        }
        try {
            SilentAudio.refreshLanguage(app);
        } catch (RuntimeException ignored) {
        }
        try {
            GatewayTileService.refreshLanguage();
        } catch (RuntimeException ignored) {
        }
        MagpieWidgetProvider.refresh(app);
    }

    /**
     * 当前有几个 Activity 在 started 态。
     *
     * <p>在某个 Activity 的 {@code onStop} 里调用时，它自己也还没被减掉 ——
     * 所以返回 1 意味着「只剩我要退了，整个 App 真的要离开了」。
     */
    static int startedActivities() {
        return started;
    }

    public static Context context() {
        return ctx;
    }
}
