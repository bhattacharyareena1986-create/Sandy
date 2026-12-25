package com.example.repositories

import android.content.Context
import com.example.R
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.database.CloudConversationDoc
import com.example.database.CloudMessageDoc
import com.example.database.CloudProjectVersionDoc
import com.example.database.ConversationDao
import com.example.database.ConversationEntity
import com.example.database.MessageEntity
import com.example.database.OperationType
import com.example.database.ProjectVersionDao
import com.example.database.ProjectVersionEntity
import com.example.database.UserProfileDoc
import com.example.database.handleFirestoreError
import com.example.orchestration.IntelligentRouter
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

sealed interface CloudSyncStatus {
    data object Idle : CloudSyncStatus
    data object Syncing : CloudSyncStatus
    data class Synced(
        val syncedConversations: Int,
        val syncedMessages: Int,
        val lastSyncedAtMs: Long
    ) : CloudSyncStatus
    data class Error(val message: String) : CloudSyncStatus
}

data class CloudRestoreSummary(
    val restoredProfileName: String?,
    val restoredConversations: Int,
    val restoredMessages: Int,
    val restoredVersions: Int,
    val uploadedConversations: Int
)

/**
 * Bidirectional offline-first Firestore Vault synchronized with Room SQLite and DataStore.
 * Uses the (default) Firestore database on Firebase project `sandeep-8cde3` unless a custom
 * non-applet named database ID is configured, and automatically falls back to `(default)`
 * if a named database returns `NOT_FOUND`.
 */
