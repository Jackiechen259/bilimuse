package com.bilimuse.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bilimuse.app.btr.EngineSnapshot
import com.bilimuse.app.player.PlayerUiState
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@Composable
internal fun EngineCard(
    state: PlayerUiState,
    engineFlow: StateFlow<EngineSnapshot?>,
) {
    val engine = engineFlow.collectAsStateWithLifecycle().value
    val info = state.info
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = BiliPanel,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = BiliElevation.Card,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, BiliLine),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("BTR 引擎", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.size(8.dp))
                when {
                    engine == null -> InfoChip("解析中", BiliMuted)
                    engine.mode == "btr" -> InfoChip("BTR", BiliText2)
                    else -> InfoChip("单连接", BiliMuted)
                }
                Spacer(Modifier.weight(1f))
                if (engine != null) {
                    Text(
                        text = "${engine.nodes.size} 节点",
                        style = MaterialTheme.typography.bodySmall,
                        color = BiliMuted,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            when {
                engine == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = BiliMuted,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                    Text(
                        "正在探测 CDN 节点…",
                        style = MaterialTheme.typography.bodySmall,
                        color = BiliMuted,
                    )
                }
                engine.mode == "btr" -> BtrDetails(engine, state.bvid)
                else -> SingleDetails(engine, state.bvid)
            }

            if (info != null) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BiliLine)
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "${info.quality} · ${formatSize(info.size)} · " +
                        info.codecs.ifBlank { info.mime }.ifBlank { "音频" },
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                )
            }
        }
    }
}

@Composable
private fun BtrDetails(engine: EngineSnapshot, resetKey: Any?) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Metric("并发", "${engine.concurrency}", Modifier.weight(1f))
            Metric("块进度", "${engine.chunksDone}/${engine.chunksTotal}", Modifier.weight(1f))
            Metric("对冲", "${engine.hedges}", Modifier.weight(1f))
            Metric("重试", "${engine.retries}", Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        ProgressLine(engine.progress.toFloat(), color = BiliMuted, resetKey = resetKey)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(
                "已下载 ${(engine.progress * 100).roundToInt()}% · ${formatSize(engine.bytesDone)}",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatSpeed(engine.recentSpeed),
                style = MaterialTheme.typography.bodySmall,
                color = BiliText2,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(Modifier.height(10.dp))
        engine.nodes.take(3).forEach { node ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
            ) {
                Text(
                    shortHost(node.host),
                    style = MaterialTheme.typography.bodySmall,
                    color = BiliMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (node.speed > 0) formatSpeed(node.speed) else "待测速",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (node.errors > 0) BiliDanger else BiliMuted,
                )
            }
        }
    }
}

@Composable
private fun SingleDetails(engine: EngineSnapshot, resetKey: Any?) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(
                "BTR 已关闭，单连接直通",
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatSpeed(engine.recentSpeed),
                style = MaterialTheme.typography.bodySmall,
                color = BiliMuted,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(Modifier.height(8.dp))
        ProgressLine(engine.progress.toFloat(), color = BiliMuted, resetKey = resetKey)
        Spacer(Modifier.height(8.dp))
        Text(
            "已读取 ${formatSize(engine.bytesDone)}",
            style = MaterialTheme.typography.bodySmall,
            color = BiliMuted,
        )
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = BiliText,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = BiliMuted,
        )
    }
}
