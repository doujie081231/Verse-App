package com.verse.explorer.app.ui.components.effects

import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.revenuecat.placeholder.PlaceholderDefaults
import com.revenuecat.placeholder.placeholder
import com.skydoves.balloon.BalloonAnimation
import com.skydoves.balloon.compose.Balloon
import com.skydoves.balloon.compose.rememberBalloonBuilder
import com.skydoves.cloudy.cloudy
import com.skydoves.orbital.Orbital
import com.skydoves.orbital.animateTransformation
import com.skydoves.orbital.rememberContentWithOrbitalScope
import com.verse.explorer.app.ui.theme.VerseColors
import dev.muazkadan.rivecmp.CustomRiveAnimation
import dev.muazkadan.rivecmp.RiveCompositionSpec
import dev.muazkadan.rivecmp.rememberRiveComposition
import dev.muazkadan.rivecmp.utils.ExperimentalRiveCmpApi
import dev.piotrprus.particleemitter.CanvasEmitterConfig
import dev.piotrprus.particleemitter.CanvasParticleEmitter
import dev.piotrprus.particleemitter.ParticleShape
import io.github.sagar_viradiya.rememberKoreography
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import net.engawapg.lib.zoomable.rememberZoomState
import net.engawapg.lib.zoomable.zoomable

/**
 * 界面动效组件集合：把已接入的第三方动效库封装成可在各页面直接使用的 Composables。
 * 所有组件统一受 [LocalVerseMotionEnabled]（设置页「界面动效」总开关 + 系统动画倍率）控制，
 * 关闭时不渲染动效也不占用动画帧。
 */

// ===================== Lottie（airbnb/lottie-compose）=====================

/** 呼吸星点 Lottie：内置 JSON，不依赖外部资源文件 */
@Composable
fun VerseLottieBreath(modifier: Modifier = Modifier) {
    if (!isVerseMotionEnabled()) return
    val composition by rememberLottieComposition(
        LottieCompositionSpec.JsonString(VERSE_LOTTIE_BREATH_JSON)
    )
    val anim by animateLottieCompositionAsState(
        composition = composition,
        iterations = LottieConstants.IterateForever
    )
    val comp = composition
    if (comp != null) {
        LottieAnimation(
            composition = comp,
            progress = { anim },
            modifier = modifier
        )
    }
}

// ===================== Rive（muazkadan/Rive-CMP）=====================

/** 品牌 Rive 动画（assets/rive/explorer.riv，来自 Rive 官方开源示例仓库） */
@OptIn(ExperimentalRiveCmpApi::class)
@Composable
fun VerseRiveMark(modifier: Modifier = Modifier) {
    if (!isVerseMotionEnabled()) return
    val context = LocalContext.current
    val composition by rememberRiveComposition {
        val bytes = runCatching {
            context.assets.open("rive/explorer.riv").use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) RiveCompositionSpec.byteArray(ByteArray(0))
        else RiveCompositionSpec.byteArray(bytes)
    }
    val comp = composition
    if (comp != null) {
        CustomRiveAnimation(modifier = modifier, composition = comp)
    }
}

// ===================== 粒子（PiotrPrus/ParticleEmitter）=====================

/** 低密度星尘粒子背景：只做氛围点缀，不拦截触摸 */
@Composable
fun VerseStarDust(modifier: Modifier = Modifier) {
    if (!isVerseMotionEnabled()) return
    CanvasParticleEmitter(
        modifier = modifier,
        config = CanvasEmitterConfig(
            particlePerSecond = 9,
            emitterCenter = DpOffset(220.dp, 150.dp),
            startRegionShape = CanvasEmitterConfig.Shape.OVAL,
            startRegionSize = DpSize(360.dp, 200.dp),
            particleShapes = listOf(ParticleShape.Circle),
            lifespanRange = 2800..4600,
            fadeOutTime = 1400..2200,
            scaleTime = 1200..2000,
            colors = listOf(
                Color(0xFFE8D5D5).copy(alpha = 0.55f),
                Color.White.copy(alpha = 0.45f)
            ),
            particleSizes = listOf(DpSize(2.dp, 2.dp), DpSize(4.dp, 4.dp)),
            spread = 0..360,
            blendMode = BlendMode.Screen,
            initialForce = 4..14
        )
    )
}

// ===================== 模糊（skydoves/Cloudy）=====================

/**
 * 自身内容模糊光晕。Cloudy 的 RenderEffect 路径需要 Android 12（API 31）以上，
 * 低版本直接原样返回，不影响界面。
 */
@Composable
fun Modifier.verseCloudyHalo(radius: Int = 28): Modifier {
    if (!isVerseMotionEnabled()) return this
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
    return this.cloudy(radius = radius)
}

// ===================== 编排（sagar-viradiya/koreography）=====================

