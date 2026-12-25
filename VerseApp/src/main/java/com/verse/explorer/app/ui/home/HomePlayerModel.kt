package com.verse.explorer.app.ui.home

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.verse.explorer.app.player.ArmModel
import com.verse.explorer.app.player.PlayerAnimation
import com.verse.explorer.app.player.PlayerModelView
import com.verse.explorer.app.player.PlayerTapReaction
import com.verse.explorer.core.account.Account

/** 主页模型默认偏航角：露出正脸并略微侧身 */
private val HOME_MODEL_YAW = Math.toRadians(35.0).toFloat()

/**
 * 头像卡片内的玩家三维模型：
 * 透明底直接叠在页面背景上，不绘制卡片表面；
 * 水平拖动时切换行走动画并让目光跟随指针，松手恢复待机；
 * 不注册点按手势，点击、双击与长按拖动全部交给外层卡片统一处理。
 *
 * 皮肤/披风由外层（卡片）经 [PlayerSkinLoader] 预加载并传入：
 * 只在皮肤字节就绪后才组合本组件，避免首帧先用默认史蒂夫模型闪一下。
 */
@Composable
fun AccountModelContent(
    account: Account?,
    skinBytes: ByteArray?,
    capeBytes: ByteArray? = null,
    modifier: Modifier = Modifier,
    dragYaw: Boolean = true
) {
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
