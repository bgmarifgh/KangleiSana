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
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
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
import com.kanglei.sana.ads.UnityAdsDiagnostics
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatRemaining
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun SystemScreen(
    session: StoredSession?,
    flagSecureActive: Boolean,
    readiness: ConfigReadiness,
    unityStatus: String,
    unityDiagnostics: UnityAdsDiagnostics = UnityAdsDiagnostics(),
    onSignOut: () -> Unit
) {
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
                text = "SYSTEM",
                style = MaterialTheme.typography.headlineMedium,
                letterSpacing = 3.sp
            )
            Text(
                text = "COM.KANGLEI.SANA · MIN API 29",
                style = MaterialTheme.typography.labelSmall
            )
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("SESSION", style = MaterialTheme.typography.labelLarge)
                if (session != null) {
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
                    Spacer(Modifier.height(6.dp))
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
                        text = stringResource(R.string.security_flag_active),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                StateChip(
                    label = if (flagSecureActive) "FLAG_SECURE ON" else "FLAG_SECURE OFF",
                    filled = flagSecureActive
                )
                Text(
                    text = stringResource(R.string.security_flag_disclaimer),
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
                    text = "UNITY SDK: $unityStatus · MODE: ${unityDiagnostics.mode} · INIT: ${if (unityDiagnostics.initialized) "OK" else "NO"}",
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Text(
                    text = "BANNER: ${unityDiagnostics.bannerState} · REWARDED: ${unityDiagnostics.rewardedState}",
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
                unityDiagnostics.lastRewardedError?.let { err ->
                    Text(
                        text = "REWARDED ERR: $err",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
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
