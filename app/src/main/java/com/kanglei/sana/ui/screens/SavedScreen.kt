package com.kanglei.sana.ui.screens

import android.app.Activity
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.ads.AdRewardOutcome
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.ads.UnityBannerSlot
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.SavedVideoEntity
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.StatusBannerBar
import com.kanglei.sana.ui.components.formatBytes
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.components.formatRemaining
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun SavedScreen(
    savedVideos: List<SavedVideoEntity>,
    controls: BackendControlsEntity,
    adsManager: UnityAdsManager,
    isAdmin: Boolean = false,
    rewardStatus: String?,
    hasRewardToken: Boolean,
    onPlayOffline: (SavedVideoEntity) -> Unit,
    onDeleteSaved: (String) -> Unit,
    onRewardOutcome: (AdRewardOutcome) -> Unit,
    onDismissBanner: () -> Unit
) {
    val activity = LocalContext.current as? Activity
    val totalVaultBytes = savedVideos.sumOf { it.encryptedSizeBytes }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("saved_screen")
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
                    text = stringResource(R.string.state_saved),
                    style = MaterialTheme.typography.headlineMedium,
                    letterSpacing = 3.sp
                )
                Text(
                    text = if (isAdmin) {
                        "AES-256-GCM · KEYSTORE · ${formatBytes(totalVaultBytes)}"
                    } else {
                        "${savedVideos.size} OFFLINE ITEMS · ${formatBytes(totalVaultBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Encrypted vault",
                tint = CrimsonDeep
            )
        }

        if (!rewardStatus.isNullOrBlank()) {
            StatusBannerBar(
                message = rewardStatus,
                onDismiss = onDismissBanner,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // Optional Unity Rewarded Ad trigger (never mandatory unless backend requires it)
        if (controls.rewardedAdsEnabled && activity != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .border(1.dp, CrimsonDeep)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (hasRewardToken) "REWARD ACTIVE" else "OPTIONAL REWARDED AD",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = if (controls.requireRewardForOfflineSave) {
                            "Watch a completed ad to unlock an offline save."
                        } else {
                            "Optional rewarded ad for offline downloads."
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                CrimsonActionButton(
                    label = stringResource(R.string.action_reward_unlock),
                    icon = Icons.Default.VideoLibrary,
                    filled = false,
                    onClick = {
                        adsManager.showRewardedAd(
                            activity = activity,
                            enabledByBackend = controls.rewardedAdsEnabled,
                            onResult = onRewardOutcome
                        )
                    },
                    testTag = "saved_reward_ad_button"
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            if (savedVideos.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.empty_saved),
                        style = MaterialTheme.typography.titleMedium,
                        letterSpacing = 2.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.empty_saved_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(savedVideos, key = { it.videoId }) { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, CrimsonDeep)
                                .clickable { onPlayOffline(entry) }
                                .padding(12.dp)
                                .testTag("saved_card_${entry.videoId}")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val meta = buildList {
                                        if (isAdmin && entry.storageProject.isNotBlank()) add(entry.storageProject)
                                        add(formatDuration(entry.durationMs))
                                        add(formatBytes(entry.encryptedSizeBytes))
                                    }.joinToString(" · ")
                                    Text(
                                        text = meta,
                                        fontFamily = MonoFontFamily,
                                        fontSize = 10.sp,
                                        color = CrimsonDeep
                                    )
                                }
                                Row {
                                    IconButton(onClick = { onDeleteSaved(entry.videoId) }) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = stringResource(R.string.cd_delete_saved),
                                            tint = CrimsonDeep
                                        )
                                    }
                                    IconButton(onClick = { onPlayOffline(entry) }) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = stringResource(R.string.action_play),
                                            tint = CrimsonDeep
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StateChip(label = "SAVED", filled = true)
                                if (isAdmin) {
                                    StateChip(label = "AES-GCM", filled = false)
                                }
                                StateChip(
                                    label = "EXP ${formatRemaining(entry.expiresAtEpochMs)}",
                                    filled = false
                                )
                            }
                        }
                    }
                }
            }
        }

        // Unity Banner Ad strictly on Saved Videos screen bottom (never over full-screen video)
        UnityBannerSlot(
            enabledByBackend = controls.bannerAdsEnabled,
            adsManager = adsManager,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}
