package com.bilimuse.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.bilimuse.app.R
import com.bilimuse.app.player.PlayerProgressState
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.absoluteValue

/**
 * 带按下回弹的图标键：用于顶栏、播放页走带和弹层关闭键。
 */
@Composable
fun MotionIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = BiliText,
    haptic: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(RoundedCornerShape(BiliRadius.Sm))
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    if (haptic) haptics.tick()
                    onClick()
                },
            )
            .pressScale(interactionSource, pressedScale = 0.92f)
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint) {
            content()
        }
    }
}

fun formatTime(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, secs)
    } else {
        "%d:%02d".format(minutes, secs)
    }
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1024 -> "%.2f GB".format(mb / 1024)
        mb >= 1 -> "%.1f MB".format(mb)
        else -> "%.0f KB".format(kb)
    }
}

fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "0 KB/s"
    val mb = bytesPerSecond / 1024.0 / 1024.0
    return if (mb >= 1) "%.1f MB/s".format(mb) else "%.0f KB/s".format(mb * 1024)
}

fun formatSeconds(seconds: Int): String = formatTime(seconds * 1000L)

fun shortHost(host: String): String = when {
    host.isBlank() -> "节点"
    host.contains("demo.bilimuse") -> "本地演示节点"
    else -> host
        .removeSuffix(".bilivideo.com")
        .removeSuffix(".akamaized.net")
        .removePrefix("upos-sz-")
        .removePrefix("upos-hz-")
}

@Composable
fun CoverArt(
    cover: String,
    size: Dp,
    corner: Dp = BiliRadius.Sm,
    elevation: Dp = BiliElevation.Card,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(corner)
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = BiliPink,
        shadowElevation = elevation,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, BiliLine),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "♪",
                color = BiliOnPink,
                fontSize = (size.value * 0.36f).sp,
                fontWeight = FontWeight.Bold,
            )
            if (cover.isNotBlank()) {
                AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
fun PlayingBars(
    active: Boolean,
    color: Color = BiliPinkStrong,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val animate = motion.enabled && active
    val animatedLevels: List<State<Float>>? = if (animate) {
        val transition = rememberInfiniteTransition(label = "playing-bars")
        val first = transition.animateFloat(
            initialValue = 0.22f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                tween(460, easing = FastOutSlowInEasing),
                RepeatMode.Reverse,
            ),
            label = "bar1",
        )
        val second = transition.animateFloat(
            initialValue = 0.95f,
            targetValue = 0.26f,
            animationSpec = infiniteRepeatable(
                tween(620, easing = FastOutSlowInEasing),
                RepeatMode.Reverse,
            ),
            label = "bar2",
        )
        val third = transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 0.92f,
            animationSpec = infiniteRepeatable(
                tween(360, easing = FastOutSlowInEasing),
                RepeatMode.Reverse,
            ),
            label = "bar3",
        )
        listOf(first, second, third)
    } else {
        null
    }
    // 系统关闭动画时仍然保留「正在播放」的静态标识。
    val staticLevels = if (active) listOf(0.92f, 0.62f, 0.8f) else listOf(0.32f, 0.22f, 0.28f)
    Canvas(modifier.size(18.dp, 16.dp)) {
        val barWidth = size.width / 5f
        val gap = barWidth / 2f
        for (index in 0..2) {
            val level = animatedLevels?.get(index)?.value ?: staticLevels[index]
            val barHeight = (size.height * level).coerceAtLeast(2f)
            drawRect(
                color = color,
                topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
                size = Size(barWidth, barHeight),
            )
        }
    }
}

@Composable
fun InfoChip(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = BiliPanel2,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, BiliLine),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun SettingSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val rowAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (enabled) 1f else 0.48f,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "setting-switch-alpha",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliRadius.Md))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interactionSource,
                indication = null,
                onValueChange = {
                    haptics.tick()
                    onCheckedChange(it)
                },
            )
            .pressScale(interactionSource, pressedScale = 0.99f)
            .graphicsLayer { alpha = rowAlpha }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
        }
        Spacer(Modifier.size(12.dp))
        FlatSwitch(checked = checked)
    }
}

