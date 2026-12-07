/*
 * Verse Launcher
 * Licensed under the GNU General Public License v3.0
 */

package org.libsdl.app;

import android.util.Log;

import java.lang.reflect.Method;

/**
 * IME 诊断日志：同一条消息既写 logcat，也落盘到启动器日志。
 *
 * 文本输入链路横跨 native(SDL) → Java(SDLActivity / SdlImeController /
 * SDLInputConnection) → 系统 IME 服务。反馈里的「键盘弹出来了但打不了字」
 * 需要判断断在哪一段，而原先这些节点全部走 Log.i，只进 logcat，用户取不到，
 * 等于无法取证。
 *
 * FclCore 不能反向依赖 VerseApp 模块，而落盘实现
 * com.verse.explorer.app.ui.VerseLogger 在 VerseApp 里，因此这里用反射转交；
 * proguard-rules.pro 里有 -keep class com.verse.explorer.** { *; }，反射目标
 * 不会被裁剪或改名。反射失败时自动退化为仅 logcat，绝不影响输入链路本身。
 */
final class SdlImeLog {
    private static final String TAG = "SdlImeLog";
    private static final String LOGGER_CLASS = "com.verse.explorer.app.ui.VerseLogger";

    private static Object logger;
    private static Method infoMethod;
    private static Method warnMethod;
    private static boolean resolved;
    private static volatile boolean unavailable;

    private SdlImeLog() {
    }

    static void i(String tag, String msg) {
        Log.i(tag, msg);
        emit(false, tag, msg);
    }

    static void w(String tag, String msg) {
        Log.w(tag, msg);
        emit(true, tag, msg);
    }

    /** 逐字符/逐事件级别的诊断：只进 logcat，避免高频写盘拖慢输入 */
    static void d(String tag, String msg) {
        Log.d(tag, msg);
    }

    private static void emit(boolean warn, String tag, String msg) {
        if (unavailable) {
            return;
        }
        if (!resolved) {
            resolve();
        }
        Method method = warn ? warnMethod : infoMethod;
        if (method == null) {
            return;
        }
        try {
            method.invoke(logger, msg, tag);
        } catch (Throwable ignored) {
        }
    }

    private static synchronized void resolve() {
        if (resolved) {
            return;
        }
        try {
            Class<?> clazz = Class.forName(LOGGER_CLASS);
            logger = clazz.getField("INSTANCE").get(null);
            infoMethod = clazz.getMethod("info", String.class, String.class);
            warnMethod = clazz.getMethod("warn", String.class, String.class);
        } catch (Throwable t) {
            unavailable = true;
            Log.w(TAG, "verse logger bridge unavailable: " + t);
        } finally {
            resolved = true;
        }
    }
}
