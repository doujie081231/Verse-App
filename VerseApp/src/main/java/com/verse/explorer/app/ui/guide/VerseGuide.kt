package com.verse.explorer.app.ui.guide

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.theme.VerseColors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 首次使用引导（遮罩 + 挖洞 + 卡片）。
 *
 * 与常见引导库不同，这里不做跨层事件、不做滚动锚点重试：主页是固定卡片网格，
 * 锚点永远在一次组合内就位。锚点缺失（用户把卡片删了）时退化成屏幕居中的卡片，
 * 引导本身不阻断、不报错。
 */

/** 引导锚点 key。加新步骤时在这里补一个常量，并在目标控件上挂 [guideAnchor]。 */
object GuideAnchors {
    /** 主页账户卡片 */
    const val Account = "home_account"

    /** 主页版本选择卡片 */
    const val Version = "home_version"

    /** 主页启动卡片 */
    const val Launch = "home_launch"

    /** 顶部横向导航 */
    const val Nav = "top_nav"
}

/**
 * 锚点注册表：控件在布局阶段把自身在窗口中的位置写进来，遮罩按 key 挖洞。
 * 只在位置真的变了（超过半个像素）时才写状态，避免布局阶段反复触发重组。
 */
class GuideAnchorRegistry {

    internal val rects = mutableStateMapOf<String, Rect>()

    internal fun update(key: String, rect: Rect) {
        val old = rects[key]
        if (old != null &&
            abs(old.left - rect.left) < 0.5f &&
            abs(old.top - rect.top) < 0.5f &&
            abs(old.right - rect.right) < 0.5f &&
            abs(old.bottom - rect.bottom) < 0.5f
        ) {
            return
        }
        rects[key] = rect
    }
}

val LocalGuideAnchors = staticCompositionLocalOf<GuideAnchorRegistry?> { null }

/**
 * 把一个控件登记为引导锚点。
 *
 * 位置记的是窗口坐标（`positionInRoot`），遮罩层会自己减掉自身的根偏移，
 * 因此无论控件嵌在几层 Box / 有内边距，挖出来的洞都正好压在控件上。
 */
@Composable
fun Modifier.guideAnchor(key: String): Modifier {
    val registry = LocalGuideAnchors.current ?: return this
    return this.onGloballyPositioned { coordinates ->
        if (!coordinates.isAttached) return@onGloballyPositioned
        val position = coordinates.positionInRoot()
        registry.update(
            key,
            Rect(
                left = position.x,
                top = position.y,
                right = position.x + coordinates.size.width,
                bottom = position.y + coordinates.size.height
            )
        )
    }
}

/**
 * 引导的进程内控制：主页观察 [replayTick]，变化时重新拉起引导。
 * 目前只服务「长按主页左下角品牌标识重看」这一个入口（测试/演示够用）。
 */
object VerseGuideController {
    private var tick by mutableStateOf(0)

    val replayTick: Int get() = tick

    fun requestReplay() {
        tick++
    }
}

/** 引导进度：按「组版本号」持久化，版本号涨了老用户会再看一次。
 * 单独一份 SharedPreferences，不混进 SettingsRepository 的业务键。
 */
object VerseGuideProgress {

    /** 当前主页引导版本。改了步骤文案/顺序就把它 +1，老用户会重新看到 */
    const val HOME_VERSION = 1

    private const val PREFS = "verse_guide"
    private const val KEY_HOME = "home_version"

    fun isPlayed(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_HOME, 0) >= HOME_VERSION

    fun markPlayed(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_HOME, HOME_VERSION).apply()
    }

    /** 调试用：重置进度，下次进主页重新引导 */
    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_HOME).apply()
    }
}

/** 一步引导：anchor 为 null 表示不挖洞（欢迎卡/结束卡），卡片居中 */
data class GuideStep(
    val anchor: String?,
    val title: String,
    val text: String
)

/** 主页首次使用引导的步骤。顺序即展示顺序 */
val verseHomeGuideSteps: List<GuideStep> = listOf(
    GuideStep(
        anchor = null,
        title = "欢迎使用 Verse Explorer X",
        text = "主页由一张张卡片拼成：长按可以拖动位置，拖动边角可以缩放。下面用 4 步过一遍关键入口。"
    ),
    GuideStep(
        anchor = GuideAnchors.Account,
        title = "账号卡片",
        text = "点这里添加或切换 Minecraft 账号，微软登录和离线账号都在里面。"
    ),
    GuideStep(
        anchor = GuideAnchors.Version,
        title = "版本卡片",
        text = "这里显示当前要启动的版本。点它打开已安装列表，下载新版本去顶部的「资源」。"
    ),
    GuideStep(
        anchor = GuideAnchors.Launch,
        title = "启动游戏",
        text = "选好版本后点这里启动。Java 版和 Rust 版都从这个按钮进。"
    ),
    GuideStep(
        anchor = GuideAnchors.Nav,
        title = "顶部导航",
        text = "资源、联机、传输、账户、设置都在这里。模组、整合包、材质包、光影统一走「资源」。"
    )
)

