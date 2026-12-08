package dev.aigw.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 语义色 Token（与界面风格无关；风格强调色见 Appearance.kt 的 LocalAppColors）
val HairlineBorder = Color(0xFFEAEAEA)

/** 告警琥珀：客户端中断的调用记录与日志 WARN 级别共用（非错误态，区别于 error 红）。 */
val WarningAmber = Color(0xFFC97F0A)

/** 近黑深色（与浅色 scheme 的 onSurface 同值）：趋势图「输出」序列的线条/图例等需压深的深色前景。 */
val DeepInk = Color(0xFF0D0D0D)

/** ChatGPT 风格的圆角：接近聊天气泡与胶囊按钮的观感。 */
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
    primaryContainer = Color(0xFFE6EADF),
    onPrimaryContainer = Color(0xFF234436),
    secondary = Color(0xFF5B574D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFEAE0),
    onSecondaryContainer = Color(0xFF1B1A17),
    tertiary = ChatGPTGreen,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE6EADF),
    onTertiaryContainer = Color(0xFF234436),
    background = Color(0xFFF4F2EC),
    onBackground = Color(0xFF1B1A17),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1A17),
    surfaceVariant = Color(0xFFF2EFE7),
    onSurfaceVariant = Color(0xFF5B574D),
    surfaceContainerHighest = Color(0xFFE9E4D9),
    outline = Color(0xFFE7E2D7),
    outlineVariant = Color(0xFFEFEBE1),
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
    primary = Color(0xFF7FAE95),
    onPrimary = Color(0xFF0B241B),
    primaryContainer = Color(0xFF1F4437),
    onPrimaryContainer = Color(0xFFDCEBE1),
    secondary = Color(0xFFA7A296),
    onSecondary = Color(0xFF191815),
    secondaryContainer = Color(0xFF2C2A26),
    onSecondaryContainer = Color(0xFFF0EDE6),
    tertiary = Color(0xFF7FAE95),
    onTertiary = Color(0xFF0B241B),
    tertiaryContainer = Color(0xFF1F4437),
    onTertiaryContainer = Color(0xFFDCEBE1),
    background = Color(0xFF191815),
    onBackground = Color(0xFFF0EDE6),
    surface = Color(0xFF232120),
    onSurface = Color(0xFFF0EDE6),
    surfaceVariant = Color(0xFF2A2825),
    onSurfaceVariant = Color(0xFFA7A296),
    surfaceContainerHighest = Color(0xFF322F2B),
    outline = Color(0xFF38352F),
    outlineVariant = Color(0xFF302E2A),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF5C1A16),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * 应用主题。
 *
 * 只有两套界面风格：[UiStyle.ChatGPT]（默认）与 [UiStyle.Miuix]；
 * 两套都用固定的品牌色，因此不再需要动态取色、自定义强调色与页面底色覆盖。
 *
 * @param themeMode 明暗模式（跟随系统 / 深色 / 浅色）。
 * @param uiStyle 界面风格：ChatGPT（默认）或 Miuix（HyperOS）。
 */
@Composable
fun AiGatewayTheme(
    themeMode: ThemeMode = ThemeMode.System,
    uiStyle: UiStyle = UiStyle.ChatGPT,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    when (uiStyle) {
        UiStyle.Miuix -> MiuixThemeContent(dark, content)
        UiStyle.ChatGPT -> ChatGptThemeContent(dark, content)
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
    val typography = remember { chatgptTypography() }
    CompositionLocalProvider(
        LocalAppColors provides chatgptAppColors,
        LocalUiStyle provides UiStyle.ChatGPT,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = ChatGptShapes,
            typography = typography,
            content = content,
        )
    }
}

/**
 * 全局字号阶梯：**全站只允许这四级**（外加一层不计入阶梯的元信息小字）。
 *
 * 设计稿按 750 宽的 rpx 出图（L1 28 / L2 26 / L3 24 / L4 20），折算到 Android 的 sp
 * 并针对「字太小看着累」再上调一档后，落成 24 / 20 / 18 / 16 四档：
 *
 * | 级别 | 用途 | 字号 | 字重 |
 * | L1 | 导航栏标题、弹层主标题 | 24sp | Black |
 * | L2 | 卡片主标题、分区 Header、空状态大标题 | 20sp | Black |
 * | L3 | 列表行名称、单行标题、表单 / OCR 区块标题 | 18sp | Black |
 * | L4 | 正文、字段值、操作按钮、输入、弹层正文 | 16sp | Bold / 500–600 |
 *
 * [Meta] 14 / [Caption] 13 / [Label] 12 / [Micro] 11 是元信息档位（时间戳、角标、单位、
 * 图表轴标签），**不计入四级阶梯**，也不允许再往正文上套。
 *
 * 页面与组件一律引用这里的 token，源码里不再出现裸 `fontSize = xx.sp`。
 */
