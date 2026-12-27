package com.dristi.app.data.voice

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.core.error.SarvamErrorParser
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.delete
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import java.net.URLEncoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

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
 * - POST `/voices/create` (multipart `file` ≥ 5s [10-15s recommended], `name`, `language`,
 *   optional `remove_background_noise=true` -> `data.voice_id` or `voice_id`)
 * - POST `/voices/clone` (**multipart/form-data**: `text`, optional `language_code`,
 *   `output_audio_codec=wav`, `speech_sample_rate=22050`, and **exactly one** of `voice_id` or `ref_audio`)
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
        removeBackgroundNoise: Boolean = true,
    ): AppResult<ClonedVoice> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (audioBytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Voice sample is empty."))
        val safeName = name.trim().ifEmpty { "My voice" }.take(100)
        val safeLang = SarvamVoiceConfig.toTtsLanguageCode(language.trim().ifEmpty { "en-IN" })
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$normalizedBase/voices/create",
                formData = formData {
                    append("name", safeName)
                    append("language", safeLang)
                    append("remove_background_noise", removeBackgroundNoise.toString())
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
                return AppResult.Failure(SarvamErrorParser.mapHttpError(response.status.value, body))
            }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices/create"))
            val dataObj = obj["data"] as? JsonObject
            val voiceId = (dataObj?.get("voice_id") ?: obj["voice_id"] ?: dataObj?.get("id") ?: obj["id"])
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (voiceId.isEmpty()) {
                return AppResult.Failure(AppError.MalformedResponse("Missing voice_id from /voices/create"))
            }
            val resolvedName = (dataObj?.get("name") ?: obj["name"])?.jsonPrimitive?.contentOrNull ?: safeName
            val resolvedLang = (dataObj?.get("language") ?: obj["language"])?.jsonPrimitive?.contentOrNull ?: safeLang
            AppResult.Success(
                ClonedVoice(
                    voiceId = voiceId,
                    name = resolvedName,
                    language = resolvedLang,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Voice clone create failed"))
        }
    }

    /**
     * Synthesizes speech using a cloned voice via **multipart/form-data** (`POST /voices/clone`).
     * Contract rule: send **exactly one** of [voiceId] or [refAudioBytes]/[refAudioBase64].
     */
    suspend fun cloneSynthesize(
        apiKey: String,
        text: String,
        languageCode: String,
        voiceId: String? = null,
        refAudioBase64: String? = null,
        refAudioBytes: ByteArray? = null,
        refAudioFileName: String = "reference.wav",
        outputAudioCodec: String = DEFAULT_OUTPUT_CODEC,
        speechSampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): AppResult<ByteArray> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val trimmedText = text.trim()
        if (trimmedText.isEmpty()) return AppResult.Failure(AppError.BadRequest("Text is required."))

        val cleanVoiceId = voiceId?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedRefBytes = refAudioBytes?.takeIf { it.isNotEmpty() }
            ?: refAudioBase64?.trim()?.takeIf { it.isNotEmpty() }?.let { b64 ->
                runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                    ?: return AppResult.Failure(AppError.BadRequest("Invalid base64 reference audio."))
            }
        if ((cleanVoiceId == null) == (resolvedRefBytes == null)) {
            return AppResult.Failure(
                AppError.BadRequest("Specify exactly one of voice_id or ref_audio."),
            )
        }

        val normalizedBase = baseUrl.trimEnd('/')
        val safeLang = SarvamVoiceConfig.toTtsLanguageCode(languageCode)

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$normalizedBase/voices/clone",
                formData = formData {
                    append("text", trimmedText.take(MAX_CLONE_TEXT_CHARS))
                    if (safeLang.isNotBlank()) {
                        append("language_code", safeLang)
                    }
                    append("output_audio_codec", outputAudioCodec)
                    append("speech_sample_rate", speechSampleRate.toString())
                    if (cleanVoiceId != null) {
                        append("voice_id", cleanVoiceId)
                    } else if (resolvedRefBytes != null) {
                        append(
                            "ref_audio",
                            resolvedRefBytes,
                            Headers.build {
                                append(HttpHeaders.ContentType, "audio/wav")
                                append(HttpHeaders.ContentDisposition, "filename=\"$refAudioFileName\"")
                            },
                        )
                    }
                },
            ) {
                header(AUTH_HEADER, key)
            }
            val ct = response.headers[HttpHeaders.ContentType].orEmpty()
            if (response.status.value !in 200..299) {
                return AppResult.Failure(SarvamErrorParser.mapHttpError(response.status.value, response.bodyAsText()))
            }
            if (ct.contains("audio/", ignoreCase = true) || ct.contains("octet-stream", ignoreCase = true)) {
                val raw = response.bodyAsBytes()
                if (raw.isEmpty()) return AppResult.Failure(AppError.MalformedResponse("Empty audio response"))
                return AppResult.Success(raw)
            }

            val body = response.bodyAsText()
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices/clone"))
            val dataObj = obj["data"] as? JsonObject
            val b64 = (obj["audio"] ?: dataObj?.get("audio"))?.jsonPrimitive?.contentOrNull
                ?: (obj["audio_base64"] ?: dataObj?.get("audio_base64"))?.jsonPrimitive?.contentOrNull
                ?: ((obj["audios"] ?: dataObj?.get("audios")) as? JsonArray)
                    ?.firstOrNull()?.jsonPrimitive?.contentOrNull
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
                return AppResult.Failure(SarvamErrorParser.mapHttpError(response.status.value, body))
            }
            val element = runCatching { json.parseToJsonElement(body) }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid JSON from /voices"))
            val array: JsonArray = when (element) {
                is JsonArray -> element
                is JsonObject -> element["voices"] as? JsonArray
                    ?: (element["data"] as? JsonObject)?.get("voices") as? JsonArray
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
        if (cleanId.isEmpty()) return AppResult.Failure(AppError.BadRequest("voice_id is required."))
        val encoded = URLEncoder.encode(cleanId, "UTF-8")
        val normalizedBase = baseUrl.trimEnd('/')

        return try {
            val response = httpClient.delete("$normalizedBase/voices/delete/$encoded") {
                header(AUTH_HEADER, key)
            }
            if (response.status.value !in 200..299) {
                return AppResult.Failure(SarvamErrorParser.mapHttpError(response.status.value, response.bodyAsText()))
            }
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Failed deleting cloned voice"))
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val AUTH_HEADER = "api-subscription-key"
        const val DEFAULT_OUTPUT_CODEC = "wav"
        const val DEFAULT_SAMPLE_RATE = SarvamVoiceConfig.TTS_SAMPLE_RATE
        const val MAX_CLONE_TEXT_CHARS = 1_000
        const val MIN_SAMPLE_SECONDS = 5
        const val MAX_SAMPLE_SECONDS = 15
        const val SAMPLE_RATE_RECORD = 16_000
        const val BYTES_PER_SECOND_PCM16 = SAMPLE_RATE_RECORD * 2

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
