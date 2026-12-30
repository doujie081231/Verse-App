package com.verse.explorer.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.cardgrid.model.CardState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.random.Random

/** 小游戏放大弹窗：卡片只显示入口与最高分，真正操作放到这里避免与主页网格手势打架 */
@Composable
private fun HomeGameDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = VerseColors.PcBgCard,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f)
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close, "关闭",
                            tint = VerseColors.PcTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Column(Modifier.weight(1f).fillMaxWidth(), content = content)
            }
        }
    }
}

/** 小游戏入口卡片：名称 + 说明 + 最高分 + 开始按钮 */
@Composable
private fun GameEntryCard(
    title: String,
    subtitle: String,
    scoreLine: String,
    onClick: () -> Unit
) {
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap(onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = primary, maxLines = 1)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontSize = 9.sp, color = muted, maxLines = 1)
            Spacer(Modifier.height(3.dp))
            Text(scoreLine, fontSize = 9.sp, fontWeight = FontWeight.Medium, color = accent, maxLines = 1)
        }
        Text(
            text = "开始",
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .clip(RoundedCornerShape(6.dp))
                .background(accent)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun SmallAction(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val accent = VerseColors.PcAccent
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
private fun GhostAction(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val muted = VerseColors.PcTextSecondary
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = muted,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(VerseColors.PcBgSecondary)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

// ==================== 2048 ====================

@Composable
fun CardState.Game2048CardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "2048")) }
    var open by remember { mutableStateOf(false) }
    GameEntryCard("迷你 2048", "滑动或点方向键合成数字", "最高分 $best") { open = true }
    if (open) {
        HomeGameDialog("迷你 2048", { open = false }) {
            Game2048Board { best = HomeGameStore.recordScore(context, "2048", it) }
        }
    }
}

