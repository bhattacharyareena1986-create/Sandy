package com.example.repositories

import com.example.data.models.ActivityEventItem
import com.example.data.models.ActivityEventKind
import com.example.data.models.ExecutionStepItem
import com.example.data.models.GeneratedArtifactFile
import com.example.data.models.ProviderCallTrace
import com.example.data.models.ProviderId
import com.example.data.models.StepStatus
import com.example.database.ConversationDao
import com.example.database.ConversationEntity
import com.example.database.MessageEntity
import com.example.workspace.ProjectVersionManager
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class ConversationRepository(
    private val dao: ConversationDao,
    private val firestoreSync: FirestoreSyncRepository? = null
) {
    fun observeAllConversations(): Flow<List<ConversationEntity>> = dao.observeAllConversations()

    fun searchConversations(query: String): Flow<List<ConversationEntity>> =
        if (query.isBlank()) dao.observeAllConversations() else dao.searchConversations(query.trim())

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        dao.observeMessagesForConversation(conversationId)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        dao.getMessagesForConversationOnce(conversationId)

    suspend fun createConversation(firstPrompt: String): ConversationEntity {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val title = generateConversationTitle(firstPrompt)
        val entity = ConversationEntity(
            id = id,
            title = title,
            createdAt = now,
            updatedAt = now,
            lastMessagePreview = firstPrompt.trim().take(120),
            messageCount = 0
        )
        dao.insertConversation(entity)
        runCatching { firestoreSync?.pushConversation(entity) }
        return entity
    }

    suspend fun appendMessage(
        conversationId: String,
        role: String,
        content: String,
        taskCategory: String? = null,
        routingSummary: String? = null,
        latencyMs: Long? = null,
        isError: Boolean = false,
        attachmentUri: String? = null,
        thinkingMode: String? = null,
        ensembleMode: String? = null,
        traces: List<ProviderCallTrace> = emptyList(),
        artifacts: List<GeneratedArtifactFile> = emptyList(),
        rawArtifactsJson: String? = null,
        previewHtml: String? = null,
        modelDisplayName: String? = null,
        terminalState: String? = null,
        steps: List<ExecutionStepItem> = emptyList(),
        activityEvents: List<ActivityEventItem> = emptyList(),
        messageId: String = UUID.randomUUID().toString()
    ): MessageEntity {
        val now = System.currentTimeMillis()
        val message = MessageEntity(
            id = messageId,
            conversationId = conversationId,
            role = role,
            content = content,
            timestamp = now,
            taskCategory = taskCategory,
            routingSummary = routingSummary,
            latencyMs = latencyMs,
            isError = isError,
            attachmentUri = attachmentUri,
            thinkingMode = thinkingMode,
            ensembleMode = ensembleMode,
            tracesJson = if (traces.isNotEmpty()) encodeTracesJson(traces) else null,
            artifactsJson = rawArtifactsJson ?: if (artifacts.isNotEmpty()) ProjectVersionManager.encodeFilesJson(artifacts) else null,
            previewHtml = previewHtml,
            modelDisplayName = modelDisplayName,
            terminalState = terminalState,
            stepsJson = if (steps.isNotEmpty()) encodeStepsJson(steps) else null,
            activityEventsJson = if (activityEvents.isNotEmpty()) encodeActivityEventsJson(activityEvents) else null
        )
        dao.insertMessage(message)

        val existing = dao.getConversationById(conversationId)
        val currentMessages = dao.getMessagesForConversationOnce(conversationId)
        var updatedConv: ConversationEntity? = null
        if (existing != null) {
            val updatedTitle = if (existing.title == "New Conversation" && role == "user") {
                generateConversationTitle(content)
            } else {
                existing.title
            }
            updatedConv = existing.copy(
                title = updatedTitle,
                updatedAt = now,
                lastMessagePreview = content.trim().replace('\n', ' ').take(120),
                messageCount = currentMessages.size
            )
            dao.updateConversation(updatedConv)
        }
        updatedConv?.let { conv ->
            runCatching { firestoreSync?.pushConversation(conv) }
        }
        runCatching { firestoreSync?.pushMessage(message) }
        return message
    }

    suspend fun upsertAssistantProgress(
        conversationId: String,
        messageId: String,
        createdAtTimestamp: Long,
        content: String,
        taskCategory: String? = null,
        routingSummary: String? = null,
        latencyMs: Long? = null,
        isError: Boolean = false,
        thinkingMode: String? = null,
        ensembleMode: String? = null,
        traces: List<ProviderCallTrace> = emptyList(),
        artifacts: List<GeneratedArtifactFile> = emptyList(),
        rawArtifactsJson: String? = null,
        previewHtml: String? = null,
        modelDisplayName: String? = null,
        terminalState: String? = null,
        steps: List<ExecutionStepItem> = emptyList(),
        activityEvents: List<ActivityEventItem> = emptyList(),
        syncToCloud: Boolean = false
    ): MessageEntity {
        val message = MessageEntity(
            id = messageId,
            conversationId = conversationId,
            role = "assistant",
            content = content,
            timestamp = createdAtTimestamp,
            taskCategory = taskCategory,
            routingSummary = routingSummary,
            latencyMs = latencyMs,
            isError = isError,
            attachmentUri = null,
            thinkingMode = thinkingMode,
            ensembleMode = ensembleMode,
            tracesJson = if (traces.isNotEmpty()) encodeTracesJson(traces) else null,
            artifactsJson = rawArtifactsJson ?: if (artifacts.isNotEmpty()) ProjectVersionManager.encodeFilesJson(artifacts) else null,
            previewHtml = previewHtml,
            modelDisplayName = modelDisplayName,
            terminalState = terminalState,
            stepsJson = if (steps.isNotEmpty()) encodeStepsJson(steps) else null,
            activityEventsJson = if (activityEvents.isNotEmpty()) encodeActivityEventsJson(activityEvents) else null
        )
        dao.insertMessage(message)

        val existing = dao.getConversationById(conversationId)
        val currentMessages = dao.getMessagesForConversationOnce(conversationId)
        val previewText = content.trim().replace('\n', ' ').take(120)
            .ifBlank { modelDisplayName?.let { "$it • Generating..." } ?: "Generating response..." }
        val updatedConv = existing?.copy(
            updatedAt = System.currentTimeMillis(),
            lastMessagePreview = previewText,
            messageCount = currentMessages.size
        )
        if (updatedConv != null) {
            dao.updateConversation(updatedConv)
            if (syncToCloud) {
                runCatching { firestoreSync?.pushConversation(updatedConv) }
            }
        }
        if (syncToCloud) {
            runCatching { firestoreSync?.pushMessage(message) }
        }
        return message
    }

    suspend fun getConversationSnapshot(conversationId: String): Pair<ConversationEntity, List<MessageEntity>>? {
        val conv = dao.getConversationById(conversationId) ?: return null
        val msgs = dao.getMessagesForConversationOnce(conversationId)
        return conv to msgs
    }

    suspend fun restoreConversationSnapshot(
        conversation: ConversationEntity,
        messages: List<MessageEntity>
    ) {
        dao.restoreConversationSnapshot(conversation, messages)
        runCatching {
            firestoreSync?.pushConversation(conversation)
            messages.forEach { firestoreSync?.pushMessage(it) }
        }
    }

    suspend fun deleteMessage(messageId: String) {
        dao.deleteMessageById(messageId)
    }

    suspend fun clearConversationMessages(conversationId: String) {
        dao.deleteMessagesForConversation(conversationId)
        val existing = dao.getConversationById(conversationId)
        if (existing != null) {
            val updated = existing.copy(
                updatedAt = System.currentTimeMillis(),
                lastMessagePreview = "",
                messageCount = 0
            )
            dao.updateConversation(updated)
            runCatching { firestoreSync?.pushConversation(updated) }
        }
    }

    suspend fun deleteConversation(conversationId: String) {
        dao.deleteConversationById(conversationId)
        runCatching { firestoreSync?.deleteCloudConversation(conversationId) }
    }

    suspend fun deleteAllConversations() {
        dao.deleteAllConversations()
        runCatching { firestoreSync?.deleteAllCloudConversations() }
    }

    private fun generateConversationTitle(prompt: String): String {
        val clean = prompt.trim().replace(Regex("\\s+"), " ")
        return when {
            clean.isEmpty() -> "Image Analysis"
            clean.length <= 42 -> clean
            else -> clean.take(39).trimEnd() + "..."
        }
    }

    companion object {
        fun encodeTracesJson(traces: List<ProviderCallTrace>): String {
            val arr = JSONArray()
            traces.forEach { t ->
                arr.put(
                    JSONObject()
                        .put("stage", t.stage)
                        .put("roleLabel", t.roleLabel)
                        .put("providerId", t.providerId.name)
                        .put("originCompany", t.originCompany)
                        .put("modelId", t.modelId)
                        .put("status", t.status)
                        .put("latencyMs", t.latencyMs)
                        .put("estimatedTokens", t.estimatedTokens ?: JSONObject.NULL)
                        .put("appliedReasoningConfig", t.appliedReasoningConfig)
                        .put("errorMessage", t.errorMessage ?: JSONObject.NULL)
                )
            }
            return arr.toString()
        }

        fun decodeTracesJson(json: String?): List<ProviderCallTrace> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val pId = runCatching { ProviderId.valueOf(o.optString("providerId")) }
                            .getOrDefault(ProviderId.GEMINI)
                        add(
                            ProviderCallTrace(
                                stage = o.optString("stage"),
                                roleLabel = o.optString("roleLabel"),
                                providerId = pId,
                                originCompany = o.optString("originCompany"),
                                modelId = o.optString("modelId"),
                                status = o.optString("status"),
                                latencyMs = o.optLong("latencyMs", 0L),
                                estimatedTokens = if (o.isNull("estimatedTokens")) null else o.optInt("estimatedTokens"),
                                appliedReasoningConfig = o.optString("appliedReasoningConfig", "Default"),
                                errorMessage = if (o.isNull("errorMessage")) null else o.optString("errorMessage")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        fun encodeStepsJson(steps: List<ExecutionStepItem>): String {
            val arr = JSONArray()
            steps.forEach { s ->
                arr.put(
                    JSONObject()
                        .put("stepId", s.stepId)
                        .put("label", s.label)
                        .put("status", s.status.name)
                        .put("detail", s.detail ?: JSONObject.NULL)
                )
            }
            return arr.toString()
        }

        fun decodeStepsJson(json: String?): List<ExecutionStepItem> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val status = runCatching { StepStatus.valueOf(o.optString("status")) }
                            .getOrDefault(StepStatus.DONE)
                        add(
                            ExecutionStepItem(
                                stepId = o.optString("stepId"),
                                label = o.optString("label"),
                                status = status,
                                detail = if (o.isNull("detail")) null else o.optString("detail")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        fun encodeActivityEventsJson(events: List<ActivityEventItem>): String {
            val arr = JSONArray()
            events.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("id", e.id)
                        .put("timestampMs", e.timestampMs)
                        .put("kind", e.kind.name)
                        .put("title", e.title)
                        .put("detail", e.detail ?: JSONObject.NULL)
                )
            }
            return arr.toString()
        }

        fun decodeActivityEventsJson(json: String?): List<ActivityEventItem> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val kind = runCatching { ActivityEventKind.valueOf(o.optString("kind")) }
                            .getOrDefault(ActivityEventKind.INFO)
                        add(
                            ActivityEventItem(
                                id = o.optString("id"),
                                timestampMs = o.optLong("timestampMs", 0L),
                                kind = kind,
                                title = o.optString("title"),
                                detail = if (o.isNull("detail")) null else o.optString("detail")
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
