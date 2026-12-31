package com.kanglei.sana.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.kanglei.sana.data.repository.VersionBlockInfo
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

/**
 * Full-screen update gate shown to non-admin users when their installed version
 * is below the minimum supported version or explicitly blocked by the server.
 */
@Composable
fun UpdateRequiredScreen(
    blockInfo: VersionBlockInfo,
    checking: Boolean,
    onRetry: () -> Unit
) {
    val context = LocalContext.current
    val safeDownloadUrl = blockInfo.downloadUrl?.takeIf { it.startsWith("https://") }
    val installedVersion = blockInfo.currentVersion ?: BuildConfig.VERSION_NAME

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
            .testTag("update_required_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .border(1.dp, CrimsonDeep)
                .background(PureBlack)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.SystemUpdate,
                contentDescription = stringResource(R.string.update_required_title),
                tint = CrimsonDeep,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = stringResource(R.string.update_required_title),
                color = CrimsonDeep,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 1.6.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = blockInfo.updateMessage,
                color = CrimsonDeep,
                fontFamily = MonoFontFamily,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("update_required_message")
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.update_required_version_label),
                    color = CrimsonDeep,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Text(
                    text = "INSTALLED: v$installedVersion",
                    color = CrimsonDeep,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp
                )
                Text(
                    text = "LATEST: v${blockInfo.latestVersion}",
                    color = CrimsonDeep,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp
                )
                Text(
                    text = "MINIMUM: v${blockInfo.minSupportedVersion}",
                    color = CrimsonDeep,
                    fontFamily = MonoFontFamily,
                    fontSize = 12.sp
                )
            }
            if (!safeDownloadUrl.isNullOrBlank()) {
                CrimsonActionButton(
                    label = stringResource(R.string.update_required_download_btn),
                    filled = true,
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeDownloadUrl)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "update_required_download_button"
                )
            }
            CrimsonActionButton(
                label = if (checking) stringResource(R.string.update_required_checking)
                else stringResource(R.string.update_required_retry_btn),
                filled = safeDownloadUrl.isNullOrBlank(),
                enabled = !checking,
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
                testTag = "update_required_retry_button"
            )
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
