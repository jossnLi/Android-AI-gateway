package dev.aigw.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.aigw.app.ui.theme.AppType
import dev.aigw.core.usage.CallStatus
import dev.aigw.core.usage.UsageStats

/**
 * 首页（ChatGPT 风格）。
 *
 * 这一版把首页从「可摆放组件看板」收回成一条叙事：
 * **网关开没开 → 今天跑了多少 → 最近的调用**。
 *
 * 原先首屏同时塞了状态卡、四宫格指标、调度分布、消耗趋势、额度、拓扑，
 * 每条都带自己的标题、说明和空状态，一屏里十几块信息抢注意力；
 * 空数据时更是整屏「暂无记录」的卡片。现在只保留三块，空数据就一行字，
 * 其余入口留给「记录」「模型」「供应商」页。
 */
@Composable
fun HomeTab(
    state: AppUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenLogs: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    PageScaffold(
        title = "网关",
        subtitle = if (state.running) "运行中 · 端口 ${state.port}" else "已停止",
    ) {
        // ① 状态 + 主操作
        StatusCard(
            running = state.running,
            port = state.port,
            address = state.localUrl.ifBlank { "http://127.0.0.1:${state.port}/v1" },
            lanCount = state.lanUrls.size,
            accent = accent,
            onPrimary = { if (state.running) onStop() else onStart() },
            onCopy = { onCopy(state.localUrl.ifBlank { "http://127.0.0.1:${state.port}/v1" }, "已复制本地地址") },
        )

        // ② 今日三个数：请求 / 成功率 / tokens，一格一件事
        TodayMetrics(state.today)

        // ③ 近 7 天：有数据才画，没有就用一行说明收掉
        val daily = state.daily.takeLast(7)
        val total = daily.sumOf { it.requests }
        if (total > 0) {
            SectionLabel("近 7 天")
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth().height(96.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val peak = daily.maxOf { it.requests }.coerceAtLeast(1)
                    daily.forEach { day ->
                        val ratio = day.requests.toFloat() / peak
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height((12 + 84 * ratio).dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(
                                    if (ratio >= 0.999f) accent else accent.copy(alpha = 0.18f + 0.45f * ratio),
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("7 天前", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("共 ${formatCount(total)} 次", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("今天", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // ④ 最近三次调用
        SectionHeader("最近调用", action = "全部", onAction = onOpenLogs)
        val recent = state.calls.take(3)
        if (recent.isEmpty()) {
            SectionCard {
                Text(
                    text = if (state.running) "还没有调用。把上面的地址填进任意客户端即可。" else "启动网关后，调用会出现在这里。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            SectionCard {
                recent.forEachIndexed { index, call ->
                    if (index > 0) RowDivider(startIndent = 0.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when (call.status) {
                                        CallStatus.SUCCESS -> MaterialTheme.colorScheme.primary
                                        CallStatus.ABORTED -> MaterialTheme.colorScheme.onSurfaceVariant
                                        CallStatus.FAILED -> MaterialTheme.colorScheme.error
                                    },
                                ),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = call.model,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${call.accountNickname.ifBlank { call.providerId }} · ${formatTokens(call.totalTokens)} tokens",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = formatDuration(System.currentTimeMillis() - call.startedAtMillis) + "前",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 状态卡：一个状态、一个主按钮、一行地址。 */
@Composable
private fun StatusCard(
    running: Boolean,
    port: Int,
    address: String,
    lanCount: Int,
    accent: Color,
    onPrimary: () -> Unit,
    onCopy: () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (running) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (running) "运行中" else "已停止",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (running) {
                        "端口 $port · " + if (lanCount > 0) "局域网 $lanCount 个地址可用" else "仅本机访问"
                    } else {
                        "点右侧按钮启动本地服务"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 主操作：只此一个实心按钮，避免和行内其它控件抢注意力
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (running) MaterialTheme.colorScheme.onSurface else accent)
                    .bouncyClick(onClick = onPrimary)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(
                    text = if (running) "停止" else "启动",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (running) MaterialTheme.colorScheme.surface else Color.White,
                )
            }
        }
        // 地址行：等宽显示 + 一个复制入口，不再拆成「本机 / 局域网」两张套娃卡
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = address,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .bouncyClick(onClick = onCopy),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = "复制地址",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/** 三个数并排：一格里只有「值 + 名」，不再嵌套小标题。 */
@Composable
private fun TodayMetrics(today: UsageStats) {
    val successRate = if (today.requests > 0) {
        "%.1f".format(today.success * 100.0 / today.requests) + "%"
    } else {
        "—"
    }
    SectionCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Metric("今日请求", formatCount(today.requests), Modifier.weight(1f))
            Metric("成功率", successRate, Modifier.weight(1f))
            Metric("Tokens", formatTokens(today.totalTokens), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = AppType.L2),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
