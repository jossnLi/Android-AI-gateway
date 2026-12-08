package dev.aigw.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aigw.app.R
import dev.aigw.core.usage.UsageStats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * ChatGPT 风格首页：一屏之内把「服务在不在跑、地址是什么、点哪儿办事、今天用了多少」看完。
 *
 * 与旧版首页的关系：这里只是给 [HomeWidget] 换了一套版式——组件顺序、隐藏、编辑态仍然走
 * 原来的 [HomeLayoutStore]。本文件接管 STATUS / ACTIONS / METRICS / TOPOLOGY / TREND 五块的
 * 渲染，其余组件仍由调用方传入的 [legacy] 渲染，所以「拖拽排序」不会因为换版式失效。
 *
 * 尺寸约定：设计稿按 1080px 宽（= 360dp @3x）出图，这里一律 除以 3 换成 dp，
 * 与 `chatgpt-home-warm.html` 一一对应，改数值时请回设计稿核对。
 */

/** 调度分布的三支颜色：同一族（绿 / 青 / 沙），不用高饱和撞色。 */
private val DistColors = listOf(Color(0xFF2E5C4A), Color(0xFF7C7A6C), Color(0xFFB08A5E))

/** 第三级文字（设计稿 #96928A）：比 onSurfaceVariant 再淡一档，用来放注释。 */
@Composable
private fun muted(): Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)

private val CardShape = RoundedCornerShape(12.dp)

// ---------------------------------------------------------------- 液态玻璃材质
// 没有真正的背景模糊（Compose 的 blur 只能糊自身内容，糊不了背后的东西），
// 所以用「暖光渐变底 + 高透白卡 + 一像素白边 + 大扩散柔影」逼近 iOS 26 的观感。

private val GlassFill = Color.White.copy(alpha = 0.74f)
private val GlassFillSoft = Color.White.copy(alpha = 0.55f)
private val GlassStroke = Color.White.copy(alpha = 0.95f)

/** 卡片材质：柔影 → 圆角 → 半透明白 → 一像素高光边。顺序不能换，换了边会被裁掉。 */
private fun Modifier.glassCard(shape: Shape): Modifier = this
    .shadow(
        elevation = 6.dp,
        shape = shape,
        clip = false,
        ambientColor = Color(0x1F2A1C10),
        spotColor = Color(0x2E2A1C10),
    )
    .clip(shape)
    .background(GlassFill)
    .border(1.dp, GlassStroke, shape)

/** 三团柔光铺底：蜜桃（左上）→ 雾紫（右上）→ 薄荷（中下），模拟设计稿的多光源背景。 */
private fun Modifier.auroraBackdrop(): Modifier = drawBehind {
    drawRect(
        Brush.linearGradient(
            colors = listOf(Color(0xFFF6E6D2), Color(0xFFE9E3F2), Color(0xFFE2EDE4)),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        ),
    )
    val peachCenter = Offset(size.width * 0.10f, -size.height * 0.03f)
    val peachRadius = size.width * 0.72f
    drawCircle(Brush.radialGradient(listOf(Color(0xD9F8D6B8), Color(0x00F8D6B8)), peachCenter, peachRadius), peachRadius, peachCenter)
    val lilacCenter = Offset(size.width * 0.95f, size.height * 0.03f)
    val lilacRadius = size.width * 0.62f
    drawCircle(Brush.radialGradient(listOf(Color(0xC9D8D2F2), Color(0x00D8D2F2)), lilacCenter, lilacRadius), lilacRadius, lilacCenter)
    val mintCenter = Offset(size.width * 0.45f, size.height * 0.42f)
    val mintRadius = size.width * 0.85f
    drawCircle(Brush.radialGradient(listOf(Color(0x8CDDEBE0), Color(0x00DDEBE0)), mintCenter, mintRadius), mintRadius, mintCenter)
}
private val TileShape = RoundedCornerShape(12.dp)
private val PillShape = RoundedCornerShape(50)

