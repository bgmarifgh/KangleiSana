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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.data.remote.TicketRecordDto
import com.kanglei.sana.data.remote.TicketSummaryDto
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated Saved Tickets screen strictly separate from Saved Videos and Watched History.
 * Ticket counts and statuses are server-backed and cannot be edited locally.
 */
@Composable
fun TicketsScreen(
    summary: TicketSummaryDto,
    tickets: List<TicketRecordDto>,
    isTemporarySession: Boolean,
    tempAccessRemainingMs: Long,
    onRefresh: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("tickets_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.saved_tickets_title),
                        style = MaterialTheme.typography.headlineMedium,
                        letterSpacing = 3.sp
                    )
                    Text(
                        text = "Saved Tickets: ${summary.available}",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = CrimsonDeep,
                        modifier = Modifier.testTag("tickets_saved_counter")
                    )
                }
                CrimsonActionButton(
                    label = stringResource(R.string.action_refresh),
                    icon = Icons.Default.Refresh,
                    filled = false,
                    onClick = onRefresh,
                    testTag = "tickets_refresh_button"
                )
            }
        }

        if (isTemporarySession && tempAccessRemainingMs > 0L) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrimsonDeep)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "ACTIVE TEMPORARY ACCESS",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = PureBlack
                    )
                    Text(
                        text = AccessTimerClock.formatCountdown(tempAccessRemainingMs),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = PureBlack
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TicketStatBox("TOTAL", summary.total, Modifier.weight(1f))
                TicketStatBox("AVAILABLE", summary.available, Modifier.weight(1f))
                TicketStatBox("REDEEMED", summary.redeemed, Modifier.weight(1f))
                TicketStatBox("EXPIRED", summary.expired, Modifier.weight(1f))
            }
        }

        item {
            Text(
                text = "TICKET HISTORY (SYNCED WITH SERVER · READ ONLY)",
                style = MaterialTheme.typography.labelSmall
            )
        }

        if (tickets.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ConfirmationNumber,
                        contentDescription = null,
                        tint = CrimsonDeep
                    )
                    Text(
                        text = "NO TICKETS YET",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Use Watch Ads to Earn Tickets on the Access screen (FREE tab). Each completed rewarded ad earns 1 ticket worth 1 minute.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep
                    )
                }
            }
        } else {
            items(tickets, key = { it.id }) { ticket ->
                TicketHistoryRow(ticket)
            }
        }
    }
}

@Composable
private fun TicketStatBox(label: String, count: Int, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .border(1.dp, CrimsonDeep)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = count.toString(),
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = CrimsonDeep
        )
        Text(
            text = label,
            fontFamily = MonoFontFamily,
            fontSize = 8.sp,
            letterSpacing = 0.6.sp,
            color = CrimsonDeep
        )
    }
}

@Composable
private fun TicketHistoryRow(ticket: TicketRecordDto) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    val createdStr = remember(ticket.issuedAtEpochMs) {
        formatter.format(Date(ticket.issuedAtEpochMs))
    }
    val redeemedStr = remember(ticket.redeemedAtEpochMs) {
        ticket.redeemedAtEpochMs?.let { formatter.format(Date(it)) }
    }
    val expiresStr = remember(ticket.expiresAtEpochMs) {
        formatter.format(Date(ticket.expiresAtEpochMs))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, CrimsonDeep)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${ticket.ticketCodeMasked} · ${ticket.rewardMinutes} MIN",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
                color = CrimsonDeep
            )
            StateChip(
                label = ticket.status,
                filled = ticket.status == "AVAILABLE"
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "1 AD = 1 MIN · ISSUED: $createdStr",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            color = CrimsonDeep
        )
        Text(
            text = if (redeemedStr != null) "REDEEMED: $redeemedStr" else "EXPIRES: $expiresStr",
            fontFamily = MonoFontFamily,
            fontSize = 10.sp,
            color = CrimsonDeep
        )
    }
}
