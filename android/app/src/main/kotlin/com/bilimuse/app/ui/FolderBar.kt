package com.bilimuse.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bilimuse.app.data.Folder
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 计算把指定标签居中滚入可视区域时的目标水平滚动偏移。
 */
internal fun centerScrollTargetPx(
    itemLeftPx: Int,
    itemWidthPx: Int,
    viewportWidthPx: Int,
    maxScrollPx: Int,
): Int {
    if (viewportWidthPx <= 0 || maxScrollPx <= 0) return 0
    val itemCenter = itemLeftPx + itemWidthPx / 2
    val target = itemCenter - viewportWidthPx / 2
    return target.coerceIn(0, maxScrollPx)
}

/**
 * 判断两次选中的收藏夹在列表中的相对方向，用于正文切换的轻量横向滑入方向。
 */
internal fun folderSwitchDirection(
    folders: List<Folder>,
    previousId: Long?,
    currentId: Long?,
): Int {
    if (previousId == null || currentId == null || previousId == currentId) return 0
    val prevIndex = folders.indexOfFirst { it.id == previousId }
    val currIndex = folders.indexOfFirst { it.id == currentId }
    if (prevIndex < 0 || currIndex < 0 || prevIndex == currIndex) return 0
    return if (currIndex > prevIndex) 1 else -1
}

/**
 * Flat Press 2.0 顶部收藏夹导轨：
 * - 自然字宽横排标签 + 连续滑动 3dp 圆角粉色 Playhead 底轨
 * - 正在后台播放但未选中的收藏夹保留 5dp 圆形粉色点标记
 * - 右侧固定快速展开键，收藏夹多时一键打开完整清单
 */
