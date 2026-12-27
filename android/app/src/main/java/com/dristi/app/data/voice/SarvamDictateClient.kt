package com.dristi.app.data.voice

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.domain.voice.DictateMode
import com.dristi.app.domain.voice.DictationEngine
import com.dristi.app.domain.voice.DictationResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Ktor/OkHttp client for Sarvam Dictate (`/v2/dictate`, `/v2/dictate/ws`, `/v2/dictate/jobs`).
 *
 * Verified API contract details:
 * - NO trailing slash on `/v2/dictate` (trailing slash returns 307 redirect to `http://`).
 * - `multipart/form-data` only (query params are ignored; unknown/repeated/null fields return 400).
 * - Auth header `api-subscription-key` (never put key in WS query string).
 * - Soft failure: HTTP 200 with `degraded != null` still returns raw `transcript` in `text`.
 */
class SarvamDictateClient(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val okHttpClient: OkHttpClient = SarvamSttClient.defaultOkHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val wsUrl: String = DEFAULT_WS_URL,
) : DictationEngine {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun transcribeClip(
        apiKey: String,
        audioBytes: ByteArray,
        fileName: String,
        mimeType: String,
        languageCode: String,
        mode: DictateMode,
        outputRules: String?,
    ): AppResult<DictationResult> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (audioBytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Audio clip is empty"))
        if (audioBytes.size > MAX_CLIP_BYTES) {
            return AppResult.Failure(AppError.BadRequest("Audio clip exceeds 10 MB limit"))
        }

        val normalizedLang = languageCode.trim().ifEmpty { "auto" }

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/v2/dictate",
                formData = formData {
                    append("model", MODEL_DICTATE_V1)
                    append("language_code", normalizedLang)
                    append("mode", mode.wireValue)
                    if (!outputRules.isNullOrBlank()) {
                        append("output_rules", outputRules.trim())
                    }
                    append(
                        "file",
                        audioBytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "audio/wav" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
            }
            handleDictateResponse(response)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Dictate upload failed"))
        }
    }

    /**
     * Submits a long-form audio dictation job (`POST /v2/dictate/jobs`).
     */
    suspend fun submitLongJob(
        apiKey: String,
        audioBytes: ByteArray,
        fileName: String,
        mimeType: String = "audio/wav",
        languageCode: String = "auto",
        mode: DictateMode = DictateMode.TRANSCRIBE,
    ): AppResult<String> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (audioBytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Audio file is empty"))

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/v2/dictate/jobs",
                formData = formData {
                    append("model", MODEL_DICTATE_V1)
                    append("language_code", languageCode.trim().ifEmpty { "auto" })
                    append("mode", mode.wireValue)
                    append(
                        "file",
                        audioBytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "audio/wav" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status == HttpStatusCode.OK || response.status == HttpStatusCode.Accepted) {
                val obj = json.parseToJsonElement(body).jsonObject
                val jobId = obj["job_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (jobId.isNotEmpty()) {
                    AppResult.Success(jobId)
                } else {
                    AppResult.Failure(AppError.MalformedResponse("Missing job_id in Dictate job response"))
                }
            } else {
                AppResult.Failure(mapHttpError(response.status, body))
            }
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Dictate long job failed"))
        }
    }

    /**
     * Fetches status/result for a long-form dictation job (`GET /v2/dictate/jobs/{jobId}`).
     */
    suspend fun getLongJobStatus(apiKey: String, jobId: String): AppResult<String> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        return try {
            val response = httpClient.get("$baseUrl/v2/dictate/jobs/${jobId.trim()}") {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status == HttpStatusCode.OK) {
                AppResult.Success(body)
            } else {
                AppResult.Failure(mapHttpError(response.status, body))
            }
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Dictate job status failed"))
        }
    }

    /**
     * Opens a live Dictate WebSocket with header-based auth (never puts key in URL query string).
     */
    fun openLiveWebSocket(
        apiKey: String,
        listener: WebSocketListener,
    ): WebSocket {
        val request = Request.Builder()
            .url(wsUrl)
            .addHeader(AUTH_HEADER, apiKey.trim())
            .build()
        return okHttpClient.newWebSocket(request, listener)
    }

    /**
     * Builds the initial WebSocket config JSON frame for 16 kHz mono raw PCM16 streaming.
     */
    fun buildWsStartFrame(
        languageCode: String = "auto",
        mode: DictateMode = DictateMode.TRANSCRIBE,
        sampleRate: Int = 16_000,
    ): String = buildJsonObject {
        put("type", "config")
        put("model", MODEL_DICTATE_V1)
        put("language_code", languageCode.trim().ifEmpty { "auto" })
        put("mode", mode.wireValue)
        put("encoding", "linear16")
        put("sample_rate", sampleRate)
    }.toString()

    private suspend fun handleDictateResponse(response: HttpResponse): AppResult<DictationResult> {
        val body = response.bodyAsText()
        if (response.status != HttpStatusCode.OK) {
            return AppResult.Failure(mapHttpError(response.status, body))
        }
        return parseDictateResponse(body)
    }

    internal fun parseDictateResponse(rawBody: String): AppResult<DictationResult> {
        return try {
            val obj = json.parseToJsonElement(rawBody).jsonObject
            val rawTranscript = obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val cleanedText = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val degradedElem = obj["degraded"]
            val isDegraded = degradedElem != null && degradedElem !is JsonNull
            val outputElem = obj["output"]
            val outputJson = if (outputElem != null && outputElem !is JsonNull) outputElem.toString() else null
            val resolvedText = cleanedText.ifBlank { rawTranscript }.trim()
            AppResult.Success(
                DictationResult(
                    text = resolvedText,
                    rawTranscript = rawTranscript.ifBlank { resolvedText },
                    languageCode = obj["language_code"]?.jsonPrimitive?.contentOrNull,
                    degraded = isDegraded,
                    outputJson = outputJson,
                    requestId = obj["request_id"]?.jsonPrimitive?.contentOrNull,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.MalformedResponse(e.message ?: "Invalid Dictate response"))
        }
    }

    private fun mapHttpError(status: HttpStatusCode, body: String): AppError = when (status) {
        HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden -> AppError.InvalidKey
        HttpStatusCode.PaymentRequired -> AppError.InsufficientCredits
        HttpStatusCode.TooManyRequests -> AppError.RateLimited(null)
        HttpStatusCode.BadRequest -> AppError.BadRequest(body.take(180).ifBlank { null })
        HttpStatusCode.RequestTimeout, HttpStatusCode.GatewayTimeout -> AppError.Timeout
        else -> AppError.ServerError(status.value, body.take(180).ifBlank { null })
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val DEFAULT_WS_URL = "wss://api.sarvam.ai/v2/dictate/ws"
        const val AUTH_HEADER = "api-subscription-key"
        const val MODEL_DICTATE_V1 = "dictate-v1"
        const val MAX_CLIP_BYTES = 10 * 1024 * 1024
        const val MAX_CLIP_DURATION_MS = 30_000L

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000L
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 30_000L
            }
        }
    }
}