/** 页面/卡片入场编排：透明度 + 上移 + 轻微缩放并行推进，受总开关控制 */
@Composable
fun Modifier.verseKoreographyEntry(delayMillis: Int = 0): Modifier {
    if (!isVerseMotionEnabled()) return this
    val scope = rememberCoroutineScope()
    val alpha = remember { Animatable(0f) }
    val offsetY = remember { Animatable(16f) }
    val scale = remember { Animatable(0.985f) }
    val koreography = rememberKoreography {
        parallelMoves {
            move(
                animatable = alpha,
                targetValue = 1f,
                animationSpec = tween(durationMillis = 420, delayMillis = delayMillis)
            )
            move(
                animatable = offsetY,
                targetValue = 0f,
                animationSpec = tween(durationMillis = 460, delayMillis = delayMillis)
            )
            move(
                animatable = scale,
                targetValue = 1f,
                animationSpec = tween(durationMillis = 460, delayMillis = delayMillis)
            )
        }
    }
    LaunchedEffect(Unit) { koreography.dance(scope = scope) }
    return this.graphicsLayer {
        this.alpha = alpha.value
        translationY = offsetY.value
        scaleX = scale.value
        scaleY = scale.value
    }
}

// ===================== 占位加载（RevenueCat/placeholder-compose）=====================

/** 给任意内容叠加占位闪光（加载中用），关闭总开关时无效果 */
@Composable
fun Modifier.versePlaceholder(enabled: Boolean): Modifier {
    if (!enabled) return this
    return this.placeholder(
        enabled = true,
        color = VerseColors.PcBgTertiary,
        highlight = PlaceholderDefaults.fade
    )
}

// ===================== 图片缩放 =====================

/** 可缩放大图（usuiat/Zoomable）：双击放大、双指缩放、拖动平移 */
@Composable
fun VerseZoomableAsyncImage(
    model: Any?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val zoomState = rememberZoomState()
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        onSuccess = { state -> zoomState.setContentSize(state.painter.intrinsicSize) },
        modifier = modifier.zoomable(zoomState)
    )
}

/** 可缩放内容修饰（saket/telephoto）：与 Zoomable 用在不同的查看场景 */
@Composable
fun Modifier.verseTelephotoZoom(): Modifier {
    val zoomState = rememberZoomableState()
    return this.zoomable(zoomState)
}

// ===================== 气泡提示（skydoves/Balloon）=====================

/**
 * 带弹性气泡提示的锚点包装：内容拿到 [show] 回调，点击时显示气泡；
 * 例如图标按钮的说明文字。
 */
@Composable
fun VerseBalloonHint(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable (show: () -> Unit) -> Unit
) {
    val builder = rememberBalloonBuilder {
        setArrowSize(10)
        setArrowPosition(0.5f)
        setCornerRadius(10f)
        setBackgroundColor(VerseColors.PcBgSecondary.toArgb())
        setBalloonAnimation(BalloonAnimation.ELASTIC)
        setDismissWhenClicked(true)
    }
    Balloon(
        modifier = modifier,
        builder = builder,
        balloonContent = {
            Text(
                text = text,
                color = VerseColors.PcTextPrimary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    ) { window ->
        content { window.showAlignTop() }
    }
}

// ===================== 动态形状转场（skydoves/Orbital）=====================

/**
 * 点击在两种尺寸间平滑变换的容器（Orbital animateTransformation）。
 * 用作品牌动画/卡片的展开收缩，总开关关闭时退化为固定尺寸。
 */
@Composable
fun VerseOrbitalToggle(
    modifier: Modifier = Modifier,
    collapsedSize: Dp = 72.dp,
    expandedSize: Dp = 112.dp,
    content: @Composable () -> Unit
) {
    if (!isVerseMotionEnabled()) {
        Box(modifier = modifier.size(collapsedSize), contentAlignment = Alignment.Center) { content() }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val spec = remember {
        SpringSpec<IntSize>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 220f)
    }
    val mark = rememberContentWithOrbitalScope {
        Box(
            modifier = Modifier
                .size(if (expanded) expandedSize else collapsedSize)
                .animateTransformation(this, spec),
            contentAlignment = Alignment.Center
        ) { content() }
    }
    Orbital(
        modifier = modifier.clickable { expanded = !expanded }
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { mark() }
    }
}

// ===================== 内置最小 Lottie JSON =====================

/** 呼吸圆点：1 秒一次缩放循环（airbnb Lottie 格式） */
internal const val VERSE_LOTTIE_BREATH_JSON = """
{"v":"5.5.7","fr":30,"ip":0,"op":60,"w":100,"h":100,"nm":"breath","ddd":0,"assets":[],"layers":[
{"ddd":0,"ind":1,"ty":4,"nm":"dot","sr":1,
"ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":0},"p":{"a":0,"k":[50,50,0]},"a":{"a":0,"k":[0,0,0]},
"s":{"a":1,"k":[{"t":0,"s":[90,90,100],"e":[150,150,100],"i":{"x":[0.5],"y":[1]},"o":{"x":[0.5],"y":[0]}},
{"t":30,"s":[150,150,100],"e":[90,90,100],"i":{"x":[0.5],"y":[1]},"o":{"x":[0.5],"y":[0]}},
{"t":60,"s":[90,90,100]}]}},
"ao":0,"shapes":[{"ty":"el","p":{"a":0,"k":[0,0]},"s":{"a":0,"k":[48,48]},"nm":"e"},
{"ty":"fl","c":{"a":0,"k":[0.34,0.45,0.98,1]},"o":{"a":0,"k":100},"r":1,"nm":"f"}],
"ip":0,"op":60,"st":0,"bm":0}]}
"""
