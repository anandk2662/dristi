package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.core.error.SarvamErrorParser
import com.dristi.app.data.content.ContentStudioClient
import com.dristi.app.data.voice.SarvamVoiceConfig
import com.dristi.app.data.voice.VoiceCloneClient
import com.dristi.app.domain.scheduler.OfflineToolAllowlist
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentStudioAndVoiceCloneTest {

    @Test
    fun dubbing5StepPipelineUsesEditorFlowFalseAndNestedDataExports() = runTest {
        val requests = mutableListOf<String>()
        var createBody = ""
        var blobHeader = ""
        var exportQuery = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port"

        server.createContext("/dubbing/jobs") { ex ->
            val path = ex.requestURI.path
            val method = ex.requestMethod
            requests += "$method $path"
            when {
                method == "POST" && path == "/dubbing/jobs" -> {
                    createBody = ex.requestBody.bufferedReader().readText()
                    assertEquals("test-key", ex.requestHeaders.getFirst("api-subscription-key"))
                    val resp = """{"job_id":"dub-123","upload_url":"$baseUrl/blob/upload"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "POST" && path == "/dubbing/jobs/dub-123/start" -> {
                    val resp = """{"status":"started"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "GET" && path == "/dubbing/jobs/dub-123/live-status" -> {
                    val resp = """{"job_state":"completed"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "GET" && path == "/dubbing/jobs/dub-123/export-status" -> {
                    exportQuery = ex.requestURI.query.orEmpty()
                    // Official Sarvam schema: status="success" wrapper + data.exports[]
                    val resp = """
                        {
                          "status": "success",
                          "message": "Export statuses retrieved successfully",
                          "data": {
                            "exports": [
                              {
                                "id": "exp_other",
                                "export_type": "video",
                                "target_language": "ta-IN",
                                "status": "processing"
                              },
                              {
                                "id": "exp_hi",
                                "export_type": "video",
                                "target_language": "hi-IN",
                                "status": "completed",
                                "is_stale": false,
                                "download_url": "$baseUrl/blob/output_hi.mp4"
                              }
                            ]
                          }
                        }
                    """.trimIndent()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                else -> ex.sendResponseHeaders(404, 0)
            }
        }
        server.createContext("/blob/upload") { ex ->
            requests += "${ex.requestMethod} ${ex.requestURI.path}"
            blobHeader = ex.requestHeaders.getFirst("x-ms-blob-type").orEmpty()
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(201, -1)
            ex.close()
        }
        server.start()

        try {
            val client = ContentStudioClient(
                baseUrl = baseUrl,
                pollDelayMs = 0L,
                maxPollAttempts = 3,
            )
            val result = client.dubMedia(
                apiKey = "test-key",
                fileName = "clip.mp4",
                bytes = byteArrayOf(1, 2, 3, 4),
                mimeType = "video/mp4",
                sourceLanguageCode = "en-IN",
                targetLanguageCode = "hi-IN",
            )
            assertTrue(result is AppResult.Success)
            val value = (result as AppResult.Success).value
            assertEquals("dub-123", value.jobId)
            assertEquals("hi-IN", value.targetLanguage)
            assertEquals("$baseUrl/blob/output_hi.mp4", value.downloadUrl)
            assertTrue("editor_flow must be false to avoid 2x cost", createBody.contains("\"editor_flow\":false"))
            assertTrue("export-status should pass limit param", exportQuery.contains("limit="))
            assertEquals("BlockBlob", blobHeader)
            assertEquals(
                listOf(
                    "POST /dubbing/jobs",
                    "PUT /blob/upload",
                    "POST /dubbing/jobs/dub-123/start",
                    "GET /dubbing/jobs/dub-123/live-status",
                    "GET /dubbing/jobs/dub-123/export-status",
                ),
                requests,
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun voiceCloneUsesMultipartForCreateAndCloneAndParsesValidationFailures() = runTest {
        var createContentType = ""
        var createBody = ""
        var cloneContentType = ""
        var cloneBody = ""
        val samplePcm = byteArrayOf(10, 20, 30, 40)
        val encodedPcm = Base64.getEncoder().encodeToString(samplePcm)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port"

        server.createContext("/voices") { ex ->
            val path = ex.requestURI.path
            val method = ex.requestMethod
            when {
                method == "POST" && path == "/voices/create" -> {
                    createContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
                    createBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    if (createBody.contains("SILENT")) {
                        val err = """
                            {
                              "error": {
                                "code": "VALIDATION_FAILED",
                                "message": "Audio validation failed.",
                                "request_id": "e25e5efa-1d39-4fa9-b0ad-adbc18541fe1",
                                "attempt_id": "78c7e2e5-3f13-4e36-901c-16c498e1f836",
                                "failure_reasons": [
                                  "Not enough speech detected. Make sure you are speaking clearly throughout the recording."
                                ]
                              }
                            }
                        """.trimIndent()
                        ex.responseHeaders.add("Content-Type", "application/json")
                        ex.sendResponseHeaders(422, err.toByteArray().size.toLong())
                        ex.responseBody.use { it.write(err.toByteArray()) }
                    } else {
                        // Official Sarvam schema wraps created voice inside data.voice_id
                        val resp = """{"status":"success","data":{"voice_id":"svc-99","name":"My voice","language":"en-IN"}}"""
                        ex.responseHeaders.add("Content-Type", "application/json")
                        ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                        ex.responseBody.use { it.write(resp.toByteArray()) }
                    }
                }
                method == "POST" && path == "/voices/clone" -> {
                    cloneContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
                    cloneBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    val resp = """{"audio":"$encodedPcm"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "GET" && path == "/voices" -> {
                    val resp = """{"data":{"voices":[{"voice_id":"svc-99","name":"My voice","language":"en-IN"}]}}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "DELETE" && path == "/voices/delete/svc-99" -> {
                    ex.sendResponseHeaders(204, -1)
                    ex.close()
                }
                else -> ex.sendResponseHeaders(404, 0)
            }
        }
        server.start()

        try {
            val client = VoiceCloneClient(baseUrl = baseUrl)

            // Exclusivity validation: both or neither must fail without network call.
            val bothRes = client.cloneSynthesize(
                apiKey = "k",
                text = "hello",
                languageCode = "en-IN",
                voiceId = "svc-99",
                refAudioBase64 = encodedPcm,
            )
            assertTrue(bothRes is AppResult.Failure && bothRes.error is AppError.BadRequest)
            val neitherRes = client.cloneSynthesize(
                apiKey = "k",
                text = "hello",
                languageCode = "en-IN",
            )
            assertTrue(neitherRes is AppResult.Failure && neitherRes.error is AppError.BadRequest)

            // Validation failure must surface human-readable failure_reasons (not truncated raw JSON!).
            val failed = client.createVoice("k", "SILENT".toByteArray(), name = "My voice", language = "en-IN")
            assertTrue(failed is AppResult.Failure && failed.error is AppError.BadRequest)
            val errMsg = ((failed as AppResult.Failure).error as AppError.BadRequest).requestId.orEmpty()
            assertTrue("Should include human-readable failure reason: $errMsg", errMsg.contains("Not enough speech detected"))
            assertFalse("Must not leak raw JSON braces: $errMsg", errMsg.contains("{\"error\""))

            // Create voice parses nested data.voice_id and sends remove_background_noise=true + audio/wav.
            val created = client.createVoice("k", byteArrayOf(1, 2, 3), name = "My voice", language = "en-IN")
            assertTrue(created is AppResult.Success)
            assertEquals("svc-99", (created as AppResult.Success).value.voiceId)
            assertTrue(createContentType.contains("multipart/form-data", ignoreCase = true))
            assertTrue(createBody.contains("remove_background_noise"))
            assertTrue(createBody.contains("audio/wav"))

            // POST /voices/clone MUST be multipart/form-data (NOT application/json!).
            val synth = client.cloneSynthesize("k", "Namaste", "or-IN", voiceId = "svc-99")
            assertTrue(synth is AppResult.Success)
            assertEquals(samplePcm.toList(), (synth as AppResult.Success).value.toList())
            assertTrue("POST /voices/clone must send multipart/form-data, was: $cloneContentType", cloneContentType.contains("multipart/form-data", ignoreCase = true))
            assertTrue(cloneBody.contains("name=\"voice_id\""))
            assertTrue(cloneBody.contains("svc-99"))
            assertFalse(cloneBody.contains("name=\"ref_audio\""))
            assertTrue("Must pass speech_sample_rate=22050", cloneBody.contains("name=\"speech_sample_rate\"") && cloneBody.contains("22050"))
            assertTrue("Must pass output_audio_codec=wav", cloneBody.contains("name=\"output_audio_codec\"") && cloneBody.contains("wav"))
            assertTrue("Odia must normalize to od-IN for TTS", cloneBody.contains("od-IN"))

            val list = client.listVoices("k")
            assertTrue(list is AppResult.Success && list.value.size == 1)

            val deleted = client.deleteVoice("k", "svc-99")
            assertTrue(deleted is AppResult.Success)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun sarvamErrorParserHandlesTierLimitAndFastApiDetail() {
        val tierLimit = SarvamErrorParser.mapHttpError(
            403,
            """{"error":{"code":"TIER_LIMIT_REACHED","message":"Maximum cloned voices reached for this plan."}}""",
        )
        assertTrue(tierLimit is AppError.BadRequest)
        assertTrue((tierLimit as AppError.BadRequest).requestId!!.contains("Maximum cloned voices"))

        val fastApi = SarvamErrorParser.mapHttpError(
            422,
            """{"detail":[{"loc":["body","speech_sample_rate"],"msg":"invalid sample rate"}]}""",
        )
        assertTrue(fastApi is AppError.BadRequest)
        assertTrue((fastApi as AppError.BadRequest).requestId!!.contains("speech_sample_rate: invalid sample rate"))
    }

    @Test
    fun dubMediaIsExcludedFromOfflineAllowlistAndMyVoiceIsAlwaysCompatible() {
        assertFalse(OfflineToolAllowlist.isAllowed("dub_media"))
        assertTrue(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V4_FLASH, SarvamVoiceConfig.MY_VOICE_SPEAKER_ID))
        assertTrue(SarvamVoiceConfig.isSpeakerCompatibleWithModel(SarvamVoiceConfig.TTS_MODEL_V3, SarvamVoiceConfig.MY_VOICE_SPEAKER_ID))
        assertEquals(
            SarvamVoiceConfig.MY_VOICE_SPEAKER_ID,
            SarvamVoiceConfig.pickSpeakerForLanguage(
                modelId = SarvamVoiceConfig.TTS_MODEL_V4_FLASH,
                languageCode = "hi-IN",
                currentSpeakerId = SarvamVoiceConfig.MY_VOICE_SPEAKER_ID,
            ).id,
        )
    }
}
