package com.verse.explorer.core.install.modpack

import com.tungsten.fclcore.download.BMCLAPIDownloadProvider
import com.tungsten.fclcore.download.DownloadProvider
import com.tungsten.fclcore.download.MojangDownloadProvider
import com.tungsten.fclcore.download.VersionList
import com.tungsten.fclcore.download.game.GameVersionList
import com.tungsten.fclcore.util.io.NetworkUtils
import java.net.URL
import java.util.LinkedHashSet

/**
 * - 版本清单：piston-meta version_manifest_v2.json 直连（0 跳转、签名 URL 直接 200，
 *   规避 BMCLAPI 302 → 签名 CDN 边缘节点 404 的不稳定问题）
 *   FileDownloadTask 按序回退（对国内网络最稳）
 * - 加载器版本列表（fabric/forge/neoforge/liteloader/optifine）：走 BMCLAPI；
 *   quilt/quilt-api/fabric-api/cleanroom：走官方
 */
class VerseDownloadProvider(
    private val apiRoot: String = "https://bmclapi2.bangbang93.com"
) : DownloadProvider {

    private val bmcl = BMCLAPIDownloadProvider(apiRoot)
    private val mojang = MojangDownloadProvider()
    private val game = GameVersionList(this)

    override fun getVersionListURL(): String = bmcl.getVersionListURL()

    override fun getAssetBaseURL(): String = apiRoot + "/assets/"

    override fun getVersionListById(id: String): VersionList<*> = when (id) {
        "game" -> game
        "quilt", "quilt-api", "fabric-api", "cleanroom" -> mojang.getVersionListById(id)
        else -> bmcl.getVersionListById(id)
    }

    override fun injectURL(baseURL: String): String = bmcl.injectURL(baseURL)

    /**
     * 多候选源：**BMCLAPI 镜像优先**，官方直连兜底。
     *
     * 对齐 ZL2 的 `MCIMMirror.orderCandidates(official, mirror, priority)`：中国大陆默认 MIRROR_FIRST。
     * 原来这里是官方优先，而 FetchTask 只在抛 IOException 时才换下一个候选 ——
     * 官方源「能连但极慢」时永远不会回退，于是每个文件都卡在几十 KB/s 的连接上。
     */
    override fun injectURLWithCandidates(baseURL: String): List<URL> = candidates(baseURL)

    override fun injectURLsWithCandidates(urls: List<String>): List<URL> =
        urls.flatMap { candidates(it) }

    /**
     * 资源文件候选源：对齐 ZL2 `mapBMCLMirrorUrls()` —— assets 即使镜像优先策略下也先走官方，
     * 连不通再回退 BMCLAPI（bmclapi2 / bmclapi 两个入口，分配不同 CDN 节点）。
     *
     * 实测 BMCLAPI `/assets/` 大量 502/302 到不可达节点（官方 12/12 1.68s，BMCLAPI 仅 2/12 13s）。
     * 旧实现把镜像排第一：FCL FileDownloadTask 每个资源先烧 3 次镜像失败（10s 超时），
     * 整合包 3000+ 资源阶段拖成十几分钟且易被取消/失败（官网 1.8.3 反馈）。
     */
    override fun getAssetObjectCandidates(location: String): List<URL> {
        val set = LinkedHashSet<URL>()
        try {
            set.add(NetworkUtils.toURL("https://resources.download.minecraft.net/$location"))
        } catch (_: Exception) {
        }
        try {
            set.add(NetworkUtils.toURL(apiRoot + "/assets/" + location))
        } catch (_: Exception) {
        }
        try {
            set.add(NetworkUtils.toURL("https://bmclapi.bangbang93.com/assets/$location"))
        } catch (_: Exception) {
        }
        return set.toList()
    }

    override fun getConcurrency(): Int = bmcl.getConcurrency()

    /**
     * 候选顺序：BMCLAPI（bmclapi2 → bangbang93 备用入口）→ 官方原地址 → 阿里云 Central 代理。
     *
     * 必须给出**多个**候选，不能像 `BMCLAPIDownloadProvider` 那样只注入一个镜像地址：
     * BMCLAPI 的 `/maven/` 对部分工件直接 403/404（实测 gson-2.8.9、asm-9.6 等），
     * 部分工件又会 302 到 `*.sakura.sld.tw` 等境外分发节点，移动网络下连不通。
     * `FileDownloadTask` 只在这一个地址上重试 3 次，任何一次失败都会让整条安装
     * 以「Unable to download library」告终（Fabric/Quilt 安装里 6 个 asm 库都在 /maven/ 下）。
     * bmclapi.bangbang93.com 与 bmclapi2 是不同入口，会分到不同节点，作为备用候选；
     * 阿里云公共仓库与 BMCLAPI 收录互补（BMCLAPI 缺的库由它补位）。
     */
    private fun candidates(baseURL: String): List<URL> {
        val set = LinkedHashSet<URL>()
        val mirror = bmcl.injectURL(baseURL)
        addUrl(set, mirror)
        addUrl(set, mirror.replace(BMCLAPI2_ENTRY, BMCLAPI_ALT_ENTRY))
        addUrl(set, baseURL)
        addUrl(set, mojang.injectURL(baseURL))
        aliyunFor(baseURL)?.let { addUrl(set, it) }
        return set.toList()
    }

    private fun addUrl(set: MutableSet<URL>, url: String?) {
        if (url.isNullOrBlank()) return
        try {
            set.add(NetworkUtils.toURL(url))
        } catch (_: Exception) {
        }
    }

    /** Maven 工件在 Central 上必然有同路径副本：改走阿里云公共仓库（实测秒回，无 302） */
    private fun aliyunFor(baseURL: String): String? {
        for (base in MAVEN_BASES_TO_ALIYUN) {
            if (baseURL.startsWith(base)) {
                return ALIYUN_PUBLIC + baseURL.substring(base.length)
            }
        }
        return null
    }

    private companion object {
        const val BMCLAPI2_ENTRY = "https://bmclapi2.bangbang93.com"
        const val BMCLAPI_ALT_ENTRY = "https://bmclapi.bangbang93.com"
        const val ALIYUN_PUBLIC = "https://maven.aliyun.com/repository/public/"

        /** 这些基址下的工件都以 Maven 坐标路径发布到 Central，可整段换成阿里云代理 */
        val MAVEN_BASES_TO_ALIYUN = listOf(
            "https://libraries.minecraft.net/",
            "https://maven.fabricmc.net/",
            "https://maven.minecraftforge.net/",
            "https://files.minecraftforge.net/maven/",
            "https://maven.neoforged.net/releases/"
        )
    }
}