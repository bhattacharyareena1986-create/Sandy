package com.example.fusion

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class OwnerModelDefinition(
    val id: String,
    val displayName: String,
    val developer: String = OWNER_DEVELOPER_LABEL,
    val canonicalModelId: String = id,
    val scoreBadge: String = CUSTOM_BADGE,
    val subLabel: String = "",
    val systemDirective: String,
    val preferredProviderOrder: List<String> = DEFAULT_PROVIDER_ORDER,
    val defaultThinkingMode: String = "CRITICAL",
    val createdAt: Long = System.currentTimeMillis(),
    val isPinned: Boolean = true,
    val isBuiltIn: Boolean = false,
    val rank: Int = 99
) {
    companion object {
        const val OWNER_DEVELOPER_LABEL = "Made by the Owner"
        const val CUSTOM_BADGE = "OWNER CUSTOM"
        val DEFAULT_PROVIDER_ORDER = listOf(
            "FIREBASE_AI_LOGIC",
            "NVIDIA_NIM",
            "OPENROUTER_FREE",
            "GROQ",
            "MISTRAL_DIRECT",
            "CEREBRAS"
        )
    }
}

data class OwnerVaultImportResult(
    val totalInBackup: Int,
    val restoredCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val totalActiveCount: Int
)

/**
 * Persistent local vault (`filesDir/owner_models_vault.json`) with atomic writes and SAF JSON
 * backup/restore so Owner-built models (`Carbon 4`, `Gemini 4 Neon`, `GPT-6.3 Astra`,
 * `Claude Opus 5.5`, `Fable 5.2`, `SUPER MIXED MULTI MODEL`, and user-created custom formulas)
 * NEVER vanish across Free Pool resets or app upgrades.
 */
