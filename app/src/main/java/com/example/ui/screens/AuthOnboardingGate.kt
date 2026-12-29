package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.OfflineBolt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.diagnostics.ForensicErrorStore
import com.example.repositories.AppPreferences
import com.example.repositories.FirestoreSyncRepository
import com.example.security.FirebaseReadiness
import com.example.security.GoogleAuthManager
import com.example.security.GoogleSignInOutcome
import com.example.branding.ServerBranding
import com.example.ui.components.CopyErrorLogButton
import com.example.ui.components.RainbowServerBrandBadge
import com.example.ui.components.RainbowServerBrandText
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.tactilePressScale
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Composable
fun AuthOnboardingGate(
    currentUser: FirebaseUser?,
    googleAuthManager: GoogleAuthManager,
    firestoreSyncRepository: FirestoreSyncRepository,
    preferences: AppPreferences,
    onContinueInLocalMode: suspend () -> Unit = {},
    onGoogleSignInActivated: (suspend () -> Unit)? = null,
    onOnboardingComplete: suspend (uid: String, name: String, email: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val firebaseReadiness = remember(context, googleAuthManager) {
        googleAuthManager.checkFirebaseReadiness(context)
    }

    var enteredName by remember(currentUser?.uid) {
        mutableStateOf(currentUser?.displayName.orEmpty())
    }
    var isLoading by remember { mutableStateOf(false) }
    var isEnteringLocal by remember { mutableStateOf(false) }
    var isSavingProfile by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    // Silent auto sign-in ONLY when Firebase preflight confirms readiness (never blocks or loops)
    LaunchedEffect(firebaseReadiness) {
        if (currentUser == null && firebaseReadiness.isReady) {
            googleAuthManager.attemptAutoSignIn(context)
        }
    }

    // When Step 2 is active (user authenticated), check Cloud Vault for an existing saved name
    LaunchedEffect(currentUser?.uid) {
        val uid = currentUser?.uid ?: return@LaunchedEffect
        statusNotice = "Checking Cloud Vault profile..."
        val remote = firestoreSyncRepository.fetchUserProfileOnce(uid).getOrNull()
        statusNotice = null
        if (remote != null && remote.displayName.isNotBlank()) {
            enteredName = remote.displayName
            statusNotice = "Welcome back! Saved Cloud Vault name loaded."
        } else if (enteredName.isBlank()) {
            enteredName = currentUser.displayName.orEmpty()
        }
    }

    fun triggerGoogleSignIn() {
        if (isLoading || isEnteringLocal) return
        scope.launch {
            isLoading = true
            errorMessage = null
            statusNotice = null
            when (val outcome = googleAuthManager.signInInteractive(context)) {
                is GoogleSignInOutcome.Success -> {
                    isLoading = false
                    statusNotice = ServerBranding.CONNECTED_NOTICE
                    onGoogleSignInActivated?.let { activate ->
                        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                            runCatching { activate() }
                        }
                    }
                }
                GoogleSignInOutcome.Cancelled -> {
                    isLoading = false
                    statusNotice = GoogleSignInOutcome.Cancelled.USER_MESSAGE
                }
                is GoogleSignInOutcome.Error -> {
                    isLoading = false
                    errorMessage = outcome.message
                }
            }
        }
    }

    fun triggerLocalMode() {
        if (isEnteringLocal || isLoading) return
        scope.launch {
            isEnteringLocal = true
            errorMessage = null
            statusNotice = null
            onContinueInLocalMode()
            isEnteringLocal = false
        }
    }

    fun submitNameStep() {
        val user = currentUser ?: return
        val trimmed = enteredName.trim()
        if (trimmed.isEmpty()) {
            errorMessage = "Please enter your name to continue."
            return
        }
        if (isSavingProfile) return
        scope.launch {
            isSavingProfile = true
            errorMessage = null
            val email = user.email.orEmpty()
            // Enter workspace immediately; never lock the user out on Firestore latency/failure.
            onOnboardingComplete(user.uid, trimmed, email)
            // Detached best-effort background sync so leaving this composable does not cancel the save.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching {
                    val saveRes = firestoreSyncRepository.saveUserProfile(
                        displayName = trimmed,
                        email = email,
                        prefs = preferences
                    )
                    if (saveRes.isSuccess) {
                        firestoreSyncRepository.syncWithCloudVault(user.uid)
                    }
                }
            }
            isSavingProfile = false
        }
    }

    val isStepOne = currentUser == null
    val isFirebaseReady = firebaseReadiness.isReady
    val tokens = SuperMixedDesign.tokens

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.colors.primaryBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .border(1.dp, tokens.colors.surfaceAccentBorderGradient, RoundedCornerShape(tokens.radii.xl)),
            shape = RoundedCornerShape(tokens.radii.xl),
            colors = CardDefaults.cardColors(containerColor = tokens.colors.surfaceBackground),
            elevation = CardDefaults.cardElevation(defaultElevation = tokens.elevation.raised)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .border(2.dp, tokens.colors.surfaceAccentBorderGradient, CircleShape)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_super_mixed_logo),
                            contentDescription = "Super Mixed Multi Model emblem",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RainbowServerBrandText(
                                text = ServerBranding.SERVER_BRAND_NAME,
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)
                            )
                            RainbowServerBrandBadge(compact = true)
                        }
                        Text(
                            text = "SUPER MIXED MULTI MODEL",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.primaryText
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = ServerBranding.SERVER_TAGLINE,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (isStepOne) {
                        "Step 1 of 2: Choose how to enter"
                    } else {
                        "Step 2 of 2: Confirm your workspace name"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = if (isStepOne) {
                        "Sign in with Google for Cloud Sync, or start immediately in Local Mode ($0.00 Free, Room DB persisted)."
                    } else {
                        "Confirm or customize your workspace name. Press Enter to launch immediately."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Calm informative pill when Cloud Sign-In is not configured in this build (never a blocking red banner)
                if (isStepOne && !isFirebaseReady) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("firebase_not_configured_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Optional cloud sync requires google-services.json + SHA-1. Local Mode works immediately.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                errorMessage?.let { errText ->
                    LaunchedEffect(errText) {
                        ForensicErrorStore.record(
                            screenTag = "AuthOnboarding",
                            module = "GoogleSignIn",
                            summary = errText
                        )
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = errText,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall
                            )
                            CopyErrorLogButton(
                                screenTag = "AuthOnboarding",
                                module = "GoogleSignIn",
                                summary = errText,
                                testTag = "auth_copy_error_log_button"
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }

                if (statusNotice != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = statusNotice.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }

                if (isStepOne) {
                    if (!isFirebaseReady) {
                        // Highlighted primary CTA: 1-tap Local Mode when Cloud Auth isn't configured
                        Button(
                            onClick = { triggerLocalMode() },
                            enabled = !isEnteringLocal && !isLoading,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .height(52.dp)
                                .tactilePressScale(enabled = !isEnteringLocal)
                                .testTag("continue_local_mode_button")
                        ) {
                            if (isEnteringLocal) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.OfflineBolt,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Continue Immediately (Free Local Mode)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedButton(
                            onClick = { triggerGoogleSignIn() },
                            enabled = !isLoading && !isEnteringLocal,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .height(48.dp)
                                .testTag("google_sign_in_button")
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Text(
                                    text = "Sign in with Google",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    } else {
                        // Firebase ready: primary Google Sign-In + always-available 1-tap Local Mode below
                        Button(
                            onClick = { triggerGoogleSignIn() },
                            enabled = !isLoading && !isEnteringLocal,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .height(52.dp)
                                .tactilePressScale(enabled = !isLoading)
                                .testTag("google_sign_in_button")
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text(
                                    text = "Sign in with Google",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedButton(
                            onClick = { triggerLocalMode() },
                            enabled = !isEnteringLocal && !isLoading,
                            shape = RoundedCornerShape(tokens.radii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .height(50.dp)
                                .testTag("continue_local_mode_button")
                        ) {
                            if (isEnteringLocal) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.OfflineBolt,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Continue in Local Mode (Offline & $0.00 Free)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "You can link Google Sign-In or export JSON backups anytime in Settings.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                } else {
                    OutlinedTextField(
                        value = enteredName,
                        onValueChange = {
                            enteredName = it
                            errorMessage = null
                        },
                        label = { Text("Your Name") },
                        placeholder = { Text("Enter your name") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("onboarding_name_input"),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = { submitNameStep() }
                        )
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Signed in as: ${currentUser.email ?: currentUser.uid}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    Button(
                        onClick = { submitNameStep() },
                        enabled = !isSavingProfile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .height(52.dp)
                            .tactilePressScale(enabled = !isSavingProfile)
                            .testTag("onboarding_complete_button"),
                        shape = RoundedCornerShape(tokens.radii.md)
                    ) {
                        if (isSavingProfile) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(imageVector = Icons.Default.CheckCircle, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Continue to Workspace",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                googleAuthManager.signOut(context)
                                onContinueInLocalMode()
                            }
                        },
                        enabled = !isSavingProfile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Switch to Local Mode")
                    }
                }
            }
        }
    }
}
