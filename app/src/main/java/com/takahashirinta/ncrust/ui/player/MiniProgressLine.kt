package com.takahashirinta.ncrust.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroColors
import kotlinx.coroutines.flow.StateFlow

/**
 * 迷你条顶边的播放进度线，只读不可拖。
 *
 * 进度只在 draw 阶段读取，2Hz 更新不触发重组。[live] 为 false（卡片正在展开或已展开）时
 * 停在最后一帧：迷你条此时随 alpha 淡出，没必要在看不见的层上继续重绘。
 */
@Composable
internal fun MiniProgressLine(progressFlow: StateFlow<Float>, live: Boolean, modifier: Modifier = Modifier) {
    val shown = remember { mutableFloatStateOf(progressFlow.value) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(live, progressFlow, lifecycle) {
        if (live) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            progressFlow.collect { shown.floatValue = it }
        }
    }
    val color = LocalMetroColors.current.primary
    Canvas(modifier.fillMaxWidth().height(2.dp)) {
        drawRect(color, size = Size(size.width * shown.floatValue.coerceIn(0f, 1f), size.height))
    }
}
