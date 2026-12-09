package dev.aigw.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * 液态玻璃材质（iOS 26 那一套）的公共实现。
 *
 * 放在这里而不是首页文件里，是因为它要跨页复用：首页卡片、列表页卡片、页头背景
 * 必须用同一份填充/描边/柔影参数，否则页面之间会出现「透明度和阴影不一致」的裂缝。
 *
 * 注意：Compose 的 blur 只能糊自身内容，糊不了背后的东西，所以这里**不做背景模糊**，
 * 而是用「柔光渐变底 + 高透白卡 + 一像素白边 + 大扩散淡影」逼近玻璃观感。
 */

/** 玻璃填充：太白会失去通透，太透会看不清文字，0.74 是两者之间的位置。 */
val GlassFill: Color = Color.White

/** 卡片内部嵌套块（地址行、标签底）用更透的一档，避免和卡片本体糊成一块。 */
val GlassFillSoft: Color = Color(0xFFF4F4F1)

/** 玻璃边缘那道亮线：真机上玻璃感有七成来自它。 */
val GlassStroke: Color = Color(0xFFEBEBE6)

/**
 * 根容器已经铺好柔光底（见 MainActivity）。
 *
 * 页面不能再自己铺一层：两层渐变的画布尺寸不同，蜜桃/雾紫光斑的位置会错开，
 * 在内容区下边缘（底栏上方）露出一道清晰的分界——实机截图里就是「底栏那一块和页面不是一个底色」。
 */
val LocalRootAurora = staticCompositionLocalOf { false }

private val GlassShadowAmbient = Color(0x0A1A1A14)
private val GlassShadowSpot = Color(0x0F1A1A14)

/** 玻璃卡片：柔影 → 圆角 → 半透明白 → 一像素高光边。顺序不能换，换了边会被裁掉。 */
fun Modifier.glassCard(shape: Shape, elevation: Int = 6): Modifier = this
    // 通体纯白 + 一条发丝边，几乎不投影：靠边界和留白分层，不靠阴影堆体积。
    .clip(shape)
    .background(GlassFill)
    .border(1.dp, GlassStroke, shape)

/** 玻璃面板但不带柔影：用在贴边容器（页头、分组底）上，避免投影糊到邻居。 */
fun Modifier.glassPanel(shape: Shape): Modifier = this
    .clip(shape)
    .background(GlassFill)
    .border(1.dp, GlassStroke, shape)

/**
 * 页面底色：近乎纯白的一层中性底。
 *
 * 之前是「蜜桃 + 雾紫 + 薄荷」三团柔光，本意是给玻璃卡提供透上来的色层，
 * 实机上却把整页压成一块发灰的米色——白卡浮在上面像蒙了层雾，绿色强调也被染脏。
 * 现在只保留顶部极淡的一层冷白渐变，卡片是纯白 + 发丝边，靠留白和分割线分层。
 */
fun Modifier.auroraBackdrop(): Modifier = drawBehind {
    drawRect(
        Brush.verticalGradient(
            colors = listOf(Color(0xFFFCFCFB), Color(0xFFF5F5F2)),
        ),
    )
}