@Composable
private fun ColumnScope.Game2048Board(onScore: (Int) -> Unit) {
    var grid by remember { mutableStateOf(IntArray(16)) }
    var score by remember { mutableIntStateOf(0) }
    var gameOver by remember { mutableStateOf(false) }
    var won by remember { mutableStateOf(false) }
    var dragTotal by remember { mutableStateOf(Offset.Zero) }
    val primary = VerseColors.PcTextPrimary
    val muted = VerseColors.PcTextMuted

    fun addTile(g: IntArray): IntArray {
        val empty = g.indices.filter { g[it] == 0 }
        if (empty.isEmpty()) return g
        val idx = empty[Random.nextInt(empty.size)]
        val copy = g.copyOf()
        copy[idx] = if (Random.nextInt(10) == 0) 4 else 2
        return copy
    }

    fun reset() {
        var g = IntArray(16)
        g = addTile(g)
        g = addTile(g)
        grid = g
        score = 0
        gameOver = false
        won = false
    }

    if (grid.all { it == 0 }) {
        LaunchedEffect(Unit) { reset() }
    }

    fun slideLine(line: List<Int>): Pair<List<Int>, Int> {
        val nz = line.filter { it != 0 }
        val out = mutableListOf<Int>()
        var add = 0
        var i = 0
        while (i < nz.size) {
            if (i + 1 < nz.size && nz[i] == nz[i + 1]) {
                val v = nz[i] * 2
                out.add(v)
                add += v
                if (v >= 2048) won = true
                i += 2
            } else {
                out.add(nz[i])
                i++
            }
        }
        while (out.size < 4) out.add(0)
        return out to add
    }

    fun move(dir: Int) {
        if (gameOver) return
        val old = grid
        val next = old.copyOf()
        var gained = 0
        for (a in 0 until 4) {
            val indices = when (dir) {
                0 -> (0 until 4).map { a * 4 + it }
                1 -> (3 downTo 0).map { a * 4 + it }
                2 -> (0 until 4).map { it * 4 + a }
                else -> (3 downTo 0).map { it * 4 + a }
            }
            val line = indices.map { old[it] }
            val (slid, add) = slideLine(line)
            gained += add
            for (k in 0 until 4) next[indices[k]] = slid[k]
        }
        if (!next.contentEquals(old)) {
            val withTile = addTile(next)
            grid = withTile
            if (gained > 0) {
                score += gained
                onScore(score)
            }
            val noMoves = withTile.none { it == 0 } && run {
                var any = false
                for (r in 0 until 4) for (c in 0 until 4) {
                    val v = withTile[r * 4 + c]
                    if (c < 3 && withTile[r * 4 + c + 1] == v) any = true
                    if (r < 3 && withTile[(r + 1) * 4 + c] == v) any = true
                }
                !any
            }
            if (noMoves) gameOver = true
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("得分 $score", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = primary)
        Spacer(Modifier.width(10.dp))
        if (won) Text("达成 2048！", fontSize = 11.sp, color = VerseColors.PcOrange)
        if (gameOver) Text("无路可走", fontSize = 11.sp, color = VerseColors.PcTextMuted)
        Spacer(Modifier.weight(1f))
        GhostAction("重开") { reset() }
    }
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(VerseColors.PcBgSecondary)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { dragTotal = Offset.Zero },
                        onDrag = { change, amount ->
                            change.consume()
                            dragTotal += amount
                        },
                        onDragEnd = {
                            val d = dragTotal
                            if (maxOf(kotlin.math.abs(d.x), kotlin.math.abs(d.y)) > 24f) {
                                if (kotlin.math.abs(d.x) > kotlin.math.abs(d.y)) {
                                    move(if (d.x > 0) 1 else 0)
                                } else {
                                    move(if (d.y > 0) 3 else 2)
                                }
                            }
                        }
                    )
                }
                .padding(6.dp)
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (r in 0 until 4) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (c in 0 until 4) {
                            val v = grid[r * 4 + c]
                            val bg = when {
                                v == 0 -> VerseColors.PcBgTertiary
                                v == 2 -> Color(0xFFEEE4DA)
                                v == 4 -> Color(0xFFEDE0C8)
                                v == 8 -> Color(0xFFF2B179)
                                v == 16 -> Color(0xFFF59563)
                                v == 32 -> Color(0xFFF67C5F)
                                v == 64 -> Color(0xFFF65E3B)
                                v == 128 -> Color(0xFFEDCF72)
                                v == 256 -> Color(0xFFEDCC61)
                                v == 512 -> Color(0xFFEDC850)
                                else -> Color(0xFFEDC22E)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(bg),
                                contentAlignment = Alignment.Center
                            ) {
                                if (v > 0) {
                                    Text(
                                        text = v.toString(),
                                        fontSize = if (v >= 1024) 15.sp else if (v >= 128) 18.sp else 22.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (v <= 4) Color(0xFF776E65) else Color.White,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallAction("←", Modifier.weight(1f)) { move(0) }
        SmallAction("↑", Modifier.weight(1f)) { move(2) }
        SmallAction("↓", Modifier.weight(1f)) { move(3) }
        SmallAction("→", Modifier.weight(1f)) { move(1) }
    }
    Spacer(Modifier.height(4.dp))
    Text("在棋盘上滑动也可以操作", fontSize = 10.sp, color = muted, modifier = Modifier.align(Alignment.CenterHorizontally))
}

// ==================== 扫雷 ====================

@Composable
fun CardState.MinesweeperCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "minesweeper")) }
    var open by remember { mutableStateOf(false) }
            GameEntryCard("扫雷", "8x8 雷区，10 颗雷", "最快 $best 秒") { open = true }
    if (open) {
        HomeGameDialog("扫雷", { open = false }) {
            MinesweeperBoard { best = HomeGameStore.recordMin(context, "minesweeper", it) }
        }
    }
}

