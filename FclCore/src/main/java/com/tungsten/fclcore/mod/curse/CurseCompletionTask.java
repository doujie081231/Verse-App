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
package com.tungsten.fclcore.mod.curse;

import com.google.gson.JsonParseException;
import com.tungsten.fclcore.download.DefaultDependencyManager;
import com.tungsten.fclcore.download.ModpackFileCandidates;
import com.tungsten.fclcore.game.DefaultGameRepository;
import com.tungsten.fclcore.mod.ModManager;
import com.tungsten.fclcore.mod.ModpackCompletionException;
import com.tungsten.fclcore.mod.RemoteMod;
import com.tungsten.fclcore.task.DownloadException;
import com.tungsten.fclcore.task.FileDownloadTask;
import com.tungsten.fclcore.task.Task;
import com.tungsten.fclcore.util.DigestUtils;
import com.tungsten.fclcore.util.Logging;
import com.tungsten.fclcore.util.StringUtils;
import com.tungsten.fclcore.util.gson.JsonUtils;
import com.tungsten.fclcore.util.io.FileUtils;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URL;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Complete the CurseForge version.
 */
public final class CurseCompletionTask extends Task<Void> {

    /**
     * 解析下载地址的并发度。
     *
     * CurseForge 整合包的 manifest 只有 projectID/fileID，文件名和直链必须逐个请求
     * api.curseforge.com 才能拿到；还要再查一次 classId 决定放进
     * mods / resourcepacks / shaderpacks。原来这两轮都跑在
     * ForkJoinPool.commonPool（并行度 = 核心数 - 1，手机只有 7 条），
     * 200+ 个模组 × 每次 1~8 秒，实测要一两分钟 —— 表现就是「卡在下载整合包模组」，
     * 这段时间界面上只有几十 KB/s（那是接口返回的 JSON，不是模组文件）。
     * ZL2 的 ModDownloader 用 Semaphore(64) 并发解析，这里完全对齐取 64。
     */
    private static final int RESOLVE_PARALLELISM = 64;

    /** projectID -> classId（同一项目的多个文件不再重复请求接口） */
    private final Map<Integer, Integer> classIdCache = new ConcurrentHashMap<>();

    private final DefaultDependencyManager dependency;
    private final DefaultGameRepository repository;
    private final ModManager modManager;
    private final String version;
    private CurseManifest manifest;
    private List<Task<?>> dependencies;

    private final AtomicBoolean allNameKnown = new AtomicBoolean(true);
    private final AtomicInteger finished = new AtomicInteger(0);

    /**
     * 解析模组目标路径/分类时发生的非 404 失败数。
     * 对齐 ZL2 ModDownloader：解析失败（resolvedFailures）必须让整合包安装失败，
     * 绝不能静默丢文件——否则装出来的整合包缺模组，启动时 Forge 直接报
     * 「requires xxx」进不去。404（源端已下架）才算可缺失内容，允许跳过。
     */
    private final AtomicInteger resolveFailures = new AtomicInteger(0);
    private final List<String> resolveFailureNames = Collections.synchronizedList(new ArrayList<>());

    /**
     * Constructor.
     *
     * @param dependencyManager the dependency manager.
     * @param version           the existent and physical version.
     */
    public CurseCompletionTask(DefaultDependencyManager dependencyManager, String version) {
        this(dependencyManager, version, null);
    }

    /**
     * Constructor.
     *
     * @param dependencyManager the dependency manager.
     * @param version           the existent and physical version.
     * @param manifest          the CurseForgeModpack manifest.
     */
    public CurseCompletionTask(DefaultDependencyManager dependencyManager, String version, CurseManifest manifest) {
        this.dependency = dependencyManager;
        this.repository = dependencyManager.getGameRepository();
        this.modManager = repository.getModManager(version);
        this.version = version;
        this.manifest = manifest;

        if (manifest == null)
            try {
                File manifestFile = new File(repository.getVersionRoot(version), "manifest.json");
                if (manifestFile.exists())
                    this.manifest = JsonUtils.GSON.fromJson(FileUtils.readText(manifestFile), CurseManifest.class);
            } catch (Exception e) {
                Logging.LOG.log(Level.WARNING, "Unable to read CurseForge modpack manifest.json", e);
            }

        setStage("fcl.modpack.download");
    }

    @Override
    public Collection<Task<?>> getDependencies() {
        return dependencies;
    }

    @Override
    public boolean isRelyingOnDependencies() {
        return false;
    }

