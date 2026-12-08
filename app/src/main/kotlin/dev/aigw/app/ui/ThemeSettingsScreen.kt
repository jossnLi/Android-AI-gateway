package dev.aigw.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.theme.LocalAppColors
import dev.aigw.app.ui.theme.ThemeMode
import dev.aigw.app.ui.theme.UiStyle

/**
 * 主题设置：界面风格与明暗模式。
 *
 * 只放「改了立刻看得见」的项；接入设置、安全防护这类功能开关仍留在「我的」首页。
 */
@Composable
fun ThemeSettingsScreen(
    state: AppUiState,
    viewModel: AppViewModel,
    onBack: () -> Unit,
) {
    PageScaffold(
        title = "主题设置",
        subtitle = "界面风格 · 明暗模式",
        leading = { BackButton(onBack) },
    ) {
        EditorialGroupHeader("01", "界面风格")
        SectionCard(enterIndex = 0) {
            ModeChoice("ChatGPT", state.uiStyle == UiStyle.ChatGPT) { viewModel.setUiStyle(UiStyle.ChatGPT) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ModeChoice("Miuix", state.uiStyle == UiStyle.Miuix) { viewModel.setUiStyle(UiStyle.Miuix) }
        }

        EditorialGroupHeader("02", "明暗模式")
        SectionCard(enterIndex = 1) {
            ModeChoice("跟随系统", state.themeMode == ThemeMode.System) { viewModel.setThemeMode(ThemeMode.System) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ModeChoice("深色", state.themeMode == ThemeMode.Dark) { viewModel.setThemeMode(ThemeMode.Dark) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ModeChoice("浅色", state.themeMode == ThemeMode.Light) { viewModel.setThemeMode(ThemeMode.Light) }
        }

        EditorialGroupHeader("03", "恢复默认")
        SectionCard(enterIndex = 2) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable { viewModel.resetAppearance() }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("恢复默认外观", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "界面风格与明暗模式一并还原",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "重置",
                    style = MaterialTheme.typography.labelLarge,
                    color = LocalAppColors.current.accentText,
                )
            }
        }
    }
}

/** 单选行：标题 + 右侧选中块。 */
@Composable
private fun ModeChoice(title: String, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalAppColors.current.accentStart
    val accentText = LocalAppColors.current.accentText
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) accentText else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(18.dp)
                    .clip(MaterialTheme.shapes.small)
                    .then(
                        if (selected) {
                            Modifier.background(accent)
                        } else {
                            Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                        },
                    ),
            )
        }
    }
}
