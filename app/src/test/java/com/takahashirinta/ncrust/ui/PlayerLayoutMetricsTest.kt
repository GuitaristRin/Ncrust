package com.takahashirinta.ncrust.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * issue #47 的回归锁：Sony NW-ZX500（720×1280 @360dpi，Android 9）实测场景。
 *
 * 该机上 `screenHeightDp` 已是内容区高度（已扣状态栏 24dp / 导航栏 48dp），
 * WindowInsets 仍然非 0。旧公式重复扣除系统栏，在 1.4.3 上量得 164px ≈ 72.9dp 空白。
 */
class PlayerLayoutMetricsTest {

    private val density = 2.25f // 360dpi

    private fun dp(value: Float) = value * density

    // 设备参数（issue #47）
    private val statusBarPx = dp(24f)      // 54px
    private val navBarPx = dp(48f)         // 108px
    private val bottomNavPx = dp(56f)      // 126px
    private val miniBarPx = dp(56f)        // 126px
    private val fullScreenPx = 1280f
    private val contentAreaPx = fullScreenPx - statusBarPx - navBarPx // screenHeightDp 口径

    /** miniBar 底边的绝对坐标：位移 + 状态栏 padding + miniBar 高度。 */
    private fun miniBarBottomPx(offset: Float) = offset + statusBarPx + miniBarPx

    /** 底部导航顶边（miniBar 应该贴住的位置）。 */
    private val bottomNavTopPx = fullScreenPx - navBarPx - bottomNavPx

    @Test
    fun `content-area screenHeightDp puts miniBar flush above bottom nav`() {
        val displayHeight = PlayerLayoutMetrics.displayHeightPx(
            screenHeightPx = contentAreaPx,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            measuredRootPx = fullScreenPx
        )
        assertEquals(fullScreenPx, displayHeight, 0.01f)

        val offset = PlayerLayoutMetrics.collapsedOffsetY(
            displayHeightPx = displayHeight,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            bottomNavHeightPx = bottomNavPx,
            miniBarHeightPx = miniBarPx
        )
        assertEquals(bottomNavTopPx, miniBarBottomPx(offset), 0.01f)
    }

    @Test
    fun `full-height screenHeightDp puts miniBar flush above bottom nav`() {
        // 新系统 edge-to-edge：screenHeightDp 就是整屏高度，根布局实测同样等于整屏。
        val displayHeight = PlayerLayoutMetrics.displayHeightPx(
            screenHeightPx = fullScreenPx,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            measuredRootPx = fullScreenPx
        )
        assertEquals(fullScreenPx, displayHeight, 0.01f)

        val offset = PlayerLayoutMetrics.collapsedOffsetY(
            displayHeightPx = displayHeight,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            bottomNavHeightPx = bottomNavPx,
            miniBarHeightPx = miniBarPx
        )
        assertEquals(bottomNavTopPx, miniBarBottomPx(offset), 0.01f)
    }

    @Test
    fun `pre-layout fallback follows content-area convention`() {
        // 首帧根布局尚未测量：按「内容区 + 两侧系统栏」还原物理高度，与 #47 的修正一致。
        val displayHeight = PlayerLayoutMetrics.displayHeightPx(
            screenHeightPx = contentAreaPx,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            measuredRootPx = 0f
        )
        assertEquals(fullScreenPx, displayHeight, 0.01f)
    }

    @Test
    fun `old formula reproduces issue 47 gap`() {
        // 旧公式：直接用内容区高度再减系统栏 —— 162px ≈ 72dp 的空白（与 issue 实测 164px 同量级）。
        val oldOffset = contentAreaPx - navBarPx - bottomNavPx - miniBarPx - statusBarPx
        val gap = bottomNavTopPx - miniBarBottomPx(oldOffset)
        assertEquals(162f, gap, 0.01f)
        assertEquals(72f, gap / density, 0.5f)
    }

    @Test
    fun `wide layout has no bottom nav`() {
        // 宽屏 sidebar 布局：navBar 高度记 0，miniBar 直接贴系统导航栏上沿。
        val offset = PlayerLayoutMetrics.collapsedOffsetY(
            displayHeightPx = fullScreenPx,
            statusBarPx = statusBarPx,
            navBarPx = navBarPx,
            bottomNavHeightPx = 0f,
            miniBarHeightPx = miniBarPx
        )
        assertEquals(fullScreenPx - navBarPx, miniBarBottomPx(offset), 0.01f)
    }
}
