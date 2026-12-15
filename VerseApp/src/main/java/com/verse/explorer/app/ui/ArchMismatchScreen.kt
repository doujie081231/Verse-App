package com.verse.explorer.app.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.BuildConfig
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 启动架构校验：
 *
 * 只按单一 ABI 打包时（发布包只出 arm64），用户如果从错误渠道拿到不匹配的包
 * （例如 32 位老设备装了 arm64 包），原生库根本加载不起来，旧表现是启动黑屏、
 * 闪退或一堆看不懂的 UnsatisfiedLinkError。这里在进入引导/解压运行时之前先比对
 * APK 架构与设备 ABI，不匹配就停在这一页，说清楚该换哪个包，而不是让用户猜。
 */
object ArchCompatibility {

    /** 把 Gradle 的 arch 名（arm64/arm/x86_64/x86/all）与设备 ABI 统一成同一套名称 */
    fun normalizeArch(value: String): String = when (value.trim().lowercase()) {
        "arm64-v8a", "aarch64", "arm64" -> "arm64"
        "armeabi-v7a", "armeabi", "arm" -> "arm"
        "x86_64", "x64" -> "x86_64"
        "x86", "i686", "i386" -> "x86"
        "all", "universal", "" -> "all"
        else -> value.trim().lowercase()
    }

    /** 设备主 ABI 对应的架构名；取不到时返回 null（不拦截，避免误伤） */
    fun deviceArch(): String? = Build.SUPPORTED_ABIS?.firstOrNull()?.let(::normalizeArch)

    fun deviceAbiLabel(): String = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "未知" }

    fun apkArchLabel(): String = normalizeArch(BuildConfig.BUILD_ARCH)

    /**
     * 是否可以在这台设备上运行：
     * - universal / all 包一律放行；
     * - 架构一致直接放行；
     * - 32 位 arm 包可以跑在 arm64 设备上（系统自带 ABI 兼容层），反过来不行。
     */
    fun isCompatible(apkArch: String = BuildConfig.BUILD_ARCH, device: String? = deviceArch()): Boolean {
        val target = normalizeArch(apkArch)
        if (target == "all") return true
        val deviceArch = device ?: return true
        if (target == deviceArch) return true
        return target == "arm" && deviceArch == "arm64"
    }

    /** 给用户看的渠道建议：这个设备应该下载哪种包 */
    fun recommendedPackage(device: String? = deviceArch()): String = when (device) {
        "arm64" -> "arm64-v8a"
        "arm" -> "armeabi-v7a"
        "x86_64" -> "x86_64"
        "x86" -> "x86"
        else -> "通用"
    }
}

@Composable
fun ArchMismatchScreen(onExit: () -> Unit) {
    BackHandler { onExit() }
    val apkArch = ArchCompatibility.apkArchLabel()
    val deviceArch = ArchCompatibility.deviceArch() ?: "未知"
    val deviceAbi = ArchCompatibility.deviceAbiLabel()
    val recommended = ArchCompatibility.recommendedPackage()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .padding(24.dp),
            shape = RoundedCornerShape(16.dp),
            color = VerseColors.PcBgCard,
            border = androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = VerseColors.PcOrange,
                    modifier = Modifier.size(42.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "这个安装包与设备架构不匹配",
                    color = VerseColors.PcTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "当前安装包只包含 $apkArch 架构的运行库，而这台设备是 $deviceArch（$deviceAbi）架构，内置的 Java 运行时与图形库无法加载，继续启动只会闪退。",
                    color = VerseColors.PcTextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, VerseColors.PcBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ArchInfoRow("安装包架构", apkArch)
                    ArchInfoRow("设备架构", "$deviceArch（$deviceAbi）")
                    ArchInfoRow("建议下载", recommended)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "请到发布页重新下载对应设备架构的 APK，直接覆盖安装即可，账号、版本与存档都会保留。",
                    color = VerseColors.PcTextMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onExit,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VerseColors.PcAccent,
                        contentColor = VerseColors.PcAccentText
                    )
                ) {
                    Text("退出应用", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ArchInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = VerseColors.PcTextMuted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                color = VerseColors.PcTextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
