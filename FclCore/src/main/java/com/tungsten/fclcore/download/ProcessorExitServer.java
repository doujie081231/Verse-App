/*
 * Verse Launcher
 * Licensed under the GNU General Public License v3.0
 */

package com.tungsten.fclcore.download;

import com.tungsten.fclcore.util.Logging;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * 处理器退出码接收端，语义对齐 ZL2 的 JVMSocketServer。
 *
 * 与 FCL 原版 {@link com.tungsten.fclcore.util.SocketServer} 的两处关键差异：
 *
 * 1) **同步 bind**。原版把 bind 和 start 都 post 到主线程（Schedulers.androidUIThread），
 *    调用方紧接着就拉起 :jvm 服务并阻塞等待退出码。主线程一旦忙于安装界面重组/日志刷新，
 *    bind 会延后；处理器 JVM 秒退（classpath 缺依赖、JVM 参数不支持、aarch64 崩溃）时
 *    退出码报文早于 bind 到达，直接丢弃。
 * 2) **先起接收端，再拉起服务**。ZL2 在 startJvmServiceAndWaitExit 里显式注明：
 *    「先起接收端再拉起服务 —— JVM 秒退时退出码不会因 socket 尚未绑定而丢失」。
 *    本类在构造时即完成 bind 并启动接收线程，构造返回后端口一定已在监听。
 *
 * 另外原版 start() 在 socket 为 null 时静默 return，调用方无从得知接收端没起来，
 * 只能等满超时；本类构造失败直接抛 IOException，让调用方立刻失败并留下诊断。
 */
public final class ProcessorExitServer implements Closeable {

    private static final String TAG = "ProcessorExitServer";

    private final DatagramSocket socket;
    private final Thread receiver;
    private final CountDownLatch latch = new CountDownLatch(1);

    private volatile String message;
    private volatile boolean closed;

    public ProcessorExitServer(String ip, int port) throws IOException {
        // 同步 bind：构造返回即意味着端口已在监听
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(true);
        try {
            s.bind(new InetSocketAddress(InetAddress.getByName(ip), port));
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
        this.socket = s;
        this.receiver = new Thread(this::receiveLoop, TAG + "-" + port);
        this.receiver.setDaemon(true);
        this.receiver.start();
        Logging.LOG.log(Level.INFO, TAG + " listening on " + ip + ":" + port);
    }

    private void receiveLoop() {
        byte[] buffer = new byte[1024];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        while (!closed) {
            try {
                socket.receive(packet);
                String msg = new String(packet.getData(), packet.getOffset(), packet.getLength());
                message = msg;
                Logging.LOG.log(Level.INFO, TAG + " received exit code: " + msg);
                latch.countDown();
                return;
            } catch (SocketException e) {
                // close() 打断 receive 的正常路径
                if (closed) return;
                Logging.LOG.log(Level.WARNING, TAG + " receive failed: " + e.getMessage());
            } catch (IOException e) {
                if (closed) return;
                Logging.LOG.log(Level.WARNING, TAG + " receive failed: " + e.getMessage());
            }
        }
    }

    /**
     * 等待处理器回报退出码。
     *
     * @return true 表示收到退出码；false 表示超时
     */
    public boolean awaitExit(long timeout, TimeUnit unit) throws InterruptedException {
        return latch.await(timeout, unit);
    }

    /** 退出码；报文非法或未收到时返回 -1（按失败处理，触发 JRE 回退） */
    public int getExitCode() {
        String msg = message;
        if (msg == null) return -1;
        try {
            return Integer.parseInt(msg.trim());
        } catch (NumberFormatException e) {
            Logging.LOG.log(Level.WARNING, TAG + " malformed exit code: " + msg);
            return -1;
        }
    }

    public String getRawMessage() {
        return message;
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (RuntimeException ignored) {
        }
    }
}
