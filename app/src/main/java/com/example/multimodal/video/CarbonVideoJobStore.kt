package com.example.multimodal.video

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Atomic JSON sidecar store for Carbon Fusion Video Intelligence state (`filesDir/carbon_video_jobs.json`).
 * Preserves Room `SuperMixedDatabase` (`version = 7`) 100% untouched with zero destructive migration risk
 * while surviving process death for blueprints, draft_id promotion tokens, interaction_id edits,
 * cost estimates, block_reasons, and QA audit reports.
 */
class CarbonVideoJobStore(context: Context) {
    private val storeFile = File(context.applicationContext.filesDir, "carbon_video_jobs.json")
    private val lock = Any()
    private val cancelledIds = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    private val _jobsFlow = MutableStateFlow(loadInitial().also { loaded ->
        loaded.filter { it.status == CarbonJobStatus.CANCELLED }.forEach { job ->
            cancelledIds.add(job.jobId)
            if (job.localJobId.isNotBlank()) cancelledIds.add(job.localJobId)
        }
    })
    val jobsFlow: StateFlow<List<CarbonVideoJob>> = _jobsFlow.asStateFlow()

    fun getAll(): List<CarbonVideoJob> = _jobsFlow.value

    fun findByAnyId(id: String): CarbonVideoJob? =
        _jobsFlow.value.firstOrNull { it.jobId == id || it.localJobId == id }

    fun isCancelled(id: String): Boolean {
        if (id.isBlank()) return false
        if (id in cancelledIds) return true
        return findByAnyId(id)?.status == CarbonJobStatus.CANCELLED
    }

    fun markCancelled(id: String): CarbonVideoJob? {
        synchronized(lock) {
            if (id.isNotBlank()) cancelledIds.add(id)
            val existing = _jobsFlow.value.firstOrNull { it.jobId == id || it.localJobId == id }
                ?: return null
            cancelledIds.add(existing.jobId)
            if (existing.localJobId.isNotBlank()) cancelledIds.add(existing.localJobId)
            val cancelled = existing.copy(
                status = CarbonJobStatus.CANCELLED,
                errorMessage = existing.errorMessage?.takeIf { it.isNotBlank() } ?: "Cancelled by user.",
                updatedAt = nowIsoUtc()
            )
            upsertLocked(cancelled)
            return cancelled
        }
    }

    fun upsert(job: CarbonVideoJob) {
        synchronized(lock) {
            upsertLocked(job)
        }
    }

    private fun upsertLocked(job: CarbonVideoJob) {
        val current = _jobsFlow.value.toMutableList()
        val idx = current.indexOfFirst { it.jobId == job.jobId || it.localJobId == job.localJobId }
        val existing = if (idx >= 0) current[idx] else null
        val alreadyCancelled = existing?.status == CarbonJobStatus.CANCELLED ||
            job.jobId in cancelledIds ||
            (job.localJobId.isNotBlank() && job.localJobId in cancelledIds)

        val effectiveStatus = if (alreadyCancelled) CarbonJobStatus.CANCELLED else job.status
        if (effectiveStatus == CarbonJobStatus.CANCELLED) {
            cancelledIds.add(job.jobId)
            if (job.localJobId.isNotBlank()) cancelledIds.add(job.localJobId)
            if (existing != null) {
                cancelledIds.add(existing.jobId)
                if (existing.localJobId.isNotBlank()) cancelledIds.add(existing.localJobId)
            }
        }

        val merged = if (existing != null) {
            job.copy(
                status = effectiveStatus,
                prompt = job.prompt.ifBlank { existing.prompt },
                blueprint = job.blueprint ?: existing.blueprint,
                localFilePath = job.localFilePath ?: existing.localFilePath,
                qaReport = job.qaReport ?: existing.qaReport
            )
        } else {
            job.copy(status = effectiveStatus)
        }
        if (idx >= 0) {
            current[idx] = merged
        } else {
            current.add(0, merged)
        }
        val capped = current.take(40)
        persistLocked(capped)
        _jobsFlow.value = capped
    }

    fun deleteByAnyId(id: String) {
        synchronized(lock) {
            val filtered = _jobsFlow.value.filterNot { it.jobId == id || it.localJobId == id }
            cancelledIds.remove(id)
            persistLocked(filtered)
            _jobsFlow.value = filtered
        }
    }

    private fun loadInitial(): List<CarbonVideoJob> {
        synchronized(lock) {
            if (!storeFile.exists()) return emptyList()
            return runCatching {
                val text = storeFile.readText(Charsets.UTF_8)
                val arr = JSONArray(text)
                buildList {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(CarbonVideoJob.fromJson(it)) }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    private fun persistLocked(jobs: List<CarbonVideoJob>) {
        runCatching {
            val parent = storeFile.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val arr = JSONArray()
            jobs.forEach { arr.put(it.toJson()) }
            val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(storeFile)) {
                storeFile.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun nowIsoUtc(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date())
}
