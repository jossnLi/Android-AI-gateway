package dev.aigw.app.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

/** 明暗模式：跟随系统 / 强制深色 / 强制浅色。 */
enum class ThemeMode { Light, Dark, System }

/**
 * 界面风格。
 *
 * [Miuix] 换成小米 HyperOS（Miuix 组件库）的观感；
 * [ChatGPT] 是 ChatGPT 风格：白底/近黑底、灰面板、黑字、绿色仅作强调，按钮全部为胶囊（默认）。
 * 两套风格共用同一批页面与公共组件，差异集中在主题令牌与 [dev.aigw.app.ui.Components] 里的分流上。
 */
enum class UiStyle { Miuix, ChatGPT }

/**
 * 语义强调色。
 *
 * 只包含强调色的两端（常规 / 加深），其余语义色（绿/红/灰等）不随用户改变，
 * 避免自定义配色把错误态、成功态也染成强调色而失去语义。
 */
data class AppColors(
    val accentStart: Color,
    val accentEnd: Color,
) {
    /** 强调文字：加深一档，在浅色底上比亮色更清晰。 */
    val accentText: Color get() = accentEnd

    /**
     * 供应商区分色：首位跟随强调色，其余为固定高区分度色。
     *
     * 供需要「按供应商着色」的地方使用（可用账号占比条、图例等）；
     * 按索引取用，故顺序即是稳定性的一部分，不要随手插色。
     */
    val providerPalette: List<Color> get() = listOf(
        accentStart,       // 首位供应商跟随强调色
        Color(0xFF3B82F6), // 蓝
        Color(0xFF10B981), // 绿
        Color(0xFF8B5CF6), // 紫
        Color(0xFFF59E0B), // 橙
        Color(0xFFEC4899), // 粉
        Color(0xFF06B6D4), // 青
    )
}

/** HyperOS 蓝：Miuix 风格的强调色（与组件库默认 primary 同值）。 */
val MiuixBlue = Color(0xFF3482FF)

/** Miuix 风格的强调色。 */
val miuixAppColors = AppColors(MiuixBlue, MiuixBlue)

/** ChatGPT 品牌绿：松绿，浅底上比亮绿更稳，也只用作强调。 */
val ChatGPTGreen = Color(0xFF2E5C4A)

/** ChatGPT 风格的深绿，对应强调文字。 */
val ChatGPTGreenDark = Color(0xFF1F4437)

/** ChatGPT 风格的强调色。 */
val chatgptAppColors = AppColors(ChatGPTGreen, ChatGPTGreenDark)

/** 默认强调色（ChatGPT 绿）。 */
val defaultAppColors = chatgptAppColors

/** 当前生效的外观色；由 [AiGatewayTheme] 提供，UI 里用 `LocalAppColors.current` 读取。 */
val LocalAppColors = staticCompositionLocalOf { chatgptAppColors }

/** 当前界面风格；由 [AiGatewayTheme] 提供，公共组件用它决定渲染成哪套样式。 */
val LocalUiStyle = staticCompositionLocalOf { UiStyle.ChatGPT }

/**
 * 解析 `#RRGGBB` 或 `RRGGBB`（大小写不敏感）为不透明颜色；非法输入返回 null。
 */
fun parseHexColor(input: String): Color? {
    val raw = input.trim().removePrefix("#")
    if (raw.length != 6) return null
    val value = raw.toLongOrNull(16) ?: return null
    return Color(0xFF000000L or value)
}

/** 输出 `#RRGGBB`（大写）。 */
fun formatHex(color: Color): String =
    String.format(Locale.US, "#%06X", color.toArgb() and 0xFFFFFF)
