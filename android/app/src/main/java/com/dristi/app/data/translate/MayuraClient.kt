package com.dristi.app.data.translate

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.domain.translate.TranslateLanguageCatalog
import com.dristi.app.domain.translate.TranslateMode
import com.dristi.app.domain.translate.TranslationProvider
import com.dristi.app.domain.translate.TranslationResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Ktor client for Sarvam Mayura (`mayura:v1` at `POST https://api.sarvam.ai/translate`).
 *
 * Verified contract:
 * - Auth header: `api-subscription-key`
 * - Max 1,000 characters per request (longer inputs are automatically chunked).
 * - Supports 11 languages, `source_language_code = "auto"`, 4 modes, and `output_script = "roman"`.
 */
class MayuraClient(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
) : TranslationProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun translate(
        apiKey: String,
        text: String,
        targetLanguageCode: String,
        sourceLanguageCode: String,
        mode: TranslateMode,
        roman: Boolean,
    ): AppResult<TranslationResult> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val trimmedText = text.trim()
        if (trimmedText.isEmpty()) return AppResult.Failure(AppError.BadRequest("Text to translate is empty"))
        val target = targetLanguageCode.trim()
        if (target !in TranslateLanguageCatalog.MAYURA_CODES) {
            return AppResult.Failure(AppError.BadRequest("Mayura does not support target language '$target'"))
        }

        val chunks = TranslateLanguageCatalog.chunkText(trimmedText, MAX_CHARS_PER_REQUEST)
        val translatedParts = mutableListOf<String>()
        var detectedSource: String? = null
        var lastRequestId: String? = null

        for (chunk in chunks) {
            val payload = buildJsonObject {
                put("input", chunk)
                put("source_language_code", sourceLanguageCode.trim().ifEmpty { "auto" })
                put("target_language_code", target)
                put("model", MODEL_MAYURA_V1)
                put("mode", mode.wireValue)
                if (roman) {
                    put("output_script", "roman")
                }
            }

            val result = executeTranslate(key, payload.toString())
            when (result) {
                is AppResult.Success -> {
                    translatedParts += result.value.translatedText
                    if (detectedSource == null) detectedSource = result.value.sourceLanguageCode
                    lastRequestId = result.value.requestId
                }
                is AppResult.Failure -> return result
            }
        }

        return AppResult.Success(
            TranslationResult(
                translatedText = translatedParts.joinToString(" "),
                sourceLanguageCode = detectedSource,
                targetLanguageCode = target,
                modelUsed = MODEL_MAYURA_V1,
                requestId = lastRequestId,
            ),
        )
    }

    private suspend fun executeTranslate(apiKey: String, bodyJson: String): AppResult<TranslationResult> {
        return try {
            val response = httpClient.post("$baseUrl/translate") {
                header(AUTH_HEADER, apiKey)
                contentType(ContentType.Application.Json)
                setBody(bodyJson)
            }
            val body = response.bodyAsText()
            when (response.status) {
                HttpStatusCode.OK -> {
                    val obj = json.parseToJsonElement(body).jsonObject
                    val translated = obj["translated_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (translated.isBlank()) {
                        AppResult.Failure(AppError.MalformedResponse("Missing translated_text in response"))
                    } else {
                        AppResult.Success(
                            TranslationResult(
                                translatedText = translated,
                                sourceLanguageCode = obj["source_language_code"]?.jsonPrimitive?.contentOrNull,
                                targetLanguageCode = "",
                                modelUsed = MODEL_MAYURA_V1,
                                requestId = obj["request_id"]?.jsonPrimitive?.contentOrNull,
                            ),
                        )
                    }
                }
                HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden -> AppResult.Failure(AppError.InvalidKey)
                HttpStatusCode.PaymentRequired -> AppResult.Failure(AppError.InsufficientCredits)
                HttpStatusCode.TooManyRequests -> AppResult.Failure(AppError.RateLimited(null))
                HttpStatusCode.BadRequest -> AppResult.Failure(AppError.BadRequest(body.take(180).ifBlank { null }))
                HttpStatusCode.RequestTimeout, HttpStatusCode.GatewayTimeout -> AppResult.Failure(AppError.Timeout)
                else -> AppResult.Failure(AppError.ServerError(response.status.value, body.take(180).ifBlank { null }))
            }
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Translation failed"))
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val AUTH_HEADER = "api-subscription-key"
        const val MODEL_MAYURA_V1 = "mayura:v1"
        const val MAX_CHARS_PER_REQUEST = 1_000

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000L
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 20_000L
            }
        }
    }
}
