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

import static com.tungsten.fclcore.util.DigestUtils.getDigest;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.logging.Level;

import static java.util.Objects.requireNonNull;

import com.tungsten.fclcore.util.Hex;
import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.io.ChecksumMismatchException;
import com.tungsten.fclcore.util.io.CompressingUtils;
import com.tungsten.fclcore.util.io.FileUtils;
import com.tungsten.fclcore.util.io.IOUtils;

/**
 * A task that can download a file online.
 */
public class FileDownloadTask extends FetchTask<Void> {

    public static class IntegrityCheck {
        private final String algorithm;
        private final String checksum;

        public IntegrityCheck(String algorithm, String checksum) {
            this.algorithm = requireNonNull(algorithm);
            this.checksum = requireNonNull(checksum);
        }

        public static IntegrityCheck of(String algorithm, String checksum) {
            if (checksum == null) return null;
            else return new IntegrityCheck(algorithm, checksum);
        }

        public String getAlgorithm() {
            return algorithm;
        }

        public String getChecksum() {
            return checksum;
        }

        public MessageDigest createDigest() {
            return getDigest(algorithm);
        }

        public void performCheck(MessageDigest digest) throws ChecksumMismatchException {
            String actualChecksum = Hex.encodeHex(digest.digest());
            if (!checksum.equalsIgnoreCase(actualChecksum)) {
                throw new ChecksumMismatchException(algorithm, checksum, actualChecksum);
            }
        }
    }

    private final File file;
    private final IntegrityCheck integrityCheck;
    private Path candidate;
    private final ArrayList<IntegrityCheckHandler> integrityCheckHandlers = new ArrayList<>();

    /**
     * @param url the URL of remote file.
     * @param file the location that download to.
     */
    public FileDownloadTask(URL url, File file) {
        this(url, file, null);
    }

    /**
     * @param url the URL of remote file.
     * @param file the location that download to.
     * @param integrityCheck the integrity check to perform, null if no integrity check is to be performed
     */
    public FileDownloadTask(URL url, File file, IntegrityCheck integrityCheck) {
        this(Collections.singletonList(url), file, integrityCheck);
    }

    /**
     * @param url the URL of remote file.
     * @param file the location that download to.
     * @param integrityCheck the integrity check to perform, null if no integrity check is to be performed
     * @param retry the times for retrying if downloading fails.
     */
    public FileDownloadTask(URL url, File file, IntegrityCheck integrityCheck, int retry) {
        this(Collections.singletonList(url), file, integrityCheck, retry);
    }

    /**
     * Constructor.
     * @param urls urls of remote file, will be attempted in order.
     * @param file the location that download to.
     */
    public FileDownloadTask(List<URL> urls, File file) {
        this(urls, file, null);
    }

    /**
     * Constructor.
     * @param urls urls of remote file, will be attempted in order.
     * @param file the location that download to.
     * @param integrityCheck the integrity check to perform, null if no integrity check is to be performed
     */
    public FileDownloadTask(List<URL> urls, File file, IntegrityCheck integrityCheck) {
        // 单源重试 5 次（对齐 ZL2 Fetcher.DEFAULT_RETRY = 5）
        this(urls, file, integrityCheck, 5);
    }

    /**
     * Constructor.
     * @param urls urls of remote file, will be attempted in order.
     * @param file the location that download to.
     * @param integrityCheck the integrity check to perform, null if no integrity check is to be performed
     * @param retry the times for retrying if downloading fails.
     */
    public FileDownloadTask(List<URL> urls, File file, IntegrityCheck integrityCheck, int retry) {
        super(urls, retry);
        this.file = file;
        this.integrityCheck = integrityCheck;

        setName(file.getName());
    }

    public File getFile() {
        return file;
    }

    public FileDownloadTask setCandidate(Path candidate) {
        this.candidate = candidate;
        return this;
    }

    public void addIntegrityCheckHandler(IntegrityCheckHandler handler) {
        integrityCheckHandlers.add(Objects.requireNonNull(handler));
    }

    @Override
    protected EnumCheckETag shouldCheckETag() {
        // Check cache
        if (integrityCheck != null && caching) {
            Optional<Path> cache = repository.checkExistentFile(candidate, integrityCheck.getAlgorithm(), integrityCheck.getChecksum());
            if (cache.isPresent()) {
                try {
                    FileUtils.copyFile(cache.get().toFile(), file);
                    Logging.LOG.log(Level.FINER, "Successfully verified file " + file + " from " + urls.get(0));
                    return EnumCheckETag.CACHED;
                } catch (IOException e) {
                    Logging.LOG.log(Level.WARNING, "Failed to copy cache files", e);
                }
            }
            return EnumCheckETag.NOT_CHECK_E_TAG;
        } else {
            return EnumCheckETag.CHECK_E_TAG;
        }
    }

