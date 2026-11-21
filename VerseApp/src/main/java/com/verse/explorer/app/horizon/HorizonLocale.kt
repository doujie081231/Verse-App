package com.verse.explorer.app.horizon

import android.content.Context
import java.io.File

/**
 * Rust 版（Horizon）的游戏语言：默认中文。
 *
 * Horizon 的界面文案来自两处：
 * - 自己的 `assets/horizon/lang/<code>.json`（内置 70 多种语言，含 `zh_cn`）
 * - 原版资源包里的 `assets/minecraft/lang/<code>.json`（setup 阶段从客户端 jar 里复制过去）
 *
 * 语言只由游戏目录下的 `options.txt` 的 `lang` 键决定（引擎 `game/options.rs` 里
 * `"lang" => load_language(...)`，缺省 `en_us`）。所以中文不需要改引擎，
 * 把这一行写成 `lang:zh_cn` 即可，游戏内菜单和设置页都会跟着切换。
 */
object HorizonLocale {

    const val CHINESE = "zh_cn"

    private const val PREFS = "horizon_state"
    private const val KEY_APPLIED_VERSION = "zh_locale_applied_vc"

    /** 游戏目录下的 options.txt */
    private fun optionsFile(context: Context): File =
        File(HorizonPrep.home(context), "options.txt")

    /**
     * 首次启动（或每次版本更新后）把游戏语言设成中文。
     *
     * 每个 versionCode 只强制一次：用户之后在游戏里手动改成别的语言，不会每次开 App 又被改回来；
     * 但升级到新版本时仍会再对齐一次（新装的用户默认就是中文）。
     */
    fun ensureChinese(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val applied = prefs.getInt(KEY_APPLIED_VERSION, 0)
        if (applied == appVersionCode(context)) return
        runCatching {
            applyLanguage(context, CHINESE)
            prefs.edit().putInt(KEY_APPLIED_VERSION, appVersionCode(context)).apply()
            HorizonPrepLog.append(context, "游戏语言已设为 $CHINESE")
        }.onFailure {
            HorizonPrepLog.append(context, "设置游戏语言失败: ${it.message}")
        }
    }

    /**
     * 把 options.txt 的 `lang` 写成指定语言。
     *
     * 文件不存在时只写这一行——引擎对其余键都有默认值；存在时逐行替换，
     * 保留用户已有的其它设置（视距、按键、音量等），只动语言这一行。
     */
    fun applyLanguage(context: Context, code: String) {
        val file = optionsFile(context)
        file.parentFile?.mkdirs()
        applyLanguageToFile(file, code)
    }

    /** 纯文件逻辑（可单测）：替换或补上 lang 行，其余设置原样保留 */
    internal fun applyLanguageToFile(file: File, code: String) {
        if (!file.isFile) {
            file.writeText("lang:$code\n")
            return
        }

        val lines = file.readLines().toMutableList()
        var replaced = false
        for (i in lines.indices) {
            if (lines[i].trim().startsWith("lang:")) {
                lines[i] = "lang:$code"
                replaced = true
            }
        }
        if (!replaced) lines.add("lang:$code")

        // 原子落盘：先写临时文件再改名，避免写到一半被引擎读到半截内容
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(lines.joinToString("\n", postfix = "\n"))
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    /** 当前 options.txt 里的语言（没有则 null） */
    fun currentLanguage(context: Context): String? {
        val file = optionsFile(context)
        if (!file.isFile) return null
        return file.readLines()
            .firstOrNull { it.trim().startsWith("lang:") }
            ?.substringAfter("lang:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun appVersionCode(context: Context): Int = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    }.getOrDefault(0)
}
