package com.example.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SuperMixedDesign
import com.example.workspace.ApkBuildPhase
import com.example.workspace.ApkBuildState

/**
 * Honest Direct APK (GitHub Actions Cloud Builder) & Installable PWA ZIP section.
 * Zero fake compilers: shows a clear setup guide when no GitHub token is saved, and triggers
 * a real GitHub Actions workflow + artifact download + FileProvider install intent when configured.
 */
@Composable
fun DirectApkGitHubCard(
    isTokenSaved: Boolean,
    hasWebArtifact: Boolean,
    buildState: ApkBuildState,
    onSaveToken: (String) -> Unit,
    onClearToken: () -> Unit,
    onPushAndBuildApk: (repoSlug: String) -> Unit,
    onInstallApk: (apkPath: String) -> Unit,
    onExportPwaZip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    var tokenInput by remember { mutableStateOf("") }
    var repoSlug by remember { mutableStateOf("") }

    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(16.dp))
            .testTag("direct_apk_github_card")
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
                    imageVector = Icons.Outlined.Android,
                    contentDescription = "Direct APK Builder",
                    tint = tokens.colors.secondaryAccent
                )
                Text(
                    text = "Direct APK (GitHub Actions) & PWA",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "Export any generated web app/game as an installable offline PWA ZIP ($0.00 local), or push it to your own GitHub repo to compile a real debug APK on GitHub Actions free runners.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedButton(
                onClick = onExportPwaZip,
                enabled = hasWebArtifact,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_export_pwa_zip_button")
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (hasWebArtifact) "Export Installable PWA ZIP" else "Export PWA ZIP (Generate HTML App First)")
            }

            if (!isTokenSaved) {
                Surface(
                    color = tokens.colors.elevatedBackground,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, tokens.colors.border.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Optional Setup Guide — No GitHub Token Saved",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryAccent
                        )
                        Text(
                            text = "1. Create a classic or fine-grained GitHub token with repo + workflow permissions.\n" +
                                "2. Save it below (encrypted locally with Android Keystore, never logged).\n" +
                                "3. Enter owner/repo and tap Push & Build APK.",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.secondaryText
                        )
                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            label = { Text("GitHub Personal Access Token") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("direct_apk_token_input")
                        )
                        Button(
                            onClick = {
                                if (tokenInput.isNotBlank()) {
                                    onSaveToken(tokenInput.trim())
                                    tokenInput = ""
                                }
                            },
                            enabled = tokenInput.isNotBlank(),
                            modifier = Modifier.testTag("direct_apk_save_token_button")
                        ) {
                            Text("Save Encrypted Token")
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "GitHub Token Saved (Keystore Encrypted)",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.colors.success,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(
                        onClick = onClearToken,
                        modifier = Modifier.testTag("direct_apk_clear_token_button")
                    ) {
                        Text("Clear")
                    }
                }

                OutlinedTextField(
                    value = repoSlug,
                    onValueChange = { repoSlug = it },
                    label = { Text("Target Repo (owner/repo)") },
                    placeholder = { Text("username/my-super-mixed-app") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_apk_repo_input")
                )

                Button(
                    onClick = { onPushAndBuildApk(repoSlug.trim()) },
                    enabled = repoSlug.contains("/") && hasWebArtifact && !buildState.isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_apk_build_button")
                ) {
                    if (buildState.isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(buildState.phase.label)
                    } else {
                        Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Push & Build APK")
                    }
                }

                if (buildState.statusMessage.isNotBlank()) {
                    Text(
                        text = buildState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = JetBrainsMonoFontFamily,
                        color = if (buildState.phase == ApkBuildPhase.FAILED) tokens.colors.error else tokens.colors.secondaryText
                    )
                }

                if (buildState.phase == ApkBuildPhase.READY && !buildState.downloadedApkPath.isNullOrBlank()) {
                    Button(
                        onClick = { onInstallApk(buildState.downloadedApkPath) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("direct_apk_install_button")
                    ) {
                        Icon(Icons.Outlined.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install APK (${buildState.savedDisplayName ?: "app-debug.apk"})")
                    }
                }
            }
        }
    }
}
