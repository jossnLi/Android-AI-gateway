package dev.aigw.app.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

/** 明暗模式：跟随系统 / 强制深色 / 强制浅色。 */
enum class ThemeMode { Light, Dark, System }

/**
 * 界面风格：固定使用小米 HyperOS（Miuix 组件库）风格。
 */
enum class UiStyle { Miuix }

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

/** 默认强调色（Miuix 蓝）。 */
val defaultAppColors = miuixAppColors

/** 当前生效的外观色；由 [AiGatewayTheme] 提供，UI 里用 `LocalAppColors.current` 读取。 */
val LocalAppColors = staticCompositionLocalOf { miuixAppColors }

/** 当前界面风格；由 [AiGatewayTheme] 提供，公共组件用它决定渲染成哪套样式。 */
val LocalUiStyle = staticCompositionLocalOf { UiStyle.Miuix }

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
