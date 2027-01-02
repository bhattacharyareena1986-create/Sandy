package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.crash.CrashGuard
import com.example.database.SuperMixedDatabase
import com.example.diagnostics.ForensicErrorStore
import com.example.network.LiveNetSource
import com.example.network.NetworkStatus
import com.example.repositories.NetMode
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.tactilePressScale

@Composable
fun NetworkStatusPill(
    status: NetworkStatus,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val isOnline = status.isOnline
    val bgColor = if (isOnline) {
        tokens.colors.secondaryAccent.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val fgColor = if (isOnline) {
        tokens.colors.secondaryAccent
    } else {
        MaterialTheme.colorScheme.error
    }
    val borderColor = fgColor.copy(alpha = 0.45f)
    val labelText = when (status) {
        NetworkStatus.ONLINE_WIFI -> "Online"
        NetworkStatus.ONLINE_CELLULAR -> "Online"
        NetworkStatus.METERED -> "Metered"
        NetworkStatus.OFFLINE -> "Offline Mode — History Available"
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.testTag("network_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isOnline) Icons.Outlined.Wifi else Icons.Outlined.CloudOff,
                contentDescription = status.label,
                tint = fgColor,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = labelText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = fgColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun NetModeTogglePill(
    mode: NetMode,
    isFetching: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val isActive = mode != NetMode.OFF
    val tint = when (mode) {
        NetMode.OFF -> tokens.colors.secondaryText
        NetMode.AUTO -> tokens.colors.primaryAccent
        NetMode.LIVE -> tokens.colors.secondaryAccent
    }
    Surface(
        onClick = onClick,
        color = if (isActive) tint.copy(alpha = 0.14f) else tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, tint.copy(alpha = if (isActive) 0.55f else 0.30f)),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .tactilePressScale()
            .testTag("composer_net_mode_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Language,
                contentDescription = "Toggle live internet mode",
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = if (isFetching) "Net..." else "Net: ${mode.badgeLabel}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1
            )
        }
    }
}

@Composable
fun SourcesCheckedChip(
    sources: List<LiveNetSource>,
    latencyMs: Long = 0L,
    modifier: Modifier = Modifier
) {
    if (sources.isEmpty()) return
    val context = LocalContext.current
    val tokens = SuperMixedDesign.tokens
    var expanded by remember { mutableStateOf(false) }

    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        border = BorderStroke(1.dp, tokens.colors.primaryAccent.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("sources_checked_chip")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Language,
                        contentDescription = null,
                        tint = tokens.colors.primaryAccent,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = buildString {
                            append("Sources Checked (${sources.size})")
                            if (latencyMs > 0L) append(" • ${latencyMs}ms")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.primaryAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse sources" else "Expand sources",
                    tint = tokens.colors.secondaryText
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    sources.forEach { src ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .clickable {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(src.url)).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(intent)
                                    }.onFailure {
                                        Toast.makeText(context, "Unable to open link.", Toast.LENGTH_SHORT).show()
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = src.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${src.sourceKind} • ${src.latencyMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Outlined.OpenInNew,
                                    contentDescription = "Open source link",
                                    tint = tokens.colors.primaryAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DiagnosticsCrashLogSectionContent(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showCrashDialog by remember { mutableStateOf(false) }
    var lastCrashText by remember { mutableStateOf(CrashGuard.readLastCrashLog(context)) }
    var safeMode by remember { mutableStateOf(CrashGuard.isSafeModeEnabled(context)) }
    val dbFallback = SuperMixedDatabase.isUsingFallbackInMemoryDb

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = if (safeMode) "Safe Mode is ACTIVE (cloud startup checks paused)." else "Crash-Shield Active • Normal Boot",
            style = MaterialTheme.typography.bodySmall,
            color = if (safeMode) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
        )
        if (dbFallback) {
            Text(
                text = "Storage Notice: Using temporary in-memory database (${SuperMixedDatabase.databaseFallbackReason ?: "disk fallback"}).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        val summary = CrashGuard.getLastCrashSummary(context)
        Text(
            text = summary?.let { "Last recorded issue: $it" } ?: "No uncaught startup crash recorded.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val forensicRecords by ForensicErrorStore.recordsFlow.collectAsStateWithLifecycle()
        val hasPendingCrash = remember(lastCrashText, forensicRecords.size) {
            ForensicErrorStore.hasPendingCrashReport(context)
        }
        Text(
            text = "Forensic session log: ${forensicRecords.size} error(s) buffered" +
                if (hasPendingCrash) " • Uncaught report saved" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CopyErrorButton(
                rawReport = ForensicErrorStore.formatFullDiagnosticBundle(context),
                label = "Copy Full Diagnostic Log",
                testTag = "settings_copy_full_diagnostic_log_button",
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    ForensicErrorStore.clearAllLogs(context)
                    CrashGuard.clearLastCrashLog(context)
                    lastCrashText = null
                    Toast.makeText(context, "Diagnostic & crash logs cleared.", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("settings_clear_forensic_logs_button")
            ) {
                Text("Clear Logs", maxLines = 1)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    lastCrashText = CrashGuard.readLastCrashLog(context)
                    showCrashDialog = true
                },
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_view_crash_log_button")
            ) {
                Icon(Icons.Outlined.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("View Last Crash Log", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (safeMode) {
                Button(
                    onClick = {
                        CrashGuard.setSafeModeEnabled(context, false)
                        safeMode = false
                        Toast.makeText(context, "Safe Mode disabled for next launch.", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Exit Safe Mode")
                }
            }
        }
    }

    if (showCrashDialog) {
        val textToShow = lastCrashText ?: "No crash log stored in filesDir/last_crash.txt."
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = { showCrashDialog = false },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Last Crash Log") },
            text = {
                Text(
                    text = textToShow,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Crash Log", textToShow))
                    Toast.makeText(context, "Crash log copied.", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Copy")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (lastCrashText != null) {
                        TextButton(onClick = {
                            CrashGuard.clearLastCrashLog(context)
                            lastCrashText = null
                            Toast.makeText(context, "Crash log cleared.", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("Clear")
                        }
                    }
                    TextButton(onClick = { showCrashDialog = false }) {
                        Text("Close")
                    }
                }
            }
        )
    }
}
