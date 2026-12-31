package com.takahashirinta.ncrust.ui.player

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.takahashirinta.kanesumi.controls.MetroLyricLine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 当前行停在视口的这个高度。 */
private const val AnchorFraction = 0.36f
/** 列表比视口上下各多铺的比例：滑动途中，刚离开和将进入的行都还在，不会露空。 */
private const val OverscanTop = 0.6f
private const val OverscanBottom = 0.36f
private const val InactiveScale = 0.82f
private const val ResumeFollowMs = 5_000L
/** 入场时每行升起的距离。 */
private val EnterRise = 36.dp

/**
 * 歌词面板。动画帧内只改图层属性：不布局、不重组，字形也不随缩放重新栅格化。
 * 换行动画见 [LyricsMotion]。
 *
 * 不用库里的 MetroLyricsPanel：它逐帧滚动列表、整屏切换颜色，改它会牵动公开接口。
 */
@Composable
internal fun LyricsPanel(
    lines: List<MetroLyricLine>,
    currentPositionMillis: () -> Long,
    isVisible: Boolean,
    forcedLocateTrigger: Int,
    enabled: Boolean,
    currentColor: Color,
    pastColor: Color,
    futureColor: Color,
    textStyle: TextStyle,
    translationStyle: TextStyle,
    onLineClick: (Long) -> Unit,
    onUserScrolled: () -> Unit,
    modifier: Modifier = Modifier,
    /** 首次出现时是否逐行升起；同一首歌只换译文时不需要。 */
    rise: Boolean = true,
) {
    val position by rememberUpdatedState(currentPositionMillis)
    val userScrolled by rememberUpdatedState(onUserScrolled)
    val lineClick by rememberUpdatedState(onLineClick)
    val listState = rememberLazyListState()
    val motion = remember(lines) { LyricsMotion(lines.size) }
    val index by remember(lines) { derivedStateOf { currentLyricIndex(lines, position()) } }
    var following by remember { mutableStateOf(true) }
    // 只用来判断「这次定位是不是一次新的露面」，不参与重组。
    val placed = remember(lines) { booleanArrayOf(false) }
    val risePx = with(LocalDensity.current) { EnterRise.toPx() }

    BoxWithConstraints(
        modifier
            .clipToBounds()
            .semantics {
                val line = lines.getOrNull(index)
                text = AnnotatedString(listOfNotNull(line?.text, line?.translation?.ifEmpty { null }).joinToString("\n"))
                liveRegion = LiveRegionMode.Polite
            }
    ) {
        val viewport = constraints.maxHeight
        val top = (viewport * OverscanTop).toInt()
        val bottom = (viewport * OverscanBottom).toInt()

        LaunchedEffect(lines, isVisible, forcedLocateTrigger, viewport) {
            if (!isVisible) {
                placed[0] = false
                return@LaunchedEffect
            }
            // 先直接到位：新露面时逐行升起，其余情况（展开卡片、尺寸变化）不加动画。
            following = true
            listState.scrollToItem(index.coerceAtLeast(0))
            var move = launch(start = CoroutineStart.UNDISPATCHED) {
                if (!placed[0] && rise) motion.enter(index, risePx) else motion.snapTo(index)
            }
            placed[0] = true

            snapshotFlow { index to following }.collect { (target, follow) ->
                val item = target.coerceAtLeast(0)
                fun offset() = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == item }?.offset
                val before = offset()
                if (target == motion.current && (!follow || before == 0)) return@collect
                var delta = 0f
                if (follow) {
                    val backward = target < motion.current || item < listState.firstVisibleItemIndex
                    listState.scrollToItem(item)
                    // 跨得太远时只滑多铺出来的那一段，否则途中会露空。
                    val moved = before?.let { it - (offset() ?: 0) } ?: if (backward) -bottom else top
                    delta = moved.coerceIn(-bottom, top).toFloat()
                }
                // 与瞬移同一帧换算起点，晚一帧就会闪。
                move.cancel()
                move = launch(start = CoroutineStart.UNDISPATCHED) { motion.animateTo(target, delta) }
            }
        }

        // 手动滚动后停止跟随；松手静止 5 秒后滑回当前行。
        LaunchedEffect(listState) {
            var resume: Job? = null
            listState.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) {
                    resume?.cancel()
                    if (following) userScrolled()
                    following = false
                } else if (it is DragInteraction.Stop || it is DragInteraction.Cancel) {
                    resume?.cancel()
                    resume = launch {
                        do delay(ResumeFollowMs) while (listState.isScrollInProgress)
                        following = true
                    }
                }
            }
        }

        val density = LocalDensity.current
        val padding = remember(viewport, density) {
            with(density) {
                PaddingValues(
                    top = (top + viewport * AnchorFraction).toDp(),
                    bottom = (bottom + viewport * (1f - AnchorFraction)).toDp()
                )
            }
        }
        LazyColumn(
            state = listState,
            userScrollEnabled = enabled,
            contentPadding = padding,
            modifier = Modifier.layout { measurable, c ->
                val height = viewport + top + bottom
                val placeable = measurable.measure(c.copy(minHeight = height, maxHeight = height))
                layout(placeable.width, viewport) { placeable.place(0, -top) }
            }
        ) {
            itemsIndexed(lines, key = { i, _ -> i }) { i, line ->
                // 派生值不变就不触发重画：换行时真正重画文字的只有进出焦点的那两行。
                val focus by remember(motion, i) { derivedStateOf { motion.focus(i) } }
                val past by remember(motion, i) { derivedStateOf { motion.past(i) } }
                val tint = { lerp(lerp(futureColor, pastColor, past), currentColor, focus) }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .pointerInput(enabled, line.timestampMillis) {
                            if (enabled) detectTapGestures {
                                following = true
                                lineClick(line.timestampMillis)
                            }
                        }
                        .graphicsLayer { translationY = motion.shift(i) }
                        .padding(vertical = 10.dp)
                        .graphicsLayer {
                            alpha = motion.shown(i)
                            val scale = InactiveScale + (1f - InactiveScale) * focus
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            // 缩放作用在已画好的整行上；否则每帧都是新字号，大字要逐帧重新栅格化。
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                ) {
                    BasicText(line.text, Modifier.fillMaxWidth(), style = textStyle, color = { tint() })
                    if (line.translation.isNotEmpty()) BasicText(
                        line.translation,
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        style = translationStyle,
                        color = { tint().let { it.copy(alpha = it.alpha * 0.6f) } }
                    )
                }
            }
        }
    }
}

/** 时间戳不晚于 [positionMs] 的最后一行；还没到第一行时为 -1。[lines] 按时间升序。 */
internal fun currentLyricIndex(lines: List<MetroLyricLine>, positionMs: Long): Int {
    var lo = 0
    var hi = lines.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].timestampMillis <= positionMs) lo = mid + 1 else hi = mid
    }
    return lo - 1
}
