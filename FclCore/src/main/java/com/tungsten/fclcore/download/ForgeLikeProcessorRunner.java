/*
 * Verse Launcher
 * Licensed under the GNU General Public License v3.0
 */

package com.tungsten.fclcore.download;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;

import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.platform.CommandBuilder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Forge / NeoForge / OptiFine 处理器（installertools 等）的启动与退出码等待。
 *
 * 语义逐条对齐 ZL2 的 GameJVMRunner：
 *
 * - {@code waitForJvmExclusiveProcessesStopped}：先等互斥进程（:jvm / :game）退出，
 *   15s 宽限后强杀，再 5s 宽限仍不清场则以可见错误结束，而不是带着残留进程硬起。
 * - {@code startJvmServiceAndWaitExit}：**先起接收端再拉起服务**，
 *   服务启动最多 4 次（0.5s 起指数退避）。
 * - {@code JVM_EXIT_TIMEOUT = 15.minutes}：等待退出码的总时限；超时后停掉服务，
 *   让安装以可见错误结束而不是永久挂起。
 *
 * 与原先三份各自实现的差别：接收端改为同步 bind（ProcessorExitServer），
 * 不再经过主线程 Handler；退出码解析失败按 -1 处理（触发上层 JRE 回退）。
 */
public final class ForgeLikeProcessorRunner {

    /** 等待退出码的总时限，对齐 ZL2 的 JVM_EXIT_TIMEOUT */
    public static final long EXIT_TIMEOUT_MINUTES = 15;

    /** 互斥进程宽限：超过后强杀 */
    private static final long EXCLUSIVE_KILL_AFTER_MS = 15_000;

    /** 强杀后的宽限：仍不清场则失败 */
    private static final long EXCLUSIVE_KILL_GRACE_MS = 5_000;

    /** 前台服务启动最大尝试次数，对齐 ZL2 的 SERVICE_START_RETRY_MAX */
    private static final int SERVICE_START_RETRY_MAX = 4;

    /** 前台服务启动重试的退避基准，对齐 ZL2 的 SERVICE_START_RETRY_BASE_DELAY */
    private static final long SERVICE_START_RETRY_BASE_MS = 500;

    /** 互斥进程清场后的冷却，对齐 ZL2 的 POST_PROCESS_EXIT_COOLDOWN */
    private static final long POST_PROCESS_EXIT_COOLDOWN_MS = 1_000;

    public interface Diag {
        void line(String message);
    }

    private ForgeLikeProcessorRunner() {
    }

