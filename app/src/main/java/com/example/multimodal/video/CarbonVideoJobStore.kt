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
    private val _jobsFlow = MutableStateFlow(loadInitial())
    val jobsFlow: StateFlow<List<CarbonVideoJob>> = _jobsFlow.asStateFlow()

    fun getAll(): List<CarbonVideoJob> = _jobsFlow.value

    fun findByAnyId(id: String): CarbonVideoJob? =
        _jobsFlow.value.firstOrNull { it.jobId == id || it.localJobId == id }

    fun upsert(job: CarbonVideoJob) {
        synchronized(lock) {
            val current = _jobsFlow.value.toMutableList()
            val idx = current.indexOfFirst { it.jobId == job.jobId || it.localJobId == job.localJobId }
            val merged = if (idx >= 0) {
                val existing = current[idx]
                job.copy(
                    prompt = job.prompt.ifBlank { existing.prompt },
                    blueprint = job.blueprint ?: existing.blueprint,
                    localFilePath = job.localFilePath ?: existing.localFilePath,
                    qaReport = job.qaReport ?: existing.qaReport
                )
            } else {
                job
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
    }

    fun deleteByAnyId(id: String) {
        synchronized(lock) {
            val filtered = _jobsFlow.value.filterNot { it.jobId == id || it.localJobId == id }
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
}
