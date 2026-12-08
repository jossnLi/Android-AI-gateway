package dev.aigw.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// 黑金极简设计规范 Token（默认值；实际生效值见 Appearance.kt 的 LocalAppColors）
val GoldAccent = Color(0xFFD4A843)
val GoldText = Color(0xFFB88A20)
val HairlineBorder = Color(0xFFEAEAEA)

/** 告警琥珀：客户端中断的调用记录与日志 WARN 级别共用（非错误态，区别于 error 红）。 */
val WarningAmber = Color(0xFFC97F0A)

/** 近黑深色（与浅色 scheme 的 onSurface 同值）：趋势图「输出」序列的线条/图例与色相环滑块描边等需压深的深色前景。 */
val DeepInk = Color(0xFF0D0D0D)

/** 用 [app] 的两端金构造浅色 scheme；其余语义色固定。 */
private fun lightScheme(app: AppColors): ColorScheme = lightColorScheme(
    primary = app.goldStart,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFBF6EA),
    onPrimaryContainer = Color(0xFF6B4E0E),
    secondary = app.goldText,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF5F5F7),
    onSecondaryContainer = Color(0xFF0D0D0D),
    tertiary = Color(0xFF10B981),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF0FDF4),
    onTertiaryContainer = Color(0xFF166534),
    background = Color(0xFFFCFCFD),
    onBackground = Color(0xFF0D0D0D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0D0D0D),
    surfaceVariant = Color(0xFFF8F8FA),
    onSurfaceVariant = Color(0xFF777777),
    surfaceContainerHighest = Color(0xFFF0F0F2),
    outline = HairlineBorder,
    outlineVariant = Color(0xFFEDEDED),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
)

/** 用 [app] 的两端金构造深色 scheme；其余语义色固定。 */
private fun darkScheme(app: AppColors): ColorScheme = darkColorScheme(
    primary = app.goldStart,
    onPrimary = Color(0xFF141414),
    primaryContainer = Color(0xFF2A2210),
    onPrimaryContainer = Color(0xFFE5C158),
    secondary = app.goldText,
    onSecondary = Color(0xFF141414),
    secondaryContainer = Color(0xFF1E1E1E),
    onSecondaryContainer = Color(0xFFF5F5F5),
    tertiary = Color(0xFF10B981),
    onTertiary = Color(0xFF141414),
    tertiaryContainer = Color(0xFF064E3B),
    onTertiaryContainer = Color(0xFFD1FAE5),
    background = Color(0xFF0A0A0A),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF141414),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF1E1E1E),
    onSurfaceVariant = Color(0xFF999999),
    surfaceContainerHighest = Color(0xFF262626),
    outline = Color(0xFF2A2A2A),
    outlineVariant = Color(0xFF2A2A2A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

/** ChatGPT 风格的圆角：整体比黑金那套更圆，接近聊天气泡与胶囊按钮的观感。 */
private val ChatGptShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

/**
 * ChatGPT 风格浅色：暖纸底 + 纯白卡片 + 墨色文字，只留一个松绿强调。
 *
 * 用暖中性色而不是冷灰：冷灰配白会糊成一片，暖底能让白卡自然浮起来；
 * 绿也只出现在状态点、正增长、主数据和图表上，不做大面积填充。
 */
private fun chatgptLightScheme(): ColorScheme = lightColorScheme(
    primary = ChatGPTGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE7F1EC),
    onPrimaryContainer = Color(0xFF155C45),
    secondary = Color(0xFF5F5C53),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0EEE8),
    onSecondaryContainer = Color(0xFF171613),
    tertiary = ChatGPTGreen,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE7F1EC),
    onTertiaryContainer = Color(0xFF155C45),
    background = Color(0xFFF4F3EF),
    onBackground = Color(0xFF171613),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171613),
    surfaceVariant = Color(0xFFF5F3ED),
    onSurfaceVariant = Color(0xFF5F5C53),
    surfaceContainerHighest = Color(0xFFECE9E1),
    outline = Color(0xFFE8E5DC),
    outlineVariant = Color(0xFFEDEAE2),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFBE9E7),
    onErrorContainer = Color(0xFF7C1D16),
)