    /**
     * 执行一个处理器并返回其退出码。
     *
     * @return 处理器退出码（0 表示成功）
     * @throws IOException 等待退出码超时、或互斥进程无法清场
     */
    public static int run(Context context, List<String> command, int java, String tag, Diag diag) throws Exception {
        ActivityManager activityManager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        // 处理器可能被 AsyncTaskExecutor 并发调度（如 NeoForge 多个 MCP_DATA 任务），
        // 持锁串行执行（含等待退出码），复现 FCL 原版顺序执行语义。
        synchronized (ProcessService.getProcessorLock()) {
            waitForExclusiveProcesses(activityManager, tag, diag);

            int port = ProcessService.nextSocketPort();
            // 先起接收端（同步 bind 完成）再拉起服务：
            // JVM 秒退时退出码不会因 socket 尚未绑定而丢失（ZL2 同款顺序）
            try (ProcessorExitServer server = new ProcessorExitServer("127.0.0.1", port)) {
                startService(context, activityManager, command, java, port, tag, diag);

                if (!server.awaitExit(EXIT_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                    diag.line("FATAL: processor JVM no exit code in " + EXIT_TIMEOUT_MINUTES + "min, jre=" + java
                            + ", cmd=" + new CommandBuilder().addAll(command));
                    stopService(context);
                    throw new IOException("Game processor JVM did not report exit code within "
                            + EXIT_TIMEOUT_MINUTES + " minutes（安装器无响应，详见 FCL/log/processor_summary.log）");
                }

                int exitCode = server.getExitCode();
                diag.line("processor exit=" + exitCode + " (raw=" + server.getRawMessage() + "), jre=" + java);
                return exitCode;
            }
        }
    }

    /**
     * 等互斥进程退出；15s 后强杀，再 5s 仍不清场则失败。
     * 从未见过残留进程时立即放行（等价 ZL2 的 sawBlocking 短路）。
     */
    private static void waitForExclusiveProcesses(ActivityManager activityManager, String tag, Diag diag) throws IOException {
        long startNanos = System.nanoTime();
        boolean sawBlocking = false;
        boolean forceKilled = false;

        while (true) {
            List<ActivityManager.RunningAppProcessInfo> blocking = listBlockingProcesses(activityManager);
            if (blocking.isEmpty()) {
                if (!sawBlocking) return;
                sleepQuietly(POST_PROCESS_EXIT_COOLDOWN_MS);
                if (listBlockingProcesses(activityManager).isEmpty()) return;
                continue;
            }

            sawBlocking = true;
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

            if (elapsedMs >= EXCLUSIVE_KILL_AFTER_MS + EXCLUSIVE_KILL_GRACE_MS) {
                throw new IOException("Timed out waiting for exclusive processes to stop: " + describe(blocking));
            } else if (elapsedMs >= EXCLUSIVE_KILL_AFTER_MS) {
                if (!forceKilled) {
                    forceKilled = true;
                    diag.line("WARN: force stopping blocking processes " + describe(blocking));
                }
                for (ActivityManager.RunningAppProcessInfo info : blocking) {
                    try {
                        Process.killProcess(info.pid);
                    } catch (Throwable ignored) {
                    }
                }
            }
            sleepQuietly(100);
        }
    }

    private static List<ActivityManager.RunningAppProcessInfo> listBlockingProcesses(ActivityManager activityManager) {
        List<ActivityManager.RunningAppProcessInfo> blocking = new ArrayList<>();
        List<ActivityManager.RunningAppProcessInfo> all;
        try {
            all = activityManager.getRunningAppProcesses();
        } catch (Throwable e) {
            return blocking;
        }
        if (all == null) return blocking;
        int self = Process.myPid();
        for (ActivityManager.RunningAppProcessInfo info : all) {
            if (info.pid != self) blocking.add(info);
        }
        return blocking;
    }

    private static String describe(List<ActivityManager.RunningAppProcessInfo> processes) {
        StringBuilder sb = new StringBuilder();
        for (ActivityManager.RunningAppProcessInfo info : processes) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(info.processName).append('(').append(info.pid).append(')');
        }
        return sb.toString();
    }

    /** 拉起处理器服务；失败按 ZL2 的 0.5s 指数退避重试，最终清场后抛出 */
    private static void startService(Context context, ActivityManager activityManager, List<String> command,
                                    int java, int port, String tag, Diag diag) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= SERVICE_START_RETRY_MAX; attempt++) {
            try {
                Intent service = new Intent(context, ProcessService.class);
                Bundle bundle = new Bundle();
                bundle.putStringArray("command", command.toArray(new String[0]));
                bundle.putInt("java", java);
                bundle.putInt("port", port);
                service.putExtras(bundle);
                context.startForegroundService(service);
                return;
            } catch (Exception e) {
                last = e;
                diag.line("WARN: start ProcessService failed (attempt " + attempt + "/"
                        + SERVICE_START_RETRY_MAX + "): " + e.getClass().getSimpleName() + ": " + e.getMessage());
                if (attempt == SERVICE_START_RETRY_MAX) break;
                sleepQuietly(SERVICE_START_RETRY_BASE_MS << (attempt - 1));
            }
        }
        for (ActivityManager.RunningAppProcessInfo info : listBlockingProcesses(activityManager)) {
            try {
                Process.killProcess(info.pid);
            } catch (Throwable ignored) {
            }
        }
        Logging.LOG.log(Level.WARNING, tag + " failed to start processor service", last);
        throw last != null ? last : new IOException("Failed to start processor service");
    }

    private static void stopService(Context context) {
        try {
            context.stopService(new Intent(context, ProcessService.class));
        } catch (Throwable ignored) {
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
