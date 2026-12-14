package com.bilimuse.app.ui

import com.bilimuse.app.data.Folder
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderBarMathTest {
    @Test
    fun `centerScrollTargetPx 将中间标签居中到可视区域`() {
        // 标签 [400, 520]，中心 460；视口宽 360，居中目标 460 - 180 = 280
        val target = centerScrollTargetPx(
            itemLeftPx = 400,
            itemWidthPx = 120,
            viewportWidthPx = 360,
            maxScrollPx = 600,
        )
        assertEquals(280, target)
    }

    @Test
    fun `centerScrollTargetPx 靠近起点时钳位到 0`() {
        val target = centerScrollTargetPx(
            itemLeftPx = 12,
            itemWidthPx = 100,
            viewportWidthPx = 360,
            maxScrollPx = 600,
        )
        assertEquals(0, target)
    }

    @Test
    fun `centerScrollTargetPx 靠近终点时钳位到 maxScrollPx`() {
        val target = centerScrollTargetPx(
            itemLeftPx = 860,
            itemWidthPx = 100,
            viewportWidthPx = 360,
            maxScrollPx = 600,
        )
        assertEquals(600, target)
    }

    @Test
    fun `centerScrollTargetPx 在未溢出或无效视口时返回 0`() {
        assertEquals(
            0,
            centerScrollTargetPx(
                itemLeftPx = 120,
                itemWidthPx = 80,
                viewportWidthPx = 360,
                maxScrollPx = 0,
            ),
        )
        assertEquals(
            0,
            centerScrollTargetPx(
                itemLeftPx = 120,
                itemWidthPx = 80,
                viewportWidthPx = 360,
                maxScrollPx = -20,
            ),
        )
        assertEquals(
            0,
            centerScrollTargetPx(
                itemLeftPx = 120,
                itemWidthPx = 80,
                viewportWidthPx = 0,
                maxScrollPx = 400,
            ),
        )
    }

    @Test
    fun `folderSwitchDirection 正确识别向后与向前切换方向`() {
        val folders = listOf(
            Folder(id = 10L, title = "默认收藏夹", count = 20),
            Folder(id = 20L, title = "VOCALOID", count = 45),
            Folder(id = 30L, title = "纯音乐", count = 12),
        )

        assertEquals(1, folderSwitchDirection(folders, previousId = 10L, currentId = 30L))
        assertEquals(-1, folderSwitchDirection(folders, previousId = 30L, currentId = 10L))
    }

    @Test
    fun `folderSwitchDirection 在同夹或缺失编号时返回 0`() {
        val folders = listOf(
            Folder(id = 10L, title = "默认收藏夹", count = 20),
            Folder(id = 20L, title = "VOCALOID", count = 45),
        )

        assertEquals(0, folderSwitchDirection(folders, previousId = 10L, currentId = 10L))
        assertEquals(0, folderSwitchDirection(folders, previousId = null, currentId = 20L))
        assertEquals(0, folderSwitchDirection(folders, previousId = 10L, currentId = null))
        assertEquals(0, folderSwitchDirection(folders, previousId = 10L, currentId = 999L))
        assertEquals(0, folderSwitchDirection(folders, previousId = 999L, currentId = 20L))
    }
}
