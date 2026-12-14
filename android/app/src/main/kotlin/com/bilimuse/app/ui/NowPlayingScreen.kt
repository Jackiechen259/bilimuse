package com.bilimuse.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.bilimuse.app.LyricsUiState
import com.bilimuse.app.R
import com.bilimuse.app.ShufflePoolState
import com.bilimuse.app.btr.EngineSnapshot
import com.bilimuse.app.data.LyricsCandidate
import com.bilimuse.app.data.LyricsMatch
import com.bilimuse.app.data.LyricsSourceOption
import com.bilimuse.app.player.PlayQueueUiState
import com.bilimuse.app.player.PlayerProgressState
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun NowPlayingScreen(
    state: PlayerUiState,
    progressFlow: StateFlow<PlayerProgressState>,
    engineFlow: StateFlow<EngineSnapshot?>,
    queue: PlayQueueUiState,
    showBtrDetails: Boolean,
    shufflePool: ShufflePoolState,
    lyrics: LyricsUiState,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onRepeatMode: (Int) -> Unit,
    onShuffle: (Boolean) -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onLoadMoreQueue: () -> Unit,
    onToggleLyrics: () -> Unit,
    onLyricsOffset: (Long) -> Unit,
    onLyricsResetOffset: () -> Unit,
    onImportLyrics: () -> Unit,
    onReloadLyrics: () -> Unit,
    onCloseLyrics: () -> Unit,
    onLoadLyricsSources: suspend () -> List<LyricsSourceOption>,
    onSelectLyricsSource: (LyricsSourceOption) -> Unit,
    onSearchLyrics: suspend (String) -> List<LyricsCandidate>,
    onUseLyricsCandidate: (LyricsCandidate) -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var swipeDirection by remember { mutableIntStateOf(1) }
    val pullOffsetY = remember { Animatable(0f) }

    // 歌词打开时系统返回键先收起歌词，而不是直接退出播放页。
    BackHandler(enabled = lyrics.open) { onCloseLyrics() }

    Box(
        Modifier
            .fillMaxSize()
            .testTag("now-playing")
            .graphicsLayer { translationY = pullOffsetY.value.coerceAtLeast(0f) }
            .background(BiliBg)
            // 盖住下层迷你播放器：点空白处不应穿透到下面的按钮
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(lyrics.open) {
                        if (lyrics.open) return@pointerInput
                        val dismissThreshold = with(density) { 110.dp.toPx() }
                        detectVerticalDragGestures(
                            onDragCancel = {
                                scope.launch {
                                    pullOffsetY.animateTo(0f, motion.spring(dampingRatio = 0.85f, stiffness = 460f))
                                }
                            },
                            onDragEnd = {
                                if (pullOffsetY.value >= dismissThreshold) {
                                    haptics.tick()
                                    onBack()
                                } else {
                                    scope.launch {
                                        pullOffsetY.animateTo(0f, motion.spring(dampingRatio = 0.85f, stiffness = 460f))
                                    }
                                }
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            val next = (pullOffsetY.value + dragAmount).coerceAtLeast(0f)
                            scope.launch { pullOffsetY.snapTo(next) }
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .padding(top = 6.dp, bottom = 2.dp)
                        .size(width = 24.dp, height = 2.dp)
                        .background(BiliLine),
                )
                NowPlayingTopBar(
                    state = state,
                    queue = queue,
                    lyricsOpen = lyrics.open,
                    onBack = onBack,
                    onOpenQueue = { queueOpen = true },
                    onToggleLyrics = onToggleLyrics,
                )
            }

            Spacer(Modifier.height(14.dp))

            AnimatedContent(
                targetState = lyrics.open,
                transitionSpec = {
                    (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                        scaleIn(
                            initialScale = 0.995f,
                            animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                        )).togetherWith(
                        fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)) +
                            scaleOut(
                                targetScale = 0.998f,
                                animationSpec = motion.tween(MotionTokens.Fast, easing = MotionEase.In),
                            ),
                    )
                },
                contentAlignment = Alignment.TopCenter,
                label = "lyrics-swap",
                modifier = Modifier.fillMaxWidth(),
            ) { lyricsOpen ->
                if (lyricsOpen) {
                    val progress by progressFlow.collectAsStateWithLifecycle()
                    LyricsPanel(
                        result = lyrics.result,
                        loading = lyrics.loading,
                        error = lyrics.error,
                        positionMs = progress.positionMs,
                        searchSeed = remember(state.title, state.upper) {
                            // 与网页版一致：搜索框预填清洗后的「歌名 歌手」。
                            LyricsMatch.searchQuery(state.title, state.upper)
                        },
                        resetKey = state.bvid,
                        onSeek = onSeek,
                        onOffset = onLyricsOffset,
                        onResetOffset = onLyricsResetOffset,
                        onImport = onImportLyrics,
                        onReload = onReloadLyrics,
                        onClose = onCloseLyrics,
                        onLoadSources = onLoadLyricsSources,
                        onSelectSource = onSelectLyricsSource,
                        onSearch = onSearchLyrics,
                        onUseCandidate = onUseLyricsCandidate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp)
                            .staggerIn(index = 1, distance = 14.dp),
                    )
                } else {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CoverHero(
                            cover = state.cover,
                            playing = state.isPlaying,
                            swipeDirection = swipeDirection,
                            onTogglePlay = onTogglePlay,
                            onNext = {
                                swipeDirection = 1
                                onNext()
                            },
                            onPrevious = {
                                swipeDirection = -1
                                onPrevious()
                            },
                            modifier = Modifier
                                .fillMaxWidth(0.82f)
                                .widthIn(max = 360.dp)
                                .aspectRatio(1f)
                                .staggerIn(index = 1, distance = 18.dp, scaleFrom = 0.93f),
                        )

                        Spacer(Modifier.height(24.dp))

                        TrackTitles(
                            state = state,
                            modifier = Modifier.staggerIn(index = 2, distance = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            SeekSection(
                state = state,
                progressFlow = progressFlow,
                onSeek = onSeek,
                modifier = Modifier.staggerIn(index = 3, distance = 10.dp),
            )

            Spacer(Modifier.height(8.dp))

            Controls(
                state = state,
                onTogglePlay = onTogglePlay,
                onNext = {
                    swipeDirection = 1
                    onNext()
                },
                onPrevious = {
                    swipeDirection = -1
                    onPrevious()
                },
                onRepeatMode = onRepeatMode,
                onShuffle = onShuffle,
                modifier = Modifier.staggerIn(index = 4, distance = 12.dp),
            )

            AnimatedVisibility(
                visible = state.shuffle,
                enter = fadeIn(motion.tween(MotionTokens.Base)) +
                    expandVertically(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)),
                exit = fadeOut(motion.tween(MotionTokens.Fast)) +
                    shrinkVertically(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    ShuffleScopeHint(pool = shufflePool)
                }
            }

            Spacer(Modifier.height(22.dp))

            AnimatedVisibility(
                visible = showBtrDetails,
                enter = fadeIn(motion.tween(MotionTokens.Base)) +
                    expandVertically(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)),
                exit = fadeOut(motion.tween(MotionTokens.Fast)) +
                    shrinkVertically(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
            ) {
                Column {
                    EngineCard(state, engineFlow)
                    Spacer(Modifier.height(14.dp))
                }
            }

            val info = state.info
            Text(
                text = buildString {
                    if (info != null) {
                        append(formatSize(info.size))
                        append(" · ")
                        append(info.codecs.ifBlank { info.mime }.ifBlank { "音频" })
                        append(" · ")
                    }
                    append(state.bvid)
                },
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier.staggerIn(index = 6, distance = 6.dp),
            )
            Spacer(Modifier.height(20.dp))
        }

        if (queueOpen) {
            PlayQueueSheet(
                state = queue,
                isPlaying = state.isPlaying,
                onDismiss = { queueOpen = false },
                onPlayIndex = onPlayQueueIndex,
                onLoadMore = onLoadMoreQueue,
            )
        }
    }
}

