package com.verse.explorer.app.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * 在初始事件阶段旁路观察双击手势：不消费任何事件，不影响子组件原有的
 * 点按、拖拽与长按交互；两次点按间隔不超过 [DOUBLE_TAP_INTERVAL_MS]
 * 且落点接近时触发回调。
 */
@Composable
fun Modifier.observeDoubleTap(
    enabled: Boolean = true,
    onDoubleTap: () -> Unit
): Modifier {
    val callback by rememberUpdatedState(onDoubleTap)
    if (!enabled) return this
    return this.pointerInput(Unit) {
        awaitPointerEventScope {
            val intervalMs = 300L
            val slopPx = 80.dp.toPx()
            val touchSlop = viewConfiguration.touchSlop
            var lastTapTime = 0L
            var lastTapPos = Offset.Zero
            var downPos: Offset? = null
            var moved = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) {
                    downPos = null
                    moved = false
                    lastTapTime = 0L
                    continue
                }
                val change = event.changes.firstOrNull() ?: continue
                when {
                    !change.previousPressed && change.pressed -> {
                        downPos = change.position
                        moved = false
                    }
                    change.pressed -> {
                        val down = downPos
                        if (down != null && (change.position - down).getDistance() > touchSlop) {
                            moved = true
                        }
                    }
                    change.previousPressed && !change.pressed -> {
                        val upPos = change.position
                        if (!moved && downPos != null) {
                            val now = SystemClock.uptimeMillis()
                            val withinInterval = lastTapTime != 0L && now - lastTapTime in 0..intervalMs
                            if (withinInterval && (upPos - lastTapPos).getDistance() <= slopPx) {
                                lastTapTime = 0L
                                callback()
                            } else {
                                lastTapTime = now
                                lastTapPos = upPos
                            }
                        }
                        downPos = null
                        moved = false
                    }
                }
            }
        }
    }
}