/** 触感扁平开关：胶囊轨道 + 圆形带微投影滑块，只动滑块位移与颜色。 */
@Composable
private fun FlatSwitch(checked: Boolean) {
    val motion = LocalMotion.current
    val thumbOffset by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = motion.tween(MotionTokens.Fast, easing = MotionEase.OutQuart),
        label = "flat-switch",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) BiliPink else BiliTrack,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "flat-switch-track",
    )
    val thumbColor by animateColorAsState(
        targetValue = Color.White,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "flat-switch-thumb",
    )
    Box(
        Modifier
            .size(42.dp, 24.dp)
            .clip(CircleShape)
            .background(trackColor)
            .padding(3.dp),
    ) {
        Surface(
            modifier = Modifier
                .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                .size(18.dp),
            shape = CircleShape,
            color = thumbColor,
            shadowElevation = 2.dp,
            tonalElevation = 0.dp,
        ) {}
    }
}

@Composable
fun ProgressLine(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = BiliPinkStrong,
    track: Color = BiliTrack,
    resetKey: Any? = Unit,
) {
    val motion = LocalMotion.current
    val target = progress.coerceIn(0f, 1f)
    // resetKey 变化（换歌）时直接对齐新进度，避免旧进度条倒着退回去。
    val value = remember(resetKey) { Animatable(target) }
    LaunchedEffect(target, resetKey, motion.enabled) {
        if (motion.enabled) {
            // 进度回传是 500ms 一跳，用同长的线性补间把跳跃磨平；暂停 / 拖动时也不会过冲。
            value.animateTo(target, motion.tween(560, easing = LinearEasing))
        } else {
            value.snapTo(target)
        }
    }
    Canvas(modifier.height(3.dp)) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = track, size = size, cornerRadius = radius)
        val fraction = value.value.coerceIn(0f, 1f)
        if (fraction > 0f) {
            drawRoundRect(
                color = color,
                size = Size(size.width * fraction, size.height),
                cornerRadius = radius,
            )
        }
    }
}

@Composable
private fun MiniProgressLine(
    progressFlow: StateFlow<PlayerProgressState>,
    resetKey: String,
) {
    val progressState by progressFlow.collectAsStateWithLifecycle()
    val progress = if (progressState.durationMs > 0L) {
        progressState.positionMs.toFloat() / progressState.durationMs
    } else {
        0f
    }
    ProgressLine(progress, Modifier.fillMaxWidth(), color = BiliPinkStrong, resetKey = resetKey)
}