@Composable
internal fun HomeDesignScreen(
    state: AppUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCopy: (text: String, message: String) -> Unit,
    onCheckin: () -> Unit,
    onRefreshCredits: () -> Unit,
    openTaskCenter: () -> Unit,
    openLogs: () -> Unit,
    openUsage: () -> Unit,
    onEdit: () -> Unit,
    onDismissOutcome: () -> Unit,
    legacy: @Composable (HomeWidget) -> Unit,
) {
    val bottomInset = LocalBottomContentPadding.current
    val visible = state.homeOrder.filterNot { it in state.homeHidden }

    Column(Modifier.fillMaxSize().auroraBackdrop()) {
        HomeDesignTopBar(onEdit = onEdit, openLogs = openLogs, openUsage = openUsage)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = bottomInset + 16.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            // 批量动作的进度与结果不属于可摆放组件：它们是动作的反应，必须常在
            BatchProgressHost(state.batchProgress)
            BatchOutcomeHost(state.batchOutcome, onDismissOutcome)

            visible.forEach { widget ->
                when (widget) {
                    HomeWidget.STATUS -> GatewayHero(
                        state = state,
                        onStart = onStart,
                        onStop = onStop,
                        onCopy = onCopy,
                    )
                    HomeWidget.ACTIONS -> QuickActions(
                        onCheckin = onCheckin,
                        onTaskCenter = openTaskCenter,
                        onRefreshCredits = onRefreshCredits,
                        openLogs = openLogs,
                        onEdit = onEdit,
                    )
                    HomeWidget.METRICS -> TodayOverview(state, openUsage)
                    HomeWidget.TOPOLOGY -> DispatchDistribution(state)
                    HomeWidget.TREND -> ConsumptionTrend(state)
                    else -> legacy(widget)
                }
            }
        }
    }
}

// ------------------------------------------------------------------------- 顶栏

/**
 * 紧凑顶栏：品牌方标 + 名字/副标题，右侧两个 32dp 圆钮。
 *
 * 这里**不重复状态**：紧挨着的 Hero 已经用 21sp 写着「运行中/已停止」，顶栏再挂一个灰胶囊，
 * 一屏两个状态标签、还互相矛盾地一个灰一个黑，是最容易显得「没做完」的地方。
 * 需要状态就看 Hero，顶栏只回答「这是哪个页面、能点什么」。
 *
 * 结构上对齐其它页的 [PageHeader]（标题 + 副标题 + 右侧动作），只是去掉了 24sp 大字与下划线。
 */
@Composable
private fun HomeDesignTopBar(
    onEdit: () -> Unit,
    openLogs: () -> Unit,
    openUsage: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 页面是 edge-to-edge 的：不自己让出状态栏，顶栏会和系统图标、挖孔压在一条线上
            .statusBarsPadding()
            .height(52.dp)
            .padding(start = 16.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 方标用墨底白字：和「启动服务」那个主按钮是同一个墨色块，页面上只留这一种深色块，
        // 不再往暖米底上加一层薄荷绿
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.onSurface),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "ai",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, letterSpacing = (-0.3).sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.surface,
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "ai-gateway",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp, letterSpacing = (-0.2).sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "本地 OpenAI 兼容网关",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                color = muted(),
            )
        }
        Spacer(Modifier.weight(1f))

        Box {
            CircleIconButton(iconRes = R.drawable.ic_gw_more, label = "更多") { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("用量统计", style = MaterialTheme.typography.bodySmall) },
                    onClick = { menuOpen = false; openUsage() },
                )
                DropdownMenuItem(
                    text = { Text("编排组件", style = MaterialTheme.typography.bodySmall) },
                    onClick = { menuOpen = false; onEdit() },
                )
            }
        }
        CircleIconButton(iconRes = R.drawable.ic_gw_edit, label = "编辑首页", onClick = onEdit)
    }
}

/** 32dp 圆形描边按钮，图标 18dp。整个页面只有这两个位置用「壳 + 图标」的按钮。 */
@Composable
private fun CircleIconButton(iconRes: Int, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(GlassFillSoft)
            .border(0.7.dp, MaterialTheme.colorScheme.outline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(17.dp),
        )
    }
}

