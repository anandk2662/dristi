package com.dristi.app.data.content

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.domain.content.DubJobResult
import com.dristi.app.domain.content.DubbingClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Ktor client for Sarvam Content Studio dubbing (`https://api.sarvam.ai`).
 *
 * Verified 5-step pipeline:
 * 1. POST `/dubbing/jobs` (`editor_flow: false` to avoid 2x cost) -> `{ job_id, upload_url }`
 * 2. PUT `<upload_url>` with `Content-Type` and `x-ms-blob-type: BlockBlob`
 * 3. POST `/dubbing/jobs/{job_id}/start`
 * 4. Poll GET `/dubbing/jobs/{job_id}/live-status` until completed/failed
 * 5. Poll GET `/dubbing/jobs/{job_id}/export-status` (source of truth for signed `download_url`, ~24h expiry)
 */
class ContentStudioClient(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val pollDelayMs: Long = DEFAULT_POLL_DELAY_MS,
    private val maxPollAttempts: Int = DEFAULT_MAX_POLL_ATTEMPTS,
) : DubbingClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun dubMedia(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        sourceLanguageCode: String,
        targetLanguageCode: String,
        destinationFile: File?,
    ): AppResult<DubJobResult> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Media file is empty"))
        val safeTarget = targetLanguageCode.trim()
        if (safeTarget.isEmpty()) return AppResult.Failure(AppError.BadRequest("Target language is required"))
        val safeSource = sourceLanguageCode.trim().ifEmpty { "en-IN" }
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            // Step 1: Create dubbing job (keep editor_flow=false to avoid 2x cost)
            val createPayload = buildJsonObject {
                put("source_language_code", safeSource)
                put("target_language_code", safeTarget)
                put("original_filename", fileName.ifBlank { "media.mp4" })
                put("editor_flow", false)
            }.toString()

            val createResp = httpClient.post("$normalizedBase/dubbing/jobs") {
                header(AUTH_HEADER, key)
                contentType(ContentType.Application.Json)
                setBody(createPayload)
            }
            val createText = createResp.bodyAsText()
            if (createResp.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(createResp.status.value, createText))
            }
            val createJson = runCatching { json.parseToJsonElement(createText).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from dubbing job create"))
            val jobId = createJson["job_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val uploadUrl = createJson["upload_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (jobId.isEmpty() || uploadUrl.isEmpty()) {
                return AppResult.Failure(AppError.MalformedResponse("Missing job_id or upload_url from dubbing job"))
            }

            // Step 2: Upload media bytes to Azure Blob SAS URL
            val putResp = httpClient.put(uploadUrl) {
                header(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                header("x-ms-blob-type", "BlockBlob")
                setBody(bytes)
            }
            if (putResp.status.value !in 200..299) {
                return AppResult.Failure(
                    AppError.ServerError(putResp.status.value, "Failed uploading media to dubbing storage"),
                )
            }

            // Step 3: Start dubbing job
            val startResp = httpClient.post("$normalizedBase/dubbing/jobs/$jobId/start") {
                header(AUTH_HEADER, key)
            }
            if (startResp.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(startResp.status.value, startResp.bodyAsText()))
            }

            // Step 4: Poll live-status until completed/failed
            var jobCompleted = false
            for (attempt in 0 until maxPollAttempts) {
                val statusResp = httpClient.get("$normalizedBase/dubbing/jobs/$jobId/live-status") {
                    header(AUTH_HEADER, key)
                }
                val statusText = statusResp.bodyAsText()
                if (statusResp.status.value !in 200..299) {
                    return AppResult.Failure(mapHttpError(statusResp.status.value, statusText))
                }
                val statusJson = runCatching { json.parseToJsonElement(statusText).jsonObject }.getOrNull()
                    ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from dubbing live-status"))
                val state = statusJson["job_state"]?.jsonPrimitive?.contentOrNull
                    ?: statusJson["status"]?.jsonPrimitive?.contentOrNull
                    ?: statusJson["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (state.equals("completed", ignoreCase = true) ||
                    state.equals("done", ignoreCase = true) ||
                    state.equals("ready", ignoreCase = true)
                ) {
                    jobCompleted = true
                    break
                }
                if (state.equals("failed", ignoreCase = true) ||
                    state.equals("rejected", ignoreCase = true) ||
                    state.equals("error", ignoreCase = true)
                ) {
                    val detail = statusJson["error"]?.jsonPrimitive?.contentOrNull
                        ?: statusJson["message"]?.jsonPrimitive?.contentOrNull
                        ?: "Dubbing job failed"
                    return AppResult.Failure(AppError.ServerError(500, detail))
                }
                if (attempt < maxPollAttempts - 1 && pollDelayMs > 0L) delay(pollDelayMs)
            }
            if (!jobCompleted) {
                return AppResult.Failure(AppError.Timeout)
            }

            // Step 5: Poll export-status (source of truth for signed download_url)
            var downloadUrl: String? = null
            for (attempt in 0 until maxPollAttempts) {
                val exportResp = httpClient.get("$normalizedBase/dubbing/jobs/$jobId/export-status") {
                    header(AUTH_HEADER, key)
                }
                val exportText = exportResp.bodyAsText()
                if (exportResp.status.value !in 200..299) {
                    return AppResult.Failure(mapHttpError(exportResp.status.value, exportText))
                }
                val exportJson = runCatching { json.parseToJsonElement(exportText).jsonObject }.getOrNull()
                    ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from dubbing export-status"))
                val exportState = exportJson["export_state"]?.jsonPrimitive?.contentOrNull
                    ?: exportJson["status"]?.jsonPrimitive?.contentOrNull
                    ?: exportJson["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val candidateUrl = exportJson["download_url"]?.jsonPrimitive?.contentOrNull
                    ?: exportJson["output_url"]?.jsonPrimitive?.contentOrNull
                    ?: exportJson["exports"]?.jsonArray?.firstOrNull()?.jsonObject?.get("download_url")?.jsonPrimitive?.contentOrNull
                if (!candidateUrl.isNullOrBlank() &&
                    (exportState.isBlank() ||
                        exportState.equals("completed", ignoreCase = true) ||
                        exportState.equals("ready", ignoreCase = true))
                ) {
                    downloadUrl = candidateUrl.trim()
                    break
                }
                if (exportState.equals("failed", ignoreCase = true) ||
                    exportState.equals("error", ignoreCase = true)
                ) {
                    return AppResult.Failure(AppError.ServerError(500, "Dubbing export failed"))
                }
                if (attempt < maxPollAttempts - 1 && pollDelayMs > 0L) delay(pollDelayMs)
            }

            val resolvedUrl = downloadUrl?.takeIf { it.isNotBlank() }
                ?: return AppResult.Failure(AppError.Timeout)

            var savedPath: String? = null
            if (destinationFile != null) {
                val dlResp = httpClient.get(resolvedUrl)
                if (dlResp.status.value in 200..299) {
                    val mediaBytes = dlResp.bodyAsBytes()
                    destinationFile.parentFile?.mkdirs()
                    destinationFile.writeBytes(mediaBytes)
                    savedPath = destinationFile.absolutePath
                } else {
                    return AppResult.Failure(
                        AppError.ServerError(dlResp.status.value, "Failed downloading dubbed media"),
                    )
                }
            }

            AppResult.Success(
                DubJobResult(
                    jobId = jobId,
                    targetLanguage = safeTarget,
                    downloadUrl = resolvedUrl,
                    savedFilePath = savedPath,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Dubbing request failed"))
        }
    }

    private fun mapHttpError(status: Int, body: String): AppError = when (status) {
        401, 403 -> AppError.InvalidKey
        402 -> AppError.InsufficientCredits
        429 -> AppError.RateLimited(retryAfterSeconds = null)
        400, 422 -> AppError.BadRequest(body.take(200))
        404 -> AppError.NotFound(body.take(120))
        else -> AppError.ServerError(status, body.take(200))
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val AUTH_HEADER = "api-subscription-key"
        const val DEFAULT_POLL_DELAY_MS = 2_000L
        const val DEFAULT_MAX_POLL_ATTEMPTS = 60

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                requestTimeoutMillis = 120_000L
                socketTimeoutMillis = 120_000L
            }
        }
    }
}
