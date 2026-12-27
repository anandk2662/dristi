package com.dristi.app.data.voice

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.net.URLEncoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ClonedVoice(
    val voiceId: String,
    val name: String,
    val language: String? = null,
)

/**
 * Ktor client for Sarvam Instant Voice Cloning (Beta, `https://api.sarvam.ai`).
 * Separate from Bulbul `/text-to-speech`.
 *
 * Verified endpoints:
 * - POST `/voices/create` (multipart `file` 10-15s, `name`, `language` -> `voice_id`)
 * - POST `/voices/clone` (JSON `{ text, language_code, voice_id | ref_audio }` -> base64 audio)
 * - GET `/voices`
 * - DELETE `/voices/delete/{voice_id}`
 */
class VoiceCloneClient(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun createVoice(
        apiKey: String,
        audioBytes: ByteArray,
        fileName: String = "my_voice.wav",
        name: String = "My voice",
        language: String = "en-IN",
    ): AppResult<ClonedVoice> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (audioBytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Voice sample is empty"))
        val safeName = name.trim().ifEmpty { "My voice" }
        val safeLang = language.trim().ifEmpty { "en-IN" }
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$normalizedBase/voices/create",
                formData = formData {
                    append("name", safeName)
                    append("language", safeLang)
                    append(
                        "file",
                        audioBytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, "audio/wav")
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(response.status.value, body))
            }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices/create"))
            val voiceId = obj["voice_id"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (voiceId.isEmpty()) {
                return AppResult.Failure(AppError.MalformedResponse("Missing voice_id from /voices/create"))
            }
            AppResult.Success(
                ClonedVoice(
                    voiceId = voiceId,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull ?: safeName,
                    language = obj["language"]?.jsonPrimitive?.contentOrNull ?: safeLang,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Voice clone create failed"))
        }
    }

    /**
     * Synthesizes speech using a cloned voice.
     * Contract rule: send **exactly one** of [voiceId] or [refAudioBase64].
     */
    suspend fun cloneSynthesize(
        apiKey: String,
        text: String,
        languageCode: String,
        voiceId: String? = null,
        refAudioBase64: String? = null,
    ): AppResult<ByteArray> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val trimmedText = text.trim()
        if (trimmedText.isEmpty()) return AppResult.Failure(AppError.BadRequest("Text is required"))

        val cleanVoiceId = voiceId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanRefAudio = refAudioBase64?.trim()?.takeIf { it.isNotEmpty() }
        if ((cleanVoiceId == null) == (cleanRefAudio == null)) {
            return AppResult.Failure(
                AppError.BadRequest("Specify exactly one of voice_id or ref_audio"),
            )
        }

        val normalizedBase = baseUrl.trimEnd('/')
        val payload = buildJsonObject {
            put("text", trimmedText)
            put("language_code", SarvamVoiceConfig.toTtsLanguageCode(languageCode))
            if (cleanVoiceId != null) {
                put("voice_id", cleanVoiceId)
            } else if (cleanRefAudio != null) {
                put("ref_audio", cleanRefAudio)
            }
        }.toString()

        return try {
            val response = httpClient.post("$normalizedBase/voices/clone") {
                header(AUTH_HEADER, key)
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
            val ct = response.headers[HttpHeaders.ContentType].orEmpty()
            if (response.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(response.status.value, response.bodyAsText()))
            }
            if (ct.contains("audio/", ignoreCase = true) || ct.contains("octet-stream", ignoreCase = true)) {
                val raw = response.bodyAsBytes()
                if (raw.isEmpty()) return AppResult.Failure(AppError.MalformedResponse("Empty audio response"))
                return AppResult.Success(raw)
            }

            val body = response.bodyAsText()
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices/clone"))
            val b64 = obj["audio"]?.jsonPrimitive?.contentOrNull
                ?: obj["audio_base64"]?.jsonPrimitive?.contentOrNull
                ?: (obj["audios"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull
            if (b64.isNullOrBlank()) {
                return AppResult.Failure(AppError.MalformedResponse("Missing audio field in /voices/clone response"))
            }
            val decoded = runCatching { Base64.getDecoder().decode(b64.trim()) }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid base64 audio in /voices/clone"))
            AppResult.Success(decoded)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Voice clone synthesis failed"))
        }
    }

    suspend fun listVoices(apiKey: String): AppResult<List<ClonedVoice>> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            val response = httpClient.get("$normalizedBase/voices") {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(response.status.value, body))
            }
            val element = runCatching { json.parseToJsonElement(body) }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices"))
            val array: JsonArray = when (element) {
                is JsonArray -> element
                is JsonObject -> element["voices"] as? JsonArray
                    ?: element["data"] as? JsonArray
                    ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            val voices = array.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val id = obj["voice_id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: return@mapNotNull null
                ClonedVoice(
                    voiceId = id,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    language = obj["language"]?.jsonPrimitive?.contentOrNull,
                )
            }
            AppResult.Success(voices)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Failed listing cloned voices"))
        }
    }

    suspend fun deleteVoice(apiKey: String, voiceId: String): AppResult<Unit> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val cleanId = voiceId.trim()
        if (cleanId.isEmpty()) return AppResult.Failure(AppError.BadRequest("voice_id is required"))
        val encoded = URLEncoder.encode(cleanId, "UTF-8")
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            val response = httpClient.delete("$normalizedBase/voices/delete/$encoded") {
                header(AUTH_HEADER, key)
            }
            if (response.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(response.status.value, response.bodyAsText()))
            }
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Failed deleting cloned voice"))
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

        /**
         * Strips a 44-byte RIFF/WAVE header if present so AudioTrack plays raw PCM16 cleanly.
         */
        fun stripWavHeaderIfPresent(audioBytes: ByteArray): ByteArray {
            if (audioBytes.size > 44 &&
                audioBytes[0] == 'R'.code.toByte() &&
                audioBytes[1] == 'I'.code.toByte() &&
                audioBytes[2] == 'F'.code.toByte() &&
                audioBytes[3] == 'F'.code.toByte()
            ) {
                return audioBytes.copyOfRange(44, audioBytes.size)
            }
            return audioBytes
        }

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000L
                requestTimeoutMillis = 60_000L
                socketTimeoutMillis = 60_000L
            }
        }
    }
}
