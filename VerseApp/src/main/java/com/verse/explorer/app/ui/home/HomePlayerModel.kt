package com.verse.explorer.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.player.ArmModel
import com.verse.explorer.app.player.PlayerAnimation
import com.verse.explorer.app.player.PlayerModelView
import com.verse.explorer.app.player.PlayerSkinLoader
import com.verse.explorer.app.player.PlayerTapReaction
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.core.account.Account
import kotlin.math.PI

/**
 * 主页玩家模型展示层：全屏渐变底板 + 当前账号的 3D 模型。
 * 缩放与淡入淡出由 [progress] 驱动（0=收起，1=完全展开），
 * 模型可水平拖动旋转，拖动期间自带行走与注视反馈。
 */
@Composable
fun HomePlayerModelOverlay(
    account: Account?,
    progress: () -> Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val skinBytes by produceState<ByteArray?>(
        initialValue = null,
        account?.id, account?.skinFile, account?.skinUrl, account?.type, account?.uuid
    ) {
        value = PlayerSkinLoader.loadSkin(context, account)
    }
    val capeBytes by produceState<ByteArray?>(
        initialValue = null,
        account?.id, account?.capeUrl
    ) {
        value = PlayerSkinLoader.loadCape(context, account)
    }
    val currentProgress by rememberUpdatedState(progress)

    val arm = if (account?.skinModel.equals("slim", ignoreCase = true)) ArmModel.Slim else null

    Box(
        modifier = modifier
            .graphicsLayer {
                val p = currentProgress()
                val scale = 0.55f + 0.45f * p
                scaleX = scale
                scaleY = scale
                alpha = p.coerceIn(0f, 1f)
            }
            .background(
                Brush.verticalGradient(
                    listOf(
                        VerseColors.McDarkBg.copy(alpha = 0.96f),
                        VerseColors.McBg.copy(alpha = 0.98f)
                    )
                )
            )
            // 拦截落到底板上的点按，避免穿透到下层主页卡片
            .pointerInput(Unit) {
                detectTapGestures(onTap = {})
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.78f)
                .fillMaxHeight(0.66f)
        ) {
            PlayerModelView(
                modifier = Modifier.fillMaxSize(),
                skin = skinBytes,
                cape = capeBytes,
                arm = arm,
                yaw = Math.toRadians(35.0).toFloat(),
                animation = PlayerAnimation.Idle,
                tapReaction = PlayerTapReaction.Interact,
                dragYaw = true,
                superSample = 1.5f
            )
        }
        Text(
            text = "拖动旋转 · 双击返回",
            color = VerseColors.PcTextSecondary.copy(alpha = 0.75f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 34.dp)
        )
    }
}
