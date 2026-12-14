package com.verse.explorer.app.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.verse.explorer.app.data.LastMonthSponsors
import com.verse.explorer.app.data.MonthlySponsors
import com.verse.explorer.app.data.Sponsor
import com.verse.explorer.app.data.SponsorTier
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

// =====================================================================================
// 赞助星图
//
// 天图表现：纯黑底、真实星表、细星座线、
// 衬线小字，没有星云渐变 / 光晕拖尾 / 十字光芒。
//
// 交互是「天球」而不是「一张图」：手指拖动时整片天空绕着你转，松手还带惯性继续
// 转；双指改视场。数学上就是球面刚体旋转（方向余弦基）+ 球极平面投影（保角），
// 所以视场中心严格 1:1 跟手，边缘只拉伸、不撕裂，也不会有空白边。
//
// 赞助者不另造坐标：金额最高的几位依次吸附到视场内最亮的真实恒星上，
// 所以「那位赞助者的星」在天图上真的是一颗有编号、有坐标、有名字的星。
// =====================================================================================

private const val SKY_ASSET = "sky/sky.json"

/** 初始视场中心：猎户座一带，全天亮星最密的方向 */
private const val HOME_RA = 83.8f
private const val HOME_DEC = -1.2f

/** 视场半径（度）：zoom = 1 时的大小；越大看到的天空越多、每颗星越小 */
private const val FOV_BASE = 72f
private const val FOV_MIN = 12f
private const val FOV_MAX = 84f

private const val DEG_TO_RAD = (Math.PI / 180.0).toFloat()
private const val RAD_TO_DEG = (180.0 / Math.PI).toFloat()

/** 视场里的真实恒星。坐标存单位向量，球面旋转每帧直接在向量上做，不再预投影 */
private data class SkyStar(
    val ra: Float,
    val dec: Float,
    val mag: Float,
    val bv: Float,
    val name: String,
    val ux: Float,
    val uy: Float,
    val uz: Float
)

private data class ConstellationLabel(
    val name: String,
    val ux: Float,
    val uy: Float,
    val uz: Float
)

/** 一条星座连线，扁平存 xyz 三元组，避免每帧生成大量 Offset */
private class SkyLine(val points: FloatArray)

private data class SkyData(
    val stars: List<SkyStar>,
    val lines: List<SkyLine>,
    val constellations: List<ConstellationLabel>
)

/** 一位赞助者占住的那颗星 */
private data class SponsorStar(
    val sponsor: Sponsor,
    val tier: SponsorTier,
    val star: SkyStar
) {
    val key: String get() = "${sponsor.user.name}|${sponsor.time}|${sponsor.plan.id}"
}

// =====================================================================================
// 天图数据
// =====================================================================================

/** 赤道坐标 → 单位向量（x 指向春分点，z 指向北天极） */
private fun uxOf(ra: Float, dec: Float): Float {
    val d = dec * DEG_TO_RAD
    val a = ra * DEG_TO_RAD
    return cos(d) * cos(a)
}

private fun uyOf(ra: Float, dec: Float): Float {
    val d = dec * DEG_TO_RAD
    val a = ra * DEG_TO_RAD
    return cos(d) * sin(a)
}

private fun uzOf(dec: Float): Float = sin(dec * DEG_TO_RAD)

private fun loadSky(context: Context): SkyData? = runCatching {
    val body = context.applicationContext.assets
        .open(SKY_ASSET).bufferedReader().use { it.readText() }
    val root = JSONObject(body)

    val starsArr = root.getJSONArray("stars")
    val stars = ArrayList<SkyStar>(starsArr.length())
    for (i in 0 until starsArr.length()) {
        val item = starsArr.getJSONArray(i)
        val ra = item.getDouble(0).toFloat()
        val dec = item.getDouble(1).toFloat()
        stars += SkyStar(
            ra = ra,
            dec = dec,
            mag = item.getDouble(2).toFloat(),
            bv = if (item.length() > 3) item.getDouble(3).toFloat() else 0.6f,
            name = if (item.length() > 4) item.getString(4) else "",
            ux = uxOf(ra, dec),
            uy = uyOf(ra, dec),
            uz = uzOf(dec)
        )
    }
    stars.sortBy { it.mag }

    val linesArr = root.optJSONArray("lines")
    val lines = ArrayList<SkyLine>(linesArr?.length() ?: 0)
    if (linesArr != null) {
        for (i in 0 until linesArr.length()) {
            val seg = linesArr.getJSONArray(i)
            if (seg.length() < 2) continue
            val flat = FloatArray(seg.length() * 3)
            for (j in 0 until seg.length()) {
                val p = seg.getJSONArray(j)
                val ra = p.getDouble(0).toFloat()
                val dec = p.getDouble(1).toFloat()
                flat[j * 3] = uxOf(ra, dec)
                flat[j * 3 + 1] = uyOf(ra, dec)
                flat[j * 3 + 2] = uzOf(dec)
            }
            lines += SkyLine(flat)
        }
    }

    val conArr = root.optJSONArray("constellations")
    val constellations = ArrayList<ConstellationLabel>(conArr?.length() ?: 0)
    if (conArr != null) {
        for (i in 0 until conArr.length()) {
            val item = conArr.getJSONArray(i)
            val ra = item.getDouble(1).toFloat()
            val dec = item.getDouble(2).toFloat()
            constellations += ConstellationLabel(
                name = item.getString(0).uppercase(Locale.ROOT),
                ux = uxOf(ra, dec),
                uy = uyOf(ra, dec),
                uz = uzOf(dec)
            )
        }
    }

    SkyData(stars, lines, constellations)
}.getOrNull()