@Composable
internal fun FolderTabBar(
    folders: List<Folder>,
    selectedId: Long?,
    playingFolderId: Long?,
    pickerOpen: Boolean,
    onFolderClick: (Folder) -> Unit,
    onOpenPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val scrollState = rememberScrollState()
    val tabBounds = remember { mutableStateMapOf<Long, Pair<Float, Float>>() }
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    val indicatorLeft = remember { Animatable(0f) }
    val indicatorWidth = remember { Animatable(0f) }
    var lastAnimatedId by remember { mutableStateOf<Long?>(null) }
    var lastScrolledId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(folders) {
        val validIds = folders.map { it.id }.toSet()
        tabBounds.keys.retainAll(validIds)
    }

    val targetBounds = selectedId?.let { tabBounds[it] }

    LaunchedEffect(selectedId, targetBounds, motion.enabled) {
        if (selectedId == null || targetBounds == null) return@LaunchedEffect
        val (left, width) = targetBounds
        if (lastAnimatedId == null || lastAnimatedId == selectedId || !motion.enabled) {
            indicatorLeft.snapTo(left)
            indicatorWidth.snapTo(width)
        } else {
            val spec = motion.tween<Float>(MotionTokens.Base, easing = MotionEase.OutQuart)
            coroutineScope {
                launch { indicatorLeft.animateTo(left, spec) }
                launch { indicatorWidth.animateTo(width, spec) }
            }
        }
        lastAnimatedId = selectedId
    }

    LaunchedEffect(selectedId, targetBounds, viewportWidthPx, motion.enabled) {
        if (selectedId == null || targetBounds == null || viewportWidthPx <= 0) return@LaunchedEffect
        if (selectedId == lastScrolledId) return@LaunchedEffect
        val target = centerScrollTargetPx(
            itemLeftPx = targetBounds.first.toInt(),
            itemWidthPx = targetBounds.second.toInt(),
            viewportWidthPx = viewportWidthPx,
            maxScrollPx = scrollState.maxValue,
        )
        if (lastScrolledId == null || !motion.enabled) {
            scrollState.scrollTo(target)
        } else {
            scrollState.animateScrollTo(
                target,
                motion.tween(MotionTokens.Slow, easing = MotionEase.OutQuart),
            )
        }
        lastScrolledId = selectedId
    }

    val showLeftFade by remember { derivedStateOf { scrollState.value > 0 } }
    val showRightFade by remember { derivedStateOf { scrollState.value < scrollState.maxValue } }
    val leftFadeAlpha by animateFloatAsState(
        targetValue = if (showLeftFade) 1f else 0f,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "folder-fade-left",
    )
    val rightFadeAlpha by animateFloatAsState(
        targetValue = if (showRightFade) 1f else 0f,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "folder-fade-right",
    )

    val lineColor = BiliLine
    val playheadColor = BiliPinkStrong
    val bgColor = BiliBg

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .testTag("folder-bar")
            .drawBehind {
                val h = 1.dp.toPx()
                drawRect(
                    color = lineColor,
                    topLeft = Offset(0f, size.height - h),
                    size = Size(size.width, h),
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { viewportWidthPx = it.width },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .horizontalScroll(scrollState)
                    .drawWithContent {
                        drawContent()
                        val w = indicatorWidth.value
                        if (w > 0.5f) {
                            val inset = 12.dp.toPx()
                            val barWidth = (w - inset * 2f)
                                .coerceAtLeast(16.dp.toPx())
                                .coerceAtMost(w)
                            val barLeft = indicatorLeft.value + (w - barWidth) / 2f
                            val barHeight = 3.dp.toPx()
                            drawRoundRect(
                                color = playheadColor,
                                topLeft = Offset(barLeft, size.height - barHeight),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(barHeight / 2f, barHeight / 2f),
                            )
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(4.dp))
                folders.forEach { folder ->
                    val isSelected = folder.id == selectedId
                    val isPlayingHere = playingFolderId != null &&
                        folder.id == playingFolderId &&
                        !isSelected
                    FolderTabItem(
                        folder = folder,
                        selected = isSelected,
                        playingIndicator = isPlayingHere,
                        onPlacedBounds = { x, width ->
                            tabBounds[folder.id] = x to width
                        },
                        onClick = { onFolderClick(folder) },
                    )
                }
                Spacer(Modifier.width(8.dp))
            }

            if (leftFadeAlpha > 0.01f) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(20.dp)
                        .fillMaxHeight()
                        .graphicsLayer { alpha = leftFadeAlpha }
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(bgColor, Color.Transparent),
                            ),
                        ),
                )
            }

            if (rightFadeAlpha > 0.01f) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(20.dp)
                        .fillMaxHeight()
                        .graphicsLayer { alpha = rightFadeAlpha }
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, bgColor),
                            ),
                        ),
                )
            }
        }

        Box(
            Modifier
                .width(1.dp)
                .height(18.dp)
                .background(BiliLine),
        )

        val pickerInteraction = remember { MutableInteractionSource() }
        val arrowRotation by animateFloatAsState(
            targetValue = if (pickerOpen) 180f else 0f,
            animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
            label = "folder-picker-arrow",
        )
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(BiliRadius.Sm))
                .clickable(
                    interactionSource = pickerInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = {
                        haptics.tick()
                        onOpenPicker()
                    },
                )
                .pressScale(pickerInteraction, pressedScale = 0.92f)
                .testTag("folder-picker-button")
                .semantics {
                    contentDescription = "切换收藏夹"
                    role = Role.Button
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = if (pickerOpen) BiliPinkText else BiliText2,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = arrowRotation },
            )
        }
    }
}

