package com.bilimuse.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bilimuse.app.FavPickerUiState

@Composable
fun FavPickerSheet(
    state: FavPickerUiState,
    onToggleFolder: (Long) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val track = state.track ?: return
    MotionDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 390.dp),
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "添加到收藏夹",
                            style = MaterialTheme.typography.titleMedium,
                            color = BiliText,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = track.title.ifBlank { track.bvid },
                            style = MaterialTheme.typography.bodySmall,
                            color = BiliMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        enabled = !state.saving,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = BiliMuted)
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BiliLineSoft)

                when {
                    state.loading -> {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = BiliMuted,
                                strokeWidth = 2.dp,
                            )
                        }
                    }
                    state.error != null && state.folders.isEmpty() -> {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = BiliDanger,
                            )
                        }
                    }
                    state.folders.isEmpty() -> {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "没有可用的收藏夹",
                                style = MaterialTheme.typography.bodySmall,
                                color = BiliMuted,
                            )
                        }
                    }
                    else -> {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            state.folders.forEachIndexed { idx, folder ->
                                val checked = folder.id in state.selectedIds
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !state.saving) {
                                            onToggleFolder(folder.id)
                                        }
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        enabled = !state.saving,
                                        onCheckedChange = { onToggleFolder(folder.id) },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = BiliPink,
                                            uncheckedColor = BiliLineStrong,
                                            checkmarkColor = BiliOnPink,
                                        ),
                                    )
                                    Text(
                                        text = folder.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = BiliText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = folder.count.toString(),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = BiliMuted,
                                    )
                                }
                                if (idx < state.folders.lastIndex) {
                                    HorizontalDivider(color = BiliLineSoft)
                                }
                            }
                        }
                        if (state.error != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = BiliDanger,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss, enabled = !state.saving) {
                        Text("取消", color = BiliMuted)
                    }
                    Button(
                        onClick = onSave,
                        enabled = !state.loading && !state.saving && state.folders.isNotEmpty(),
                        shape = RoundedCornerShape(BiliRadius.Sm),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BiliPink,
                            contentColor = BiliOnPink,
                        ),
                    ) {
                        Text(
                            text = if (state.saving) "保存中…" else "保存",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