/** B-V 色指数 → 恒星色，按真实光谱走向取几个锚点 */
private fun bvColor(bv: Float): Color = when {
    bv < -0.05f -> Color(0xFFAFC7FF)
    bv < 0.35f -> Color(0xFFEAF0FF)
    bv < 0.65f -> Color(0xFFFFF7EC)
    bv < 1.05f -> Color(0xFFFFE0B2)
    bv < 1.55f -> Color(0xFFFFC08A)
    else -> Color(0xFFFFA177)
}

/**
 * 天球视角：给定视场中心 (ra, dec) 和视场半径，把赤道坐标投影到屏幕。
 *
 * 三个基向量是刚体转动量：forward 指向视场中心，right 指向屏幕右（赤经减小的方向，
 * 也就是天图上「东在左」），up 指向北天极在屏幕上的投影方向。任意一颗星先点乘这
 * 三个基得到观察坐标，再做球极投影 —— 这等价于把整个天球旋转到镜头前，
 * 所以拖动就是绕着你的球体自转，不是拉伸一张平面图。
 */
private class SkyView(raCenter: Float, decCenter: Float, val fovDeg: Float) {
    private val sa = sin(raCenter * DEG_TO_RAD)
    private val ca = cos(raCenter * DEG_TO_RAD)
    private val sd = sin(decCenter * DEG_TO_RAD)
    private val cd = cos(decCenter * DEG_TO_RAD)

    // 视线（视场中心方向）
    private val fx = cd * ca
    private val fy = cd * sa
    private val fz = sd

    // 屏幕右
    private val rx = sa
    private val ry = -ca
    private val rz = 0f

    // 屏幕上 = forward × right
    private val ux = -sd * ca
    private val uy = -sd * sa
    private val uz = cd

    private val cosLimit = cos(fovDeg * DEG_TO_RAD).coerceIn(-1f, 1f)

    /** 投影到屏幕；在视场外或转到背后就返回 null */
    fun screen(px: Float, py: Float, pz: Float, scale: Float, cx: Float, cy: Float): Offset? {
        val vz = px * fx + py * fy + pz * fz
        if (vz <= cosLimit) return null
        val k = 2f / (1f + vz)
        val sx = px * rx + py * ry + pz * rz
        val sy = px * ux + py * uy + pz * uz
        return Offset(cx + k * sx * scale, cy - k * sy * scale)
    }
}

/** 投影平面 → 像素：视场圆盘直径固定占短边的 98%，视场角只决定圆盘里装多少天空 */
private fun skyScale(width: Int, height: Int, fovDeg: Float): Float {
    // 圆盘比短边略大一点，保证手机竖屏时左右不留黑边
    val disk = min(width, height) * 0.52f
    val edge = 2f * tan(fovDeg * DEG_TO_RAD * 0.5f)
    return disk / edge.coerceAtLeast(0.05f)
}

/**
 * 把赞助者按金额降到初始视场里的亮星上（这样一进来就看得见，不用先转半天）。
 * minGap 逐级放宽：先要求彼此隔得开，实在星不够才允许靠近，不会因为人少而空。
 */
private fun assignSponsors(list: List<Sponsor>, sky: SkyData): List<SponsorStar> {
    if (list.isEmpty()) return emptyList()
    val sorted = list.sortedByDescending { it.plan.totalAmount }

    val homeX = uxOf(HOME_RA, HOME_DEC)
    val homeY = uyOf(HOME_RA, HOME_DEC)
    val homeZ = uzOf(HOME_DEC)
    val nearHome = sky.stars.filter { s ->
        s.ux * homeX + s.uy * homeY + s.uz * homeZ >= 0.70f
    }
    val candidates = nearHome.ifEmpty { sky.stars }.sortedBy { it.mag }
    if (candidates.isEmpty()) return emptyList()

    for (minGap in floatArrayOf(0.20f, 0.15f, 0.11f, 0.07f, 0.03f, 0f)) {
        val picked = ArrayList<SkyStar>(sorted.size)
        for (candidate in candidates) {
            if (picked.size == sorted.size) break
            val spread = picked.all { p ->
                hypot(p.ux - candidate.ux, hypot(p.uy - candidate.uy, p.uz - candidate.uz)) >= minGap
            }
            if (spread) picked += candidate
        }
        if (picked.size == sorted.size) {
            return sorted.mapIndexed { index, sponsor ->
                SponsorStar(sponsor, SponsorTier.of(sponsor.plan.id), picked[index])
            }
        }
    }
    return sorted.mapIndexed { index, sponsor ->
        SponsorStar(
            sponsor,
            SponsorTier.of(sponsor.plan.id),
            candidates[index.coerceAtMost(candidates.lastIndex)]
        )
    }
}

