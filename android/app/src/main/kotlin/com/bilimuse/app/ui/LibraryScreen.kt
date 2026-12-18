package com.bilimuse.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import coil.compose.AsyncImage
import com.bilimuse.app.LibraryUiState
import com.bilimuse.app.data.Folder
import com.bilimuse.app.data.TrackItem
import com.bilimuse.app.data.UserInfo
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    player: PlayerUiState,
    onFolderClick: (Folder) -> Unit,
    onSearchChange: (String) -> Unit,
    onPlay: (Int) -> Unit,
    onTogglePlay: () -> Unit = {},
    onAccountClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onManageFolders: () -> Unit,
    onLoginClick: () -> Unit,
    onDemoClick: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenBiliSearch: () -> Unit = {},
    onRemoveTracks: (List<TrackItem>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var folderPickerOpen by rememberSaveable { mutableStateOf(false) }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var selectedBvids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingRemove by remember { mutableStateOf<List<TrackItem>>(emptyList()) }
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(searchOpen) {
        if (searchOpen) focusRequester.requestFocus()
    }
    LaunchedEffect(state.folders.isEmpty()) {
        if (state.folders.isEmpty()) folderPickerOpen = false
    }
    LaunchedEffect(state.selectedFolderId) {
        editMode = false
        selectedBvids = emptySet()
    }
    LaunchedEffect(state.tracks) {
        val currentIds = state.tracks.map { it.bvid }.toSet()
        selectedBvids = selectedBvids.intersect(currentIds)
        if (state.tracks.isEmpty()) editMode = false
    }
    androidx.activity.compose.BackHandler(enabled = editMode) {
        editMode = false
        selectedBvids = emptySet()
    }
    androidx.activity.compose.BackHandler(enabled = searchOpen && !editMode) {
        searchOpen = false
        onSearchChange("")
    }
    LaunchedEffect(state.selectedFolderId, state.search, state.tracks.firstOrNull()?.bvid) {
        if (state.tracks.isNotEmpty()) listState.scrollToItem(0)
    }

    Column(modifier.fillMaxSize()) {
        LibraryTopBar(
            user = state.user,
            demo = state.demo,
            searchOpen = searchOpen,
            onOpenBiliSearch = onOpenBiliSearch,
            onSearchToggle = {
                searchOpen = !searchOpen
                if (!searchOpen) onSearchChange("")
            },
            onAccountClick = onAccountClick,
            onSettingsClick = onSettingsClick,
        )

        AnimatedVisibility(
            visible = searchOpen,
            enter = fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                expandVertically(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)),
            exit = fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)) +
                shrinkVertically(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
        ) {
            OutlinedTextField(
                value = state.search,
                onValueChange = onSearchChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .focusRequester(focusRequester),
                placeholder = { Text("在收藏夹内搜索…", color = BiliMuted) },
                singleLine = true,
                shape = RoundedCornerShape(BiliRadius.Sm),
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = BiliMuted)
                },
                trailingIcon = {
                    AnimatedVisibility(
                        visible = state.search.isNotEmpty(),
                        enter = fadeIn(motion.tween(MotionTokens.Fast)),
                        exit = fadeOut(motion.tween(MotionTokens.Fast)),
                    ) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Filled.Clear, contentDescription = "清空", tint = BiliMuted)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = BiliPinkStrong,
                    unfocusedBorderColor = BiliLine,
                    focusedContainerColor = BiliPanel,
                    unfocusedContainerColor = BiliPanel,
                    cursorColor = BiliPinkStrong,
                ),
            )
        }

        if (state.folders.isNotEmpty()) {
            FolderTabBar(
                folders = state.folders,
                selectedId = state.selectedFolderId,
                playingFolderId = if (player.bvid.isNotEmpty()) state.playingFolderId else null,
                pickerOpen = folderPickerOpen,
                onFolderClick = { folder ->
                    if (folder.id == state.selectedFolderId) {
                        if (state.error != null) {
                            onRetry()
                        } else if (
                            listState.firstVisibleItemIndex > 0 ||
                            listState.firstVisibleItemScrollOffset > 0
                        ) {
                            scope.launch {
                                if (motion.enabled) listState.animateScrollToItem(0)
                                else listState.scrollToItem(0)
                            }
                        }
                    } else {
                        onFolderClick(folder)
                    }
                },
                onOpenPicker = { folderPickerOpen = true },
                modifier = Modifier.staggerIn(index = 1, distance = 6.dp),
            )
        }

        FolderHeader(
            state = state,
            editMode = editMode,
            onToggleEdit = {
                editMode = !editMode
                selectedBvids = emptySet()
            },
            onManageFolders = onManageFolders,
        )

        AnimatedVisibility(
            visible = editMode,
            enter = fadeIn(motion.tween(MotionTokens.Fast)) +
                expandVertically(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)),
            exit = fadeOut(motion.tween(MotionTokens.Fast)) +
                shrinkVertically(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
        ) {
            EditActionBar(
                selectedCount = selectedBvids.size,
                totalCount = state.tracks.size,
                removing = state.removingFav,
                onToggleSelectAll = {
                    selectedBvids = if (selectedBvids.size == state.tracks.size) {
                        emptySet()
                    } else {
                        state.tracks.map { it.bvid }.toSet()
                    }
                },
                onRemoveSelected = {
                    pendingRemove = state.tracks.filter { it.bvid in selectedBvids }
                },
                onDone = {
                    editMode = false
                    selectedBvids = emptySet()
                },
            )
        }

        Box(Modifier.weight(1f)) {
            val stage = when {
                state.loading -> 0
                state.loadingTracks && state.tracks.isEmpty() -> 1
                state.tracks.isEmpty() -> 2
                else -> 3
            }
            AnimatedContent(
                targetState = stage to state.selectedFolderId,
                transitionSpec = {
                    val dir = folderSwitchDirection(
                        folders = state.folders,
                        previousId = initialState.second,
                        currentId = targetState.second,
                    )
                    if (dir != 0) {
                        (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                            slideInHorizontally(
                                initialOffsetX = { if (dir > 0) it / 16 else -it / 16 },
                                animationSpec = motion.tween(
                                    MotionTokens.Base,
                                    easing = MotionEase.OutQuart,
                                ),
                            )).togetherWith(
                            fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)) +
                                slideOutHorizontally(
                                    targetOffsetX = { if (dir > 0) -it / 24 else it / 24 },
                                    animationSpec = motion.tween(
                                        MotionTokens.Fast,
                                        easing = MotionEase.In,
                                    ),
                                ),
                        )
                    } else {
                        (fadeIn(motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart)) +
                            slideInVertically(
                                initialOffsetY = { 12 },
                                animationSpec = motion.tween(
                                    MotionTokens.Base,
                                    easing = MotionEase.OutQuart,
                                ),
                            )).togetherWith(
                            fadeOut(motion.tween(MotionTokens.Fast, easing = MotionEase.In)),
                        )
                    }
                },
                label = "library-stage",
                modifier = Modifier.fillMaxSize(),
            ) { (currentStage, _) ->
                when (currentStage) {
                    0 -> LoadingBox()
                    1 -> LoadingList()
                    2 -> EmptyOrError(
                        state = state,
                        onLogin = onLoginClick,
                        onDemo = onDemoClick,
                        onRetry = onRetry,
                        onManageFolders = onManageFolders,
                        onClearSearch = { onSearchChange("") },
                    )
                    else -> TrackList(
                        state = state,
                        player = player,
                        listState = listState,
                        editMode = editMode,
                        selectedBvids = selectedBvids,
                        onPlay = onPlay,
                        onTogglePlay = onTogglePlay,
                        onToggleSelect = { bvid ->
                            selectedBvids = if (bvid in selectedBvids) {
                                selectedBvids - bvid
                            } else {
                                selectedBvids + bvid
                            }
                        },
                        onRequestRemove = { item -> pendingRemove = listOf(item) },
                        onLoadMore = onLoadMore,
                    )
                }
            }
        }
    }

    if (pendingRemove.isNotEmpty()) {
        RemoveConfirmDialog(
            items = pendingRemove,
            onConfirm = {
                val targets = pendingRemove
                pendingRemove = emptyList()
                onRemoveTracks(targets)
            },
            onDismiss = { pendingRemove = emptyList() },
        )
    }

    if (folderPickerOpen && state.folders.isNotEmpty()) {
        FolderPickerSheet(
            folders = state.folders,
            allFolderCount = state.allFolders.size,
            selectedId = state.selectedFolderId,
            playingFolderId = if (player.bvid.isNotEmpty()) state.playingFolderId else null,
            isPlaying = player.isPlaying,
            onSelect = { folder ->
                folderPickerOpen = false
                if (folder.id == state.selectedFolderId) {
                    if (state.error != null) onRetry()
                } else {
                    onFolderClick(folder)
                }
            },
            onManageFolders = onManageFolders,
            onDismiss = { folderPickerOpen = false },
        )
    }
}

