package com.bilimuse.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bilimuse.app.BiliSearchUiState
import com.bilimuse.app.data.TrackItem
import com.bilimuse.app.player.PlayerUiState

@Composable
fun BiliSearchScreen(
    state: BiliSearchUiState,
    player: PlayerUiState,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    onLoadMore: () -> Unit,
    onPlay: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onAddToFavorites: (TrackItem) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        if (state.submittedQuery.isEmpty()) {
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(state.submittedQuery) {
        listState.scrollToItem(0)
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MotionIconButton(
                onClick = onBack,
                contentDescription = "返回",
                tint = BiliText,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = BiliText,
                )
            }
            Column(Modifier.weight(1f)) {
                Text("全站搜索", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = when {
                        state.loading -> "正在搜索「${state.submittedQuery}」…"
                        state.submittedQuery.isNotEmpty() && state.items.isNotEmpty() ->
                            "共 ${state.total.coerceAtLeast(state.items.size)} 条结果 · 点击试听或加入收藏夹"
                        else -> "搜索 B 站视频，支持试听与添加到收藏夹"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                placeholder = { Text("搜索 B 站视频、歌曲、UP 主…", color = BiliMuted) },
                singleLine = true,
                shape = RoundedCornerShape(BiliRadius.Sm),
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = BiliMuted)
                },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = onClear) {
                            Icon(Icons.Filled.Clear, contentDescription = "清空", tint = BiliMuted)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboard?.hide()
                        onSubmit()
                    },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = BiliPinkStrong,
                    unfocusedBorderColor = BiliLine,
                    focusedContainerColor = BiliPanel,
                    unfocusedContainerColor = BiliPanel,
                    cursorColor = BiliPinkStrong,
                ),
            )
            Button(
                onClick = {
                    keyboard?.hide()
                    onSubmit()
                },
                enabled = state.query.isNotBlank() && !state.loading,
                shape = RoundedCornerShape(BiliRadius.Sm),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BiliPink,
                    contentColor = BiliOnPink,
                ),
            ) {
                Text("搜索", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                state.loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BiliMuted, strokeWidth = 2.dp)
                    }
                }
                state.error != null && state.items.isEmpty() -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("搜索失败", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = state.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = onSubmit,
                            shape = RoundedCornerShape(BiliRadius.Sm),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BiliPink,
                                contentColor = BiliOnPink,
                            ),
                        ) { Text("重试") }
                    }
                }
                state.submittedQuery.isEmpty() -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("搜索 B 站音乐与视频", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "输入关键词后点击搜索，可直接试听或收藏到指定收藏夹",
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                        )
                    }
                }
                state.items.isEmpty() -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("没有找到「${state.submittedQuery}」", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "换个关键词试试",
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                        )
                    }
                }
                else -> {
                    AutoLoadMoreEffect(
                        listState = listState,
                        dataItemCount = state.items.size,
                        hasMore = state.hasMore,
                        loadingMore = state.loadingMore,
                        hasError = state.loadMoreError != null,
                        onLoadMore = onLoadMore,
                        prefetchBuffer = 8,
                    )
                    CoverPrefetchEffect(
                        listState = listState,
                        items = state.items,
                        coverSize = 48.dp,
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        itemsIndexed(state.items, key = { _, item -> item.bvid }) { index, item ->
                            val isCurrent = player.bvid == item.bvid
                            val resolving = state.resolvingBvid == item.bvid
                            SearchResultRow(
                                item = item,
                                isCurrent = isCurrent,
                                isPlaying = isCurrent && player.isPlaying,
                                resolving = resolving,
                                onClick = {
                                    if (isCurrent && !resolving) onTogglePlay() else onPlay(index)
                                },
                                onAddToFavorites = { onAddToFavorites(item) },
                            )
                        }
                        item(key = "search-load-more-footer") {
                            AutoLoadFooter(
                                hasMore = state.hasMore,
                                loadingMore = state.loadingMore,
                                error = state.loadMoreError,
                                onRetry = onLoadMore,
                                endText = if (!state.hasMore && state.page > 1) {
                                    "已加载全部 ${state.items.size} 条结果"
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    item: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    resolving: Boolean,
    onClick: () -> Unit,
    onAddToFavorites: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val background by animateColorAsState(
        targetValue = if (isCurrent) BiliSelected else Color.Transparent,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "search-row-bg",
    )
    val accentLine by animateFloatAsState(
        targetValue = if (isCurrent) 1f else 0f,
        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
        label = "search-row-accent",
    )
    val accentColor = BiliPinkStrong
    val lineSoftColor = BiliLineSoft
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(BiliRadius.Md))
                .background(background)
                .drawBehind {
                    if (!isCurrent) {
                        val dividerH = 1.dp.toPx()
                        drawRect(
                            color = lineSoftColor,
                            topLeft = Offset(12.dp.toPx(), size.height - dividerH),
                            size = Size((size.width - 24.dp.toPx()).coerceAtLeast(0f), dividerH),
                        )
                    }
                    if (accentLine > 0.001f) {
                        val h = (size.height - 20.dp.toPx()).coerceAtLeast(16.dp.toPx()) * accentLine
                        val barW = 3.dp.toPx()
                        drawRoundRect(
                            color = accentColor.copy(alpha = accentLine),
                            topLeft = Offset(5.dp.toPx(), (size.height - h) / 2f),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = {
                        haptics.tick()
                        onClick()
                    },
                )
                .pressScale(interactionSource, pressedScale = 0.99f)
                .padding(start = 14.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(item.cover, 48.dp, BiliRadius.Xs)
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = item.title.ifBlank { "未命名视频" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = BiliText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = buildString {
                    append(item.upper.ifBlank { "B站视频" })
                    if (item.duration > 0) {
                        append(" · ")
                        append(formatSeconds(item.duration))
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AnimatedContent(
            targetState = when {
                resolving -> 1
                isCurrent -> 2
                else -> 0
            },
            transitionSpec = {
                fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                    fadeOut(motion.tween(MotionTokens.Fast)),
                )
            },
            label = "search-trailing",
        ) { trailingState ->
            when (trailingState) {
                1 -> CircularProgressIndicator(
                    modifier = Modifier.padding(end = 8.dp).size(18.dp),
                    color = BiliMuted,
                    strokeWidth = 2.dp,
                )
                2 -> Box(Modifier.padding(end = 8.dp).size(18.dp)) { PlayingBars(isPlaying) }
                else -> Unit
            }
        }
        OutlinedButton(
            onClick = {
                haptics.tick()
                onAddToFavorites()
            },
            shape = RoundedCornerShape(BiliRadius.Sm),
            border = BorderStroke(1.dp, BiliLine),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            modifier = Modifier.height(32.dp),
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = BiliPinkText,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text("收藏", color = BiliText, fontSize = 12.sp)
        }
        }
    }
}
