package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.orchestration.FreeTierGuard

@Composable
fun OwnerSettingsCard(
    isPasscodeConfigured: Boolean,
    isUnlocked: Boolean,
    statusMessage: String?,
    onSetupPasscode: (String) -> Unit,
    onUnlock: (String) -> Unit,
    onLock: () -> Unit,
    onChangePasscode: (String, String) -> Unit,
    onResetAndWipeKeys: () -> Unit,
    modifier: Modifier = Modifier
) {
    var passcodeInput by remember { mutableStateOf("") }
    var confirmInput by remember { mutableStateOf("") }
    var currentInput by remember { mutableStateOf("") }
    var newInput by remember { mutableStateOf("") }
    var showResetDialog by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (isUnlocked || !isPasscodeConfigured) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    contentDescription = "Owner security status",
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "18. Owner Settings & Access Protection",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "Protects local administrative controls and API key configuration with PBKDF2-HMAC-SHA256 + Android Keystore. This local lock never bypasses third-party subscriptions or unlocks paid APIs.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!statusMessage.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            when {
                !isPasscodeConfigured -> {
                    Text(
                        text = "Establish Owner Passcode (minimum 6 characters)",
                        style = MaterialTheme.typography.labelLarge
                    )
                    OutlinedTextField(
                        value = passcodeInput,
                        onValueChange = { passcodeInput = it },
                        label = { Text("Create Owner Passcode") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_setup_passcode_input")
                    )
                    OutlinedTextField(
                        value = confirmInput,
                        onValueChange = { confirmInput = it },
                        label = { Text("Confirm Passcode") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_setup_confirm_input")
                    )
                    Button(
                        onClick = {
                            if (passcodeInput == confirmInput) {
                                onSetupPasscode(passcodeInput)
                                passcodeInput = ""
                                confirmInput = ""
                            }
                        },
                        enabled = passcodeInput.length >= 6 && passcodeInput == confirmInput,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_create_passcode_button")
                    ) {
                        Text("Enable Owner Protection")
                    }
                }

                !isUnlocked -> {
                    OutlinedTextField(
                        value = passcodeInput,
                        onValueChange = { passcodeInput = it },
                        label = { Text("Enter Owner Passcode") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_unlock_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onUnlock(passcodeInput)
                                passcodeInput = ""
                            },
                            enabled = passcodeInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("owner_unlock_button")
                        ) {
                            Text("Unlock")
                        }
                        OutlinedButton(
                            onClick = { showResetDialog = true },
                            modifier = Modifier.testTag("owner_reset_button")
                        ) {
                            Text("Reset")
                        }
                    }
                }

                else -> {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "Spend Guard Locked at MAX_ALLOWED_API_COST = $${FreeTierGuard.MAX_ALLOWED_API_COST}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    OutlinedTextField(
                        value = currentInput,
                        onValueChange = { currentInput = it },
                        label = { Text("Current Passcode") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newInput,
                        onValueChange = { newInput = it },
                        label = { Text("New Passcode (min 6 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onChangePasscode(currentInput, newInput)
                                currentInput = ""
                                newInput = ""
                            },
                            enabled = currentInput.isNotBlank() && newInput.length >= 6,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Update Passcode")
                        }
                        OutlinedButton(
                            onClick = onLock,
                            modifier = Modifier.testTag("owner_lock_button")
                        ) {
                            Text("Lock")
                        }
                    }
                    TextButton(
                        onClick = { showResetDialog = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text("Reset Passcode & Wipe Stored API Keys")
                    }
                }
            }
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Reset Owner Credential?") },
            text = {
                Text("For security, resetting the owner passcode also wipes all locally stored provider API keys from Android Keystore. Firebase AI Logic remains active via App Check.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetAndWipeKeys()
                        showResetDialog = false
                    }
                ) {
                    Text("Reset & Wipe Keys", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
