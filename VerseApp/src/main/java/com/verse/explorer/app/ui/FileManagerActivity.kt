package com.verse.explorer.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import com.verse.explorer.app.applyWindowDisplayMode
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.ui.filemanager.FmPage
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.VerseExplorerTheme
import com.verse.explorer.core.data.SettingsRepository
import java.io.File

/**
 * 内置文件管理页面（参照 ZL2 的 FileManagerActivity）。
 *
 * 做成独立 Activity 而不是对话框：文件管理天然是「一层层进目录」的页面式操作，
 * 需要全屏列表、跟着系统返回键一路退回、横竖屏切换不丢状态。
 * 路径通过 Intent 传字符串（File 不可序列化到 Intent）。
 *
 * 窗口显示模式与启动器保持一致：按「启动器全屏」「忽略刘海」两个设置应用，
 * 否则从启动器进来会突然多出一条状态栏，看起来像没铺满。
 */
class FileManagerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "文件管理"
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrBlank()) {
            finish()
            return
        }

        // 与启动器一致：常亮 + 按设置决定是否沉浸全屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyDisplayMode()

        // 独立 Activity 也要保证主题/刘海状态是已加载的（进程重建后可能直接恢复到本页）
        runCatching {
            DisplayNotch.load()
            VersePersonalization.load(applicationContext)
            VerseColors.customAccent = SettingsRepository.getThemeAccent()
                .takeIf { it.isNotEmpty() }
                ?.let { Color(android.graphics.Color.parseColor("#$it")) }
        }

        VerseLogger.info("打开文件管理：$path", "FileManager")

        setContentView(ComposeView(this).apply {
            setContent {
                VerseExplorerTheme {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(VerseColors.PcBgPrimary)
                            // 底部状态栏（0 个文件夹 · N 个文件）贴着系统手势条，
                            // 手势条上方留出导航栏高度，避免文字被手势条压住
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .then(
                                if (DisplayNotch.ignoreNotch || SettingsRepository.getLauncherFullScreen()) Modifier
                                else Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                            )
                    ) {
                        FmPage(
                            title = title,
                            startDir = File(path),
                            onExit = { finish() }
                        )
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        // 用户可能刚在设置里改了全屏/刘海开关，回到本页时重新应用
        applyDisplayMode()
    }

    private fun applyDisplayMode() {
        runCatching {
            applyWindowDisplayMode(
                this,
                SettingsRepository.getLauncherFullScreen(),
                SettingsRepository.getIgnoreNotch()
            )
        }.onFailure {
            VerseLogger.warn("文件管理窗口模式应用失败：${it.message}", "FileManager")
        }
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private const val EXTRA_TITLE = "title"

        /** 打开某目录的文件管理页。非 Activity 的 Context 也能直接调。 */
        fun start(context: Context, startDir: File, title: String = "文件夹") {
            val intent = Intent(context, FileManagerActivity::class.java).apply {
                putExtra(EXTRA_PATH, startDir.absolutePath)
                putExtra(EXTRA_TITLE, title)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }.onFailure {
                toast(context, "无法打开文件管理：${it.message}")
            }
        }
    }
}
