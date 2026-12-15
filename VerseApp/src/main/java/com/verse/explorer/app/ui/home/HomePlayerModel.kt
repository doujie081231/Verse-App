package com.verse.explorer.app.ui.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.verse.explorer.app.player.ArmModel
import com.verse.explorer.app.player.PlayerAnimation
import com.verse.explorer.app.player.PlayerModelView
import com.verse.explorer.app.player.PlayerSkinLoader
import com.verse.explorer.app.player.PlayerTapReaction
import com.verse.explorer.core.account.Account
import kotlin.math.PI

/** 主页模型卡片的默认偏航角：露出正脸并略微侧身 */
private val HOME_MODEL_YAW = Math.toRadians(35.0).toFloat()

/**
 * 主页玩家模型卡片内容：直接嵌入主页卡片网格，
 * 随账号切换刷新皮肤与披风，模型始终待机并响应点按互动。
 * 卡片本身由网格提供长按拖动与缩放反馈。
 */
@Composable
fun PlayerModelCardContent(account: Account?) {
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
    val arm = if (account?.skinModel.equals("slim", ignoreCase = true)) ArmModel.Slim else null

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        PlayerModelView(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            skin = skinBytes,
            cape = capeBytes,
            arm = arm,
            yaw = HOME_MODEL_YAW,
            animation = PlayerAnimation.Idle,
            tapReaction = PlayerTapReaction.Interact,
            dragYaw = false,
            superSample = 1.5f
        )
    }
}
