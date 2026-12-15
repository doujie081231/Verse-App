package com.verse.explorer.app.player

import android.content.Context
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI

/** 拖动模型时的动画播放速度倍率 */
private const val DRAG_ANIMATION_SPEED = 1.2f

/**
 * 玩家模型预览的中介组件：内部组装控制器生命周期、皮肤与披风更新、
 * 点按反应与拖拽旋转（拖动时切换行走动画并让目光跟随指针）。
 */
@Composable
fun PlayerModelView(
    modifier: Modifier = Modifier,
    skin: ByteArray? = null,
    cape: ByteArray? = null,
    arm: ArmModel? = null,
    yaw: Float = 0f,
    animation: PlayerAnimation? = PlayerAnimation.Idle,
    animationSpeed: Float = 1f,
    tapReaction: PlayerTapReaction = PlayerTapReaction.Interact,
    dragYaw: Boolean = true,
    superSample: Float = 1.5f,
) {
    val context = LocalContext.current
    val controller = remember {
        val initialSkin = skin ?: PlayerSkinLoader.loadDefaultSkin(context, arm)
        runCatching { PlayerModelController(initialSkin, arm) }.getOrElse {
            PlayerModelController(PlayerSkinLoader.loadDefaultSkin(context, null), null)
        }
    }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }

    LaunchedEffect(controller, superSample) {
        controller.setSuperSample(superSample)
    }
    LaunchedEffect(controller, skin, arm) {
        val target = skin?.takeIf { PlayerSkinLoader.decodeBytes(it) }
            ?: PlayerSkinLoader.loadDefaultSkin(context, arm)
        controller.setSkin(target, arm)
    }
    LaunchedEffect(controller, cape) {
        controller.setCape(cape)
    }
    LaunchedEffect(controller, animation, animationSpeed) {
        if (animation != null) {
            controller.playAnimation(animation, animationSpeed)
        }
    }
    LaunchedEffect(controller, yaw) {
        controller.setModelYaw(yaw)
    }

    val dragModifier = if (dragYaw) {
        Modifier.pointerInput(controller, animation, animationSpeed) {
            detectDragGestures(
                onDragStart = { offset ->
                    // 拖动时切换为行走动画作为反馈，并让头部看向指针位置
                    controller.playAnimation(PlayerAnimation.Walking, DRAG_ANIMATION_SPEED)
                    controller.setGaze(Pair(offset.x, offset.y))
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    if (size.width > 0) {
                        // 整宽水平拖拽对应一整圈偏航
                        controller.rotateYaw(dragAmount.x / size.width * 2f * PI.toFloat())
                    }
                    controller.setGaze(Pair(change.position.x, change.position.y))
                },
                onDragEnd = {
                    controller.setGaze(null)
                    if (animation != null) {
                        controller.playAnimation(animation, animationSpeed)
                    } else {
                        controller.stopAnimation()
                    }
                },
                onDragCancel = {
                    controller.setGaze(null)
                    if (animation != null) {
                        controller.playAnimation(animation, animationSpeed)
                    } else {
                        controller.stopAnimation()
                    }
                }
            )
        }
    } else {
        Modifier
    }

    PlayerPreview(
        controller = controller,
        modifier = modifier.then(dragModifier),
        tapReaction = tapReaction
    )
}
