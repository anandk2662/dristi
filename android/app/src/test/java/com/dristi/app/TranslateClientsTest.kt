package com.dristi.app

import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.DocumentApi
import com.dristi.app.data.translate.MayuraClient
import com.dristi.app.data.translate.SarvamTranslateClient
import com.dristi.app.data.translate.SmartTranslationProvider
import com.dristi.app.domain.scheduler.OfflineToolAllowlist
import com.dristi.app.domain.tools.PermissionCategory
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.translate.TranslateLanguageCatalog
import com.dristi.app.domain.translate.TranslateMode
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TranslateClientsTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val lastTranslateBody = AtomicReference<String>("")
    private val translateCalls = AtomicInteger(0)
    private val blobHeader = AtomicReference<String?>()
    private val liveStatusPolls = AtomicInteger(0)
    private val exportStatusPolls = AtomicInteger(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/translate") { ex ->
            translateCalls.incrementAndGet()
            val body = ex.requestBody.readBytes().decodeToString()
            lastTranslateBody.set(body)
            val resp = """
                {
                  "request_id": "tr-1",
                  "translated_text": "Namaste duniya",
                  "source_language_code": "en-IN"
                }
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        // 6-step Document AI Translate mock
        server.createContext("/translate/document/jobs") { ex ->
            val path = ex.requestURI.path
            when {
                path == "/translate/document/jobs" && ex.requestMethod == "POST" -> {
                    val resp = """{"job_id":"doc-tr-1","upload_url":"$baseUrl/blob-upload"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                path.endsWith("/start") -> {
                    val resp = """{"job_state":"Accepted"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                path.endsWith("/live-status") -> {
                    val n = liveStatusPolls.incrementAndGet()
                    val state = if (n < 2) "Running" else "Completed"
                    val resp = """{"job_state":"$state","translations":[{"target_language_code":"hi-IN","state":"$state"}]}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                path.endsWith("/export/status") -> {
                    val n = exportStatusPolls.incrementAndGet()
                    val resp = if (n < 2) {
                        """{"export_state":"Running"}"""
                    } else {
                        """{"export_state":"Completed","download_url":"$baseUrl/blob-download"}"""
                    }.toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                path.endsWith("/export") -> {
                    val query = ex.requestURI.query.orEmpty()
                    assertTrue("PDF export must use txt (not md), query was: $query", query.contains("format=txt"))
                    val resp = """{"export_id":"exp-1"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(202, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                else -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.responseBody.close()
                }
            }
        }

        server.createContext("/blob-upload") { ex ->
            blobHeader.set(ex.requestHeaders.getFirst("x-ms-blob-type"))
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(201, -1)
        }

        server.createContext("/blob-download") { ex ->
            val resp = "# अनुवादित दस्तावेज़".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/markdown")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `mayura sends output_script roman and chunks over 1000 chars`() = runTest {
        translateCalls.set(0)
        val client = MayuraClient(baseUrl = baseUrl)
        val longText = "Hello world. ".repeat(110) // > 1000 chars

        val result = client.translate(
            apiKey = "k",
            text = longText,
            targetLanguageCode = "hi-IN",
            sourceLanguageCode = "auto",
            mode = TranslateMode.CODE_MIXED,
            roman = true,
        )

        assertTrue(result is AppResult.Success)
        assertTrue(translateCalls.get() >= 2)
        val sent = Json.parseToJsonElement(lastTranslateBody.get()).jsonObject
        assertEquals("mayura:v1", sent["model"]?.jsonPrimitive?.content)
        assertEquals("roman", sent["output_script"]?.jsonPrimitive?.content)
        assertEquals("code-mixed", sent["mode"]?.jsonPrimitive?.content)
    }

    @Test
    fun `sarvam translate avoids auto source and forces formal mode`() = runTest {
        val mayura = MayuraClient(baseUrl = baseUrl)
        val sarvam = SarvamTranslateClient(baseUrl = baseUrl)
        val smart = SmartTranslationProvider(mayura, sarvam)

        val res = smart.translate(
            apiKey = "k",
            text = "Hello",
            targetLanguageCode = "ur-IN", // Only in sarvam-translate:v1
            sourceLanguageCode = "auto",
            mode = TranslateMode.MODERN_COLLOQUIAL,
        )

        assertTrue(res is AppResult.Success)
        val sent = Json.parseToJsonElement(lastTranslateBody.get()).jsonObject
        assertEquals("sarvam-translate:v1", sent["model"]?.jsonPrimitive?.content)
        assertEquals("en-IN", sent["source_language_code"]?.jsonPrimitive?.content)
        assertEquals("formal", sent["mode"]?.jsonPrimitive?.content)
    }

    @Test
    fun `document translate executes all 6 steps with Azure BlockBlob header`() = runTest {
        val api = DocumentApi(
            baseUrl = baseUrl,
            pollDelayMs = 10L,
            maxPollAttempts = 5,
        )
        val res = api.translateDocumentBytes(
            apiKey = "doc-key",
            fileName = "invoice.pdf",
            bytes = byteArrayOf(1, 2, 3, 4),
            mimeType = "application/pdf",
            sourceLanguageCode = "en-IN",
            targetLanguageCode = "hi-IN",
        )

        assertTrue(res is AppResult.Success)
        val data = (res as AppResult.Success).value
        assertEquals("doc-tr-1", data.jobId)
        assertEquals("# अनुवादित दस्तावेज़", data.translatedContent)
        assertEquals("BlockBlob", blobHeader.get())
        assertTrue(liveStatusPolls.get() >= 2)
        assertTrue(exportStatusPolls.get() >= 2)
    }

    @Test
    fun `online services permissions default OFF and tools are not offline allowlisted`() {
        val servicePerms = ToolPermissions.all.filter { it.category == PermissionCategory.SERVICES }
        assertEquals(4, servicePerms.size)
        assertTrue(servicePerms.all { !it.defaultOn })
        assertFalse(OfflineToolAllowlist.isAllowed("translate_text"))
        assertFalse(OfflineToolAllowlist.isAllowed("translate_document"))
        assertTrue(TranslateLanguageCatalog.chunkText("word ".repeat(300), 500).all { it.length <= 500 })
    }
}
