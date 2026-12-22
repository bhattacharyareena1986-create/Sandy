package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.diagnostics.ForensicErrorStore
import kotlinx.coroutines.delay

/**
 * Reusable 1-tap forensic "Copy Error Log" pill button.
 * Always redacts secrets before placing text onto the clipboard and animates
 * to a green "Copied!" checkmark for 2 seconds.
 */
@Composable
fun CopyErrorButton(
    rawReport: String,
    modifier: Modifier = Modifier,
    label: String = "Copy Error Log",
    onDarkSurface: Boolean = false,
    testTag: String = "copy_error_log_button"
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    val successGreen = Color(0xFF1E8E3E)
    val bgColor = when {
        copied && onDarkSurface -> Color(0xFF1E3A2A)
        copied -> Color(0xFFE6F4EA)
        onDarkSurface -> Color(0x33FFFFFF)
        else -> MaterialTheme.colorScheme.surface
    }
    val fgColor = when {
        copied && onDarkSurface -> Color(0xFF81C995)
        copied -> successGreen
        onDarkSurface -> Color.White
        else -> MaterialTheme.colorScheme.error
    }
    val borderColor = when {
        copied -> successGreen.copy(alpha = 0.55f)
        onDarkSurface -> Color.White.copy(alpha = 0.4f)
        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
    }

    Surface(
        onClick = {
            val safeText = ForensicErrorStore.redactSecrets(rawReport)
            clipboard.setText(AnnotatedString(safeText))
            copied = true
        },
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        AnimatedContent(
            targetState = copied,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "copy_error_state"
        ) { isCopied ->
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = if (isCopied) "Error log copied" else label,
                    tint = fgColor,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = if (isCopied) "Copied!" else label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = fgColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Convenience overload that formats a structured forensic Markdown report for a screen error
 * without mutating the ring buffer on recomposition.
 */
@Composable
fun CopyErrorLogButton(
    screenTag: String,
    module: String,
    summary: String,
    modifier: Modifier = Modifier,
    throwable: Throwable? = null,
    httpCode: Int? = null,
    providerOrModel: String? = null,
    label: String = "Copy Error Log",
    onDarkSurface: Boolean = false,
    testTag: String = "copy_error_log_button"
) {
    val formatted = remember(screenTag, module, summary, throwable, httpCode, providerOrModel) {
        val record = ForensicErrorStore.buildAdHocRecord(
            screenTag = screenTag,
            module = module,
            summary = summary,
            throwable = throwable,
            httpCode = httpCode,
            providerOrModel = providerOrModel
        )
        ForensicErrorStore.formatSingleErrorForCopy(record)
    }
    CopyErrorButton(
        rawReport = formatted,
        modifier = modifier,
        label = label,
        onDarkSurface = onDarkSurface,
        testTag = testTag
    )
}
