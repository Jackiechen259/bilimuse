package com.bilimuse.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.bilimuse.app.R
import com.bilimuse.app.ShufflePoolState
import com.bilimuse.app.player.PlayerProgressState
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekSection(
    state: PlayerUiState,
    progressFlow: StateFlow<PlayerProgressState>,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val accent = BiliPinkStrong
    val trackColor = BiliTrack
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = progress.durationMs.coerceAtLeast(state.durationMs).coerceAtLeast(0L)
    val fraction = if (duration > 0L) {
        (progress.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    } else {
        0f
    }
    // 500ms 一跳的进度用 600ms 线性补间磨平；拖动时直接跟随手指，不补间。
    // 换歌时重建 Animatable，进度直接落到新曲目的位置，而不是从上一首倒着扫回去。
    val smoothed = remember(state.bvid) { Animatable(if (duration > 0L) fraction else 0f) }
    LaunchedEffect(fraction, state.bvid, motion.enabled) {
        if (motion.enabled) {
            smoothed.animateTo(fraction, motion.tween(600, easing = LinearEasing))
        } else {
            smoothed.snapTo(fraction)
        }
    }
    val shown = if (dragging) dragValue else smoothed.value
    val positionMs = if (dragging) (dragValue * duration).toLong() else progress.positionMs
    val positionColor by animateColorAsState(
        targetValue = if (dragging) accent else BiliMuted,
        animationSpec = motion.tween(160),
        label = "seek-position-color",
    )
    val dragScale by animateFloatAsState(
        targetValue = if (dragging) 1.08f else 1f,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "seek-drag-scale",
    )

    Column(modifier.fillMaxWidth()) {
        Slider(
            value = shown,
            // 自定义 thumb 比 Material 默认的大；给两端留一点内边距，
            // 拖到 0% / 100% 时圆点不会被 Slider 裁掉。
            modifier = Modifier.padding(horizontal = 9.dp),
            onValueChange = {
                if (!dragging) haptics.tick()
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                haptics.tick()
                dragging = false
                if (duration > 0L) onSeek((dragValue * duration).toLong())
            },
            enabled = duration > 0L,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = BiliTrack,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            thumb = {
                Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier
                            .size(12.dp)
                            .graphicsLayer {
                                scaleX = dragScale
                                scaleY = dragScale
                            },
                        shape = CircleShape,
                        color = accent,
                        shadowElevation = 2.dp,
                        tonalElevation = 0.dp,
                        border = BorderStroke(2.dp, BiliPanel2),
                    ) {}
                }
            },
            // 自绘轨道：隐藏 Material3 默认的末端停止点；活动轨道一直铺到圆点下面，
            // 自定义 thumb 变大时也不会出现「轨道断一截」的缝隙。
            track = { sliderState ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                    ) {
                        val radius = CornerRadius(size.height / 2f, size.height / 2f)
                        drawRoundRect(
                            color = trackColor,
                            size = size,
                            cornerRadius = radius,
                        )
                        val active = size.width * sliderState.value.coerceIn(0f, 1f)
                        if (active > 0.5f) {
                            drawRoundRect(
                                color = accent,
                                size = Size(active, size.height),
                                cornerRadius = radius,
                            )
                        }
                    }
                }
            },
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatTime(positionMs),
                style = MaterialTheme.typography.bodySmall,
                color = positionColor,
                modifier = Modifier.graphicsLayer {
                    scaleX = dragScale
                    scaleY = dragScale
                },
            )
            Text(
                text = if (state.isBuffering) "缓冲中…" else formatTime(duration),
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
        }
    }
}

@Composable
internal fun Controls(
    state: PlayerUiState,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onRepeatMode: (Int) -> Unit,
    onShuffle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val accent = BiliPink
    val shuffleColor by animateColorAsState(
        targetValue = if (state.shuffle) accent else BiliMuted,
        animationSpec = motion.tween(220),
        label = "shuffle-tint",
    )
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MotionIconButton(
            onClick = { onShuffle(!state.shuffle) },
            contentDescription = if (state.shuffle) "关闭随机播放" else "随机播放",
            tint = shuffleColor,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_shuffle),
                contentDescription = null,
                tint = shuffleColor,
            )
        }
        MotionIconButton(
            onClick = onPrevious,
            contentDescription = "上一首",
            tint = BiliText,
            modifier = Modifier.size(52.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_previous),
                contentDescription = null,
                tint = BiliText,
                modifier = Modifier.size(30.dp),
            )
        }
        PlayPauseButton(
            isPlaying = state.isPlaying,
            onClick = {
                haptics.tick()
                onTogglePlay()
            },
        )
        MotionIconButton(
            onClick = onNext,
            contentDescription = "下一首",
            tint = BiliText,
            modifier = Modifier.size(52.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_skip_next),
                contentDescription = null,
                tint = BiliText,
                modifier = Modifier.size(30.dp),
            )
        }
        MotionIconButton(
            onClick = {
                val next = when (state.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                onRepeatMode(next)
            },
            contentDescription = "循环模式",
            tint = if (state.repeatMode == Player.REPEAT_MODE_OFF) BiliMuted else accent,
            modifier = Modifier.size(48.dp),
        ) {
            AnimatedContent(
                targetState = state.repeatMode,
                transitionSpec = {
                    fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                        fadeOut(motion.tween(MotionTokens.Fast)),
                    )
                },
                label = "repeat-glyph",
            ) { mode ->
                val tint = if (mode == Player.REPEAT_MODE_OFF) BiliMuted else accent
                Icon(
                    painter = painterResource(
                        if (mode == Player.REPEAT_MODE_ONE) {
                            R.drawable.ic_repeat_one
                        } else {
                            R.drawable.ic_repeat
                        },
                    ),
                    contentDescription = null,
                    tint = tint,
                )
            }
        }
    }
}

@Composable
private fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val motion = LocalMotion.current
    val accent = BiliPink
    val interactionSource = remember { MutableInteractionSource() }
    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = accent,
            contentColor = BiliOnPink,
            shadowElevation = BiliElevation.Fab,
            tonalElevation = 0.dp,
            interactionSource = interactionSource,
            modifier = Modifier
                .size(64.dp)
                .pressScale(interactionSource, pressedScale = 0.94f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = isPlaying,
                    transitionSpec = {
                        fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                            fadeOut(motion.tween(MotionTokens.Fast)),
                        )
                    },
                    label = "play-glyph",
                ) { playing ->
                    Icon(
                        painter = painterResource(
                            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                        ),
                        contentDescription = if (playing) "暂停" else "播放",
                        tint = BiliOnPink,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ShuffleScopeHint(pool: ShufflePoolState, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            pool.preparing -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    color = BiliMuted,
                    strokeWidth = 1.5.dp,
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = buildString {
                        append("正在加载")
                        append(pool.scope)
                        when {
                            pool.total > 0 -> append(" ${pool.loaded}/${pool.total}")
                            pool.loaded > 0 -> append(" · 已加载 ${pool.loaded} 首")
                        }
                        append("…")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
            }
            pool.error != null -> Text(
                text = if (pool.loaded > 0) {
                    "加载失败，随机仅限已加载的 ${pool.loaded} 首"
                } else {
                    "加载失败，随机仍限已加载内容"
                },
                style = MaterialTheme.typography.bodySmall,
                color = BiliDanger,
                textAlign = TextAlign.Center,
            )
            pool.ready -> Text(
                text = "随机范围：${pool.scope} · ${pool.loaded} 首",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                textAlign = TextAlign.Center,
            )
            else -> Text(
                text = "随机范围：已加载内容",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}
