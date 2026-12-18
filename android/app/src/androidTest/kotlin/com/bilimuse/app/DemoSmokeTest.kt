package com.bilimuse.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DemoSmokeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val notifications: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) {
            GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            GrantPermissionRule.grant()
        }

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun launchDemo() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_DEMO, true)
        }
        scenario = ActivityScenario.launch(intent)
        waitForText("演示 · 合成器浪潮")
        waitForText("夜航星 (Demo)")
    }

    @After
    fun close() {
        scenario.close()
    }

    @Test
    fun demoPlaybackQueueLyricsAndThemes() {
        compose.onNode(hasText("夜航星 (Demo)") and hasClickAction()).performClick()
        compose.waitUntil(120_000) { exists(hasTestTag("mini-player")) }

        compose.onNodeWithTag("mini-player").performClick()
        waitForText("正在播放")

        compose.onNodeWithContentDescription("播放队列", substring = true).performClick()
        waitForText("播放队列")
        compose.onNode(
            hasText("城市霓虹 (Demo)") and
                hasAnyAncestor(hasTestTag("queue-sheet")) and
                hasClickAction(),
        ).performClick()
        waitForText("02 / 03")
        compose.onNodeWithContentDescription("关闭播放队列").performClick()

        compose.onNodeWithContentDescription("歌词").performClick()
        waitForText("这是 45 秒的合成器演示音轨")

        compose.onNodeWithContentDescription("收起歌词").performClick()
        compose.waitUntil(10_000) { !exists(hasText("这是 45 秒的合成器演示音轨")) }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitUntil(10_000) { !exists(hasTestTag("now-playing")) }

        compose.onNodeWithContentDescription("设置").performClick()
        waitForText("界面风格")
        // 设置页很长，先把主题芯片下方的说明文字滚进视野，保证四枚芯片完整可点。
        compose.onNodeWithText("粉色只出现在播放、进度与选中项").performScrollTo()
        for (tag in listOf("theme-paper", "theme-cream", "theme-ink", "theme-sky")) {
            compose.onNodeWithTag(tag).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag(tag).assertIsSelected()
        }
    }

    private fun exists(matcher: SemanticsMatcher): Boolean =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String, timeout: Long = 120_000) {
        compose.waitUntil(timeout) { exists(hasText(text)) }
    }
}