/**
 * ChatGPT 风格深色：同一套暖中性色压暗后的版本。
 *
 * 底色不用纯黑偏蓝的 #212121，而是带一点暖褐的 #1B1A17，和浅色版是一家人；
 * 绿色提亮到 #4FAE8B，否则 #1E7A5C 压在深底上看不清。
 */
private fun chatgptDarkScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFF4FAE8B),
    onPrimary = Color(0xFF08251C),
    primaryContainer = Color(0xFF1D4B3C),
    onPrimaryContainer = Color(0xFFD6F2E7),
    secondary = Color(0xFFA9A59B),
    onSecondary = Color(0xFF1B1A17),
    secondaryContainer = Color(0xFF2F2D29),
    onSecondaryContainer = Color(0xFFEFEDE7),
    tertiary = Color(0xFF4FAE8B),
    onTertiary = Color(0xFF08251C),
    tertiaryContainer = Color(0xFF1D4B3C),
    onTertiaryContainer = Color(0xFFD6F2E7),
    background = Color(0xFF1B1A17),
    onBackground = Color(0xFFEFEDE7),
    surface = Color(0xFF242320),
    onSurface = Color(0xFFEFEDE7),
    surfaceVariant = Color(0xFF2B2A26),
    onSurfaceVariant = Color(0xFFA9A59B),
    surfaceContainerHighest = Color(0xFF343230),
    outline = Color(0xFF3A3833),
    outlineVariant = Color(0xFF33312D),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF5C1A16),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * 应用主题。
 *
 * @param themeMode 明暗模式（跟随系统 / 深色 / 浅色）。
 * @param appColors 金色渐变两端；通过 [LocalAppColors] 下发给 UI。
 * @param backgroundOverride 只替换页面底色，卡片/表面色不受影响。
 * @param dynamicColor 动态取色（Android 12+）；开启时优先级最高，配色方案不再生效。
 * @param uiStyle 界面风格：默认 ChatGPT 风格，可切回黑金（Default）或 Miuix（HyperOS）。
 *        后两者忽略金色与底色覆盖。
 */
@Composable
fun AiGatewayTheme(
    dynamicColor: Boolean = false,
    themeMode: ThemeMode = ThemeMode.System,
    appColors: AppColors = defaultAppColors,
    backgroundOverride: Color? = null,
    uiStyle: UiStyle = UiStyle.ChatGPT,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    if (uiStyle == UiStyle.Miuix) {
        MiuixThemeContent(dark, content)
        return
    }
    // ChatGPT 风格用固定的品牌配色：自定义金、底色覆盖与动态取色在这套风格下都不生效。
    if (uiStyle == UiStyle.ChatGPT) {
        ChatGptThemeContent(dark, content)
        return
    }
    // 必须 remember：dynamicXxxColorScheme() 每次调用都会重新读取系统资源，
    // 而主题在每次重组时都会被求值——不缓存就是持续的重复分配。
    val scheme = remember(dynamicColor, dark, appColors, backgroundOverride, context) {
        val base = when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            dark -> darkScheme(appColors)
            else -> lightScheme(appColors)
        }
        if (backgroundOverride != null) base.copy(background = backgroundOverride) else base
    }
    CompositionLocalProvider(
        LocalAppColors provides appColors,
        LocalUiStyle provides UiStyle.Default,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = AppShapes, content = content)
    }
}

/** Miuix 风格：同时提供 Miuix 令牌与对应的 Material3 映射，页面代码不用区分风格。 */
@Composable
private fun MiuixThemeContent(dark: Boolean, content: @Composable () -> Unit) {
    val tokens = remember(dark) { miuixTokens(dark) }
    CompositionLocalProvider(
        LocalAppColors provides miuixAppColors,
        LocalUiStyle provides UiStyle.Miuix,
    ) {
        top.yukonga.miuix.kmp.theme.MiuixTheme(colors = tokens.miuix) {
            MaterialTheme(colorScheme = tokens.material, shapes = tokens.shapes, content = content)
        }
    }
}

/** ChatGPT 风格：白/近黑底 + 灰面板 + 绿色强调，圆角更圆。 */
@Composable
private fun ChatGptThemeContent(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = remember(dark) { if (dark) chatgptDarkScheme() else chatgptLightScheme() }
    CompositionLocalProvider(
        LocalAppColors provides chatgptAppColors,
        LocalUiStyle provides UiStyle.ChatGPT,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = ChatGptShapes, content = content)
    }
}
