package com.takahashirinta.ncrust.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import kotlin.math.abs
import kotlin.math.min

/**
 * 歌词换行动画的状态：一个 0→1 的时钟，加上每行各自的起点。
 *
 * 换行时列表一次布局到位，视觉上再由 [shift] 把每行从旧位置滑到新位置，动画帧内
 * 没有布局。旧做法 animateScrollToItem 每帧重排列表，弹簧又与缩放的节奏对不上。
 *
 * 上一次动画没走完就换行时，以各行当前的画面值为新起点，不会跳。
 * 所有取值函数都读 [clock]，只应在 graphicsLayer / draw 阶段调用。
 */
internal class LyricsMotion(count: Int) {
    private val clock = Animatable(0f)
    private val fromShift = FloatArray(count)
    private val fromFocus = FloatArray(count)
    private val fromPast = FloatArray(count)
    /** 初始全 0：定位完成之前不显示，避免先闪一帧错误的位置。 */
    private val fromShown = FloatArray(count)
    private var forward = true
    private var stagger = StaggerMs.toFloat()

    /** 当前行；-1 表示还没唱到第一行。 */
    var current = -1
        private set

    /** 该行距最终位置还差多少像素。 */
    fun shift(index: Int): Float = shiftAt(index, clock.value)

    /** 1 = 当前行，0 = 其余行。 */
    fun focus(index: Int): Float = focusAt(index, clock.value)

    /** 1 = 已唱过，0 = 未唱到。 */
    fun past(index: Int): Float = pastAt(index, clock.value)

    /** 入场的不透明度，0→1。 */
    fun shown(index: Int): Float = shownAt(index, clock.value)

    suspend fun snapTo(index: Int) {
        settle(index, shift = 0f, shown = 1f)
        // 时钟可能本来就停在 1：先拨到别处，保证读过它的图层重画。
        clock.snapTo(0f)
        clock.snapTo(1f)
    }

    /** 入场：从当前行起逐行升起并显现。 */
    suspend fun enter(index: Int, rise: Float) {
        settle(index, shift = rise, shown = 0f)
        run()
    }

    /** [delta]：列表刚刚瞬移了多少像素，正值表示内容上移。 */
    suspend fun animateTo(index: Int, delta: Float) {
        retarget(index, delta, clock.value)
        run()
    }

    private suspend fun run() {
        clock.snapTo(0f)
        clock.animateTo(1f, tween(TotalMs, easing = LinearEasing))
    }

    internal fun settle(index: Int, shift: Float, shown: Float) {
        current = index
        forward = true
        stagger = StaggerMs.toFloat()
        fromShift.fill(shift)
        fromShown.fill(shown)
        for (i in fromFocus.indices) {
            fromFocus[i] = focusTarget(i)
            fromPast[i] = pastTarget(i)
        }
    }

    internal fun retarget(index: Int, delta: Float, now: Float) {
        for (i in fromShift.indices) {
            val shift = shiftAt(i, now)
            val focus = focusAt(i, now)
            val past = pastAt(i, now)
            fromShown[i] = shownAt(i, now)
            fromShift[i] = shift + delta
            fromFocus[i] = focus
            fromPast[i] = past
        }
        forward = delta >= 0f
        // 一次跨多行时位移大，同样的错开会把行距拉得过宽，按跨度收紧。
        stagger = StaggerMs.toFloat() / abs(index - current).coerceAtLeast(1)
        current = index
    }

    internal fun shiftAt(index: Int, now: Float): Float =
        fromShift[index] * (1f - eased(now * TotalMs - delay(index), MoveMs))

    internal fun shownAt(index: Int, now: Float): Float =
        mix(fromShown[index], 1f, eased(now * TotalMs - delay(index), MoveMs))

    private fun delay(index: Int): Float {
        // 行进方向上靠前的行先走，后面的依次跟上；间距只会先拉开再收拢，行与行不重叠。
        val behind = if (forward) index - current + 1 else current + 1 - index
        return behind.coerceIn(0, MaxStagger) * stagger
    }

    internal fun focusAt(index: Int, now: Float): Float =
        mix(fromFocus[index], focusTarget(index), eased(now * TotalMs, FocusMs))

    internal fun pastAt(index: Int, now: Float): Float =
        mix(fromPast[index], pastTarget(index), eased(now * TotalMs, FocusMs))

    private fun focusTarget(index: Int) = if (index == current) 1f else 0f
    private fun pastTarget(index: Int) = if (index < current) 1f else 0f
    private fun eased(elapsed: Float, duration: Int) = Ease.transform(min(elapsed / duration, 1f).coerceAtLeast(0f))
    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    internal companion object {
        const val MoveMs = 520
        const val FocusMs = 320
        const val StaggerMs = 20
        const val MaxStagger = 6
        const val TotalMs = MoveMs + StaggerMs * MaxStagger
        /** 与播放卡片同一条减速曲线，无过冲。 */
        private val Ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    }
}