// =====================================================================================
// 1. 消息弹窗
// =====================================================================================

/**
 * 上月星图就绪提醒。刻意做成「一条消息」而不是名单：名单交给星图，
 * 这里只负责通知 + 两个动作（查看 / 赞助）。
 */
@Composable
fun SponsorStarNoticeDialog(
    month: String,
    count: Int,
    onView: () -> Unit,
    onSupport: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            val cardWidth = minOf(maxWidth * 0.46f, 460.dp)
            Surface(
                modifier = Modifier.width(cardWidth),
                shape = RoundedCornerShape(22.dp),
                color = VerseColors.PcBgCard,
                contentColor = VerseColors.PcTextPrimary,
                shadowElevation = 8.dp,
                border = androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcBorder)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StarBadge(modifier = Modifier.size(38.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Verse 星图",
                                color = VerseColors.PcTextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "上个月的赞助星图准备好啦！",
                                color = VerseColors.PcTextSecondary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        CloseChip(onClick = onDismiss)
                    }

                    Text(
                        text = "快来看看吧！如果你也想成为 Verse 星图里的一员，快来赞助吧！",
                        color = VerseColors.PcTextPrimary.copy(alpha = 0.86f),
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 16.dp)
                    )

                    Text(
                        text = noticeSubtitle(month, count),
                        color = VerseColors.PcTextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 10.dp)
                    )

                    Row(
                        modifier = Modifier.padding(top = 18.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StarButton(
                            modifier = Modifier.weight(1f),
                            text = "去赞助",
                            primary = false,
                            onClick = onSupport
                        )
                        StarButton(
                            modifier = Modifier.weight(1f),
                            text = "查看星图",
                            primary = true,
                            onClick = onView
                        )
                    }
                }
            }
        }
    }
}

/** 消息图标：一颗星 + 一个很淡的轨道环 */
@Composable
private fun StarBadge(modifier: Modifier = Modifier) {
    val accent = VerseColors.PcTextPrimary
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.06f))
            .border(1.dp, accent.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension
            drawCircle(
                color = accent.copy(alpha = 0.22f),
                radius = r * 0.26f,
                center = c,
                style = Stroke(width = 0.8.dp.toPx())
            )
            drawCircle(accent, radius = r * 0.055f, center = c)
            drawCircle(accent.copy(alpha = 0.55f), r * 0.032f, Offset(c.x + r * 0.26f, c.y - r * 0.20f))
        }
    }
}

@Composable
private fun CloseChip(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(11.dp)) {
            val w = 1.2.dp.toPx()
            drawLine(VerseColors.PcTextMuted, Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = w)
            drawLine(VerseColors.PcTextMuted, Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = w)
        }
    }
}

