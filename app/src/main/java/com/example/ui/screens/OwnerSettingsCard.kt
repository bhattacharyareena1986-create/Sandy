package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.fusion.OwnerModelDefinition
import com.example.fusion.OwnerModelVaultStore
import com.example.orchestration.FreeTierGuard

@OptIn(ExperimentalLayoutApi::class)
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
    ownerModels: List<OwnerModelDefinition> = emptyList(),
    ownerVaultStatusMessage: String? = null,
    onExportOwnerModels: ((Uri) -> Unit)? = null,
    onImportOwnerModels: ((Uri) -> Unit)? = null,
    onCreateCustomOwnerModel: ((displayName: String, systemDirective: String, providerOrder: List<String>, thinkingMode: String) -> Unit)? = null,
    onDeleteCustomOwnerModel: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    LocalContext.current
    var passcodeInput by remember { mutableStateOf("") }
    var confirmInput by remember { mutableStateOf("") }
    var currentInput by remember { mutableStateOf("") }
    var newInput by remember { mutableStateOf("") }
    var showResetDialog by remember { mutableStateOf(false) }
    var showCreateCustomDialog by remember { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            onExportOwnerModels?.invoke(uri)
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportOwnerModels?.invoke(uri)
        }
    }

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

            // Owner Models & Backup Vault Card
            val effectiveModels = ownerModels.ifEmpty { OwnerModelVaultStore.defaultBuiltInOwnerModels() }
            val builtInCount = effectiveModels.count { it.isBuiltIn }
            val customModels = effectiveModels.filterNot { it.isBuiltIn }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("owner_models_vault_card")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = "Owner Models Vault",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Owner Models & Backup Vault",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "$builtInCount core Owner formulas (incl. Fable 5.2) + ${customModels.size} custom saved locally",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (!ownerVaultStatusMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = ownerVaultStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                exportBackupLauncher.launch(OwnerModelVaultStore.suggestedBackupFileName())
                            },
                            enabled = onExportOwnerModels != null,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("export_owner_models_button")
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export Owner Models Backup (.json)")
                        }

                        OutlinedButton(
                            onClick = {
                                importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            enabled = onImportOwnerModels != null,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("import_owner_models_button")
                        ) {
                            Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import / Restore Owner Models (.json)")
                        }

                        Button(
                            onClick = { showCreateCustomDialog = true },
                            enabled = onCreateCustomOwnerModel != null,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("create_custom_owner_model_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("+ Create Custom Owner Model")
                        }
                    }

                    if (showCreateCustomDialog && onCreateCustomOwnerModel != null) {
                        var customName by remember { mutableStateOf("") }
                        var customDirective by remember { mutableStateOf("") }
                        var thinkingMode by remember { mutableStateOf("CRITICAL") }
                        val availableProviders = remember {
                            listOf(
                                "FIREBASE_AI_LOGIC" to "Gemini",
                                "NVIDIA_NIM" to "NVIDIA",
                                "OPENROUTER_FREE" to "OpenRouter",
                                "GROQ" to "Groq",
                                "MISTRAL_DIRECT" to "Mistral",
                                "CEREBRAS" to "Cerebras"
                            )
                        }
                        val selectedProviders = remember {
                            mutableStateListOf("FIREBASE_AI_LOGIC", "NVIDIA_NIM", "OPENROUTER_FREE", "GROQ")
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("create_custom_owner_model_form")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Create Custom Owner Model",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedTextField(
                                    value = customName,
                                    onValueChange = { customName = it },
                                    label = { Text("Model Name (e.g. Fable Shader Pro)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("custom_owner_name_input")
                                )
                                OutlinedTextField(
                                    value = customDirective,
                                    onValueChange = { customDirective = it },
                                    label = { Text("Role & System Directive") },
                                    singleLine = false,
                                    maxLines = 4,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 80.dp)
                                        .testTag("custom_owner_directive_input")
                                )
                                Text(
                                    text = "Provider Priority Order ($0.00 Free Pool)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    availableProviders.forEach { (id, label) ->
                                        val isSelected = id in selectedProviders
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = {
                                                if (isSelected && selectedProviders.size > 1) {
                                                    selectedProviders.remove(id)
                                                } else if (!isSelected) {
                                                    selectedProviders.add(id)
                                                }
                                            },
                                            label = { Text(label, maxLines = 1) },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        )
                                    }
                                }
                                Text(
                                    text = "Default Thinking Mode",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    listOf("NORMAL" to "Normal", "HIGH" to "High", "CRITICAL" to "Critical", "SUPER_EXTREME" to "Ultra")
                                        .forEach { (mode, label) ->
                                            FilterChip(
                                                selected = thinkingMode == mode,
                                                onClick = { thinkingMode = mode },
                                                label = { Text(label, maxLines = 1) },
                                                modifier = Modifier.minimumInteractiveComponentSize()
                                            )
                                        }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = { showCreateCustomDialog = false },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text("Cancel")
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        onClick = {
                                            onCreateCustomOwnerModel(
                                                customName,
                                                customDirective,
                                                selectedProviders.toList(),
                                                thinkingMode
                                            )
                                            showCreateCustomDialog = false
                                        },
                                        enabled = customName.trim().isNotEmpty() && customDirective.trim().isNotEmpty(),
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("confirm_create_custom_owner_button")
                                    ) {
                                        Text("Save to Vault")
                                    }
                                }
                            }
                        }
                    }

                    if (customModels.isNotEmpty()) {
                        HorizontalDivider()
                        customModels.forEach { custom ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = custom.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "${custom.defaultThinkingMode} • ${custom.preferredProviderOrder.take(3).joinToString(" -> ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (onDeleteCustomOwnerModel != null) {
                                    IconButton(
                                        onClick = { onDeleteCustomOwnerModel(custom.id) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Delete,
                                            contentDescription = "Delete ${custom.displayName}",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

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
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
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