    @Override
    public void execute() throws Exception {
        if (manifest == null)
            return;

        File root = repository.getVersionRoot(version);

        // 让界面能看出这一步在做什么（阶段行副标题取任务名）
        setName("解析模组下载地址 " + manifest.getFiles().size() + " 个");

        // 解析文件下载信息时同步记录 SHA-1，供整合包模组文件校验
        Map<String, FileDownloadTask.IntegrityCheck> checks = new ConcurrentHashMap<>();

        // Because in China, Curse is too difficult to visit,
        // if failed, ignore it and retry next time.
        ForkJoinPool resolvePool = new ForkJoinPool(RESOLVE_PARALLELISM);
        CurseManifest newManifest;
        try {
            newManifest = resolvePool.submit(() -> manifest.setFiles(
                manifest.getFiles().parallelStream()
                        .map(file -> {
                            updateProgress(finished.incrementAndGet(), manifest.getFiles().size());
                            if (StringUtils.isBlank(file.getFileName()) || file.getUrl() == null) {
                                try {
                                    RemoteMod.File remoteFile = CurseForgeRemoteModRepository.MODS.getModFile(Integer.toString(file.getProjectID()), Integer.toString(file.getFileID()));
                                    FileDownloadTask.IntegrityCheck check = remoteFile.getIntegrityCheck();
                                    if (check != null)
                                        checks.put(fileKey(file), check);
                                    return file.withFileName(remoteFile.getFilename()).withURL(remoteFile.getUrl());
                                } catch (FileNotFoundException fof) {
                                    // 源端已删除的文件直接跳过，不终止整个整合包安装
                                    Logging.LOG.log(Level.WARNING, "Could not query api.curseforge.com for deleted mods, skipped: " + file.getProjectID() + ", " + file.getFileID(), fof);
                                    return file;
                                } catch (IOException | JsonParseException e) {
                                    Logging.LOG.log(Level.WARNING, "Unable to fetch the file name projectID=" + file.getProjectID() + ", fileID=" + file.getFileID(), e);
                                    allNameKnown.set(false);
                                    return file;
                                }
                            } else {
                                return file;
                            }
                        })
                        .collect(Collectors.toList()))).get();
        } finally {
            resolvePool.shutdownNow();
        }
        FileUtils.writeText(new File(root, "manifest.json"), JsonUtils.GSON.toJson(newManifest));

        File versionRoot = repository.getVersionRoot(modManager.getInstanceId());
        File resourcePacksRoot = new File(versionRoot, "resourcepacks"), shaderPacksRoot = new File(versionRoot, "shaderpacks");
        finished.set(0);
        ForkJoinPool pathPool = new ForkJoinPool(RESOLVE_PARALLELISM);
        try {
            dependencies = pathPool.submit(() -> newManifest.getFiles()
                .stream().parallel()
                .filter(f -> f.getFileName() != null)
                .flatMap(f -> {
                    try {
                        FileDownloadTask.IntegrityCheck check = checks.get(fileKey(f));
                        File path = guessFilePath(f, resourcePacksRoot, shaderPacksRoot, check);
                        if (path == null) {
                            return Stream.empty();
                        }

                        FileDownloadTask task = new SkipMissingFileDownloadTask(ModpackFileCandidates.of(f.getUrl()), path, check);
                        task.addIntegrityCheckHandler(FileDownloadTask.ZIP_INTEGRITY_CHECK_HANDLER);
                        task.setCacheRepository(dependency.getCacheRepository());
                        task.setCaching(true);
                        return Stream.<Task<?>>of(task.withCounter("fcl.modpack.download"));
                    } catch (FileNotFoundException e) {
                        // 源端已下架/删除的条目：与 ZL2 的 missingMods 一致，允许缺失跳过
                        Logging.LOG.log(Level.WARNING, "Deleted modpack entry skipped: " + f.getProjectID() + ", " + f.getFileID(), e);
                        return Stream.empty();
                    } catch (IOException | RuntimeException e) {
                        // 网络/接口失败绝不能静默丢文件：记录下来，postExecute 让安装失败
                        Logging.LOG.log(Level.WARNING, "Could not resolve modpack file: " + f.getProjectID() + ", " + f.getFileID(), e);
                        resolveFailures.incrementAndGet();
                        if (resolveFailureNames.size() < 5)
                            resolveFailureNames.add(f.getFileName() != null ? f.getFileName() : (f.getProjectID() + "/" + f.getFileID()));
                        return Stream.empty();
                    } finally {
                        updateProgress(finished.incrementAndGet(), newManifest.getFiles().size());
                    }
                })
                .collect(Collectors.toList())).get();
        } finally {
            pathPool.shutdownNow();
        }

        if (!dependencies.isEmpty()) {
            setName("下载整合包模组 " + dependencies.size() + " 个");
            getProperties().put("total", dependencies.size());
            notifyPropertiesChanged();
        }
    }