@Composable
private fun StarButton(
    modifier: Modifier,
    text: String,
    primary: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(if (primary) VerseColors.PcAccent else VerseColors.PcBgHover)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (primary) VerseColors.PcAccentText else VerseColors.PcTextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun noticeSubtitle(month: String, count: Int): String {
    val label = fullMonthLabel(month)
    return when {
        label.isEmpty() && count <= 0 -> "每月月初更新"
        count <= 0 -> "$label 的星图已就绪"
        label.isEmpty() -> "$count 颗星已点亮"
        else -> "$label · $count 颗星已点亮"
    }
}

// =====================================================================================
// 2. 全屏星图
// =====================================================================================

/**
 * 全屏天图。Canvas 画星空（真实星表 + 星座线），Compose 画顶栏和详情卡。
 * 交互：点星星看详情，拖动平移，双指缩放。
 */
@Composable
fun SponsorStarMapDialog(
    monthly: MonthlySponsors,
    onSupportClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    // 上月结算优先；上月为空时退回当月
    val source: LastMonthSponsors = remember(monthly) {
        if (monthly.lastMonth.list.isNotEmpty()) monthly.lastMonth
        else LastMonthSponsors(monthly.month, monthly.sponsors)
    }

    val sky by produceState<SkyData?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { loadSky(context) }
    }
    val stars = remember(source, sky) { sky?.let { assignSponsors(source.list, it) } ?: emptyList() }

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember {
        TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Default, letterSpacing = 0.25.sp)
    }
    val starNameStyle = remember {
        TextStyle(fontSize = 9.5.sp, fontFamily = FontFamily.Default, letterSpacing = 0.15.sp)
    }
    val constellationStyle = remember {
        TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Default, letterSpacing = 1.6.sp)
    }
    val labelWidth = with(LocalDensity.current) { 190.dp.roundToPx() }
    val narrowWidth = with(LocalDensity.current) { 130.dp.roundToPx() }

    val sponsorLabels = remember(stars, textMeasurer) {
        stars.map { star ->
            textMeasurer.measure(
                AnnotatedString(star.sponsor.user.name),
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                constraints = Constraints(maxWidth = labelWidth)
            )
        }
    }
    // 真实星名与星座名只量一次，和赞助者无关。
    // 第一档 mag ≤ 2.6 常驻；
    // 第二档 2.6 < mag ≤ 4.2 只在放大后出现，否则满屏小字反而失去星图的疏朗感。
    val skyLabels = remember(sky, textMeasurer) {
        fun measure(list: List<SkyStar>, style: TextStyle) = list.map { star ->
            textMeasurer.measure(
                AnnotatedString(star.name),
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                constraints = Constraints(maxWidth = narrowWidth)
            )
        }
        val all = sky?.stars.orEmpty().filter { it.name.isNotBlank() }
        val named = all.filter { it.mag <= 2.6f }
        val detail = all.filter { it.mag > 2.6f && it.mag <= 4.2f }
        SkyLabels(
            stars = named,
            layouts = measure(named, starNameStyle),
            detailStars = detail,
            detailLayouts = measure(detail, starNameStyle),
            constellationLayouts = sky?.constellations.orEmpty().map { item ->
                textMeasurer.measure(
                    AnnotatedString(item.name),
                    style = constellationStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = narrowWidth)
                )
            }
        )
    }

    var fade by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        animate(0f, 1f, animationSpec = tween(650, easing = FastOutSlowInEasing)) { v, _ -> fade = v }
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    // 天球姿态：视场中心的赤经/赤纬。拖动改的就是这两个角。
    var yaw by remember { mutableFloatStateOf(HOME_RA) }
    var pitch by remember { mutableFloatStateOf(HOME_DEC) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val selected = stars.firstOrNull { it.key == selectedKey }

    val scope = rememberCoroutineScope()
    // 相机任务：惯性自转或「飞过去放大看」，新操作一碰就取消
    var cameraJob by remember { mutableStateOf<Job?>(null) }

    fun currentFov(): Float = (FOV_BASE / zoom).coerceIn(FOV_MIN, FOV_MAX)

    /** 拖动 → 天球自转。球极投影在中心是保角的，所以这里就是「1 像素 = 多少度」 */
    fun orbitBy(dx: Float, dy: Float, w: Int, h: Int) {
        val scale = skyScale(w, h, currentFov())
        val degPerPx = RAD_TO_DEG / scale * 0.85f
        yaw += dx * degPerPx
        pitch = (pitch + dy * degPerPx).coerceIn(-88f, 88f)
    }

    /**
     * 点开一颗星：天球转到它、同时推近镜头，让它落在画面正中。
     * 赤经是环形的，所以走最短的那一边，不会为了 350° → 10° 转一整圈。
     */
    suspend fun flyTo(targetRa: Float, targetDec: Float, targetZoom: Float) {
        val fromYaw = yaw
        val fromPitch = pitch
        val fromZoom = zoom
        var dYaw = (targetRa - fromYaw) % 360f
        if (dYaw > 180f) dYaw -= 360f
        if (dYaw < -180f) dYaw += 360f
        val dPitch = targetDec - fromPitch
        animate(0f, 1f, animationSpec = tween(720, easing = FastOutSlowInEasing)) { v, _ ->
            yaw = fromYaw + dYaw * v
            pitch = (fromPitch + dPitch * v).coerceIn(-88f, 88f)
            zoom = fromZoom + (targetZoom - fromZoom) * v
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(stars, sky) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            cameraJob?.cancel()
                            cameraJob = null

                            var travelled = 0f
                            var vx = 0f
                            var vy = 0f
                            var lastTime = down.uptimeMillis

                            while (true) {
                                val event = awaitPointerEvent()
                                val pan = event.calculatePan()
                                if (pan.x != 0f || pan.y != 0f) {
                                    orbitBy(pan.x, pan.y, size.width, size.height)
                                    travelled += hypot(pan.x, pan.y)
                                    val now = event.changes.first().uptimeMillis
                                    val dt = ((now - lastTime) / 1000f).coerceIn(0.008f, 0.06f)
                                    lastTime = now
                                    // 平滑一下瞬时速度，抬手时不会乱甩
                                    vx = vx * 0.55f + (pan.x / dt) * 0.45f
                                    vy = vy * 0.55f + (pan.y / dt) * 0.45f
                                }
                                val pinch = event.calculateZoom()
                                if (pinch != 1f) zoom = (zoom * pinch).coerceIn(0.62f, 6.2f)

                                val pressed = event.changes.any { it.pressed }
                                event.changes.forEach { if (it.pressed) it.consume() }
                                if (!pressed) break
                            }

                            if (travelled <= 10.dp.toPx()) {
                                // 当成点击：找手指下最近的那颗赞助者星
                                val fov = currentFov()
                                val view = SkyView(yaw, pitch, fov)
                                val scale = skyScale(size.width, size.height, fov)
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val tolerance = 22.dp.toPx()
                                var best: SponsorStar? = null
                                var bestD = Float.MAX_VALUE
                                stars.forEach { star ->
                                    val p = view.screen(
                                        star.star.ux, star.star.uy, star.star.uz, scale, cx, cy
                                    ) ?: return@forEach
                                    val d = hypot(p.x - down.position.x, p.y - down.position.y)
                                    if (d <= tolerance && d < bestD) {
                                        best = star
                                        bestD = d
                                    }
                                }
                                val picked = best
                                if (picked != null) {
                                    selectedKey = picked.key
                                    // 转到这颗星正中间，并推到「看细节」的焦距
                                    val targetZoom = maxOf(zoom, 4.6f)
                                    cameraJob = scope.launch {
                                        flyTo(picked.star.ra, picked.star.dec, targetZoom)
                                    }
                                } else {
                                    selectedKey = null
                                }
                            } else if (hypot(vx, vy) > 260f) {
                                // 惯性：松手后继续转，指数衰减
                                val w = size.width
                                val h = size.height
                                cameraJob = scope.launch {
                                    var lvx = vx
                                    var lvy = vy
                                    var last = withFrameNanos { it }
                                    while (hypot(lvx, lvy) > 32f) {
                                        val now = withFrameNanos { it }
                                        val dt = ((now - last) / 1e9f).coerceIn(0.004f, 0.05f)
                                        last = now
                                        orbitBy(lvx * dt, lvy * dt, w, h)
                                        val decay = exp(-dt * 2.4f)
                                        lvx *= decay
                                        lvy *= decay
                                    }
                                }
                            }
                        }
                    }
            ) {
                val skyData = sky
                if (skyData != null) {
                    drawSky(
                        sky = skyData,
                        sponsors = stars,
                        labels = sponsorLabels,
                        skyLabels = skyLabels,
                        yaw = yaw,
                        pitch = pitch,
                        fov = (FOV_BASE / zoom).coerceIn(FOV_MIN, FOV_MAX),
                        fade = fade,
                        selectedKey = selectedKey
                    )
                }
            }

            // ---------- 顶栏 ----------
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.06f))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(11.dp)) {
                        val w = 1.3.dp.toPx()
                        drawLine(Color.White.copy(alpha = 0.75f), Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = w)
                        drawLine(Color.White.copy(alpha = 0.75f), Offset(size.width, 0f), Offset(0f, size.height), strokeWidth = w)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Verse 星图",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Default,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = starMapSubtitle(source, source.list.size),
                        color = Color.White.copy(alpha = 0.34f),
                        fontSize = 10.5.sp,
                        letterSpacing = 0.3.sp
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable { onSupportClick() }
                        .padding(horizontal = 13.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "成为星图的一员",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 10.5.sp,
                        letterSpacing = 0.3.sp
                    )
                }
            }

            // ---------- 空态 ----------
            if (sky != null && stars.isEmpty()) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "这片天区还没有星",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Default,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = "成为第一颗，把它点亮",
                        color = Color.White.copy(alpha = 0.32f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }

            // ---------- 详情卡 ----------
            AnimatedVisibility(
                visible = selected != null,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it / 3 }) + fadeOut()
            ) {
                selected?.let { star ->
                    StarDetailCard(
                        star = star,
                        month = source.month,
                        onClose = { selectedKey = null }
                    )
                }
            }
        }
    }
}

