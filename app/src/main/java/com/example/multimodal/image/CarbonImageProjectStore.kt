package com.example.multimodal.image

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Atomic JSON sidecar persistence for Carbon Image Projects, version chains,
 * and reusable Character/Subject Continuity Sheets (keeping SuperMixedDatabase version = 7).
 */
class CarbonImageProjectStore(context: Context) {

    private val rootDir = File(context.applicationContext.filesDir, "carbon_image_projects").apply { mkdirs() }
    private val storeFile = File(rootDir, "store.json")
    private val tmpFile = File(rootDir, "store.json.tmp")
    private val lock = Any()

    private val _projects = MutableStateFlow<List<CarbonImageProject>>(emptyList())
    val projects: StateFlow<List<CarbonImageProject>> = _projects.asStateFlow()

    private val _subjects = MutableStateFlow<List<CarbonSubjectSheet>>(emptyList())
    val subjects: StateFlow<List<CarbonSubjectSheet>> = _subjects.asStateFlow()

    init {
        loadFromDisk()
    }

    fun assetsDir(): File = File(rootDir, "assets").apply { mkdirs() }

    fun createOrAppendVersion(
        projectId: String? = null,
        title: String,
        aspectRatio: String,
        version: CarbonImageVersion
    ): CarbonImageProject = synchronized(lock) {
        val current = _projects.value.toMutableList()
        val existingIdx = if (!projectId.isNullOrBlank()) {
            current.indexOfFirst { it.projectId == projectId }
        } else {
            -1
        }
        val updatedProject = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            val numbered = version.copy(label = "v${prev.versions.size + 1}")
            prev.copy(
                totalSpentUsd = prev.totalSpentUsd + numbered.estimatedCostUsd,
                versions = prev.versions + numbered,
                updatedAtMs = System.currentTimeMillis()
            ).also { current.removeAt(existingIdx) }
        } else {
            val numbered = version.copy(label = "v1")
            CarbonImageProject(
                projectId = projectId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                title = title.take(64).ifBlank { "Untitled Image Project" },
                aspectRatio = aspectRatio,
                totalSpentUsd = numbered.estimatedCostUsd,
                versions = listOf(numbered),
                updatedAtMs = System.currentTimeMillis()
            )
        }
        current.add(0, updatedProject)
        val trimmed = current.take(50)
        _projects.value = trimmed
        persistLocked()
        updatedProject
    }

    fun attachQaToVersion(
        projectId: String,
        versionId: String,
        qaScore: Int,
        qaSummary: String
    ) = synchronized(lock) {
        val updated = _projects.value.map { proj ->
            if (proj.projectId != projectId) proj
            else proj.copy(
                versions = proj.versions.map { v ->
                    if (v.versionId == versionId) v.copy(qaScore = qaScore, qaSummary = qaSummary) else v
                }
            )
        }
        _projects.value = updated
        persistLocked()
    }

    fun saveSubjectSheet(sheet: CarbonSubjectSheet) = synchronized(lock) {
        val next = listOf(sheet) + _subjects.value.filterNot { it.subjectId == sheet.subjectId }
        _subjects.value = next.take(30)
        persistLocked()
    }

    fun deleteProject(projectId: String) = synchronized(lock) {
        _projects.value = _projects.value.filterNot { it.projectId == projectId }
        persistLocked()
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            if (!storeFile.exists()) return
            runCatching {
                val root = JSONObject(storeFile.readText())
                val pArr = root.optJSONArray("projects") ?: JSONArray()
                val sArr = root.optJSONArray("subjects") ?: JSONArray()
                _projects.value = buildList {
                    for (i in 0 until pArr.length()) {
                        pArr.optJSONObject(i)?.let { add(CarbonImageProject.fromJson(it)) }
                    }
                }.sortedByDescending { it.updatedAtMs }
                _subjects.value = buildList {
                    for (i in 0 until sArr.length()) {
                        sArr.optJSONObject(i)?.let { add(CarbonSubjectSheet.fromJson(it)) }
                    }
                }
            }
        }
    }

    private fun persistLocked() {
        runCatching {
            val root = JSONObject().apply {
                put("projects", JSONArray().apply { _projects.value.forEach { put(it.toJson()) } })
                put("subjects", JSONArray().apply { _subjects.value.forEach { put(it.toJson()) } })
            }
            tmpFile.writeText(root.toString())
            if (!tmpFile.renameTo(storeFile)) {
                storeFile.writeText(root.toString())
                tmpFile.delete()
            }
        }
    }
}
