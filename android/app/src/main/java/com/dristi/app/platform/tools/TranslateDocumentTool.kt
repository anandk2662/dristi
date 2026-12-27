package com.dristi.app.platform.tools

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.DocumentRepository
import com.dristi.app.domain.tools.SpecialAccess
import com.dristi.app.domain.tools.Tool
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.tools.schema.JsonSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Online-only tool to translate a stored document via Sarvam Document AI Translate.
 * Deliberately NOT listed in `OfflineToolAllowlist`.
 */
class TranslateDocumentTool(
    private val documentRepository: DocumentRepository,
) : Tool {
    override val name = "translate_document"
    override val description = "Translate an uploaded document into another Indian language or English via Document AI."
    override val permissionId = ToolPermissions.TRANSLATE_TEXT
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true

    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "document_id" to JsonSchema.stringProp("ID of the document in Dristi"),
            "target_language" to JsonSchema.stringProp("BCP-47 target language code, e.g. hi-IN, ta-IN, en-IN"),
        ),
        required = listOf("document_id", "target_language"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val docId = args["document_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val targetLang = args["target_language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (docId.isEmpty() || targetLang.isEmpty()) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "document_id and target_language are required"))
        }

        return when (val result = documentRepository.translateDocument(docId, targetLang)) {
            is AppResult.Success -> ToolResult.Success(
                "Translated document '${result.value.title}' to $targetLang. Preview:\n" +
                    result.value.translatedMarkdown.orEmpty().take(600),
            )
            is AppResult.Failure -> ToolResult.Failure(result.error)
        }
    }
}
