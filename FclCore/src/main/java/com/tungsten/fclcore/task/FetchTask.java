/*
 * Hello Minecraft! Launcher
 * Copyright (C) 2020  huangyuhui <huanghongxun2008@126.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tungsten.fclcore.task;

import static com.tungsten.fclcore.util.Lang.threadPool;

import com.tungsten.fclcore.event.Event;
import com.tungsten.fclcore.event.EventBus;
import com.tungsten.fclcore.util.CacheRepository;
import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.ToStringBuilder;
import com.tungsten.fclcore.util.io.IOUtils;
import com.tungsten.fclcore.util.io.NetworkUtils;
import com.tungsten.fclcore.util.io.ResponseCodeException;

import java.io.Closeable;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.stream.Collectors;

public abstract class FetchTask<T> extends Task<T> {
    /** 同一地址两次重试之间的退避（毫秒），对齐 ZL2 Fetcher.RETRY_BACKOFF_MILLIS 固定 200ms */
    protected static final long RETRY_BACKOFF_MILLIS = 200L;
    protected final List<URL> urls;
    protected final int retry;
    protected boolean caching;
    protected CacheRepository repository = CacheRepository.getInstance();

    /** 源不可达标记有效期，对齐 ZL2 Fetcher.UNREACHABLE_TTL_MILLIS = 300000ms */
    private static final long UNREACHABLE_TTL_MILLIS = 300_000L;

    /**
     * 记录连不通的源（protocol://host:port），避免每个文件都先吃一次连接超时。
     * 对齐 ZL2 Fetcher.unreachableSources：连接层失败（连不上/域名解析失败）重试同一源没有意义，
     * 标记后其他文件把该源排到最后（官方源兜底优先），过期后重新尝试。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> UNREACHABLE_SOURCES =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String originOf(String url) {
        try {
            URL parsed = new URL(url);
            return parsed.getProtocol() + "://" + parsed.getHost() + ":" + parsed.getPort();
        } catch (Exception e) {
            return url;
        }
    }

    private static boolean isUnreachableSource(String url) {
        String origin = originOf(url);
        Long markedAt = UNREACHABLE_SOURCES.get(origin);
        if (markedAt == null) return false;
        if (System.currentTimeMillis() - markedAt > UNREACHABLE_TTL_MILLIS) {
            UNREACHABLE_SOURCES.remove(origin);
            return false;
        }
        return true;
    }

    private static void markUnreachableSource(String url) {
        UNREACHABLE_SOURCES.put(originOf(url), System.currentTimeMillis());
    }

    /** 连接层失败（连不上、域名解析不了），重试同一源没有意义（对齐 ZL2 Fetcher.isUnreachable） */
    private static boolean isUnreachableFailure(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof java.net.ConnectException
                    || current instanceof java.net.UnknownHostException
                    || current instanceof java.net.NoRouteToHostException) {
                return true;
            }
            if (current instanceof java.net.SocketTimeoutException) {
                String msg = current.getMessage();
                if (msg != null && msg.toLowerCase(java.util.Locale.ROOT).contains("connect")) return true;
            }
            Throwable cause = current.getCause();
            if (cause == current) break;
            current = cause;
        }
        return false;
    }

    public FetchTask(List<URL> urls, int retry) {
        Objects.requireNonNull(urls);

        this.urls = urls.stream().filter(Objects::nonNull).collect(Collectors.toList());
        this.retry = retry;

        if (this.urls.isEmpty())
            throw new IllegalArgumentException("At least one URL is required");

        setExecutor(download());
    }

    public void setCaching(boolean caching) {
        this.caching = caching;
    }

    public void setCacheRepository(CacheRepository repository) {
        this.repository = repository;
    }

    protected void beforeDownload(URL url) throws IOException {}

    protected abstract void useCachedResult(Path cachedFile) throws IOException;

    protected abstract EnumCheckETag shouldCheckETag();

    /**
     * 不支持续传的子类（文本/图片抓取等）的一次性落盘上下文。
     * FileDownloadTask 改写 {@link #openSink} 走可续传的 Sink，不再经过这里。
     */
    protected Context getContext(URLConnection conn, boolean checkETag) throws IOException {
        throw new UnsupportedOperationException("This task does not provide a download context");
    }

    /** 该子类是否支持跨重试保留落盘文件做 Range 断点续传（对齐 ZL2 Fetcher） */
    protected boolean supportsResume() {
        return false;
    }

    /**
     * 打开落盘接收器（对齐 ZL2 Fetcher.FileSink）：支持续传时同一个 Sink 在重试间存活，
     * 由调用方在提交成功后置空；失败时按续传资格决定保留（重试续写）或丢弃（从头开始）。
     * 默认实现把一次性 Context 适配成 Sink，行为与改造前一致。
     */
    protected Sink openSink(URLConnection conn, boolean checkETag) throws IOException {
        final Context context = getContext(conn, checkETag);
        return new Sink() {
            private boolean done;

            @Override
            public void write(byte[] buffer, int offset, int len) throws IOException {
                context.write(buffer, offset, len);
            }

            @Override
            public void finish() throws IOException {
                done = true;
                context.withResult(true);
                context.close();
            }

            @Override
            public void discard() {
                if (done) return;
                done = true;
                try {
                    context.close();
                } catch (IOException e) {
                    Logging.LOG.log(Level.WARNING, "Failed to close download context", e);
                }
            }

            @Override
            public boolean isBroken() {
                return false;
            }
        };
    }

    /** 落盘接收器：写入临时文件，成功时校验并提交到目标路径 */
    protected interface Sink {
        void write(byte[] buffer, int offset, int len) throws IOException;

        /** 完整性校验并提交到目标文件；失败抛 IOException */
        void finish() throws IOException;

        /** 丢弃临时文件（幂等） */
        void discard();

        /** 写盘是否已损坏（磁盘错误等）：续传上下文作废，重试从零开始 */
        boolean isBroken();
    }

    private static void discardSinkQuietly(Sink sink) {
        if (sink == null) return;
        try {
            sink.discard();
        } catch (Exception e) {
            Logging.LOG.log(Level.WARNING, "Failed to discard download sink", e);
        }
    }

    /**
     * Range 续传资格上下文（对齐 ZL2 Fetcher.ResumeContext）：只有 200 OK + accept-ranges: bytes
     * + identity 编码 + 已知长度，且携带强 ETag 或 Last-Modified 的响应才具备续传资格；
     * 206 响应需逐字段校验长度、验证器与 Content-Range 的一致性（ZL2 canResume）。
     */
    protected static final class ResumeContext {
        private static final java.util.regex.Pattern CONTENT_RANGE_PATTERN =
                java.util.regex.Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

        private final URL url;
        private final long contentLength;
        private final String strongETag;
        private final String lastModified;
        /** 未压缩口径的已收字节，与 Content-Range 的起点语义对齐 */
        long count;

        private ResumeContext(URL url, long contentLength, String strongETag, String lastModified) {
            this.url = url;
            this.contentLength = contentLength;
            this.strongETag = strongETag;
            this.lastModified = lastModified;
        }

        static ResumeContext of(int code, URLConnection conn) {
            if (code != HttpURLConnection.HTTP_OK) return null;
            if (!"bytes".equalsIgnoreCase(headerOrEmpty(conn, "Accept-Ranges"))) return null;
            if (!isIdentityEncoding(conn)) return null;

            long contentLength = headerAsLong(conn, "Content-Length");
            if (contentLength < 0) return null;

            String eTag = headerOrEmpty(conn, "ETag").trim();
            String strongETag = (!eTag.isEmpty() && !eTag.startsWith("W/") && !eTag.startsWith("w/")) ? eTag : null;
            String lastModified = headerOrEmpty(conn, "Last-Modified");
            if (strongETag == null && lastModified.isEmpty()) return null;

            return new ResumeContext(conn.getURL(), contentLength, strongETag, lastModified);
        }

        String ifRange() {
            return strongETag != null ? strongETag : lastModified;
        }

        boolean hasPartial() {
            return count > 0 && count < contentLength;
        }

        boolean canResume(int code, URLConnection conn) {
            if (code != HttpURLConnection.HTTP_PARTIAL) return false;
            if (!isIdentityEncoding(conn)) return false;

            long bodyLength = headerAsLong(conn, "Content-Length");
            if (bodyLength < 0 || contentLength != bodyLength + count) return false;

            if (strongETag != null) {
                if (!strongETag.equals(headerOrEmpty(conn, "ETag"))) return false;
            } else {
                if (!url.equals(conn.getURL())) return false;
                if (!lastModified.equals(headerOrEmpty(conn, "Last-Modified"))) return false;
            }

            java.util.regex.Matcher match = CONTENT_RANGE_PATTERN.matcher(headerOrEmpty(conn, "Content-Range"));
            if (!match.find()) return false;
            long start, end, total;
            try {
                start = Long.parseLong(match.group(1));
                end = Long.parseLong(match.group(2));
                total = Long.parseLong(match.group(3));
            } catch (NumberFormatException e) {
                return false;
            }
            if (start != count || end < start || total != contentLength) return false;
            return end - start + 1 == bodyLength;
        }
    }

    private static String headerOrEmpty(URLConnection conn, String name) {
        String value = conn.getHeaderField(name);
        return value == null ? "" : value;
    }

    private static long headerAsLong(URLConnection conn, String name) {
        String value = conn.getHeaderField(name);
        if (value == null) return -1L;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static boolean isIdentityEncoding(URLConnection conn) {
        String encoding = conn.getHeaderField("Content-Encoding");
        if (encoding == null) return true;
        encoding = encoding.trim();
        return encoding.isEmpty() || "identity".equalsIgnoreCase(encoding);
    }

    @Override
    public void execute() throws Exception {
        Exception exception = null;
        URL failedURL = null;
        boolean checkETag;
        switch (shouldCheckETag()) {
            case CHECK_E_TAG: checkETag = true; break;
            case NOT_CHECK_E_TAG: checkETag = false; break;
            default: return;
        }

        int repeat = 0;
        // 已知连不通的源排到最后，避免每个文件都先等一次连接超时（对齐 ZL2 Fetcher.downloadFile）
        List<URL> candidates = new ArrayList<>(urls);
        candidates.sort(java.util.Comparator.comparingInt(u -> isUnreachableSource(u.toString()) ? 1 : 0));
        download: for (URL url : candidates) {
            // 单个候选源的跨尝试状态（对齐 ZL2 Fetcher.CandidateState）：
            // 落盘上下文与续传资格在重试间延续；写盘损坏/服务端不支持续传则丢弃重来。
            Sink sink = null;
            ResumeContext resume = null;
            long counted = 0;
            int retryLimit = retry;
            int retryTime = 0;

            try {
                while (retryTime < retryLimit) {
                    if (isCancelled()) {
                        break download;
                    }
                    retryTime++;

                    List<String> redirects = null;
                    boolean finishing = false;
                    boolean resumeRequested = supportsResume() && resume != null && resume.hasPartial();
                    try {
                        beforeDownload(url);

                        if (resumeRequested) {
                            updateProgress(resume.count, resume.contentLength);
                        } else {
                            updateProgress(0);
                        }

                        URLConnection conn = NetworkUtils.createConnection(url);
                        // 续传请求不复用 304 缓存校验（避免 If-None-Match 与 Range 冲突）
                        if (checkETag && !resumeRequested) repository.injectConnection(conn);
                        if (resumeRequested) {
                            // ZL2：仅在有分段时发送 Range 起点 + If-Range 强校验
                            conn.setRequestProperty("Range", "bytes=" + resume.count + "-");
                            conn.setRequestProperty("If-Range", resume.ifRange());
                        }

                        int responseCode = -1;
                        if (conn instanceof HttpURLConnection) {
                            redirects = new ArrayList<>();

                            conn = NetworkUtils.resolveConnection((HttpURLConnection) conn, redirects);
                            responseCode = ((HttpURLConnection) conn).getResponseCode();

                            if (responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                                // Handle cache
                                try {
                                    Path cache = repository.getCachedRemoteFile(conn);
                                    useCachedResult(cache);
                                    return;
                                } catch (IOException e) {
                                    Logging.LOG.log(Level.WARNING, "Unable to use cached file, redownload " + url, e);
                                    repository.removeRemoteEntry(conn);
                                    // Now we must reconnect the server since 304 may result in empty content,
                                    // if we want to redownload the file, we must reconnect the server without etag settings.
                                    discardSinkQuietly(sink);
                                    sink = null;
                                    resume = null;
                                    counted = 0;
                                    retryTime--;
                                    continue;
                                }
                            } else if (resumeRequested && responseCode == 416) {
                                // 已有分段不再可用：丢弃续传上下文从头下载，不消耗重试次数（ZL2 RESTART_FREE）
                                discardSinkQuietly(sink);
                                sink = null;
                                resume = null;
                                counted = 0;
                                retryLimit++;
                                continue;
                            } else if (responseCode / 100 == 4) {
                                throw new FileNotFoundException(url.toString());
                            } else if (responseCode / 100 != 2) {
                                throw new ResponseCodeException(url, responseCode);
                            }
                        }

                        long contentLength = headerAsLong(conn, "Content-Length");
                        if (contentLength < 0) contentLength = conn.getContentLength();
                        boolean identityEncoding = isIdentityEncoding(conn);

                        if (sink == null) {
                            // 首次尝试：新建落盘文件并记录续传资格
                            sink = openSink(conn, checkETag);
                            counted = 0;
                            resume = ResumeContext.of(responseCode, conn);
                        } else if (resumeRequested) {
                            if (resume.canResume(responseCode, conn)) {
                                Logging.LOG.log(Level.FINE, "Resuming " + url + " from " + resume.count);
                            } else {
                                // 服务端未按段续传（或换了内容）：丢弃已有内容从头开始，不消耗重试次数
                                discardSinkQuietly(sink);
                                sink = null;
                                resume = null;
                                counted = 0;
                                retryLimit++;
                                continue;
                            }
                        } else {
                            // 上次尝试没有留下可续传的分段：重建落盘上下文
                            discardSinkQuietly(sink);
                            sink = openSink(conn, checkETag);
                            counted = 0;
                            resume = ResumeContext.of(responseCode, conn);
                        }

                        // 单连接下载（与 ZL2 Fetcher 一致）：文件级并发由 64 路下载池提供，
                        // 不在此处做自研的分段/全局分段池——那会让大文件在共享小线程池上排队，
                        // 表现为整合包模组阶段最后几十个文件长时间不动。
                        try (InputStream stream = conn.getInputStream()) {
                            byte[] buffer = new byte[IOUtils.DEFAULT_BUFFER_SIZE];
                            long bodyWritten = 0;
                            while (true) {
                                if (isCancelled()) break;

                                int len = stream.read(buffer);
                                if (len == -1) break;

                                try {
                                    sink.write(buffer, 0, len);
                                } catch (IOException e) {
                                    if (sink.isBroken()) {
                                        // 写盘失败（磁盘错误等）：整个上下文作废，重试从零开始（ZL2）
                                        resume = null;
                                    }
                                    throw e;
                                }

                                bodyWritten += len;
                                counted += len;
                                if (resume != null) resume.count += len;

                                long total = resume != null ? resume.contentLength : contentLength;
                                long done = resume != null ? resume.count : counted;
                                if (total >= 0) {
                                    updateProgress(done, total);
                                }
                                updateDownloadSpeed(len);
                            }

                            if (isCancelled()) break download;

                            // gzip 响应的 content-length 是压缩口径，与落盘字节数不可比（ZL2）
                            if (identityEncoding && contentLength >= 0 && bodyWritten != contentLength)
                                throw new IOException("Unexpected file size: " + bodyWritten + ", expected: " + contentLength);
                        }

                        finishing = true;
                        sink.finish();
                        // 成功提交：此后不再回滚/丢弃
                        sink = null;
                        resume = null;
                        counted = 0;
                        UNREACHABLE_SOURCES.remove(originOf(url.toString()));
                        return;
                    } catch (FileNotFoundException ex) {
                        failedURL = url;
                        exception = ex;
                        Logging.LOG.log(Level.WARNING, "Failed to download " + url + ", not found" + ((redirects == null || redirects.isEmpty()) ? "" : ", redirects: " + redirects), ex);
                        // 4xx：该源无货，不重试，换下一候选源
                        discardSinkQuietly(sink);
                        sink = null;
                        resume = null;
                        counted = 0;
                        break;
                    } catch (IOException ex) {
                        failedURL = url;
                        exception = ex;
                        Logging.LOG.log(Level.WARNING, "Failed to download " + url + ", repeat times: " + (++repeat) + ((redirects == null || redirects.isEmpty()) ? "" : ", redirects: " + redirects), ex);
                        if (isUnreachableFailure(ex)) {
                            // 连接层失败：不重试同一源（5×10s 连接超时会拖掉几分钟），标记不可达直接换源（ZL2）
                            markUnreachableSource(url.toString());
                            discardSinkQuietly(sink);
                            sink = null;
                            resume = null;
                            counted = 0;
                            break;
                        }
                        if (sink != null) {
                            // 提交失败/写盘损坏/该任务不支持续传：上下文作废重来；
                            // 其余中断保留已有分段，下次尝试带 Range 续传。
                            if (finishing || sink.isBroken() || !supportsResume() || resume == null) {
                                discardSinkQuietly(sink);
                                sink = null;
                                resume = null;
                                counted = 0;
                            }
                        }
                        // 重试之间固定退避 200ms（对齐 ZL2 Fetcher.downloadCandidate）：
                        // 原来 3 次重试是背靠背发起的，移动网络抖一下的三秒内就全部打空，
                        // 于是本该由下一次尝试吸收的瞬时故障直接变成安装失败。
                        if (retryTime < retryLimit && !isCancelled()) {
                            try {
                                Thread.sleep(RETRY_BACKOFF_MILLIS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
            } finally {
                discardSinkQuietly(sink);
            }
        }

        if (exception != null)
            throw new DownloadException(failedURL, exception);
    }

    private static final Timer timer = new Timer("DownloadSpeedRecorder", true);
    private static final AtomicInteger downloadSpeed = new AtomicInteger(0);
    public static final EventBus speedEvent = new EventBus();

    static {
        timer.schedule(new TimerTask() {
            @Override
            public void run() {
                speedEvent.channel(SpeedEvent.class).fireEvent(new SpeedEvent(speedEvent, downloadSpeed.getAndSet(0)));
            }
        }, 0, 1000);
    }

    protected static void updateDownloadSpeed(int speed) {
        downloadSpeed.addAndGet(speed);
    }

    public static class SpeedEvent extends Event {
        private final int speed;

        public SpeedEvent(Object source, int speed) {
            super(source);

            this.speed = speed;
        }

        /**
         * Download speed in byte/sec.
         * @return download speed
         */
        public int getSpeed() {
            return speed;
        }

        @Override
        public String toString() {
            return new ToStringBuilder(this).append("speed", speed).toString();
        }
    }

    protected static abstract class Context implements Closeable {
        private boolean success;

        public abstract void write(byte[] buffer, int offset, int len) throws IOException;

        public final void withResult(boolean success) {
            this.success = success;
        }

        protected boolean isSuccess() {
            return success;
        }
    }

    protected enum EnumCheckETag {
        CHECK_E_TAG,
        NOT_CHECK_E_TAG,
        CACHED
    }

    protected static final class DownloadState {
        private final int startPosition;
        private final int endPosition;
        private final int currentPosition;
        private final boolean finished;

        public DownloadState(int startPosition, int endPosition, int currentPosition) {
            if (currentPosition < startPosition || currentPosition > endPosition) {
                throw new IllegalArgumentException("Illegal download state: start " + startPosition + ", end " + endPosition + ", cur " + currentPosition);
            }
            this.startPosition = startPosition;
            this.endPosition = endPosition;
            this.currentPosition = currentPosition;
            finished = currentPosition == endPosition;
        }

        public int getStartPosition() {
            return startPosition;
        }

        public int getEndPosition() {
            return endPosition;
        }

        public int getCurrentPosition() {
            return currentPosition;
        }

        public boolean isFinished() {
            return finished;
        }
    }

    protected static final class DownloadMission {

    }

    /**
     * 同时下载的文件数，对齐 ZL2 BatchDownloader.DEFAULT_MAX_CONNECTIONS = 64：
     * 小文件阶段的瓶颈是每文件的跳转 + TLS 握手，连接太少反而更慢。
     * 之前压到 8 并没有改善吞吐，说明慢的原因不在并发数（是事件汇报把 UI 线程压住了）。
     */
    public static int DEFAULT_CONCURRENCY = 64;
    private static int downloadExecutorConcurrency = DEFAULT_CONCURRENCY;
    private static volatile ThreadPoolExecutor DOWNLOAD_EXECUTOR;

    /**
     * Get singleton instance of the thread pool for file downloading.
     *
     * @return Thread pool for FetchTask
     */
    protected static ExecutorService download() {
        if (DOWNLOAD_EXECUTOR == null) {
            synchronized (Schedulers.class) {
                if (DOWNLOAD_EXECUTOR == null) {
                    DOWNLOAD_EXECUTOR = threadPool("Download", true, downloadExecutorConcurrency, 10, TimeUnit.SECONDS);
                }
            }
        }

        return DOWNLOAD_EXECUTOR;
    }

    public static void setDownloadExecutorConcurrency(int concurrency) {
        concurrency = Math.max(concurrency, 1);
        synchronized (Schedulers.class) {
            downloadExecutorConcurrency = concurrency;
            ThreadPoolExecutor downloadExecutor = DOWNLOAD_EXECUTOR;
            if (downloadExecutor != null) {
                if (downloadExecutor.getMaximumPoolSize() <= concurrency) {
                    downloadExecutor.setMaximumPoolSize(concurrency);
                    downloadExecutor.setCorePoolSize(concurrency);
                } else {
                    downloadExecutor.setCorePoolSize(concurrency);
                    downloadExecutor.setMaximumPoolSize(concurrency);
                }
            }
        }
    }

    public static int getDownloadExecutorConcurrency() {
        synchronized (Schedulers.class) {
            return downloadExecutorConcurrency;
        }
    }
}
