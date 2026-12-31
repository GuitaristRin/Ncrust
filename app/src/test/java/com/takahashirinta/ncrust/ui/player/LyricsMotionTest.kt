package com.takahashirinta.ncrust.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMotionTest {
    private val frames = (0..100).map { it / 100f }

    @Test
    fun everyLineStartsWhereItWasAndSettlesWithoutOvershoot() {
        val m = LyricsMotion(20).apply { retarget(5, 0f, 1f); retarget(6, 180f, 1f) }
        for (i in 0 until 20) {
            assertEquals(180f, m.shiftAt(i, 0f), 0.01f)
            assertEquals(0f, m.shiftAt(i, 1f), 0.01f)
            frames.zipWithNext { a, b -> assertTrue(m.shiftAt(i, b) <= m.shiftAt(i, a) + 0.001f) }
        }
    }

    /** 错开起步时行距只能拉开，不能挤到一起，前进和后退都一样。 */
    @Test
    fun staggerNeverMakesLinesOverlap() {
        for ((target, delta) in listOf(6 to 180f, 4 to -180f)) {
            val m = LyricsMotion(20).apply { retarget(5, 0f, 1f); retarget(target, delta, 1f) }
            for (t in frames) for (i in 0 until 19)
                assertTrue(m.shiftAt(i + 1, t) >= m.shiftAt(i, t) - 0.001f)
        }
    }

    /** 快歌里上一行还没停稳就换行：画面值必须连续，只叠加列表刚瞬移的距离。 */
    @Test
    fun interruptingKeepsWhatIsOnScreen() {
        val m = LyricsMotion(20).apply { retarget(5, 0f, 1f); retarget(6, 180f, 1f) }
        val shift = List(20) { m.shiftAt(it, 0.2f) }
        val focus = List(20) { m.focusAt(it, 0.2f) }
        m.retarget(7, 120f, 0.2f)
        for (i in 0 until 20) {
            assertEquals(shift[i] + 120f, m.shiftAt(i, 0f), 0.01f)
            assertEquals(focus[i], m.focusAt(i, 0f), 0.001f)
        }
        assertEquals(1f, m.focusAt(7, 1f), 0.001f)
        assertEquals(0f, m.focusAt(6, 1f), 0.001f)
    }

    /** 入场：全部从透明开始、停在原位；当前行不比它下面的行晚出现。 */
    @Test
    fun entranceRevealsFromCurrentLineDownwards() {
        val m = LyricsMotion(20)
        assertEquals("定位前不显示", 0f, m.shown(5), 0f)
        m.settle(5, shift = 90f, shown = 0f)
        for (i in 0 until 20) {
            assertEquals(0f, m.shownAt(i, 0f), 0.001f)
            assertEquals(1f, m.shownAt(i, 1f), 0.001f)
            assertEquals(0f, m.shiftAt(i, 1f), 0.01f)
        }
        for (t in frames) for (i in 5 until 19) assertTrue(m.shownAt(i, t) >= m.shownAt(i + 1, t) - 0.001f)
    }
}
