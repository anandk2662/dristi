package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.voice.SarvamDictateClient
import com.dristi.app.domain.voice.DictateMode
import com.dristi.app.platform.audio.WavEncoder
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SarvamDictateClientTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val capturedPath = AtomicReference<String>("")
    private val capturedAuth = AtomicReference<String?>()
    private val capturedMultipart = AtomicReference<String>("")
    private var responseMode: String = "ok"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/v2/dictate") { ex ->
            capturedPath.set(ex.requestURI.path)
            capturedAuth.set(ex.requestHeaders.getFirst("api-subscription-key"))
            capturedMultipart.set(ex.requestBody.readBytes().decodeToString())

            val (code, body) = when (responseMode) {
                "degraded" -> 200 to """
                    {
                      "request_id": "req-deg",
                      "model": "dictate-v1",
                      "transcript": "raw hello world",
                      "text": "raw hello world",
                      "language_code": "en-IN",
                      "degraded": {"reason": "post_process_timeout"}
                    }
                """.trimIndent()
                "401" -> 401 to """{"error":"invalid key"}"""
                else -> 200 to """
                    {
                      "request_id": "req-1",
                      "model": "dictate-v1",
                      "transcript": "hello world",
                      "text": "Hello world.",
                      "language_code": "en-IN",
                      "degraded": null,
                      "output": {"summary": "greeting"}
                    }
                """.trimIndent()
            }
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `transcribeClip posts multipart without trailing slash`() = runTest {
        responseMode = "ok"
        val client = SarvamDictateClient(baseUrl = baseUrl)
        val wav = WavEncoder.encodePcm16Mono(ByteArray(3200), sampleRate = 16_000)

        val result = client.transcribeClip(
            apiKey = "dict-key",
            audioBytes = wav,
            languageCode = "en-IN",
            mode = DictateMode.CODEMIX,
        )

        assertTrue(result is AppResult.Success)
        val data = (result as AppResult.Success).value
        assertEquals("Hello world.", data.text)
        assertFalse(data.degraded)
        assertEquals("req-1", data.requestId)
        assertEquals("/v2/dictate", capturedPath.get())
        assertEquals("dict-key", capturedAuth.get())
        assertTrue(capturedMultipart.get().contains("dictate-v1"))
        assertTrue(capturedMultipart.get().contains("codemix"))
    }

    @Test
    fun `degraded response returns raw transcript with degraded flag`() = runTest {
        responseMode = "degraded"
        val client = SarvamDictateClient(baseUrl = baseUrl)
        val result = client.transcribeClip(apiKey = "dict-key", audioBytes = ByteArray(100))

        assertTrue(result is AppResult.Success)
        val data = (result as AppResult.Success).value
        assertTrue(data.degraded)
        assertEquals("raw hello world", data.text)
    }

    @Test
    fun `unauthorized maps to InvalidKey and empty key returns MissingKey`() = runTest {
        responseMode = "401"
        val client = SarvamDictateClient(baseUrl = baseUrl)
        val unauthorized = client.transcribeClip(apiKey = "bad", audioBytes = ByteArray(100))
        assertTrue(unauthorized is AppResult.Failure && unauthorized.error is AppError.InvalidKey)

        val missing = client.transcribeClip(apiKey = " ", audioBytes = ByteArray(100))
        assertTrue(missing is AppResult.Failure && missing.error is AppError.MissingKey)
    }

    @Test
    fun `WavEncoder writes valid RIFF WAVE header`() {
        val pcm = ByteArray(640)
        val wav = WavEncoder.encodePcm16Mono(pcm, sampleRate = 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", wav.copyOfRange(0, 4).decodeToString())
        assertEquals("WAVE", wav.copyOfRange(8, 12).decodeToString())
    }
}