@Composable
fun MiniPlayer(
    state: PlayerUiState,
    progressFlow: StateFlow<PlayerProgressState>,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit = {},
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val dragX = remember { Animatable(0f) }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("mini-player"),
        color = BiliPanel,
        shadowElevation = BiliElevation.Bar,
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(BiliLine))
            MiniProgressLine(progressFlow = progressFlow, resetKey = state.bvid)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        val horizontalThreshold = with(density) { 56.dp.toPx() }
                        val verticalThreshold = with(density) { 36.dp.toPx() }
                        val maxDrag = with(density) { 44.dp.toPx() }
                        var totalX = 0f
                        var totalY = 0f
                        detectDragGestures(
                            onDragStart = {
                                totalX = 0f
                                totalY = 0f
                            },
                            onDragCancel = {
                                scope.launch {
                                    dragX.animateTo(0f, motion.spring(dampingRatio = 0.8f, stiffness = 500f))
                                }
                            },
                            onDragEnd = {
                                val dx = totalX
                                val dy = totalY
                                scope.launch {
                                    dragX.animateTo(0f, motion.spring(dampingRatio = 0.8f, stiffness = 500f))
                                }
                                if (abs(dy) > abs(dx) && dy < -verticalThreshold) {
                                    haptics.tick()
                                    onOpen()
                                } else if (abs(dx) > abs(dy) && abs(dx) > horizontalThreshold) {
                                    haptics.tick()
                                    if (dx < 0) onNext() else onPrevious()
                                }
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            totalX += dragAmount.x
                            totalY += dragAmount.y
                            if (abs(totalX) > abs(totalY)) {
                                val clamped = (totalX * 0.45f).coerceIn(-maxDrag, maxDrag)
                                scope.launch { dragX.snapTo(clamped) }
                            }
                        }
                    }
                    .clickable(
                        interactionSource = interactionSource,
                        indication = LocalIndication.current,
                        onClick = {
                            haptics.tick()
                            onOpen()
                        },
                    )
                    .pressScale(interactionSource, pressedScale = 0.992f)
                    .graphicsLayer { translationX = dragX.value }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedContent(
                    targetState = state.cover,
                    transitionSpec = {
                        fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                            fadeOut(motion.tween(MotionTokens.Fast)),
                        )
                    },
                    label = "mini-cover",
                ) { cover ->
                    CoverArt(cover, 44.dp, BiliRadius.Sm)
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                ) {
                    AnimatedContent(
                        targetState = state.title,
                        transitionSpec = {
                            (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                                slideInVertically(
                                    initialOffsetY = { it / 4 },
                                    animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                                )).togetherWith(
                                fadeOut(motion.tween(MotionTokens.Fast)),
                            )
                        },
                        label = "mini-title",
                    ) { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    val subtitle = when {
                        state.isBuffering -> "缓冲中…"
                        state.upper.isBlank() -> "BiliMuse"
                        else -> state.upper
                    }
                    AnimatedContent(
                        targetState = subtitle,
                        transitionSpec = {
                            fadeIn(motion.tween(220)).togetherWith(fadeOut(motion.tween(140)))
                        },
                        label = "mini-subtitle",
                    ) { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                MiniTransportButton(
                    onClick = {
                        haptics.tick()
                        onTogglePlay()
                    },
                    contentDescription = if (state.isPlaying) "暂停" else "播放",
                ) {
                    AnimatedContent(
                        targetState = state.isPlaying,
                        transitionSpec = {
                            fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                                fadeOut(motion.tween(MotionTokens.Fast)),
                            )
                        },
                        label = "mini-play-icon",
                    ) { playing ->
                        Icon(
                            painter = painterResource(
                                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                            ),
                            contentDescription = null,
                            tint = BiliText,
                        )
                    }
                }
                MiniTransportButton(
                    onClick = {
                        haptics.tick()
                        onNext()
                    },
                    contentDescription = "下一首",
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_skip_next),
                        contentDescription = null,
                        tint = BiliText,
                    )
                }
            }
        }
    }
}

/** 迷你播放条上的圆形图标键：按下收紧，松开回弹。 */
@Composable
private fun MiniTransportButton(
    onClick: () -> Unit,
    contentDescription: String,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(BiliRadius.Sm),
        color = Color.Transparent,
        contentColor = BiliText,
        interactionSource = interactionSource,
        modifier = Modifier
            .size(42.dp)
            .pressScale(interactionSource, pressedScale = 0.92f)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                content()
            }
        }
    }
}

@Composable
fun SkeletonRow() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .skeleton(RoundedCornerShape(BiliRadius.Xs)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Box(
                Modifier
                    .fillMaxWidth(0.75f)
                    .height(12.dp)
                    .skeleton(RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier
                    .fillMaxWidth(0.4f)
                    .height(10.dp)
                    .skeleton(RoundedCornerShape(4.dp)),
            )
        }
    }
}

@Composable
fun BrandLogo(size: Dp = 40.dp) {
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(BiliRadius.Sm),
        color = BiliPink,
        shadowElevation = BiliElevation.Card,
        tonalElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "♪",
                color = BiliOnPink,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.5f).sp,
            )
        }
    }
}

/** 把负数也安全地转成进度（避免 UI 层崩溃）。 */
fun ratio(value: Long, total: Long): Float =
    if (total <= 0L) 0f else (value.toFloat() / total).coerceIn(0f, 1f).absoluteValue