@Composable
private fun NowPlayingTopBar(
    state: PlayerUiState,
    queue: PlayQueueUiState,
    lyricsOpen: Boolean,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    onToggleLyrics: () -> Unit,
) {
    val motion = LocalMotion.current
    val quality = state.info?.quality.orEmpty()
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .staggerIn(index = 0, distance = 6.dp),
    ) {
        MotionIconButton(
            onClick = onBack,
            contentDescription = "返回",
            tint = BiliText,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = BiliText,
            )
        }
        Text(
            text = "正在播放",
            style = MaterialTheme.typography.labelLarge,
            color = BiliMuted,
            modifier = Modifier.align(Alignment.Center),
        )
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LyricsToggleButton(
                active = lyricsOpen,
                onClick = onToggleLyrics,
            )
            AnimatedVisibility(
                visible = quality.isNotBlank(),
                enter = fadeIn(motion.tween(180)) + scaleIn(
                    initialScale = 0.8f,
                    animationSpec = motion.spring(dampingRatio = 0.6f, stiffness = 640f),
                ),
                exit = fadeOut(motion.tween(120)) + scaleOut(
                    targetScale = 0.8f,
                    animationSpec = motion.tween(140, easing = MotionEase.In),
                ),
            ) {
                Box(Modifier.padding(end = 2.dp)) {
                    InfoChip(quality, BiliText2)
                }
            }
            MotionIconButton(
                onClick = onOpenQueue,
                contentDescription = "播放队列，共 ${queue.items.size} 首",
                enabled = queue.items.isNotEmpty(),
                tint = if (queue.items.isNotEmpty()) BiliText else BiliMuted.copy(alpha = 0.35f),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_queue_music),
                    contentDescription = null,
                    tint = if (queue.items.isNotEmpty()) BiliText else BiliMuted.copy(alpha = 0.35f),
                )
            }
        }
    }
}