    /**
     * Guess where to store the file.
     * @param file The file to download.
     * @param resourcePacksRoot ./resourcepacks.
     * @param shaderPacksRoot ./shaderpacks.
     * @param check 已知 SHA-1 校验（用于复用已下载文件）
     * @return ./resourcepacks/$filename or ./shaderpacks/$filename or ./mods/$filename if the file doesn't exist. null if the file existed.
     * @throws IOException If IOException was encountered during getting data from CurseForge.
     */
    private File guessFilePath(CurseManifestFile file, File resourcePacksRoot, File shaderPacksRoot,
                               FileDownloadTask.IntegrityCheck check) throws IOException {
        int classID = classIdOf(file.getProjectID());
        String fileName = file.getFileName();
        switch (classID) {
            case 12: // Resource pack
            case 6552: { // Shader pack
                File res = new File(classID == 12 ? resourcePacksRoot : shaderPacksRoot, fileName);
                return existingFileValid(res, check) ? null : res;
            }
            default: {
                File target = modManager.getSimpleModPath(fileName).toFile();
                if (target.exists()) {
                    // 已存在文件按 SHA-1 校验，匹配才复用（对齐 ZL2 本地复用校验，
                    // 避免中断留下的坏文件被当成已安装而跳过下载）
                    return existingFileValid(target, check) ? null : target;
                }
                if (modManager.hasSimpleMod(fileName)) {
                    // 同名模组处于停用状态（.disabled）视为已安装
                    return null;
                }
                return target;
            }
        }
    }

    /** 查询（并缓存）项目分类：同一整合包内重复项目不再重复请求接口 */
    private int classIdOf(int projectID) throws IOException {
        Integer cached = classIdCache.get(projectID);
        if (cached != null) return cached;
        RemoteMod mod = CurseForgeRemoteModRepository.MODS.getModById(Integer.toString(projectID));
        int classID = ((CurseAddon) mod.getData()).classId();
        classIdCache.put(projectID, classID);
        return classID;
    }

    /**
     * 已存在文件校验：sha1 可用且匹配才复用，不匹配则删除后重新下载。
     */
    private boolean existingFileValid(File file, FileDownloadTask.IntegrityCheck check) {
        if (!file.exists())
            return false;
        if (check == null)
            return true;
        try {
            if (check.getChecksum().equalsIgnoreCase(
                    DigestUtils.digestToString(check.getAlgorithm(), file.toPath())))
                return true;
        } catch (IOException e) {
            Logging.LOG.log(Level.WARNING, "Unable to verify existing modpack file " + file, e);
        }
        if (!file.delete())
            Logging.LOG.log(Level.WARNING, "Unable to delete corrupted modpack file " + file);
        return false;
    }

    private static String fileKey(CurseManifestFile file) {
        return file.getProjectID() + ":" + file.getFileID();
    }

    @Override
    public boolean doPostExecute() {
        return true;
    }

    @Override
    public void postExecute() throws Exception {
        // Let this task fail if the curse manifest has not been completed.
        // But continue other downloads.
        if (!allNameKnown.get())
            throw new ModpackCompletionException();
        if (resolveFailures.get() > 0) {
            // 对齐 ZL2：解析失败（非 404）必须让整合包安装失败，而不是静默缺模组装完
            throw new ModpackCompletionException(
                    "整合包部分模组信息解析失败（" + resolveFailures.get() + " 个）"
                            + (resolveFailureNames.isEmpty() ? "" : "：" + String.join("、", resolveFailureNames)));
        }
        if (!isDependenciesSucceeded()) {
            // 失败信息带上文件名：空消息会让用户只看到 "ModpackCompletionException: null"
            List<String> failed = new ArrayList<>();
            for (Task<?> task : dependencies) {
                if (task.getException() == null) continue;
                if (task instanceof FileDownloadTask) {
                    failed.add(((FileDownloadTask) task).getFile().getName());
                }
                if (failed.size() >= 5) break;
            }
            throw new ModpackCompletionException(failed.isEmpty()
                    ? "整合包文件下载失败"
                    : "整合包部分文件下载失败: " + String.join("、", failed));
        }
    }

    /** 源端 404 的文件直接跳过（单个模组缺失不终止整个整合包安装） */
    private static final class SkipMissingFileDownloadTask extends FileDownloadTask {
        SkipMissingFileDownloadTask(List<URL> urls, File file, FileDownloadTask.IntegrityCheck check) {
            super(urls, file, check);
        }

        @Override
        public void execute() throws Exception {
            try {
                super.execute();
            } catch (Exception e) {
                // 下载任务抛 IOException（404 为 FileNotFoundException），沿因果链判断后跳过
                if (isNotFound(e)) {
                    Logging.LOG.log(Level.WARNING, "Modpack file not found on all sources, skipped: " + getFile(), e);
                } else {
                    throw e;
                }
            }
        }

        private static boolean isNotFound(Throwable throwable) {
            Throwable current = throwable;
            while (current != null) {
                if (current instanceof FileNotFoundException)
                    return true;
                current = current.getCause();
            }
            return false;
        }
    }
}
