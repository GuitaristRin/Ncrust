package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.takahashirinta.ncrust.ui.HeightClass
import com.takahashirinta.ncrust.ui.LocalHeightClass
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroColors
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroTypography
import io.github.takahashirinta.kanesumi.core.theme.MetroText

/**
 * 四个主页面共用的大字页头（系统栏由 MainScreen 统一 padding）。
 *
 * 46sp 细体只给高度充裕的屏：矮屏上页头加留白会吃掉约两成高度
 * （参 docs/small-screen/research.md），Compact / Tiny 仍用 34sp。
 */
@Composable
fun PageHeading(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    val type = LocalMetroTypography.current
    val roomy = LocalHeightClass.current == HeightClass.Regular
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = if (roomy) 20.dp else 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MetroText(
            title,
            color = LocalMetroColors.current.onBackground,
            style = if (roomy) type.header else type.pageHeading,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        actions()
    }
}

/**
 * 详情页标题：短名用 34sp 细体撑住版面，长名退回 24sp，避免一个专辑名占掉三四行大字。
 * 宽度按「全角 2、半角 1」估，18 约等于窄屏让出播放按钮后的一行。
 */
@Composable
fun detailTitleStyle(title: String): TextStyle {
    val type = LocalMetroTypography.current
    val units = title.sumOf { c -> if (c.code >= 0x2E80) 2L else 1L }
    return if (units <= 18) type.pageHeading else type.title
}