/**
 * 引导遮罩。
 *
 * 结构：一层压暗遮罩（用 [BlendMode.Clear] 在离屏图层上挖洞）+ 一张说明卡片。
 * 点击遮罩任意位置前进，卡片上的「跳过」直接结束。
 */
@Composable
fun VerseGuideOverlay(
    steps: List<GuideStep>,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (steps.isEmpty()) return
    val registry = LocalGuideAnchors.current
    var index by rememberSaveable { mutableStateOf(0) }
    val safeIndex = index.coerceIn(0, steps.lastIndex)
    val step = steps[safeIndex]

    var originX by remember { mutableStateOf(0f) }
    var originY by remember { mutableStateOf(0f) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }

    // 入场淡入：遮罩直接出现会闪一下，压暗层和卡片一起淡入更顺
    var appeared by remember { mutableStateOf(false) }
    val fade by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "guideFade"
    )
    LaunchedEffect(Unit) { appeared = true }
    fun advance() {
        if (safeIndex >= steps.lastIndex) onFinish() else index = safeIndex + 1
    }

    BackHandler { onFinish() }

    val density = LocalDensity.current
    val gapPx = with(density) { 14.dp.toPx() }
    val padPx = with(density) { 16.dp.toPx() }
    val radiusPx = with(density) { 14.dp.toPx() }
    val borderPx = with(density) { 1.5.dp.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned {
                originX = it.positionInRoot().x
                originY = it.positionInRoot().y
            }
    ) {
        val containerW = constraints.maxWidth.toFloat()
        val containerH = constraints.maxHeight.toFloat()

        // 锚点换成遮罩层本地坐标；锚点没登记（卡片被删）时为 null
        val hole: Rect? = step.anchor
            ?.let { key -> registry?.rects?.get(key) }
            ?.let { rect ->
                Rect(
                    left = rect.left - originX,
                    top = rect.top - originY,
                    right = rect.right - originX,
                    bottom = rect.bottom - originY
                )
            }

        // 压暗层 + 挖洞（Clear 混合需要离屏图层，否则会把下面的内容一起擦掉）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { advance() }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(Color.Black.copy(alpha = 0.62f * fade))
                hole?.let { rect ->
                    drawRoundRect(
                        color = Color.Black,
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        blendMode = BlendMode.Clear
                    )
                    // 白色描边让洞有一个明确的边界，深色背景上也能看清
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.85f * fade),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = Stroke(width = borderPx)
                    )
                }
            }
        }

        val cardWidthPx = min(containerW - padPx * 2, with(density) { 400.dp.toPx() })
        val measuredW = if (cardSize.width > 0) cardSize.width.toFloat() else cardWidthPx

        // 卡片优先放在洞的下方，放不下就翻到上方；两者都放不下就贴屏幕顶/底。
        val cardX = if (hole == null) {
            (containerW - measuredW) / 2f
        } else {
            (hole.center.x - measuredW / 2f).coerceIn(
                padPx,
                (containerW - measuredW - padPx).coerceAtLeast(padPx)
            )
        }
        val cardY = if (hole == null) {
            (containerH - cardSize.height) / 2f
        } else {
            val below = hole.bottom + gapPx
            if (below + cardSize.height + padPx <= containerH) {
                below
            } else {
                (hole.top - gapPx - cardSize.height).coerceAtLeast(padPx)
            }
        }

        GuideCard(
            step = step,
            index = safeIndex,
            total = steps.size,
            onSkip = onFinish,
            onNext = { advance() },
            modifier = Modifier
                .width(with(density) { cardWidthPx.toDp() })
                .offset { IntOffset(cardX.roundToInt(), cardY.roundToInt()) }
                .onSizeChanged { cardSize = it }
                // 尺寸没测出来前先隐藏，避免卡片闪一下再归位
                .alpha(if (cardSize.width == 0) 0f else fade)
        )
    }
}

@Composable
private fun GuideCard(
    step: GuideStep,
    index: Int,
    total: Int,
    onSkip: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLast = index == total - 1
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(VerseColors.PcBgCard)
            .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(16.dp))
            // 卡片自身吞掉点击：否则点卡片空白处会穿透到下面的遮罩，直接翻到下一步
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {}
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Text(
            text = "第 ${index + 1} / $total 步",
            fontSize = 10.sp,
            color = VerseColors.PcTextMuted,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = step.title,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            color = VerseColors.PcTextPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = step.text,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = VerseColors.PcTextSecondary
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // 进度点
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                repeat(total) { i ->
                    Box(
                        modifier = Modifier
                            .size(if (i == index) 6.dp else 4.dp)
                            .clip(CircleShape)
                            .background(
                                if (i == index) VerseColors.PcAccent
                                else VerseColors.PcTextMuted.copy(alpha = 0.35f)
                            )
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "跳过",
                    fontSize = 12.sp,
                    color = VerseColors.PcTextMuted,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSkip() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    VerseColors.PcLaunchGradientStart,
                                    VerseColors.PcLaunchGradientEnd
                                )
                            )
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onNext() }
                        .padding(horizontal = 16.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = if (isLast) "开始使用" else "下一步",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcAccentText
                    )
                }
            }
        }
    }
}
