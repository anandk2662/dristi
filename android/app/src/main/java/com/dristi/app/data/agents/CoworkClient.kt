package com.dristi.app.data.agents

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.domain.agents.WorkAgentClient
import com.dristi.app.domain.agents.WorkAgentResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Ktor client for Sarvam Cowork / Managed Agents API.
 *
 * Verified contract (distinct from `api.sarvam.ai`!):
 * - Host: `https://chat.sarvamclaw.sarvam.ai`
 * - Auth headers: `Authorization: Bearer <SARVAM_API_KEY>` + `X-Panja-Origin: managed_agents`
 *   (rejects `api-subscription-key`)
 * - API works only on Managed Agents (created via API/CLI), not no-code Cowork UI agents.
 */
class CoworkClient(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
) : WorkAgentClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun run(
        apiKey: String,
        agentId: String,
        brief: String,
    ): AppResult<WorkAgentResult> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val cleanAgentId = agentId.trim()
        if (cleanAgentId.isEmpty()) {
            return AppResult.Failure(
                AppError.BadRequest(
                    "Cowork Managed Agent ID is not configured — add it in Settings → AI & Services.",
                ),
            )
        }
        val cleanBrief = brief.trim()
        if (cleanBrief.isEmpty()) {
            return AppResult.Failure(AppError.BadRequest("Research brief is required"))
        }

        val normalizedBase = baseUrl.trimEnd('/')
        val encodedAgent = URLEncoder.encode(cleanAgentId, "UTF-8")
        val url = "$normalizedBase/v1/agents/$encodedAgent/runs"
        val payload = buildJsonObject {
            put("input", cleanBrief)
            put("brief", cleanBrief)
        }.toString()

        return try {
            val response = httpClient.post(url) {
                header(HttpHeaders.Authorization, "Bearer $key")
                header(ORIGIN_HEADER, ORIGIN_VALUE)
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
            val body = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(response.status.value, body))
            }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Success(WorkAgentResult(summary = body.trim()))
            val runId = obj["run_id"]?.jsonPrimitive?.contentOrNull
                ?: obj["id"]?.jsonPrimitive?.contentOrNull
            val summary = extractText(obj) ?: body.trim()
            if (summary.isBlank()) {
                return AppResult.Failure(AppError.MalformedResponse("Cowork agent returned an empty result"))
            }
            AppResult.Success(WorkAgentResult(summary = summary, runId = runId))
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Cowork request failed"))
        }
    }

    private fun extractText(obj: JsonObject): String? {
        val direct = (obj["output"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["result"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["message"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["text"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            ?: (obj["content"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        if (!direct.isNullOrBlank()) return direct.trim()
        val nested = (obj["result"] as? JsonObject) ?: (obj["output"] as? JsonObject) ?: (obj["data"] as? JsonObject)
        return nested?.let(::extractText)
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
        const val DEFAULT_BASE_URL = "https://chat.sarvamclaw.sarvam.ai"
        const val ORIGIN_HEADER = "X-Panja-Origin"
        const val ORIGIN_VALUE = "managed_agents"

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                requestTimeoutMillis = 120_000L
                socketTimeoutMillis = 120_000L
            }
        }
    }
}
