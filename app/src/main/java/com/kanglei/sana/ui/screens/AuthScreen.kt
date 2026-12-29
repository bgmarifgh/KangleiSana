package com.kanglei.sana.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.FilterTabButton
import com.kanglei.sana.ui.components.KangleiSanaEmblem
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun AuthScreen(
    loading: Boolean,
    errorMessage: String?,
    configReadiness: ConfigReadiness,
    flagSecureActive: Boolean,
    onLogin: (identifier: String, password: String) -> Unit,
    onSecretCode: (code: String) -> Unit
) {
    var useSecretCode by remember { mutableStateOf(false) }
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var secretCode by remember { mutableStateOf("") }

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
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            KangleiSanaEmblem(size = 76.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.app_name).uppercase(),
                style = MaterialTheme.typography.displayLarge,
                fontSize = 28.sp,
                letterSpacing = 5.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.tagline),
                style = MaterialTheme.typography.labelMedium,
                letterSpacing = 3.sp
            )

            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_credentials),
                    selected = !useSecretCode,
                    onClick = { useSecretCode = false },
                    modifier = Modifier.weight(1f),
                    testTag = "auth_tab_login"
                )
                FilterTabButton(
                    label = stringResource(R.string.auth_mode_code),
                    selected = useSecretCode,
                    onClick = { useSecretCode = true },
                    modifier = Modifier.weight(1f),
                    testTag = "auth_tab_code"
                )
            }

            Spacer(Modifier.height(20.dp))

            if (!useSecretCode) {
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
            } else {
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
            }

            Spacer(Modifier.height(20.dp))

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .border(1.5.dp, CrimsonDeep),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = CrimsonDeep,
                        strokeWidth = 2.dp
                    )
                }
            } else {
                CrimsonActionButton(
                    label = stringResource(R.string.auth_submit),
                    icon = Icons.Default.Lock,
                    filled = true,
                    onClick = {
                        if (useSecretCode) onSecretCode(secretCode)
                        else onLogin(identifier, password)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "auth_submit_button"
                )
            }

            if (!errorMessage.isNullOrBlank()) {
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

            Spacer(Modifier.height(24.dp))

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

            Spacer(Modifier.height(20.dp))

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
