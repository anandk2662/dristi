package com.dristi.app.domain.content

import com.dristi.app.core.error.AppResult
import java.io.File

data class DubJobResult(
    val jobId: String,
    val targetLanguage: String,
    val downloadUrl: String,
    val savedFilePath: String? = null,
)

/**
 * Provider seam for Sarvam Content Studio audio/video dubbing.
 */
interface DubbingClient {
    suspend fun dubMedia(
        apiKey: String,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        sourceLanguageCode: String,
        targetLanguageCode: String,
        destinationFile: File? = null,
    ): AppResult<DubJobResult>
}
