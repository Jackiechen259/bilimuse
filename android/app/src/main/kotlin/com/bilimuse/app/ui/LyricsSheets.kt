package com.bilimuse.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bilimuse.app.data.LyricsCandidate
import com.bilimuse.app.data.LyricsSourceOption
import kotlinx.coroutines.delay

/** 「换源」面板里的自动项：清掉 pin，回到仓库的来源阶梯。 */
private const val SOURCE_AUTO = "auto"

/**
 * 换源面板：打开时现拉一次 `sources()`（只读、不写偏好），点可用项后由 ViewModel 写 pin
 * 并重解析；不可用项置灰并给出原因。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSourceSheet(
    loadSources: suspend () -> List<LyricsSourceOption>,
    currentSource: String,
    onDismiss: () -> Unit,
    onSelect: (LyricsSourceOption) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var loading by remember { mutableStateOf(true) }
    var sources by remember { mutableStateOf<List<LyricsSourceOption>>(emptyList()) }
    LaunchedEffect(Unit) {
        sources = loadSources()
        loading = false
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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("换源", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "当前：${sourceLabel(currentSource)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
            }
            Spacer(Modifier.height(12.dp))
            val motion = LocalMotion.current
            AnimatedContent(
                targetState = loading,
                transitionSpec = {
                    fadeIn(motion.tween(MotionTokens.Base)) togetherWith fadeOut(motion.tween(MotionTokens.Fast))
                },
                label = "lyrics-sources-loading",
            ) { isLoading ->
                if (isLoading) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = BiliPinkText,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "正在检查各来源…",
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                        )
                    }
                } else {
                    Column {
                        SourceOptionRow(
                            label = "自动匹配",
                            description = "按本地 → 人工字幕 → 在线并行择优（LRCLIB / 网易云 / QQ）→ AI 字幕",
                            available = true,
                            current = currentSource.isBlank(),
                            onClick = {
                                onSelect(LyricsSourceOption(source = SOURCE_AUTO, available = true, label = "自动匹配"))
                            },
                        )
                        sources.forEach { option ->
                            SourceOptionRow(
                                label = option.label,
                                description = sourceOptionDescription(option),
                                available = option.available,
                                current = currentSource.isNotBlank() && option.source == currentSource,
                                onClick = { onSelect(option) },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = BiliLine)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = BiliMuted)
                }
            }
        }
    }
}

@Composable
private fun SourceOptionRow(
    label: String,
    description: String,
    available: Boolean,
    current: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliRadius.Sm))
            .clickable(
                enabled = available,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .pressScale(interactionSource, pressedScale = 0.985f)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (available) BiliText else BiliMuted.copy(alpha = 0.55f),
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (current) {
                    Spacer(Modifier.width(8.dp))
                    InfoChip("当前", BiliPinkText)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = if (available) BiliMuted else BiliMuted.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = when {
                current -> "已使用"
                available -> "使用"
                else -> "不可用"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (available) BiliPinkText else BiliMuted.copy(alpha = 0.55f),
        )
    }
}

/**
 * LRCLIB 搜索对话框：预填当前「标题 歌手」，输入防抖 400ms 后搜索；
 * 点候选后由 ViewModel 走 `useCandidate` 锁定并刷新歌词。
 */
@Composable
internal fun LyricsSearchDialog(
    initialQuery: String,
    search: suspend (String) -> List<LyricsCandidate>,
    onDismiss: () -> Unit,
    onSelect: (LyricsCandidate) -> Unit,
) {
    var query by remember { mutableStateOf(initialQuery) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<LyricsCandidate>>(emptyList()) }
    LaunchedEffect(query) {
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            candidates = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(400)
        candidates = search(keyword)
        searched = true
        searching = false
    }
    MotionDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(BiliRadius.Dialog),
            color = BiliPanel,
            shadowElevation = BiliElevation.Dialog,
            tonalElevation = 0.dp,
            border = BorderStroke(1.dp, BiliLine),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索歌词", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    MotionIconButton(
                        onClick = onDismiss,
                        contentDescription = "关闭搜索",
                        tint = BiliMuted,
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = null,
                            tint = BiliMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("歌名 歌手", color = BiliMuted) },
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BiliPinkStrong,
                        unfocusedBorderColor = BiliLine,
                        focusedContainerColor = BiliPanel2,
                        unfocusedContainerColor = BiliPanel2,
                        cursorColor = BiliPinkStrong,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                val motion = LocalMotion.current
                val searchStage = when {
                    searching -> 0
                    candidates.isEmpty() -> 1
                    else -> 2
                }
                AnimatedContent(
                    targetState = searchStage,
                    transitionSpec = {
                        fadeIn(motion.tween(MotionTokens.Base)) togetherWith fadeOut(motion.tween(MotionTokens.Fast))
                    },
                    label = "lyrics-search-stage",
                ) { stage ->
                    when (stage) {
                        0 -> Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = BiliMuted,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在搜索…", style = MaterialTheme.typography.bodySmall, color = BiliMuted)
                        }
                        1 -> Text(
                            text = if (searched && query.isNotBlank()) {
                                "没有找到匹配的歌词，换个关键词试试"
                            } else {
                                "输入歌名或「歌名 歌手」开始搜索"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                        else -> LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            itemsIndexed(items = candidates) { _, candidate ->
                                SearchCandidateRow(candidate = candidate, onClick = { onSelect(candidate) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchCandidateRow(candidate: LyricsCandidate, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliRadius.Sm))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .pressScale(interactionSource, pressedScale = 0.985f)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = candidate.track.ifBlank { "未知曲目" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(candidate.artist, candidate.album)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (candidate.duration > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatSeconds(candidate.duration),
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
        }
        Spacer(Modifier.width(8.dp))
        InfoChip(
            text = sourceLabel(candidate.source),
            color = BiliMuted,
        )
        if (candidate.synced) {
            Spacer(Modifier.width(6.dp))
            InfoChip(text = "同步", color = BiliText2)
        }
    }
}

/** 来源 key → 展示名。 */
internal fun sourceLabel(source: String): String = when (source) {
    "local" -> "本地歌词"
    "bili" -> "B 站字幕"
    "lrclib" -> "LRCLIB"
    "netease" -> "网易云音乐"
    "qq" -> "QQ 音乐"
    "demo" -> "演示歌词"
    else -> "自动"
}

/** 换源面板里每个来源的副标题：可用时给命中信息，不可用时给原因。 */
internal fun sourceOptionDescription(option: LyricsSourceOption): String = when (option.source) {
    "local" -> if (option.available) "已导入本地 LRC" else "没有本地 LRC 文件"
    "bili" -> if (option.available) {
        if (option.kind == "ai") "AI 转写字幕" else "人工字幕"
    } else {
        "没有可用字幕（未登录时不可用）"
    }
    "lrclib" -> if (option.available) {
        option.matched?.let { "${it.track} · ${it.artist}".trim() } ?: "已匹配到条目"
    } else {
        "没有匹配到或来源已关闭，可在「搜索」里手动选"
    }
    "netease", "qq" -> if (option.available) {
        option.matched?.let { listOf(it.track, it.artist).filter(String::isNotBlank).joinToString(" · ") }
            ?: "已匹配到条目"
    } else {
        "没有匹配到或来源已关闭，可在「搜索」里手动选"
    }
    "demo" -> if (option.available) "演示模式歌词" else "仅演示曲目可用"
    else -> if (option.available) "可用" else "不可用"
}
