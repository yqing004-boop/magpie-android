package com.magpie.android;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.util.LinkedList;
import java.util.Queue;

/**
 * 首启弹窗串行队列：一次只展示一个，等上一个关闭后再弹下一个。
 *
 * <p>之前 NativeHome 在 1-6 秒内分别调度多个弹窗，Dialog 不会 pause Activity，
 * resumed 检查不能阻止后续弹窗盖上来。用户按返回只会关掉最上层，下面可能还有旧弹窗。
 *
 * <p>串行判断：Android 弹窗在前台时，Activity 的 DecorView 会失去窗口焦点
 * （hasWindowFocus()==false），所以下一个任务发现窗口没焦点就等一会儿，
 * 直到弹窗关闭（窗口重新获得焦点）再执行。
 */
final class LaunchQueue {

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final Queue<Task> QUEUE = new LinkedList<>();
    private static boolean showing;

    private LaunchQueue() {}

    private static final class Task {
        final Activity act;
        final Runnable action;
        final long delayMs;
        Task(Activity act, Runnable action, long delayMs) {
            this.act = act;
            this.action = action;
            this.delayMs = delayMs;
        }
    }

    /** 入队一个启动任务：等前面的弹窗关闭后再执行。 */
    static void enqueue(Activity act, Runnable action, long delayMs) {
        QUEUE.offer(new Task(act, action, delayMs));
        if (!showing) {
            scheduleNext();
        }
    }

    private static void scheduleNext() {
        if (QUEUE.isEmpty()) {
            showing = false;
            return;
        }
        showing = true;
        final Task t = QUEUE.peek();
        H.postDelayed(new Runnable() {
            int waited = 0;

            @Override
            public void run() {
                if (t.act.isFinishing() || t.act.isDestroyed()) {
                    QUEUE.poll();
                    scheduleNext();
                    return;
                }
                // 有弹窗在前台（Activity 窗口失去焦点）→ 等它关闭再跑下一个
                boolean focused = t.act.getWindow() != null
                        && t.act.getWindow().getDecorView().hasWindowFocus();
                if (!focused && waited < 20000) {
                    waited += 400;
                    H.postDelayed(this, 400);
                    return;
                }
                try {
                    t.action.run();
                } catch (Throwable ignored) {
                }
                QUEUE.poll();
                scheduleNext();
            }
        }, t.delayMs);
    }

    /** 清空队列（Activity 销毁时调用）。 */
    static void clear() {
        QUEUE.clear();
        showing = false;
        H.removeCallbacksAndMessages(null);
    }
}