/** 状态圆点：外圈同色 12% 光环，让 6dp 的点在暖底上「亮」得起来。 */
@Composable
private fun StatusHaloDot(running: Boolean, size: Dp) {
    val color = if (running) MaterialTheme.colorScheme.primary else muted()
    Box(
        modifier = Modifier.size(size + 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (running) {
            Box(Modifier.size(size + 6.dp).clip(CircleShape).background(color.copy(alpha = 0.12f)))
        }
        Box(Modifier.size(size).clip(CircleShape).background(color))
    }
}

// ------------------------------------------------------------------------- 网关状态

/**
 * 整屏最重要的一块：状态字撑到 21sp，端口和地址在同一张卡里，复制不跳页。
 *
 * 「运行中」用墨色而不是绿色：状态本身由圆点表达，把整块标题染绿会抢掉下面数据的位置。
 */
@Composable
private fun GatewayHero(
    state: AppUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCopy: (text: String, message: String) -> Unit,
) {
    // 运行时长没有落库，只能从「这一屏第一次看到它在跑」开始算；每 30 秒重算一次，
    // 免得停在一屏看着数字不动。服务停了就清零，下次启动重新计。
    val since = remember(state.running) { if (state.running) System.currentTimeMillis() else 0L }
    var uptime by remember(since) { mutableStateOf(uptimeText(since)) }
    LaunchedEffect(since) {
        while (since > 0L) {
            delay(30_000L)
            uptime = uptimeText(since)
        }
    }

    val localUrl = state.localUrl.ifEmpty { "http://127.0.0.1:${state.port}/v1" }
    val lanUrl = state.lanUrls.firstOrNull()
    val meta = buildString {
        append(if (state.running) uptime else "服务未启动")
        if (lanUrl != null) append(" · 局域网可访问")
        append(" · 今日 ${formatCount(state.today.requests)} 次请求")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(CardShape)
            .padding(horizontal = 15.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusHaloDot(running = state.running, size = 7.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (state.running) "运行中" else "已停止",
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 21.sp, letterSpacing = (-0.5).sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = ":${state.port}",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 5.dp),
            )
            Spacer(Modifier.weight(1f))
            HeroButton(
                text = if (state.running) "停止服务" else "启动服务",
                filled = !state.running,
                onClick = { if (state.running) onStop() else onStart() },
            )
        }

        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp),
            color = muted(),
        )

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            AddressLine("本机", localUrl) { onCopy(localUrl, "已复制本机地址") }
            if (lanUrl != null) {
                AddressLine("局域网", lanUrl) { onCopy(lanUrl, "已复制局域网地址") }
            }
        }
    }
}

/** Hero 里的按钮：29dp 高胶囊，主操作反白填充，次操作用暖灰底。 */
@Composable
private fun HeroButton(text: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(29.dp)
            .clip(PillShape)
            .background(
                if (filled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.secondaryContainer,
            )
            .then(
                if (filled) Modifier else Modifier.border(0.7.dp, MaterialTheme.colorScheme.outline, PillShape),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 10.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = if (filled) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 一行地址：暖灰底 + 等宽地址 + 白底圆形复制键（复制键是这一行的唯一可点区域）。 */
@Composable
private fun AddressLine(label: String, value: String, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(35.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
            color = muted(),
            modifier = Modifier.width(32.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(23.dp)
                .clip(CircleShape)
                .background(GlassFillSoft)
                .border(0.7.dp, MaterialTheme.colorScheme.outline, CircleShape)
                .clickable(onClick = onCopy),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_gw_copy),
                contentDescription = "复制 $label 地址",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(11.dp),
            )
        }
    }
}

/** 运行时长：不足一分钟不编造「0 分」。 */
private fun uptimeText(since: Long): String {
    if (since <= 0L) return "已启动"
    val minutes = (System.currentTimeMillis() - since) / 60_000L
    return when {
        minutes < 1L -> "刚刚启动"
        minutes < 60L -> "已运行 $minutes 分"
        else -> "已运行 ${minutes / 60L} 小时 ${minutes % 60L} 分"
    }
}

// ------------------------------------------------------------------------- 快捷操作

/** 四个 70dp 图标块：只有图标有色彩，标签保持墨色，避免四个彩色标题抢戏。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickActions(
    onCheckin: () -> Unit,
    onTaskCenter: () -> Unit,
    onRefreshCredits: () -> Unit,
    openLogs: () -> Unit,
    onEdit: () -> Unit,
) {
    Column {
        SectionTitleRow(title = "快捷操作", trailing = "长按可排序")
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            QuickTile("批量签到", R.drawable.ic_gw_check, onCheckin, Modifier.weight(1f), onLongPress = onEdit)
            QuickTile("任务中心", R.drawable.ic_gw_list, onTaskCenter, Modifier.weight(1f), onLongPress = onEdit)
            QuickTile("刷新额度", R.drawable.ic_gw_refresh, onRefreshCredits, Modifier.weight(1f), onLongPress = onEdit)
            QuickTile("运行日志", R.drawable.ic_gw_doc, openLogs, Modifier.weight(1f), onLongPress = onEdit)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickTile(
    label: String,
    iconRes: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: () -> Unit = {},
) {
    Column(
        modifier = modifier
            .height(71.dp)
            .glassCard(TileShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = 9.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        // 圆底一律用暖砂（secondaryContainer），图标一律墨色：绿色不再铺面，
        // 只留给状态点、就绪环和增长数字，四个块之间不再有明暗差
        Box(
            modifier = Modifier
                .size(25.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(15.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

// ------------------------------------------------------------------------- 今日概览

/** 区块标题行：标题 + 右侧一条轻量说明，不加下划线和分隔线。 */
@Composable
private fun SectionTitleRow(title: String, trailing: String?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 7.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 10.5.sp),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.weight(1f))
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                color = muted(),
            )
        }
    }
}

