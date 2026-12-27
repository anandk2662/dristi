package com.dristi.app.data.documents

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class DocumentJobSubmission(
    val jobId: String,
)

data class DocumentJobStatus(
    val jobId: String,
    val status: String,
    val error: String? = null,
    val pageCount: Int? = null,
) {
    val isTerminalSuccess: Boolean
        get() = status.equals("completed", ignoreCase = true) ||
            status.equals("partially_completed", ignoreCase = true)

    val isTerminalFailure: Boolean
        get() = status.equals("failed", ignoreCase = true) ||
            status.equals("rejected", ignoreCase = true)
}

data class DocumentParseResult(
    val jobId: String,
    val markdown: String,
    val pageCount: Int? = null,
)

data class DocumentExtractResult(
    val jobId: String,
    val extractedJson: String,
)

data class DocumentTranslateResult(
    val jobId: String,
    val targetLanguage: String,
    val translatedContent: String,
    val downloadUrl: String? = null,
)

/**
 * Ktor client for Sarvam Document AI REST endpoints (`docs.sarvam.ai`).
 *
 * Important verified API contract details:
 * - Auth header: `api-subscription-key`
 * - Parse multipart field `output_format` MUST be `"md"` (NOT `"markdown"`, which returns HTTP 400).
 * - Language field MUST be `"language"` (NOT `"language_code"`).
 */