@Composable
private fun ColumnScope.MinesweeperBoard(onWin: (Int) -> Unit) {
    val size = 8
    val mineCount = 10
    var mines by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var revealed by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var flags by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var flagMode by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("playing") } // playing / won / lost
    var startTime by remember { mutableStateOf(0L) }

    fun neighbors(idx: Int): List<Int> {
        val r = idx / size
        val c = idx % size
        val out = mutableListOf<Int>()
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val nr = r + dr
            val nc = c + dc
            if (nr in 0 until size && nc in 0 until size) out.add(nr * size + nc)
        }
        return out
    }

    fun newMines(exclude: Int): Set<Int> {
        val forbidden = (neighbors(exclude) + exclude).toSet()
        val pool = (0 until size * size).filter { it !in forbidden }.shuffled()
        return pool.take(mineCount).toSet()
    }

    fun reset() {
        mines = emptySet()
        revealed = emptySet()
        flags = emptySet()
        status = "playing"
        startTime = 0L
    }

    fun reveal(idx: Int) {
        if (status != "playing" || idx in flags || idx in revealed) return
        if (mines.isEmpty()) {
            mines = newMines(idx)
            startTime = System.currentTimeMillis()
        }
        if (idx in mines) {
            status = "lost"
            return
        }
        val queue = ArrayDeque<Int>()
        val seen = revealed.toMutableSet()
        queue.add(idx)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            val isMine = cur in mines
            if (isMine) continue
            val adjacent = neighbors(cur).count { it in mines }
            if (adjacent == 0) {
                neighbors(cur).forEach { n -> if (n !in seen && n !in flags) queue.add(n) }
            }
        }
        revealed = seen
        if (revealed.size >= size * size - mines.size) {
            status = "won"
            val sec = ((System.currentTimeMillis() - startTime) / 1000L).toInt().coerceAtLeast(1)
            onWin(sec)
        }
    }

    fun toggleFlag(idx: Int) {
        if (status != "playing" || idx in revealed) return
        flags = if (idx in flags) flags - idx else flags + idx
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = when (status) {
                "won" -> "扫雷成功！"
                "lost" -> "踩到雷了"
                else -> "剩余雷 ${mineCount - flags.size}"
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = when (status) {
                "won" -> VerseColors.PcGreen
                "lost" -> Color(0xFFE05A5A)
                else -> VerseColors.PcTextPrimary
            }
        )
        Spacer(Modifier.weight(1f))
        GhostAction(if (flagMode) "标旗：开" else "标旗：关") { flagMode = !flagMode }
        Spacer(Modifier.width(6.dp))
        GhostAction("重开") { reset() }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(VerseColors.PcBgSecondary)
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for (r in 0 until size) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (c in 0 until size) {
                        val idx = r * size + c
                        val isRevealed = idx in revealed
                        val isFlag = idx in flags
                        val isMine = idx in mines
                        val showMine = status == "lost" && isMine
                        val adj = if (isRevealed) neighbors(idx).count { it in mines } else 0
                        val bg = when {
                            showMine -> Color(0xFFE05A5A).copy(alpha = 0.25f)
                            isRevealed -> VerseColors.PcBgCard
                            else -> VerseColors.PcAccent.copy(alpha = 0.14f)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(4.dp))
                                .background(bg)
                                .pointerInput(idx, flagMode, status) {
                                    detectTapGestures(
                                        onTap = { if (flagMode) toggleFlag(idx) else reveal(idx) },
                                        onLongPress = { if (!flagMode) toggleFlag(idx) }
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val label = when {
                                showMine -> "✸"
                                isFlag -> "⚑"
                                isRevealed && adj > 0 -> adj.toString()
                                else -> ""
                            }
                            if (label.isNotEmpty()) {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        showMine -> Color(0xFFE05A5A)
                                        isFlag -> VerseColors.PcOrange
                                        adj == 1 -> Color(0xFF1E88E5)
                                        adj == 2 -> Color(0xFF43A047)
                                        adj == 3 -> Color(0xFFE53935)
                                        else -> VerseColors.PcTextPrimary
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        "长按可标旗，先点开一格才会生成雷区",
        fontSize = 10.sp,
        color = VerseColors.PcTextMuted,
        modifier = Modifier.align(Alignment.CenterHorizontally)
    )
}

// ==================== 记忆翻牌 ====================

@Composable
fun CardState.MemoryMatchCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "memory")) }
    var open by remember { mutableStateOf(false) }
            GameEntryCard("记忆翻牌", "16 张牌两两配对", "最少步数 $best") { open = true }
    if (open) {
        HomeGameDialog("记忆翻牌", { open = false }) {
            MemoryMatchBoard { best = HomeGameStore.recordMin(context, "memory", it) }
        }
    }
}

