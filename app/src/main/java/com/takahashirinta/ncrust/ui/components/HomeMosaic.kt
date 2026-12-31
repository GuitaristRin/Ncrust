package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.takahashirinta.ncrust.network.CoverUrls
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroTypography
import io.github.takahashirinta.kanesumi.core.theme.MetroText

/** 首页主角区的一块磁贴。[coverUrl] 为空时铺 [color] 实色；[waveform] 画私人 FM 的波形记号。 */
@Immutable
class HomeTile(
    val title: String,
    val color: Color,
    val onClick: () -> Unit,
    val onLongClick: (() -> Unit)? = null,
    val coverUrl: String? = null,
    /** 大磁贴上的特大字，例如日历磁贴式的日期。 */
    val numeral: String? = null,
    val waveform: Boolean = false,
    /** 点按即开始播放（而不是打开页面）：大磁贴右下角给出播放按钮，说明这一点。 */
    val plays: Boolean = false
)

private val TileGap = 2.dp
/** 宽屏上小磁贴的边长上限；不设限时主角区会占满整屏高度。 */
private val MaxSmallTile = 160.dp

/**
 * Lumia 开始屏幕式的出血拼贴：左侧一块大磁贴，右侧叠两块小方磁贴，间距 2dp。
 * 取前三块；数据没到齐时剩下的磁贴自动撑满，不留空洞。
 */
@Composable
fun HomeMosaic(tiles: List<HomeTile>, modifier: Modifier = Modifier) {
    if (tiles.isEmpty()) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val small = minOf((maxWidth - TileGap * 2) / 3, MaxSmallTile)
        Row(
            // 未登录时往往只剩私人 FM 一块：退成一行高，不让一块空色板占掉三分之一屏。
            Modifier.fillMaxWidth().height(if (tiles.size == 1) small else small * 2 + TileGap),
            horizontalArrangement = Arrangement.spacedBy(TileGap)
        ) {
            MosaicTile(tiles.first(), large = true, Modifier.weight(1f).fillMaxHeight())
            val side = tiles.drop(1).take(2)
            if (side.isNotEmpty()) {
                Column(Modifier.width(small), verticalArrangement = Arrangement.spacedBy(TileGap)) {
                    side.forEach { MosaicTile(it, large = false, Modifier.weight(1f).fillMaxWidth()) }
                }
            }
        }
    }
}

// 封面明暗不可控，白字必须自带底：上端几乎不遮，文字所在的下半部压到 0.8。
private val CoverScrim = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.1f),
    0.4f to Color.Black.copy(alpha = 0.4f),
    1f to Color.Black.copy(alpha = 0.8f)
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MosaicTile(tile: HomeTile, large: Boolean, modifier: Modifier) {
    val type = LocalMetroTypography.current
    val hasCover = !tile.coverUrl.isNullOrBlank()
    // 文字颜色只看磁贴底色，不跟随主题明暗：磁贴在浅色主题下同样可能是深色。
    val ink = if (!hasCover && tile.color.luminance() > 0.4f) Color.Black else Color.White
    Box(
        modifier
            .background(tile.color)
            .combinedClickable(onClick = tile.onClick, onLongClick = tile.onLongClick)
    ) {
        if (hasCover) {
            AsyncImage(
                model = if (large) CoverUrls.large(tile.coverUrl) else CoverUrls.small(tile.coverUrl),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(Modifier.fillMaxSize().background(CoverScrim))
        }
        if (tile.waveform) Waveform(ink, Modifier.fillMaxSize())
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = if (large) 16.dp else 8.dp, vertical = if (large) 12.dp else 6.dp)
        ) {
            if (large && tile.numeral != null) MetroText(tile.numeral, color = ink, style = type.header)
            MetroText(
                tile.title,
                color = ink,
                style = if (large) type.subtitle else type.label,
                maxLines = if (large) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = if (large && tile.plays) 56.dp else 0.dp)
            )
        }
        if (large && tile.plays) PlayAllButton(
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
            size = 44.dp,
            onClick = tile.onClick
        )
    }
}

/** 对称音频波形：5 根方端竖条，包络中间高两侧收，以中线为轴上下等幅。 */
@Composable
private fun Waveform(color: Color, modifier: Modifier) = Canvas(modifier) {
    val unit = size.minDimension
    val barW = unit * 0.075f
    val gap = unit * 0.05f
    val cy = size.height * 0.42f
    var x = (size.width - 5 * barW - 4 * gap) / 2f
    floatArrayOf(0.5f, 0.82f, 1f, 0.82f, 0.5f).forEach { f ->
        val half = unit * 0.2f * f
        drawRect(color, Offset(x, cy - half), Size(barW, half * 2f))
        x += barW + gap
    }
}