@Composable
private fun LibraryTopBar(
    user: UserInfo,
    demo: Boolean,
    searchOpen: Boolean,
    onOpenBiliSearch: () -> Unit,
    onSearchToggle: () -> Unit,
    onAccountClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    val motion = LocalMotion.current
    Row(
        Modifier
            .fillMaxWidth()
            .staggerIn(index = 0, distance = 7.dp)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.staggerIn(index = 0, distance = 0.dp, scaleFrom = 0.82f)) {
            BrandLogo(38.dp)
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 10.dp),
        ) {
            Text("BiliMuse", style = MaterialTheme.typography.titleLarge)
            Text(
                text = when {
                    demo -> "演示模式 · 无需登录"
                    !user.loggedIn -> "把收藏夹变成歌单"
                    user.vip -> "${user.uname.ifBlank { "大会员" }} · 大会员"
                    else -> user.uname.ifBlank { "已登录" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(
            onClick = onOpenBiliSearch,
            shape = RoundedCornerShape(BiliRadius.Sm),
            border = BorderStroke(1.dp, BiliLine),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            modifier = Modifier
                .padding(end = 2.dp)
                .height(30.dp),
        ) {
            Text("搜全站", color = BiliText, fontSize = 11.sp)
        }
        MotionIconButton(
            onClick = onSearchToggle,
            contentDescription = if (searchOpen) "关闭搜索" else "搜索",
            tint = if (searchOpen) BiliPinkText else BiliText,
        ) {
            AnimatedContent(
                targetState = searchOpen,
                transitionSpec = {
                    fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                        fadeOut(motion.tween(MotionTokens.Fast)),
                    )
                },
                label = "search-glyph",
            ) { open ->
                Icon(
                    imageVector = if (open) Icons.Filled.Close else Icons.Filled.Search,
                    contentDescription = null,
                    tint = if (open) BiliPinkText else BiliText,
                )
            }
        }
        MotionIconButton(
            onClick = onSettingsClick,
            contentDescription = "设置",
            tint = BiliText,
        ) {
            Icon(Icons.Filled.Settings, contentDescription = null, tint = BiliText)
        }
        AccountAvatar(user = user, demo = demo, onClick = onAccountClick)
    }
}

@Composable
private fun AccountAvatar(user: UserInfo, demo: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .padding(start = 2.dp, end = 4.dp)
            .size(36.dp)
            .pressScale(interactionSource, pressedScale = 0.88f)
            .clip(RoundedCornerShape(BiliRadius.Sm))
            .background(if (demo) BiliPink else BiliPanel2)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        when {
            demo -> Text("♪", color = BiliOnPink, fontWeight = FontWeight.Bold)
            user.face.isNotBlank() -> AsyncImage(
                model = user.face,
                contentDescription = "账号",
                modifier = Modifier.fillMaxSize(),
            )
            user.loggedIn -> Text(
                text = (user.uname.ifBlank { "B" }).take(1),
                color = BiliText,
                fontWeight = FontWeight.SemiBold,
            )
            else -> Icon(Icons.Filled.Person, contentDescription = "登录", tint = BiliMuted)
        }
    }
}