class DocumentApi(
    private val httpClient: HttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val pollDelayMs: Long = DEFAULT_POLL_DELAY_MS,
    private val maxPollAttempts: Int = DEFAULT_MAX_POLL_ATTEMPTS,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun submitParseJob(
        apiKey: String,
        file: File,
        mimeType: String,
        language: String,
        outputFormat: String = OUTPUT_FORMAT_MD,
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val bytes = readFileSafely(file) ?: return AppResult.Failure(
            AppError.BadRequest("Document file is missing, unreadable, or empty"),
        )
        return submitParseBytes(
            apiKey = apiKey,
            fileName = file.name,
            bytes = bytes,
            mimeType = mimeType,
            language = language,
            outputFormat = outputFormat,
            idempotencyKey = idempotencyKey,
        )
    }

    suspend fun submitParseBytes(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        language: String,
        outputFormat: String = OUTPUT_FORMAT_MD,
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Document file is empty"))
        val safeLang = DocumentAiCatalog.normalizeDocLanguage(language)
        val safeFormat = DocumentParseFormat.fromWire(outputFormat).wireValue

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/doc-ai/v1/job/parse",
                formData = formData {
                    append("language", safeLang)
                    // Sarvam Document AI requires output_format to be "md", "html", or "json"
                    // (sending "markdown" returns HTTP 400).
                    append("output_format", safeFormat)
                    append(
                        "file",
                        bytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
                if (!idempotencyKey.isNullOrBlank()) {
                    header(IDEMPOTENCY_HEADER, idempotencyKey)
                }
            }
            handleJobSubmissionResponse(response)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Document upload failed"))
        }
    }

    suspend fun submitExtractJob(
        apiKey: String,
        file: File,
        mimeType: String,
        language: String,
        schemaJson: String,
        outputFormat: String = "json",
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val bytes = readFileSafely(file) ?: return AppResult.Failure(
            AppError.BadRequest("Document file is missing, unreadable, or empty"),
        )
        return submitExtractBytes(
            apiKey = apiKey,
            fileName = file.name,
            bytes = bytes,
            mimeType = mimeType,
            language = language,
            schemaJson = schemaJson,
            outputFormat = outputFormat,
            idempotencyKey = idempotencyKey,
        )
    }

    suspend fun submitExtractBytes(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        language: String,
        schemaJson: String,
        outputFormat: String = "json",
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Document file is empty"))
        val safeLang = DocumentAiCatalog.normalizeDocLanguage(language)
        val safeFormat = DocumentExtractFormat.fromWire(outputFormat).wireValue

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/doc-ai/v1/job/extract",
                formData = formData {
                    append("language", safeLang)
                    append("schema", schemaJson)
                    append("output_format", safeFormat)
                    append(
                        "file",
                        bytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
                if (!idempotencyKey.isNullOrBlank()) {
                    header(IDEMPOTENCY_HEADER, idempotencyKey)
                }
            }
            handleJobSubmissionResponse(response)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Document extract upload failed"))
        }
    }

    suspend fun submitClassifyJob(
        apiKey: String,
        file: File,
        mimeType: String,
        categories: List<DocumentClassifyCategory>,
        unmatchedBehavior: String = "suggest_type",
        maxPages: Int? = null,
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val bytes = readFileSafely(file) ?: return AppResult.Failure(
            AppError.BadRequest("Document file is missing, unreadable, or empty"),
        )
        return submitClassifyBytes(
            apiKey = apiKey,
            fileName = file.name,
            bytes = bytes,
            mimeType = mimeType,
            categories = categories,
            unmatchedBehavior = unmatchedBehavior,
            maxPages = maxPages,
            idempotencyKey = idempotencyKey,
        )
    }

    suspend fun submitClassifyBytes(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        categories: List<DocumentClassifyCategory>,
        unmatchedBehavior: String = "suggest_type",
        maxPages: Int? = null,
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Document file is empty"))

        val requestPayload = buildJsonObject {
            put(
                "config",
                buildJsonObject {
                    put(
                        "categories",
                        buildJsonArray {
                            categories.filter { it.type.isNotBlank() }.forEach { cat ->
                                addJsonObject {
                                    put("type", cat.type.trim())
                                    if (cat.description.isNotBlank()) {
                                        put("description", cat.description.trim())
                                    }
                                }
                            }
                        },
                    )
                    put("unmatched_behavior", unmatchedBehavior)
                },
            )
            if (maxPages != null && maxPages > 0) {
                put("max_pages", maxPages)
            }
        }.toString()

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/doc-ai/v1/job/classify",
                formData = formData {
                    append("request", requestPayload)
                    append(
                        "file",
                        bytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
                if (!idempotencyKey.isNullOrBlank()) {
                    header(IDEMPOTENCY_HEADER, idempotencyKey)
                }
            }
            handleJobSubmissionResponse(response)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Document classify upload failed"))
        }
    }

    suspend fun submitSplitJob(
        apiKey: String,
        file: File,
        mimeType: String,
        categories: List<String> = emptyList(),
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val bytes = readFileSafely(file) ?: return AppResult.Failure(
            AppError.BadRequest("Document file is missing, unreadable, or empty"),
        )
        return submitSplitBytes(
            apiKey = apiKey,
            fileName = file.name,
            bytes = bytes,
            mimeType = mimeType,
            categories = categories,
            idempotencyKey = idempotencyKey,
        )
    }

    suspend fun submitSplitBytes(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        categories: List<String> = emptyList(),
        idempotencyKey: String? = null,
    ): AppResult<DocumentJobSubmission> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Document file is empty"))

        val requestPayload = buildJsonObject {
            put(
                "config",
                buildJsonObject {
                    val cleanCats = categories.map { it.trim() }.filter { it.isNotEmpty() }
                    if (cleanCats.isNotEmpty()) {
                        put(
                            "categories",
                            buildJsonArray {
                                cleanCats.forEach { name ->
                                    addJsonObject { put("type", name) }
                                }
                            },
                        )
                    }
                },
            )
        }.toString()

        return try {
            val response = httpClient.submitFormWithBinaryData(
                url = "$baseUrl/doc-ai/v1/job/split",
                formData = formData {
                    append("request", requestPayload)
                    append(
                        "file",
                        bytes,
                        Headers.build {
                            append(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                            append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                        },
                    )
                },
            ) {
                header(AUTH_HEADER, key)
                if (!idempotencyKey.isNullOrBlank()) {
                    header(IDEMPOTENCY_HEADER, idempotencyKey)
                }
            }
            handleJobSubmissionResponse(response)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Document split upload failed"))
        }
    }

    suspend fun getJobStatus(
        apiKey: String,
        jobId: String,
    ): AppResult<DocumentJobStatus> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val safeJobId = jobId.trim()
        if (safeJobId.isEmpty()) return AppResult.Failure(AppError.BadRequest("Missing job_id"))
        val encodedId = java.net.URLEncoder.encode(safeJobId, "UTF-8")
        return try {
            val response = httpClient.get("$baseUrl/doc-ai/v1/job/$encodedId/status") {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status != HttpStatusCode.OK && response.status != HttpStatusCode.Accepted) {
                return AppResult.Failure(mapHttpError(response.status.value, body))
            }
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return AppResult.Failure(AppError.MalformedResponse("Invalid status JSON"))
            val status = obj["status"]?.jsonPrimitive?.contentOrNull
                ?: obj["job_state"]?.jsonPrimitive?.contentOrNull
                ?: "processing"
            val error = obj["error"]?.jsonPrimitive?.contentOrNull
                ?: obj["message"]?.jsonPrimitive?.contentOrNull
            val pages = obj["page_count"]?.jsonPrimitive?.intOrNull
                ?: obj["total_pages"]?.jsonPrimitive?.intOrNull
            AppResult.Success(
                DocumentJobStatus(
                    jobId = safeJobId,
                    status = status,
                    error = error,
                    pageCount = pages,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Status check failed"))
        }
    }

    suspend fun getJobResults(
        apiKey: String,
        jobId: String,
    ): AppResult<String> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        val safeJobId = jobId.trim()
        if (safeJobId.isEmpty()) return AppResult.Failure(AppError.BadRequest("Missing job_id"))
        val encodedId = java.net.URLEncoder.encode(safeJobId, "UTF-8")
        return try {
            val response = httpClient.get("$baseUrl/doc-ai/v1/job/$encodedId/results") {
                header(AUTH_HEADER, key)
            }
            val body = response.bodyAsText()
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Failure(mapHttpError(response.status.value, body))
            }
            AppResult.Success(body)
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Failed to fetch results"))
        }
    }

    private fun readFileSafely(file: File): ByteArray? = try {
        if (!file.exists() || !file.isFile || file.length() <= 0L) null else file.readBytes()
    } catch (_: Exception) {
        null
    }

    suspend fun pollUntilTerminal(
        apiKey: String,
        jobId: String,
        onStatus: suspend (DocumentJobStatus) -> Unit = {},
    ): AppResult<DocumentJobStatus> {
        repeat(maxPollAttempts) { attempt ->
            when (val statusRes = getJobStatus(apiKey, jobId)) {
                is AppResult.Failure -> return statusRes
                is AppResult.Success -> {
                    val status = statusRes.value
                    onStatus(status)
                    if (status.isTerminalSuccess) return AppResult.Success(status)
                    if (status.isTerminalFailure) {
                        return AppResult.Failure(
                            AppError.ServerError(
                                status = 500,
                                requestId = status.error ?: "Document job ${status.status}",
                            ),
                        )
                    }
                }
            }
            // Mild backoff from pollDelayMs up to 5 s.
            val delayForAttempt = (pollDelayMs + attempt * 250L).coerceAtMost(5_000L)
            if (delayForAttempt > 0L) delay(delayForAttempt)
        }
        return AppResult.Failure(AppError.Timeout)
    }

    fun extractMarkdownFromResults(rawJson: String): Pair<String, Int?> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return rawJson to null
        if (root is JsonObject) {
            val usagePages = (root["usage"] as? JsonObject)
                ?.get("pages_processed")?.jsonPrimitive?.intOrNull
                ?: (root["usage"] as? JsonObject)?.get("pages_total")?.jsonPrimitive?.intOrNull
            val directMd = root["markdown"]?.jsonPrimitive?.contentOrNull
                ?: root["html"]?.jsonPrimitive?.contentOrNull
                ?: root["content"]?.jsonPrimitive?.contentOrNull
                ?: root["text"]?.jsonPrimitive?.contentOrNull
            val pageCount = root["page_count"]?.jsonPrimitive?.intOrNull
                ?: usagePages
                ?: (root["pages"] as? JsonArray)?.size
            if (!directMd.isNullOrBlank()) {
                return directMd to pageCount
            }

            // Standard /doc-ai/v1/job/parse shape: documents[].pages[]
            val docsArray = root["documents"] as? JsonArray
            if (docsArray != null && docsArray.isNotEmpty()) {
                val docSections = mutableListOf<String>()
                var totalPages = 0
                for (docEl in docsArray) {
                    val docObj = docEl as? JsonObject ?: continue
                    val pages = docObj["pages"] as? JsonArray
                    if (pages != null) {
                        totalPages += pages.size
                        for (pageEl in pages) {
                            val pageObj = pageEl as? JsonObject ?: continue
                            val pageText = extractPageText(pageObj)
                            if (pageText.isNotBlank()) docSections += pageText
                        }
                    } else {
                        val docText = docObj["markdown"]?.jsonPrimitive?.contentOrNull
                            ?: docObj["html"]?.jsonPrimitive?.contentOrNull
                            ?: docObj["content"]?.jsonPrimitive?.contentOrNull
                            ?: docObj["text"]?.jsonPrimitive?.contentOrNull
                        if (!docText.isNullOrBlank()) docSections += docText
                    }
                }
                if (docSections.isNotEmpty()) {
                    return docSections.joinToString("\n\n---\n\n") to
                        (totalPages.takeIf { it > 0 } ?: pageCount)
                }
            }

            val pagesArray = root["pages"] as? JsonArray
            if (pagesArray != null) {
                val joined = pagesArray.mapNotNull { pageEl ->
                    val pageObj = pageEl as? JsonObject ?: return@mapNotNull null
                    extractPageText(pageObj).takeIf { it.isNotBlank() }
                }.joinToString("\n\n---\n\n")
                if (joined.isNotBlank()) {
                    return joined to pagesArray.size
                }
            }
            val resultObj = root["result"] ?: root["data"]
            if (resultObj is JsonObject) {
                val nested = extractMarkdownFromResults(resultObj.toString())
                if (nested.first.isNotBlank()) return nested
            }
            return rawJson to pageCount
        }
        return rawJson to null
    }

    private fun extractPageText(pageObj: JsonObject): String {
        val direct = pageObj["markdown"]?.jsonPrimitive?.contentOrNull
            ?: pageObj["html"]?.jsonPrimitive?.contentOrNull
            ?: pageObj["content"]?.jsonPrimitive?.contentOrNull
            ?: pageObj["text"]?.jsonPrimitive?.contentOrNull
        if (!direct.isNullOrBlank()) return direct

        val blocks = pageObj["blocks"] as? JsonArray ?: return ""
        return blocks.mapNotNull { blockEl ->
            val b = blockEl as? JsonObject ?: return@mapNotNull null
            b["text"]?.jsonPrimitive?.contentOrNull
                ?: b["content"]?.jsonPrimitive?.contentOrNull
                ?: b["markdown"]?.jsonPrimitive?.contentOrNull
        }.joinToString("\n\n")
    }

    fun parseExtractedFields(rawJson: String): List<ExtractedFieldSummary> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val resultObj = (root["result"] as? JsonObject) ?: root
        val annotationsObj = root["annotations"] as? JsonObject
        return resultObj.entries.map { (key, valueEl) ->
            val valueText = when (valueEl) {
                is JsonNull -> "—"
                is JsonObject, is JsonArray -> valueEl.toString()
                else -> valueEl.jsonPrimitive.contentOrNull ?: valueEl.toString()
            }
            val ann = annotationsObj?.get(key) as? JsonObject
            val confidence = ann?.get("confidence")?.jsonPrimitive?.doubleOrNull
            val pageNum = (ann?.get("sources") as? JsonArray)
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.get("page_num")?.jsonPrimitive?.intOrNull
            ExtractedFieldSummary(
                key = key,
                value = valueText,
                confidence = confidence,
                pageNum = pageNum,
            )
        }
    }

    fun parseClassifyResult(rawJson: String): ClassifyResultSummary? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null
        val res = (root["result"] as? JsonObject) ?: root
        return ClassifyResultSummary(
            type = res["type"]?.jsonPrimitive?.contentOrNull,
            status = res["classification_status"]?.jsonPrimitive?.contentOrNull ?: "unknown",
            confidence = res["confidence"]?.jsonPrimitive?.doubleOrNull,
            reasoning = res["reasoning"]?.jsonPrimitive?.contentOrNull,
            reviewRequired = res["review_required"]?.jsonPrimitive?.booleanOrNull ?: false,
            suggestType = res["suggest_type"]?.jsonPrimitive?.contentOrNull,
        )
    }

    fun parseSplitResult(rawJson: String): List<SplitSegmentSummary> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val segments = (root["result"] as? JsonObject)?.get("documents") as? JsonArray
            ?: (root["result"] as? JsonObject)?.get("segments") as? JsonArray
            ?: root["documents"] as? JsonArray
            ?: root["segments"] as? JsonArray
            ?: (root["result"] as? JsonArray)
            ?: return emptyList()

        return segments.mapIndexedNotNull { idx, el ->
            val obj = el as? JsonObject ?: return@mapIndexedNotNull null
            val pagesEl = obj["pages"]
            val pagesStr = when (pagesEl) {
                is JsonArray -> pagesEl.mapNotNull { p -> p.jsonPrimitive.contentOrNull }.joinToString(", ")
                null -> obj["page_range"]?.jsonPrimitive?.contentOrNull ?: "?"
                else -> pagesEl.jsonPrimitive.contentOrNull ?: "?"
            }
            SplitSegmentSummary(
                index = idx + 1,
                type = obj["type"]?.jsonPrimitive?.contentOrNull
                    ?: obj["category"]?.jsonPrimitive?.contentOrNull,
                pages = pagesStr,
                documentRef = obj["document_ref"]?.jsonPrimitive?.contentOrNull,
                reviewRequired = obj["review_required"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }

    /**
     * Verified 6-step async Sarvam Document AI Translate pipeline:
     * 1. POST `/translate/document/jobs` -> `{ job_id, upload_url }`
     * 2. PUT `<upload_url>` with `Content-Type` and `x-ms-blob-type: BlockBlob`
     * 3. POST `/translate/document/jobs/{job_id}/start`
     * 4. Poll GET `/translate/document/jobs/{job_id}/live-status` until `translations[].state == "Completed"`
     * 5. POST `/translate/document/jobs/{job_id}/export?lang={code}&format={fmt}`
     * 6. Poll GET `/translate/document/jobs/{job_id}/export/status` until `export_state == "Completed"` -> download URL
     */
    suspend fun translateDocumentBytes(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        sourceLanguageCode: String,
        targetLanguageCode: String,
        exportFormat: String? = null,
    ): AppResult<DocumentTranslateResult> {
        val key = apiKey.trim()
        if (key.isEmpty()) return AppResult.Failure(AppError.MissingKey)
        if (bytes.isEmpty()) return AppResult.Failure(AppError.BadRequest("Document file is empty."))
        val safeTarget = targetLanguageCode.trim()
        if (safeTarget.isEmpty()) return AppResult.Failure(AppError.BadRequest("Target language is required."))
        val safeSource = sourceLanguageCode.trim().ifEmpty { "en-IN" }
        val lowerName = fileName.lowercase()
        val resolvedFormat = exportFormat?.trim()?.takeIf { it.isNotEmpty() }
            ?: when {
                lowerName.endsWith(".md") || lowerName.endsWith(".markdown") -> "md"
                else -> "txt"
            }

        return try {
            // Step 1: Create translation job
            val createBody = buildJsonObject {
                put("source_language_code", safeSource)
                put(
                    "target_language_codes",
                    buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(safeTarget)) },
                )
                put("original_filename", fileName.ifBlank { "document.pdf" })
            }.toString()

            val createResp = httpClient.post("$baseUrl/translate/document/jobs") {
                header(AUTH_HEADER, key)
                contentType(ContentType.Application.Json)
                setBody(createBody)
            }
            val createText = createResp.bodyAsText()
            if (createResp.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(createResp.status.value, createText))
            }
            val createJson = json.parseToJsonElement(createText).jsonObject
            val jobId = createJson["job_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val uploadUrl = createJson["upload_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (jobId.isEmpty() || uploadUrl.isEmpty()) {
                return AppResult.Failure(AppError.MalformedResponse("Missing job_id or upload_url from translate job"))
            }

            // Step 2: Upload raw document bytes to Azure Blob SAS upload_url
            val putResp = httpClient.put(uploadUrl) {
                header(HttpHeaders.ContentType, mimeType.ifBlank { "application/octet-stream" })
                header("x-ms-blob-type", "BlockBlob")
                setBody(bytes)
            }
            if (putResp.status.value !in 200..299) {
                return AppResult.Failure(
                    AppError.ServerError(putResp.status.value, "Failed uploading document to translation storage"),
                )
            }

            // Step 3: Start job
            val startResp = httpClient.post("$baseUrl/translate/document/jobs/$jobId/start") {
                header(AUTH_HEADER, key)
            }
            if (startResp.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(startResp.status.value, startResp.bodyAsText()))
            }

            // Step 4: Poll live-status until translations[].state == "Completed" (per target_language_code)
            var translationCompleted = false
            for (attempt in 0 until maxPollAttempts) {
                val statusResp = httpClient.get("$baseUrl/translate/document/jobs/$jobId/live-status") {
                    header(AUTH_HEADER, key)
                }
                val statusText = statusResp.bodyAsText()
                if (statusResp.status.value !in 200..299) {
                    return AppResult.Failure(mapHttpError(statusResp.status.value, statusText))
                }
                val statusJson = json.parseToJsonElement(statusText).jsonObject
                val jobState = statusJson["job_state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val translations = statusJson["translations"] as? JsonArray
                val targetEntry = translations?.firstOrNull { el ->
                    val obj = el as? JsonObject ?: return@firstOrNull false
                    val lang = obj["target_language_code"]?.jsonPrimitive?.contentOrNull
                        ?: obj["language_code"]?.jsonPrimitive?.contentOrNull
                        ?: obj["lang"]?.jsonPrimitive?.contentOrNull
                    lang == null || lang.equals(safeTarget, ignoreCase = true)
                } as? JsonObject
                val targetState = targetEntry?.get("state")?.jsonPrimitive?.contentOrNull.orEmpty()

                if (targetState.equals("Completed", ignoreCase = true) ||
                    (translations == null &&
                        (jobState.equals("Completed", ignoreCase = true) ||
                            jobState.equals("PartiallyCompleted", ignoreCase = true)))
                ) {
                    translationCompleted = true
                    break
                }
                if (targetState.equals("Failed", ignoreCase = true) ||
                    jobState.equals("Failed", ignoreCase = true) ||
                    (jobState.equals("PartiallyCompleted", ignoreCase = true) &&
                        !targetState.equals("Running", ignoreCase = true) &&
                        !targetState.equals("Pending", ignoreCase = true))
                ) {
                    return AppResult.Failure(AppError.ServerError(500, "Document translation job failed"))
                }
                if (attempt < maxPollAttempts - 1 && pollDelayMs > 0L) delay(pollDelayMs)
            }
            if (!translationCompleted) {
                return AppResult.Failure(AppError.Timeout)
            }

            // Step 5: Request export (PDF supports pdf/docx/html/txt/epub; MD/TXT keep native format)
            val exportResp = httpClient.post(
                "$baseUrl/translate/document/jobs/$jobId/export?lang=$safeTarget&format=$resolvedFormat",
            ) {
                header(AUTH_HEADER, key)
            }
            if (exportResp.status.value !in 200..299) {
                return AppResult.Failure(mapHttpError(exportResp.status.value, exportResp.bodyAsText()))
            }

            // Step 6: Poll export/status and download output
            var downloadUrl: String? = null
            for (attempt in 0 until maxPollAttempts) {
                val exportStatusResp = httpClient.get("$baseUrl/translate/document/jobs/$jobId/export/status?lang=$safeTarget") {
                    header(AUTH_HEADER, key)
                }
                val exportStatusText = exportStatusResp.bodyAsText()
                if (exportStatusResp.status.value !in 200..299) {
                    return AppResult.Failure(mapHttpError(exportStatusResp.status.value, exportStatusText))
                }
                val exportStatusJson = json.parseToJsonElement(exportStatusText).jsonObject
                val exportState = exportStatusJson["export_state"]?.jsonPrimitive?.contentOrNull
                    ?: exportStatusJson["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (exportState.equals("Completed", ignoreCase = true)) {
                    downloadUrl = exportStatusJson["download_url"]?.jsonPrimitive?.contentOrNull
                    break
                }
                if (exportState.equals("Failed", ignoreCase = true)) {
                    return AppResult.Failure(AppError.ServerError(500, "Document translation export failed"))
                }
                if (attempt < maxPollAttempts - 1 && pollDelayMs > 0L) delay(pollDelayMs)
            }
            val resolvedUrl = downloadUrl?.takeIf { it.isNotBlank() }
                ?: return AppResult.Failure(AppError.Timeout)

            val downloaded = httpClient.get(resolvedUrl)
            if (downloaded.status.value !in 200..299) {
                return AppResult.Failure(AppError.ServerError(downloaded.status.value, "Failed downloading translated document"))
            }
            val content = downloaded.bodyAsText()
            AppResult.Success(
                DocumentTranslateResult(
                    jobId = jobId,
                    targetLanguage = safeTarget,
                    translatedContent = content,
                    downloadUrl = resolvedUrl,
                ),
            )
        } catch (e: Exception) {
            AppResult.Failure(AppError.NetworkUnavailable(e.message ?: "Document translate failed"))
        }
    }

    private suspend fun handleJobSubmissionResponse(response: HttpResponse): AppResult<DocumentJobSubmission> {
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            return AppResult.Failure(mapHttpError(response.status.value, body))
        }
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return AppResult.Failure(AppError.MalformedResponse("Invalid submit response JSON"))
        val jobId = obj["job_id"]?.jsonPrimitive?.contentOrNull
            ?: obj["id"]?.jsonPrimitive?.contentOrNull
            ?: return AppResult.Failure(AppError.MalformedResponse("Response missing job_id"))
        return AppResult.Success(DocumentJobSubmission(jobId = jobId))
    }

    private fun mapHttpError(status: Int, body: String): AppError = when (status) {
        409 -> AppError.ServerError(409, "Results are not ready yet — please retry shortly.")
        else -> com.dristi.app.core.error.SarvamErrorParser.mapHttpError(status, body)
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.sarvam.ai"
        const val AUTH_HEADER = "api-subscription-key"
        const val IDEMPOTENCY_HEADER = "Idempotency-Key"
        const val OUTPUT_FORMAT_MD = "md"
        const val DEFAULT_POLL_DELAY_MS = 2_500L
        const val DEFAULT_MAX_POLL_ATTEMPTS = 40

        fun defaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 20_000L
                requestTimeoutMillis = 60_000L
                socketTimeoutMillis = 60_000L
            }
        }
    }
}
