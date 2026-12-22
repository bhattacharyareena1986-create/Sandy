package com.example.ui.components

import android.annotation.SuppressLint
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Preview
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.audit.GeminiQaRunState
import com.example.data.models.PowerStop
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.SuperMixStage
import com.example.data.models.TargetFramework
import com.example.database.GeminiTestReportEntity
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.SuperMixedMotion
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.tactilePressScale
import com.example.workspace.FrameworkTemplateRegistry
import com.example.workspace.ProjectWorkspaceState

enum class PreviewSubTab(val label: String) {
    LIVE("Live Preview"),
    CODE("Code"),
    VERSIONS("Versions & Console")
}

private class PreviewJsErrorBridge(
    private val onError: (String) -> Unit
) {
    @JavascriptInterface
    fun onRuntimeError(message: String?) {
        if (!message.isNullOrBlank()) {
            onError(message)
        }
    }
}

class PreviewErrorBridge(
    private val onError: (String) -> Unit
) {
    @JavascriptInterface
    fun reportError(message: String?) {
        if (!message.isNullOrBlank()) {
            onError(message.take(360))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PreviewPane(
    workspaceState: ProjectWorkspaceState,
    onSelectFile: (String) -> Unit,
    onRefresh: () -> Unit,
    onReportConsoleError: (String) -> Unit,
    onClearConsoleErrors: () -> Unit,
    onAutoFixError: () -> Unit,
    onRollbackVersion: (String) -> Unit,
    requestedSubTab: PreviewSubTab? = null,
    onBackToChat: (() -> Unit)? = null,
    activePowerStop: PowerStop? = null,
    superMixState: SuperMixExecutionState = SuperMixExecutionState(),
    geminiQaState: GeminiQaRunState = GeminiQaRunState(),
    savedQaReports: List<GeminiTestReportEntity> = emptyList(),
    onRunGeminiTest: () -> Unit = {},
    onSelectQaReport: (GeminiTestReportEntity?) -> Unit = {},
    onDeleteQaReport: (GeminiTestReportEntity) -> Unit = {},
    onExportQaReportAndZip: (GeminiTestReportEntity) -> Unit = {},
    onDownloadQaReport: ((GeminiTestReportEntity) -> Unit)? = null,
    onDownloadQaProjectZip: ((GeminiTestReportEntity) -> Unit)? = null,
    onShareQaFiles: ((GeminiTestReportEntity) -> Unit)? = null,
    onExportQaGameplayVideo: (GeminiTestReportEntity) -> Unit = {},
    onCopyQaLiveLink: (GeminiTestReportEntity) -> Unit = {},
    onClearQaFeedback: () -> Unit = {},
    onUpdateFileContent: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val reducedMotion = rememberReducedMotion()
    var selectedTab by remember { mutableStateOf(requestedSubTab ?: PreviewSubTab.LIVE) }
    var isFullscreen by remember { mutableStateOf(false) }

    LaunchedEffect(requestedSubTab) {
        if (requestedSubTab != null) {
            selectedTab = requestedSubTab
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.colors.primaryBackground)
            .testTag("preview_pane")
    ) {
        // Preview Header Bar
        Surface(
            color = tokens.colors.surfaceBackground,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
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
                        if (onBackToChat != null) {
                            IconButton(
                                onClick = onBackToChat,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .tactilePressScale()
                                    .testTag("preview_back_to_chat_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Return to Chat",
                                    tint = tokens.colors.primaryText
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Outlined.Preview,
                            contentDescription = null,
                            tint = tokens.colors.primaryAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "PREVIEW WORKSPACE",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = tokens.colors.primaryText
                        )
                        if (workspaceState.activeVersionNumber > 0) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Text(
                                    text = "v${workspaceState.activeVersionNumber}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val previewContext = androidx.compose.ui.platform.LocalContext.current
                        val hasHtmlForPwa = !workspaceState.previewHtml.isNullOrBlank() ||
                            workspaceState.files.any { it.path.endsWith(".html", ignoreCase = true) }
                        IconButton(
                            onClick = {
                                val res = com.example.workspace.PwaBundleExporter.exportToDownloads(
                                    context = previewContext,
                                    appTitle = workspaceState.selectedFilePath?.substringBeforeLast('.') ?: "Super Mixed Web App",
                                    previewHtml = workspaceState.previewHtml,
                                    files = workspaceState.files
                                )
                                val msg = res.fold(
                                    onSuccess = { r ->
                                        if (r.savedToDownloads) "Saved PWA ZIP to Downloads/SuperMixedMultiModel/${r.savedDisplayName}"
                                        else "Prepared PWA ZIP (${r.savedDisplayName})"
                                    },
                                    onFailure = { e -> e.localizedMessage ?: "PWA export failed" }
                                )
                                android.widget.Toast.makeText(previewContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                            },
                            enabled = hasHtmlForPwa,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .tactilePressScale(enabled = hasHtmlForPwa)
                                .testTag("preview_export_pwa_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = "Export Installable PWA ZIP",
                                tint = if (hasHtmlForPwa) tokens.colors.secondaryAccent else tokens.colors.disabled
                            )
                        }
                        IconButton(
                            onClick = onRefresh,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .tactilePressScale()
                                .testTag("preview_refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Refresh preview",
                                tint = tokens.colors.primaryAccent
                            )
                        }
                        IconButton(
                            onClick = { isFullscreen = true },
                            enabled = workspaceState.previewHtml != null || workspaceState.files.isNotEmpty(),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .tactilePressScale(enabled = workspaceState.previewHtml != null || workspaceState.files.isNotEmpty())
                                .testTag("preview_fullscreen_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Fullscreen,
                                contentDescription = "Fullscreen preview"
                            )
                        }
                    }
                }

                // Sub-tabs + Target Framework + MAX workflow indicator
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PreviewSubTab.entries.forEach { tab ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            label = { Text(tab.label, style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.testTag("preview_subtab_${tab.name.lowercase()}")
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.testTag("preview_framework_badge")
                    ) {
                        Text(
                            text = workspaceState.targetFramework.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                    if (activePowerStop == PowerStop.MAXIMUM_POWER || activePowerStop == PowerStop.ULTIMATE_MAX_POWER) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.testTag("preview_max_badge")
                        ) {
                            Text(
                                text = "MAX",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                workspaceState.codeValidation?.let { valRes ->
                    Surface(
                        color = if (valRes.isValid) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = valRes.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (valRes.isValid) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                workspaceState.missingBuildPrerequisite?.let { prereq ->
                    val hint = if (workspaceState.targetFramework == TargetFramework.ANDROID && workspaceState.files.isNotEmpty()) {
                        FrameworkTemplateRegistry.getBlueprint(TargetFramework.ANDROID).buildAndRunCommandHint
                    } else null
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("preview_prerequisite_banner")
                    ) {
                        Text(
                            text = hint?.let { "$prereq $it" } ?: prereq,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = tokens.colors.divider)

        val combinedErrors = remember(workspaceState.runtimeConsoleErrors, workspaceState.codeValidation) {
            (workspaceState.runtimeConsoleErrors + workspaceState.codeValidation?.errors.orEmpty()).distinct()
        }
        if (combinedErrors.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(tokens.radii.sm)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = tokens.colors.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${combinedErrors.size} Runtime / Validation Issue(s)",
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.colors.error
                        )
                    }
                    Text(
                        text = combinedErrors.first(),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.primaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Button(
                        onClick = onAutoFixError,
                        modifier = Modifier
                            .tactilePressScale()
                            .testTag("preview_autofix_button")
                    ) {
                        Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Auto-Fix Error")
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val enterMs = if (reducedMotion) tokens.motion.microDurationMs else tokens.motion.standardDurationMs
                    fadeIn(tween(enterMs, easing = tokens.motion.standardEasing)) togetherWith
                        fadeOut(tween(tokens.motion.microDurationMs, easing = tokens.motion.decelerateEasing))
                },
                label = "preview_subtab_switch"
            ) { tab ->
                when (tab) {
                    PreviewSubTab.LIVE -> LivePreviewBody(
                        workspaceState = workspaceState,
                        onReportConsoleError = onReportConsoleError,
                        onAutoFixError = onAutoFixError
                    )
                    PreviewSubTab.CODE -> CodeInspectorBody(
                        workspaceState = workspaceState,
                        onSelectFile = onSelectFile,
                        onUpdateFileContent = onUpdateFileContent
                    )
                    PreviewSubTab.VERSIONS -> VersionsAndConsoleBody(
                        workspaceState = workspaceState,
                        onClearConsoleErrors = onClearConsoleErrors,
                        onRollbackVersion = onRollbackVersion
                    )
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = superMixState.isRunning,
                enter = SuperMixedMotion.panelEnter(tokens.motion, reducedMotion),
                exit = SuperMixedMotion.panelExit(tokens.motion, reducedMotion),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(12.dp)
            ) {
                PreviewLiveBuildProgressCard(superMixState = superMixState)
            }
        }
    }

    if (isFullscreen) {
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Fullscreen Live Preview",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(
                            onClick = { isFullscreen = false },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Outlined.FullscreenExit, contentDescription = "Exit fullscreen")
                        }
                    }
                    LivePreviewBody(
                        workspaceState = workspaceState,
                        onReportConsoleError = onReportConsoleError,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun LivePreviewBody(
    workspaceState: ProjectWorkspaceState,
    onReportConsoleError: (String) -> Unit,
    onAutoFixError: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val html = workspaceState.previewHtml
    val markdown = workspaceState.markdownSummary
    val latestError = workspaceState.runtimeConsoleErrors.lastOrNull()

    when {
        !html.isNullOrBlank() -> {
            Box(modifier = modifier.fillMaxSize()) {
                SandboxedHtmlWebView(
                    html = html,
                    refreshNonce = workspaceState.refreshNonce,
                    onRuntimeError = onReportConsoleError,
                    modifier = Modifier.fillMaxSize()
                )
                if (!latestError.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 4.dp,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                            .testTag("preview_floating_autofix_pill")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Text(
                                text = latestError.take(54) + if (latestError.length > 54) "…" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1
                            )
                            Button(
                                onClick = onAutoFixError,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("preview_floating_autofix_button")
                            ) {
                                Text(
                                    text = "Error Detected — 1-Tap Auto Fix",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
        workspaceState.files.isNotEmpty() -> {
            CodeInspectorBody(workspaceState = workspaceState, onSelectFile = {}, modifier = modifier)
        }
        !markdown.isNullOrBlank() -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Formatted Output Preview",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                MarkdownMessageContent(markdown = markdown)
            }
        }
        else -> {
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Live App & Output Preview",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Ask Super Mixed to build a web app, interactive game, SVG graphic, or structured solution to preview it live right here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedHtmlWebView(
    html: String,
    refreshNonce: Int,
    onRuntimeError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val instrumentedHtml = remember(html) {
        val bridgeScript = """
            <script>
            (function(){
              if (window.__smErrBound) return;
              window.__smErrBound = true;
              var __smSeen = {};
              function __smReport(msg) {
                try {
                  var text = String(msg || 'Runtime Error').slice(0, 320);
                  if (__smSeen[text]) return;
                  __smSeen[text] = true;
                  if (window.PreviewErrorBridge && window.PreviewErrorBridge.reportError) {
                    window.PreviewErrorBridge.reportError(text);
                  } else if (window.AndroidPreviewBridge && window.AndroidPreviewBridge.onRuntimeError) {
                    window.AndroidPreviewBridge.onRuntimeError(text);
                  }
                } catch (_) {}
              }
              window.addEventListener('error', function(e) {
                var loc = e.filename ? (' @ ' + e.filename.split('/').pop() + ':' + (e.lineno || 0)) : (' (line ' + (e.lineno || 0) + ')');
                __smReport((e.message || 'JS Error') + loc);
              });
              window.addEventListener('unhandledrejection', function(e) {
                var reason = (e.reason && e.reason.message) ? e.reason.message : (e.reason || 'unknown');
                __smReport('Unhandled rejection: ' + reason);
              });
              var origErr = console.error;
              console.error = function() {
                try {
                  var parts = [];
                  for (var i = 0; i < arguments.length; i++) {
                    var a = arguments[i];
                    parts.push(a && a.stack ? a.stack.split('\n')[0] : String(a));
                  }
                  __smReport('console.error: ' + parts.join(' '));
                } catch (_) {}
                return origErr.apply(console, arguments);
              };
            })();
            </script>
        """.trimIndent()
        if ("<head>" in html.lowercase()) {
            html.replaceFirst("<head>", "<head>$bridgeScript", ignoreCase = true)
        } else {
            "$bridgeScript\n$html"
        }
    }

    var webViewInitError by remember { mutableStateOf<String?>(null) }
    var renderProcessDead by remember { mutableStateOf(false) }

    if (webViewInitError != null || renderProcessDead) {
        androidx.compose.foundation.layout.Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.foundation.layout.Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (renderProcessDead) "Preview renderer stopped safely." else "WebView unavailable on this device.",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = webViewInitError ?: "You can safely reload the preview without restarting the app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = {
                    webViewInitError = null
                    renderProcessDead = false
                }) {
                    Text("Reload Preview")
                }
            }
        }
        return
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            try {
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    addJavascriptInterface(PreviewJsErrorBridge(onRuntimeError), "AndroidPreviewBridge")
                    addJavascriptInterface(PreviewErrorBridge(onRuntimeError), "PreviewErrorBridge")
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                onRuntimeError("${consoleMessage.message()} (line ${consoleMessage.lineNumber()})")
                            }
                            return super.onConsoleMessage(consoleMessage)
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            error?.description?.toString()?.let(onRuntimeError)
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: android.webkit.RenderProcessGoneDetail?
                        ): Boolean {
                            renderProcessDead = true
                            onRuntimeError("WebView renderer process exited; isolated safely.")
                            return true
                        }
                    }
                }
            } catch (t: Throwable) {
                val msg = t.localizedMessage ?: t::class.java.simpleName
                webViewInitError = msg
                onRuntimeError("WebView init error: $msg")
                android.view.View(ctx)
            }
        },
        update = { view ->
            val webView = view as? WebView ?: return@AndroidView
            val tagKey = "${instrumentedHtml.hashCode()}_$refreshNonce"
            if (webView.tag != tagKey) {
                webView.tag = tagKey
                runCatching {
                    webView.loadDataWithBaseURL(null, instrumentedHtml, "text/html", "UTF-8", null)
                }.onFailure { err ->
                    onRuntimeError("WebView load failed: ${err.localizedMessage ?: "unknown"}")
                }
            }
        },
        onRelease = { view ->
            val webView = view as? WebView ?: return@AndroidView
            runCatching {
                webView.stopLoading()
                webView.removeJavascriptInterface("AndroidPreviewBridge")
                webView.removeJavascriptInterface("PreviewErrorBridge")
                webView.webChromeClient = null
                webView.webViewClient = WebViewClient()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.removeAllViews()
                webView.destroy()
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CodeInspectorBody(
    workspaceState: ProjectWorkspaceState,
    onSelectFile: (String) -> Unit,
    onUpdateFileContent: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    if (workspaceState.files.isEmpty()) {
        Box(
            modifier = modifier.fillMaxSize().padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No generated source files in the active turn yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val activeFile = workspaceState.files.find { it.path == workspaceState.selectedFilePath }
        ?: workspaceState.files.first()
    var isEditing by remember(activeFile.path) { mutableStateOf(false) }
    var draftContent by remember(activeFile.path, activeFile.content) { mutableStateOf(activeFile.content) }

    Column(modifier = modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .testTag("workspace_file_tree_strip"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            workspaceState.files.forEach { file ->
                val lineCount = remember(file.content) { file.content.count { it == '\n' } + 1 }
                FilterChip(
                    selected = file.path == activeFile.path,
                    onClick = { onSelectFile(file.path) },
                    label = {
                        Text(
                            text = "${file.path} • ${lineCount}L",
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("workspace_file_chip_${file.path.replace('/', '_')}")
                )
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${activeFile.path} (${activeFile.language.uppercase()})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isEditing) {
                            TextButton(
                                onClick = {
                                    onUpdateFileContent(activeFile.path, draftContent)
                                    isEditing = false
                                },
                                modifier = Modifier.testTag("workspace_file_save_button")
                            ) {
                                Text("Save")
                            }
                            TextButton(
                                onClick = {
                                    draftContent = activeFile.content
                                    isEditing = false
                                }
                            ) {
                                Text("Cancel")
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    draftContent = activeFile.content
                                    isEditing = true
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("workspace_file_edit_button")
                            ) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Edit file code", modifier = Modifier.size(16.dp))
                            }
                        }
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(if (isEditing) draftContent else activeFile.content)) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy file code", modifier = Modifier.size(16.dp))
                        }
                    }
                }
                if (isEditing) {
                    androidx.compose.material3.OutlinedTextField(
                        value = draftContent,
                        onValueChange = { draftContent = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(8.dp)
                            .testTag("workspace_file_editor_input")
                    )
                } else {
                    Text(
                        text = activeFile.content,
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun VersionsAndConsoleBody(
    workspaceState: ProjectWorkspaceState,
    onClearConsoleErrors: () -> Unit,
    onRollbackVersion: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Runtime Console (${workspaceState.runtimeConsoleErrors.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                if (workspaceState.runtimeConsoleErrors.isNotEmpty()) {
                    TextButton(onClick = onClearConsoleErrors) {
                        Text("Clear Console")
                    }
                }
            }
        }
        if (workspaceState.runtimeConsoleErrors.isEmpty()) {
            item {
                Text(
                    text = "No JavaScript/WebView runtime errors reported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        } else {
            items(workspaceState.runtimeConsoleErrors) { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }

        item {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Outlined.History, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = "Saved Project Versions (${workspaceState.versions.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (workspaceState.versions.isEmpty()) {
            item {
                Text(
                    text = "Versions appear automatically whenever code or HTML artifacts are generated.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(workspaceState.versions, key = { it.id }) { ver ->
                val isCurrent = ver.versionNumber == workspaceState.activeVersionNumber
                Surface(
                    color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Version ${ver.versionNumber}" + if (isCurrent) " (Active)" else "",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = ver.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!isCurrent) {
                            OutlinedButton(
                                onClick = { onRollbackVersion(ver.id) },
                                modifier = Modifier.testTag("rollback_version_${ver.versionNumber}")
                            ) {
                                Text("Rollback")
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class ChecklistPhaseState {
    COMPLETED,
    IN_PROGRESS,
    REMAINING
}

@Composable
private fun PreviewLiveBuildProgressCard(
    superMixState: SuperMixExecutionState,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val elapsedText = formatClockDuration(superMixState.elapsedMillis)
    val totalProposers = superMixState.totalProposers.coerceAtLeast(1)
    val stage1State = when (superMixState.currentStage) {
        SuperMixStage.INITIALIZING,
        SuperMixStage.PARALLEL_THINKING -> ChecklistPhaseState.IN_PROGRESS
        SuperMixStage.DEEP_SYNTHESIS,
        SuperMixStage.EXTRACTING_PREVIEW,
        SuperMixStage.COMPLETED -> ChecklistPhaseState.COMPLETED
        SuperMixStage.FAILED -> ChecklistPhaseState.REMAINING
    }
    val stage2State = when (superMixState.currentStage) {
        SuperMixStage.INITIALIZING,
        SuperMixStage.PARALLEL_THINKING -> ChecklistPhaseState.REMAINING
        SuperMixStage.DEEP_SYNTHESIS -> ChecklistPhaseState.IN_PROGRESS
        SuperMixStage.EXTRACTING_PREVIEW,
        SuperMixStage.COMPLETED -> ChecklistPhaseState.COMPLETED
        SuperMixStage.FAILED -> ChecklistPhaseState.REMAINING
    }
    val stage3State = when (superMixState.currentStage) {
        SuperMixStage.EXTRACTING_PREVIEW -> ChecklistPhaseState.IN_PROGRESS
        SuperMixStage.COMPLETED -> ChecklistPhaseState.COMPLETED
        else -> ChecklistPhaseState.REMAINING
    }

    Surface(
        color = tokens.colors.surfaceBackground.copy(alpha = 0.96f),
        shape = RoundedCornerShape(tokens.radii.lg),
        tonalElevation = tokens.elevation.raised,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.surfaceAccentBorderGradient, RoundedCornerShape(tokens.radii.lg))
            .testTag("preview_live_build_progress")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = tokens.colors.elevatedBackground,
                    shape = RoundedCornerShape(tokens.radii.pill),
                    modifier = Modifier.border(
                        1.dp,
                        tokens.colors.primaryAccent.copy(alpha = 0.45f),
                        RoundedCornerShape(tokens.radii.pill)
                    )
                ) {
                    Text(
                        text = superMixState.activeEngineName.ifBlank { "SUPER MIXED MULTI MODEL" },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.primaryAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = "$elapsedText • ${superMixState.progressPercent}%",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText,
                    modifier = Modifier.testTag("preview_build_percent")
                )
            }

            LinearProgressIndicator(
                progress = { (superMixState.progressPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(tokens.radii.pill)),
                color = tokens.colors.primaryAccent,
                trackColor = tokens.colors.elevatedBackground
            )

            if (superMixState.fusedModelNames.isNotEmpty()) {
                Text(
                    text = "Fused (${superMixState.fusedModelNames.size}): ${superMixState.fusedModelNames.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("preview_build_fused_models")
                )
            }
            if (superMixState.remainingWork.isNotBlank()) {
                Text(
                    text = superMixState.remainingWork,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.primaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("preview_build_remaining_work")
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BuildChecklistRow(
                    label = "Parallel Multi-Model Thinking (${superMixState.completedProposers}/$totalProposers models completed)",
                    phaseState = stage1State
                )
                BuildChecklistRow(
                    label = "Deep Master Synthesis (fusing best code & logic)",
                    phaseState = stage2State
                )
                BuildChecklistRow(
                    label = "Preview Bundle Extraction & Live WebView Render",
                    phaseState = stage3State
                )
            }
        }
    }
}

@Composable
private fun BuildChecklistRow(
    label: String,
    phaseState: ChecklistPhaseState
) {
    val tokens = SuperMixedDesign.tokens
    val textColor = when (phaseState) {
        ChecklistPhaseState.COMPLETED -> tokens.colors.success
        ChecklistPhaseState.IN_PROGRESS -> tokens.colors.primaryText
        ChecklistPhaseState.REMAINING -> tokens.colors.secondaryText
    }
    val statusBadge = when (phaseState) {
        ChecklistPhaseState.COMPLETED -> "Completed"
        ChecklistPhaseState.IN_PROGRESS -> "In Progress"
        ChecklistPhaseState.REMAINING -> "Remaining"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (phaseState) {
            ChecklistPhaseState.COMPLETED -> Icon(
                imageVector = Icons.Outlined.CheckCircle,
                contentDescription = "Completed",
                tint = tokens.colors.success,
                modifier = Modifier.size(16.dp)
            )
            ChecklistPhaseState.IN_PROGRESS -> CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = tokens.colors.primaryAccent
            )
            ChecklistPhaseState.REMAINING -> Box(
                modifier = Modifier
                    .size(14.dp)
                    .padding(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(tokens.colors.secondaryText.copy(alpha = 0.45f))
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (phaseState == ChecklistPhaseState.IN_PROGRESS) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = statusBadge,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = textColor
        )
    }
}