class FirestoreSyncRepository(
    private val db: FirebaseFirestore?,
    private val conversationDao: ConversationDao,
    private val projectVersionDao: ProjectVersionDao,
    private val preferencesRepository: AppPreferencesRepository,
    private val auth: FirebaseAuth? = null,
    private val appContext: Context? = null
) {
    constructor(
        context: Context,
        conversationDao: ConversationDao,
        projectVersionDao: ProjectVersionDao,
        preferencesRepository: AppPreferencesRepository
    ) : this(
        db = resolveFirestoreInstance(context.applicationContext),
        conversationDao = conversationDao,
        projectVersionDao = projectVersionDao,
        preferencesRepository = preferencesRepository,
        appContext = context.applicationContext
    )

    companion object {
        private const val TAG = "FirestoreSyncRepository"
        private const val CANONICAL_USER_PROJECT_ID = "sandeep-8cde3"

        /**
         * Resolves the Firestore instance cleanly:
         * - On `sandeep-8cde3`, defaults to `(default)` unless a non-applet custom DB ID is set.
         * - Otherwise uses `R.string.firestore_database_id` when non-blank, with fallback to `(default)`.
         */
        fun resolveFirestoreInstance(context: Context): FirebaseFirestore? {
            val appCtx = context.applicationContext
            return runCatching {
                val app = if (FirebaseApp.getApps(appCtx).isNotEmpty()) {
                    FirebaseApp.getInstance()
                } else {
                    return@runCatching null
                }
                val projectId = app.options.projectId?.trim().orEmpty()
                val configuredDbId = runCatching {
                    appCtx.getString(R.string.firestore_database_id).trim()
                }.getOrDefault("")
                val useDefault = configuredDbId.isBlank() ||
                    (projectId == CANONICAL_USER_PROJECT_ID && configuredDbId.startsWith("ai-studio-"))
                if (useDefault) {
                    runCatching { android.util.Log.i(TAG, "Using (default) Firestore DB for project=$projectId") }
                    FirebaseFirestore.getInstance()
                } else {
                    runCatching {
                        FirebaseFirestore.getInstance(configuredDbId)
                    }.getOrElse { namedErr ->
                        runCatching {
                            android.util.Log.w(
                                TAG,
                                "Named Firestore DB '$configuredDbId' unavailable; falling back to (default)",
                                namedErr
                            )
                        }
                        FirebaseFirestore.getInstance()
                    }
                }
            }.onFailure { err ->
                runCatching {
                    android.util.Log.w(TAG, "Firestore unavailable on this device; continuing local-only", err)
                }
            }.getOrNull()
        }
    }

    @Volatile
    private var activeDb: FirebaseFirestore? = db

    @Volatile
    private var fellBackToDefaultDb: Boolean = false

    private val _syncStatus = MutableStateFlow<CloudSyncStatus>(CloudSyncStatus.Idle)
    val syncStatus: StateFlow<CloudSyncStatus> = _syncStatus.asStateFlow()

    private fun currentAuth(): FirebaseAuth? {
        auth?.let { return it }
        val ctx = appContext
        if (ctx != null && FirebaseApp.getApps(ctx).isEmpty()) {
            return null
        }
        return runCatching { Firebase.auth }.getOrNull()
    }

    private fun requireDb(): FirebaseFirestore {
        return activeDb ?: throw IllegalStateException("Cloud Vault Firestore is unavailable on this device (running local-only).")
    }

    private fun isNamedDbNotFound(error: Throwable): Boolean {
        val fsErr = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull() ?: return false
        return fsErr.code == FirebaseFirestoreException.Code.NOT_FOUND ||
            fsErr.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
    }

    private fun tryFallbackToDefaultDb(cause: Throwable): FirebaseFirestore? {
        if (fellBackToDefaultDb) return null
        val defaultDb = runCatching { FirebaseFirestore.getInstance() }.getOrNull() ?: return null
        if (defaultDb === activeDb) return null
        fellBackToDefaultDb = true
        activeDb = defaultDb
        val code = generateSequence(cause) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()?.code?.name ?: "UNAVAILABLE"
        runCatching {
            android.util.Log.w(
                TAG,
                "Named Firestore DB returned $code; automatically falling back to (default) database",
                cause
            )
        }
        return defaultDb
    }

    private suspend fun <T> withDbFallback(block: suspend (FirebaseFirestore) -> T): T {
        val current = requireDb()
        return try {
            block(current)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isNamedDbNotFound(e)) {
                val fallback = tryFallbackToDefaultDb(e)
                if (fallback != null) {
                    return block(fallback)
                }
            }
            throw e
        }
    }

    private fun requireUserId(): String {
        return currentAuth()?.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Cloud Vault.")
    }

    fun observeUserProfile(userId: String): Flow<UserProfileDoc?> = flow {
        require(userId.isNotBlank()) { "User ID must not be blank." }
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch for profile stream." }
        val path = "users/$uid"
        fun profileFlow(targetDb: FirebaseFirestore): Flow<UserProfileDoc?> =
            targetDb.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObject(UserProfileDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }

        emitAll(
            profileFlow(requireDb())
                .catch { error ->
                    if (isNamedDbNotFound(error)) {
                        val fallbackDb = tryFallbackToDefaultDb(error)
                        if (fallbackDb != null) {
                            emitAll(profileFlow(fallbackDb))
                            return@catch
                        }
                    }
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && currentAuth()?.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun fetchUserProfileOnce(userId: String): Result<UserProfileDoc?> {
        val docPath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch." }
            val snapshot = withDbFallback { firestore ->
                firestore.collection("users").document(uid).get().await()
            }
            val doc = snapshot.toObject(
                UserProfileDoc::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(doc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docPath)
            Result.failure(e)
        }
    }

    suspend fun saveUserProfile(
        displayName: String,
        email: String,
        prefs: AppPreferences
    ): Result<Unit> {
        val cleanName = displayName.trim().take(80)
        if (cleanName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Display name must not be empty."))
        }
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$uidPreview"
        return try {
            val uid = requireUserId()
            withDbFallback { firestore ->
                val docRef = firestore.collection("users").document(uid)
                val existing = docRef.get().await()
                if (existing.exists()) {
                    val updatePayload = mapOf<String, Any>(
                        "displayName" to cleanName,
                        "email" to email.trim().take(160),
                        "themeMode" to prefs.themeMode.name.take(32),
                        "preferredLanguage" to prefs.preferredLanguage.take(64),
                        "selectedEngineId" to prefs.selectedEngineId.take(128),
                        "defaultThinkingMode" to prefs.defaultThinkingMode.name.take(32),
                        "defaultPowerStop" to prefs.defaultPowerStop.name.take(32),
                        "targetFramework" to prefs.targetFramework.name.take(32),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    docRef.update(updatePayload).await()
                } else {
                    val createPayload = mapOf<String, Any>(
                        "userId" to uid,
                        "displayName" to cleanName,
                        "email" to email.trim().take(160),
                        "themeMode" to prefs.themeMode.name.take(32),
                        "preferredLanguage" to prefs.preferredLanguage.take(64),
                        "selectedEngineId" to prefs.selectedEngineId.take(128),
                        "defaultThinkingMode" to prefs.defaultThinkingMode.name.take(32),
                        "defaultPowerStop" to prefs.defaultPowerStop.name.take(32),
                        "targetFramework" to prefs.targetFramework.name.take(32),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    docRef.set(createPayload).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun pushConversation(conversation: ConversationEntity): Result<Unit> {
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$uidPreview/conversations/${conversation.id}"
        return try {
            val uid = requireUserId()
            require(conversation.id.isNotBlank()) { "Conversation ID must not be blank." }
            val title = conversation.title.trim().ifBlank { "Conversation" }.take(160)
            val preview = conversation.lastMessagePreview.take(300)
            val count = conversation.messageCount.coerceIn(0, 100_000)

            withDbFallback { firestore ->
                val docRef = firestore.collection("users").document(uid)
                    .collection("conversations").document(conversation.id)
                val existing = docRef.get().await()
                if (existing.exists()) {
                    docRef.update(
                        mapOf(
                            "title" to title,
                            "lastMessagePreview" to preview,
                            "messageCount" to count,
                            "updatedAtEpochMs" to conversation.updatedAt.coerceAtLeast(0L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } else {
                    docRef.set(
                        mapOf(
                            "userId" to uid,
                            "title" to title,
                            "lastMessagePreview" to preview,
                            "messageCount" to count,
                            "createdAtEpochMs" to conversation.createdAt.coerceAtLeast(0L),
                            "updatedAtEpochMs" to conversation.updatedAt.coerceAtLeast(0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun pushMessage(message: MessageEntity): Result<Unit> {
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$uidPreview/conversations/${message.conversationId}/messages/${message.id}"
        return try {
            val uid = requireUserId()
            require(message.conversationId.isNotBlank() && message.id.isNotBlank()) {
                "Message and conversation IDs must not be blank."
            }
            val safeRole = if (message.role == "user") "user" else "assistant"
            val safeContent = message.content.take(350_000)

            val optionalFields = buildMap<String, Any> {
                message.taskCategory?.take(128)?.let { put("taskCategory", it) }
                message.routingSummary?.take(500)?.let { put("routingSummary", it) }
                message.latencyMs?.coerceAtLeast(0L)?.let { put("latencyMs", it) }
                message.thinkingMode?.take(64)?.let { put("thinkingMode", it) }
                message.ensembleMode?.take(128)?.let { put("ensembleMode", it) }
                message.tracesJson?.take(150_000)?.let { put("tracesJson", it) }
                message.artifactsJson?.take(350_000)?.let { put("artifactsJson", it) }
                message.previewHtml?.take(350_000)?.let { put("previewHtml", it) }
            }

            withDbFallback { firestore ->
                val docRef = firestore.collection("users").document(uid)
                    .collection("conversations").document(message.conversationId)
                    .collection("messages").document(message.id)
                val existing = docRef.get().await()
                if (existing.exists()) {
                    val updatePayload = mutableMapOf<String, Any>(
                        "content" to safeContent,
                        "errorFlag" to message.isError,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    updatePayload.putAll(optionalFields)
                    docRef.update(updatePayload).await()
                } else {
                    val createPayload = mutableMapOf<String, Any>(
                        "userId" to uid,
                        "conversationId" to message.conversationId,
                        "role" to safeRole,
                        "content" to safeContent,
                        "timestampEpochMs" to message.timestamp.coerceAtLeast(0L),
                        "errorFlag" to message.isError,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    createPayload.putAll(optionalFields)
                    docRef.set(createPayload).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun pushProjectVersion(version: ProjectVersionEntity): Result<Unit> {
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$uidPreview/versions/${version.id}"
        return try {
            val uid = requireUserId()
            require(version.id.isNotBlank() && version.conversationId.isNotBlank()) {
                "Version and conversation IDs must not be blank."
            }
            val optionalPreview = version.previewHtml?.take(400_000)
            withDbFallback { firestore ->
                val docRef = firestore.collection("users").document(uid)
                    .collection("versions").document(version.id)
                val existing = docRef.get().await()
                if (existing.exists()) {
                    val updatePayload = mutableMapOf<String, Any>(
                        "versionNumber" to version.versionNumber.coerceIn(1, 100_000),
                        "summary" to version.summary.take(200),
                        "filesJson" to version.filesJson.take(400_000),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    if (optionalPreview != null) updatePayload["previewHtml"] = optionalPreview
                    docRef.update(updatePayload).await()
                } else {
                    val createPayload = mutableMapOf<String, Any>(
                        "userId" to uid,
                        "conversationId" to version.conversationId,
                        "versionNumber" to version.versionNumber.coerceIn(1, 100_000),
                        "summary" to version.summary.take(200),
                        "filesJson" to version.filesJson.take(400_000),
                        "createdAtEpochMs" to version.createdAtEpochMs.coerceAtLeast(0L),
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    if (optionalPreview != null) createPayload["previewHtml"] = optionalPreview
                    docRef.set(createPayload).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteCloudConversation(conversationId: String): Result<Unit> {
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$uidPreview/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            withDbFallback { firestore ->
                val convRef = firestore.collection("users").document(uid)
                    .collection("conversations").document(conversationId)
                val msgSnapshots = convRef.collection("messages").get().await()
                msgSnapshots.documents.forEach { it.reference.delete().await() }
                convRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteAllCloudConversations(): Result<Unit> {
        val uidPreview = currentAuth()?.currentUser?.uid ?: "unauthenticated"
        val basePath = "users/$uidPreview/conversations"
        return try {
            val uid = requireUserId()
            withDbFallback { firestore ->
                val convs = firestore.collection("users").document(uid).collection("conversations").get().await()
                convs.documents.forEach { convDoc ->
                    val msgs = convDoc.reference.collection("messages").get().await()
                    msgs.documents.forEach { it.reference.delete().await() }
                    convDoc.reference.delete().await()
                }
                val vers = firestore.collection("users").document(uid).collection("versions").get().await()
                vers.documents.forEach { it.reference.delete().await() }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, basePath)
            Result.failure(e)
        }
    }

    /**
     * Full bidirectional sync:
     * 1. Pulls user profile & preferences from Cloud Firestore and restores local state.
     * 2. Pulls conversations, messages, and project versions from Cloud Firestore into Room.
     * 3. Pushes any local Room conversations/messages not yet in Cloud Firestore.
     */
    suspend fun syncWithCloudVault(userId: String): Result<CloudRestoreSummary> {
        _syncStatus.value = CloudSyncStatus.Syncing
        val basePath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch during Cloud Vault sync." }

            // 1. Pull user profile & preferences (triggers automatic NOT_FOUND fallback to (default) DB if needed)
            var restoredProfileName: String? = null
            val profileSnap = withDbFallback { firestore ->
                firestore.collection("users").document(uid).get().await()
            }
            if (profileSnap.exists()) {
                val profile = profileSnap.toObject(
                    UserProfileDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                if (profile != null && profile.displayName.isNotBlank()) {
                    restoredProfileName = profile.displayName
                    preferencesRepository.setUserProfileForUid(uid, profile.displayName, profile.email)
                    runCatching { AppThemeMode.valueOf(profile.themeMode) }.getOrNull()
                        ?.let { preferencesRepository.setThemeMode(it) }
                    if (profile.preferredLanguage.isNotBlank()) {
                        preferencesRepository.setPreferredLanguage(profile.preferredLanguage)
                    }
                    if (profile.selectedEngineId.isNotBlank()) {
                        preferencesRepository.setSelectedEngineId(profile.selectedEngineId)
                    } else {
                        preferencesRepository.setSelectedEngineId(IntelligentRouter.SUPER_MIXED_ENGINE_ID)
                    }
                    runCatching { ThinkingMode.valueOf(profile.defaultThinkingMode) }.getOrNull()
                        ?.let { preferencesRepository.setDefaultThinkingMode(it) }
                    preferencesRepository.setDefaultPowerStop(PowerStop.fromNameOrLegacy(profile.defaultPowerStop))
                    runCatching { TargetFramework.valueOf(profile.targetFramework) }.getOrNull()
                        ?.let { preferencesRepository.setTargetFramework(it) }
                }
            }

            // 2. Pull remote conversations & messages into Room
            val remoteConvsSnap = requireDb().collection("users").document(uid)
                .collection("conversations").get().await()
            val remoteConvs = remoteConvsSnap.toObjects(
                CloudConversationDoc::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            var restoredMessagesCount = 0
            val remoteConvIds = mutableSetOf<String>()

            for (conv in remoteConvs) {
                if (conv.id.isBlank()) continue
                remoteConvIds.add(conv.id)
                val localExisting = conversationDao.getConversationById(conv.id)
                val entity = ConversationEntity(
                    id = conv.id,
                    title = conv.title.ifBlank { "Conversation" },
                    createdAt = conv.createdAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    updatedAt = conv.updatedAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    lastMessagePreview = conv.lastMessagePreview,
                    messageCount = conv.messageCount.toInt()
                )
                if (localExisting == null) {
                    conversationDao.insertConversation(entity)
                } else if (entity.updatedAt > localExisting.updatedAt) {
                    conversationDao.updateConversation(entity)
                }

                val remoteMsgsSnap = requireDb().collection("users").document(uid)
                    .collection("conversations").document(conv.id)
                    .collection("messages").get().await()
                val remoteMsgs = remoteMsgsSnap.toObjects(
                    CloudMessageDoc::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                remoteMsgs.forEach { msg ->
                    if (msg.id.isNotBlank()) {
                        val decodedTraces = ConversationRepository.decodeTracesJson(msg.tracesJson)
                        val derivedModelName = when {
                            msg.role == "user" -> null
                            msg.errorFlag -> "Engine Notice"
                            msg.ensembleMode == "SINGLE_MODEL_DIRECT" || msg.ensembleMode == "SINGLE_FAST_ROUTE" ->
                                decodedTraces.lastOrNull { it.status == "SUCCESS" }?.modelId
                                    ?: "SUPER MIXED MULTI MODEL"
                            else -> "SUPER MIXED MULTI MODEL"
                        }
                        val derivedTerminalState = when {
                            msg.role == "user" -> null
                            msg.errorFlag -> "FAILED"
                            else -> "COMPLETED"
                        }
                        conversationDao.insertMessage(
                            MessageEntity(
                                id = msg.id,
                                conversationId = conv.id,
                                role = if (msg.role == "user") "user" else "assistant",
                                content = msg.content,
                                timestamp = msg.timestampEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                taskCategory = msg.taskCategory,
                                routingSummary = msg.routingSummary,
                                latencyMs = msg.latencyMs,
                                isError = msg.errorFlag,
                                thinkingMode = msg.thinkingMode,
                                ensembleMode = msg.ensembleMode,
                                tracesJson = msg.tracesJson,
                                artifactsJson = msg.artifactsJson,
                                previewHtml = msg.previewHtml,
                                modelDisplayName = derivedModelName,
                                terminalState = derivedTerminalState
                            )
                        )
                        restoredMessagesCount++
                    }
                }
            }

            // 3. Pull remote versions into Room
            val remoteVersionsSnap = requireDb().collection("users").document(uid)
                .collection("versions").get().await()
            val remoteVersions = remoteVersionsSnap.toObjects(
                CloudProjectVersionDoc::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            var restoredVersionsCount = 0
            remoteVersions.forEach { ver ->
                if (ver.id.isNotBlank() && ver.conversationId.isNotBlank()) {
                    projectVersionDao.insertVersion(
                        ProjectVersionEntity(
                            id = ver.id,
                            conversationId = ver.conversationId,
                            versionNumber = ver.versionNumber.toInt().coerceAtLeast(1),
                            summary = ver.summary,
                            filesJson = ver.filesJson,
                            previewHtml = ver.previewHtml,
                            createdAtEpochMs = ver.createdAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    )
                    restoredVersionsCount++
                }
            }

            // 4. Push local conversations & messages that are missing or newer
            val localConvs = conversationDao.observeAllConversations().first()
            var uploadedConvsCount = 0
            for (localConv in localConvs) {
                val localMsgs = conversationDao.getMessagesForConversationOnce(localConv.id)
                if (localConv.id !in remoteConvIds) {
                    pushConversation(localConv).getOrThrow()
                    uploadedConvsCount++
                }
                localMsgs.forEach { msg ->
                    pushMessage(msg)
                }
            }

            val totalLocalConvs = conversationDao.observeAllConversations().first().size
            _syncStatus.value = CloudSyncStatus.Synced(
                syncedConversations = totalLocalConvs,
                syncedMessages = restoredMessagesCount,
                lastSyncedAtMs = System.currentTimeMillis()
            )
            Result.success(
                CloudRestoreSummary(
                    restoredProfileName = restoredProfileName,
                    restoredConversations = remoteConvs.size,
                    restoredMessages = restoredMessagesCount,
                    restoredVersions = restoredVersionsCount,
                    uploadedConversations = uploadedConvsCount
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, basePath)
            val errMsg = e.localizedMessage ?: "Cloud Vault sync failed."
            _syncStatus.value = CloudSyncStatus.Error(errMsg)
            Result.failure(e)
        }
    }
}
