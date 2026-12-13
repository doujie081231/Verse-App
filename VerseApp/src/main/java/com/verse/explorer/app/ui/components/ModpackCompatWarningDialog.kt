package com.verse.explorer.app.ui.components

import androidx.compose.runtime.Composable

/**
 * 整合包安装前的兼容性提示（文案对齐 ZL2 `download_modpack_warning1~3`）。
 *
 * 整合包绝大多数为桌面端制作：模组、渲染与内存假设都按 PC 来，手机上启动时
 * 崩溃往往发生在模组/引擎内部，启动器层面解决不了。这里只做一次明确告知，
 * 不阻塞用户继续安装（与 ZL2 行为一致：确认即装，取消则放弃）。
 */
@Composable
fun ModpackCompatWarningDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    VerseAlertDialog(
        title = "整合包兼容性提示",
        message = "在安装前，您需要理解，绝大多数整合包都是为电脑端制作的，" +
            "当您尝试启动时会有极大概率出现崩溃或是其他问题，" +
            "这往往不是在启动器层面上能够解决的问题。\n\n" +
            "您需要自己了解相关知识后尝试自己解决，或是寻求其他人帮忙。\n\n" +
            "注：启动器开发者通常不会受理整合包带来的任何问题。",
        confirmText = "仍要安装",
        dismissText = "取消",
        onConfirm = onConfirm,
        onDismiss = onDismiss
    )
}
