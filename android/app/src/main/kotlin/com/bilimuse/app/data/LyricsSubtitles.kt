package com.bilimuse.app.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToLong

private const val AI_MERGE_GAP_MS = 300L
private const val AI_MERGE_MAX_CHARS = 24
private const val AI_MERGE_MAX_SPAN_MS = 8_000L

/** AI 字幕里标记「整句唱词」边界的音符；显示前去掉。 */
private val MUSIC_MARKS = charArrayOf('♪', '♫', '♬', '♩')

/** 空白压缩（AI 字幕去标记后可能留下多余空格）。 */
private val WHITESPACE = Regex("""\s+""")

/** 占位内容：`♪ 音乐 ♪` 之类，没有实际歌词。 */
private val PLACEHOLDER_LINE = Regex("""^[♪♫\s]*音乐?[♪♫\s]*$""")

internal object LyricsSubtitles {
    private data class SubtitleSegment(
        val fromMs: Long,
        val toMs: Long,
        val text: String,
        /** AI 字幕里带 ♪ 等标记的段：本身是完整唱词，独立成行不参与合并。 */
        val standalone: Boolean = false,
    )

    /** 字幕 JSON 的 `body[{from,to,content}]` → 歌词行；AI 字幕按碎片合并。 */
    fun parseBody(body: JsonObject, ai: Boolean): List<LyricsLine> {
        val elements = body["body"].asArrayOrNull() ?: return emptyList()
        val segments = ArrayList<SubtitleSegment>(elements.size)
        for (element in elements) {
            val item = element.asObjectOrNull() ?: continue
            val raw = item["content"].asStringOrNull()?.trim().orEmpty()
            if (raw.isEmpty() || PLACEHOLDER_LINE.matches(raw)) continue
            // AI 字幕里 ♪ ♫ ♬ ♩ 只是「整句唱词」的分段标记：显示前去掉，压缩多余空白。
            val text = if (ai) stripMusicMarks(raw) else raw
            if (text.isEmpty()) continue
            val standalone = ai && raw.any { it in MUSIC_MARKS }
            val fromMs = secondsToMillis(item["from"]) ?: continue
            val toMs = secondsToMillis(item["to"]) ?: fromMs
            segments += SubtitleSegment(fromMs, toMs, text, standalone)
        }
        if (!ai) {
            return segments.sortedBy { it.fromMs }.map { LyricsLine(it.fromMs, it.text) }
        }
        // AI 字幕是句子级碎片：间隔 ≤0.3s、合并后 ≤24 字、总跨度 ≤8s 时并成一行。
        // 带 ♪ 标记的段本身是完整唱词，独立成行，不与相邻碎片合并。
        val merged = ArrayList<LyricsLine>(segments.size)
        var current: SubtitleSegment? = null
        for (segment in segments) {
            val previous = current
            if (previous != null && !previous.standalone && !segment.standalone &&
                segment.fromMs - previous.toMs <= AI_MERGE_GAP_MS &&
                previous.text.length + segment.text.length <= AI_MERGE_MAX_CHARS &&
                maxOf(previous.toMs, segment.toMs) - previous.fromMs <= AI_MERGE_MAX_SPAN_MS
            ) {
                current = previous.copy(
                    toMs = maxOf(previous.toMs, segment.toMs),
                    text = previous.text + segment.text,
                )
            } else {
                if (previous != null) merged += LyricsLine(previous.fromMs, previous.text)
                current = segment
            }
        }
        current?.let { merged += LyricsLine(it.fromMs, it.text) }
        return merged.sortedBy { it.timeMs }
    }

    /** 去掉 AI 字幕的 ♪ 标记并把因此产生的多余空白压成一个空格。 */
    private fun stripMusicMarks(text: String): String {
        var result = text
        for (mark in MUSIC_MARKS) result = result.replace(mark.toString(), " ")
        return result.replace(WHITESPACE, " ").trim()
    }

    private fun secondsToMillis(element: JsonElement?): Long? {
        val value = (element as? JsonPrimitive)?.doubleOrNull ?: return null
        return (value * 1000).roundToLong()
    }
}
