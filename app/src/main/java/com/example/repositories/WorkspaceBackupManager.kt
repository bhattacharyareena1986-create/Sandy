package com.example.repositories

import android.content.Context
import android.net.Uri
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.database.ConversationDao
import com.example.database.ConversationEntity
import com.example.database.MessageEntity
import com.example.database.ProjectVersionDao
import com.example.database.ProjectVersionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class WorkspaceBackupSummary(
    val conversationsCount: Int,
    val messagesCount: Int,
    val projectVersionsCount: Int,
    val preferencesIncluded: Boolean
)

data class ParsedWorkspaceBackup(
    val schemaVersion: Int,
    val exportedAtMs: Long,
    val conversations: List<ConversationEntity>,
    val messages: List<MessageEntity>,
    val projectVersions: List<ProjectVersionEntity>,
    val preferencesJson: JSONObject?
)

/**
 * $0.00 Zero-Cloud reinstall-safe JSON Backup & Restore engine.
 * Uses Android Storage Access Framework URIs (CreateDocument / OpenDocument).
 * Strictly validates schema & bounds before performing safe Room merge/upserts
 * (preserving ForeignKey.CASCADE safety via IGNORE + @Update for ConversationEntity).
 */
class WorkspaceBackupManager(
    private val conversationDao: ConversationDao,
    private val projectVersionDao: ProjectVersionDao,
    private val preferencesRepository: AppPreferencesRepository? = null
) {

    suspend fun exportToUri(context: Context, destinationUri: Uri): Result<WorkspaceBackupSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conversations = conversationDao.getAllConversationsOnce()
                val messages = conversationDao.getAllMessagesOnce()
                val versions = projectVersionDao.getAllProjectVersionsOnce()
                val prefs = preferencesRepository?.preferencesFlow?.first()
                val userInfo = preferencesRepository?.userInfoFlow?.first()

                val jsonText = exportToJsonString(
                    conversations = conversations,
                    messages = messages,
                    projectVersions = versions,
                    preferences = prefs,
                    displayName = userInfo?.first
                )
                val out = context.contentResolver.openOutputStream(destinationUri, "wt")
                    ?: throw IllegalStateException("Unable to open selected backup file for writing.")
                out.use { stream ->
                    stream.write(jsonText.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                WorkspaceBackupSummary(
                    conversationsCount = conversations.size,
                    messagesCount = messages.size,
                    projectVersionsCount = versions.size,
                    preferencesIncluded = prefs != null
                )
            }
        }

    suspend fun importFromUri(context: Context, sourceUri: Uri): Result<WorkspaceBackupSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val input = context.contentResolver.openInputStream(sourceUri)
                    ?: throw IllegalStateException("Unable to open selected backup file for reading.")
                val rawJson = input.use { stream ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = stream.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_BACKUP_BYTES) {
                            throw IllegalArgumentException("Backup file exceeds maximum supported size (20 MB).")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toString(Charsets.UTF_8.name())
                }
                importFromJsonString(rawJson)
            }
        }

    suspend fun importFromJsonString(rawJson: String): WorkspaceBackupSummary {
        val parsed = parseAndValidateBackupJson(rawJson)
        val validConversationIds = parsed.conversations.map { it.id }.toSet()

        // Safe upsert: IGNORE + @Update prevents ForeignKey.CASCADE from wiping existing messages.
        parsed.conversations.forEach { conv ->
            conversationDao.insertConversation(conv)
            conversationDao.updateConversation(conv)
        }
        val safeMessages = parsed.messages.filter { it.conversationId in validConversationIds }
        if (safeMessages.isNotEmpty()) {
            conversationDao.insertMessages(safeMessages)
        }
        parsed.projectVersions.forEach { version ->
            projectVersionDao.insertVersion(version)
        }
        val prefsApplied = applyPreferencesIfPresent(parsed.preferencesJson)
        return WorkspaceBackupSummary(
            conversationsCount = parsed.conversations.size,
            messagesCount = safeMessages.size,
            projectVersionsCount = parsed.projectVersions.size,
            preferencesIncluded = prefsApplied
        )
    }

    private suspend fun applyPreferencesIfPresent(obj: JSONObject?): Boolean {
        val repo = preferencesRepository ?: return false
        if (obj == null) return false
        obj.optString("themeMode").takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { AppThemeMode.valueOf(raw) }.getOrNull()?.let { repo.setThemeMode(it) }
        }
        obj.optString("preferredLanguage").takeIf { it.isNotBlank() }?.let {
            repo.setPreferredLanguage(it)
        }
        if (obj.has("multiModelCollaborationEnabled")) {
            repo.setMultiModelCollaboration(obj.optBoolean("multiModelCollaborationEnabled", true))
        }
        if (obj.has("showRoutingMetadataBadge")) {
            repo.setShowRoutingBadge(obj.optBoolean("showRoutingMetadataBadge", true))
        }
        obj.optString("defaultThinkingMode").takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { ThinkingMode.valueOf(raw) }.getOrNull()?.let { repo.setDefaultThinkingMode(it) }
        }
        obj.optString("defaultPowerStop").takeIf { it.isNotBlank() }?.let { raw ->
            repo.setDefaultPowerStop(PowerStop.fromNameOrLegacy(raw))
        }
        obj.optString("targetFramework").takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { TargetFramework.valueOf(raw) }.getOrNull()?.let { repo.setTargetFramework(it) }
        }
        obj.optString("defaultNetMode").takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { NetMode.valueOf(raw) }.getOrNull()?.let { repo.setDefaultNetMode(it) }
        }
        if (obj.has("webContextBudgetChars")) {
            repo.setWebContextBudgetChars(
                obj.optInt("webContextBudgetChars", AppPreferences.DEFAULT_WEB_CONTEXT_BUDGET_CHARS)
            )
        }
        obj.optString("displayName").takeIf { it.isNotBlank() }?.let { name ->
            val existingEmail = repo.userInfoFlow.first().second.orEmpty()
            repo.setUserInfo(name, existingEmail)
        }
        return true
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_BACKUP_BYTES = 20 * 1024 * 1024 // 20 MB safety cap
        private const val FORMAT_IDENTIFIER = "super_mixed_workspace_backup"

        fun exportToJsonString(
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>,
            projectVersions: List<ProjectVersionEntity>,
            preferences: AppPreferences? = null,
            displayName: String? = null,
            exportedAtMs: Long = System.currentTimeMillis()
        ): String {
            val root = JSONObject()
            root.put("format", FORMAT_IDENTIFIER)
            root.put("schemaVersion", SCHEMA_VERSION)
            root.put("exportedAtMs", exportedAtMs)

            val convArray = JSONArray()
            conversations.forEach { c ->
                convArray.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("title", c.title)
                        .put("createdAt", c.createdAt)
                        .put("updatedAt", c.updatedAt)
                        .put("lastMessagePreview", c.lastMessagePreview)
                        .put("messageCount", c.messageCount)
                )
            }
            root.put("conversations", convArray)

            val msgArray = JSONArray()
            messages.forEach { m ->
                msgArray.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("conversationId", m.conversationId)
                        .put("role", m.role)
                        .put("content", m.content)
                        .put("timestamp", m.timestamp)
                        .putNullable("taskCategory", m.taskCategory)
                        .putNullable("routingSummary", m.routingSummary)
                        .putNullableLong("latencyMs", m.latencyMs)
                        .put("isError", m.isError)
                        .putNullable("attachmentUri", m.attachmentUri)
                        .putNullable("thinkingMode", m.thinkingMode)
                        .putNullable("ensembleMode", m.ensembleMode)
                        .putNullable("tracesJson", m.tracesJson)
                        .putNullable("artifactsJson", m.artifactsJson)
                        .putNullable("previewHtml", m.previewHtml)
                        .putNullable("modelDisplayName", m.modelDisplayName)
                        .putNullable("terminalState", m.terminalState)
                        .putNullable("stepsJson", m.stepsJson)
                        .putNullable("activityEventsJson", m.activityEventsJson)
                )
            }
            root.put("messages", msgArray)

            val verArray = JSONArray()
            projectVersions.forEach { v ->
                verArray.put(
                    JSONObject()
                        .put("id", v.id)
                        .put("conversationId", v.conversationId)
                        .put("versionNumber", v.versionNumber)
                        .put("summary", v.summary)
                        .put("filesJson", v.filesJson)
                        .putNullable("previewHtml", v.previewHtml)
                        .put("createdAtEpochMs", v.createdAtEpochMs)
                )
            }
            root.put("projectVersions", verArray)

            if (preferences != null) {
                val prefsObj = JSONObject()
                    .put("themeMode", preferences.themeMode.name)
                    .put("preferredLanguage", preferences.preferredLanguage)
                    .put("multiModelCollaborationEnabled", preferences.multiModelCollaborationEnabled)
                    .put("showRoutingMetadataBadge", preferences.showRoutingMetadataBadge)
                    .put("defaultThinkingMode", preferences.defaultThinkingMode.name)
                    .put("defaultPowerStop", preferences.defaultPowerStop.name)
                    .put("targetFramework", preferences.targetFramework.name)
                    .put("defaultNetMode", preferences.defaultNetMode.name)
                    .put("webContextBudgetChars", preferences.webContextBudgetChars)
                if (!displayName.isNullOrBlank()) {
                    prefsObj.put("displayName", displayName)
                }
                root.put("preferences", prefsObj)
            }
            return root.toString(2)
        }

        fun parseAndValidateBackupJson(rawJson: String): ParsedWorkspaceBackup {
            if (rawJson.isBlank()) {
                throw IllegalArgumentException("Backup file is empty.")
            }
            val root = runCatching { JSONObject(rawJson) }.getOrElse {
                throw IllegalArgumentException("Invalid JSON format in backup file.")
            }
            val format = root.optString("format", "")
            if (format.isNotBlank() && format != FORMAT_IDENTIFIER) {
                throw IllegalArgumentException("Unrecognized backup format: '$format'.")
            }
            val version = root.optInt("schemaVersion", -1)
            if (version != SCHEMA_VERSION) {
                throw IllegalArgumentException("Unsupported backup schema version ($version). Expected version $SCHEMA_VERSION.")
            }
            val convArray = root.optJSONArray("conversations")
                ?: throw IllegalArgumentException("Backup is missing 'conversations' array.")
            val msgArray = root.optJSONArray("messages")
                ?: throw IllegalArgumentException("Backup is missing 'messages' array.")
            val verArray = root.optJSONArray("projectVersions") ?: JSONArray()

            val conversations = buildList {
                for (i in 0 until convArray.length()) {
                    val obj = convArray.optJSONObject(i)
                        ?: throw IllegalArgumentException("Invalid conversation entry at index $i.")
                    val id = obj.optString("id").trim()
                    if (id.isEmpty()) throw IllegalArgumentException("Conversation at index $i has empty id.")
                    add(
                        ConversationEntity(
                            id = id,
                            title = obj.optString("title", "Restored Chat"),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                            lastMessagePreview = obj.optString("lastMessagePreview", ""),
                            messageCount = obj.optInt("messageCount", 0).coerceAtLeast(0)
                        )
                    )
                }
            }

            val messages = buildList {
                for (i in 0 until msgArray.length()) {
                    val obj = msgArray.optJSONObject(i)
                        ?: throw IllegalArgumentException("Invalid message entry at index $i.")
                    val id = obj.optString("id").trim()
                    val convId = obj.optString("conversationId").trim()
                    val role = obj.optString("role").trim()
                    if (id.isEmpty() || convId.isEmpty() || role !in setOf("user", "assistant")) {
                        throw IllegalArgumentException("Message at index $i is missing required id, conversationId, or valid role.")
                    }
                    add(
                        MessageEntity(
                            id = id,
                            conversationId = convId,
                            role = role,
                            content = obj.optString("content", ""),
                            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                            taskCategory = obj.optNullableString("taskCategory"),
                            routingSummary = obj.optNullableString("routingSummary"),
                            latencyMs = obj.optNullableLong("latencyMs"),
                            isError = obj.optBoolean("isError", false),
                            attachmentUri = obj.optNullableString("attachmentUri"),
                            thinkingMode = obj.optNullableString("thinkingMode"),
                            ensembleMode = obj.optNullableString("ensembleMode"),
                            tracesJson = obj.optNullableString("tracesJson"),
                            artifactsJson = obj.optNullableString("artifactsJson"),
                            previewHtml = obj.optNullableString("previewHtml"),
                            modelDisplayName = obj.optNullableString("modelDisplayName"),
                            terminalState = obj.optNullableString("terminalState"),
                            stepsJson = obj.optNullableString("stepsJson"),
                            activityEventsJson = obj.optNullableString("activityEventsJson")
                        )
                    )
                }
            }

            val versions = buildList {
                for (i in 0 until verArray.length()) {
                    val obj = verArray.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val convId = obj.optString("conversationId").trim()
                    if (id.isEmpty() || convId.isEmpty()) continue
                    add(
                        ProjectVersionEntity(
                            id = id,
                            conversationId = convId,
                            versionNumber = obj.optInt("versionNumber", 1).coerceAtLeast(1),
                            summary = obj.optString("summary", "Restored version"),
                            filesJson = obj.optString("filesJson", "[]"),
                            previewHtml = obj.optNullableString("previewHtml"),
                            createdAtEpochMs = obj.optLong("createdAtEpochMs", System.currentTimeMillis())
                        )
                    )
                }
            }

            return ParsedWorkspaceBackup(
                schemaVersion = version,
                exportedAtMs = root.optLong("exportedAtMs", 0L),
                conversations = conversations,
                messages = messages,
                projectVersions = versions,
                preferencesJson = root.optJSONObject("preferences")
            )
        }

        private fun JSONObject.putNullable(key: String, value: String?): JSONObject {
            if (value != null) put(key, value)
            return this
        }

        private fun JSONObject.putNullableLong(key: String, value: Long?): JSONObject {
            if (value != null) put(key, value)
            return this
        }

        private fun JSONObject.optNullableString(key: String): String? {
            if (!has(key) || isNull(key)) return null
            return optString(key)
        }

        private fun JSONObject.optNullableLong(key: String): Long? {
            if (!has(key) || isNull(key)) return null
            return optLong(key)
        }
    }
}
