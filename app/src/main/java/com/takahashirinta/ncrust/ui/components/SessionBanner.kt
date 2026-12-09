package com.takahashirinta.ncrust.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.takahashirinta.ncrust.ui.i18n.LocalStrings
import io.github.takahashirinta.kanesumi.controls.MetroInfoBar
import io.github.takahashirinta.kanesumi.controls.MetroInfoBarSeverity

/**
 * 登录失效横幅（首页 / 收藏页顶部）。
 *
 * 存在的原因：登录失效时网易大多不报错，表现是「每日推荐变了 / 收藏刷不出来 / 有些歌只能试听」
 * （`spec/api/entitlement.md`）。不告知用户，这些现象全都会被算成 Ncrust 的 bug。
 *
 * Kanesumi 风格：直角、无圆角、左右贴边（InfoBar 淡底）；整条可点，直接进现有登录流程。
 */
@Composable
fun SessionExpiredBanner(
    onRelogin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalStrings.current
    // 2026-12-09 视觉方案：横幅换成 UWP InfoBar 的 Warning 淡底版（Kanesumi
    // MetroInfoBar）。整条仍可点——文案本身就写着「重新登录」，不引入第二个动作。
    Box(modifier.fillMaxWidth().clickable(onClick = onRelogin)) {
        MetroInfoBar(
            message = strings.sessionExpiredBanner,
            severity = MetroInfoBarSeverity.Warning,
        )
    }
}
