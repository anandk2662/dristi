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
 * Ktor client for Sarvam-Translate (`sarvam-translate:v1` at `POST https://api.sarvam.ai/translate`).
 *
 * Verified contract:
 * - Supports 23 languages, max 2,000 characters per request.
 * - `mode` is ALWAYS `"formal"`.
 * - Does NOT support `source_language_code = "auto"` (defaults explicit `"en-IN"` when auto is passed).
 */
class SarvamTranslateClient(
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
        if (target.isEmpty()) return AppResult.Failure(AppError.BadRequest("Target language is required"))

        // sarvam-translate:v1 rejects source_language_code = "auto".
        val explicitSource = sourceLanguageCode.trim().takeUnless { it.isEmpty() || it.equals("auto", ignoreCase = true) }
            ?: "en-IN"

        val chunks = TranslateLanguageCatalog.chunkText(trimmedText, MAX_CHARS_PER_REQUEST)
        val translatedParts = mutableListOf<String>()
        var lastRequestId: String? = null

        for (chunk in chunks) {
            val payload = buildJsonObject {
                put("input", chunk)
                put("source_language_code", explicitSource)
                put("target_language_code", target)
                put("model", MODEL_SARVAM_TRANSLATE_V1)
                put("mode", TranslateMode.FORMAL.wireValue)
            }

            try {
                val response = httpClient.post("$baseUrl/translate") {
                    header(AUTH_HEADER, key)
                    contentType(ContentType.Application.Json)
                    setBody(payload.toString())
                }
                val body = response.bodyAsText()
                when (response.status) {
                    HttpStatusCode.OK -> {
                        val obj = json.parseToJsonElement(body).jsonObject
                        val translated = obj["translated_text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (translated.isBlank()) {
                            return AppResult.Failure(AppError.MalformedResponse("Missing translated_text in response"))
                        }
                        translatedParts += translated
                        lastRequestId = obj["request_id"]?.jsonPrimitive?.contentOrNull
                    }
                    HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden -> return AppResult.Failure(AppError.InvalidKey)
                    HttpStatusCode.PaymentRequired -> return AppResult.Failure(AppError.InsufficientCredits)
                    HttpStatusCode.TooManyRequests -> return AppResult.Failure(AppError.RateLimited(null))
                    HttpStatusCode.BadRequest -> return AppResult.Failure(AppError.BadRequest(body.take(180).ifBlank { null }))
                    HttpStatusCode.RequestTimeout, HttpStatusCode.GatewayTimeout -> return AppResult.Failure(AppError.Timeout)
                    else -> return AppResult.Failure(AppError.ServerError(response.status.value, body.take(180).ifBlank { null }))
                }
            } catch (e: Exception) {
                return AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Translation failed"))
            }
        }

        return AppResult.Success(
            TranslationResult(
                translatedText = translatedParts.joinToString(" "),
                sourceLanguageCode = explicitSource,
                targetLanguageCode = target,
                modelUsed = MODEL_SARVAM_TRANSLATE_V1,
                requestId = lastRequestId,
            ),
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val AUTH_HEADER = "api-subscription-key"
        const val MODEL_SARVAM_TRANSLATE_V1 = "sarvam-translate:v1"
        const val MAX_CHARS_PER_REQUEST = 2_000

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                requestTimeoutMillis = 25_000L
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 25_000L
            }
        }
    }
}

/**
 * Picks Mayura (`mayura:v1`) when the target language is supported and style/auto/roman is helpful,
 * otherwise routes to `sarvam-translate:v1` (23 languages, formal).
 */
class SmartTranslationProvider(
    private val mayuraClient: MayuraClient,
    private val sarvamTranslateClient: SarvamTranslateClient,
) : TranslationProvider {
    override suspend fun translate(
        apiKey: String,
        text: String,
        targetLanguageCode: String,
        sourceLanguageCode: String,
        mode: TranslateMode,
        roman: Boolean,
    ): AppResult<TranslationResult> {
        val useMayura = targetLanguageCode.trim() in TranslateLanguageCatalog.MAYURA_CODES
        return if (useMayura) {
            mayuraClient.translate(apiKey, text, targetLanguageCode, sourceLanguageCode, mode, roman)
        } else {
            sarvamTranslateClient.translate(apiKey, text, targetLanguageCode, sourceLanguageCode, TranslateMode.FORMAL, false)
        }
    }
}
