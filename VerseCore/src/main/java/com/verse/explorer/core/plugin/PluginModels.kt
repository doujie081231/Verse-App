package com.verse.explorer.core.plugin

import com.google.gson.annotations.SerializedName

/**
 * 插件中心模型：直接映射 GitHub REST API 的返回结构。
 *
 * 这里刻意把所有字段都声明为可空：Gson 走反射赋值、绕过 Kotlin 构造器，
 * API 返回 `null`（如 description、license）时会直接写进非空字段，等到读取时
 * 才抛 "Parameter specified as non-null is null"。资源模块踩过这个坑，这里统一
 * 用可空字段 + 计算属性兜底。
 *
 * 设计前提：插件市场没有中央服务。GitHub 的 topic 就是注册表，仓库的 Releases
 * 就是分发渠道。客户端各自请求 api.github.com，官方不承担任何索引流量。
 */

data class PluginOwner(
    @SerializedName("login")
    val login: String? = null,
    @SerializedName("avatar_url")
    val avatarUrl: String? = null
)

data class PluginLicense(
    @SerializedName("spdx_id")
    val spdxId: String? = null,
    val name: String? = null
)

/** 一个插件仓库 */
data class PluginRepo(
    @SerializedName("full_name")
    val fullName: String? = null,
    val name: String? = null,
    val description: String? = null,
    @SerializedName("stargazers_count")
    val stars: Int? = null,
    @SerializedName("html_url")
    val htmlUrl: String? = null,
    @SerializedName("updated_at")
    val updatedAt: String? = null,
    @SerializedName("pushed_at")
    val pushedAt: String? = null,
    val archived: Boolean? = null,
    val fork: Boolean? = null,
    val topics: List<String>? = null,
    val owner: PluginOwner? = null,
    val license: PluginLicense? = null
) {
    /** owner/repo，作为仓库唯一标识 */
    val id: String get() = fullName.orEmpty()

    val ownerLogin: String get() = owner?.login ?: fullName.orEmpty().substringBefore('/')

    val repoName: String get() = name?.takeIf { it.isNotBlank() } ?: fullName.orEmpty().substringAfter('/')

    /** 界面上副标题用；空描述时回落到 owner 名，避免出现空行 */
    val descText: String get() = description?.trim()?.takeIf { it.isNotEmpty() } ?: "作者 $ownerLogin"

    val starCount: Int get() = stars ?: 0

    val isArchived: Boolean get() = archived == true

    val topicList: List<String> get() = topics.orEmpty()

    /** 最近活动时间（优先 pushed_at，GitHub 上它比 updated_at 更能反映真实维护） */
    val activityText: String
        get() {
            val raw = pushedAt?.takeIf { it.isNotBlank() } ?: updatedAt.orEmpty()
            if (raw.length < 10) return ""
            return raw.substring(0, 10)
        }

    val licenseText: String
        get() = license?.spdxId?.takeIf { it.isNotBlank() && it != "NOASSERTION" } ?: ""
}

/** Release 里的一个文件资产 */
data class PluginAsset(
    val name: String? = null,
    val size: Long? = null,
    @SerializedName("browser_download_url")
    val downloadUrl: String? = null,
    /**
     * GitHub 2024 年起为 release asset 提供 `sha256:<hex>` 摘要。
     * 老资产该字段为空，此时只能靠下载后的本地计算值记录来源，不做比对。
     */
    val digest: String? = null,
    @SerializedName("updated_at")
    val updatedAt: String? = null
) {
    val fileName: String get() = name.orEmpty()

    val byteSize: Long get() = size ?: 0L

    val url: String get() = downloadUrl.orEmpty()

    /** 仅当 API 明确给出合法 sha256 时返回，否则空串（不猜测） */
    val sha256FromApi: String
        get() = digest.orEmpty()
            .removePrefix("sha256:")
            .lowercase()
            .takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } }
            ?: ""

    val isApk: Boolean get() = fileName.endsWith(".apk", ignoreCase = true)

    /** 页面插件包：zip 里有 plugin.json + html */
    val isZip: Boolean get() = fileName.endsWith(".zip", ignoreCase = true)

    val installable: Boolean get() = isApk || isZip

    val sizeText: String
        get() {
            val bytes = byteSize
            if (bytes <= 0) return "未知大小"
            val mb = bytes / 1024.0 / 1024.0
            return if (mb >= 1) String.format("%.1f MB", mb) else "${(bytes / 1024).coerceAtLeast(1)} KB"
        }
}

/** 一个 Release */
data class PluginRelease(
    @SerializedName("tag_name")
    val tagName: String? = null,
    val name: String? = null,
    @SerializedName("published_at")
    val publishedAt: String? = null,
    val prerelease: Boolean? = null,
    val draft: Boolean? = null,
    val body: String? = null,
    val assets: List<PluginAsset>? = null
) {
    val tag: String get() = tagName?.takeIf { it.isNotBlank() } ?: "未命名版本"

    val title: String get() = name?.takeIf { it.isNotBlank() } ?: tag

    val dateText: String
        get() {
            val raw = publishedAt.orEmpty()
            return if (raw.length >= 10) raw.substring(0, 10) else ""
        }

    val isPrerelease: Boolean get() = prerelease == true

    val isDraft: Boolean get() = draft == true

    /** 可安装资产（APK 或页面插件 zip），按体积升序：同仓库里小包是插件本体，大包常是整合包 */
    val apkAssets: List<PluginAsset>
        get() = assets.orEmpty()
            .filter { it.isApk && it.url.isNotBlank() }
            .sortedBy { it.byteSize }

    /** 详情弹窗里真正列出来给用户选的：APK + 页面插件 zip */
    val installableAssets: List<PluginAsset>
        get() = assets.orEmpty()
            .filter { it.installable && it.url.isNotBlank() }
            .sortedBy { it.byteSize }
}

/** 一次搜索的结果 + 配额状态，供界面区分「真的没有」和「被限速了」 */
data class PluginSearchResult(
    val totalCount: Int = 0,
    val items: List<PluginRepo> = emptyList(),
    /** 命中本地缓存时 true，界面可以标注「离线缓存」而不报错 */
    val fromCache: Boolean = false,
    /** 缓存写入时间，0 表示未缓存 */
    val cachedAt: Long = 0L,
    /**
     * 结果不是由主查询（topic:verse-plugin）命中的，而是回落到兼容查询。
     * 界面据此说明「这批不是打了标签的收录仓库」，避免用户以为是官方收录。
     */
    val fallbackQuery: String? = null
)

/** GitHub 拒绝服务时的结构化异常，UI 据此给出可执行提示 */
class PluginApiException(
    message: String,
    /** 配额恢复时间（epoch 秒），0 表示与限速无关 */
    val rateLimitResetAt: Long = 0L,
    val httpCode: Int = 0
) : Exception(message) {
    val isRateLimited: Boolean get() = rateLimitResetAt > 0L || httpCode == 403 || httpCode == 429
}
