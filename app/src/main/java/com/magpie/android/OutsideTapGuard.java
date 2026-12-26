package com.magpie.android;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * 原位展开面板的「点击别处 / 按返回键自动收回」守卫。
 *
 * <p>仅在面板展开期间通过动态代理临时包装 Window.Callback：
 * <ul>
 *   <li>手指落下（ACTION_DOWN）在筛选条 bar 和面板 panel 之外 → post 收起（不消费触摸，本次点击正常生效）；</li>
 *   <li>返回键（KEYCODE_BACK）→ 消费 DOWN/UP 并收起面板，不退出页面。</li>
 * </ul>
 * 收起或视图 detach 时立即恢复原始 Callback。
 */
final class OutsideTapGuard {

    private static final Map<Window, GuardState> ACTIVE = new HashMap<>();

    private static final class GuardState {
        final Window window;
        final Window.Callback original;
        final View bar;
        final View panel;
        final Runnable onOutside;

        GuardState(Window w, View bar, View panel, Runnable onOutside) {
            this.window = w;
            this.original = w.getCallback();
            this.bar = bar;
            this.panel = panel;
            this.onOutside = onOutside;
        }
    }

    private OutsideTapGuard() {
    }

    static synchronized void attach(Activity act, View bar, View panel, Runnable onOutside) {
        if (act == null || bar == null || panel == null || act.getWindow() == null) {
            return;
        }
        detach(act);
        final GuardState st = new GuardState(act.getWindow(), bar, panel, onOutside);
        ACTIVE.put(st.window, st);

        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                String name = method.getName();
                try {
                    if ("dispatchTouchEvent".equals(name) && args != null && args.length == 1
                            && args[0] instanceof MotionEvent) {
                        MotionEvent ev = (MotionEvent) args[0];
                        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                                && isOutside(st, ev.getRawX(), ev.getRawY())) {
                            st.panel.post(new Runnable() {
                                @Override public void run() {
                                    st.onOutside.run();
                                }
                            });
                        }
                    } else if ("dispatchKeyEvent".equals(name) && args != null && args.length == 1
                            && args[0] instanceof KeyEvent) {
                        KeyEvent ke = (KeyEvent) args[0];
                        if (ke.getKeyCode() == KeyEvent.KEYCODE_BACK
                                && st.panel.getVisibility() == View.VISIBLE) {
                            if (ke.getAction() == KeyEvent.ACTION_UP) {
                                st.onOutside.run();
                            }
                            return true;
                        }
                    }
                    return method.invoke(st.original, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause() == null ? e : e.getCause();
                }
            }
        };

        Window.Callback proxy = (Window.Callback) Proxy.newProxyInstance(
                Window.Callback.class.getClassLoader(),
                new Class<?>[]{Window.Callback.class}, handler);
        st.window.setCallback(proxy);

        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                synchronized (OutsideTapGuard.class) {
                    if (ACTIVE.get(st.window) == st) {
                        detachWindow(st.window);
                    }
                }
            }
        });
    }

    static synchronized void detach(Activity act) {
        if (act != null && act.getWindow() != null) {
            detachWindow(act.getWindow());
        }
    }

    private static void detachWindow(Window w) {
        GuardState st = ACTIVE.remove(w);
        if (st != null) {
            w.setCallback(st.original);
        }
    }

    private static boolean isOutside(GuardState st, float rawX, float rawY) {
        if (st.panel.getVisibility() != View.VISIBLE) {
            return false;
        }
        return !insideView(st.bar, rawX, rawY) && !insideView(st.panel, rawX, rawY);
    }

    private static boolean insideView(View v, float x, float y) {
        if (v == null || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return x >= loc[0] && x < loc[0] + v.getWidth()
                && y >= loc[1] && y < loc[1] + v.getHeight();
    }
}
