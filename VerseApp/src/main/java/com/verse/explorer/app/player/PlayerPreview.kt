package com.verse.explorer.app.player

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 点按模型命中时的反馈形式 */
enum class PlayerTapReaction {
    /** 无反馈 */
    None,
    /** 压扁脉冲 */
    Squash,
    /** 点击反应动画 */
    Interact
}

/**
 * 玩家模型预览组件：承载 TextureView 与渲染 surface 生命周期，
 * 处理点按命中反馈；拖拽手势由上层视图组合。
 */
@Composable
fun PlayerPreview(
    controller: PlayerModelController,
    modifier: Modifier = Modifier,
    tapReaction: PlayerTapReaction = PlayerTapReaction.Squash,
) {
    val gestureModifier = if (tapReaction != PlayerTapReaction.None) {
        Modifier.pointerInput(controller, tapReaction) {
            detectTapGestures(
                onPress = { offset ->
                    if (size.width > 0 && size.height > 0) {
                        controller.hitTest(
                            offset.x / size.width,
                            offset.y / size.height
                        ) { hit ->
                            if (hit) {
                                when (tapReaction) {
                                    PlayerTapReaction.Squash ->
                                        controller.squashTap(System.nanoTime() / 1_000_000_000f)
                                    PlayerTapReaction.Interact -> controller.playInteract()
                                    PlayerTapReaction.None -> Unit
                                }
                            }
                        }
                    }
                }
            )
        }
    } else {
        Modifier
    }

    var textureView by remember { mutableStateOf<TextureView?>(null) }
    AndroidView(
        modifier = modifier.then(gestureModifier),
        factory = { context ->
            TextureView(context).apply {
                isOpaque = false
                textureView = this
            }
        }
    )

    DisposableEffect(controller, textureView) {
        val view = textureView
        if (view == null) {
            onDispose { }
        } else {
            val listener = TextureLifecycle(controller)
            view.surfaceTextureListener = listener
            // 视图附着即渲染、分离即停止：窗口分离时宿主会废弃底层缓冲队列，
            // 该信号不依赖导航实现与生命周期分发，是停帧的最后防线。
            val attachStateListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val st = (v as? TextureView)?.surfaceTexture ?: return
                    listener.ensureAttached(st, v.width, v.height)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    controller.detachSurface()
                }
            }
            view.addOnAttachStateChangeListener(attachStateListener)
            // 视图复用时 SurfaceTexture 可能已就绪，直接补挂。
            view.surfaceTexture?.let { st ->
                listener.ensureAttached(st, view.width, view.height)
            }
            onDispose {
                view.removeOnAttachStateChangeListener(attachStateListener)
                view.surfaceTextureListener = null
                controller.detachSurface()
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, controller, textureView) {
        val observer = LifecycleEventObserver { _, event ->
            val view = textureView ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    controller.detachSurface()
                }
                Lifecycle.Event.ON_RESUME -> {
                    val st = view.surfaceTexture ?: return@LifecycleEventObserver
                    view.surfaceTextureListener?.let { listener ->
                        (listener as? TextureLifecycle)?.ensureAttached(
                            st, view.width, view.height
                        )
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}

private class TextureLifecycle(private val controller: PlayerModelController) :
    TextureView.SurfaceTextureListener {
    private var surface: Surface? = null

    fun ensureAttached(st: SurfaceTexture, width: Int, height: Int) {
        val existing = surface
        if (existing != null) {
            controller.attachSurface(existing, width, height)
        } else {
            Surface(st).let { wrapped ->
                surface = wrapped
                controller.attachSurface(wrapped, width, height)
            }
        }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        ensureAttached(st, width, height)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        controller.updateSurfaceSize(width, height)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        controller.detachSurface()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
}
