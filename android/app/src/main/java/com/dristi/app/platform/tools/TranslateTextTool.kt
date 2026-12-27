package com.dristi.app.platform.tools

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.domain.tools.SpecialAccess
import com.dristi.app.domain.tools.Tool
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.tools.schema.JsonSchema
import com.dristi.app.domain.translate.TranslateMode
import com.dristi.app.domain.translate.TranslationProvider
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Online-only tool to translate text using Sarvam Mayura / Sarvam-Translate.
 * Deliberately NOT listed in `OfflineToolAllowlist`.
 */
class TranslateTextTool(
    private val translationProvider: TranslationProvider,
    private val apiKeyProvider: suspend () -> String,
) : Tool {
    override val name = "translate_text"
    override val description = "Translate text into an Indian language or English (online Sarvam Translate / Mayura)."
    override val permissionId = ToolPermissions.TRANSLATE_TEXT
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = false

    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "text" to JsonSchema.stringProp("Text to translate"),
            "target_language" to JsonSchema.stringProp("BCP-47 target language code, e.g. hi-IN, ta-IN, en-IN, bn-IN"),
            "source_language" to JsonSchema.stringProp("Optional BCP-47 source language code or 'auto'"),
            "mode" to JsonSchema.enumStringProp(
                description = "Translation style (formal, classic-colloquial, modern-colloquial, code-mixed)",
                values = TranslateMode.entries.map { it.wireValue },
            ),
            "roman" to JsonSchema.boolProp("If true, output Roman/Latin transliteration when supported"),
        ),
        required = listOf("text", "target_language"),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val text = args["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val target = args["target_language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val source = args["source_language"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { "auto" }
        val mode = TranslateMode.fromWire(args["mode"]?.jsonPrimitive?.contentOrNull)
        val roman = args["roman"]?.jsonPrimitive?.booleanOrNull ?: false

        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            return ToolResult.Failure(AppError.MissingKey)
        }

        return when (
            val result = translationProvider.translate(
                apiKey = apiKey,
                text = text,
                targetLanguageCode = target,
                sourceLanguageCode = source,
                mode = mode,
                roman = roman,
            )
        ) {
            is AppResult.Success -> ToolResult.Success(result.value.translatedText)
            is AppResult.Failure -> ToolResult.Failure(result.error)
        }
    }
}
