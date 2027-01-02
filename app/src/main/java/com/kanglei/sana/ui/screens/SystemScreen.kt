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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.ads.UnityAdsDiagnostics
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.core.config.HomePreferencesStore
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.ToggleRow
import com.kanglei.sana.ui.components.formatBytes
import com.kanglei.sana.ui.components.formatRemaining
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.kanglei.sana.core.security.AccessTimerClock

@Composable
fun SystemScreen(
    session: StoredSession?,
    flagSecureActive: Boolean,
    readiness: ConfigReadiness,
    unityStatus: String,
    unityDiagnostics: UnityAdsDiagnostics = UnityAdsDiagnostics(),
    isTemporarySession: Boolean = false,
    tempAccessRemainingMs: Long = 0L,
    newlyIssuedSecretKey: String? = null,
    onDismissSecretKey: () -> Unit = {},
    onRetryBanner: () -> Unit = {},
    lowDataMode: Boolean = false,
    videoCacheLimitMb: Int = HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB,
    videoCacheUsageBytes: Long = 0L,
    thumbnailCacheUsageBytes: Long = 0L,
    onToggleLowDataMode: (Boolean) -> Unit = {},
    onSelectVideoCacheLimitMb: (Int) -> Unit = {},
    onRefreshCacheUsage: () -> Unit = {},
    onClearCaches: () -> Unit = {},
    onSignOut: () -> Unit
) {
    LaunchedEffect(Unit) {
        onRefreshCacheUsage()
    }
    val isAdmin = session?.isAdmin == true
    val context = LocalContext.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(unityDiagnostics.nextBannerRetryEpochMs) {
        if (unityDiagnostics.nextBannerRetryEpochMs > 0L) {
            while (System.currentTimeMillis() < unityDiagnostics.nextBannerRetryEpochMs) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
            nowMs = System.currentTimeMillis()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("system_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = if (isAdmin) "SYSTEM" else "ACCOUNT",
                style = MaterialTheme.typography.headlineMedium,
                letterSpacing = 3.sp
            )
            if (isAdmin) {
                Text(
                    text = "COM.KANGLEI.SANA · MIN API 29",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(if (isAdmin) "SESSION" else "ACCESS STATUS", style = MaterialTheme.typography.labelLarge)
                if (session != null) {
                    if (isAdmin) {
                        Text(
                            text = "USER: ${session.username} (${session.role})",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = CrimsonDeep
                        )
                        Text(
                            text = "SESSION: ${session.sessionId.take(12)}...",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = CrimsonDeep
                        )
                        Text(
                            text = "EXPIRES IN: ${formatRemaining(session.expiresAtEpochMs)}",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = CrimsonDeep
                        )
                    } else {
                        val isFreeGuest = isTemporarySession || session.isTemporaryTicketSession
                        Text(
                            text = if (isFreeGuest) "MODE: FREE ACCESS" else "ACCOUNT: ${session.username}",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = CrimsonDeep
                        )
                        val remainingText = if (isFreeGuest && tempAccessRemainingMs > 0L) {
                            AccessTimerClock.formatCountdown(tempAccessRemainingMs)
                        } else {
                            formatRemaining(session.expiresAtEpochMs)
                        }
                        Text(
                            text = "REMAINING ACCESS: $remainingText",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = CrimsonDeep
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    CrimsonActionButton(
                        label = stringResource(R.string.action_sign_out),
                        icon = Icons.AutoMirrored.Filled.Logout,
                        filled = false,
                        onClick = onSignOut,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "system_sign_out_button"
                    )
                } else {
                    Text("No active session", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // User-facing Playback & Data optimization controls (no internal/admin settings exposed)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.playback_data_title),
                    style = MaterialTheme.typography.labelLarge
                )
                ToggleRow(
                    label = stringResource(R.string.low_data_mode_label),
                    subtitle = stringResource(R.string.low_data_mode_subtitle),
                    checked = lowDataMode,
                    onToggle = onToggleLowDataMode,
                    testTag = "system_low_data_toggle"
                )
                Text(
                    text = stringResource(R.string.video_cache_limit_label, videoCacheLimitMb),
                    fontFamily = MonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = CrimsonDeep
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HomePreferencesStore.ALLOWED_CACHE_LIMITS_MB.forEach { mb ->
                        CrimsonActionButton(
                            label = if (mb >= 1024) "1 GB" else "${mb}M",
                            filled = videoCacheLimitMb == mb,
                            onClick = { onSelectVideoCacheLimitMb(mb) },
                            modifier = Modifier.weight(1f),
                            testTag = "cache_limit_${mb}"
                        )
                    }
                }
                Text(
                    text = "VIDEO CACHE: ${formatBytes(videoCacheUsageBytes)} · THUMBS: ${formatBytes(thumbnailCacheUsageBytes)}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep,
                    modifier = Modifier.testTag("cache_usage_readout")
                )
                CrimsonActionButton(
                    label = stringResource(R.string.action_clear_cache),
                    icon = Icons.Default.DeleteSweep,
                    filled = false,
                    onClick = onClearCaches,
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "system_clear_cache_button"
                )
            }
        }

        if (!isAdmin && !newlyIssuedSecretKey.isNullOrBlank()) {
            item {
                var copied by remember(newlyIssuedSecretKey) { mutableStateOf(false) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, CrimsonDeep)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = "Your Secret Key",
                            tint = CrimsonDeep
                        )
                        Text(
                            text = "YOUR SECRET KEY (SAVE NOW)",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    Text(
                        text = newlyIssuedSecretKey,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        letterSpacing = 1.2.sp,
                        color = CrimsonDeep,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, CrimsonDeep)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    Text(
                        text = "Save this Secret Key now. Use it in the KEY tab to log back in while your temporary access time remains. It will not be shown again.",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CrimsonActionButton(
                            label = if (copied) "COPIED" else "COPY SECRET KEY",
                            icon = Icons.Default.ContentCopy,
                            filled = true,
                            onClick = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText("KangleiSana Secret Key", newlyIssuedSecretKey))
                                copied = true
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "system_copy_secret_key_button"
                        )
                        CrimsonActionButton(
                            label = "DONE",
                            filled = false,
                            onClick = onDismissSecretKey,
                            testTag = "system_dismiss_secret_key_button"
                        )
                    }
                }
            }
        } else if (!isAdmin && (isTemporarySession || session?.isTemporaryTicketSession == true)) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("SECRET KEY", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "Use your saved Secret Key on the launch screen (KEY tab) to sign back in while your temporary access remains active.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        if (isAdmin) {

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = stringResource(R.string.cd_shield),
                        tint = CrimsonDeep
                    )
                    Text(
                        text = if (flagSecureActive) {
                            stringResource(R.string.security_flag_active)
                        } else {
                            "SCREENSHOTS ALLOWED (ADMIN)"
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                StateChip(
                    label = if (flagSecureActive) "FLAG_SECURE ON" else "FLAG_SECURE OFF",
                    filled = flagSecureActive
                )
                Text(
                    text = if (flagSecureActive) {
                        stringResource(R.string.security_flag_disclaimer)
                    } else {
                        "Screenshot protection is disabled during your authenticated Admin session. Non-admin users remain blocked by FLAG_SECURE."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Offline vault: AES-256-GCM + Android Keystore envelope encryption. Zero plaintext written to disk.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("CONFIGURATION STATUS", style = MaterialTheme.typography.labelLarge)
                ConfigStatusRow("BGMCLOUD API", readiness.backendApiConfigured)
                ConfigStatusRow("UNITY GAME ID", readiness.unityGameIdConfigured)
                ConfigStatusRow("UNITY BANNER UNIT", readiness.unityBannerConfigured)
                ConfigStatusRow("UNITY REWARDED UNIT", readiness.unityRewardedConfigured)
                Text(
                    text = "UNITY SDK: $unityStatus · INIT: ${if (unityDiagnostics.initialized) "OK" else "NO"}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "MODE: ${unityDiagnostics.mode} · PROD MODE: ${if (unityDiagnostics.mode == "PRODUCTION") "ENABLED" else "DISABLED"} (${if (unityDiagnostics.testModeExplicit) "EXPLICIT" else "DEFAULT"})",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "BANNER: ${unityDiagnostics.bannerState} (${unityDiagnostics.bannerSize})",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "BANNER RESULT: ${unityDiagnostics.lastBannerResult} · ERROR CODE: ${unityDiagnostics.lastBannerErrorCode}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "BANNER LOADED OK: ${unityDiagnostics.bannerSuccessCount} · NO FILL: ${unityDiagnostics.bannerNoFillCount} · ATTEMPTS: ${unityDiagnostics.bannerAttemptCount}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                if (unityDiagnostics.lastBannerAttemptEpochMs > 0L) {
                    val formattedTime = remember(unityDiagnostics.lastBannerAttemptEpochMs) {
                        SimpleDateFormat("HH:mm:ss", Locale.US)
                            .format(Date(unityDiagnostics.lastBannerAttemptEpochMs))
                    }
                    Text(
                        text = "LAST BANNER REQUEST: $formattedTime",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                val retryRemainingSec = if (unityDiagnostics.nextBannerRetryEpochMs > nowMs) {
                    ((unityDiagnostics.nextBannerRetryEpochMs - nowMs) / 1000L).coerceAtLeast(1L)
                } else {
                    0L
                }
                if (retryRemainingSec > 0L) {
                    Text(
                        text = "NEXT AUTO-RETRY IN: ${retryRemainingSec}s",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                Text(
                    text = "REWARDED LOAD: ${unityDiagnostics.rewardedState}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "REWARDED CALLBACK: ${unityDiagnostics.lastRewardedCallback} · COMPLETED: ${unityDiagnostics.rewardedCompletedCount} · SKIP/FAIL: ${unityDiagnostics.rewardedSkippedCount}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "TICKET ENDPOINT: ${unityDiagnostics.lastTicketEndpoint} · HTTP: ${unityDiagnostics.lastTicketHttpStatus?.toString() ?: "NONE"}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "REWARD RESPONSE: ${unityDiagnostics.lastTicketResponse} · DUPLICATES REJECTED: ${unityDiagnostics.duplicateCallbackRejectedCount}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                unityDiagnostics.initError?.let { err ->
                    Text(
                        text = "INIT ERR: $err",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                unityDiagnostics.lastBannerError?.let { err ->
                    Text(
                        text = "BANNER ERR: $err",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                if (unityDiagnostics.bannerNoFillCount > 0 || unityDiagnostics.lastBannerResult == "NO_FILL") {
                    Text(
                        text = "NO_FILL indicates Unity Ads returned no live ad inventory for this placement/device. Confirm Dashboard activation, ad unit ID, and production fill; no fake ads are shown.",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                unityDiagnostics.lastRewardedError?.let { err ->
                    Text(
                        text = "REWARDED ERR: $err",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                if (readiness.unityGameIdConfigured && readiness.unityBannerConfigured) {
                    Spacer(Modifier.height(4.dp))
                    CrimsonActionButton(
                        label = "RETRY BANNER",
                        filled = false,
                        onClick = onRetryBanner,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "system_retry_banner_button"
                    )
                }
                readiness.warnings.forEach { warning ->
                    Text(
                        text = "WARN: $warning",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
                Text(
                    text = "STORAGE PROJECTS (BACKEND ONLY): ${BackendConfig.storageProjects.joinToString(", ")}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "Neon DB & all 5 S3 keys are strictly excluded from this APK. See SETUP.md.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
        }
    }
}

@Composable
private fun ConfigStatusRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            fontFamily = MonoFontFamily,
            fontSize = 11.sp,
            color = CrimsonDeep
        )
        StateChip(
            label = if (ok) "CONFIGURED" else "MISSING",
            filled = ok
        )
    }
}
