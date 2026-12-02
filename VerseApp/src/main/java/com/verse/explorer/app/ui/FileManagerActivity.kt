package com.verse.explorer.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.VerseExplorerTheme
import java.io.File

/**
 * 内置文件管理页面（参照 ZL2 的 FileManagerActivity）。
 *
 * 做成独立 Activity 而不是对话框：文件管理天然是「一层层进目录」的页面式操作，
 * 需要全屏列表、跟着系统返回键一路退回、横竖屏切换不丢状态。
 * 路径通过 Intent 传字符串（File 不可序列化到 Intent）。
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
        VerseLogger.info("打开文件管理：$path", "FileManager")
        setContentView(ComposeView(this).apply {
            setContent {
                VerseExplorerTheme {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(VerseColors.PcBgPrimary)
                    ) {
                        FileManagerPage(
                            title = title,
                            startDir = File(path),
                            onBack = { finish() }
                        )
                    }
                }
            }
        })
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
