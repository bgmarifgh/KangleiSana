package com.kanglei.sana.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun CreateAccountScreen(
    canCreateAccount: Boolean,
    isTemporarySession: Boolean,
    tempAccessRemainingMs: Long,
    loading: Boolean,
    statusMessage: String?,
    errorMessage: String?,
    onRegister: (username: String, email: String, password: String, confirmPassword: String) -> Unit,
    onBack: () -> Unit
) {
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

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
            .fillMaxSize()
            .background(PureBlack)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("register_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = CrimsonDeep
                    )
                }
                Text(
                    text = stringResource(R.string.action_create_account),
                    style = MaterialTheme.typography.titleMedium,
                    letterSpacing = 2.sp,
                    color = CrimsonDeep
                )
            }
            if (isTemporarySession && tempAccessRemainingMs > 0L) {
                Text(
                    text = "TIME ${AccessTimerClock.formatCountdown(tempAccessRemainingMs)}",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = PureBlack,
                    modifier = Modifier
                        .background(CrimsonDeep)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("register_temp_timer_badge")
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!statusMessage.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, CrimsonDeep)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "ACCOUNT ACTIVATED",
                        style = MaterialTheme.typography.labelLarge,
                        color = CrimsonDeep
                    )
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep,
                        modifier = Modifier.testTag("register_success_message")
                    )
                    CrimsonActionButton(
                        label = stringResource(R.string.cd_back),
                        filled = true,
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "register_done_back_button"
                    )
                }
            } else if (!canCreateAccount) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, CrimsonDeep)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.signup_locked_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = CrimsonDeep
                    )
                    Text(
                        text = stringResource(R.string.signup_locked_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.signup_unlocked_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = CrimsonDeep
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.auth_username_label)) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signup_username_input")
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.auth_email_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    colors = fieldColors,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signup_email_input")
                )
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
                        .testTag("signup_password_input")
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text(stringResource(R.string.auth_confirm_password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    colors = fieldColors,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("signup_confirm_password_input")
                )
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
                        label = stringResource(R.string.action_create_account),
                        icon = Icons.Default.PersonAdd,
                        filled = true,
                        onClick = { onRegister(username, email, password, confirmPassword) },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "signup_submit_button"
                    )
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, CrimsonDeep)
                        .padding(12.dp)
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep,
                        modifier = Modifier.testTag("register_error_message")
                    )
                }
            }
        }
    }
}
