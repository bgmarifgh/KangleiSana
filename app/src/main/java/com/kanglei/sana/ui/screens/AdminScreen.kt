package com.kanglei.sana.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.ToggleRow
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun AdminScreen(
    isAdmin: Boolean,
    controls: BackendControlsEntity,
    overview: AdminOverviewResponse?,
    users: List<AdminUserDto>,
    catalog: List<CachedVideoEntity>,
    loading: Boolean,
    onRefresh: () -> Unit,
    onUpdateControls: (BackendControlsDto) -> Unit,
    onToggleVideoVisibility: (String, Boolean) -> Unit,
    onToggleUserStatus: (String, Boolean) -> Unit,
    onRevokeSession: (String) -> Unit
) {
    if (!isAdmin) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PureBlack)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "ADMIN ROLE REQUIRED",
                style = MaterialTheme.typography.headlineMedium
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "All admin controls are strictly enforced by the BGMCloud backend.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        return
    }

    val currentDto = BackendControlsDto(
        appAccessEnabled = controls.appAccessEnabled,
        streamingEnabled = controls.streamingEnabled,
        offlineSaveEnabled = controls.offlineSaveEnabled,
        offlineSaveExpiryHours = controls.offlineSaveExpiryHours,
        bannerAdsEnabled = controls.bannerAdsEnabled,
        rewardedAdsEnabled = controls.rewardedAdsEnabled,
        requireRewardForOfflineSave = controls.requireRewardForOfflineSave
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("admin_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.admin_title),
                        style = MaterialTheme.typography.headlineMedium,
                        letterSpacing = 2.sp
                    )
                    Text(
                        text = "BACKEND-ENFORCED POLICIES",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = CrimsonDeep
                    )
                }
            }
            if (loading) {
                LinearProgressIndicator(
                    color = CrimsonDeep,
                    trackColor = PureBlack,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (overview != null) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("ARCHIVE & SESSIONS", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "VERIFIED: ${overview.totalVerified} | UNAVAILABLE: ${overview.totalUnavailable}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = CrimsonDeep
                    )
                    Text(
                        text = "ACTIVE USERS: ${overview.activeUsers} | ACTIVE SESSIONS: ${overview.activeSessions}",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = CrimsonDeep
                    )
                    overview.bucketCounts.entries.sortedBy { it.key }.forEach { (bucket, count) ->
                        Text(
                            text = "$bucket : $count objects",
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            color = CrimsonDeep
                        )
                    }
                    overview.storage.forEach { st ->
                        Text(
                            text = "${st.project} · ${if (st.configured) "OK" else "MISSING"} · ${st.region.ifBlank { "default" }}",
                            fontFamily = MonoFontFamily,
                            fontSize = 10.sp,
                            color = CrimsonDeep
                        )
                    }
                }
            }
        }

        item {
            ToggleRow(
                label = stringResource(R.string.admin_app_access),
                subtitle = "Blocks non-admin users when OFF",
                checked = controls.appAccessEnabled,
                onToggle = { onUpdateControls(currentDto.copy(appAccessEnabled = it)) },
                testTag = "admin_toggle_app_access"
            )
        }
        item {
            ToggleRow(
                label = stringResource(R.string.admin_streaming),
                subtitle = "Disables signed streaming URL issuance",
                checked = controls.streamingEnabled,
                onToggle = { onUpdateControls(currentDto.copy(streamingEnabled = it)) },
                testTag = "admin_toggle_streaming"
            )
        }
        item {
            ToggleRow(
                label = stringResource(R.string.admin_offline_saving),
                subtitle = "Disables offline-save authorization",
                checked = controls.offlineSaveEnabled,
                onToggle = { onUpdateControls(currentDto.copy(offlineSaveEnabled = it)) },
                testTag = "admin_toggle_offline"
            )
        }
        item {
            ToggleRow(
                label = stringResource(R.string.admin_banner_ads),
                subtitle = "Home and Saved Videos banners only",
                checked = controls.bannerAdsEnabled,
                onToggle = { onUpdateControls(currentDto.copy(bannerAdsEnabled = it)) }
            )
        }
        item {
            ToggleRow(
                label = stringResource(R.string.admin_rewarded_ads),
                subtitle = "Optional rewarded ad placement",
                checked = controls.rewardedAdsEnabled,
                onToggle = { onUpdateControls(currentDto.copy(rewardedAdsEnabled = it)) }
            )
        }
        item {
            ToggleRow(
                label = "REQUIRE REWARD FOR SAVE",
                subtitle = "Verify rewarded ad before offline-save URL",
                checked = controls.requireRewardForOfflineSave,
                onToggle = { onUpdateControls(currentDto.copy(requireRewardForOfflineSave = it)) }
            )
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(12.dp)
            ) {
                Text(
                    text = "${stringResource(R.string.admin_expiry_hours)}: ${controls.offlineSaveExpiryHours}H",
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(24, 72, 168, 720).forEach { hrs ->
                        CrimsonActionButton(
                            label = "${hrs}H",
                            filled = controls.offlineSaveExpiryHours == hrs,
                            onClick = { onUpdateControls(currentDto.copy(offlineSaveExpiryHours = hrs)) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (users.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Text("USERS & SESSIONS", style = MaterialTheme.typography.labelLarge)
            }
            items(users, key = { it.userId }) { user ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(user.username, style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StateChip(user.role, filled = user.role == "ADMIN")
                                StateChip(if (user.isActive) "ACTIVE" else "DISABLED", filled = user.isActive)
                            }
                        }
                        CrimsonActionButton(
                            label = if (user.isActive) "DISABLE" else "ENABLE",
                            filled = false,
                            onClick = { onToggleUserStatus(user.userId, !user.isActive) }
                        )
                    }
                    user.activeSessions.forEach { sess ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, CrimsonDeep)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "SESSION ${sess.sessionId.take(8)}...",
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                color = CrimsonDeep
                            )
                            Spacer(Modifier.width(8.dp))
                            CrimsonActionButton(
                                label = "REVOKE",
                                filled = false,
                                onClick = { onRevokeSession(sess.sessionId) }
                            )
                        }
                    }
                }
            }
        }

        if (catalog.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Text("VIDEO VISIBILITY", style = MaterialTheme.typography.labelLarge)
            }
            items(catalog.take(30), key = { "vis_${it.id}" }) { vid ->
                ToggleRow(
                    label = vid.title,
                    subtitle = "${vid.storageProject} · ${if (vid.available) "VERIFIED" else "UNAVAILABLE"}",
                    checked = vid.visible,
                    onToggle = { onToggleVideoVisibility(vid.id, it) }
                )
            }
        }
    }
}
