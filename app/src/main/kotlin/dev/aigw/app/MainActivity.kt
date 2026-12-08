package dev.aigw.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import dev.aigw.app.ui.Springs
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.aigw.app.data.CrashReporter
import dev.aigw.app.service.GatewayTileService
import dev.aigw.app.ui.pushPopSpec
import dev.aigw.app.ui.tabContentSpec
import dev.aigw.app.ui.LocalBottomContentPadding
import dev.aigw.app.ui.LocalRootAurora
import dev.aigw.app.ui.auroraBackdrop
import dev.aigw.app.ui.AppUiState
import dev.aigw.app.ui.ApiSettingsScreen
import dev.aigw.app.ui.CrashLogScreen
import dev.aigw.app.ui.AppViewModel
import dev.aigw.app.ui.ThemeSettingsScreen
import dev.aigw.app.ui.CustomProviderScreen
import dev.aigw.app.ui.CreditCenterScreen
import dev.aigw.app.ui.HomeScreen
import dev.aigw.app.ui.KeepAliveScreen
import dev.aigw.app.ui.LogsScreen
import dev.aigw.app.ui.MeScreen
import dev.aigw.app.ui.ModelsScreen
import dev.aigw.app.ui.ProviderDetailScreen
import dev.aigw.app.ui.ProviderListScreen
import dev.aigw.app.ui.ProviderCreditsScreen
import dev.aigw.app.ui.ProxyScreen
import dev.aigw.app.ui.ResilienceScreen
import dev.aigw.app.ui.SecurityProtectionScreen
import dev.aigw.app.ui.SubPage
import dev.aigw.app.ui.AccountTransferScreen
import dev.aigw.app.ui.ClientKeysScreen
import dev.aigw.app.ui.ModelPricingScreen
import dev.aigw.app.ui.RequestRewriteScreen
import dev.aigw.app.ui.RoutingGroupsScreen
import dev.aigw.app.ui.TaskCenterScreen
import dev.aigw.app.ui.UsageScreen
import dev.aigw.app.ui.formatBytes
import dev.aigw.app.ui.formatSpeed
import dev.aigw.app.ui.UpdateDownload
import dev.aigw.app.ui.providers.ProviderUiRegistry
import dev.aigw.app.ui.theme.AiGatewayTheme
import dev.aigw.app.ui.theme.AppColors
import dev.aigw.app.ui.theme.LocalAppColors
import dev.aigw.app.ui.theme.LocalUiStyle
import dev.aigw.app.ui.theme.UiStyle
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.NavigationBarItem

class MainActivity : ComponentActivity() {

    private var viewModel: AppViewModel? = null

    private val gatewayToggledReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 磁贴启停后通知界面刷新（磁贴无法直接触达 ViewModel）
            viewModel?.refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        registerGatewayToggledReceiver()
        setContent {
            val vm: AppViewModel = viewModel(factory = appViewModelFactory())
            viewModel = vm
            val state by vm.state.collectAsStateWithLifecycle()
            AiGatewayTheme(
                themeMode = state.themeMode,
                uiStyle = state.uiStyle,
            ) {
                AppRoot(vm, state)
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(gatewayToggledReceiver) }
        viewModel = null
        super.onDestroy()
    }

    private fun registerGatewayToggledReceiver() {
        val filter = IntentFilter(GatewayTileService.ACTION_GATEWAY_TOGGLED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(gatewayToggledReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(gatewayToggledReceiver, filter)
        }
    }

    private fun appViewModelFactory() = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AppViewModel(application) as T
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("首页", Icons.Filled.Home),
    Providers("供应", Icons.Filled.Person),
    Models("模型", Icons.Filled.Storage),
    Logs("记录", Icons.Filled.History),
    Me("我的", Icons.Filled.Settings),
}

@Composable
private fun AppRoot(viewModel: AppViewModel, state: AppUiState) {
    var tab by remember { mutableStateOf(Tab.Home) }
    var subPage by remember { mutableStateOf<SubPage?>(null) }
    // 上次崩溃过就直接打开崩溃页：用户重进时最想看的就是「为什么崩了」
    var crashChecked by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    // 玻璃采样状态：内容层写入，底栏读取
    val hazeState = remember { HazeState() }
    // 拿在组合上下文里，不能在 LaunchedEffect 的挂起体里调 @Composable
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        if (!crashChecked) {
            crashChecked = true
            // 只看「本次启动之前」写过的那一份：崩溃发生在上一进程，应用私有目录里的
            // 最新文件就是它。消费一次后不再自动跳，避免每次启动都堵在崩溃页。
            val latest = CrashReporter.list(context).firstOrNull()
            if (latest != null && CrashReporter.consumeAutoOpen(context, latest)) {
                subPage = SubPage.CrashLog
            }
        }
    }
    LaunchedEffect(state.notice) {
        if (state.notice.isNotEmpty()) {
            snackbarHostState.showSnackbar(state.notice)
            viewModel.consumeNotice()
        }
    }
    LaunchedEffect(state.busy) {
        if (state.busy.isNotEmpty()) snackbarHostState.showSnackbar(state.busy)
    }

