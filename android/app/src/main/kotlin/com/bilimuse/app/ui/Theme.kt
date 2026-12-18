package com.bilimuse.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 四套主题与 Web 的 sky / ink / paper / cream 完全同名、同值；sky（淡蓝）是默认主题。 */
enum class AppTheme(val key: String, val label: String) {
    SKY("sky", "淡蓝"),
    INK("ink", "深色 · 墨"),
    PAPER("paper", "浅色 · 纸"),
    CREAM("cream", "暖调 · 米");

    val isLight: Boolean get() = this != INK

    companion object {
        fun fromKey(key: String?): AppTheme = entries.firstOrNull { it.key == key } ?: SKY
    }
}

@Immutable
data class BiliPalette(
    val bg: Color,
    val panel: Color,
    val panel2: Color,
    val surfaceRecessed: Color,
    val line: Color,
    val lineSoft: Color,
    val lineStrong: Color,
    val text: Color,
    val text2: Color,
    val muted: Color,
    val faint: Color,
    val pink: Color,
    val pinkStrong: Color,
    val pinkText: Color,
    val onPink: Color,
    val danger: Color,
    val track: Color,
    val selected: Color,
    val isLight: Boolean,
)

private val SkyPalette = BiliPalette(
    bg = Color(0xFFE6F1FB),
    panel = Color(0xFFF8FBFF),
    panel2 = Color(0xFFFFFFFF),
    surfaceRecessed = Color(0xFFD9E9F8),
    line = Color(0xFFC6DAEE),
    lineSoft = Color(0xFFD7E6F5),
    lineStrong = Color(0xFF6C8198),
    text = Color(0xFF0F1B2D),
    text2 = Color(0xFF34465C),
    muted = Color(0xFF4F6379),
    faint = Color(0xFF7B8EA4),
    pink = Color(0xFFFB7299),
    pinkStrong = Color(0xFFD63669),
    pinkText = Color(0xFFB4235A),
    onPink = Color(0xFF1A0A10),
    danger = Color(0xFFC62828),
    track = Color(0xFFC6DAEE),
    selected = Color(0xFFFFFFFF),
    isLight = true,
)

private val InkPalette = BiliPalette(
    bg = Color(0xFF111216),
    panel = Color(0xFF181A20),
    panel2 = Color(0xFF20222A),
    surfaceRecessed = Color(0xFF14151A),
    line = Color(0xFF2A2C36),
    lineSoft = Color(0xFF21232B),
    lineStrong = Color(0xFF656878),
    text = Color(0xFFF5F5F7),
    text2 = Color(0xFFC2C3CC),
    muted = Color(0xFF8E909C),
    faint = Color(0xFF676976),
    pink = Color(0xFFFB7299),
    pinkStrong = Color(0xFFFB7299),
    pinkText = Color(0xFFFB7299),
    onPink = Color(0xFF1A0A10),
    danger = Color(0xFFFF6B6B),
    track = Color(0xFF343742),
    selected = Color(0xFF23252F),
    isLight = false,
)

private val PaperPalette = BiliPalette(
    bg = Color(0xFFF6F7F9),
    panel = Color(0xFFFFFFFF),
    panel2 = Color(0xFFFFFFFF),
    surfaceRecessed = Color(0xFFEFF0F4),
    line = Color(0xFFE2E4EC),
    lineSoft = Color(0xFFECEEF3),
    lineStrong = Color(0xFF8A8D9C),
    text = Color(0xFF16171C),
    text2 = Color(0xFF454752),
    muted = Color(0xFF636574),
    faint = Color(0xFF878998),
    pink = Color(0xFFFB7299),
    pinkStrong = Color(0xFFD63669),
    pinkText = Color(0xFFB4235A),
    onPink = Color(0xFF1A0A10),
    danger = Color(0xFFC62828),
    track = Color(0xFFE2E4EC),
    selected = Color(0xFFFFFFFF),
    isLight = true,
)

private val CreamPalette = BiliPalette(
    bg = Color(0xFFF2EBDF),
    panel = Color(0xFFFAF6EE),
    panel2 = Color(0xFFFFFDF8),
    surfaceRecessed = Color(0xFFE8DECD),
    line = Color(0xFFDDD1BE),
    lineSoft = Color(0xFFE7DEC9),
    lineStrong = Color(0xFF8A7F6D),
    text = Color(0xFF1C1A17),
    text2 = Color(0xFF524B40),
    muted = Color(0xFF696051),
    faint = Color(0xFF8A7F6D),
    pink = Color(0xFFFB7299),
    pinkStrong = Color(0xFFD63669),
    pinkText = Color(0xFFB4235A),
    onPink = Color(0xFF1A0A10),
    danger = Color(0xFFB3261E),
    track = Color(0xFFE0D5C3),
    selected = Color(0xFFFFFDF8),
    isLight = true,
)

object BiliRadius {
    val Xs = 6.dp
    val Sm = 8.dp
    val Md = 10.dp
    val Lg = 14.dp
    val Dialog = 16.dp
    val Sheet = 18.dp
}

object BiliElevation {
    val Card = 2.dp
    val Bar = 6.dp
    val Sheet = 8.dp
    val Dialog = 10.dp
    val Hero = 12.dp
    val Fab = 6.dp
}

val LocalBiliPalette = compositionLocalOf { InkPalette }

