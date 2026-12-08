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

    /** 等待退出码期间探测 :jvm 进程存活的间隔 */
    private static final long PROCESS_PROBE_INTERVAL_MS = 2_000;

    /** :jvm 消失后的宽限：退出码 UDP 报文可能比进程退出晚到几十毫秒 */
    private static final long PROCESS_DEATH_GRACE_MS = 3_000;

    /** 拉起服务后迟迟看不到 :jvm 进程的上限：进程起不来或秒崩，不再干等 15 分钟 */
    private static final long JVM_APPEAR_TIMEOUT_MS = 30_000;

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

                // 等待退出码，同时探测 :jvm 进程存活。
                // 真机日志里 3 次出现「4 分钟静默超时」，latest_api_installer.log 停在
                // ==================== DLOPEN ====================
                // 之后无任何输出：既可能是 dlopen 阻塞，也可能是 :jvm 直接 native 崩溃。
                // 两者都表现为「收不到退出码」，但性质完全不同。这里按进程存活区分：
                // 进程消失且宽限内仍无退出码 -> 立即判定崩溃，把 15 分钟的静默等待变成秒级明确报错。
                waitExitOrDeath(server, activityManager, java, command, tag, diag, context);

                int exitCode = server.getExitCode();
                diag.line("processor exit=" + exitCode + " (raw=" + server.getRawMessage() + "), jre=" + java);
                return exitCode;
            }
        }
    }

    /**
     * 等退出码，同时按 2s 探测 :jvm 进程存活。
     *
     * 三种终止情形：
     * - 收到退出码：正常返回（ZL2 的 doneSignal 语义）；
     * - 总时长满 {@link #EXIT_TIMEOUT_MINUTES}：停服务后抛 IOException（ZL2 的 JVM_EXIT_TIMEOUT）；
     * - :jvm 曾经存在、随后消失且宽限内没有退出码 / 或 30s 内从未出现：
     *   判定为 JVM 进程崩溃，立即抛 IOException。这一条 ZL2 没有，但它是本次
     *   「4 分钟静默超时」唯一能给出确定结论的路径——进程还在说明 dlopen 阻塞，
     *   进程没了说明 native 崩溃，两者需要完全不同的修法。
     */
    private static void waitExitOrDeath(ProcessorExitServer server, ActivityManager activityManager,
                                        int java, List<String> command, String tag, Diag diag,
                                        Context context) throws Exception {
        long startNanos = System.nanoTime();
        long deadline = startNanos + TimeUnit.MINUTES.toNanos(EXIT_TIMEOUT_MINUTES);
        Integer jvmPid = null;

        while (true) {
            long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                diag.line("FATAL: processor JVM no exit code in " + EXIT_TIMEOUT_MINUTES + "min, jre=" + java
                        + ", jvmPid=" + jvmPid + ", cmd=" + new CommandBuilder().addAll(command));
                stopService(context);
                throw new IOException("Game processor JVM did not report exit code within "
                        + EXIT_TIMEOUT_MINUTES + " minutes（安装器无响应，详见 FCL/log/processor_summary.log）");
            }

            if (server.awaitExit(Math.min(PROCESS_PROBE_INTERVAL_MS, remainingMs), TimeUnit.MILLISECONDS)) {
                return;
            }

            Integer pid = findJvmPid(activityManager);
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

            if (pid != null) {
                if (jvmPid == null) {
                    jvmPid = pid;
                    diag.line(tag + ": :jvm started pid=" + pid + ", jre=" + java);
                } else if (!pid.equals(jvmPid)) {
                    diag.line(tag + ": :jvm pid changed " + jvmPid + " -> " + pid + "（上一轮未回报退出码）");
                    jvmPid = pid;
                }
                continue;
            }

            if (jvmPid != null) {
                // 进程曾出现、现在没了：先给 UDP 报文一个宽限，再确认一次
                if (server.awaitExit(PROCESS_DEATH_GRACE_MS, TimeUnit.MILLISECONDS)) return;
                diag.line("FATAL: :jvm(pid=" + jvmPid + ") 在回报退出码前消失，判定 native 崩溃, jre=" + java
                        + ", cmd=" + new CommandBuilder().addAll(command));
                stopService(context);
                throw new IOException("处理器 JVM 进程（:jvm）在回报退出码前消失，通常是 native 崩溃（jre=" + java
                        + "）。详见 FCL/log/processor_summary.log 与 latest_api_installer.log");
            }

            if (elapsedMs >= JVM_APPEAR_TIMEOUT_MS) {
                // 从未见到 :jvm：服务没起来（前台服务被系统拒绝、进程名未按 :jvm 声明等）
                diag.line("FATAL: :jvm never appeared in " + JVM_APPEAR_TIMEOUT_MS + "ms, jre=" + java
                        + ", cmd=" + new CommandBuilder().addAll(command));
                stopService(context);
                throw new IOException("处理器服务（:jvm）在 " + (JVM_APPEAR_TIMEOUT_MS / 1000)
                        + " 秒内没有起来，无法执行安装器；详见 FCL/log/processor_summary.log");
            }
        }
    }

    /** 取 :jvm 进程 pid；进程名按 ":jvm" 后缀匹配 */
    private static Integer findJvmPid(ActivityManager activityManager) {
        List<ActivityManager.RunningAppProcessInfo> all;
        try {
            all = activityManager.getRunningAppProcesses();
        } catch (Throwable e) {
            return null;
        }
        if (all == null) return null;
        for (ActivityManager.RunningAppProcessInfo info : all) {
            if (info.processName != null && info.processName.endsWith(":jvm")) {
                return info.pid;
            }
        }
        return null;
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