/** 真实星名/星座名的一次性排版缓存。第二档星名只在放大后才出现（「看细节」） */
private data class SkyLabels(
    val stars: List<SkyStar>,
    val layouts: List<TextLayoutResult>,
    val detailStars: List<SkyStar>,
    val detailLayouts: List<TextLayoutResult>,
    val constellationLayouts: List<TextLayoutResult>
)

private fun starMapSubtitle(source: LastMonthSponsors, count: Int): String {
    val label = fullMonthLabel(source.month)
    val amount = source.totalAmount
    return when {
        count == 0 -> "$label · 等待第一颗星"
        amount > 0 -> "$label · $count 位赞助者 · ¥${formatMoney(amount)}"
        else -> "$label · $count 位赞助者"
    }
}

// =====================================================================================
// 绘制：只有点、线、字，没有别的
//
// 清晰度靠三件事：一是不画任何径向渐变光晕（那正是「糊」的来源），星点就是实心圆，
// 半径设下限保证至少 1.5 个物理像素；二是文字只上白色不同透明度、不描边；三是全部
// 坐标都经过球面旋转后一次性算出，不做二次缩放。
// =====================================================================================

private fun DrawScope.drawSky(
    sky: SkyData,
    sponsors: List<SponsorStar>,
    labels: List<TextLayoutResult>,
    skyLabels: SkyLabels,
    yaw: Float,
    pitch: Float,
    fov: Float,
    fade: Float,
    selectedKey: String?
) {
    drawRect(Color.Black)

    val cx = size.width / 2f
    val cy = size.height / 2f
    val scale = skyScale(size.width.toInt(), size.height.toInt(), fov)
    val view = SkyView(yaw, pitch, fov)
    val pw = size.width
    val ph = size.height

    // ---------- 星座连线：逐段投影，跨出视场的那一段直接不画 ----------
    val lineColor = Color.White.copy(alpha = 0.10f * fade)
    val lineWidth = 0.7.dp.toPx()
    sky.lines.forEach { line ->
        val pts = line.points
        val n = pts.size / 3
        var prevX = 0f
        var prevY = 0f
        var has = false
        for (i in 0 until n) {
            val p = view.screen(pts[i * 3], pts[i * 3 + 1], pts[i * 3 + 2], scale, cx, cy)
            if (p == null) {
                has = false
                continue
            }
            if (has) drawLine(lineColor, Offset(prevX, prevY), p, strokeWidth = lineWidth)
            prevX = p.x
            prevY = p.y
            has = true
        }
    }

    // ---------- 星座名 ----------
    sky.constellations.forEachIndexed { index, item ->
        val layout = skyLabels.constellationLayouts.getOrNull(index) ?: return@forEachIndexed
        val p = view.screen(item.ux, item.uy, item.uz, scale, cx, cy) ?: return@forEachIndexed
        if (p.x < 0f || p.y < 0f || p.x > pw || p.y > ph) return@forEachIndexed
        drawText(
            textLayoutResult = layout,
            color = Color.White.copy(alpha = 0.17f * fade),
            topLeft = Offset(p.x - layout.size.width / 2f, p.y - layout.size.height / 2f)
        )
    }

    // 眼睛凑近镜头的程度：0 = 全景，1 = 最近。星体本身的大小、辉光、星芒全看它
    val detail = ((FOV_BASE - fov) / (FOV_BASE - FOV_MIN)).coerceIn(0f, 1f)

    // ---------- 真实恒星 ----------
    sky.stars.forEach { star ->
        val p = view.screen(star.ux, star.uy, star.uz, scale, cx, cy) ?: return@forEach
        if (p.x < -80f || p.y < -80f || p.x > pw + 80f || p.y > ph + 80f) return@forEach
        drawSkyStar(p, star.mag, star.bv, detail, fade)
    }

    // ---------- 赞助者星 ----------
    val occupied = ArrayList<Rect>(sponsors.size + 24)
    val gap = 3.2f * density

    sponsors.forEachIndexed { index, star ->
        val body = star.star
        val p = view.screen(body.ux, body.uy, body.uz, scale, cx, cy) ?: return@forEachIndexed
        if (p.x < -140f || p.y < -140f || p.x > pw + 140f || p.y > ph + 140f) return@forEachIndexed
        val selected = star.key == selectedKey
        val color = bvColor(body.bv)
        val core = drawSkyStar(
            center = p,
            mag = body.mag,
            bv = body.bv,
            detail = detail,
            fade = fade,
            extraCore = if (selected) 1.4f else 0.9f
        )
        // 光圈随星体一起放大，而不是固定尺寸贴上去
        val ringR = core + (3.4f + 6f * detail) * density
        drawCircle(
            color = color.copy(alpha = (if (selected) 0.78f else 0.30f) * fade),
            radius = ringR,
            center = p,
            style = Stroke(width = if (selected) 1.2.dp.toPx() else 0.8.dp.toPx())
        )
        if (selected) {
            drawCircle(
                color = Color.White.copy(alpha = 0.22f * fade),
                radius = ringR + 7f * density,
                center = p,
                style = Stroke(width = 0.7.dp.toPx())
            )
        }

        // 名字（衬线，贴在星点右上；放不下就翻到左上/下方）
        val layout = labels.getOrNull(index) ?: return@forEachIndexed
        val textW = layout.size.width.toFloat()
        val textH = layout.size.height.toFloat()
        var tx = p.x + ringR + gap
        var ty = p.y - ringR - textH - gap
        if (tx + textW > pw - 6f * density) tx = p.x - ringR - gap - textW
        if (ty < 4f * density) ty = p.y + ringR + gap
        val rect = Rect(tx - 2f, ty - 1f, tx + textW + 2f, ty + textH + 1f)

        val crowded = !selected && occupied.any { it.overlaps(rect) }
        if (!crowded || selected) {
            occupied += rect
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFF2ECDA).copy(alpha = (if (selected) 0.98f else 0.80f) * fade),
                topLeft = Offset(tx, ty)
            )
        }
    }

    // ---------- 真实星名 ----------
    fun drawStarNames(stars: List<SkyStar>, layouts: List<TextLayoutResult>, alphaScale: Float) {
        stars.forEachIndexed { index, star ->
            val layout = layouts.getOrNull(index) ?: return@forEachIndexed
            val p = view.screen(star.ux, star.uy, star.uz, scale, cx, cy) ?: return@forEachIndexed
            if (p.x < 0f || p.y < 0f || p.x > pw || p.y > ph) return@forEachIndexed
            // 被赞助者星占了位置就不标
            val taken = sponsors.any {
                hypot(it.star.ux - star.ux, hypot(it.star.uy - star.uy, it.star.uz - star.uz)) < 0.09f
            }
            if (taken) return@forEachIndexed
            val textW = layout.size.width.toFloat()
            val textH = layout.size.height.toFloat()
            val tx = p.x + 3.6f * density
            val ty = p.y - textH - 1.6f * density
            if (tx + textW > pw - 4f * density) return@forEachIndexed
            val rect = Rect(tx - 2f, ty - 1f, tx + textW + 2f, ty + textH + 1f)
            if (occupied.any { it.overlaps(rect) }) return@forEachIndexed
            occupied += rect
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFDAD6C4).copy(alpha = alphaScale * fade),
                topLeft = Offset(tx, ty)
            )
        }
    }

    drawStarNames(skyLabels.stars, skyLabels.layouts, 0.46f)
    // 放大之后补出暗一档的星名 —— 这才是「看细节」
    if (fov <= 54f) {
        drawStarNames(skyLabels.detailStars, skyLabels.detailLayouts, 0.28f)
    }
}

