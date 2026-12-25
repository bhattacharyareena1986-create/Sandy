package com.example.multimodal.image

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight atomic JSON sidecar (`filesDir/lumina_candidates.json`) for storing
 * parallel Super-Mix render candidates per job without modifying Room `version = 7`.
 */
object LuminaCandidateStore {
    private const val FILE_NAME = "lumina_candidates.json"
    private const val MAX_JOBS = 40
    private val lock = Any()

    data class StoredJobFusion(
        val summary: String,
        val candidates: List<SuperMixRenderCandidate>
    )

    private fun storeFile(context: Context): File = File(context.filesDir, FILE_NAME)

    fun save(
        context: Context,
        jobId: String,
        summary: String,
        candidates: List<SuperMixRenderCandidate>
    ) {
        if (jobId.isBlank() || candidates.isEmpty()) return
        synchronized(lock) {
            runCatching {
                val root = readRootLocked(context)
                val arr = JSONArray()
                candidates.forEach { c ->
                    arr.put(
                        JSONObject().apply {
                            put("model_id", c.modelId)
                            put("backend_label", c.backendLabel)
                            put("local_file_path", c.localFilePath)
                            put("tier_label", c.tierLabel)
                            put("latency_ms", c.latencyMs)
                            put("quality_score", c.qualityScore)
                            put("width", c.width)
                            put("height", c.height)
                            put("is_winner", c.isWinner)
                        }
                    )
                }
                root.put(
                    jobId,
                    JSONObject().apply {
                        put("summary", summary)
                        put("updated_at_ms", System.currentTimeMillis())
                        put("candidates", arr)
                    }
                )
                pruneOldEntriesLocked(root)
                writeRootAtomicLocked(context, root)
            }
        }
    }

    fun loadAll(context: Context): Map<String, StoredJobFusion> = synchronized(lock) {
        runCatching {
            val root = readRootLocked(context)
            val result = linkedMapOf<String, StoredJobFusion>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val jobId = keys.next()
                val obj = root.optJSONObject(jobId) ?: continue
                val summary = obj.optString("summary", "")
                val arr = obj.optJSONArray("candidates") ?: continue
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        val c = arr.optJSONObject(i) ?: continue
                        val path = c.optString("local_file_path")
                        if (path.isBlank()) continue
                        add(
                            SuperMixRenderCandidate(
                                modelId = c.optString("model_id"),
                                backendLabel = c.optString("backend_label"),
                                localFilePath = path,
                                tierLabel = c.optString("tier_label"),
                                latencyMs = c.optLong("latency_ms", 0L),
                                qualityScore = c.optInt("quality_score", 0),
                                width = c.optInt("width", 0),
                                height = c.optInt("height", 0),
                                isWinner = c.optBoolean("is_winner", false)
                            )
                        )
                    }
                }
                if (list.isNotEmpty()) {
                    result[jobId] = StoredJobFusion(summary = summary, candidates = list)
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun readRootLocked(context: Context): JSONObject {
        val f = storeFile(context)
        if (!f.exists() || f.length() == 0L) return JSONObject()
        return runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
    }

    private fun pruneOldEntriesLocked(root: JSONObject) {
        if (root.length() <= MAX_JOBS) return
        val entries = mutableListOf<Pair<String, Long>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val ts = root.optJSONObject(k)?.optLong("updated_at_ms", 0L) ?: 0L
            entries.add(k to ts)
        }
        entries.sortBy { it.second }
        val toRemove = (entries.size - MAX_JOBS).coerceAtLeast(0)
        for (i in 0 until toRemove) {
            root.remove(entries[i].first)
        }
    }

    private fun writeRootAtomicLocked(context: Context, root: JSONObject) {
        val target = storeFile(context)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(target)) {
            target.writeText(root.toString())
            runCatching { tmp.delete() }
        }
    }
}