    // 系统返回与页内返回按钮同层级：二级页回它的上级，其余回主 tab
    BackHandler(enabled = subPage != null) {
        subPage = when (val page = subPage) {
            is SubPage.ProviderCredits -> SubPage.CreditCenter
            is SubPage.CustomProviderEdit ->
                page.key?.let { SubPage.ProviderDetail(ProviderUiRegistry.CUSTOM_PREFIX + it) }
            else -> null
        }
    }

    // Miuix 风格自带 HyperOS 底栏；ChatGPT 风格用悬浮的玻璃胶囊底栏
    val miuix = state.uiStyle == UiStyle.Miuix
    val chatgpt = state.uiStyle == UiStyle.ChatGPT
    // 玻璃风格的柔光底由根容器统一铺：Scaffold 自己保持透明，否则底栏那一块
    // 会被 containerColor 涂成实色，和页面的渐变接不上（实机上就是「底栏和页面不是一个底色」）。
    Box(
        Modifier
            .fillMaxSize()
            .then(
                if (chatgpt) Modifier.auroraBackdrop()
                else Modifier.background(MaterialTheme.colorScheme.background),
            ),
    ) {
    CompositionLocalProvider(
        LocalBottomContentPadding provides if (chatgpt) 96.dp else 0.dp,
        LocalRootAurora provides chatgpt,
    ) {
    Scaffold(
        containerColor = if (chatgpt) Color.Transparent else MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 悬浮底栏时让内容铺到屏幕底部，由导航栏自己层叠在上面；
        // 同时给内容区留出底栏高度，避免最后一屏内容被玻璃盖住。
        contentWindowInsets = if (chatgpt) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        bottomBar = {
            // ChatGPT 风格不放 bottomBar：那里会给内容让出一条固定高度的位置，
            // 玻璃胶囊就变成「贴在屏幕底部的一条栏」。它改成叠在内容之上的浮层（见外层 Box）。
            if (!chatgpt) {
                MiuixNavBar(tab, subPage, onSelect = { item ->
                    subPage = null
                    tab = item
                    if (item == Tab.Models) viewModel.ensureModelsLoaded()
                })
            }
        },
    ) { insets ->
        Box(
            Modifier
                .fillMaxSize()
                // 悬浮底栏时内容**铺满全屏**，不因 insets 向上抬：
                // 否则底栏背后是一片空白背景，玻璃无像素可采样，看起来就是完全没模糊。
                .then(
                    if (chatgpt) {
                        Modifier.hazeSource(hazeState)
                    } else {
                        Modifier.padding(bottom = insets.calculateBottomPadding())
                    },
                ),
        ) {
            // 二级页推拉过渡：推入从右滑入，返回向右滑出
            AnimatedContent(
                targetState = subPage,
                transitionSpec = { pushPopSpec() },
                label = "subPage",
            ) { page ->
                when (page) {
                is SubPage.ProviderDetail -> ProviderDetailScreen(
                    providerId = page.providerId,
                    state = state,
                    viewModel = viewModel,
                    onBack = { subPage = null },
                    onEditCustom = { subPage = SubPage.CustomProviderEdit(it.removePrefix("custom:")) },
                )

                is SubPage.CustomProviderEdit -> CustomProviderScreen(
                    existing = state.customProviders.firstOrNull { it.key == page.key },
                    existingKeys = page.key
                        ?.let { key -> state.accountsOf("${ProviderUiRegistry.CUSTOM_PREFIX}$key") }
                        ?.map { viewModel.accountApiKey("${ProviderUiRegistry.CUSTOM_PREFIX}${page.key}", it.uid) }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty(),
                    onSave = {
                        viewModel.saveCustomProvider(it)
                        subPage = SubPage.ProviderDetail(it.providerId)
                    },
                    onDelete = {
                        viewModel.removeCustomProvider(it)
                        subPage = null
                    },
                    onFetchModels = { baseUrl, apiKey, onResult ->
                        viewModel.fetchCustomModels(baseUrl, apiKey, onResult)
                    },
                    onBack = {
                        subPage = page.key?.let { SubPage.ProviderDetail(ProviderUiRegistry.CUSTOM_PREFIX + it) }
                    },
                )

                SubPage.Usage -> UsageScreen(state, viewModel) { subPage = null }
                SubPage.TaskCenter -> TaskCenterScreen(
                    state = state,
                    viewModel = viewModel,
                    onOpenProviders = {
                        // 空态里的「去供应商页」：切回供应商 tab，并关掉这个二级页
                        tab = Tab.Providers
                        subPage = null
                    },
                    onBack = { subPage = null },
                )
                SubPage.CreditCenter -> CreditCenterScreen(
                    state = state,
                    onOpen = { subPage = SubPage.ProviderCredits(it) },
                    onBack = { subPage = null },
                )
                is SubPage.ProviderCredits -> ProviderCreditsScreen(
                    providerId = page.providerId,
                    state = state,
                    viewModel = viewModel,
                    onBack = { subPage = SubPage.CreditCenter },
                )
                SubPage.KeepAlive -> KeepAliveScreen(state, viewModel) { subPage = null }
                SubPage.Proxy -> ProxyScreen(state, viewModel) { subPage = null }
                SubPage.ApiSettings -> ApiSettingsScreen(state, viewModel) { subPage = null }
                SubPage.SecurityProtection -> SecurityProtectionScreen(state, viewModel) { subPage = null }
                SubPage.Resilience -> ResilienceScreen(state, viewModel) { subPage = null }
                SubPage.ThemeSettings -> ThemeSettingsScreen(
                    state = state,
                    viewModel = viewModel,
                    onBack = { subPage = null },
                )
                SubPage.AccountTransfer -> AccountTransferScreen(state, viewModel) { subPage = null }
                SubPage.ClientKeys -> ClientKeysScreen(state, viewModel) { subPage = null }
                SubPage.RoutingGroups -> RoutingGroupsScreen(state, viewModel) { subPage = null }
                SubPage.ModelPricing -> ModelPricingScreen(state, viewModel) { subPage = null }
                SubPage.RequestRewrite -> RequestRewriteScreen(state, viewModel) { subPage = null }
                SubPage.CrashLog -> CrashLogScreen { subPage = null }
                null -> MainTabs(
                    viewModel = viewModel,
                    state = state,
                    tab = tab,
                    onTab = { newTab ->
                        subPage = null
                        tab = newTab
                        if (newTab == Tab.Models) viewModel.ensureModelsLoaded()
                    },
                    onSubPage = { subPage = it },
                )
                }
            }
        }
    }
    }
    // 悬浮玻璃胶囊：叠在内容之上，**不占布局位置**（Scaffold 已不再为它留一条底栏高度），
    // 内容滚动时从玻璃下方穿过去，模糊采样到的就是真实内容。
    if (chatgpt) {
        FloatingNavBar(
            tab = tab,
            subPage = subPage,
            haze = hazeState,
            onSelect = { item ->
                subPage = null
                tab = item
                if (item == Tab.Models) viewModel.ensureModelsLoaded()
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
    }

    // 「稍后」只在本次会话内生效：关掉后仍可用「检查更新」重新拉出更新弹窗
    var updatePromptDismissed by remember(state.updateInfo?.version) { mutableStateOf(false) }
    val download = state.updateDownload
    val updateBusy = download is UpdateDownload.Probing || download is UpdateDownload.Downloading
    // 当前安装包能否自己装 APK（旧版本含 v2.13.1 缺 REQUEST_INSTALL_PACKAGES，必然装不了）
    val canSelfInstall = viewModel.canInstallUpdate()
    state.updateInfo?.takeIf { !updatePromptDismissed }?.let { info ->
        AlertDialog(
            onDismissRequest = { if (!updateBusy) updatePromptDismissed = true },
            title = { Text("发现新版本 ${info.version}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!canSelfInstall) {
                        // 旧版本（含 v2.13.1）缺少 REQUEST_INSTALL_PACKAGES，应用内安装必然失败
                        Text(
                            "已更新至 v2.13.1 版本的用户需点击项目仓库下载更新，因为应用内更新有 bug",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "更新日志",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (info.notes.isEmpty()) {
                        Text(
                            "该版本没有提供更新说明。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = info.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                    // 应用内更新的进度就摆在更新日志下方，不另开页面
                    when (download) {
                        is UpdateDownload.Probing -> Text(
                            "正在测速直连与国内镜像…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        is UpdateDownload.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${download.source} · ${formatBytes(download.downloaded)} / ${formatBytes(download.total)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            LinearProgressIndicator(
                                progress = {
                                    if (download.total <= 0) 0f
                                    else (download.downloaded.toFloat() / download.total).coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                            )
                            Text(
                                "${formatSpeed(download.bytesPerSecond)} · ${download.threads} 线程并发",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        is UpdateDownload.Ready -> Text(
                            if (canSelfInstall) {
                                "安装包已就绪（${download.source}），点「安装」完成更新。"
                            } else {
                                "本版本无法应用内安装，请点下方「到仓库下载」手动更新。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        is UpdateDownload.Failed -> Text(
                            "下载失败：${download.reason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        null -> Unit
                    }
                }
            },
            confirmButton = {
                when (download) {
                    is UpdateDownload.Ready -> TextButton(onClick = {
                        // 自身包装不了时系统安装器根本不会被唤起，直接给用户可行的出路
                        if (canSelfInstall) viewModel.installUpdate() else viewModel.openReleasePage(info.url)
                    }) { Text(if (canSelfInstall) "安装" else "到仓库下载") }
                    is UpdateDownload.Failed, null -> TextButton(onClick = {
                        if (info.apkUrl == null) viewModel.openReleasePage(info.url) else viewModel.downloadUpdate(info)
                    }) { Text(if (info.apkUrl == null) "前往下载" else "应用内更新") }
                    else -> TextButton(onClick = { viewModel.cancelUpdateDownload() }) { Text("取消下载") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    if (updateBusy) viewModel.cancelUpdateDownload()
                    updatePromptDismissed = true
                }) { Text("稍后") }
            },
        )
    }
}

/**
 * Miuix 风格的底栏：HyperOS 的图标 + 文字，选中项加粗并换成强调色。
 *
 * 不只换色：HyperOS 底栏带顶部细分隔线、图标更大，选中态用强调色。
 */
@Composable
private fun MiuixNavBar(tab: Tab, subPage: SubPage?, onSelect: (Tab) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val unselected = MaterialTheme.colorScheme.onSurfaceVariant
    top.yukonga.miuix.kmp.basic.NavigationBar {
        Tab.entries.forEach { item ->
            NavigationBarItem(
                selected = subPage == null && tab == item,
                onClick = { onSelect(item) },
                icon = item.icon,
                label = item.label,
                colors = NavigationBarDefaults.navigationBarItemColors(
                    unselectedContentColor = unselected,
                    selectedContentColor = primary,
                ),
            )
        }
    }
}

/**
 * 悬浮底栏：iOS 26 液态玻璃胶囊。
 *
 * 形状是**胶囊**（Pill）：圆角半径 = 高度的一半，所以不写固定 dp，而是用 [CircleShape]；
 * 宽度也不铺满，而是按内容收缩后居中——iOS 的悬浮栏就是一条“分频团”，
 * 铺满整屏再加圆角矩形看起来完全不是那个东西。
 */
@Composable
private fun FloatingNavBar(
    tab: Tab,
    subPage: SubPage?,
    haze: HazeState,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedAccent = LocalAppColors.current.accentStart
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val tintAlpha = if (isLight) 0.18f else 0.14f
    val surfaceColor = MaterialTheme.colorScheme.surface
    // 2.x 的 Style 按引用比较，每次重组新建会反复替换节点，必须 remember。
    val glassStyle = remember(surfaceColor, tintAlpha) {
        HazeBlurStyle {
            backgroundColor(Color.Transparent)
            blurRadius(40.dp)
            noiseFactor(0.04f)
            colorEffects(
                listOf(
                    HazeColorEffect.tint(surfaceColor.copy(alpha = tintAlpha)),
                ),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            // 底边距收紧：胶囊贴着内容底部浮着，下方只留手势条的空间
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .shadow(
                    elevation = 16.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.30f),
                    spotColor = Color.Black.copy(alpha = 0.40f),
                )
                .clip(CircleShape)
                // 玻璃本体：模糊背景 + 极浅色调。不透明度必须低，
                // 否则实色会把模糊盖住，看上去就是一块普通半透明底。
                .hazeBlur(
                    input = HazeInput.Sources(haze),
                    style = glassStyle,
                )
                .drawWithContent {
                    drawContent()
                    // 胶囊内描边：玻璃边缘的一圈亮线
                    val border = 1.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = if (isLight) 0.60f else 0.20f),
                        topLeft = Offset(border / 2f, border / 2f),
                        size = Size(size.width - border, size.height - border),
                        cornerRadius = CornerRadius(size.height / 2f),
                        style = Stroke(width = border),
                    )
                    // 顶部高光：胶囊上半部分被照亮，且只在水平方向也渐变，不糊满整条
                    val highlightHeight = size.height * 0.55f
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (isLight) 0.55f else 0.18f),
                                Color.Transparent,
                            ),
                            startY = 0f,
                            endY = highlightHeight,
                        ),
                        size = Size(size.width, highlightHeight),
                    )
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tab.entries.forEach { item ->
                    NavGlassItem(
                        item = item,
                        selected = subPage == null && tab == item,
                        isLight = isLight,
                        onClick = { onSelect(item) },
                    )
                }
            }
        }
    }
}

/**
 * 单个 tab：按压回弹 + 触感反馈 + 选中胶囊展开。
 *
 * 之前的实现是「直接改背景色 + 直接显隐文字」，点击既没有按下反馈，切换时文字还会瞬间
 * 撑开/塌缩，整条胶囊跟着跳一下。这里补三件事：
 * 1. 按下缩到 0.92、松手用 Bouncy 回弹，形成物理手感；
 * 2. 触发一次轻触反馈（TextHandleMove），盲点也有回应；
 * 3. 选中胶囊的底色、图标色、文字宽度都走插值，切换是「长出来」而不是「跳出来」。
 */
@Composable
private fun NavGlassItem(
    item: Tab,
    selected: Boolean,
    isLight: Boolean,
    onClick: () -> Unit,
) {
    val accent = LocalAppColors.current.accentStart
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.92f
            selected -> 1.02f
            else -> 1f
        },
        animationSpec = Springs.Bouncy,
        label = "navScale",
    )
    val pill by animateFloatAsState(
        targetValue = when {
            selected -> if (isLight) 0.16f else 0.20f
            pressed -> 0.10f
            else -> 0f
        },
        animationSpec = tween(180),
        label = "navPill",
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200),
        label = "navTint",
    )
    // 选中瞬间图标「弹一下」：切页是有反馈的，不是整条栏悄悄换个颜色
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.08f else 1f,
        animationSpec = Springs.Bouncy,
        label = "navIcon",
    )
    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(accent.copy(alpha = pill))
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true, color = accent.copy(alpha = 0.16f)),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = item.label,
            tint = iconTint,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
        )
        // 只给选中项显示文字：这才是 iOS 胶囊栏的形态；宽度用动画展开，避免布局跳变
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(tween(160)) +
                expandHorizontally(tween(220, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(120)) +
                shrinkHorizontally(tween(170, easing = FastOutSlowInEasing)),
        ) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

/** 主 Tab 页面：切换时按索引方向做小幅滑移 + 淡入淡出。 */
@Composable
private fun MainTabs(
    viewModel: AppViewModel,
    state: AppUiState,
    tab: Tab,
    onTab: (Tab) -> Unit,
    onSubPage: (SubPage?) -> Unit,
) {
    AnimatedContent(
        targetState = tab,
        transitionSpec = { tabContentSpec { it.ordinal } },
        label = "tab",
    ) { page ->
        when (page) {
            Tab.Home -> HomeScreen(
                state = state,
                viewModel = viewModel,
                openTaskCenter = { onSubPage(SubPage.TaskCenter) },
                openLogs = { onTab(Tab.Logs) },
                openUsage = { onSubPage(SubPage.Usage) },
            )
            Tab.Providers -> ProviderListScreen(
                state = state,
                onOpen = { onSubPage(SubPage.ProviderDetail(it)) },
                onAddCustom = { onSubPage(SubPage.CustomProviderEdit(null)) },
            )
            Tab.Models -> ModelsScreen(state, viewModel)
            Tab.Logs -> LogsScreen(state, viewModel)
            Tab.Me -> MeScreen(state, viewModel, open = { onSubPage(it) })
        }
    }
}