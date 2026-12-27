package com.dristi.app.domain.translate

import com.dristi.app.core.error.AppResult

enum class TranslateMode(val wireValue: String) {
    FORMAL("formal"),
    CLASSIC_COLLOQUIAL("classic-colloquial"),
    MODERN_COLLOQUIAL("modern-colloquial"),
    CODE_MIXED("code-mixed"),
    ;

    companion object {
        fun fromWire(raw: String?): TranslateMode =
            entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: FORMAL
    }
}

data class TranslationResult(
    val translatedText: String,
    val sourceLanguageCode: String? = null,
    val targetLanguageCode: String,
    val modelUsed: String,
    val requestId: String? = null,
)

interface TranslationProvider {
    suspend fun translate(
        apiKey: String,
        text: String,
        targetLanguageCode: String,
        sourceLanguageCode: String = "auto",
        mode: TranslateMode = TranslateMode.FORMAL,
        roman: Boolean = false,
    ): AppResult<TranslationResult>
}

data class TranslateLanguageOption(
    val code: String,
    val displayName: String,
    val supportsMayura: Boolean,
)

object TranslateLanguageCatalog {
    val MAYURA_CODES: Set<String> = setOf(
        "bn-IN", "en-IN", "gu-IN", "hi-IN", "kn-IN",
        "ml-IN", "mr-IN", "od-IN", "pa-IN", "ta-IN", "te-IN",
    )

    val ALL_LANGUAGES: List<TranslateLanguageOption> = listOf(
        TranslateLanguageOption("en-IN", "English", true),
        TranslateLanguageOption("hi-IN", "Hindi (हिन्दी)", true),
        TranslateLanguageOption("bn-IN", "Bengali (বাংলা)", true),
        TranslateLanguageOption("gu-IN", "Gujarati (ગુજરાતી)", true),
        TranslateLanguageOption("kn-IN", "Kannada (ಕನ್ನಡ)", true),
        TranslateLanguageOption("ml-IN", "Malayalam (മലയാളം)", true),
        TranslateLanguageOption("mr-IN", "Marathi (मराठी)", true),
        TranslateLanguageOption("od-IN", "Odia (ଓଡ଼ିଆ)", true),
        TranslateLanguageOption("pa-IN", "Punjabi (ਪੰਜਾਬੀ)", true),
        TranslateLanguageOption("ta-IN", "Tamil (தமிழ்)", true),
        TranslateLanguageOption("te-IN", "Telugu (తెలుగు)", true),
        TranslateLanguageOption("as-IN", "Assamese (অসমীয়া)", false),
        TranslateLanguageOption("brx-IN", "Bodo", false),
        TranslateLanguageOption("doi-IN", "Dogri", false),
        TranslateLanguageOption("kok-IN", "Konkani", false),
        TranslateLanguageOption("ks-IN", "Kashmiri", false),
        TranslateLanguageOption("mai-IN", "Maithili", false),
        TranslateLanguageOption("mni-IN", "Manipuri", false),
        TranslateLanguageOption("ne-IN", "Nepali", false),
        TranslateLanguageOption("sa-IN", "Sanskrit", false),
        TranslateLanguageOption("sat-IN", "Santali", false),
        TranslateLanguageOption("sd-IN", "Sindhi", false),
        TranslateLanguageOption("ur-IN", "Urdu (اردو)", false),
    )

    fun displayNameFor(code: String): String =
        ALL_LANGUAGES.firstOrNull { it.code.equals(code, ignoreCase = true) }?.displayName ?: code

    /**
     * Splits text into chunks of at most [maxChars], preferring paragraph, sentence, or whitespace breaks.
     */
    fun chunkText(text: String, maxChars: Int): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        var start = 0
        while (start < trimmed.length) {
            val end = (start + maxChars).coerceAtMost(trimmed.length)
            if (end == trimmed.length) {
                val tail = trimmed.substring(start, end).trim()
                if (tail.isNotEmpty()) chunks += tail
                break
            }
            val window = trimmed.substring(start, end)
            val splitOffset = listOf(
                window.lastIndexOf("\n\n"),
                window.lastIndexOf('\n'),
                window.lastIndexOf(". "),
                window.lastIndexOf('।'),
                window.lastIndexOf(' '),
            ).firstOrNull { it >= maxChars / 3 }

            val cut = if (splitOffset != null) start + splitOffset + 1 else end
            val piece = trimmed.substring(start, cut).trim()
            if (piece.isNotEmpty()) chunks += piece
            start = cut
        }
        return chunks
    }
}
