package com.takahashirinta.ncrust.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 应用内图标：24 格、单线、方端、尖角，自绘。
 *
 * 规则取自 Win10 / Groove 的 Segoe MDL2 Assets：线宽约为字号的 1/16，默认空心，
 * 实心只表示状态或压在色块上。字体随 Windows 授权、不能打包进 Android，故按规则重画，
 * 不是从字体里取的轮廓。
 *
 * 新增图标沿用同一线宽；不要混入 Material 的填充图标，否则空心与实心失去含义。
 */
object NcrustIcons {
    private const val Stroke = 1.5f
    /** 40dp 以上的大图标用：等比放大会让线条变粗柱，MDL2 同样为大尺寸另备细线字形。 */
    private const val LightStroke = 1f

    private const val PlayPath = "M7 3.5L19.5 12L7 20.5Z"
    private const val PausePath = "M8.25 4V20M15.75 4V20"
    private const val PreviousPath = "M5.25 4V20M19.25 4.6L9 12L19.25 19.4Z"
    private const val NextPath = "M18.75 4V20M4.75 4.6L15 12L4.75 19.4Z"

    // 传输控制
    val Play by icon(PlayPath)
    val Pause by icon(PausePath)
    val Previous by icon(PreviousPath)
    val Next by icon(NextPath)
    val PlayLight by icon(PlayPath, LightStroke)
    val PauseLight by icon(PausePath, LightStroke)
    val PreviousLight by icon(PreviousPath, LightStroke)
    val NextLight by icon(NextPath, LightStroke)
    /** 只用在强调色块上：空心三角在小色块里对比不足。 */
    val PlaySolid by icon(PlayPath, filled = true)

    // 播放模式
    val RepeatAll by icon("M3 12.5V10A4 4 0 0 1 7 6H20M17 3L20 6L17 9M21 11.5V14A4 4 0 0 1 17 18H4M7 15L4 18L7 21")
    val RepeatOne by icon("M3 12.5V10A4 4 0 0 1 7 6H20M17 3L20 6L17 9M21 11.5V14A4 4 0 0 1 17 18H4M7 15L4 18L7 21M10.3 10.6L12.3 9.4V15.2")
    val Shuffle by icon("M2 6.5H5.5C9 6.5 10.3 9.2 12 12S15 17.5 18.5 17.5H21M2 17.5H5.5C7.6 17.5 8.9 16.6 9.9 15.3M14.1 8.7C15.1 7.4 16.4 6.5 18.5 6.5H21M18 3.5L21 6.5L18 9.5M18 14.5L21 17.5L18 20.5")
    /** 顺序播放、到尾停止：箭头抵住终止线。 */
    val PlayToEnd by icon("M2.5 12H18M12.5 6.5L18 12L12.5 17.5M21 5V19")
    val Infinity by icon("M12 12C10 9 8.5 7.5 6.5 7.5A4.5 4.5 0 0 0 6.5 16.5C8.5 16.5 10 15 12 12C14 9 15.5 7.5 17.5 7.5A4.5 4.5 0 0 1 17.5 16.5C15.5 16.5 14 15 12 12Z")

    // 队列与列表
    val Queue by icon("M7 5.5H22M7 12H22M7 18.5H22M2 5.5H4M2 12H4M2 18.5H4")
    val PlayNext by icon("M2 5.5H22M2 12H11.5M2 18.5H11.5M15 10L21.5 15L15 20Z")
    val AddToList by icon("M2 5.5H22M2 12H10.5M2 18.5H10.5M17.5 11V20M13 15.5H22")
    val RemoveFromList by icon("M2 5.5H22M2 12H11M2 18.5H11M14.5 12L21.5 19M21.5 12L14.5 19")
    val Checklist by icon("M2 6L4 8L7.5 4.5M2 16.5L4 18.5L7.5 15M10.5 6.5H22M10.5 17H22")
    val SelectAll by icon("M3.5 3.5H20.5V20.5H3.5ZM7 12L10.5 15.5L17 9")
    val Deselect by icon("M3.5 3.5H20.5V20.5H3.5ZM7.5 12H16.5")
    val DragHandle by icon("M3 9.5H21M3 14.5H21")

    // 导航与内容
    val Home by icon("M2 12L12 3L22 12M4.5 10V20.5H9.5V14H14.5V20.5H19.5V10")
    val Library by icon("M3 4H7V20H3ZM10 4H14V20H10ZM16 5.3L19 4.5L22.4 18.6L19.4 19.4Z")
    val Album by icon("M12 2.75A9.25 9.25 0 1 0 12 21.25A9.25 9.25 0 1 0 12 2.75ZM12 9.5A2.5 2.5 0 1 0 12 14.5A2.5 2.5 0 1 0 12 9.5Z")
    val Search by icon("M14.5 3A6.5 6.5 0 1 0 14.5 16A6.5 6.5 0 1 0 14.5 3ZM9.9 14.1L3 21")
    val Person by icon("M12 2.75A5 5 0 1 0 12 12.75A5 5 0 1 0 12 2.75ZM3.5 21.5A8.5 8.5 0 0 1 20.5 21.5")
    val MusicNote by icon("M9 17.5V5L19.5 3V15.5M9 17.5A2.75 2.75 0 1 1 3.5 17.5A2.75 2.75 0 1 1 9 17.5ZM19.5 15.5A2.75 2.75 0 1 1 14 15.5A2.75 2.75 0 1 1 19.5 15.5Z")
    val Lyrics by icon("M3 3.5H21V17H11.5L7 21V17H3ZM7 8.5H17M7 12.5H13")

    // 动作
    val Add by icon("M12 3V21M3 12H21")
    val Check by icon("M3 12.5L9 18.5L21 6.5")
    val Close by icon("M4.5 4.5L19.5 19.5M19.5 4.5L4.5 19.5")
    val Back by icon("M21.5 12H3.5M11.5 4L3.5 12L11.5 20")
    val ChevronRight by icon("M8.5 4L16.5 12L8.5 20")
    val ChevronDown by icon("M4 8.5L12 16.5L20 8.5")
    val More by icon("M3.5 12H5.5M11 12H13M18.5 12H20.5", 2f)
    val Saved by icon("M6.5 3.5H20.5V17.5H6.5ZM3.5 7V20.5H17M9.8 10.5L12.6 13.3L17.2 8.2")
    val Save by icon("M6.5 3.5H20.5V17.5H6.5ZM3.5 7V20.5H17M13.5 7V14M10 10.5H17")
    val Delete by icon("M3 5.5H21M9 5.5V3H15V5.5M5.5 5.5V21H18.5V5.5M10 9.5V17M14 9.5V17")
    val Edit by icon("M3.5 20.5L4.8 15.5L16.5 3.8L20.2 7.5L8.5 19.2ZM13.8 6.5L17.5 10.2")
    val Share by icon("M12 15.5V3.5M7.5 8L12 3.5L16.5 8M4.5 12V21H19.5V12")
    val Refresh by icon("M20.5 12A8.5 8.5 0 1 1 17.5 5.5M17.9 1.8V6H13.7")

    private fun icon(path: String, stroke: Float = Stroke, filled: Boolean = false) = lazy(LazyThreadSafetyMode.NONE) {
        val ink = SolidColor(Color.Black)
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(
                pathData = addPathNodes(path),
                fill = if (filled) ink else null,
                stroke = if (filled) null else ink,
                strokeLineWidth = stroke,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Miter
            )
            .build()
    }
}