@Composable
private fun FolderTabItem(
    folder: Folder,
    selected: Boolean,
    playingIndicator: Boolean,
    onPlacedBounds: (Float, Float) -> Unit,
    onClick: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val titleColor by animateColorAsState(
        targetValue = if (selected) BiliPinkText else BiliText2,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "folder-tab-title",
    )
    val countColor by animateColorAsState(
        targetValue = if (selected) BiliPinkText.copy(alpha = 0.78f) else BiliMuted,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "folder-tab-count",
    )

    Box(
        modifier = Modifier
            .fillMaxHeight()
            .onPlaced { coordinates ->
                onPlacedBounds(
                    coordinates.positionInParent().x,
                    coordinates.size.width.toFloat(),
                )
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = {
                    haptics.tick()
                    onClick()
                },
            )
            .pressScale(interactionSource, pressedScale = 0.96f)
            .testTag("folder-tab-${folder.id}")
            .semantics { this.selected = selected }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (playingIndicator) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(BiliPinkStrong),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = folder.title,
                color = titleColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
            if (folder.count > 0) {
                Spacer(Modifier.width(5.dp))
                Text(
                    text = folder.count.toString(),
                    color = countColor,
                    fontSize = 11.sp,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

/**
 * 收藏夹快速切换底部面板：收藏夹较多时提供纵向扫读、定位当前播放夹和直达管理入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerSheet(
    folders: List<Folder>,
    allFolderCount: Int,
    selectedId: Long?,
    playingFolderId: Long?,
    isPlaying: Boolean,
    onSelect: (Folder) -> Unit,
    onManageFolders: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()
    val haptics = rememberHaptics()
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.72f).dp
    val hiddenCount = (allFolderCount - folders.size).coerceAtLeast(0)

    LaunchedEffect(folders, selectedId) {
        if (selectedId == null) return@LaunchedEffect
        val idx = folders.indexOfFirst { it.id == selectedId }
        if (idx >= 0) {
            listState.scrollToItem((idx - 2).coerceAtLeast(0))
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BiliPanel,
        contentColor = BiliText,
        shape = RoundedCornerShape(topStart = BiliRadius.Sheet, topEnd = BiliRadius.Sheet),
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        dragHandle = { BottomSheetDragHandle() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .testTag("folder-picker-sheet")
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("切换收藏夹", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append("${folders.size} 个显示中")
                            if (hiddenCount > 0) append(" · $hiddenCount 个已隐藏")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = BiliMuted,
                    )
                }
                TextButton(
                    onClick = {
                        haptics.tick()
                        onDismiss()
                        onManageFolders()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "管理",
                        color = BiliPinkText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                MotionIconButton(
                    onClick = onDismiss,
                    contentDescription = "关闭收藏夹列表",
                    tint = BiliText,
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = BiliText)
                }
            }
            HorizontalDivider(color = BiliLine)

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(folders, key = { it.id }) { folder ->
                    val isSelected = folder.id == selectedId
                    val isFolderPlaying = playingFolderId != null && folder.id == playingFolderId
                    val interactionSource = remember { MutableInteractionSource() }
                    val lineSoftColor = BiliLineSoft
                    val playheadColor = BiliPinkStrong

                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("folder-picker-row-${folder.id}")
                                .semantics { selected = isSelected }
                                .clip(RoundedCornerShape(BiliRadius.Md))
                                .background(if (isSelected) BiliSelected else Color.Transparent)
                                .drawBehind {
                                    if (!isSelected) {
                                        val dividerH = 1.dp.toPx()
                                        drawRect(
                                            color = lineSoftColor,
                                            topLeft = Offset(12.dp.toPx(), size.height - dividerH),
                                            size = Size((size.width - 24.dp.toPx()).coerceAtLeast(0f), dividerH),
                                        )
                                    }
                                    if (isSelected) {
                                        val barW = 3.dp.toPx()
                                        val barH = (size.height - 16.dp.toPx()).coerceAtLeast(16.dp.toPx())
                                        drawRoundRect(
                                            color = playheadColor,
                                            topLeft = Offset(5.dp.toPx(), (size.height - barH) / 2f),
                                            size = Size(barW, barH),
                                            cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                                        )
                                    }
                                }
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = {
                                        haptics.tick()
                                        onSelect(folder)
                                    },
                                )
                                .pressScale(interactionSource, pressedScale = 0.99f)
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = folder.title.ifBlank { "未命名收藏夹" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) BiliPinkText else BiliText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isFolderPlaying) {
                                Spacer(Modifier.width(10.dp))
                                PlayingBars(active = isPlaying)
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "${folder.count} 个视频",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFeatureSettings = "tnum",
                                ),
                                color = if (isSelected) BiliPinkText else BiliMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}
