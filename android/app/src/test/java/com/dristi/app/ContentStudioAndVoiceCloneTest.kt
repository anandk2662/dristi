package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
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
    fun dubbing5StepPipelineUsesEditorFlowFalseAndExportStatus() = runTest {
        val requests = mutableListOf<String>()
        var createBody = ""
        var blobHeader = ""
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
                    val resp = """{"job_state":"Completed"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "GET" && path == "/dubbing/jobs/dub-123/export-status" -> {
                    val resp = """{"export_state":"Completed","download_url":"$baseUrl/blob/output.mp4"}"""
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
            assertEquals("$baseUrl/blob/output.mp4", value.downloadUrl)
            assertTrue("editor_flow must be false to avoid 2x cost", createBody.contains("\"editor_flow\":false"))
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
    fun voiceCloneCreateCloneListDeleteAndExclusivityRule() = runTest {
        var cloneRequestBody = ""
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
                    val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    assertTrue(raw.contains("My voice"))
                    assertTrue(raw.contains("en-IN"))
                    val resp = """{"voice_id":"vc-99","name":"My voice","language":"en-IN"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "POST" && path == "/voices/clone" -> {
                    cloneRequestBody = ex.requestBody.bufferedReader().readText()
                    val resp = """{"audio":"$encodedPcm"}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "GET" && path == "/voices" -> {
                    val resp = """{"voices":[{"voice_id":"vc-99","name":"My voice","language":"en-IN"}]}"""
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.toByteArray().size.toLong())
                    ex.responseBody.use { it.write(resp.toByteArray()) }
                }
                method == "DELETE" && path == "/voices/delete/vc-99" -> {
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
                voiceId = "vc-99",
                refAudioBase64 = encodedPcm,
            )
            assertTrue(bothRes is AppResult.Failure && bothRes.error is AppError.BadRequest)
            val neitherRes = client.cloneSynthesize(
                apiKey = "k",
                text = "hello",
                languageCode = "en-IN",
            )
            assertTrue(neitherRes is AppResult.Failure && neitherRes.error is AppError.BadRequest)

            val created = client.createVoice("k", byteArrayOf(1, 2, 3), name = "My voice", language = "en-IN")
            assertTrue(created is AppResult.Success)
            assertEquals("vc-99", (created as AppResult.Success).value.voiceId)

            val synth = client.cloneSynthesize("k", "Namaste", "or-IN", voiceId = "vc-99")
            assertTrue(synth is AppResult.Success)
            assertEquals(samplePcm.toList(), (synth as AppResult.Success).value.toList())
            assertTrue(cloneRequestBody.contains("\"voice_id\":\"vc-99\""))
            assertFalse(cloneRequestBody.contains("ref_audio"))
            assertTrue("Odia must normalize to od-IN for TTS", cloneRequestBody.contains("\"language_code\":\"od-IN\""))

            val list = client.listVoices("k")
            assertTrue(list is AppResult.Success && list.value.size == 1)

            val deleted = client.deleteVoice("k", "vc-99")
            assertTrue(deleted is AppResult.Success)
        } finally {
            server.stop(0)
        }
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