    @Override
    protected void beforeDownload(URL url) {
        Logging.LOG.log(Level.FINER, "Downloading " + url + " to " + file);
    }

    @Override
    protected void useCachedResult(Path cache) throws IOException {
        FileUtils.copyFile(cache.toFile(), file);
    }

    @Override
    protected boolean supportsResume() {
        return true;
    }

    @Override
    protected Sink openSink(URLConnection conn, boolean checkETag) throws IOException {
        final Path temp = Files.createTempFile(null, null);
        final RandomAccessFile rFile = new RandomAccessFile(temp.toFile(), "rw");
        final boolean[] broken = {false};

        return new Sink() {
            private boolean finished;
            private boolean discarded;

            @Override
            public void write(byte[] buffer, int offset, int len) throws IOException {
                try {
                    rFile.write(buffer, offset, len);
                } catch (IOException e) {
                    broken[0] = true;
                    throw e;
                }
            }

            @Override
            public void finish() throws IOException {
                if (finished) return;
                try {
                    rFile.close();
                } catch (IOException e) {
                    Logging.LOG.log(Level.WARNING, "Failed to close file: " + temp, e);
                }
                try {
                    // 续传是追加写，摘要无法增量累计，由 finishDownload 落盘后回读计算
                    finishDownload(temp, conn, checkETag, null);
                    finished = true;
                } catch (IOException e) {
                    // 提交失败（完整性校验不过等）：删除临时文件，调用方从头重下
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ex) {
                        Logging.LOG.log(Level.WARNING, "Failed to delete temp file: " + temp, ex);
                    }
                    throw e;
                }
            }

            @Override
            public void discard() {
                if (discarded) return;
                discarded = true;
                try {
                    rFile.close();
                } catch (IOException e) {
                    Logging.LOG.log(Level.WARNING, "Failed to close file: " + temp, e);
                }
                if (!finished) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException e) {
                        Logging.LOG.log(Level.WARNING, "Failed to delete temp file: " + temp, e);
                    }
                }
            }

            @Override
            public boolean isBroken() {
                return broken[0];
            }
        };
    }

    /**
     * 下载收尾：完整性检查 → 落盘 → 缓存。
     * @param digest 下载过程中增量算好的摘要
     */
    private void finishDownload(Path temp, URLConnection conn, boolean checkETag, MessageDigest digest) throws IOException {
        for (IntegrityCheckHandler handler : integrityCheckHandlers) {
            handler.checkIntegrity(temp, file.toPath());
        }

        Files.deleteIfExists(file.toPath());
        if (!FileUtils.makeDirectory(file.getAbsoluteFile().getParentFile()))
            throw new IOException("Unable to make parent directory " + file);

        try {
            FileUtils.moveFile(temp.toFile(), file);
        } catch (Exception e) {
            throw new IOException("Unable to move temp file from " + temp + " to " + file, e);
        }

        // Integrity check
        if (integrityCheck != null) {
            MessageDigest actual = digest;
            if (actual == null) {
                // 没有增量摘要时落盘后顺序回读一次
                actual = integrityCheck.createDigest();
                try (InputStream in = Files.newInputStream(file.toPath())) {
                    byte[] buffer = new byte[IOUtils.DEFAULT_BUFFER_SIZE];
                    int len;
                    while ((len = in.read(buffer)) != -1) {
                        actual.update(buffer, 0, len);
                    }
                }
            }
            integrityCheck.performCheck(actual);
        }

        if (caching && integrityCheck != null) {
            try {
                repository.cacheFile(file.toPath(), integrityCheck.getAlgorithm(), integrityCheck.getChecksum());
            } catch (IOException e) {
                Logging.LOG.log(Level.WARNING, "Failed to cache file", e);
            }
        }

        if (checkETag) {
            repository.cacheRemoteFile(file.toPath(), conn);
        }
    }

    // ===== 多连接分段下载已移除：===

    public interface IntegrityCheckHandler {
        /**
         * Check whether the file is corrupted or not.
         * @param filePath the file locates in (maybe in temp directory)
         * @param destinationPath for real file name
         * @throws IOException if the file is corrupted
         */
        void checkIntegrity(Path filePath, Path destinationPath) throws IOException;
    }

    public static final IntegrityCheckHandler ZIP_INTEGRITY_CHECK_HANDLER = (filePath, destinationPath) -> {
        String ext = FileUtils.getExtension(destinationPath).toLowerCase(Locale.ROOT);
        if (ext.equals("zip") || ext.equals("jar")) {
            try (FileSystem ignored = CompressingUtils.createReadOnlyZipFileSystem(filePath)) {
                // test for zip format
            }
        }
    };
}
