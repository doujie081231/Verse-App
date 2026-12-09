<p align="center">
  <img src="images/icon.png" width="112" alt="Verse Explorer X">
</p>

<h1 align="center">Verse Explorer X</h1>

<p align="center">运行于 Android 的 Minecraft: Java Edition 启动器，基于 FCL 内核深度定制重构</p>

<p align="center">
  <a href="https://github.com/doujie081231/Verse-App/releases/latest"><img alt="最新版本" src="https://img.shields.io/github/v/release/doujie081231/Verse-App?label=release"></a>
  <img alt="平台" src="https://img.shields.io/badge/platform-Android%208.0%2B%20arm64--v8a-3ddc84">
  <img alt="协议" src="https://img.shields.io/badge/license-GPL--3.0-blue">
  <a href="https://verselauncher.cn"><img alt="官网" src="https://img.shields.io/badge/website-verselauncher.cn-6d4aff"></a>
</p>

---

## 简介

Verse Explorer X 覆盖 Minecraft Java 版的完整使用链路：版本下载与安装、加载器部署、模组与资源管理、存档与联机、账户与皮肤，直到启动与游戏内控制。界面采用 Material 3 与 Compose 构建，同时适配手机与平板，支持折叠式顶部导航与横屏双栏布局。

- **支持版本**：正式版与全部历史版本
- **加载器**：Forge、NeoForge、Fabric、Quilt、OptiFine、LiteLoader
- **运行环境**：Android 8.0（API 26）及以上，arm64-v8a 设备

<!--
界面预览（待补最新版截图）：把图片放到 images/ 后取消注释即可生效。
建议 4 张，竖屏单图宽度 240；横屏单图宽度 480。

## 界面预览

| 主页 | 版本列表 | 模组下载 | 设置 |
| --- | --- | --- | --- |
| <img src="images/home.png" width="240"> | <img src="images/versions.png" width="240"> | <img src="images/mods.png" width="240"> | <img src="images/settings.png" width="240"> |
-->

## 功能特性

### 版本与启动

- 原版全版本下载安装，Mojang 官方与 BMCLAPI 镜像多源竞速
- 一键部署 Forge / NeoForge / Fabric / Quilt / OptiFine 加载器
- 版本隔离、多游戏目录、版本重命名 / 导出 / 清理
- 启动链完整性校验：缺失或损坏的库文件自动重新下载
- 启动进度分阶段展示，异常直接给出原因与日志位置

### 模组与资源

- Modrinth 模组浏览、搜索与下载，支持中文译名
- 模组更新检查与冲突检测（重复 modid、缺失前置、版本错配）
- 材质包、光影包、数据包资源管理与一键应用
- 整合包导入：CurseForge、Modrinth（`.mrpack`），支持外部分享链接导入

### 存档与联机

- 存档备份、恢复、导入与导出
- 陶瓦联机（Terracotta）与局域网联机
- 多人游戏内文本输入与聊天

### 账户与皮肤

- Microsoft 正版登录、外置登录（authlib-injector）、离线账户
- 皮肤上传、账户头像展示与皮肤库换肤
- 配套皮肤站 [skin.verselauncher.cn](https://skin.verselauncher.cn)

### 画面与操控

- 内置渲染器与渲染器插件体系，自动识别已安装的渲染器插件
- 虚拟触控按键、ZL2 布局格式互通、可视化触控布局编辑器
- 手柄支持与摇杆映射（左 / 右摇杆、扳机、十字键）
- 游戏内控制面板：分辨率与缩放调节、控制台、实时日志

### 基础设施

- Java 运行时管理：Mojang JRE 自动下载、本机 Java 导入、按版本自动匹配
- 下载中心：多任务并发、断点续传、失败自动换源
- 崩溃分析与日志一键反馈
- 应用内更新：官网主源与 GitHub 镜像，下载后直接安装

## 下载与安装

| 渠道 | 地址 | 说明 |
| --- | --- | --- |
| GitHub Releases | [doujie081231/Verse-App](https://github.com/doujie081231/Verse-App/releases/latest) | 主发布渠道，保留全部历史版本 |
| 官方网站 | [verselauncher.cn](https://verselauncher.cn) | 下载页、更新公告与问题反馈 |
| Gitee 镜像 | [doujie081231/verse-apk](https://gitee.com/doujie081231/verse-apk) | 国内网络加速 |

安装包命名格式为 `Verse-<版本>-arm64-v8a.apk`。首次安装需允许「安装未知来源应用」；已安装旧版本可直接覆盖升级，签名一致不会丢失数据。

也可以在应用内通过「设置 → 检查更新」直接升级。

## 从源码构建

```bash
git clone https://github.com/doujie081231/Verse-App.git
cd Verse-App
./gradlew -Darch=arm64 :VerseApp:assembleRelease
```

环境要求：

- JDK 17
- Android SDK，compileSdk 37 / targetSdk 35 / minSdk 26，AGP 8.13.2
- 产物位于 `VerseApp/build/outputs/apk/release/`

`-Darch` 目前支持 `arm64`、`arm`、`x86_64`、`x86`；传 `arm64-v8a` 这类 ABI 全名会产出包含全部架构的通用包。

## 项目结构

| 模块 | 职责 |
| --- | --- |
| `VerseApp` | 应用层与界面：Compose 页面、路由、设置、账户、游戏内覆盖层 |
| `VerseCore` | 数据层：版本管理、下载、加载器安装、模组与资源仓库 |
| `VerseLibrary` | UI 组件库：主题、通用控件、版本卡片、下载进度卡片 |
| `VerseLauncher` | 启动流程 fork，拼装 JVM 参数、管理游戏进程 |
| `JvmLauncher` | 进程内 JVM 的原生桥（`libversejvm`）：dlopen、环境变量、stdio 重定向 |
| `FclCore` | FCL 内核（vendored），含 SDL 层、加载器安装任务、外部处理器执行 |
| `LayerController` | 渲染层控制与渲染器插件加载 |
| `Terracotta` | 陶瓦联机 |
| `CardGrid` | 自适应卡片网格布局引擎 |

## 相关链接

- 官网与反馈：[verselauncher.cn](https://verselauncher.cn)
- 皮肤站：[skin.verselauncher.cn](https://skin.verselauncher.cn)
- 问题反馈：应用内「设置 → 反馈」或在官网提交，附带 `latest.log` 可加快定位

## 开源协议

本项目基于 [GPL-3.0](LICENSE) 协议开源。

> This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

本项目使用了 [FCL (Fold Craft Launcher)](https://github.com/FCL-Team/FoldCraftLauncher) 的内核代码，同样以 GPL-3.0 协议开源，感谢 FCL Team 及所有上游贡献者。