private fun paletteFor(theme: AppTheme): BiliPalette = when (theme) {
    AppTheme.SKY -> SkyPalette
    AppTheme.INK -> InkPalette
    AppTheme.PAPER -> PaperPalette
    AppTheme.CREAM -> CreamPalette
}

/* 主题色统一通过 CompositionLocal 读取；在非 composable 的 draw lambda 里
   需要先提升成局部 val，避免在绘制阶段读取组合局部。 */
val BiliBg: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.bg
val BiliPanel: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.panel
val BiliPanel2: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.panel2
val BiliSurfaceRecessed: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.surfaceRecessed
val BiliLine: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.line
val BiliLineSoft: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.lineSoft
val BiliLineStrong: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.lineStrong
val BiliText: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.text
val BiliText2: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.text2
val BiliMuted: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.muted
val BiliFaint: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.faint
val BiliPink: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.pink
val BiliPinkStrong: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.pinkStrong
val BiliPinkText: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.pinkText
val BiliOnPink: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.onPink
val BiliDanger: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.danger
val BiliTrack: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.track
val BiliSelected: Color
    @Composable @ReadOnlyComposable get() = LocalBiliPalette.current.selected

private fun schemeFor(palette: BiliPalette) = if (palette.isLight) {
    lightColorScheme(
        primary = palette.pink,
        onPrimary = palette.onPink,
        primaryContainer = palette.selected,
        onPrimaryContainer = palette.pinkText,
        secondary = palette.pinkText,
        onSecondary = palette.bg,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.panel,
        onSurface = palette.text,
        surfaceVariant = palette.panel2,
        onSurfaceVariant = palette.muted,
        outline = palette.line,
        outlineVariant = palette.lineSoft,
        error = palette.danger,
        surfaceTint = Color.Transparent,
    )
} else {
    darkColorScheme(
        primary = palette.pink,
        onPrimary = palette.onPink,
        primaryContainer = palette.selected,
        onPrimaryContainer = palette.pinkText,
        secondary = palette.pink,
        onSecondary = palette.onPink,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.panel,
        onSurface = palette.text,
        surfaceVariant = palette.panel2,
        onSurfaceVariant = palette.muted,
        outline = palette.line,
        outlineVariant = palette.lineSoft,
        error = palette.danger,
        surfaceTint = Color.Transparent,
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(BiliRadius.Xs),
    small = RoundedCornerShape(BiliRadius.Sm),
    medium = RoundedCornerShape(BiliRadius.Md),
    large = RoundedCornerShape(BiliRadius.Lg),
    extraLarge = RoundedCornerShape(BiliRadius.Sheet),
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
)

@Composable
fun BiliMuseTheme(
    theme: AppTheme = AppTheme.SKY,
    content: @Composable () -> Unit,
) {
    val target = paletteFor(theme)
    val motion = LocalMotion.current
    val spec = motion.tween<Color>(MotionTokens.Base, easing = MotionEase.OutQuart)
    val bg by animateColorAsState(target.bg, spec, label = "theme-bg")
    val panel by animateColorAsState(target.panel, spec, label = "theme-panel")
    val panel2 by animateColorAsState(target.panel2, spec, label = "theme-panel2")
    val surfaceRecessed by animateColorAsState(target.surfaceRecessed, spec, label = "theme-recessed")
    val line by animateColorAsState(target.line, spec, label = "theme-line")
    val lineSoft by animateColorAsState(target.lineSoft, spec, label = "theme-line-soft")
    val lineStrong by animateColorAsState(target.lineStrong, spec, label = "theme-line-strong")
    val text by animateColorAsState(target.text, spec, label = "theme-text")
    val text2 by animateColorAsState(target.text2, spec, label = "theme-text2")
    val muted by animateColorAsState(target.muted, spec, label = "theme-muted")
    val faint by animateColorAsState(target.faint, spec, label = "theme-faint")
    val pink by animateColorAsState(target.pink, spec, label = "theme-pink")
    val pinkStrong by animateColorAsState(target.pinkStrong, spec, label = "theme-pink-strong")
    val pinkText by animateColorAsState(target.pinkText, spec, label = "theme-pink-text")
    val onPink by animateColorAsState(target.onPink, spec, label = "theme-on-pink")
    val danger by animateColorAsState(target.danger, spec, label = "theme-danger")
    val track by animateColorAsState(target.track, spec, label = "theme-track")
    val selected by animateColorAsState(target.selected, spec, label = "theme-selected")

    val palette = BiliPalette(
        bg = bg,
        panel = panel,
        panel2 = panel2,
        surfaceRecessed = surfaceRecessed,
        line = line,
        lineSoft = lineSoft,
        lineStrong = lineStrong,
        text = text,
        text2 = text2,
        muted = muted,
        faint = faint,
        pink = pink,
        pinkStrong = pinkStrong,
        pinkText = pinkText,
        onPink = onPink,
        danger = danger,
        track = track,
        selected = selected,
        isLight = target.isLight,
    )
    MaterialTheme(
        colorScheme = schemeFor(palette),
        typography = AppTypography,
        shapes = AppShapes,
    ) {
        // 根容器是自绘 Box：显式给所有 Text 一个默认前景色，
        // 否则 Material3 的 LocalContentColor 默认是黑色，深色界面上看不清。
        CompositionLocalProvider(
            LocalBiliPalette provides palette,
            LocalContentColor provides palette.text,
            content = content,
        )
    }
}

@Composable
fun AppBackground(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(BiliBg)) {
        content()
    }
}
