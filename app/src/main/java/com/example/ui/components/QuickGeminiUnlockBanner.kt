package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.example.models.HostingProvider

/**
 * Zero-friction first-run inline setup banner shown whenever zero active models are configured.
 * Delegates to [SmartPasteAnyKeyCard] for prefix auto-detection (`AIza...`, `gsk_...`,
 * `sk-or-...`, `nvapi-...`) plus optional 1-tap encrypted Vault restore.
 */
@Composable
fun QuickGeminiUnlockBanner(
    onSaveAndUnlock: (String) -> Unit,
    modifier: Modifier = Modifier,
    onSaveDetectedProvider: ((HostingProvider, String) -> Unit)? = null,
    onRestoreVault: ((vaultJson: String, pin: String) -> Result<Int>)? = null,
    onVaultRestored: ((Int) -> Unit)? = null
) {
    SmartPasteAnyKeyCard(
        title = "Quick Unlock (10 Seconds)",
        subtitle = "Paste any free API key to activate models immediately, or restore your encrypted Vault.",
        onSaveDetectedKey = { provider, key ->
            if (onSaveDetectedProvider != null) {
                onSaveDetectedProvider(provider, key)
            } else {
                onSaveAndUnlock(key)
            }
        },
        showRestoreVaultButton = onRestoreVault != null,
        onRestoreVault = onRestoreVault,
        onVaultRestored = onVaultRestored,
        modifier = modifier
    )
}
