package com.dristi.app.core.error

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Shared parser for Sarvam AI JSON error payloads across REST services.
 *
 * Extracts clean human-readable messages from:
 * - `{ "error": { "code": "...", "message": "...", "failure_reasons": [...], "failed_checks": [...] } }`
 * - `{ "error": "string message" }`
 * - `{ "message": "..." }`
 * - `{ "detail": "..." }` or FastAPI `{ "detail": [{ "msg": "...", "loc": [...] }] }`
 */
object SarvamErrorParser {
    private val json = Json { ignoreUnknownKeys = true }

    data class ParsedError(
        val code: String? = null,
        val message: String? = null,
        val failureReasons: List<String> = emptyList(),
        val requestId: String? = null,
    ) {
        fun toDisplayMessage(maxLength: Int = 360): String? {
            val parts = mutableListOf<String>()
            val base = message?.trim()?.takeIf { it.isNotEmpty() }
            if (base != null) {
                parts += base
            }
            val reasons = failureReasons
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(base, ignoreCase = true) }
                .distinct()
            if (reasons.isNotEmpty()) {
                parts += reasons.joinToString(" ")
            }
            val combined = parts.joinToString(" ").trim()
            if (combined.isEmpty()) return null
            return if (combined.length > maxLength) {
                combined.take(maxLength - 1).trimEnd() + "…"
            } else {
                combined
            }
        }
    }

    fun parse(body: String): ParsedError? {
        val trimmed = body.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
        return runCatching {
            val root = json.parseToJsonElement(trimmed) as? JsonObject ?: return null
            val errorObj = root["error"] as? JsonObject
            val errorStr = (root["error"] as? JsonPrimitive)?.contentOrNull

            val code = (errorObj?.get("code") as? JsonPrimitive)?.contentOrNull
                ?: (root["code"] as? JsonPrimitive)?.contentOrNull
            val requestId = (errorObj?.get("request_id") as? JsonPrimitive)?.contentOrNull
                ?: (root["request_id"] as? JsonPrimitive)?.contentOrNull

            val message = (errorObj?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: (root["message"] as? JsonPrimitive)?.contentOrNull
                ?: errorStr
                ?: extractDetail(root["detail"])

            val reasons = buildList {
                addAll(extractStringList(errorObj?.get("failure_reasons")))
                addAll(extractStringList(root["failure_reasons"]))
                addAll(extractFailedChecks(errorObj?.get("failed_checks")))
                addAll(extractFailedChecks(root["failed_checks"]))
            }

            if (code == null && message == null && reasons.isEmpty()) {
                null
            } else {
                ParsedError(
                    code = code,
                    message = message,
                    failureReasons = reasons,
                    requestId = requestId,
                )
            }
        }.getOrNull()
    }

    fun extractMessage(body: String, fallbackMaxLength: Int = 200): String? {
        val parsed = parse(body)
        val display = parsed?.toDisplayMessage()
        if (!display.isNullOrBlank()) return display
        val plain = body.trim()
        if (plain.isEmpty() || plain.startsWith("{") || plain.startsWith("[")) {
            return null
        }
        return plain.take(fallbackMaxLength)
    }

    fun mapHttpError(status: Int, body: String): AppError {
        val parsed = parse(body)
        val code = parsed?.code?.uppercase()
        val message = parsed?.toDisplayMessage() ?: extractMessage(body)

        return when (status) {
            401 -> AppError.InvalidKey
            402 -> AppError.InsufficientCredits
            403 -> {
                if (code == "TIER_LIMIT_REACHED" || code == "VOICE_LIMIT_REACHED" || code == "FORBIDDEN" && !message.isNullOrBlank()) {
                    AppError.BadRequest(message ?: "Account limit reached for this feature.")
                } else {
                    AppError.InvalidKey
                }
            }
            429 -> AppError.RateLimited(retryAfterSeconds = null)
            400, 422 -> AppError.BadRequest(message ?: "Validation failed (HTTP $status).")
            404 -> AppError.NotFound(message)
            408, 504 -> AppError.Timeout
            else -> AppError.ServerError(status, message)
        }
    }

    private fun extractDetail(element: kotlinx.serialization.json.JsonElement?): String? = when (element) {
        is JsonPrimitive -> element.contentOrNull
        is JsonArray -> element.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> {
                    val msg = (item["msg"] as? JsonPrimitive)?.contentOrNull
                    val loc = (item["loc"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?.filter { it != "body" }
                        ?.joinToString(".")
                    when {
                        !loc.isNullOrBlank() && !msg.isNullOrBlank() -> "$loc: $msg"
                        !msg.isNullOrBlank() -> msg
                        else -> null
                    }
                }
                else -> null
            }
        }.joinToString("; ").takeIf { it.isNotBlank() }
        else -> null
    }

    private fun extractStringList(element: kotlinx.serialization.json.JsonElement?): List<String> {
        val arr = element as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
    }

    private fun extractFailedChecks(element: kotlinx.serialization.json.JsonElement?): List<String> {
        val arr = element as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                is JsonObject -> (item["reason"] as? JsonPrimitive)?.contentOrNull
                    ?: (item["message"] as? JsonPrimitive)?.contentOrNull
                    ?: (item["check"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }
    }
}