@Composable
private fun FolderHeader(
    state: LibraryUiState,
    editMode: Boolean,
    onToggleEdit: () -> Unit,
    onManageFolders: () -> Unit,
) {
    val motion = LocalMotion.current
    val hasFolders = state.folders.isNotEmpty()
    val subtitle = when {
        state.loadingTracks -> "正在加载…"
        state.search.isNotBlank() -> "${state.tracks.size} 个搜索结果"
        state.demo -> "本地合成音轨 · 每条连接限速 320 KB/s"
        state.total > 0 -> "${state.total} 个视频 · 点击任意一行播放"
        else -> "选择一个收藏夹"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .staggerIn(index = 2, distance = 8.dp)
            .padding(
                start = 16.dp,
                end = if (hasFolders) 8.dp else 16.dp,
                top = if (hasFolders) 4.dp else 8.dp,
                bottom = if (hasFolders) 4.dp else 8.dp,
            ),
        verticalAlignment = if (hasFolders) Alignment.CenterVertically else Alignment.Bottom,
    ) {
        if (hasFolders) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = "tnum",
                ),
                color = BiliMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            val title = state.folderTitle.ifBlank {
                if (state.demo) "演示 · 合成器浪潮" else "我的收藏夹"
            }
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = title,
                    transitionSpec = {
                        fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                            fadeOut(motion.tween(MotionTokens.Fast)),
                        )
                    },
                    label = "folder-title",
                ) { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    color = BiliMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AnimatedVisibility(
            visible = (state.user.loggedIn || state.demo) && state.selectedFolderId != null && state.tracks.isNotEmpty(),
            enter = fadeIn(motion.tween(200)),
            exit = fadeOut(motion.tween(120)),
        ) {
            TextButton(
                onClick = onToggleEdit,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    text = if (editMode) "完成" else "编辑",
                    color = if (editMode) BiliPinkText else BiliText2,
                    fontSize = 12.sp,
                )
            }
        }
        AnimatedVisibility(
            visible = state.user.loggedIn || state.demo,
            enter = fadeIn(motion.tween(200)) + scaleIn(
                initialScale = 0.9f,
                animationSpec = motion.tween(260, easing = MotionEase.OutExpo),
            ),
            exit = fadeOut(motion.tween(120)),
        ) {
            TextButton(
                onClick = onManageFolders,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("管理收藏夹", color = BiliPinkText, fontSize = 12.sp)
            }
        }
        AnimatedVisibility(
            visible = state.demo,
            enter = fadeIn(motion.tween(220)) + scaleIn(
                initialScale = 0.86f,
                animationSpec = motion.spring(dampingRatio = 0.6f, stiffness = 600f),
            ),
            exit = fadeOut(motion.tween(120)) + scaleOut(targetScale = 0.86f),
        ) {
            InfoChip("演示模式", BiliMuted)
        }
    }
}

