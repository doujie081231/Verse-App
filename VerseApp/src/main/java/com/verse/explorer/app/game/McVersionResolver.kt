package com.verse.explorer.app.game

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * 解析版本实例对应的**真实 Minecraft 版本号**。
 *
 * 实例目录名 / 版本 id 不一定是 MC 版本号：整合包实例叫「Fabulously Optimized」「RLCraft」，
 * 直接用 id 解析主版本号会得到 0，所有按 26.x 门控的逻辑随之失效。
 *
 * 真机证据（反馈 d9e32afa6eff29ec9f，1.2.7，26.2 Fabulously Optimized）：
 * ```
 *   versionId=Fabulously Optimized
 *   [8/9 JVM启动] 非 arm64/26.x：跳过 Vulkan 环境注入
 * ```
 * 设备是 arm64、版本是 26.2，却被判定成「非 26.x」，Vulkan 环境（驱动路径 / vkshim）
 * 一项都没注入，游戏回落到 gl4es 的 OpenGL 3.1，Sodium 着色器编译失败后 SIGSEGV。
 * 反馈 14cfa79e635977f00f（1.7.8，26.x 整合包）：同一根因导致 Vulkan 环境未注入，
 * 原生层默认走 Turnip，26.3 整合包报 `No supported graphics backend was found`。
 *
 * 字段优先级按版本 json 的实际格式排列：
 * 1. `patches[0].version`（安装器保存的未解析版本 JSON 只在这里有游戏版本）
 * 2. `clientVersion`（PCL 导出整合包）
 * 3. `launchFor.infos[name == "Minecraft"].version`（部分启动器写入的实例信息）
 * 4. `libraries` 里的 `net.minecraft:client:<ver>` / `net.minecraft:server:<ver>`
 * 5. 沿 `inheritsFrom` 继承链读取父版本 json 的同一组字段
 * 6. 版本 id 的加载器命名规则（OptiFine / Forge / Fabric / Quilt / 快照 / 版本号片段）
 */
object McVersionResolver {

    private const val VERSION_PATTERN = """(\d+\.\d+\.\d+|\d+\.\d+|\d{2}w\d{2}[a-z])"""

    // "1.20.4-OptiFine_HD_U_I7_pre3"       -> 1.20.4
    private val OPTIFINE_ID_REGEX = Regex("""$VERSION_PATTERN-OptiFine""")
    // "1.20.2-forge-48.1.0"                -> 1.20.2
    private val FORGE_REGEX = Regex("""$VERSION_PATTERN-forge""")
    // "1.7.10-Forge10.13.4.1614-1.7.10"    -> 1.7.10
    private val FORGE_OLD_REGEX = Regex("""^$VERSION_PATTERN-(Forge[\d.]*)-mc\d+""")
    // "fabric-loader-0.15.7-1.20.4"        -> 1.20.4
    private val FABRIC_REGEX = Regex("""fabric-loader-[\w.-]+-$VERSION_PATTERN""")
    // "quilt-loader-0.23.1-1.20.4"         -> 1.20.4
    private val QUILT_REGEX = Regex("""quilt-loader-[\w.-]+-$VERSION_PATTERN""")

    private val LOADER_DETECTORS = listOf<(String) -> String?>(
        { id -> OPTIFINE_ID_REGEX.find(id)?.groupValues?.get(1) },
        { id -> FORGE_REGEX.find(id)?.groupValues?.get(1) },
        { id -> FORGE_OLD_REGEX.find(id)?.groupValues?.get(1) },
        { id -> FABRIC_REGEX.find(id)?.groupValues?.get(1) },
        { id -> QUILT_REGEX.find(id)?.groupValues?.get(1) }
    )

    private val VERSION_TOKEN = Regex("""$VERSION_PATTERN""")

    /** 最多走 6 层继承，避免异常的 inheritsFrom 环导致死循环 */
    private const val MAX_DEPTH = 6

    fun resolve(gameDir: File, versionId: String): String? {
        val visited = LinkedHashSet<String>()
        val chainIds = ArrayList<String>()
        var current = versionId
        while (current.isNotBlank() && visited.size < MAX_DEPTH && visited.add(current)) {
            chainIds.add(current)
            val json = readVersionJson(gameDir, current)
            if (json != null) {
                extractFromJson(json)?.let { return it }
                val parent = json.stringField("inheritsFrom")
                if (parent != null && parent != current) {
                    current = parent
                    continue
                }
                val id = json.stringField("id")
                if (id != null && id != current) {
                    current = id
                    continue
                }
            }
            break
        }
        // 继承链与版本 id 里的版本号兜底：先按加载器命名规则，再取第一段版本号
        for (id in chainIds) {
            LOADER_DETECTORS.firstNotNullOfOrNull { it(id) }?.let { return it }
        }
        for (id in chainIds) {
            VERSION_TOKEN.find(id)?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    /** 主版本号（"26.2" → 26，"1.21.1" → 1）；无法解析返回 0 */
    fun major(version: String?): Int {
        val text = version?.trim().orEmpty()
        if (text.isEmpty()) return 0
        return text.split('.')
            .firstOrNull()
            ?.takeWhile { it.isDigit() }
            ?.toIntOrNull()
            ?: 0
    }

    /** 按字段优先级从单个版本 json 提取游戏版本 */
    private fun extractFromJson(json: JsonObject): String? {
        // 合并型版本 json：patches[0] 是 game 补丁，version 为真实 MC 版本
        val patches = json.getAsJsonArray("patches")
        if (patches != null && patches.size() > 0) {
            val first = patches[0]
            if (first != null && first.isJsonObject) {
                first.asJsonObject.stringField("version")?.let { return it }
            }
        }

        // 部分启动器导出的整合包把游戏版本写在 clientVersion
        json.stringField("clientVersion")?.let { return it }

        // 实例信息：launchFor.infos 里 name == "Minecraft" 的 version
        val launchFor = json.get("launchFor")
        if (launchFor != null && launchFor.isJsonObject) {
            val infos = launchFor.asJsonObject.getAsJsonArray("infos")
            if (infos != null) {
                for (info in infos) {
                    if (info == null || !info.isJsonObject) continue
                    val obj = info.asJsonObject
                    if (obj.stringField("name") == "Minecraft") {
                        obj.stringField("version")?.let { return it }
                    }
                }
            }
        }

        // 从 net.minecraft:client / server 库取版本
        val libraries = json.getAsJsonArray("libraries")
        if (libraries != null) {
            for (lib in libraries) {
                if (lib == null || !lib.isJsonObject) continue
                val name = lib.asJsonObject.stringField("name") ?: continue
                val parts = name.split(":")
                if (parts.size >= 3 && parts[0] == "net.minecraft" &&
                    (parts[1] == "client" || parts[1] == "server")
                ) {
                    parts[2].takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        }
        return null
    }

    private fun JsonObject.stringField(name: String): String? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive) return null
        return runCatching { element.asString }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun readVersionJson(gameDir: File, id: String): JsonObject? =
        runCatching {
            val dir = File(File(gameDir, "versions"), id)
            val direct = File(dir, "$id.json")
            val file = if (direct.isFile && direct.length() > 0) direct else {
                dir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
                    ?.singleOrNull()
                    ?.takeIf { it.length() > 0 }
            } ?: return@runCatching null
            JsonParser.parseString(file.readText()).asJsonObject
        }.getOrNull()
}
