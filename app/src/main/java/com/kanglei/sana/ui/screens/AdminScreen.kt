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
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.AdminVersionPolicyResponse
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto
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
    versionPolicy: AdminVersionPolicyResponse? = null,
    streamingAnalytics: StreamingAnalyticsSummaryDto? = null,
    versionActionStatus: String? = null,
    versionActionError: String? = null,
    onRefresh: () -> Unit,
    onUpdateControls: (BackendControlsDto) -> Unit,
    onToggleVideoVisibility: (String, Boolean) -> Unit,
    onToggleUserStatus: (String, Boolean) -> Unit,
    onRevokeSession: (String) -> Unit,
    onSaveVersionPolicy: (Boolean, String, String, String, String?) -> Unit = { _, _, _, _, _ -> },
    onBlockVersion: (String, String?) -> Unit = { _, _ -> },
    onUnblockVersion: (String) -> Unit = {},
    onClearVersionFeedback: () -> Unit = {}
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

        // Dedicated Admin-Only Streaming Analytics summary card
        if (streamingAnalytics != null) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(12.dp)
                        .testTag("admin_streaming_analytics_card"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.admin_streaming_analytics_title, streamingAnalytics.windowHours),
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "STARTUPS: ${streamingAnalytics.startupCount} · AVG TTFF: ${streamingAnalytics.avgStartupMs} ms",
                        fontFamily = MonoFontFamily,
                        fontSize = 11.sp,
                        color = CrimsonDeep
                    )
                    Text(
                        text = "REBUFFERS: ${streamingAnalytics.bufferingEvents} (${streamingAnalytics.totalRebufferDurationMs} ms) · LOW DATA: ${streamingAnalytics.lowDataModeSharePct}%",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                    Text(
                        text = "ERRORS: ${streamingAnalytics.errorEvents} · URL REFRESH: ${streamingAnalytics.urlRefreshEvents} · RECOVERIES: ${streamingAnalytics.recoveryEvents}",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                    if (streamingAnalytics.topErrors.isNotEmpty()) {
                        streamingAnalytics.topErrors.forEach { err ->
                            Text(
                                text = "ERR ${err.category}: ${err.count}",
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                color = CrimsonDeep
                            )
                        }
                    }
                }
            }
        }

        // Dedicated Admin-Only Remote Version Control section
        item {
            AdminVersionControlCard(
                versionPolicy = versionPolicy,
                statusMessage = versionActionStatus,
                errorMessage = versionActionError,
                loading = loading,
                onSavePolicy = onSaveVersionPolicy,
                onBlockVersion = onBlockVersion,
                onUnblockVersion = onUnblockVersion,
                onClearFeedback = onClearVersionFeedback
            )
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

@Composable
private fun AdminVersionControlCard(
    versionPolicy: AdminVersionPolicyResponse?,
    statusMessage: String?,
    errorMessage: String?,
    loading: Boolean,
    onSavePolicy: (Boolean, String, String, String, String?) -> Unit,
    onBlockVersion: (String, String?) -> Unit,
    onUnblockVersion: (String) -> Unit,
    onClearFeedback: () -> Unit
) {
    val policy = versionPolicy?.policy
    var enabled by remember(policy?.updatedAtEpochMs, policy?.enabled) { mutableStateOf(policy?.enabled ?: false) }
    var latestVersion by remember(policy?.updatedAtEpochMs, policy?.latestVersion) {
        mutableStateOf(policy?.latestVersion ?: "1.0.0")
    }
    var minSupportedVersion by remember(policy?.updatedAtEpochMs, policy?.minSupportedVersion) {
        mutableStateOf(policy?.minSupportedVersion ?: "1.0.0")
    }
    var updateMessage by remember(policy?.updatedAtEpochMs, policy?.updateMessage) {
        mutableStateOf(policy?.updateMessage ?: "A newer version of KangleiSana is required to continue.")
    }
    var downloadUrl by remember(policy?.updatedAtEpochMs, policy?.downloadUrl) {
        mutableStateOf(policy?.downloadUrl.orEmpty())
    }
    var blockInput by remember { mutableStateOf("") }
    var blockReason by remember { mutableStateOf("") }
    var showSaveConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(policy) {
        if (policy != null) {
            enabled = policy.enabled
            latestVersion = policy.latestVersion
            minSupportedVersion = policy.minSupportedVersion
            updateMessage = policy.updateMessage
            downloadUrl = policy.downloadUrl.orEmpty()
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = CrimsonDeep,
        unfocusedBorderColor = CrimsonDeep,
        focusedTextColor = CrimsonDeep,
        unfocusedTextColor = CrimsonDeep,
        cursorColor = CrimsonDeep,
        focusedLabelColor = CrimsonDeep,
        unfocusedLabelColor = CrimsonDeep,
        focusedContainerColor = PureBlack,
        unfocusedContainerColor = PureBlack
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.5.dp, CrimsonDeep)
            .background(PureBlack)
            .padding(12.dp)
            .testTag("admin_version_control_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.admin_version_control_title),
            style = MaterialTheme.typography.labelLarge
        )
        Text(
            text = "Admins always bypass version blocking. Enforced server-side (HTTP 426).",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            color = CrimsonDeep
        )

        ToggleRow(
            label = "ENABLE VERSION ENFORCEMENT",
            subtitle = "Block versions below minimum or manually blocked",
            checked = enabled,
            onToggle = {
                enabled = it
                onClearFeedback()
            },
            testTag = "admin_version_enabled_toggle"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = latestVersion,
                onValueChange = { latestVersion = it },
                label = { Text("LATEST", fontFamily = MonoFontFamily, fontSize = 10.sp) },
                singleLine = true,
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("admin_latest_version_input")
            )
            OutlinedTextField(
                value = minSupportedVersion,
                onValueChange = { minSupportedVersion = it },
                label = { Text("MIN SUPPORTED", fontFamily = MonoFontFamily, fontSize = 10.sp) },
                singleLine = true,
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("admin_min_version_input")
            )
        }

        OutlinedTextField(
            value = updateMessage,
            onValueChange = { updateMessage = it },
            label = { Text("UPDATE MESSAGE", fontFamily = MonoFontFamily, fontSize = 10.sp) },
            minLines = 2,
            maxLines = 3,
            colors = fieldColors,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_update_message_input")
        )

        OutlinedTextField(
            value = downloadUrl,
            onValueChange = { downloadUrl = it },
            label = { Text("APK DOWNLOAD URL (HTTPS ONLY, OPTIONAL)", fontFamily = MonoFontFamily, fontSize = 10.sp) },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_download_url_input")
        )

        if (!statusMessage.isNullOrBlank()) {
            Text(
                text = statusMessage,
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = CrimsonDeep,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(8.dp)
            )
        }
        if (!errorMessage.isNullOrBlank()) {
            Text(
                text = "ERR: $errorMessage",
                fontFamily = MonoFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = CrimsonDeep,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, CrimsonDeep)
                    .padding(8.dp)
            )
        }

        CrimsonActionButton(
            label = stringResource(R.string.admin_save_version_policy),
            icon = Icons.Default.CheckCircle,
            filled = true,
            enabled = !loading,
            onClick = { showSaveConfirm = true },
            modifier = Modifier.fillMaxWidth(),
            testTag = "admin_save_version_policy_button"
        )

        Spacer(Modifier.height(4.dp))
        Text("BLOCKED VERSIONS", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = blockInput,
                onValueChange = { blockInput = it },
                label = { Text("VERSION", fontFamily = MonoFontFamily, fontSize = 10.sp) },
                singleLine = true,
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("admin_block_version_input")
            )
            OutlinedTextField(
                value = blockReason,
                onValueChange = { blockReason = it },
                label = { Text("REASON", fontFamily = MonoFontFamily, fontSize = 10.sp) },
                singleLine = true,
                colors = fieldColors,
                modifier = Modifier.weight(1f)
            )
        }
        CrimsonActionButton(
            label = "BLOCK VERSION",
            icon = Icons.Default.Block,
            filled = false,
            enabled = !loading && blockInput.isNotBlank(),
            onClick = {
                onBlockVersion(blockInput.trim(), blockReason.trim().takeIf { it.isNotEmpty() })
                blockInput = ""
                blockReason = ""
            },
            modifier = Modifier.fillMaxWidth(),
            testTag = "admin_block_version_button"
        )

        val blocked = versionPolicy?.blockedVersions.orEmpty()
        if (blocked.isEmpty()) {
            Text(
                text = "No versions manually blocked.",
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = CrimsonDeep
            )
        } else {
            blocked.forEach { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "v${entry.version}",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            color = CrimsonDeep
                        )
                        if (!entry.reason.isNullOrBlank()) {
                            Text(
                                text = entry.reason,
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                color = CrimsonDeep
                            )
                        }
                    }
                    CrimsonActionButton(
                        label = "UNBLOCK",
                        filled = false,
                        onClick = { onUnblockVersion(entry.version) },
                        testTag = "admin_unblock_${entry.version}"
                    )
                }
            }
        }

        val distribution = versionPolicy?.versionDistribution.orEmpty()
        if (distribution.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("VERSION DISTRIBUTION (ACTIVE SESSIONS)", style = MaterialTheme.typography.labelLarge)
            distribution.forEach { row ->
                Text(
                    text = "v${row.appVersion} : ${row.userCount} user(s) · ${row.sessionCount} session(s)",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
            }
        }
    }

    if (showSaveConfirm) {
        AlertDialog(
            onDismissRequest = { showSaveConfirm = false },
            containerColor = PureBlack,
            title = {
                Text(
                    text = "CONFIRM VERSION POLICY",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = CrimsonDeep
                )
            },
            text = {
                Text(
                    text = "Enforcement: ${if (enabled) "ON" else "OFF"}\nMin Supported: v$minSupportedVersion\nLatest: v$latestVersion\n\nNon-admin users below v$minSupportedVersion will be prompted to update immediately.",
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp,
                    color = CrimsonDeep
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSaveConfirm = false
                        onSavePolicy(enabled, latestVersion, minSupportedVersion, updateMessage, downloadUrl)
                    },
                    modifier = Modifier.testTag("admin_confirm_save_version_policy")
                ) {
                    Text("SAVE", color = CrimsonDeep, fontFamily = MonoFontFamily, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveConfirm = false }) {
                    Text("CANCEL", color = CrimsonDeep, fontFamily = MonoFontFamily)
                }
            }
        )
    }
}
