package dev.aigw.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.providers.ProviderUiRegistry
import dev.aigw.app.ui.theme.LocalUiStyle
import dev.aigw.app.ui.theme.UiStyle
import dev.aigw.core.gateway.ProviderInfo

/**
 * 供应商列表：每个供应商一行（图标、说明、账号统计），点进详情。
 *
 * 页面本身不认识任何具体供应商——图标与说明都由各自的 [ProviderUi] 组件提供。
 *
 * 液态玻璃风格下换成「一整块分组面板 + 细分隔线」的 iOS 设置式结构：四个供应商各自一张
 * 卡片时，卡片之间的 14dp 空隙会把页面切得很碎，视线要来回跳；收进一张面板后，
 * 分组关系一眼可读，行高也能压下来多放内容。
 */
@Composable
fun ProviderListScreen(
    state: AppUiState,
    onOpen: (String) -> Unit,
    onAddCustom: () -> Unit,
) {
    val glass = LocalUiStyle.current == UiStyle.ChatGPT
    // 副标题带「几个可用」：进这一页最想知道的就是有没有能用的
    val usableProviders = state.providers.count { it.usableCount > 0 }
    val subtitle = if (state.providers.isEmpty()) {
        "共 0 个"
    } else {
        "共 ${state.providers.size} 个 · $usableProviders 个可用"
    }
    PageScaffold(
        title = "供应商",
        subtitle = subtitle,
        compactHeader = true,
        actions = {
            if (glass) {
                // 玻璃风格：加号收进圆形玻璃按钮里，比一个裸图标更像「可点的东西」
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(GlassFillSoft)
                        .border(1.dp, GlassStroke, CircleShape)
                        .bouncyClick(onClick = onAddCustom),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "添加自定义供应商",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "添加自定义供应商",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clickable(onClick = onAddCustom).padding(6.dp),
                )
            }
        },
    ) {
        if (state.providers.isEmpty()) {
            SectionCard {
                EmptyHint(
                    title = "还没有供应商",
                    message = "内置供应商会在启动时自动登记；自定义供应商可点右上角「+」添加。",
                    actionLabel = "添加自定义供应商",
                    onAction = onAddCustom,
                )
            }
            return@PageScaffold
        }
        // 图标底色渐变整页只建一次，不随每张卡片重建。
        // 玻璃风格下图标框接近纯白（官方 logo 自带品牌色，底色再带暖砂会发浑）。
        // 主题色必须在 composable 作用域里取出来，不能塞进 remember 的 lambda（那不是 @Composable）
        val themePair = listOf(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.secondaryContainer,
        )
        val iconBrush = remember(glass, themePair) {
            if (glass) {
                Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFFCFAF7)))
            } else {
                Brush.linearGradient(themePair)
            }
        }

        if (glass) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredAppear(0)
                    .glassCard(MaterialTheme.shapes.large, 6),
            ) {
                state.providers.forEachIndexed { index, provider ->
                    ProviderGlassRow(
                        provider = provider,
                        iconBrush = iconBrush,
                        onClick = { onOpen(provider.id) },
                    )
                    if (index != state.providers.lastIndex) {
                        // 分隔线从文字左侧起笔，不和图标框对齐——这是分组列表的常规做法
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 82.dp, end = 18.dp),
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                        )
                    }
                }
            }
        } else {
            for ((index, provider) in state.providers.withIndex()) {
                val ui = remember(provider.id) { ProviderUiRegistry.of(provider.id) }
                // enterIndex 交给 SectionCard 自己做错峰入场（不要叠两次 staggeredAppear，延迟会叠加）
                SectionCard(
                    enterIndex = index,
                    pressable = true,
                    modifier = Modifier.clickable { onOpen(provider.id) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 渐变背景图标框
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(iconBrush),
                            contentAlignment = Alignment.Center,
                        ) {
                            ui?.Icon(Modifier.size(28.dp))
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = provider.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = ui?.description() ?: provider.id,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            // 账号统计胶囊
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AccountBadge(
                                    text = "账号 ${provider.accountCount}",
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (provider.usableCount > 0) {
                                    AccountBadge(
                                        text = "可用 ${provider.usableCount}",
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        textColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                } else if (provider.accountCount > 0) {
                                    // 有账号但一个都用不了才叫「不可用」；一个账号都没添加是正常状态，不该报红
                                    AccountBadge(
                                        text = "不可用",
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        textColor = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 玻璃风格下的单行供应商：白底圆角标 + 名称/说明/状态 + 灰箭头。
 *
 * 账号统计不用胶囊而用「一个状态点 + 一句话」：一屏四行各挂两枚彩色胶囊，
 * 颜色噪声会盖过品牌图标本身。
 */
@Composable
private fun ProviderGlassRow(
    provider: ProviderInfo,
    iconBrush: Brush,
    onClick: () -> Unit,
) {
    val ui = remember(provider.id) { ProviderUiRegistry.of(provider.id) }
    val statusText: String
    val statusColor: Color
    when {
        provider.accountCount == 0 -> {
            statusText = "未添加账号"
            statusColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        }
        provider.usableCount > 0 -> {
            statusText = "可用 ${provider.usableCount} / ${provider.accountCount}"
            statusColor = MaterialTheme.colorScheme.primary
        }
        else -> {
            statusText = "全部不可用"
            statusColor = Color(0xFFA6503A)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(iconBrush)
                .border(1.dp, GlassStroke, RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center,
        ) {
            // 28dp 槽位 × 各家光学系数：满幅色块的 logo 缩一档，线条图标几乎不动，
            // 摆在一起才能做到「左边缘齐、视觉重量一致」
            val slot = 28f * (ui?.iconOpticalScale ?: 1f)
            ui?.Icon(Modifier.size(slot.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = provider.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!provider.enabled) {
                    Text(
                        text = "已停用",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                }
            }
            Text(
                text = ui?.description() ?: provider.id,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // 字号抬到 14sp 后一行放不下「网页登录导入，走 SOLO 免费通道（国内 / 国际）」，
                // 给两行而不是截断：供应商的说明正是点进去之前唯一能看的信息
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.26f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun AccountBadge(text: String, color: Color, textColor: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(color)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = textColor)
    }
}
