package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.models.HostingProvider
import com.example.security.ApiKeyPrefixDetector
import com.example.security.EncryptedKeyVaultManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val GEMINI_API_STUDIO_KEY_URL = "https://aistudio.google.com/apikey"

/**
 * Reusable "Smart Paste Any Key" card that automatically detects the provider from
 * key prefix (`AIza...`, `gsk_...`, `sk-or-...`, `nvapi-...`), saves it straight into
 * Android Keystore storage, and refreshes the active model pool.
 */
@Composable
fun SmartPasteAnyKeyCard(
    onSaveDetectedKey: (HostingProvider, String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    title: String = "Smart Paste Any Key",
    subtitle: String = "Auto-detects Google Gemini, Groq, OpenRouter, or NVIDIA NIM keys.",
    showRestoreVaultButton: Boolean = false,
    onRestoreVault: ((vaultJson: String, pin: String) -> Result<Int>)? = null,
    onVaultRestored: ((Int) -> Unit)? = null,
    gatewayLatencyMs: Long = 0L,
    activeProviderCount: Int = 0
) {
    val context = LocalContext.current
    var draftKey by remember { mutableStateOf("") }
    var errorHint by remember { mutableStateOf<String?>(null) }
    val detectedProvider = remember(draftKey) {
        ApiKeyPrefixDetector.detectProvider(draftKey)
    }

    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("smart_paste_any_key_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                RainbowServerBrandBadge(
                    latencyMs = gatewayLatencyMs,
                    activeProviderCount = activeProviderCount,
                    compact = true
                )
            }

            OutlinedTextField(
                value = draftKey,
                onValueChange = {
                    draftKey = it
                    errorHint = null
                },
                enabled = enabled,
                label = { Text("Paste any Free API Key (Gemini AIza..., Groq gsk_..., OpenRouter sk-or-...)") },
                placeholder = { Text("AIzaSy... / gsk_... / sk-or-... / nvapi-...") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = errorHint != null,
                supportingText = errorHint?.let { msg -> { Text(msg) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("smart_paste_key_input")
            )

            if (detectedProvider != null) {
                Surface(
                    color = Color(0xFFE6F4EA),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.testTag("smart_paste_detected_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = Color(0xFF137333),
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Detected: ${ApiKeyPrefixDetector.friendlyLabel(detectedProvider)} ✓",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF137333)
                        )
                    }
                }
            } else if (draftKey.trim().isNotEmpty()) {
                Text(
                    text = "Unrecognized prefix — expected AIza..., gsk_..., sk-or-..., or nvapi-...",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB06000)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        val trimmed = draftKey.trim()
                        val provider = ApiKeyPrefixDetector.detectProvider(trimmed)
                        if (provider == null) {
                            errorHint = "Paste a valid Gemini (AIza...), Groq (gsk_...), OpenRouter (sk-or-...), or NVIDIA (nvapi-...) key."
                        } else {
                            draftKey = ""
                            errorHint = null
                            onSaveDetectedKey(provider, trimmed)
                        }
                    },
                    enabled = enabled && detectedProvider != null,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("smart_paste_save_button")
                ) {
                    Text("Save & Activate", maxLines = 1)
                }

                OutlinedButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GEMINI_API_STUDIO_KEY_URL))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("smart_paste_get_gemini_key_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Get Free Gemini Key", maxLines = 1)
                }
            }

            if (showRestoreVaultButton && onRestoreVault != null) {
                EncryptedKeyVaultControls(
                    showExportButton = false,
                    showHelperTip = false,
                    onExportVault = { Result.failure(IllegalStateException("Export unavailable here.")) },
                    onRestoreVault = onRestoreVault,
                    onVaultRestored = { count ->
                        onVaultRestored?.invoke(count)
                    }
                )
            }
        }
    }
}

/**
 * Zero-permission SAF (`CreateDocument` / `OpenDocument`) Encrypted Key Vault controls
 * supporting PIN-protected AES-256-GCM `.smmvault` export and 1-tap restore.
 */