/** 星点半径（dp）：按星等映射，最亮约 2.2dp，最暗 0.4dp */
private fun skyStarRadius(mag: Float): Float =
    (0.44f + (5.2f - mag.coerceIn(-1.5f, 5.2f)) * 0.27f).coerceIn(0.42f, 2.2f)

/**
 * 一颗星的「显影」：全景时就是一个干净的点，越推近越长出星核、辉光、星芒。
 *
 * 放大量按星等加权 —— 星等 4 等左右的暗星即使放到最近也只是小点，只有真正的亮星
 * 才会长成一颗有层次的球，跟望远镜里看到的一样。这样既给了「很大的细节」，
 * 又不会因为满屏发光球而糊成一片。
 *
 * @return 星核半径（px），调用方拿它摆星名和光圈
 */
private fun DrawScope.drawSkyStar(
    center: Offset,
    mag: Float,
    bv: Float,
    detail: Float,
    fade: Float,
    extraCore: Float = 0f
): Float {
    val weight = ((6.4f - mag.coerceIn(-1.5f, 5.2f)) / 7.6f).coerceIn(0.05f, 1f)
    val color = bvColor(bv)
    val base = ((skyStarRadius(mag) + extraCore) * density).coerceAtLeast(0.8f)
    // 放到最近时，最亮的星可以长到短边的 13%，但不再无限制膨胀
    val cap = size.minDimension * 0.13f
    val core = (base * (1f + 12f * detail * weight)).coerceAtMost(cap)
    val alpha = when {
        mag <= 1.5f -> 1f
        mag <= 2.6f -> 0.92f
        mag <= 3.6f -> 0.78f
        mag <= 4.4f -> 0.62f
        else -> 0.48f
    } * fade

    // 全景时就是一个干净的点；大到能看出层次了，才画成一颗球
    val flatDot = detail <= 0.04f || core < 2.4f * density
    if (flatDot) {
        drawCircle(color.copy(alpha = alpha), core, center)
        return core
    }

    // 星核：过曝的白心 → 星色本体 → 边缘散开
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.00f to Color.White.copy(alpha = 0.94f * alpha),
                0.30f to color.copy(alpha = alpha),
                0.76f to color.copy(alpha = 0.86f * alpha),
                1.00f to color.copy(alpha = 0.12f * alpha)
            ),
            center = center,
            radius = core
        ),
        radius = core,
        center = center
    )

    // 暗星不再往上堆光，避免满屏发白
    if (detail * weight < 0.25f) return core

    // 外层辉光：真正放大后才出现，是这颗星自己的光，不是画糊了
    val halo = core * (2.2f + 2.4f * detail)
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.00f to color.copy(alpha = 0.34f * detail * weight * fade),
                0.32f to color.copy(alpha = 0.13f * detail * weight * fade),
                1.00f to Color.Transparent
            ),
            center = center,
            radius = halo
        ),
        radius = halo,
        center = center
    )
    // 白热星核：再亮的星，中心也是过曝的一小团白
    drawCircle(Color.White.copy(alpha = 0.80f * detail * fade), core * (0.10f + 0.12f * detail), center)

    // 四道星芒（45° 交叉），越亮越长
    if (weight > 0.52f && detail > 0.34f) {
        val len = core * (2.4f + 3.6f * detail)
        val sw = (0.8f + 1.1f * detail) * density
        val a = 0.24f * detail * fade * weight
        for (i in 0..1) {
            val ang = if (i == 0) 0.7854f else 2.3562f
            val dx = cos(ang) * len
            val dy = sin(ang) * len
            val from = Offset(center.x - dx, center.y - dy)
            val to = Offset(center.x + dx, center.y + dy)
            drawLine(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.00f to Color.Transparent,
                        0.50f to color.copy(alpha = a),
                        1.00f to Color.Transparent
                    ),
                    start = from,
                    end = to
                ),
                start = from,
                end = to,
                strokeWidth = sw
            )
        }
    }
    return core
}


