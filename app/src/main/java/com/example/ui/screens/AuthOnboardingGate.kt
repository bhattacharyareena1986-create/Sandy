package com.example.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.example.repositories.AppPreferences
import com.example.repositories.FirestoreSyncRepository
import com.example.security.GoogleAuthManager
import com.example.security.GoogleSignInOutcome
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.tactilePressScale
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

@Composable
fun AuthOnboardingGate(
    currentUser: FirebaseUser?,
    googleAuthManager: GoogleAuthManager,
    firestoreSyncRepository: FirestoreSyncRepository,
    preferences: AppPreferences,
    onOnboardingComplete: suspend (uid: String, name: String, email: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var enteredName by remember(currentUser?.uid) {
        mutableStateOf(currentUser?.displayName.orEmpty())
    }
    var isLoading by remember { mutableStateOf(false) }
    var isSavingProfile by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    // Silent auto sign-in on launch when unauthenticated (GetGoogleIdOption)
    LaunchedEffect(Unit) {
        if (currentUser == null) {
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
            val saveRes = firestoreSyncRepository.saveUserProfile(
                displayName = trimmed,
                email = email,
                prefs = preferences
            )
            if (saveRes.isFailure) {
                errorMessage = saveRes.exceptionOrNull()?.localizedMessage
                    ?: "Failed to save profile to Cloud Vault. Please try again."
                isSavingProfile = false
                return@launch
            }
            firestoreSyncRepository.syncWithCloudVault(user.uid)
            onOnboardingComplete(user.uid, trimmed, email)
            isSavingProfile = false
        }
    }

    val isStepOne = currentUser == null
    val tokens = SuperMixedDesign.tokens

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.colors.primaryBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(24.dp),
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
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(76.dp)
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

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "SUPER MIXED MULTI MODEL",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (isStepOne) {
                        "Step 1 of 2: Select your Google Account"
                    } else {
                        "Step 2 of 2: Enter your name"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (isStepOne) {
                        "Sign in with Google so your chats, preferences, and generated projects sync safely across restarts and reinstalls."
                    } else {
                        "Confirm or customize your workspace name. Press Enter to launch immediately."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                if (errorMessage != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = errorMessage.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                }

                if (statusNotice != null) {
                    Text(
                        text = statusNotice.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                if (isStepOne) {
                    Button(
                        onClick = {
                            if (isLoading) return@Button
                            scope.launch {
                                isLoading = true
                                errorMessage = null
                                when (val outcome = googleAuthManager.signInInteractive(context)) {
                                    is GoogleSignInOutcome.Success -> {
                                        isLoading = false
                                    }
                                    GoogleSignInOutcome.Cancelled -> {
                                        isLoading = false
                                    }
                                    is GoogleSignInOutcome.Error -> {
                                        isLoading = false
                                        errorMessage = outcome.message
                                    }
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .tactilePressScale(enabled = !isLoading)
                            .testTag("google_sign_in_button"),
                        shape = RoundedCornerShape(tokens.radii.md),
                        enabled = !isLoading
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
                        text = "Signed in as: ${currentUser?.email ?: currentUser?.uid.orEmpty()}",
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
                            }
                        },
                        enabled = !isSavingProfile,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Use Different Google Account")
                    }
                }
            }
        }
    }
}
