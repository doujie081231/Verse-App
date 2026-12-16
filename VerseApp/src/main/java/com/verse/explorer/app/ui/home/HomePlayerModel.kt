package com.verse.explorer.app.ui.home

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.verse.explorer.app.player.ArmModel
import com.verse.explorer.app.player.PlayerAnimation
import com.verse.explorer.app.player.PlayerModelView
import com.verse.explorer.app.player.PlayerSkinLoader
import com.verse.explorer.app.player.PlayerTapReaction
import com.verse.explorer.core.account.Account

/** 主页模型默认偏航角：露出正脸并略微侧身 */
private val HOME_MODEL_YAW = Math.toRadians(35.0).toFloat()

/**
 * 头像卡片内的玩家三维模型：
 * 透明底直接叠在页面背景上，不绘制卡片表面；
 * 水平拖动时切换行走动画并让目光跟随指针，松手恢复待机；
 * 不注册点按手势，点击、双击与长按拖动全部交给外层卡片统一处理。
 */
@Composable
fun AccountModelContent(
    account: Account?,
    modifier: Modifier = Modifier,
    dragYaw: Boolean = true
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
    val arm = if (account?.skinModel.equals("slim", ignoreCase = true)) ArmModel.Slim else null

    PlayerModelView(
        modifier = modifier
            .fillMaxSize()
            .padding(4.dp),
        skin = skinBytes,
        cape = capeBytes,
        arm = arm,
        yaw = HOME_MODEL_YAW,
        animation = PlayerAnimation.Idle,
        tapReaction = PlayerTapReaction.None,
        dragYaw = dragYaw,
        superSample = 1.5f
    )
}
