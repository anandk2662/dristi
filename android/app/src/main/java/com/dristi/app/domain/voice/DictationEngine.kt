package com.dristi.app.domain.voice

import com.dristi.app.core.error.AppResult

data class DictationResult(
    val text: String,
    val rawTranscript: String = text,
    val languageCode: String? = null,
    val degraded: Boolean = false,
    val outputJson: String? = null,
    val requestId: String? = null,
)

enum class DictateMode(val wireValue: String) {
    TRANSCRIBE("transcribe"),
    CODEMIX("codemix"),
    TRANSLIT("translit"),
    VERBATIM("verbatim"),
}

interface DictationEngine {
    suspend fun transcribeClip(
        apiKey: String,
        audioBytes: ByteArray,
        fileName: String = "dictation.wav",
        mimeType: String = "audio/wav",
        languageCode: String = "auto",
        mode: DictateMode = DictateMode.TRANSCRIBE,
        outputRules: String? = null,
    ): AppResult<DictationResult>
}