@Composable
fun EncryptedKeyVaultControls(
    onExportVault: (pin: String) -> Result<String>,
    onRestoreVault: (vaultJson: String, pin: String) -> Result<Int>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showExportButton: Boolean = true,
    showHelperTip: Boolean = true,
    onVaultRestored: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingExportJson by remember { mutableStateOf<String?>(null) }
    var pendingImportJson by remember { mutableStateOf<String?>(null) }
    var showExportPinDialog by remember { mutableStateOf(false) }
    var showRestorePinDialog by remember { mutableStateOf(false) }
    var pinError by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val json = pendingExportJson
        pendingExportJson = null
        if (uri != null && !json.isNullOrBlank()) {
            scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Could not open destination file.")
                }
                withContext(Dispatchers.Main) {
                    val msg = if (res.isSuccess) {
                        "Encrypted vault saved (${EncryptedKeyVaultManager.DEFAULT_VAULT_FILENAME})"
                    } else {
                        "Vault export failed: ${res.exceptionOrNull()?.localizedMessage ?: "unknown error"}"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val readRes = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Could not read selected file.")
                }
                withContext(Dispatchers.Main) {
                    if (readRes.isSuccess) {
                        pendingImportJson = readRes.getOrThrow()
                        pinError = null
                        showRestorePinDialog = true
                    } else {
                        Toast.makeText(
                            context,
                            "Unable to read vault file: ${readRes.exceptionOrNull()?.localizedMessage ?: "error"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showExportButton) {
                OutlinedButton(
                    onClick = {
                        pinError = null
                        showExportPinDialog = true
                    },
                    enabled = enabled && !isWorking,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("export_encrypted_vault_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Export Encrypted Vault", maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = {
                    openDocLauncher.launch(arrayOf("*/*"))
                },
                enabled = enabled && !isWorking,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("restore_encrypted_vault_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Upload,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Restore from Vault", maxLines = 1)
            }
        }

        if (showHelperTip) {
            Text(
                text = "Tip: Updating a new APK without uninstalling keeps your keys automatically. Use Vault if you ever uninstall or switch phones.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showExportPinDialog) {
        VaultPinDialog(
            title = "Export Encrypted Vault",
            description = "Choose a 4–16 character Vault PIN to lock your saved keys with AES-256-GCM encryption.",
            confirmLabel = "Save Encrypted Vault",
            requireConfirmation = true,
            isWorking = isWorking,
            errorMessage = pinError,
            onDismiss = {
                if (!isWorking) {
                    showExportPinDialog = false
                    pinError = null
                }
            },
            onConfirm = { pin ->
                isWorking = true
                pinError = null
                scope.launch(Dispatchers.Default) {
                    val res = onExportVault(pin)
                    withContext(Dispatchers.Main) {
                        isWorking = false
                        if (res.isSuccess) {
                            pendingExportJson = res.getOrThrow()
                            showExportPinDialog = false
                            createDocLauncher.launch(EncryptedKeyVaultManager.DEFAULT_VAULT_FILENAME)
                        } else {
                            pinError = res.exceptionOrNull()?.localizedMessage ?: "Export failed."
                        }
                    }
                }
            }
        )
    }

    if (showRestorePinDialog) {
        VaultPinDialog(
            title = "Restore from Vault",
            description = "Enter your Vault PIN to decrypt and restore all saved provider API keys.",
            confirmLabel = "Decrypt & Restore",
            requireConfirmation = false,
            isWorking = isWorking,
            errorMessage = pinError,
            onDismiss = {
                if (!isWorking) {
                    showRestorePinDialog = false
                    pendingImportJson = null
                    pinError = null
                }
            },
            onConfirm = { pin ->
                val rawJson = pendingImportJson.orEmpty()
                isWorking = true
                pinError = null
                scope.launch(Dispatchers.Default) {
                    val res = onRestoreVault(rawJson, pin)
                    withContext(Dispatchers.Main) {
                        isWorking = false
                        if (res.isSuccess) {
                            val count = res.getOrThrow()
                            showRestorePinDialog = false
                            pendingImportJson = null
                            onVaultRestored(count)
                            Toast.makeText(
                                context,
                                "Restored $count API key${if (count == 1) "" else "s"} from vault",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            pinError = res.exceptionOrNull()?.localizedMessage ?: "Wrong PIN or corrupted vault"
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun VaultPinDialog(
    title: String,
    description: String,
    confirmLabel: String,
    requireConfirmation: Boolean,
    isWorking: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val activeError = localError ?: errorMessage

    @OptIn(ExperimentalComposeUiApi::class)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = {
                        if (it.length <= EncryptedKeyVaultManager.MAX_PIN_LENGTH) {
                            pin = it
                            localError = null
                        }
                    },
                    label = { Text("Vault PIN (4–16 chars)") },
                    singleLine = true,
                    enabled = !isWorking,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = activeError != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_pin_input")
                )
                if (requireConfirmation) {
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            if (it.length <= EncryptedKeyVaultManager.MAX_PIN_LENGTH) {
                                confirmPin = it
                                localError = null
                            }
                        },
                        label = { Text("Confirm Vault PIN") },
                        singleLine = true,
                        enabled = !isWorking,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vault_pin_confirm_input")
                    )
                }
                if (activeError != null) {
                    Text(
                        text = activeError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("vault_pin_error")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = pin.trim()
                    if (trimmed.length !in EncryptedKeyVaultManager.MIN_PIN_LENGTH..EncryptedKeyVaultManager.MAX_PIN_LENGTH) {
                        localError = "Vault PIN must be ${EncryptedKeyVaultManager.MIN_PIN_LENGTH}–${EncryptedKeyVaultManager.MAX_PIN_LENGTH} characters."
                    } else if (requireConfirmation && trimmed != confirmPin.trim()) {
                        localError = "PIN entries do not match."
                    } else {
                        localError = null
                        onConfirm(trimmed)
                    }
                },
                enabled = !isWorking && pin.isNotBlank(),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("vault_pin_confirm_button")
            ) {
                if (isWorking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(confirmLabel)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isWorking,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Cancel")
            }
        }
    )
}