@Composable
private fun ColumnScope.MemoryMatchBoard(onWin: (Int) -> Unit) {
    val symbols = listOf("★", "♥", "♦", "♣", "▲", "●", "■", "✦")
    var cards by remember { mutableStateOf(emptyList<String>()) }
    var flipped by remember { mutableStateOf(emptyList<Int>()) }
    var matched by remember { mutableStateOf(emptySet<Int>()) }
    var moves by remember { mutableIntStateOf(0) }
    var won by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun reset() {
        cards = (symbols + symbols).shuffled()
        flipped = emptyList()
        matched = emptySet()
        moves = 0
        won = false
    }
    if (cards.isEmpty()) {
        LaunchedEffect(Unit) { reset() }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("步数 $moves", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.width(8.dp))
        if (won) Text("全部配对！", fontSize = 11.sp, color = VerseColors.PcGreen)
        Spacer(Modifier.weight(1f))
        GhostAction("重开") { reset() }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(VerseColors.PcBgSecondary)
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            for (r in 0 until 4) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (c in 0 until 4) {
                        val idx = r * 4 + c
                        val isFaceUp = idx in flipped || idx in matched
                        val bg = when {
                            idx in matched -> VerseColors.PcAccent.copy(alpha = 0.22f)
                            isFaceUp -> VerseColors.PcBgCard
                            else -> VerseColors.PcAccent.copy(alpha = 0.85f)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(8.dp))
                                .background(bg)
                                .clickable(enabled = idx !in matched && flipped.size < 2 && idx !in flipped) {
                                    if (idx in matched || idx in flipped) return@clickable
                                    val nextFlipped = flipped + idx
                                    flipped = nextFlipped
                                    if (nextFlipped.size == 2) {
                                        moves++
                                        val a = nextFlipped[0]
                                        val b = nextFlipped[1]
                                        if (cards[a] == cards[b]) {
                                            matched = matched + a + b
                                            flipped = emptyList()
                                            if (matched.size == 16) {
                                                won = true
                                                onWin(moves)
                                            }
                                        } else {
                                            scope.launch {
                                                delay(650)
                                                flipped = emptyList()
                                            }
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isFaceUp) cards.getOrElse(idx) { "" } else "?",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isFaceUp) VerseColors.PcAccent else Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==================== 数字华容道 ====================

@Composable
fun CardState.SlidePuzzleCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "puzzle")) }
    var open by remember { mutableStateOf(false) }
            GameEntryCard("数字华容道", "3x3 滑块拼回 1-8", "最少步数 $best") { open = true }
    if (open) {
        HomeGameDialog("数字华容道", { open = false }) {
            SlidePuzzleBoard { best = HomeGameStore.recordMin(context, "puzzle", it) }
        }
    }
}