class OwnerModelVaultStore(
    private val vaultFile: File
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, VAULT_FILE_NAME))

    private val lock = Any()
    private val _modelsFlow = MutableStateFlow<List<OwnerModelDefinition>>(emptyList())
    val modelsFlow: StateFlow<List<OwnerModelDefinition>> = _modelsFlow.asStateFlow()

    init {
        loadAndEnsureSeeded()
    }

    fun getAllModels(): List<OwnerModelDefinition> = _modelsFlow.value

    fun getCustomModels(): List<OwnerModelDefinition> = _modelsFlow.value.filterNot { it.isBuiltIn }

    fun findModel(engineId: String?): OwnerModelDefinition? {
        if (engineId.isNullOrBlank()) return null
        val normalized = FrontierEngineCatalog.normalizeEngineId(engineId)
        return _modelsFlow.value.find {
            it.id == engineId || it.id == normalized || it.canonicalModelId == engineId
        }
    }

    fun isCustomOwnerModelId(engineId: String?): Boolean {
        if (engineId.isNullOrBlank()) return false
        return _modelsFlow.value.any { !it.isBuiltIn && it.id == engineId }
    }

    fun loadAndEnsureSeeded(): List<OwnerModelDefinition> = synchronized(lock) {
        val seeds = defaultBuiltInOwnerModels()
        val existingOnDisk = if (vaultFile.exists()) {
            runCatching { parseVaultJson(vaultFile.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val merged = mergeModelsPreservingUserEntries(seeds = seeds, importedOrExisting = existingOnDisk)
        if (!vaultFile.exists() || existingOnDisk.size != merged.size || existingOnDisk.none { it.id == FrontierEngineId.FABLE_5_2 }) {
            writeAtomicLocked(merged)
        }
        _modelsFlow.value = merged
        merged
    }

    fun createCustomModel(
        displayName: String,
        systemDirective: String,
        preferredProviderOrder: List<String> = OwnerModelDefinition.DEFAULT_PROVIDER_ORDER,
        defaultThinkingMode: String = "CRITICAL",
        isPinned: Boolean = true
    ): Result<OwnerModelDefinition> = runCatching {
        val cleanName = displayName.trim().take(64)
        require(cleanName.isNotEmpty()) { "Model name cannot be blank." }
        val cleanDirective = systemDirective.trim().take(4_000)
        require(cleanDirective.isNotEmpty()) { "System directive cannot be blank." }

        val slug = cleanName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "custom" }
        val uniqueId = "owner-custom-$slug-${UUID.randomUUID().toString().take(6)}"
        val providers = preferredProviderOrder
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()
            .ifEmpty { OwnerModelDefinition.DEFAULT_PROVIDER_ORDER }

        val entry = OwnerModelDefinition(
            id = uniqueId,
            displayName = cleanName,
            developer = OwnerModelDefinition.OWNER_DEVELOPER_LABEL,
            canonicalModelId = uniqueId,
            scoreBadge = OwnerModelDefinition.CUSTOM_BADGE,
            subLabel = "Owner Custom Formula • ${providers.take(3).joinToString(" -> ")}",
            systemDirective = cleanDirective,
            preferredProviderOrder = providers,
            defaultThinkingMode = defaultThinkingMode.trim().uppercase(Locale.US).ifEmpty { "CRITICAL" },
            createdAt = System.currentTimeMillis(),
            isPinned = isPinned,
            isBuiltIn = false,
            rank = 100 + getCustomModels().size
        )

        synchronized(lock) {
            val current = _modelsFlow.value.ifEmpty { defaultBuiltInOwnerModels() }
            val updated = (current + entry).distinctBy { it.id }
            writeAtomicLocked(updated)
            _modelsFlow.value = updated
        }
        entry
    }

    fun deleteCustomModel(modelId: String): Boolean = synchronized(lock) {
        val current = _modelsFlow.value
        val target = current.find { it.id == modelId } ?: return@synchronized false
        if (target.isBuiltIn || FrontierEngineCatalog.allTopFormulaAndFusionEngines.any { it.id == target.id }) {
            return@synchronized false
        }
        val updated = current.filterNot { it.id == modelId }
        writeAtomicLocked(updated)
        _modelsFlow.value = updated
        true
    }

    fun exportToJsonString(): String = synchronized(lock) {
        val current = _modelsFlow.value.ifEmpty { loadAndEnsureSeeded() }
        serializeVaultJson(current)
    }

    fun exportToUri(contentResolver: ContentResolver, uri: Uri): Result<Int> = runCatching {
        val models = synchronized(lock) { _modelsFlow.value.ifEmpty { loadAndEnsureSeeded() } }
        val payload = serializeVaultJson(models)
        val out = contentResolver.openOutputStream(uri, "wt")
            ?: contentResolver.openOutputStream(uri)
            ?: error("Unable to open destination file for Owner Model backup.")
        out.use { stream ->
            stream.write(payload.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
        models.size
    }

    fun importFromUri(contentResolver: ContentResolver, uri: Uri): Result<OwnerVaultImportResult> = runCatching {
        val raw = contentResolver.openInputStream(uri)?.use { stream ->
            val bytes = stream.readBytes()
            require(bytes.size <= MAX_BACKUP_FILE_BYTES) { "Backup file exceeds 2 MB limit." }
            bytes.toString(Charsets.UTF_8)
        } ?: error("Unable to open selected backup file.")
        importFromJson(raw).getOrThrow()
    }

    fun importFromJson(rawJson: String): Result<OwnerVaultImportResult> = runCatching {
        require(rawJson.isNotBlank()) { "Backup JSON is empty." }
        val parsed = parseVaultJson(rawJson, strict = true)
        require(parsed.isNotEmpty()) { "Backup JSON does not contain any valid Owner models." }

        synchronized(lock) {
            val current = _modelsFlow.value.ifEmpty { defaultBuiltInOwnerModels() }
            val currentById = current.associateBy { it.id }
            var restored = 0
            var updated = 0
            var skipped = 0

            val incomingValid = parsed.filter { candidate ->
                candidate.id.isNotBlank() && candidate.displayName.isNotBlank()
            }
            val resultMap = currentById.toMutableMap()
            for (candidate in incomingValid) {
                val existing = resultMap[candidate.id]
                if (existing == null) {
                    resultMap[candidate.id] = candidate
                    restored += 1
                } else if (existing.isBuiltIn) {
                    // Never overwrite built-in architecture specs, preserve user pin state
                    resultMap[candidate.id] = existing.copy(isPinned = candidate.isPinned)
                    skipped += 1
                } else {
                    resultMap[candidate.id] = candidate.copy(isBuiltIn = false)
                    updated += 1
                }
            }

            // Always guarantee all 6 built-in Owner models exist cleanly
            val finalMerged = mergeModelsPreservingUserEntries(
                seeds = defaultBuiltInOwnerModels(),
                importedOrExisting = resultMap.values.toList()
            )
            writeAtomicLocked(finalMerged)
            _modelsFlow.value = finalMerged

            OwnerVaultImportResult(
                totalInBackup = parsed.size,
                restoredCount = restored,
                updatedCount = updated,
                skippedCount = skipped,
                totalActiveCount = finalMerged.size
            )
        }
    }

    private fun mergeModelsPreservingUserEntries(
        seeds: List<OwnerModelDefinition>,
        importedOrExisting: List<OwnerModelDefinition>
    ): List<OwnerModelDefinition> {
        val byId = LinkedHashMap<String, OwnerModelDefinition>()
        val existingById = importedOrExisting.associateBy { it.id }
        // Built-in Owner models always occupy deterministic top slots
        seeds.forEach { seed ->
            val saved = existingById[seed.id]
            byId[seed.id] = if (saved != null) {
                seed.copy(
                    createdAt = saved.createdAt.takeIf { it > 0L } ?: seed.createdAt,
                    isPinned = saved.isPinned
                )
            } else {
                seed
            }
        }
        // Preserve ALL user-created custom models in creation order
        importedOrExisting
            .filter { entry -> entry.id !in byId && !entry.isBuiltIn }
            .forEachIndexed { idx, custom ->
                byId[custom.id] = custom.copy(
                    isBuiltIn = false,
                    rank = 100 + idx
                )
            }
        return byId.values.toList()
    }

    private fun writeAtomicLocked(models: List<OwnerModelDefinition>) {
        vaultFile.parentFile?.mkdirs()
        val tmpFile = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
        val content = serializeVaultJson(models).toByteArray(Charsets.UTF_8)
        FileOutputStream(tmpFile).use { fos ->
            fos.write(content)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (vaultFile.exists()) {
            if (!tmpFile.renameTo(vaultFile)) {
                vaultFile.writeBytes(content)
                tmpFile.delete()
            }
        } else {
            if (!tmpFile.renameTo(vaultFile)) {
                vaultFile.writeBytes(content)
                tmpFile.delete()
            }
        }
    }

    private fun serializeVaultJson(models: List<OwnerModelDefinition>): String {
        val arr = JSONArray()
        models.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("displayName", m.displayName)
                    put("developer", m.developer)
                    put("canonicalModelId", m.canonicalModelId)
                    put("scoreBadge", m.scoreBadge)
                    put("subLabel", m.subLabel)
                    put("systemDirective", m.systemDirective)
                    put("preferredProviderOrder", JSONArray(m.preferredProviderOrder))
                    put("defaultThinkingMode", m.defaultThinkingMode)
                    put("createdAt", m.createdAt)
                    put("isPinned", m.isPinned)
                    put("isBuiltIn", m.isBuiltIn)
                    put("rank", m.rank)
                }
            )
        }
        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("app", "SuperMixedMultiModel")
            put("exportedAt", System.currentTimeMillis())
            put("models", arr)
        }.toString(2)
    }

    private fun parseVaultJson(raw: String, strict: Boolean = false): List<OwnerModelDefinition> {
        val root = JSONObject(raw)
        if (strict) {
            require(root.has("models")) { "Invalid Owner Model backup: missing 'models' array." }
        }
        val arr = root.optJSONArray("models") ?: return emptyList()
        val list = mutableListOf<OwnerModelDefinition>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val name = obj.optString("displayName").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val providersArr = obj.optJSONArray("preferredProviderOrder")
            val providers = buildList {
                if (providersArr != null) {
                    for (j in 0 until providersArr.length()) {
                        val p = providersArr.optString(j).trim()
                        if (p.isNotEmpty()) add(p)
                    }
                }
            }.ifEmpty { OwnerModelDefinition.DEFAULT_PROVIDER_ORDER }

            list.add(
                OwnerModelDefinition(
                    id = id,
                    displayName = name.take(64),
                    developer = obj.optString("developer", OwnerModelDefinition.OWNER_DEVELOPER_LABEL)
                        .ifBlank { OwnerModelDefinition.OWNER_DEVELOPER_LABEL },
                    canonicalModelId = obj.optString("canonicalModelId", id).ifBlank { id },
                    scoreBadge = obj.optString("scoreBadge", OwnerModelDefinition.CUSTOM_BADGE)
                        .ifBlank { OwnerModelDefinition.CUSTOM_BADGE },
                    subLabel = obj.optString("subLabel", ""),
                    systemDirective = obj.optString("systemDirective", "")
                        .ifBlank { "Execute tasks accurately using Owner custom directives." }
                        .take(4_000),
                    preferredProviderOrder = providers,
                    defaultThinkingMode = obj.optString("defaultThinkingMode", "CRITICAL").ifBlank { "CRITICAL" },
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                    isPinned = obj.optBoolean("isPinned", true),
                    isBuiltIn = obj.optBoolean("isBuiltIn", FrontierEngineCatalog.isCompoundEngineId(id)),
                    rank = obj.optInt("rank", 100 + i)
                )
            )
        }
        return list
    }

    companion object {
        const val VAULT_FILE_NAME = "owner_models_vault.json"
        const val SCHEMA_VERSION = 1
        private const val MAX_BACKUP_FILE_BYTES = 2 * 1024 * 1024

        fun suggestedBackupFileName(nowMs: Long = System.currentTimeMillis()): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            return "SuperMixed_OwnerModels_Backup_${fmt.format(Date(nowMs))}.json"
        }

        fun defaultBuiltInOwnerModels(): List<OwnerModelDefinition> =
            FrontierEngineCatalog.allTopFormulaAndFusionEngines.map { desc ->
                val profile = FormulaFusionRegistry.getProfile(desc.id)
                OwnerModelDefinition(
                    id = desc.id,
                    displayName = desc.displayName,
                    developer = desc.developer,
                    canonicalModelId = desc.canonicalModelId,
                    scoreBadge = desc.scoreBadge,
                    subLabel = desc.subLabel,
                    systemDirective = profile.roleSummary + ": " + desc.modules.joinToString(" | ") { it.description },
                    preferredProviderOrder = OwnerModelDefinition.DEFAULT_PROVIDER_ORDER,
                    defaultThinkingMode = if (desc.id == FrontierEngineId.SUPER_MIXED) "SUPER_EXTREME" else "CRITICAL",
                    createdAt = 1_700_000_000_000L + desc.rank,
                    isPinned = true,
                    isBuiltIn = true,
                    rank = desc.rank
                )
            }
    }
}
