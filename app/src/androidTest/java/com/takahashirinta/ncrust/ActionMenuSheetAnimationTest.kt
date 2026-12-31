package com.takahashirinta.ncrust

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.takahashirinta.ncrust.ui.components.PlaylistMenuSheet
import com.takahashirinta.ncrust.ui.components.PlaylistMenuTarget
import com.takahashirinta.ncrust.ui.components.SongMenuAction
import com.takahashirinta.ncrust.ui.i18n.LocalStrings
import com.takahashirinta.ncrust.ui.i18n.zhCN
import com.takahashirinta.ncrust.ui.theme.LocalNcrustColors
import com.takahashirinta.ncrust.ui.theme.NcrustTheme
import com.takahashirinta.ncrust.ui.theme.toMetroColors
import io.github.takahashirinta.kanesumi.core.theme.MetroTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActionMenuSheetAnimationTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun render(
        fontScale: Float = 1f,
        actionCount: Int = 6,
        short: Boolean = false,
        onDismiss: () -> Unit = {},
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalStrings provides zhCN,
                LocalDensity provides Density(density.density, fontScale),
            ) {
                NcrustTheme(androidx.compose.ui.graphics.Color(0xFF1DB954), true) {
                    MetroTheme(LocalNcrustColors.current.toMetroColors(true)) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxWidth().height(if (short) 320.dp else 800.dp)) {
                                PlaylistMenuSheet(
                                    target = PlaylistMenuTarget(
                                        id = 42,
                                        name = "超长播放列表标题 · 城市深夜漫游与逐帧动画回归".repeat(3),
                                        coverUrl = null,
                                        trackCount = 128,
                                        creator = "动态验证创建者",
                                    ),
                                    actions = List(actionCount) { index ->
                                        SongMenuAction(Icons.Default.PlayArrow, "动态操作 $index") { }
                                    },
                                    onDismiss = onDismiss,
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun largeFontHeaderGrowsBeyondBaselineInsteadOfClipping() {
        render(fontScale = 1.3f)
        compose.onNodeWithTag("action_menu_header").assertHeightIsAtLeast(115.dp)
    }

    /** 抬头曾因「最小高度 + 子列 fillMaxHeight」撑满全屏，操作项被挤到 0 高、整张菜单不可用。 */
    @Test
    fun headerLeavesRoomSoActionsAreVisibleWithoutScrolling() {
        render(actionCount = 3)
        compose.onNodeWithText("动态操作 0").assertIsDisplayed()
        compose.onNodeWithText("动态操作 2").assertIsDisplayed()
    }

    @Test
    fun longActionListCanScrollToTheFinalAction() {
        render(actionCount = 16, short = true)
        compose.onNodeWithTag("action_menu_scroll")
            .performScrollToNode(hasText("动态操作 15"))
        compose.onNodeWithText("动态操作 15").assertIsDisplayed()
    }

    @Test
    fun systemBackDismissesTheTopmostSheetWithItsAnimation() {
        var dismissed = 0
        render(onDismiss = { dismissed++ })
        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        assertEquals(1, dismissed)
    }
}
