package com.bilimuse.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.bilimuse.app.data.EngineSettings
import com.bilimuse.app.data.UserInfo
import com.bilimuse.app.data.update.UpdateStatus
import com.bilimuse.app.data.update.UpdateUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    user: UserInfo,
    demo: Boolean,
    settings: EngineSettings,
    version: String,
    update: UpdateUiState,
    autoCheckUpdates: Boolean,
    onDismiss: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onDemo: () -> Unit,
    onExitDemo: () -> Unit,
    onBtrEnabled: (Boolean) -> Unit,
    onConcurrency: (Int) -> Unit,
    onChunkSize: (Int) -> Unit,
    onLossless: (Boolean) -> Unit,
    onShowBtrDetails: (Boolean) -> Unit,
    theme: AppTheme,
    onTheme: (AppTheme) -> Unit,
    onMotionEnabled: (Boolean) -> Unit,
    onLyricsOnline: (Boolean) -> Unit,
    onLyricsBili: (Boolean) -> Unit,
    onLyricsNetease: (Boolean) -> Unit,
    onLyricsQq: (Boolean) -> Unit,
    onAutoCheckUpdates: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenUpdate: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    val btrAlpha by animateFloatAsState(
        targetValue = if (settings.btrEnabled) 1f else 0.45f,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "btr-options-alpha",
    )
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .testTag("settings-sheet")
                .verticalScroll(rememberScrollState())
                // 设置页内容长时会把 bottom sheet 撑到全屏，不补状态栏内边距的话
                // 标题会和状态栏图标叠在一起。
                .statusBarsPadding()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
        ) {
            Text("设置", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(14.dp))

            AccountCard(
                user = user,
                demo = demo,
                onLogin = onLogin,
                onLogout = onLogout,
                onDemo = onDemo,
                onExitDemo = onExitDemo,
            )

            Spacer(Modifier.height(22.dp))
            SectionTitle("播放引擎")

            SettingSwitch(
                title = "BTR 多线程",
                description = "多连接、多 CDN 分段拉流",
                checked = settings.btrEnabled,
                onCheckedChange = onBtrEnabled,
            )

            Spacer(Modifier.height(10.dp))
            Column(Modifier.graphicsLayer { alpha = btrAlpha }) {
                Text(
                    "并发数",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(2, 4, 8, 12, 16, 24).forEach { value ->
                        val chipInteraction = remember { MutableInteractionSource() }
                        FilterChip(
                            selected = settings.concurrency == value,
                            onClick = {
                                haptics.tick()
                                onConcurrency(value)
                            },
                            enabled = settings.btrEnabled,
                            interactionSource = chipInteraction,
                            modifier = Modifier.pressScale(chipInteraction, pressedScale = 0.96f),
                            label = { Text("$value") },
                            shape = RoundedCornerShape(BiliRadius.Sm),
                            border = BorderStroke(1.dp, if (settings.concurrency == value) BiliPinkStrong else BiliLine),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BiliSelected,
                                selectedLabelColor = BiliPinkText,
                            ),
                        )
                    }
                }
                Text(
                    "线路快时自动降并发，遇慢块再拉满",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                    modifier = Modifier.padding(top = 4.dp),
                )

                Spacer(Modifier.height(12.dp))
                Text(
                    "分块大小",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(256 * 1024 to "256 KB", 512 * 1024 to "512 KB", 1024 * 1024 to "1 MB")
                        .forEach { (bytes, label) ->
                            val chipInteraction = remember { MutableInteractionSource() }
                            FilterChip(
                                selected = settings.chunkSize == bytes,
                                onClick = {
                                    haptics.tick()
                                    onChunkSize(bytes)
                                },
                                enabled = settings.btrEnabled,
                                interactionSource = chipInteraction,
                                modifier = Modifier.pressScale(chipInteraction, pressedScale = 0.96f),
                                label = { Text(label) },
                                shape = RoundedCornerShape(BiliRadius.Sm),
                                border = BorderStroke(1.dp, if (settings.chunkSize == bytes) BiliPinkStrong else BiliLine),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = BiliSelected,
                                    selectedLabelColor = BiliPinkText,
                                ),
                            )
                        }
                }
            }

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "无损优先",
                description = "Hi-Res / 杜比优先（需大会员）",
                checked = settings.preferLossless,
                onCheckedChange = onLossless,
            )

            Spacer(Modifier.height(8.dp))
            Surface(
                color = BiliSelected,
                shape = RoundedCornerShape(BiliRadius.Sm),
                border = BorderStroke(1.dp, BiliLine),
            ) {
                val summary = if (settings.btrEnabled) {
                    "BTR 已开启 · ${settings.concurrency} 并发 · " +
                        "${settings.chunkSize / 1024} KB/块"
                } else {
                    "BTR 已关闭，单连接直通"
                }
                AnimatedContent(
                    targetState = summary,
                    transitionSpec = {
                        fadeIn(motion.tween(MotionTokens.Fast)) togetherWith fadeOut(motion.tween(MotionTokens.Fast))
                    },
                    label = "btr-summary",
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (settings.btrEnabled) BiliText2 else BiliMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            SectionTitle("播放页")

            SettingSwitch(
                title = "显示 BTR 详情",
                description = "关闭后播放页隐藏引擎与分块卡片",
                checked = settings.showBtrDetails,
                onCheckedChange = onShowBtrDetails,
            )

            Spacer(Modifier.height(22.dp))
            SectionTitle("歌词")

            SettingSwitch(
                title = "在线匹配歌词",
                description = "通过 LRCLIB / 网易云音乐 / QQ 音乐匹配带时间轴的歌词；关闭后只用本地歌词",
                checked = settings.lyricsOnline,
                onCheckedChange = onLyricsOnline,
            )

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "网易云音乐",
                description = "作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手",
                checked = settings.lyricsNetease,
                onCheckedChange = onLyricsNetease,
                enabled = settings.lyricsOnline,
            )

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "QQ 音乐",
                description = "作为在线歌词来源参与匹配，只发送清洗后的歌名与歌手",
                checked = settings.lyricsQq,
                onCheckedChange = onLyricsQq,
                enabled = settings.lyricsOnline,
            )

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "读取 B 站字幕",
                description = "使用 UP 主字幕或 AI 转写作为歌词来源",
                checked = settings.lyricsBili,
                onCheckedChange = onLyricsBili,
            )

            Spacer(Modifier.height(22.dp))
            SectionTitle("界面")

            Text(
                "界面风格",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppTheme.entries.forEach { option ->
                    val chipInteraction = remember { MutableInteractionSource() }
                    FilterChip(
                        selected = theme == option,
                        onClick = {
                            haptics.tick()
                            onTheme(option)
                        },
                        interactionSource = chipInteraction,
                        modifier = Modifier
                            .pressScale(chipInteraction, pressedScale = 0.96f)
                            .testTag("theme-${option.key}"),
                        label = { Text(option.label) },
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        border = BorderStroke(1.dp, if (theme == option) BiliPinkStrong else BiliLine),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = BiliSelected,
                            selectedLabelColor = BiliPinkText,
                        ),
                    )
                }
            }
            Text(
                "粉色只出现在播放、进度与选中项",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                modifier = Modifier.padding(top = 4.dp),
            )

            Spacer(Modifier.height(8.dp))
            SettingSwitch(
                title = "界面动效",
                description = "页面转场与按压反馈；系统关闭动画时自动停用",
                checked = settings.motionEnabled,
                onCheckedChange = onMotionEnabled,
            )

            Spacer(Modifier.height(22.dp))
            SectionTitle("关于")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "BiliMuse Android $version",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = updateStatusText(update),
                        style = MaterialTheme.typography.bodySmall,
                        color = updateStatusColor(update),
                    )
                }
                Spacer(Modifier.size(10.dp))
                OutlinedButton(
                    onClick = if (update.hasOpenableUpdate) onOpenUpdate else onCheckUpdate,
                    enabled = update.status != UpdateStatus.CHECKING,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    border = BorderStroke(
                        1.dp,
                        if (update.status == UpdateStatus.AVAILABLE || update.status == UpdateStatus.READY) {
                            BiliPinkStrong
                        } else {
                            BiliLine
                        },
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = updateActionLabel(update),
                        color = if (update.status == UpdateStatus.AVAILABLE || update.status == UpdateStatus.READY) {
                            BiliPinkText
                        } else {
                            BiliText
                        },
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            SettingSwitch(
                title = "自动检查更新",
                description = "启动时检查，每 6 小时最多一次",
                checked = autoCheckUpdates,
                onCheckedChange = onAutoCheckUpdates,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "音频来自 B 站公开接口，仅限本人收藏在线收听，请遵守 B 站用户协议。",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted.copy(alpha = 0.8f),
            )

            Spacer(Modifier.height(18.dp))
            HorizontalDivider(color = BiliLine)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = onDismiss) {
                    Text("完成", color = BiliPinkText)
                }
            }
        }
    }
}

