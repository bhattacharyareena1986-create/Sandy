package com.example.ui.components

import android.content.Context
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.di.AppContainer
import com.example.models.HostingProvider
import com.example.providers.ProviderRequest
import com.example.security.SecurityPolicyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class EnhancerMode(val instruction: String) {
    PLAYGROUND("Rewrite this user question to be clearer, sharper, and more specific while preserving exact intent and language. Output ONLY the improved prompt."),
    IMAGE("Expand this image prompt with vivid subject details, composition, camera lens, lighting, textures, and color harmony. Output ONLY the improved prompt."),
    VIDEO("Expand this video idea into a crisp cinematic shot description with mood, camera movement, pacing, and lighting continuity. Output ONLY the improved prompt.")
}

object MagicPromptEnhancer {

    suspend fun enhance(context: Context, rawPrompt: String, mode: EnhancerMode): String {
        val clean = rawPrompt.trim()
        if (clean.isEmpty() || SecurityPolicyGuard.checkPrompt(clean) != null) return rawPrompt

        val llmResult = withContext(Dispatchers.IO) {
            withTimeoutOrNull(4_500L) {
                runCatching {
                    val container = AppContainer.getInstance(context)
                    val configured = container.providerManager.getConfiguredProviders()
                    val fastOrder = listOf(
                        HostingProvider.GROQ,
                        HostingProvider.CEREBRAS,
                        HostingProvider.FIREBASE_AI_LOGIC,
                        HostingProvider.OPENROUTER_FREE,
                        HostingProvider.MISTRAL_DIRECT
                    )
                    val provider = fastOrder.firstOrNull { it in configured } ?: return@runCatching null
                    val adapter = container.providerManager.getAdapter(provider) ?: return@runCatching null
                    val model = container.modelRegistry.getModelsByProvider(provider)
                        .firstOrNull { it.isStrictlyZeroCost } ?: return@runCatching null
                    adapter.generateChat(
                        ProviderRequest(
                            model = model,
                            prompt = clean,
                            systemInstruction = mode.instruction,
                            timeoutMs = 4_000L,
                            maxOutputTokens = 260
                        )
                    ).text.trim().removeSurrounding("\"")
                }.getOrNull()
            }
        }
        val candidate = llmResult?.takeIf { it.length >= clean.length / 2 }
        return if (candidate != null) {
            SecurityPolicyGuard.redactSecrets(candidate)
        } else {
            deterministicEnhance(clean, mode)
        }
    }

    private fun deterministicEnhance(clean: String, mode: EnhancerMode): String = when (mode) {
        EnhancerMode.PLAYGROUND -> clean
        EnhancerMode.IMAGE ->
            "$clean, cinematic composition, soft directional key light with crisp rim lighting, physically-based surface textures, balanced color harmony, ultra-detailed editorial finish"
        EnhancerMode.VIDEO ->
            "$clean, smooth slow dolly-in camera movement, atmospheric depth, cohesive color grade, crisp cinematic framing, natural pacing"
    }
}

@Composable
fun MagicEnhanceButton(
    currentPrompt: String,
    mode: EnhancerMode,
    onEnhanced: (String) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "magic_enhance_button"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var enhancing by remember { mutableStateOf(false) }

    IconButton(
        onClick = {
            if (enhancing || currentPrompt.isBlank()) return@IconButton
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            enhancing = true
            scope.launch {
                val improved = MagicPromptEnhancer.enhance(context, currentPrompt, mode)
                onEnhanced(improved)
                enhancing = false
            }
        },
        enabled = currentPrompt.isNotBlank() && !enhancing,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        if (enhancing) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = "Magic enhance prompt",
                tint = if (currentPrompt.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