// =====================================================================================
// 详情卡
// =====================================================================================

@Composable
private fun StarDetailCard(
    star: SponsorStar,
    month: String,
    onClose: () -> Unit
) {
    val accent = bvColor(star.star.bv)
    val sponsor = star.sponsor
    Surface(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .widthIn(min = 320.dp, max = 560.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF0A0A0C).copy(alpha = 0.97f),
        contentColor = Color.White,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.09f))
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .heightIn(max = 236.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(modifier = Modifier.size(9.dp)) {
                    drawCircle(accent, radius = size.minDimension / 2)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = sponsor.user.name,
                    color = Color.White.copy(alpha = 0.94f),
                    fontSize = 14.5.sp,
                    fontFamily = FontFamily.Default,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = sponsor.shortDate,
                    color = Color.White.copy(alpha = 0.30f),
                    fontSize = 10.sp
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "¥" + formatMoney(sponsor.plan.totalAmount),
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "×", color = Color.White.copy(alpha = 0.42f), fontSize = 15.sp)
                }
            }

            // 这颗星在天图上的真实坐标与星名——星图的规矩，一颗星得有位置
            Text(
                text = buildString {
                    append(sponsor.plan.displayName)
                    append(" · ")
                    append(fullMonthLabel(month))
                    append(" · RA ")
                    append(formatRa(star.star.ra))
                    append("  Dec ")
                    append(formatDec(star.star.dec))
                    if (star.star.name.isNotBlank()) {
                        append(" · ")
                        append(star.star.name)
                    }
                },
                color = Color.White.copy(alpha = 0.36f),
                fontSize = 10.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 4.dp, start = 17.dp)
            )

            if (sponsor.hasMessage) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .heightIn(min = 32.dp)
                            .background(accent.copy(alpha = 0.55f))
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = sponsor.message,
                        color = Color.White.copy(alpha = 0.80f),
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            if (sponsor.hasReply) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .width(1.5.dp)
                            .heightIn(min = 28.dp)
                            .background(Color.White.copy(alpha = 0.16f))
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Verse 的回复",
                            color = Color.White.copy(alpha = 0.38f),
                            fontSize = 9.5.sp,
                            letterSpacing = 0.4.sp
                        )
                        Text(
                            text = sponsor.reply,
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                }
            }

            if (!sponsor.hasMessage && !sponsor.hasReply) {
                Spacer(Modifier.height(9.dp))
                Text(
                    text = "这一颗星没有留下文字，但光留下了。",
                    color = Color.White.copy(alpha = 0.30f),
                    fontSize = 11.sp
                )
            }
        }
    }
}

// =====================================================================================
// 文案工具
// =====================================================================================

private fun formatMoney(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

/** `2026-11` → `2026 年 11 月`，解析失败原样返回 */
private fun fullMonthLabel(month: String): String {
    val parts = month.split('-')
    if (parts.size < 2) return month
    val year = parts[0].trim()
    val mon = parts[1].trimStart('0').ifBlank { "0" }
    return "$year 年 $mon 月"
}

/** 赤经：度 → `05h 55m` */
private fun formatRa(ra: Float): String {
    val deg = ((ra % 360f) + 360f) % 360f
    val hours = deg / 15f
    val h = hours.toInt()
    val m = ((hours - h) * 60f).toInt()
    return String.format(Locale.ROOT, "%02dh %02dm", h, m)
}

/** 赤纬：度 → `+07° 24′` */
private fun formatDec(dec: Float): String {
    val sign = if (dec < 0f) "-" else "+"
    val a = abs(dec)
    val d = a.toInt()
    val m = ((a - d) * 60f).toInt()
    return String.format(Locale.ROOT, "%s%02d° %02d′", sign, d, m)
}
