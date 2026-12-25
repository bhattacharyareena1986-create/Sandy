package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.security.FirebaseAuthDiagnostics
import com.example.security.FirebaseAuthPreflight
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Compact 1-tap Firebase & Google Sign-In Setup Diagnostic Card.
 * Displays live config status, Play Services readiness, package name, SHA-1, and SHA-256
 * with 1-tap copy actions and a 4-step checklist whenever Firebase config is missing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirebaseAuthDiagnosticCard(
    modifier: Modifier = Modifier,
    refreshTrigger: Any? = Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var refreshNonce by remember { mutableIntStateOf(0) }
    val diagnostics: FirebaseAuthDiagnostics = remember(context, refreshNonce, refreshTrigger) {
        FirebaseAuthPreflight.getDiagnostics(context)
    }

    val isFullyReady = diagnostics.readiness.isReady && diagnostics.playServicesAvailable

    fun copyField(label: String, value: String) {
        clipboard.setText(AnnotatedString(value))
        Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (isFullyReady) {
                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.outline
                },
                shape = RoundedCornerShape(12.dp)
            )
            .testTag("firebase_auth_diagnostic_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Security,
                        contentDescription = null,
                        tint = if (isFullyReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Firebase & Google Sign-In Diagnostics",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = { refreshNonce += 1 },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("firebase_diag_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh Firebase diagnostics",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Live status badges
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiagnosticStatusBadge(
                    label = diagnostics.firebaseStatusBadge,
                    ok = diagnostics.isFirebaseAppInitialized,
                    testTag = "firebase_diag_config_badge"
                )
                DiagnosticStatusBadge(
                    label = if (diagnostics.hasDefaultWebClientId) "Web Client ID: Configured" else "Web Client ID: Missing",
                    ok = diagnostics.hasDefaultWebClientId,
                    testTag = "firebase_diag_client_id_badge"
                )
                DiagnosticStatusBadge(
                    label = "Play Services: ${diagnostics.playServicesStatusLabel}",
                    ok = diagnostics.playServicesAvailable,
                    testTag = "firebase_diag_gms_badge"
                )
            }

            if (diagnostics.hasDefaultWebClientId) {
                Text(
                    text = "Client ID source: ${diagnostics.resolvedWebClientIdSource}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (diagnostics.resourceProbeSummary.isNotBlank()) {
                Text(
                    text = "APK resources: ${diagnostics.resourceProbeSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = JetBrainsMonoFontFamily,
                    color = if (diagnostics.missingResources.isEmpty()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.testTag("firebase_diag_resources_summary")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            CopyableDiagnosticRow(
                label = "Package Name",
                value = diagnostics.packageName,
                testTag = "firebase_diag_copy_package",
                onCopy = { copyField("package name", diagnostics.packageName) }
            )
            CopyableDiagnosticRow(
                label = "SHA-1",
                value = diagnostics.sha1,
                testTag = "firebase_diag_copy_sha1",
                onCopy = { copyField("SHA-1 fingerprint", diagnostics.sha1) }
            )
            CopyableDiagnosticRow(
                label = "SHA-256",
                value = diagnostics.sha256,
                testTag = "firebase_diag_copy_sha256",
                onCopy = { copyField("SHA-256 fingerprint", diagnostics.sha256) }
            )

            if (!diagnostics.readiness.isReady) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .padding(10.dp)
                        .testTag("firebase_diag_checklist"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Quick 2-Minute Setup Checklist",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "1. Open Firebase Console → Add Android app ${diagnostics.packageName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "2. Enable Authentication → Sign-in method → Google",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "3. Paste the copied SHA-1 & SHA-256 fingerprints",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "4. Download google-services.json into app/google-services.json and rebuild with incremented versionCode.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                Text(
                    text = diagnostics.remediationHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DiagnosticStatusBadge(
    label: String,
    ok: Boolean,
    testTag: String
) {
    Surface(
        color = if (ok) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(999.dp),
        modifier = Modifier.testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (ok) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun CopyableDiagnosticRow(
    label: String,
    value: String,
    testTag: String,
    onCopy: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.size(2.dp))
        IconButton(
            onClick = onCopy,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag(testTag)
        ) {
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = "Copy $label",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
