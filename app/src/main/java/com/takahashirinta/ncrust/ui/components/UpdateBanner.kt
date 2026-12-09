package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.takahashirinta.ncrust.ui.i18n.LocalStrings
import com.takahashirinta.ncrust.update.UpdateService
import io.github.takahashirinta.kanesumi.controls.MetroInfoBar
import io.github.takahashirinta.kanesumi.controls.MetroInfoBarSeverity
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroColors

/**
 * 「发现新版本 X.Y.Z · 查看」横幅（用户页顶部）。
 *
 * 与登录失效横幅（[SessionExpiredBanner]）同一套视觉语言：UWP InfoBar 淡底、直角、
 * 无圆角、左右贴边。区别只在语义档——更新是好事，用 Informational 而非 Warning。
 *
 * 这一行就是「不打扰」的落点：不弹窗、不发通知，只在用户自己打开用户页时出现一行。
 */
@Composable
fun UpdateAvailableBanner(
    version: String,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalStrings.current
    // 2026-12-09 视觉方案：与登录失效横幅同一件 InfoBar，语义档改为 Informational
    // ——更新是好事，不该用警告图标。整条可点（文案自带「查看」）。
    Box(modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        MetroInfoBar(
            message = strings.updateAvailableBanner(version),
            severity = MetroInfoBarSeverity.Informational,
        )
    }
}

/**
 * 底部导航「用户」图标右上角的小圆点。
 *
 * 只画圆点、不碰 Kanesumi 的 `MetroBottomNav`（`MetroBottomNavItem` 没有角标字段，
 * 且库对 Ncrust 只读）：这里叠在底部导航那一层 Box 上，按 4 等分算出第 4 格的位置。
 *
 * 位置假设（与库的布局一致）：56dp 高的导航里，图标 22dp + 间隔 2dp + label 一行
 * （11sp / 行高 14sp）共 38dp 竖直居中 → 图标上沿 9dp、中心 20dp，圆点落在图标右上角。
 * 注意：字号缩放（fontScale）调大时 label 变高、图标整体上移，圆点不会跟着走
 * ——这里刻意不引额外的布局依赖，真机上按需再校。
 *
 * 状态由本组件自己订阅：更新状态不该读进 MainScreen 的重组作用域，
 * 否则每次检查（冷启动后一次）都会重组整个主界面。
 */
@Composable
fun UpdateNavDot(modifier: Modifier = Modifier) {
    val strings = LocalStrings.current
    val state by UpdateService.state.collectAsState()
    if (!state.shouldNotify) return
    val accent = LocalMetroColors.current.primary
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = strings.updateDotDesc }
    ) {
        val cellWidth = size.width / TAB_COUNT
        // 第 4 格（index 3）的中心，再往图标右上方偏一点。
        val centerX = cellWidth * (USER_TAB_INDEX + 0.5f) + 9.dp.toPx()
        drawCircle(
            color = accent,
            radius = 3.5.dp.toPx(),
            center = Offset(centerX, 10.dp.toPx())
        )
    }
}

private const val TAB_COUNT = 4
private const val USER_TAB_INDEX = 3

