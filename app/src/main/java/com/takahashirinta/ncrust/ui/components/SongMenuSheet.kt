package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.takahashirinta.ncrust.network.SongItem
import com.takahashirinta.ncrust.network.CoverUrls
import com.takahashirinta.ncrust.ui.i18n.LocalStrings
import io.github.takahashirinta.kanesumi.controls.MetroBottomSheet
import io.github.takahashirinta.kanesumi.controls.MetroDivider
import io.github.takahashirinta.kanesumi.core.insets.metroNavigationBarsPadding
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroColors
import io.github.takahashirinta.kanesumi.core.theme.LocalMetroTypography
import io.github.takahashirinta.kanesumi.core.theme.MetroIcon
import io.github.takahashirinta.kanesumi.core.theme.MetroText

data class SongMenuAction(
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** 播放列表操作表的抬头信息；首页卡片、搜索结果与库页行各自只带得出这些字段。 */
data class PlaylistMenuTarget(
    val id: Long,
    val name: String,
    val coverUrl: String?,
    val trackCount: Int = -1,
    val creator: String? = null
)

@Composable
fun SongMenuSheet(
    song: SongItem,
    actions: List<SongMenuAction>,
    onDismiss: () -> Unit
) {
    ActionMenuSheet(
        coverUrl = song.album?.picUrl,
        placeholder = NcrustIcons.MusicNote,
        title = song.name,
        subtitle = song.artists?.joinToString("/") { it.name } ?: "",
        caption = song.album?.name,
        actions = actions,
        onDismiss = onDismiss
    )
}

/** 播放列表长按的自下而上操作表：与歌曲菜单同一版式，只换抬头。 */
@Composable
fun PlaylistMenuSheet(
    target: PlaylistMenuTarget,
    actions: List<SongMenuAction>,
    onDismiss: () -> Unit
) {
    val s = LocalStrings.current
    ActionMenuSheet(
        coverUrl = target.coverUrl,
        placeholder = NcrustIcons.Queue,
        title = target.name,
        subtitle = target.creator.orEmpty(),
        caption = target.trackCount.takeIf { it >= 0 }?.let { s.trackCount(it) },
        actions = actions,
        onDismiss = onDismiss
    )
}

@Composable
private fun ActionMenuSheet(
    coverUrl: String?,
    title: String,
    subtitle: String,
    caption: String?,
    placeholder: ImageVector,
    actions: List<SongMenuAction>,
    onDismiss: () -> Unit
) {
    MetroBottomSheet(
        onDismiss = onDismiss,
        // 信息区作为 dragHandle：MetroBottomSheet 只在 handle 区挂纵向拖拽手势，
        // 语义与旧实现（整块信息区可下滑收起）一致。
        dragHandle = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 标题最多两行；大字体下必须撑高，而不是盖到下方动作行。
                    .testTag("action_menu_header")
                    .heightIn(min = 112.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 直角封面，贴屏左边缘，112dp = 2x 迷你播放栏封面高
                // 无封面时放类型图标：深色主题下次级表面与面板底色接近，空方块会被读成「缺了一块」。
                Box(Modifier.size(112.dp).background(LocalMetroColors.current.surfaceVariant), contentAlignment = Alignment.Center) {
                    if (coverUrl.isNullOrBlank()) MetroIcon(placeholder, contentDescription = null,
                        tint = LocalMetroColors.current.onSurfaceVariant, size = 40.dp)
                    else AsyncImage(
                        model = CoverUrls.small(coverUrl),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(1f)
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    MetroText(
                        title,
                        color = LocalMetroColors.current.onBackground,
                        style = LocalMetroTypography.current.bodyStrong.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        MetroText(
                            subtitle,
                            color = LocalMetroColors.current.primary,
                            style = LocalMetroTypography.current.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!caption.isNullOrEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        MetroText(
                            caption,
                            color = LocalMetroColors.current.onSurfaceVariant,
                            style = LocalMetroTypography.current.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
    ) {
        MetroDivider()

        // 可扩展操作列表
        actions.forEach { action ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = action.enabled, role = Role.Button) {
                        action.onClick()
                        onDismiss()
                    }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MetroIcon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = LocalMetroColors.current.onBackground,
                    size = 24.dp
                )
                Spacer(Modifier.width(16.dp))
                MetroText(
                    action.label,
                    color = LocalMetroColors.current.onBackground,
                    style = LocalMetroTypography.current.body,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.metroNavigationBarsPadding())
    }
}