object AppType {
    /** L1 导航栏标题、弹层主标题 */
    val L1 = 24.sp

    /** L2 卡片主标题、页面分区 Header、空状态大标题 */
    val L2 = 20.sp

    /** L3 列表行名称、单行标题、表单 / OCR 区块标题 */
    val L3 = 18.sp

    /** L4 正文、字段值、操作按钮、表单输入、弹层正文 */
    val L4 = 16.sp

    /** 元信息档位：时间戳、角标、ID 尾注。不计入四级阶梯。 */
    val Meta = 14.sp
    val Micro = 11.sp
    val Label = 12.sp
    val Caption = 13.sp

    // 历史别名，全部收敛到四级阶梯，保证老调用点不改名也落在阶梯上
    val Display = L1
    val Title = L2
    val Heading = L3
    val Body = L4
    val Sub = Meta
}

/**
 * 玻璃风格的排版尺度：整体比 Material3 默认大一档，且严格落在 [AppType] 的四级阶梯上。
 *
 * 默认的 bodySmall=12sp / labelSmall=11sp 在 6.7 寸屏上读「网页登录导入，走 SOLO 免费通道」
 * 这类说明明显吃力——正文 12sp 是 iOS 的 footnote 尺寸，不适合当列表副标题。
 * 行高统一按字号 ×1.35～1.4 取整，字号变大但行数不变，页面反而更松、更好扫读。
 */
private fun chatgptTypography(): Typography {
    val base = Typography()
    // 必须显式指定无衬线族：设备换了主题字体后，sans-serif 别名可能被系统映射到宋体，
    // 中文整页变衬线，数字还会走成旧式（高低错落）——截图里那种「半个页面的字都不一样高」
    // 就是这么来的。这里把全站文字钉死在系统无衬线族上，数字用等宽数位（tnum）。
    val sans = FontFamily.SansSerif
    val numFeature = "tnum"
    fun sansStyle(
        style: androidx.compose.ui.text.TextStyle,
        size: androidx.compose.ui.unit.TextUnit,
        line: androidx.compose.ui.unit.TextUnit,
        weight: FontWeight = FontWeight.Normal,
        numeric: Boolean = false,
    ) = style.copy(
        fontFamily = sans,
        fontSize = size,
        lineHeight = line,
        fontWeight = weight,
        fontFeatureSettings = if (numeric) numFeature else style.fontFeatureSettings,
    )
    return Typography(
        displayLarge = sansStyle(base.displayLarge, AppType.L1, 32.sp, FontWeight.Black, numeric = true),
        displayMedium = sansStyle(base.displayMedium, AppType.L1, 32.sp, FontWeight.Black, numeric = true),
        displaySmall = sansStyle(base.displaySmall, AppType.L1, 31.sp, FontWeight.Black, numeric = true),
        headlineLarge = sansStyle(base.headlineLarge, AppType.L2, 27.sp, FontWeight.Black),
        headlineMedium = sansStyle(base.headlineMedium, AppType.L2, 26.sp, FontWeight.Black),
        headlineSmall = sansStyle(base.headlineSmall, AppType.L2, 26.sp, FontWeight.Black),
        titleLarge = sansStyle(base.titleLarge, AppType.L2, 26.sp, FontWeight.Black),
        titleMedium = sansStyle(base.titleMedium, AppType.L3, 24.sp, FontWeight.Black),
        titleSmall = sansStyle(base.titleSmall, AppType.L3, 23.sp, FontWeight.Black),
        bodyLarge = sansStyle(base.bodyLarge, AppType.L4, 24.sp, FontWeight.Medium),
        bodyMedium = sansStyle(base.bodyMedium, AppType.L4, 23.sp, FontWeight.Medium),
        bodySmall = sansStyle(base.bodySmall, AppType.Meta, 20.sp),
        labelLarge = sansStyle(base.labelLarge, AppType.L4, 22.sp, FontWeight.SemiBold),
        labelMedium = sansStyle(base.labelMedium, AppType.Caption, 18.sp),
        labelSmall = sansStyle(base.labelSmall, AppType.Label, 17.sp),
    )
}