package com.kanglei.sana.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.ads.AdRewardOutcome
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.data.remote.TicketSummaryDto
import com.kanglei.sana.ui.TicketBalanceFormatter
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.FilterTabButton
import com.kanglei.sana.ui.components.KangleiSanaEmblem
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

private enum class AuthTab {
    LOGIN,
    KEY,
    FREE,
    SIGNUP,
    OWNER
}

@Composable
fun AuthScreen(
    loading: Boolean,
    errorMessage: String?,
    configReadiness: ConfigReadiness,
    flagSecureActive: Boolean,
    ownerContactDestination: String?,
    rewardedAdsEnabled: Boolean,
    adsManager: UnityAdsManager,
    ticketSummary: TicketSummaryDto,
    freeAccessLoading: Boolean,
    freeAccessStatus: String?,
    freeAccessError: String?,
    freeAccessDiagnostic: String?,
    tempAccessRemainingMs: Long,
    onLogin: (identifier: String, password: String) -> Unit,
    onSecretCode: (code: String) -> Unit,
    onFreeAdOutcome: (AdRewardOutcome) -> Unit,
    onRedeemAvailable: () -> Unit,
    onRefreshTickets: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity

    var selectedTab by remember { mutableStateOf(AuthTab.LOGIN) }
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var secretCode by remember { mutableStateOf("") }
    var contactLaunchError by remember { mutableStateOf<String?>(null) }

    val safeContactDestination = remember(ownerContactDestination) {
        val raw = ownerContactDestination?.trim().orEmpty()
        val allowed = listOf("https://", "tg:", "mailto:", "tel:")
        if (raw.isNotEmpty() && allowed.any { raw.startsWith(it, ignoreCase = true) }) raw else null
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            KangleiSanaEmblem(size = 72.dp)
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.app_name).uppercase(),
                style = MaterialTheme.typography.displayLarge,
                fontSize = 26.sp,
                letterSpacing = 5.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.tagline),
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 3.sp
            )

            // Visible server-backed Saved Tickets counter badge
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .border(1.dp, CrimsonDeep)
                    .clickable {
                        onRefreshTickets()
                        selectedTab = AuthTab.FREE
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("auth_saved_tickets_badge"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ConfirmationNumber,
                    contentDescription = stringResource(R.string.cd_open_tickets),
                    tint = CrimsonDeep
                )
                Text(
                    text = "Saved Tickets: ${ticketSummary.available}",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = CrimsonDeep
                )
            }

            Spacer(Modifier.height(20.dp))

            // Access method selector strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_credentials),
                    selected = selectedTab == AuthTab.LOGIN,
                    onClick = { selectedTab = AuthTab.LOGIN },
                    testTag = "auth_tab_login"
                )
                FilterTabButton(
                    label = "KEY",
                    selected = selectedTab == AuthTab.KEY,
                    onClick = { selectedTab = AuthTab.KEY },
                    testTag = "auth_tab_code"
                )
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_free),
                    selected = selectedTab == AuthTab.FREE,
                    onClick = {
                        onRefreshTickets()
                        selectedTab = AuthTab.FREE
                    },
                    testTag = "auth_tab_free"
                )
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_signup),
                    selected = selectedTab == AuthTab.SIGNUP,
                    onClick = { selectedTab = AuthTab.SIGNUP },
                    testTag = "auth_tab_signup"
                )
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_owner),
                    selected = selectedTab == AuthTab.OWNER,
                    onClick = {
                        contactLaunchError = null
                        selectedTab = AuthTab.OWNER
                    },
                    testTag = "auth_tab_owner"
                )
            }

            Spacer(Modifier.height(20.dp))

            when (selectedTab) {
                AuthTab.LOGIN -> {
                    OutlinedTextField(
                        value = identifier,
                        onValueChange = { identifier = it },
                        label = { Text(stringResource(R.string.auth_identifier_label)) },
                        singleLine = true,
                        colors = fieldColors,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_identifier_input")
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.auth_password_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = fieldColors,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_password_input")
                    )
                    Spacer(Modifier.height(18.dp))
                    AuthSubmitOrLoader(
                        loading = loading,
                        label = stringResource(R.string.auth_submit),
                        icon = Icons.Default.Lock,
                        onClick = { onLogin(identifier, password) },
                        testTag = "auth_submit_button"
                    )
                }

                AuthTab.KEY -> {
                    Text(
                        text = "Enter an owner-issued secret access key.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = secretCode,
                        onValueChange = { secretCode = it },
                        label = { Text(stringResource(R.string.auth_secret_code_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = fieldColors,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_secret_code_input")
                    )
                    Spacer(Modifier.height(18.dp))
                    AuthSubmitOrLoader(
                        loading = loading,
                        label = stringResource(R.string.auth_submit),
                        icon = Icons.Default.Key,
                        onClick = { onSecretCode(secretCode) },
                        testTag = "auth_submit_button"
                    )
                }

                AuthTab.FREE -> {
                    val availableCount = ticketSummary.available.coerceAtLeast(0)
                    val availableMins = TicketBalanceFormatter.availableMinutes(ticketSummary)
                    val redeemLabel = TicketBalanceFormatter.redeemActionLabel(ticketSummary)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, CrimsonDeep)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.free_access_title),
                            style = MaterialTheme.typography.headlineMedium,
                            fontSize = 18.sp,
                            letterSpacing = 3.sp,
                            color = CrimsonDeep,
                            modifier = Modifier.testTag("free_access_title")
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, CrimsonDeep)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Saved Tickets: $availableCount",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = CrimsonDeep,
                                modifier = Modifier.testTag("free_saved_tickets_count")
                            )
                            Text(
                                text = if (availableCount > 0) {
                                    "Worth $availableMins ${if (availableMins == 1) "minute" else "minutes"} of temporary access. Each completed rewarded ad earns 1 ticket."
                                } else {
                                    stringResource(R.string.free_no_tickets_message)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = CrimsonDeep,
                                modifier = Modifier.testTag("free_saved_tickets_subtitle")
                            )
                        }

                        if (tempAccessRemainingMs > 0L) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, CrimsonDeep)
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = "Active ticket time: ${AccessTimerClock.formatCountdown(tempAccessRemainingMs)} (re-authentication required)",
                                    fontFamily = MonoFontFamily,
                                    fontSize = 10.sp,
                                    color = CrimsonDeep,
                                    modifier = Modifier.testTag("free_active_timer_note")
                                )
                            }
                        }

                        if (freeAccessLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .border(1.5.dp, CrimsonDeep),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = CrimsonDeep, strokeWidth = 2.dp)
                            }
                        } else {
                            CrimsonActionButton(
                                label = stringResource(R.string.action_watch_ads_earn_tickets),
                                icon = Icons.Default.PlayCircle,
                                filled = true,
                                enabled = activity != null,
                                onClick = {
                                    if (activity != null) {
                                        adsManager.showRewardedAd(
                                            activity = activity,
                                            enabledByBackend = rewardedAdsEnabled,
                                            onResult = onFreeAdOutcome
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "free_watch_ad_button"
                            )

                            if (availableCount > 0) {
                                CrimsonActionButton(
                                    label = redeemLabel,
                                    icon = Icons.Default.ConfirmationNumber,
                                    filled = false,
                                    enabled = true,
                                    onClick = onRedeemAvailable,
                                    modifier = Modifier.fillMaxWidth(),
                                    testTag = "free_redeem_available_button"
                                )
                            }
                        }

                        if (!freeAccessStatus.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, CrimsonDeep)
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = freeAccessStatus,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CrimsonDeep,
                                    modifier = Modifier.testTag("free_access_status")
                                )
                            }
                        }

                        if (!freeAccessError.isNullOrBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.5.dp, CrimsonDeep)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = freeAccessError,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CrimsonDeep,
                                    modifier = Modifier.testTag("free_access_error")
                                )
                                if (!freeAccessDiagnostic.isNullOrBlank()) {
                                    Text(
                                        text = freeAccessDiagnostic,
                                        fontFamily = MonoFontFamily,
                                        fontSize = 9.sp,
                                        color = CrimsonDeep,
                                        modifier = Modifier.testTag("free_access_diagnostic")
                                    )
                                }
                            }
                        }
                    }
                }

                AuthTab.SIGNUP -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, CrimsonDeep)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = stringResource(R.string.signup_locked_title),
                                tint = CrimsonDeep
                            )
                            Text(
                                text = stringResource(R.string.signup_locked_title),
                                style = MaterialTheme.typography.labelLarge,
                                color = CrimsonDeep,
                                modifier = Modifier.testTag("signup_locked_title")
                            )
                        }
                        Text(
                            text = stringResource(R.string.signup_locked_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = CrimsonDeep,
                            modifier = Modifier.testTag("signup_locked_body")
                        )
                        Text(
                            text = "After redeeming your ticket, open CREATE ACCOUNT from Home. Remaining ticket time is preserved.",
                            style = MaterialTheme.typography.labelSmall,
                            color = CrimsonDeep
                        )
                        CrimsonActionButton(
                            label = stringResource(R.string.action_go_to_free),
                            icon = Icons.Default.PlayCircle,
                            filled = true,
                            onClick = {
                                onRefreshTickets()
                                selectedTab = AuthTab.FREE
                            },
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "signup_go_to_free_button"
                        )
                    }
                }

                AuthTab.OWNER -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, CrimsonDeep)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "CONTACT THE OWNER",
                            style = MaterialTheme.typography.labelLarge,
                            color = CrimsonDeep
                        )
                        if (safeContactDestination != null) {
                            Text(
                                text = "Open the configured contact channel to reach the archive owner.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CrimsonDeep
                            )
                            CrimsonActionButton(
                                label = stringResource(R.string.action_contact_owner),
                                icon = Icons.AutoMirrored.Filled.OpenInNew,
                                filled = true,
                                onClick = {
                                    val action = if (safeContactDestination.startsWith("mailto:", ignoreCase = true)) {
                                        Intent.ACTION_SENDTO
                                    } else {
                                        Intent.ACTION_VIEW
                                    }
                                    val intent = Intent(action, Uri.parse(safeContactDestination))
                                    val launched = runCatching { context.startActivity(intent) }.isSuccess
                                    contactLaunchError = if (launched) null else "No compatible app is available to open owner contact."
                                },
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "owner_contact_button"
                            )
                            if (!contactLaunchError.isNullOrBlank()) {
                                Text(
                                    text = contactLaunchError!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CrimsonDeep
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.owner_contact_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                color = CrimsonDeep,
                                modifier = Modifier.testTag("owner_contact_unavailable")
                            )
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank() && selectedTab != AuthTab.FREE && selectedTab != AuthTab.SIGNUP) {
                Spacer(Modifier.height(16.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, CrimsonDeep)
                        .padding(12.dp)
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep
                    )
                }
            }

            Spacer(Modifier.height(22.dp))

            if (!configReadiness.backendApiConfigured) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.auth_backend_unconfigured),
                        style = MaterialTheme.typography.labelLarge,
                        color = CrimsonDeep
                    )
                    Text(
                        text = stringResource(R.string.auth_backend_unconfigured_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "MISSING: ${configReadiness.missingItems.joinToString(" | ")}",
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        color = CrimsonDeep
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = stringResource(R.string.cd_shield),
                    tint = CrimsonDeep
                )
                Text(
                    text = if (flagSecureActive) "FLAG_SECURE ACTIVE" else "FLAG_SECURE INACTIVE",
                    style = MaterialTheme.typography.labelSmall,
                    color = CrimsonDeep
                )
            }
        }
    }
}

@Composable
private fun AuthSubmitOrLoader(
    loading: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    testTag: String
) {
    if (loading) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .border(1.5.dp, CrimsonDeep),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = CrimsonDeep, strokeWidth = 2.dp)
        }
    } else {
        CrimsonActionButton(
            label = label,
            icon = icon,
            filled = true,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            testTag = testTag
        )
    }
}