@Composable
private fun LoadingBox() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = BiliMuted, strokeWidth = 2.dp)
    }
}

@Composable
private fun LoadingList() {
    Column(Modifier.fillMaxSize()) {
        repeat(7) { index ->
            Box(Modifier.staggerIn(index = index, distance = 8.dp)) {
                SkeletonRow()
            }
        }
    }
}

@Composable
private fun EmptyOrError(
    state: LibraryUiState,
    onLogin: () -> Unit,
    onDemo: () -> Unit,
    onRetry: () -> Unit,
    onManageFolders: () -> Unit,
    onClearSearch: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .staggerIn(index = 0, distance = 10.dp)
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
            if (state.error != null) {
                Text("加载失败", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onRetry,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = BiliOnPink,
                    ),
                ) { Text("重试") }
            } else if (!state.user.loggedIn && !state.demo) {
                BrandLogo(68.dp)
                Spacer(Modifier.height(18.dp))
                Text("登录 B 站，把收藏夹变成歌单", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "扫码，或使用账号密码 / 手机验证码；登录态只保存在本机",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onLogin,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = BiliOnPink,
                    ),
                    modifier = Modifier.fillMaxWidth(0.7f),
                ) { Text("登录 B 站") }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onDemo,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    modifier = Modifier.fillMaxWidth(0.7f),
                    border = BorderStroke(1.dp, BiliLine),
                ) { Text("先玩演示模式", color = BiliText) }
            } else if (state.allFolders.isNotEmpty() && state.folders.isEmpty()) {
                Text("所有收藏夹已隐藏", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "隐藏只影响本机列表，B 站上的收藏不受影响。",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onManageFolders,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BiliPink,
                        contentColor = BiliOnPink,
                    ),
                ) { Text("管理收藏夹") }
            } else if (state.search.isNotBlank()) {
                Text("没有找到「${state.search}」", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "试试更短的关键词",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onClearSearch,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    border = BorderStroke(1.dp, BiliLine),
                ) { Text("清空搜索", color = BiliText) }
            } else if (state.demo) {
                Text("演示音频准备中…", style = MaterialTheme.typography.bodyMedium, color = BiliMuted)
                Spacer(Modifier.height(12.dp))
                CircularProgressIndicator(color = BiliMuted, strokeWidth = 2.dp)
            } else {
                Text("这里还没有内容", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "换一个收藏夹，或者去 B 站收藏一些视频",
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
            }
    }
}

