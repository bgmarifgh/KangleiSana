package com.kanglei.sana.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kanglei.sana.player.PlaybackSpeedPolicy
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

/**
 * Accessible playback speed selector shared between FeedScreen and OverlayPlayerScreen.
 * Uses strict #8B0000 / #000000 styling with 48.dp minimum touch target and one-tap reset to 1.0x.
 */
@Composable
fun PlaybackSpeedButton(
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val safeSpeed = PlaybackSpeedPolicy.sanitizeSpeed(currentSpeed)
    val label = PlaybackSpeedPolicy.formatSpeed(safeSpeed)
    val isModified = safeSpeed != PlaybackSpeedPolicy.DEFAULT_SPEED

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .background(if (isModified) CrimsonDeep else PureBlack)
                .border(1.dp, CrimsonDeep)
                .semantics { contentDescription = "Playback speed $label. Double tap to change." }
                .clickable { expanded = true }
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(testTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Speed,
                contentDescription = null,
                tint = if (isModified) PureBlack else CrimsonDeep,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp,
                color = if (isModified) PureBlack else CrimsonDeep
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .background(PureBlack)
                .border(1.dp, CrimsonDeep)
        ) {
            PlaybackSpeedPolicy.SUPPORTED_SPEEDS.forEach { option ->
                val selected = option == safeSpeed
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (option == PlaybackSpeedPolicy.DEFAULT_SPEED) "1.0x (NORMAL)" else PlaybackSpeedPolicy.formatSpeed(option),
                            fontFamily = MonoFontFamily,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 12.sp,
                            color = if (selected) PureBlack else CrimsonDeep
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelectSpeed(option)
                    },
                    modifier = Modifier
                        .background(if (selected) CrimsonDeep else PureBlack)
                        .testTag("${testTag}_${PlaybackSpeedPolicy.formatSpeed(option)}")
                )
            }
            if (isModified) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "RESET 1.0x",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = CrimsonDeep
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelectSpeed(PlaybackSpeedPolicy.DEFAULT_SPEED)
                    },
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .testTag("${testTag}_reset")
                )
            }
        }
    }
}
