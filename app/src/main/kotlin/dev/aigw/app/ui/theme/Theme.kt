package dev.aigw.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

// 语义色 Token（与界面风格无关；风格强调色见 Appearance.kt 的 LocalAppColors）
val HairlineBorder = Color(0xFFEAEAEA)

/** 告警琥珀：客户端中断的调用记录与日志 WARN 级别共用（非错误态，区别于 error 红）。 */
val WarningAmber = Color(0xFFC97F0A)

/** 近黑深色（与浅色 scheme 的 onSurface 同值）：趋势图「输出」序列的线条/图例等需压深的深色前景。 */
val DeepInk = Color(0xFF0D0D0D)

/**
 * 应用主题：使用 Miuix（HyperOS）风格。
 *
 * @param themeMode 明暗模式（跟随系统 / 深色 / 浅色）。
 * @param uiStyle 界面风格：固定为 Miuix（HyperOS）。
 */
@Composable
fun AiGatewayTheme(
    themeMode: ThemeMode = ThemeMode.System,
    uiStyle: UiStyle = UiStyle.Miuix,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    MiuixThemeContent(dark, content)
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