@Composable
private fun TrackList(
    state: LibraryUiState,
    player: PlayerUiState,
    listState: androidx.compose.foundation.lazy.LazyListState,
    editMode: Boolean,
    selectedBvids: Set<String>,
    onPlay: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleSelect: (String) -> Unit,
    onRequestRemove: (TrackItem) -> Unit,
    onLoadMore: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics()
    AutoLoadMoreEffect(
        listState = listState,
        dataItemCount = state.tracks.size,
        hasMore = state.hasMore,
        loadingMore = state.loadingMore,
        hasError = state.loadMoreError != null,
        onLoadMore = onLoadMore,
        headerCount = if (state.error != null) 1 else 0,
        prefetchBuffer = 10,
    )
    CoverPrefetchEffect(
        listState = listState,
        items = state.tracks,
        coverSize = 48.dp,
        headerCount = if (state.error != null) 1 else 0,
    )
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
    ) {
        if (state.error != null) {
            item {
                Text(
                    text = state.error,
                    color = BiliDanger,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        itemsIndexed(state.tracks, key = { _, item -> item.bvid }) { index, item ->
            val isCurrent = player.bvid == item.bvid
            val resolving = state.resolvingBvid == item.bvid
            val isSelected = editMode && item.bvid in selectedBvids
            TrackRow(
                item = item,
                isCurrent = isCurrent,
                isPlaying = isCurrent && player.isPlaying,
                resolving = resolving,
                editMode = editMode,
                selected = isSelected,
                canEdit = state.selectedFolderId != null,
                onClick = {
                    haptics.tick()
                    if (editMode) {
                        onToggleSelect(item.bvid)
                    } else if (isCurrent && !resolving) {
                        onTogglePlay()
                    } else {
                        onPlay(index)
                    }
                },
                onRemove = { onRequestRemove(item) },
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = null,
                        placementSpec = motion.spring(dampingRatio = 0.84f, stiffness = 420f),
                        fadeOutSpec = null,
                    )
                    .then(
                        if (index < 14) {
                            Modifier.staggerIn(
                                index = index,
                                distance = 9.dp,
                                key = item.bvid,
                            )
                        } else {
                            Modifier
                        },
                    ),
            )
        }
        item(key = "library-load-more-footer") {
            AutoLoadFooter(
                hasMore = state.hasMore,
                loadingMore = state.loadingMore,
                error = state.loadMoreError,
                onRetry = onLoadMore,
                endText = if (!state.hasMore && state.page > 1) {
                    "已加载全部 ${state.tracks.size} 个视频"
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun TrackRow(
    item: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    resolving: Boolean,
    editMode: Boolean,
    selected: Boolean,
    canEdit: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    val background by animateColorAsState(
        targetValue = if (isCurrent || selected) BiliSelected else Color.Transparent,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "track-background",
    )
    val titleColor by animateColorAsState(
        targetValue = BiliText,
        animationSpec = motion.tween(MotionTokens.Fast),
        label = "track-title",
    )
    val accentLine by animateFloatAsState(
        targetValue = if (isCurrent) 1f else 0f,
        animationSpec = motion.tween(MotionTokens.Base, easing = MotionEase.OutQuart),
        label = "track-accent",
    )
    val accentColor = BiliPinkStrong
    val lineSoftColor = BiliLineSoft
    val trailing = when {
        resolving -> 1
        isCurrent -> 2
        else -> 0
    }
    val rowShape = RoundedCornerShape(BiliRadius.Md)
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(background)
                .drawBehind {
                    if (!isCurrent && !selected) {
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
                    onClick = onClick,
                )
                .pressScale(interactionSource, pressedScale = 0.99f)
                .padding(start = 14.dp, end = if (editMode || !canEdit) 12.dp else 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        if (editMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onClick() },
                colors = CheckboxDefaults.colors(
                    checkedColor = BiliPink,
                    uncheckedColor = BiliLineStrong,
                    checkmarkColor = BiliOnPink,
                ),
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        CoverArt(
            item.cover,
            48.dp,
            BiliRadius.Xs,
        )
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = item.title.ifBlank { "未命名视频" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = buildString {
                    append(item.upper.ifBlank { "B站收藏夹" })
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
            targetState = trailing,
            transitionSpec = {
                fadeIn(motion.tween(MotionTokens.Fast)).togetherWith(
                    fadeOut(motion.tween(MotionTokens.Fast)),
                )
            },
            label = "track-trailing",
        ) { trailingState ->
            when (trailingState) {
                1 -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = BiliMuted,
                    strokeWidth = 2.dp,
                )
                2 -> Box(Modifier.size(18.dp)) { PlayingBars(isPlaying) }
                else -> Spacer(Modifier.size(18.dp))
            }
        }
        if (!editMode && canEdit) {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "更多操作",
                        tint = BiliMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    modifier = Modifier.background(BiliPanel2),
                ) {
                    DropdownMenuItem(
                        text = { Text("从收藏夹移除", color = BiliDanger) },
                        onClick = {
                            menuOpen = false
                            onRemove()
                        },
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun EditActionBar(
    selectedCount: Int,
    totalCount: Int,
    removing: Boolean,
    onToggleSelectAll: () -> Unit,
    onRemoveSelected: () -> Unit,
    onDone: () -> Unit,
) {
    Surface(
        color = BiliPanel,
        shape = RoundedCornerShape(BiliRadius.Md),
        shadowElevation = BiliElevation.Card,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, BiliLine),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onToggleSelectAll,
                    enabled = totalCount > 0 && !removing,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = if (totalCount > 0 && selectedCount == totalCount) "取消全选" else "全选",
                        color = BiliText2,
                        fontSize = 12.sp,
                    )
                }
                Text(
                    text = "已选 $selectedCount 项",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = BiliMuted,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp),
                )
                OutlinedButton(
                    onClick = onRemoveSelected,
                    enabled = selectedCount > 0 && !removing,
                    shape = RoundedCornerShape(BiliRadius.Sm),
                    border = BorderStroke(
                        1.dp,
                        if (selectedCount > 0 && !removing) BiliDanger else BiliLine,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp),
                ) {
                    Text(
                        text = if (removing) "移除中…" else "移除",
                        color = if (selectedCount > 0 && !removing) BiliDanger else BiliMuted,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = onDone,
                    enabled = !removing,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("完成", color = BiliPinkText, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun RemoveConfirmDialog(
    items: List<TrackItem>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = if (items.size == 1) {
        "从收藏夹移除视频"
    } else {
        "移除选中的 ${items.size} 个视频"
    }
    val message = if (items.size == 1) {
        "确定将「${items.first().title.ifBlank { items.first().bvid }}」从当前收藏夹中移除吗？该操作会同步修改你的 B 站收藏夹。"
    } else {
        "确定将这 ${items.size} 个视频从当前收藏夹中移除吗？该操作会同步修改你的 B 站收藏夹。"
    }
    MotionDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp),
            color = BiliPanel2,
            shape = RoundedCornerShape(BiliRadius.Dialog),
            shadowElevation = BiliElevation.Dialog,
            tonalElevation = 0.dp,
            border = BorderStroke(1.dp, BiliLine),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = BiliText)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliText2,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("取消", color = BiliMuted)
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        border = BorderStroke(1.dp, BiliDanger),
                    ) {
                        Text("确认移除", color = BiliDanger)
                    }
                }
            }
        }
    }
}