@Composable
private fun AccountCard(
    user: UserInfo,
    demo: Boolean,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onDemo: () -> Unit,
    onExitDemo: () -> Unit,
) {
    Surface(
        color = BiliPanel2,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = BiliElevation.Card,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, BiliLine),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(BiliRadius.Md))
                        .background(if (demo) BiliPink else BiliSurfaceRecessed),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        demo -> Text("♪", color = BiliOnPink, fontWeight = FontWeight.Bold)
                        user.face.isNotBlank() -> AsyncImage(
                            model = user.face,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        else -> Text(
                            text = (user.uname.ifBlank { "B" }).take(1),
                            color = BiliText,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                ) {
                    Text(
                        text = when {
                            demo -> "演示模式"
                            user.loggedIn -> user.uname.ifBlank { "已登录" }
                            else -> "未登录"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            demo -> "本地合成音轨，不需要登录"
                            user.loggedIn && user.vip -> "UID ${user.mid} · 大会员"
                            user.loggedIn -> "UID ${user.mid}"
                            else -> "登录后读取你的收藏夹"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = BiliMuted,
                    )
                }
                when {
                    demo -> OutlinedButton(
                        onClick = onExitDemo,
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        border = BorderStroke(1.dp, BiliLine),
                    ) { Text("退出演示", color = BiliText, fontSize = 12.sp) }
                    user.loggedIn -> OutlinedButton(
                        onClick = onLogout,
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        border = BorderStroke(1.dp, BiliLine),
                    ) { Text("退出登录", color = BiliText, fontSize = 12.sp) }
                    else -> Button(
                        onClick = onLogin,
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BiliPink,
                            contentColor = BiliOnPink,
                        ),
                    ) { Text("登录 B 站", fontSize = 12.sp) }
                }
            }
            if (!user.loggedIn || demo) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (demo) {
                        TextButton(onClick = onLogin) {
                            Text("登录 B 站", color = BiliPinkText, fontSize = 12.sp)
                        }
                    } else {
                        TextButton(onClick = onDemo) {
                            Text("先玩演示模式（无需登录）", color = BiliMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = BiliMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
internal fun BottomSheetDragHandle() {
    Box(
        Modifier
            .padding(vertical = 10.dp)
            .size(width = 36.dp, height = 4.dp)
            .clip(CircleShape)
            .background(BiliLine),
    )
}

private fun updateStatusText(update: UpdateUiState): String = when (update.status) {
    UpdateStatus.IDLE -> "可从 GitHub Releases 获取新版本"
    UpdateStatus.CHECKING -> "正在检查更新…"
    UpdateStatus.NO_RELEASE -> "GitHub 上还没有发布版本"
    UpdateStatus.UP_TO_DATE -> "已是最新版本"
    UpdateStatus.AVAILABLE -> "发现新版本 v${update.update?.version.orEmpty()}"
    UpdateStatus.DOWNLOADING -> "正在下载 ${(update.progress * 100).toInt()}%"
    UpdateStatus.READY -> "更新包已下载，可以安装"
    UpdateStatus.FAILED -> update.error ?: "更新失败"
}

private fun updateActionLabel(update: UpdateUiState): String = when (update.status) {
    UpdateStatus.IDLE -> "检查更新"
    UpdateStatus.CHECKING -> "检查中"
    UpdateStatus.NO_RELEASE, UpdateStatus.UP_TO_DATE -> "重新检查"
    UpdateStatus.AVAILABLE -> "查看更新"
    UpdateStatus.DOWNLOADING -> "查看进度"
    UpdateStatus.READY -> "安装更新"
    UpdateStatus.FAILED -> if (update.update != null) "查看" else "重试"
}

@Composable
private fun updateStatusColor(update: UpdateUiState): Color = when (update.status) {
    UpdateStatus.AVAILABLE,
    UpdateStatus.DOWNLOADING,
    UpdateStatus.READY,
    -> BiliPinkText
    UpdateStatus.FAILED -> BiliDanger
    else -> BiliMuted
}