@Composable
private fun TodayOverview(state: AppUiState, openUsage: () -> Unit) {
    val clock = remember(state.today.requests) { SimpleDateFormat("HH:mm", Locale.US).format(Date()) }
    val yesterday = state.daily.dropLast(1).lastOrNull()
    val delta = remember(state.today, yesterday) {
        val prev = yesterday?.requests ?: 0L
        if (prev <= 0L) null else (state.today.requests - prev).toDouble() / prev * 100.0
    }

    Column {
        SectionTitleRow(title = "今日概览", trailing = "更新于 $clock")
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                MetricTile(Modifier.weight(1f).clickable(onClick = openUsage)) {
                    TileLabel("今日请求")
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Column(Modifier.weight(1f)) {
                            TileValue(formatCount(state.today.requests))
                            TileNote(
                                text = when {
                                    delta == null -> "暂无昨日对照"
                                    delta >= 0 -> "↑ ${String.format(Locale.US, "%.1f", delta)}% 较昨日"
                                    else -> "↓ ${String.format(Locale.US, "%.1f", -delta)}% 较昨日"
                                },
                                highlight = delta != null && delta >= 0,
                            )
                        }
                        Sparkline(
                            values = remember(state.daily) { state.daily.takeLast(7).map { it.requests.toFloat() } },
                        )
                    }
                }
                MetricTile(Modifier.weight(1f).clickable(onClick = openUsage)) {
                    TileLabel("今日 tokens")
                    Spacer(Modifier.weight(1f))
                    TileValue(formatTokens(state.today.totalTokens))
                    TileNote(
                        "入 ${formatTokens(state.today.promptTokens)} · 出 ${formatTokens(state.today.completionTokens)}",
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                MetricTile(Modifier.weight(1f)) {
                    TileLabel("账号就绪")
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.Bottom) {
                                TileValue("${state.pool.usable}")
                                Text(
                                    text = "/${state.pool.total}",
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 10.sp),
                                    fontWeight = FontWeight.SemiBold,
                                    color = muted(),
                                    modifier = Modifier.padding(start = 1.dp, bottom = 2.dp),
                                )
                            }
                            TileNote("${state.providers.count { it.usableCount > 0 }} 个供应商在线")
                        }
                        ReadyRing(
                            fraction = if (state.pool.total > 0) {
                                state.pool.usable.toFloat() / state.pool.total
                            } else {
                                0f
                            },
                        )
                    }
                }
                MetricTile(Modifier.weight(1f)) {
                    TileLabel("已知额度")
                    Spacer(Modifier.weight(1f))
                    TileValue(formatCount(state.pool.totalCredits))
                    TileNote(
                        buildString {
                            append("已同步 ${state.pool.creditsKnown} 个账号")
                            if (state.pool.percentKnown > 0) append(" · ${state.pool.percentKnown} 个百分比")
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricTile(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .height(89.dp)
            .glassCard(TileShape)
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        content()
    }
}

@Composable
private fun TileLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.7.sp),
        color = muted(),
    )
}

