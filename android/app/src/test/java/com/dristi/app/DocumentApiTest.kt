package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.DocumentAiCatalog
import com.dristi.app.data.documents.DocumentApi
import com.dristi.app.data.documents.DocumentClassifyCategory
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DocumentApiTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    private val capturedAuth = AtomicReference<String?>()
    private val capturedIdempotency = AtomicReference<String?>()
    private val capturedMultipart = AtomicReference<String>("")
    private val statusCallCount = AtomicInteger(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/doc-ai/v1/job/parse") { ex ->
            capturedAuth.set(ex.requestHeaders.getFirst("api-subscription-key"))
            capturedIdempotency.set(ex.requestHeaders.getFirst("Idempotency-Key"))
            val body = ex.requestBody.readBytes().decodeToString()
            capturedMultipart.set(body)
            val resp = """{"job_id":"job-123"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/job-123/status") { ex ->
            val n = statusCallCount.incrementAndGet()
            val statusJson = if (n < 2) {
                """{"status":"processing"}"""
            } else {
                """{"status":"completed","page_count":2}"""
            }
            val resp = statusJson.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/job-123/results") { ex ->
            val resp = """{"pages":[{"markdown":"# Page 1"},{"markdown":"Page 2"}]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/bad/status") { ex ->
            val resp = """{"message":"invalid api key"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(401, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/quota/status") { ex ->
            val resp = """{"message":"insufficient credits"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(402, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/classify") { ex ->
            capturedMultipart.set(ex.requestBody.readBytes().decodeToString())
            val resp = """{"job_id":"cls-1"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.createContext("/doc-ai/v1/job/split") { ex ->
            capturedMultipart.set(ex.requestBody.readBytes().decodeToString())
            val resp = """{"job_id":"spl-1"}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(202, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `submitParseBytes sends verified contract fields and headers`() = runTest {
        val api = DocumentApi(baseUrl = baseUrl, pollDelayMs = 0L, maxPollAttempts = 5)
        val res = api.submitParseBytes(
            apiKey = "test-key",
            fileName = "invoice.jpg",
            bytes = byteArrayOf(1, 2, 3),
            mimeType = "image/jpeg",
            language = "hi-IN",
            idempotencyKey = "idem-1",
        )
        assertTrue(res is AppResult.Success)
        assertEquals("job-123", (res as AppResult.Success).value.jobId)
        assertEquals("test-key", capturedAuth.get())
        assertEquals("idem-1", capturedIdempotency.get())

        val body = capturedMultipart.get()
        assertTrue("Expected output_format=md part", body.contains("name=\"output_format\"") && body.contains("\r\n\r\nmd\r\n"))
        assertTrue("Must NOT send 'markdown'", !body.contains("\r\n\r\nmarkdown\r\n"))
        assertTrue("Expected language=hi-IN part", body.contains("name=\"language\"") && body.contains("\r\n\r\nhi-IN\r\n"))
    }

    @Test
    fun `pollUntilTerminal and extractMarkdownFromResults work end to end`() = runTest {
        val api = DocumentApi(baseUrl = baseUrl, pollDelayMs = 0L, maxPollAttempts = 5)
        val polled = api.pollUntilTerminal("test-key", "job-123")
        assertTrue(polled is AppResult.Success)
        assertEquals(2, (polled as AppResult.Success).value.pageCount)

        val results = api.getJobResults("test-key", "job-123")
        assertTrue(results is AppResult.Success)
        val (md, pages) = api.extractMarkdownFromResults((results as AppResult.Success).value)
        assertEquals(2, pages)
        assertEquals("# Page 1\n\n---\n\nPage 2", md)
    }

    @Test
    fun `http errors map cleanly to AppError`() = runTest {
        val api = DocumentApi(baseUrl = baseUrl, pollDelayMs = 0L, maxPollAttempts = 2)
        val authErr = api.getJobStatus("bad-key", "bad")
        assertTrue(authErr is AppResult.Failure && authErr.error is AppError.InvalidKey)

        val quotaErr = api.getJobStatus("key", "quota")
        assertTrue(quotaErr is AppResult.Failure && quotaErr.error is AppError.InsufficientCredits)
    }

    @Test
    fun `classify and split submit request json properly`() = runTest {
        val api = DocumentApi(baseUrl = baseUrl, pollDelayMs = 0L, maxPollAttempts = 2)
        val cls = api.submitClassifyBytes(
            apiKey = "test-key",
            fileName = "bill.pdf",
            bytes = byteArrayOf(1, 2, 3),
            mimeType = "application/pdf",
            categories = listOf(DocumentClassifyCategory("Invoice", "Vendor bill")),
            maxPages = 2,
        )
        assertTrue(cls is AppResult.Success && cls.value.jobId == "cls-1")
        assertTrue(capturedMultipart.get().contains("\"type\":\"Invoice\""))

        val spl = api.submitSplitBytes(
            apiKey = "test-key",
            fileName = "bundle.pdf",
            bytes = byteArrayOf(1, 2, 3),
            mimeType = "application/pdf",
            categories = listOf("Invoice", "Receipt"),
        )
        assertTrue(spl is AppResult.Success && spl.value.jobId == "spl-1")
        assertTrue(capturedMultipart.get().contains("\"type\":\"Receipt\""))
    }

    @Test
    fun `parses documents pages blocks, extract annotations, classify, and split results`() {
        val api = DocumentApi(baseUrl = baseUrl)
        val docParseJson = """
            {"usage":{"pages_processed":2},"documents":[{"pages":[{"blocks":[{"text":"Alpha"}]},{"markdown":"Beta"}]}]}
        """.trimIndent()
        val (md, pages) = api.extractMarkdownFromResults(docParseJson)
        assertEquals(2, pages)
        assertEquals("Alpha\n\n---\n\nBeta", md)

        val extractJson = """
            {"result":{"total_amount":"1200"},"annotations":{"total_amount":{"confidence":0.94,"sources":[{"page_num":1}]}}}
        """.trimIndent()
        val fields = api.parseExtractedFields(extractJson)
        assertEquals(1, fields.size)
        assertEquals("1200", fields[0].value)
        assertEquals(0.94, fields[0].confidence ?: 0.0, 0.001)
        assertEquals(1, fields[0].pageNum)

        val classifyJson = """
            {"result":{"type":"Invoice","classification_status":"matched","confidence":0.98,"reasoning":"GST bill","review_required":false}}
        """.trimIndent()
        val cls = api.parseClassifyResult(classifyJson)
        assertEquals("Invoice", cls?.type)
        assertEquals("matched", cls?.status)

        val splitJson = """
            {"result":{"documents":[{"type":"Invoice","pages":[1,2],"document_ref":"ref-1","review_required":true}]}}
        """.trimIndent()
        val segs = api.parseSplitResult(splitJson)
        assertEquals(1, segs.size)
        assertEquals("1, 2", segs[0].pages)
        assertEquals("ref-1", segs[0].documentRef)

        assertEquals("od-IN", DocumentAiCatalog.normalizeDocLanguage("or-IN"))
        assertEquals(23, DocumentAiCatalog.SUPPORTED_LANGUAGES.size)
    }
}