/** 顶栏「词」开关：选中时中性底 + 2dp 粉色底线。 */
@Composable
private fun LyricsToggleButton(
    active: Boolean,
    onClick: () -> Unit,
) {
    val motion = LocalMotion.current
    val tint by animateColorAsState(
        targetValue = if (active) BiliPinkText else BiliMuted,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "lyrics-toggle-tint",
    )
    MotionIconButton(
        onClick = onClick,
        contentDescription = "歌词",
        tint = tint,
        modifier = Modifier.size(44.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (active) BiliSelected else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "词",
                color = tint,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(if (active) BiliPinkStrong else Color.Transparent),
            )
        }
    }
}

@Composable
private fun CoverHero(
    cover: String,
    playing: Boolean,
    swipeDirection: Int,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val dragX = remember { Animatable(0f) }
    var badgeTick by remember { mutableIntStateOf(0) }
    var showBadge by remember { mutableStateOf(false) }
    LaunchedEffect(badgeTick) {
        if (badgeTick > 0) {
            showBadge = true
            delay(480)
            showBadge = false
        }
    }

    val shape = RoundedCornerShape(0.dp)
    val spine = BiliPinkStrong
    Box(
        modifier
            .graphicsLayer { translationX = dragX.value }
            .clip(shape)
            .background(BiliPink)
            .border(1.dp, BiliLine, shape)
            .pointerInput(Unit) {
                val threshold = with(density) { 72.dp.toPx() }
                val maxFollow = with(density) { 56.dp.toPx() }
                var totalX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { totalX = 0f },
                    onDragCancel = {
                        scope.launch {
                            dragX.animateTo(0f, motion.spring(dampingRatio = 0.8f, stiffness = 480f))
                        }
                    },
                    onDragEnd = {
                        val dx = totalX
                        scope.launch {
                            dragX.animateTo(0f, motion.spring(dampingRatio = 0.8f, stiffness = 480f))
                        }
                        if (abs(dx) >= threshold) {
                            haptics.tick()
                            if (dx < 0) onNext() else onPrevious()
                        }
                    },
                ) { change, dragAmount ->
                    change.consume()
                    totalX += dragAmount
                    val clamped = (totalX * 0.42f).coerceIn(-maxFollow, maxFollow)
                    scope.launch { dragX.snapTo(clamped) }
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClickLabel = if (playing) "暂停" else "播放",
                onClick = {
                    haptics.tick()
                    badgeTick += 1
                    onTogglePlay()
                },
            )
            .pressScale(interactionSource, pressedScale = 0.985f)
            .drawBehind {
                if (playing) {
                    drawRect(
                        color = spine,
                        size = Size(2.dp.toPx(), size.height),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = cover,
            transitionSpec = {
                val dir = if (swipeDirection >= 0) 1 else -1
                (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                    slideInHorizontally(
                        initialOffsetX = { dir * (it / 16) },
                        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                    ) +
                    scaleIn(
                        initialScale = 1.015f,
                        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                    )).togetherWith(
                    fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)) +
                        slideOutHorizontally(
                            targetOffsetX = { -dir * (it / 16) },
                            animationSpec = motion.tween(MotionTokens.Fast, easing = MotionEase.In),
                        ),
                )
            },
            contentAlignment = Alignment.Center,
            label = "now-cover",
            modifier = Modifier.fillMaxSize(),
        ) { animatedCover ->
            if (animatedCover.isBlank()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "♪",
                        color = BiliOnPink,
                        fontSize = 76.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                AsyncImage(
                    model = animatedCover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        AnimatedVisibility(
            visible = showBadge,
            enter = fadeIn(motion.tween(MotionTokens.Fast)) +
                scaleIn(initialScale = 0.9f, animationSpec = motion.tween(MotionTokens.Fast, easing = MotionEase.OutQuart)),
            exit = fadeOut(motion.tween(MotionTokens.Base, easing = MotionEase.In)),
        ) {
            Surface(
                color = BiliBg,
                shape = RoundedCornerShape(2.dp),
                border = BorderStroke(1.dp, BiliLine),
                modifier = Modifier.size(52.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                        contentDescription = null,
                        tint = BiliText,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackTitles(state: PlayerUiState, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val title = state.title.ifBlank { "未在播放" }
    val artist = state.upper.ifBlank { "B站收藏夹" }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            targetState = title,
            transitionSpec = {
                (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                    slideInVertically(
                        initialOffsetY = { it / 4 },
                        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                    )).togetherWith(
                    fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
                )
            },
            contentAlignment = Alignment.Center,
            label = "now-title",
            modifier = Modifier.fillMaxWidth(),
        ) { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        AnimatedContent(
            targetState = artist,
            transitionSpec = {
                (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                    slideInVertically(
                        initialOffsetY = { it / 4 },
                        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
                    )).togetherWith(
                    fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
                )
            },
            contentAlignment = Alignment.Center,
            label = "now-artist",
            modifier = Modifier.fillMaxWidth(),
        ) { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = BiliMuted,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