@Composable
private fun ColumnScope.SlidePuzzleBoard(onWin: (Int) -> Unit) {
    var grid by remember { mutableStateOf(IntArray(9)) }
    var moves by remember { mutableIntStateOf(0) }
    var won by remember { mutableStateOf(false) }

    fun reset() {
        val g = IntArray(9) { if (it == 8) 0 else it + 1 }
        var blank = 8
        repeat(200) {
            val r = blank / 3
            val c = blank % 3
            val options = mutableListOf<Int>()
            if (r > 0) options.add(blank - 3)
            if (r < 2) options.add(blank + 3)
            if (c > 0) options.add(blank - 1)
            if (c < 2) options.add(blank + 1)
            val pick = options.random()
            g[blank] = g[pick]
            g[pick] = 0
            blank = pick
        }
        grid = g
        moves = 0
        won = false
    }
    if (grid.all { it == 0 }) {
        LaunchedEffect(Unit) { reset() }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("步数 $moves", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.width(8.dp))
        if (won) Text("拼好了！", fontSize = 11.sp, color = VerseColors.PcGreen)
        Spacer(Modifier.weight(1f))
        GhostAction("重开") { reset() }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(VerseColors.PcBgSecondary)
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (r in 0 until 3) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in 0 until 3) {
                        val idx = r * 3 + c
                        val value = grid[idx]
                        val canMove = value != 0 && run {
                            val blank = grid.indexOf(0)
                            val br = blank / 3
                            val bc = blank % 3
                            (kotlin.math.abs(br - r) + kotlin.math.abs(bc - c)) == 1
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (value == 0) Color.Transparent else VerseColors.PcAccent.copy(alpha = if (canMove) 0.85f else 0.62f))
                                .clickable(enabled = canMove && !won) {
                                    if (!canMove || won) return@clickable
                                    val g = grid.copyOf()
                                    val blank = g.indexOf(0)
                                    g[blank] = value
                                    g[idx] = 0
                                    grid = g
                                    moves++
                                    if (g.withIndex().all { (i, v) -> if (i == 8) v == 0 else v == i + 1 }) {
                                        won = true
                                        onWin(moves)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (value != 0) {
                                Text(value.toString(), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ==================== 贪吃蛇 ====================

@Composable
fun CardState.SnakeCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "snake")) }
    var open by remember { mutableStateOf(false) }
    GameEntryCard("贪吃蛇", "方向键控制，吃食物变长", "最高分 $best") { open = true }
    if (open) {
        HomeGameDialog("贪吃蛇", { open = false }) {
            SnakeBoard { best = HomeGameStore.recordScore(context, "snake", it) }
        }
    }
}

@Composable
private fun ColumnScope.SnakeBoard(onScore: (Int) -> Unit) {
    val cols = 12
    val rows = 12
    var snake by remember { mutableStateOf(listOf(6 * cols + 6, 6 * cols + 5, 6 * cols + 4)) }
    var dir by remember { mutableIntStateOf(1) } // 0 up,1 right,2 down,3 left
    var nextDir by remember { mutableIntStateOf(1) }
    var food by remember { mutableIntStateOf(5 * cols + 8) }
    var running by remember { mutableStateOf(true) }
    var dead by remember { mutableStateOf(false) }
    var score by remember { mutableIntStateOf(0) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun spawnFood(body: List<Int>): Int {
        val free = (0 until cols * rows).filter { it !in body }
        return if (free.isEmpty()) 0 else free[Random.nextInt(free.size)]
    }

    fun reset() {
        snake = listOf(6 * cols + 6, 6 * cols + 5, 6 * cols + 4)
        dir = 1
        nextDir = 1
        food = spawnFood(snake)
        running = true
        dead = false
        score = 0
    }

    fun turn(nd: Int) {
        if (!running) return
        // 不能 180 度掉头
        if ((nd + 2) % 4 != dir) nextDir = nd
    }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        while (running) {
            delay(220)
            dir = nextDir
            val head = snake.first()
            val hr = head / cols
            val hc = head % cols
            val nr = hr + when (dir) { 0 -> -1; 2 -> 1; else -> 0 }
            val nc = hc + when (dir) { 3 -> -1; 1 -> 1; else -> 0 }
            if (nr !in 0 until rows || nc !in 0 until cols) {
                dead = true
                running = false
                onScore(score)
                break
            }
            val nextHead = nr * cols + nc
            if (nextHead in snake && nextHead != snake.last()) {
                dead = true
                running = false
                onScore(score)
                break
            }
            val grew = nextHead == food
            val newSnake = if (grew) listOf(nextHead) + snake else listOf(nextHead) + snake.dropLast(1)
            snake = newSnake
            if (grew) {
                score += 1
                food = spawnFood(newSnake)
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("得分 $score", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.width(8.dp))
        if (dead) Text("撞到了", fontSize = 11.sp, color = Color(0xFFE05A5A))
        Spacer(Modifier.weight(1f))
        GhostAction(if (running) "暂停" else if (dead) "重开" else "继续") {
            if (dead) reset() else running = !running
        }
    }
    Spacer(Modifier.height(6.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(1f)
                .onSizeChanged { size = it }
                .clip(RoundedCornerShape(10.dp))
                .background(VerseColors.PcBgSecondary)
        ) {
            val cw = this.size.width / cols
            val ch = this.size.height / rows
            // 棋盘格
            for (r in 0 until rows) for (c in 0 until cols) {
                if ((r + c) % 2 == 0) {
                    drawRect(
                        color = VerseColors.PcBgTertiary.copy(alpha = 0.45f),
                        topLeft = Offset(c * cw, r * ch),
                        size = Size(cw, ch)
                    )
                }
            }
            // 食物
            drawCircle(
                color = VerseColors.PcOrange,
                radius = minOf(cw, ch) * 0.32f,
                center = Offset((food % cols + 0.5f) * cw, (food / cols + 0.5f) * ch)
            )
            // 蛇身
            snake.forEachIndexed { index, cell ->
                drawRoundRect(
                    color = if (index == 0) VerseColors.PcAccent else VerseColors.PcAccent.copy(alpha = 0.72f),
                    topLeft = Offset((cell % cols) * cw + cw * 0.08f, (cell / cols) * ch + ch * 0.08f),
                    size = Size(cw * 0.84f, ch * 0.84f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(minOf(cw, ch) * 0.22f)
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SmallAction("←", Modifier.weight(1f)) { turn(3) }
        SmallAction("↑", Modifier.weight(1f)) { turn(0) }
        SmallAction("↓", Modifier.weight(1f)) { turn(2) }
        SmallAction("→", Modifier.weight(1f)) { turn(1) }
    }
}

// ==================== 俄罗斯方块 ====================

private val TETRIS_SHAPES: List<List<Pair<Int, Int>>> = listOf(
    listOf(0 to 1, 1 to 1, 2 to 1, 3 to 1), // I
    listOf(1 to 0, 2 to 0, 1 to 1, 2 to 1), // O
    listOf(1 to 0, 0 to 1, 1 to 1, 2 to 1), // T
    listOf(1 to 0, 2 to 0, 0 to 1, 1 to 1), // S
    listOf(0 to 0, 1 to 0, 1 to 1, 2 to 1), // Z
    listOf(0 to 0, 0 to 1, 1 to 1, 2 to 1), // J
    listOf(2 to 0, 0 to 1, 1 to 1, 2 to 1)  // L
)

private val TETRIS_COLORS = listOf(
    Color(0xFF29B6F6), Color(0xFFFFCA28), Color(0xFFAB47BC), Color(0xFF66BB6A),
    Color(0xFFEF5350), Color(0xFF42A5F5), Color(0xFFFF7043)
)

@Composable
fun CardState.TetrisCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "tetris")) }
    var open by remember { mutableStateOf(false) }
    GameEntryCard("俄罗斯方块", "消除整行得分", "最高分 $best") { open = true }
    if (open) {
        HomeGameDialog("俄罗斯方块", { open = false }) {
            TetrisBoard { best = HomeGameStore.recordScore(context, "tetris", it) }
        }
    }
}

@Composable
private fun ColumnScope.TetrisBoard(onScore: (Int) -> Unit) {
    val cols = 10
    val rows = 14
    var board by remember { mutableStateOf(IntArray(rows * cols)) }
    var cells by remember { mutableStateOf(emptyList<Pair<Int, Int>>()) }
    var px by remember { mutableIntStateOf(3) }
    var py by remember { mutableIntStateOf(0) }
    var colorIdx by remember { mutableIntStateOf(0) }
    var nextColorIdx by remember { mutableIntStateOf(0) }
    var score by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(true) }
    var gameOver by remember { mutableStateOf(false) }
    var tickMs by remember { mutableIntStateOf(550) }

    fun collides(testCells: List<Pair<Int, Int>>, x: Int, y: Int, b: IntArray): Boolean {
        return testCells.any { (cx, cy) ->
            val nx = x + cx
            val ny = y + cy
            nx !in 0 until cols || ny >= rows || (ny >= 0 && b[ny * cols + nx] != 0)
        }
    }

    fun spawn() {
        val shape = TETRIS_SHAPES[Random.nextInt(TETRIS_SHAPES.size)]
        val nextX = 3
        val nextY = 0
        cells = shape
        px = nextX
        py = nextY
        colorIdx = nextColorIdx
        nextColorIdx = Random.nextInt(TETRIS_COLORS.size)
        if (collides(shape, nextX, nextY, board)) {
            gameOver = true
            running = false
            onScore(score)
        }
    }

    fun lock() {
        val b = board.copyOf()
        cells.forEach { (cx, cy) ->
            val x = px + cx
            val y = py + cy
            if (y in 0 until rows && x in 0 until cols) b[y * cols + x] = colorIdx + 1
        }
        // 消行
        var cleared = 0
        val kept = mutableListOf<Int>()
        for (r in 0 until rows) {
            var full = true
            for (c in 0 until cols) if (b[r * cols + c] == 0) { full = false; break }
            if (full) {
                cleared++
            } else {
                for (c in 0 until cols) kept.add(b[r * cols + c])
            }
        }
        val newBoard = IntArray(rows * cols)
        if (cleared > 0) {
            val offset = cleared * cols
            for (i in kept.indices) newBoard[i + offset] = kept[i]
            repeat(cleared) {
                // 顶部补空行
            }
            score += when (cleared) { 1 -> 100; 2 -> 300; 3 -> 500; else -> 800 }
            tickMs = (550 - (score / 500) * 45).coerceAtLeast(140)
            onScore(score)
        } else {
            for (i in b.indices) newBoard[i] = b[i]
        }
        board = newBoard
        spawn()
    }

    fun drop() {
        if (!running || gameOver) return
        if (!collides(cells, px, py + 1, board)) {
            py += 1
        } else {
            lock()
        }
    }

    fun move(dx: Int) {
        if (!running || gameOver) return
        if (!collides(cells, px + dx, py, board)) px += dx
    }

    fun rotate() {
        if (!running || gameOver) return
        // 4x4 内顺时针旋转
        val rotated = cells.map { (x, y) -> (3 - y) to x }
        // 归一化到左上（避免旋转后偏移）
        val minX = rotated.minOf { it.first }
        val minY = rotated.minOf { it.second }
        val norm = rotated.map { (x, y) -> (x - minX) to (y - minY) }
        if (!collides(norm, px, py, board)) cells = norm
    }

    if (cells.isEmpty() && !gameOver) {
        LaunchedEffect(Unit) {
            nextColorIdx = Random.nextInt(TETRIS_COLORS.size)
            spawn()
        }
    }

    LaunchedEffect(running, tickMs) {
        if (!running) return@LaunchedEffect
        while (running) {
            delay(tickMs.toLong())
            drop()
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("得分 $score", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.width(8.dp))
        if (gameOver) Text("游戏结束", fontSize = 11.sp, color = Color(0xFFE05A5A))
        Spacer(Modifier.weight(1f))
        GhostAction(if (gameOver) "重开" else if (running) "暂停" else "继续") {
            if (gameOver) {
                board = IntArray(rows * cols)
                cells = emptyList()
                score = 0
                tickMs = 550
                gameOver = false
                running = true
                nextColorIdx = Random.nextInt(TETRIS_COLORS.size)
            } else {
                running = !running
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(cols.toFloat() / rows)
                .clip(RoundedCornerShape(8.dp))
                .background(VerseColors.PcBgSecondary)
        ) {
            val cw = size.width / cols
            val ch = size.height / rows
            for (r in 0 until rows) for (c in 0 until cols) {
                if ((r + c) % 2 == 0) {
                    drawRect(
                        color = VerseColors.PcBgTertiary.copy(alpha = 0.4f),
                        topLeft = Offset(c * cw, r * ch),
                        size = Size(cw, ch)
                    )
                }
                val v = board[r * cols + c]
                if (v > 0) {
                    drawRect(
                        color = TETRIS_COLORS[(v - 1) % TETRIS_COLORS.size],
                        topLeft = Offset(c * cw + cw * 0.06f, r * ch + ch * 0.06f),
                        size = Size(cw * 0.88f, ch * 0.88f)
                    )
                }
            }
            cells.forEach { (cx, cy) ->
                val x = px + cx
                val y = py + cy
                if (y in 0 until rows && x in 0 until cols) {
                    drawRect(
                        color = TETRIS_COLORS[colorIdx % TETRIS_COLORS.size],
                        topLeft = Offset(x * cw + cw * 0.06f, y * ch + ch * 0.06f),
                        size = Size(cw * 0.88f, ch * 0.88f)
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        SmallAction("←", Modifier.weight(1f)) { move(-1) }
        SmallAction("转", Modifier.weight(1f)) { rotate() }
        SmallAction("→", Modifier.weight(1f)) { move(1) }
        SmallAction("↓", Modifier.weight(1f)) { drop() }
    }
}

// ==================== 桌面弹球 ====================

@Composable
fun CardState.PhysicsBallCardContent() {
    val context = LocalContext.current
    var best by remember { mutableIntStateOf(HomeGameStore.bestScore(context, "physics")) }
    var open by remember { mutableStateOf(false) }
    GameEntryCard("桌面弹球", "点按给小球一个冲量", "最高弹跳 $best") { open = true }
    if (open) {
        HomeGameDialog("桌面弹球", { open = false }) {
            PhysicsBallBoard { best = HomeGameStore.recordScore(context, "physics", it) }
        }
    }
}

@Composable
private fun ColumnScope.PhysicsBallBoard(onScore: (Int) -> Unit) {
    val density = LocalDensity.current
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var pos by remember { mutableStateOf(Offset.Zero) }
    var vel by remember { mutableStateOf(Offset.Zero) }
    var bounces by remember { mutableIntStateOf(0) }
    var lastTime by remember { mutableStateOf(0L) }
    val radius = with(density) { 18.dp.toPx() }

    LaunchedEffect(boxSize) {
        if (boxSize.width > 0 && boxSize.height > 0 && pos == Offset.Zero) {
            pos = Offset(boxSize.width / 2f, boxSize.height / 2f)
            vel = Offset(220f, -180f)
        }
    }
    LaunchedEffect(Unit) {
        lastTime = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - lastTime) / 1_000_000_000f).coerceIn(0f, 0.032f)
                lastTime = now
                if (boxSize.width > 0 && boxSize.height > 0) {
                    var p = pos
                    var v = vel
                    val gravity = 900f
                    v = Offset(v.x, v.y + gravity * dt)
                    p = Offset(p.x + v.x * dt, p.y + v.y * dt)
                    var bounced = false
                    if (p.x < radius) { p = Offset(radius, p.y); v = Offset(-v.x * 0.82f, v.y); bounced = true }
                    if (p.x > boxSize.width - radius) { p = Offset(boxSize.width - radius, p.y); v = Offset(-v.x * 0.82f, v.y); bounced = true }
                    if (p.y < radius) { p = Offset(p.x, radius); v = Offset(v.x, -v.y * 0.82f); bounced = true }
                    if (p.y > boxSize.height - radius) {
                        p = Offset(p.x, boxSize.height - radius)
                        v = Offset(v.x * 0.985f, -v.y * 0.82f)
                        if (kotlin.math.abs(v.y) < 40f) v = Offset(v.x, 0f)
                        bounced = true
                    }
                    if (bounced) {
                        bounces++
                        if (bounces % 10 == 0) onScore(bounces)
                    }
                    pos = p
                    vel = v
                }
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("弹跳 $bounces", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.weight(1f))
        GhostAction("重置") {
            vel = Offset(220f, -180f)
            pos = Offset(boxSize.width / 2f, boxSize.height / 2f)
            bounces = 0
        }
    }
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(VerseColors.PcBgSecondary)
            .onSizeChanged { boxSize = it }
            .pointerInput(boxSize) {
                detectTapGestures { tap ->
                    val center = pos
                    val dx = tap.x - center.x
                    val dy = tap.y - center.y
                    val dist = hypot(dx, dy).coerceAtLeast(1f)
                    // 远离小球/位置越高给越大冲量，并保证一个向上的分量
                    val power = 900f + (1f - (tap.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)) * 700f
                    vel = vel + Offset(dx / dist * power, dy / dist * power - 250f)
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                color = VerseColors.PcAccent.copy(alpha = 0.18f),
                radius = radius * 1.9f,
                center = pos
            )
            drawCircle(color = VerseColors.PcAccent, radius = radius, center = pos)
            drawCircle(
                color = Color.White.copy(alpha = 0.65f),
                radius = radius * 0.28f,
                center = Offset(pos.x - radius * 0.3f, pos.y - radius * 0.3f)
            )
        }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        "点按空白处把小球弹起来",
        fontSize = 10.sp,
        color = VerseColors.PcTextMuted,
        modifier = Modifier.align(Alignment.CenterHorizontally)
    )
}
