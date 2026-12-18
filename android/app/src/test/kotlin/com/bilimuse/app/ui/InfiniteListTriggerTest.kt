package com.bilimuse.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InfiniteListTriggerTest {

    @Test
    fun doesNotTriggerWhenOutsidePrefetchBuffer() {
        val shouldLoad = shouldPrefetchNextPage(
            lastVisibleIndex = 5,
            visibleCount = 6,
            dataItemCount = 100,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertFalse(shouldLoad)
    }

    @Test
    fun triggersWhenLastVisibleItemEntersPrefetchBuffer() {
        val atThreshold = shouldPrefetchNextPage(
            lastVisibleIndex = 89,
            visibleCount = 6,
            dataItemCount = 100,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )
        val justBeforeThreshold = shouldPrefetchNextPage(
            lastVisibleIndex = 88,
            visibleCount = 6,
            dataItemCount = 100,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertTrue(atThreshold)
        assertFalse(justBeforeThreshold)
    }

    @Test
    fun expandsBufferWhenViewportShowsMoreThanPrefetchBuffer() {
        val insideExpandedBuffer = shouldPrefetchNextPage(
            lastVisibleIndex = 84,
            visibleCount = 15,
            dataItemCount = 100,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )
        val outsideExpandedBuffer = shouldPrefetchNextPage(
            lastVisibleIndex = 83,
            visibleCount = 15,
            dataItemCount = 100,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertTrue(insideExpandedBuffer)
        assertFalse(outsideExpandedBuffer)
    }

    @Test
    fun triggersImmediatelyForShortListThatCannotFillViewport() {
        val shouldLoad = shouldPrefetchNextPage(
            lastVisibleIndex = 4,
            visibleCount = 5,
            dataItemCount = 5,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertTrue(shouldLoad)
    }

    @Test
    fun doesNotTriggerWhenNoMorePagesOrAlreadyLoadingOrFailedOrEmpty() {
        assertFalse(
            shouldPrefetchNextPage(
                lastVisibleIndex = 9,
                visibleCount = 10,
                dataItemCount = 10,
                hasMore = false,
                loadingMore = false,
                hasError = false,
            ),
        )
        assertFalse(
            shouldPrefetchNextPage(
                lastVisibleIndex = 9,
                visibleCount = 10,
                dataItemCount = 10,
                hasMore = true,
                loadingMore = true,
                hasError = false,
            ),
        )
        assertFalse(
            shouldPrefetchNextPage(
                lastVisibleIndex = 9,
                visibleCount = 10,
                dataItemCount = 10,
                hasMore = true,
                loadingMore = false,
                hasError = true,
            ),
        )
        assertFalse(
            shouldPrefetchNextPage(
                lastVisibleIndex = 0,
                visibleCount = 1,
                dataItemCount = 0,
                hasMore = true,
                loadingMore = false,
                hasError = false,
            ),
        )
        assertFalse(
            shouldPrefetchNextPage(
                lastVisibleIndex = -1,
                visibleCount = 0,
                dataItemCount = 10,
                hasMore = true,
                loadingMore = false,
                hasError = false,
            ),
        )
    }

    @Test
    fun accountsForHeaderOffset() {
        val headerAndThreshold = shouldPrefetchNextPage(
            lastVisibleIndex = 40,
            visibleCount = 6,
            dataItemCount = 50,
            headerCount = 1,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )
        val headerAndBeforeThreshold = shouldPrefetchNextPage(
            lastVisibleIndex = 39,
            visibleCount = 6,
            dataItemCount = 50,
            headerCount = 1,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )
        val headerOnly = shouldPrefetchNextPage(
            lastVisibleIndex = 0,
            visibleCount = 1,
            dataItemCount = 50,
            headerCount = 1,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertTrue(headerAndThreshold)
        assertFalse(headerAndBeforeThreshold)
        assertFalse(headerOnly)
    }

    @Test
    fun clampsLastVisibleIndexIncludingFooterToLastDataItem() {
        val shouldLoad = shouldPrefetchNextPage(
            lastVisibleIndex = 60,
            visibleCount = 6,
            dataItemCount = 50,
            hasMore = true,
            loadingMore = false,
            hasError = false,
        )

        assertTrue(shouldLoad)
    }
}
