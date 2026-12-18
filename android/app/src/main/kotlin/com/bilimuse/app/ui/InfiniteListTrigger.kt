package com.bilimuse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.request.ImageRequest
import coil.size.Scale
import com.bilimuse.app.data.TrackItem
import kotlinx.coroutines.flow.distinctUntilChanged

internal const val DEFAULT_PREFETCH_BUFFER = 10

/**
 * 判断当前滚动位置是否应该提前加载下一页。
 *
 * 提前量取「固定缓冲条数」和「当前可见条数」的较大值，这样：
 * - 正常列表会在距离末尾约一屏时开始后台预取；
 * - 大屏 / 横屏一屏能放下更多条时，仍能保证在触底前完成预取；
 * - 首屏不够一屏（例如失效稿件被过滤）时，第一条数据可见就会触发补页。
 */
internal fun shouldPrefetchNextPage(
    lastVisibleIndex: Int,
    visibleCount: Int,
    dataItemCount: Int,
    headerCount: Int = 0,
    hasMore: Boolean,
    loadingMore: Boolean,
    hasError: Boolean,
    prefetchBuffer: Int = DEFAULT_PREFETCH_BUFFER,
): Boolean {
    if (!hasMore || loadingMore || hasError || dataItemCount <= 0) return false
    if (lastVisibleIndex < 0) return false
    val lastVisibleDataIndex = (lastVisibleIndex - headerCount).coerceAtMost(dataItemCount - 1)
    if (lastVisibleDataIndex < 0) return false
    val dynamicBuffer = maxOf(prefetchBuffer, visibleCount)
    val threshold = (dataItemCount - 1 - dynamicBuffer).coerceAtLeast(0)
    return lastVisibleDataIndex >= threshold
}

/**
 * 监听 LazyListState 的滚动位置，在接近末尾时自动触发 [onLoadMore]。
 *
 * 只在条件从 false 变为 true 时触发；加载中、出错时条件为 false，
 * 因此不会重复请求，首屏过短时也会在每次加载完成后继续补页。
 */
@Composable
internal fun AutoLoadMoreEffect(
    listState: LazyListState,
    dataItemCount: Int,
    hasMore: Boolean,
    loadingMore: Boolean,
    hasError: Boolean,
    onLoadMore: () -> Unit,
    headerCount: Int = 0,
    prefetchBuffer: Int = DEFAULT_PREFETCH_BUFFER,
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    val currentDataItemCount by rememberUpdatedState(dataItemCount)
    val currentHasMore by rememberUpdatedState(hasMore)
    val currentLoadingMore by rememberUpdatedState(loadingMore)
    val currentHasError by rememberUpdatedState(hasError)
    val currentHeaderCount by rememberUpdatedState(headerCount)
    val currentPrefetchBuffer by rememberUpdatedState(prefetchBuffer)

    LaunchedEffect(listState) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            shouldPrefetchNextPage(
                lastVisibleIndex = visible.lastOrNull()?.index ?: -1,
                visibleCount = visible.size,
                dataItemCount = currentDataItemCount,
                headerCount = currentHeaderCount,
                hasMore = currentHasMore,
                loadingMore = currentLoadingMore,
                hasError = currentHasError,
                prefetchBuffer = currentPrefetchBuffer,
            )
        }
            .distinctUntilChanged()
            .collect { shouldLoad ->
                if (shouldLoad) currentOnLoadMore()
            }
    }
}

/**
 * 向下滚动时把视口下方约 [prefetchCount] 条曲目的封面提前塞进 Coil 内存缓存，
 * 减少快速滑动时封面晚到造成的空白。
 */
@Composable
internal fun CoverPrefetchEffect(
    listState: LazyListState,
    items: List<TrackItem>,
    coverSize: Dp,
    prefetchCount: Int = DEFAULT_PREFETCH_BUFFER,
    headerCount: Int = 0,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = with(density) { coverSize.roundToPx() }.coerceAtLeast(1)
    val currentItems by rememberUpdatedState(items)
    val currentPrefetchCount by rememberUpdatedState(prefetchCount)
    val currentHeaderCount by rememberUpdatedState(headerCount)
    val prefetched = remember(sizePx) { HashSet<String>() }

    LaunchedEffect(listState, sizePx) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            val lastVisible = visible.lastOrNull()?.index ?: -1
            lastVisible to currentItems.size
        }
            .distinctUntilChanged()
            .collect { (lastVisible, _) ->
                val list = currentItems
                if (lastVisible < 0 || list.isEmpty()) return@collect
                val lastVisibleDataIndex = lastVisible - currentHeaderCount
                val start = (lastVisibleDataIndex + 1).coerceAtLeast(0)
                val end = (start + currentPrefetchCount).coerceAtMost(list.size)
                if (start >= end) return@collect
                val loader = Coil.imageLoader(context)
                for (index in start until end) {
                    val cover = list[index].cover
                    if (cover.isBlank() || !prefetched.add(cover)) continue
                    val request = ImageRequest.Builder(context)
                        .data(cover)
                        .size(sizePx, sizePx)
                        .scale(Scale.FILL)
                        .build()
                    loader.enqueue(request)
                }
            }
    }
}

/**
 * 分页列表底部占位：固定最小高度，避免按钮闪现或列表底部跳动。
 * 失败时给出行内重试，正常有更多页时只在加载中显示轻量转圈。
 */
@Composable
internal fun AutoLoadFooter(
    hasMore: Boolean,
    loadingMore: Boolean,
    error: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    endText: String? = null,
) {
    when {
        error != null -> Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = BiliDanger,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            TextButton(
                onClick = onRetry,
                enabled = !loadingMore,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("重试", color = BiliPinkText, fontSize = 12.sp)
            }
        }
        hasMore -> Box(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (loadingMore) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = BiliMuted,
                    strokeWidth = 2.dp,
                )
            }
        }
        endText != null -> Box(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = endText,
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
        }
    }
}
