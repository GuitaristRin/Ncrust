package com.takahashirinta.ncrust.ui

/**
 * 播放卡片的落点计算。
 *
 * 为什么单独抽出来：`screenHeightDp` 的含义在 Android 版本 / 窗口形态之间不一致。
 * 在部分系统（issue #47：Sony NW-ZX500 / Android 9 实测）上，`Configuration.screenHeightDp`
 * 已经是「可用内容区」高度，**不含**状态栏与系统导航栏；而 `WindowInsets` 同时又是非 0。
 * 旧公式把两者直接相减，等于把系统栏扣了两次，miniBar 被抬高 24+48≈72dp，
 * 与底部导航之间多出一条空白，列表底部也多留一截。
 *
 * 正确做法：落点必须用**物理窗口高度**（根布局在 enableEdgeToEdge 下铺满整屏的实测高度），
 * 再减去系统导航栏、底部导航、miniBar 与状态栏。这样无论 `screenHeightDp` 采用哪种口径，
 * 结果都一致：
 *  - 内容区口径（Android 9）：`screenHeightPx + statusBar + navBar == 实测根高度`；
 *  - 整屏口径（新系统 edge-to-edge）：`screenHeightPx == 实测根高度`。
 *
 * 未完成首帧测量时回退到「内容区 + 两侧系统栏」，与 issue #47 给出的修正一致，
 * 只影响首帧，避免先按错误口径把 miniBar 放低。
 */
internal object PlayerLayoutMetrics {

    /**
     * 物理窗口高度（px）。
     *
     * @param screenHeightPx `LocalConfiguration.screenHeightDp` 换算值（口径因系统而异）
     * @param statusBarPx 状态栏高度（WindowInsets）
     * @param navBarPx 系统导航栏高度（WindowInsets）
     * @param measuredRootPx 根布局实测高度；未完成首帧测量时为 0
     */
    fun displayHeightPx(
        screenHeightPx: Float,
        statusBarPx: Float,
        navBarPx: Float,
        measuredRootPx: Float,
    ): Float = if (measuredRootPx > 0f) {
        // enableEdgeToEdge 下根布局就是整个窗口：这是唯一无口径歧义的高度来源。
        measuredRootPx
    } else {
        screenHeightPx + statusBarPx + navBarPx
    }

    /**
     * 折叠态卡片顶的相对位移：让 miniBar 底边正好落在底部导航顶边（或宽屏的系统栏之上）。
     *
     * miniBar 在卡片内部带 `statusBarsPadding()`，所以卡片顶要再上移一个状态栏高度，
     * 使 miniBar 内容而不是卡片背景贴住状态栏。
     */
    fun collapsedOffsetY(
        displayHeightPx: Float,
        statusBarPx: Float,
        navBarPx: Float,
        bottomNavHeightPx: Float,
        miniBarHeightPx: Float,
    ): Float = displayHeightPx - navBarPx - bottomNavHeightPx - miniBarHeightPx - statusBarPx
}
