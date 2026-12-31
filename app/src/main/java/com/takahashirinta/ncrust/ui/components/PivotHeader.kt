package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroColors
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroTypography
import io.github.takahashirinta.kanesumi.core.theme.MetroText
import kotlinx.coroutines.launch

/**
 * Lumia 度量的 Pivot 表头：24sp、字距 -25/1000、左右各 12dp，左对齐依次排开。
 * 选中项靠明暗区分，没有下划线；放不下时整行横滑，不缩字、不折行。
 *
 * 库里的 MetroPivot / MetroTabRow 是 16sp 等分标签，与 Win10 Mobile 官方度量不符，
 * 而改库要连带规格页与黄金图单独一轮（参 Kanesumi-assets/reference/README.md），故先放在应用内。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PivotHeader(
    titles: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalMetroColors.current
    val style = LocalMetroTypography.current.title.copy(letterSpacing = (-0.025).em)
    val scroll = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            // 首项文字与页头同在 16dp 对齐线：4 + 12。
            .padding(horizontal = 4.dp)
    ) {
        titles.forEachIndexed { index, title ->
            val isSelected = index == selectedIndex
            val requester = remember { BringIntoViewRequester() }
            // maxValue 在首次布局后才有值；不带它的话，初始选中靠后的分类不会滚进可见区。
            LaunchedEffect(isSelected, scroll.maxValue) { if (isSelected) requester.bringIntoView() }
            Box(
                modifier = Modifier
                    .height(48.dp)
                    .bringIntoViewRequester(requester)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab
                    ) { onSelect(index) }
                    .semantics { selected = isSelected }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                MetroText(
                    title,
                    style = style,
                    color = if (isSelected) colors.onBackground else colors.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
        }
    }
}

/** [PivotHeader] + 可横滑的页，接口与库的 MetroPivot 一致，将来库改好可直接换回。 */
@Composable
fun PagePivot(
    titles: List<String>,
    modifier: Modifier = Modifier,
    initialPage: Int = 0,
    onPageChanged: (Int) -> Unit = {},
    page: @Composable (index: Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = initialPage) { titles.size }
    val notify by rememberUpdatedState(onPageChanged)
    LaunchedEffect(pagerState.currentPage) { notify(pagerState.currentPage) }
    Column(modifier.fillMaxSize()) {
        PivotHeader(titles, pagerState.currentPage, { scope.launch { pagerState.animateScrollToPage(it) } })
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth().weight(1f)) { page(it) }
    }
}
