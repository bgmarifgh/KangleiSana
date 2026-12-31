package com.kanglei.sana.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.data.local.WatchedHistoryEntity
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    entries: List<WatchedHistoryEntity>,
    isAdmin: Boolean = false,
    onReplayVideo: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("history_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = stringResource(R.string.state_watched),
                    style = MaterialTheme.typography.headlineMedium,
                    letterSpacing = 3.sp
                )
                Text(
                    text = "STREAMED ONLY · NEVER DOWNLOADED",
                    style = MaterialTheme.typography.labelSmall
                )
            }
            if (entries.isNotEmpty()) {
                IconButton(
                    onClick = onClearHistory,
                    modifier = Modifier.testTag("history_clear_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Clear watched history",
                        tint = CrimsonDeep
                    )
                }
            }
        }

        if (entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.empty_history),
                        style = MaterialTheme.typography.titleMedium,
                        letterSpacing = 2.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.empty_history_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries, key = { it.videoId }) { item ->
                    val progressFraction = if (item.durationMs > 0L) {
                        (item.progressMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, CrimsonDeep)
                            .clickable { onReplayVideo(item.videoId) }
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val meta = buildList {
                                    if (isAdmin && item.storageProject.isNotBlank()) add(item.storageProject)
                                    add("${formatDuration(item.progressMs)} / ${formatDuration(item.durationMs)}")
                                    add("x${item.watchCount}")
                                }.joinToString(" · ")
                                Text(
                                    text = meta,
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp,
                                    color = CrimsonDeep
                                )
                                Text(
                                    text = formatter.format(Date(item.lastWatchedAtEpochMs)),
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp,
                                    color = CrimsonDeep
                                )
                            }
                            IconButton(onClick = { onReplayVideo(item.videoId) }) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = stringResource(R.string.action_play),
                                    tint = CrimsonDeep
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { progressFraction },
                            color = CrimsonDeep,
                            trackColor = PureBlack,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, CrimsonDeep)
                                .height(4.dp)
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StateChip(label = "WATCHED", filled = false)
                            if (isAdmin) {
                                StateChip(
                                    label = if (item.syncedToBackend) "SYNCED" else "LOCAL",
                                    filled = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
