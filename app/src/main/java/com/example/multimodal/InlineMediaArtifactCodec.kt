package com.example.multimodal

import com.example.data.models.GeneratedArtifactFile
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class InlineMediaKind(val wireType: String) {
    IMAGE("inline_image"),
    VIDEO("inline_video");

    companion object {
        fun fromWireType(value: String): InlineMediaKind? = when (value.lowercase()) {
            "inline_image" -> IMAGE
            "inline_video" -> VIDEO
            else -> null
        }
    }
}

data class InlineMediaArtifact(
    val id: String = UUID.randomUUID().toString(),
    val kind: InlineMediaKind,
    val filePath: String,
    val mimeType: String,
    val prompt: String,
    val modelBadge: String,
    val aspectRatio: String = "1:1",
    val width: Int = 0,
    val height: Int = 0,
    val durationSec: Int = 0,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

object InlineMediaArtifactCodec {

    fun encodeCombinedJson(
        codeFiles: List<GeneratedArtifactFile> = emptyList(),
        mediaArtifacts: List<InlineMediaArtifact> = emptyList()
    ): String? {
        if (codeFiles.isEmpty() && mediaArtifacts.isEmpty()) return null
        val arr = JSONArray()
        codeFiles.forEach { f ->
            arr.put(
                JSONObject()
                    .put("path", f.path)
                    .put("language", f.language)
                    .put("content", f.content)
            )
        }
        mediaArtifacts.forEach { m ->
            arr.put(
                JSONObject()
                    .put("type", m.kind.wireType)
                    .put("id", m.id)
                    .put("filePath", m.filePath)
                    .put("mimeType", m.mimeType)
                    .put("prompt", m.prompt)
                    .put("modelBadge", m.modelBadge)
                    .put("aspectRatio", m.aspectRatio)
                    .put("width", m.width)
                    .put("height", m.height)
                    .put("durationSec", m.durationSec)
                    .put("createdAtEpochMs", m.createdAtEpochMs)
            )
        }
        return arr.toString()
    }

    fun decodeMediaArtifacts(json: String?): List<InlineMediaArtifact> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val kind = InlineMediaKind.fromWireType(obj.optString("type")) ?: continue
                    val path = obj.optString("filePath").trim()
                    if (path.isBlank()) continue
                    add(
                        InlineMediaArtifact(
                            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            kind = kind,
                            filePath = path,
                            mimeType = obj.optString("mimeType").ifBlank {
                                if (kind == InlineMediaKind.IMAGE) "image/png" else "video/mp4"
                            },
                            prompt = obj.optString("prompt"),
                            modelBadge = obj.optString("modelBadge").ifBlank { "SUPER MIXED" },
                            aspectRatio = obj.optString("aspectRatio").ifBlank {
                                if (kind == InlineMediaKind.IMAGE) "1:1" else "16:9"
                            },
                            width = obj.optInt("width", 0),
                            height = obj.optInt("height", 0),
                            durationSec = obj.optInt("durationSec", 0),
                            createdAtEpochMs = obj.optLong("createdAtEpochMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
