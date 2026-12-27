package com.dristi.app.platform.tools

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.DocumentRepository
import com.dristi.app.domain.content.DubbingClient
import com.dristi.app.domain.tools.SpecialAccess
import com.dristi.app.domain.tools.Tool
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.tools.schema.JsonSchema
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Online tool that dubs an audio or video file using Sarvam Content Studio.
 * Permission: [ToolPermissions.CONTENT_DUB] (`SERVICES`, default OFF).
 * NOT added to `OfflineToolAllowlist`.
 */
class DubMediaTool(
    private val dubbingClient: DubbingClient,
    private val documentRepository: DocumentRepository,
    private val apiKeyProvider: suspend () -> String,
    private val outputDirProvider: () -> File? = { null },
) : Tool {
    override val name: String = "dub_media"
    override val description: String =
        "Dub an audio or video document into another Indian language using Sarvam Content Studio. " +
            "Provide either document_id (from Documents) or file_path, plus target_language."
    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "document_id" to JsonSchema.stringProp("ID of a stored media document in Documents"),
            "file_path" to JsonSchema.stringProp("Optional local file path of audio/video media"),
            "target_language" to JsonSchema.stringProp("Target BCP-47 language code, e.g. hi-IN, ta-IN, te-IN"),
            "source_language" to JsonSchema.stringProp("Optional source BCP-47 language code (default en-IN)"),
        ),
        required = listOf("target_language"),
    )
    override val permissionId: String = ToolPermissions.CONTENT_DUB
    override val permission: String? = null
    override val specialAccess: SpecialAccess = SpecialAccess.NONE
    override val stateChanging: Boolean = true

    override suspend fun execute(args: JsonObject): ToolResult {
        val targetLang = args["target_language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (targetLang.isEmpty()) {
            return ToolResult.Failure(AppError.BadRequest("target_language is required"))
        }
        val sourceLang = args["source_language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "en-IN" }
        val docId = args["document_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawPath = args["file_path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        val resolvedFile: File
        val resolvedMime: String
        if (docId.isNotEmpty()) {
            val doc = documentRepository.getById(docId)
                ?: return ToolResult.Failure(AppError.NotFound("Document '$docId' not found"))
            val path = doc.localPath?.takeIf { it.isNotBlank() }
                ?: return ToolResult.Failure(AppError.NotFound("Document '$docId' has no local file"))
            resolvedFile = File(path)
            resolvedMime = doc.mimeType
        } else if (rawPath.isNotEmpty()) {
            resolvedFile = File(rawPath)
            resolvedMime = guessMimeType(resolvedFile.name)
        } else {
            return ToolResult.Failure(AppError.BadRequest("Provide either document_id or file_path"))
        }

        if (!resolvedFile.exists() || !resolvedFile.isFile || resolvedFile.length() <= 0L) {
            return ToolResult.Failure(AppError.NotFound("Media file not found or empty"))
        }

        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return ToolResult.Failure(AppError.MissingKey)

        val bytes = runCatching { resolvedFile.readBytes() }.getOrElse {
            return ToolResult.Failure(AppError.BadRequest("Unable to read media file"))
        }

        val destFile = outputDirProvider()?.let { dir ->
            val base = resolvedFile.nameWithoutExtension
            val ext = resolvedFile.extension.ifBlank { "mp4" }
            File(dir, "${base}_dub_${targetLang.replace("-", "_")}.$ext")
        }

        return when (
            val result = dubbingClient.dubMedia(
                apiKey = apiKey,
                fileName = resolvedFile.name,
                bytes = bytes,
                mimeType = resolvedMime,
                sourceLanguageCode = sourceLang,
                targetLanguageCode = targetLang,
                destinationFile = destFile,
            )
        ) {
            is AppResult.Success -> {
                val info = result.value
                val savedNote = info.savedFilePath?.let { " Saved to: $it." } ?: ""
                ToolResult.Success(
                    "Dubbed media ready (job ${info.jobId}, target ${info.targetLanguage}).$savedNote Download URL: ${info.downloadUrl}",
                )
            }
            is AppResult.Failure -> ToolResult.Failure(result.error)
        }
    }

    private fun guessMimeType(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".m4a") -> "audio/mp4"
            lower.endsWith(".ogg") -> "audio/ogg"
            else -> "application/octet-stream"
        }
    }
}