@Composable
private fun TileValue(text: String, accent: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, letterSpacing = (-0.5).sp),
        fontWeight = FontWeight.Bold,
        color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}

@Composable
private fun TileNote(text: String, highlight: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 7.7.sp),
        color = if (highlight) MaterialTheme.colorScheme.primary else muted(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 1.dp),
    )
}

/** 请求数走势的小折线（无坐标轴、无填充）：给数字一个「在涨还是在跌」的旁证。 */
@Composable
private fun Sparkline(values: List<Float>) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.width(54.dp).height(24.dp)) {
        // 一天数据画不出走势；全 0 时也不要画一条贴底的直线，那看起来像误画的横线
        if (values.size < 2 || values.all { it <= 0f }) return@Canvas
        val maxValue = values.max().coerceAtLeast(1f)
        val minValue = values.min()
        val span = (maxValue - minValue).coerceAtLeast(1f)
        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = index * stepX
            // 顶部留 2dp 余量，否则峰值会贴着卡片边被裁掉
            val y = size.height - 2.dp.toPx() - (value - minValue) / span * (size.height - 4.dp.toPx())
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path,
            color = color,
            style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 26dp 圆环：底环用描边色，进度用主色，缺口朝上。 */
@Composable
private fun ReadyRing(fraction: Float) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(27.dp).padding(end = 1.dp)) {
        val stroke = 3.4.dp.toPx()
        val inset = stroke / 2
        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = track,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke),
        )
        if (fraction > 0f) {
            drawArc(
                color = accent,
                startAngle = -90f,
                sweepAngle = 360f * fraction.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

// ------------------------------------------------------------------------- 调度分布

/** 近 50 次请求落到了哪些供应商。条形只比长度，不叠那么多的百分比文字。 */
@Composable
private fun DispatchDistribution(state: AppUiState) {
    val rows = remember(state.calls, state.providers) {
        val recent = state.calls.take(50)
        recent.groupBy { it.providerId }
            .map { (providerId, calls) ->
                val info = state.providers.firstOrNull { it.id == providerId }
                DispatchRow(
                    name = info?.displayName ?: providerId.substringAfter(':').ifEmpty { providerId },
                    count = calls.size,
                    total = recent.size,
                    usable = info?.usableCount ?: 0,
                    accounts = info?.accountCount ?: 0,
                )
            }
            .sortedByDescending { it.count }
            .take(3)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(CardShape)
            .padding(15.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "调度分布",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 10.5.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "近 ${state.calls.take(50).size} 次",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                color = muted(),
            )
            if (state.activeRequests.isNotEmpty()) {
                Text(
                    text = " · ${state.activeRequests.size} 在途",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.5.sp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(11.dp))

        if (rows.isEmpty()) {
            Text(
                text = "暂无调度记录",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp),
                color = muted(),
            )
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.width(72.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(DistColors[index % DistColors.size]),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 9.3.sp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    val percent = if (row.total > 0) row.count.toFloat() / row.total else 0f
                    if (percent > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(percent)
                                .fillMaxSize()
                                .clip(RoundedCornerShape(3.dp))
                                .background(DistColors[index % DistColors.size]),
                        )
                    }
                }
                Text(
                    text = "${(row.count * 100.0 / row.total.coerceAtLeast(1)).toInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 8.7.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(30.dp).padding(start = 6.dp),
                )
                Text(
                    text = if (row.accounts > 0) "${row.usable}/${row.accounts}" else "—",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    color = muted(),
                    modifier = Modifier.width(26.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

private data class DispatchRow(
    val name: String,
    val count: Int,
    val total: Int,
    val usable: Int,
    val accounts: Int,
)

// ------------------------------------------------------------------------- 消耗趋势

/** 7/14 天切换 + 面积折线。切的是窗口长度，不是数据源，所以两档共用同一支画法。 */
@Composable
private fun ConsumptionTrend(state: AppUiState) {
    var days by remember { mutableIntStateOf(14) }
    val slice = remember(state.daily, days) { state.daily.takeLast(days) }
    val drawable = slice.size >= 2 && slice.any { it.totalTokens > 0 }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassCard(CardShape)
            .padding(15.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "消耗趋势",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 10.5.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            SegmentedDays(days) { days = it }
        }

        if (drawable) {
            Spacer(Modifier.height(9.dp))
            TrendChart(slice)
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(0, slice.size / 2, slice.size - 1).distinct().forEach { index ->
                    Text(
                        text = dayLabel(slice.size - 1 - index, slice.lastIndex),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 7.3.sp),
                        color = muted(),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LegendDot(MaterialTheme.colorScheme.primary, "输入 ${formatTokens(slice.sumOf { it.promptTokens })}")
                Spacer(Modifier.width(14.dp))
                LegendDot(Color(0xFFCFC7B6), "输出 ${formatTokens(slice.sumOf { it.completionTokens })}")
                Spacer(Modifier.weight(1f))
                Text(
                    text = "预估 ${String.format(Locale.US, "$%.2f", slice.sumOf { it.costMicros } / 1_000_000.0)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            Text(
                text = "暂无足够历史，累积几天后显示趋势",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 9.sp),
                color = muted(),
                modifier = Modifier.padding(vertical = 20.dp),
            )
        }
    }
}

@Composable
private fun SegmentedDays(current: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .clip(PillShape)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(7, 14).forEach { option ->
            val selected = option == current
            Box(
                modifier = Modifier
                    .clip(PillShape)
                    .then(
                        if (selected) {
                            Modifier
                                .background(GlassFillSoft)
                                .border(0.7.dp, MaterialTheme.colorScheme.outline, PillShape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable { onChange(option) }
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(
                    text = "$option 天",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else muted(),
                )
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(5.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Spacer(Modifier.width(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 7.7.sp),
            color = muted(),
        )
    }
}

/** 面积折线：输入铺一层 12% 的面积，输出只画线，两条共用同一根纵轴（tokens）。 */
@Composable
private fun TrendChart(slice: List<UsageStats>) {
    val accent = MaterialTheme.colorScheme.primary
    val secondary = Color(0xFFCFC7B6)
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val n = slice.size

    Canvas(Modifier.fillMaxWidth().height(76.dp)) {
        if (n < 2) return@Canvas
        val maxValue = slice.maxOf { maxOf(it.promptTokens, it.completionTokens) }.coerceAtLeast(1L)
        val stepX = size.width / (n - 1)
        val topPad = 4.dp.toPx()
        val usableHeight = size.height - topPad

        // 三条横向参考线：只给「高度感」，不标刻度（刻度在幅度差异这么大的图里意义不大）
        listOf(0.22f, 0.5f, 0.78f).forEach { fraction ->
            val y = topPad + usableHeight * fraction
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 0.7.dp.toPx())
        }

        fun yOf(value: Long): Float = topPad + (1f - value.toFloat() / maxValue) * (usableHeight - 2.dp.toPx())

        val inPath = Path()
        val inFill = Path()
        slice.forEachIndexed { index, day ->
            val x = index * stepX
            val y = yOf(day.promptTokens)
            if (index == 0) {
                inPath.moveTo(x, y)
                inFill.moveTo(x, size.height)
                inFill.lineTo(x, y)
            } else {
                inPath.lineTo(x, y)
                inFill.lineTo(x, y)
            }
        }
        inFill.lineTo(size.width, size.height)
        inFill.close()
        drawPath(inFill, color = accent.copy(alpha = 0.12f))
        drawPath(
            inPath,
            color = accent,
            style = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        val outPath = Path()
        slice.forEachIndexed { index, day ->
            val x = index * stepX
            val y = yOf(day.completionTokens)
            if (index == 0) outPath.moveTo(x, y) else outPath.lineTo(x, y)
        }
        drawPath(
            outPath,
            color = secondary,
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 从「今天」往回数 offset 天的 M/d 标签；窗口外的日期不显示。 */
private val DAY_LABEL_FORMAT = SimpleDateFormat("M-d", Locale.US)

private fun dayLabel(indexInSlice: Int, lastIndex: Int): String {
    val back = lastIndex - indexInSlice
    if (back < 0) return ""
    return DAY_LABEL_FORMAT.format(Date(System.currentTimeMillis() - back * 86_400_000L))
}
