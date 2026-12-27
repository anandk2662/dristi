package com.dristi.app.data.documents

data class DocumentLanguageOption(
    val code: String,
    val label: String,
)

enum class DocumentParseFormat(val wireValue: String, val displayLabel: String) {
    MD("md", "Markdown"),
    HTML("html", "HTML"),
    JSON("json", "JSON"),
    ;

    companion object {
        fun fromWire(value: String?): DocumentParseFormat =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: MD
    }
}

enum class DocumentExtractFormat(val wireValue: String, val displayLabel: String) {
    JSON("json", "JSON"),
    CSV("csv", "CSV"),
    XLSX("xlsx", "XLSX"),
    ;

    companion object {
        fun fromWire(value: String?): DocumentExtractFormat =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: JSON
    }
}

data class DocumentSchemaPreset(
    val id: String,
    val label: String,
    val schemaJson: String,
)

data class DocumentClassifyCategory(
    val type: String,
    val description: String = "",
)

data class ClassifyResultSummary(
    val type: String?,
    val status: String,
    val confidence: Double?,
    val reasoning: String?,
    val reviewRequired: Boolean,
    val suggestType: String?,
)

data class SplitSegmentSummary(
    val index: Int,
    val type: String?,
    val pages: String,
    val documentRef: String?,
    val reviewRequired: Boolean,
)

data class ExtractedFieldSummary(
    val key: String,
    val value: String,
    val confidence: Double? = null,
    val pageNum: Int? = null,
)

object DocumentAiCatalog {
    /**
     * All 23 officially supported Sarvam Document AI (`sarvam-vision` / `/doc-ai/v1`) languages:
     * 22 constitutionally recognized Indian languages + Indian English (`docs.sarvam.ai`).
     * Note: Odia uses `od-IN` for Document AI.
     */
    val SUPPORTED_LANGUAGES: List<DocumentLanguageOption> = listOf(
        DocumentLanguageOption("en-IN", "English (India)"),
        DocumentLanguageOption("hi-IN", "Hindi (हिन्दी)"),
        DocumentLanguageOption("bn-IN", "Bengali (বাংলা)"),
        DocumentLanguageOption("gu-IN", "Gujarati (ગુજરાતી)"),
        DocumentLanguageOption("kn-IN", "Kannada (ಕನ್ನಡ)"),
        DocumentLanguageOption("ml-IN", "Malayalam (മലയാളം)"),
        DocumentLanguageOption("mr-IN", "Marathi (मराठी)"),
        DocumentLanguageOption("od-IN", "Odia (ଓଡ଼ିଆ)"),
        DocumentLanguageOption("pa-IN", "Punjabi (ਪੰਜਾਬੀ)"),
        DocumentLanguageOption("ta-IN", "Tamil (தமிழ்)"),
        DocumentLanguageOption("te-IN", "Telugu (తెలుగు)"),
        DocumentLanguageOption("ur-IN", "Urdu (اردو)"),
        DocumentLanguageOption("as-IN", "Assamese (অসমীয়া)"),
        DocumentLanguageOption("brx-IN", "Bodo (बड़ो)"),
        DocumentLanguageOption("doi-IN", "Dogri (डोगरी)"),
        DocumentLanguageOption("ks-IN", "Kashmiri (कॉशुर)"),
        DocumentLanguageOption("kok-IN", "Konkani (कोंकणी)"),
        DocumentLanguageOption("mai-IN", "Maithili (मैथिली)"),
        DocumentLanguageOption("mni-IN", "Manipuri (মৈতৈলোন্)"),
        DocumentLanguageOption("ne-IN", "Nepali (नेपाली)"),
        DocumentLanguageOption("sa-IN", "Sanskrit (संस्कृतम्)"),
        DocumentLanguageOption("sat-IN", "Santali (ᱥᱟᱱᱛᱟᱲᱤ)"),
        DocumentLanguageOption("sd-IN", "Sindhi (सिंधी)"),
    )

    fun normalizeDocLanguage(code: String?): String {
        val cleaned = code?.trim().orEmpty()
        if (cleaned == "or-IN") return "od-IN"
        return SUPPORTED_LANGUAGES.firstOrNull { it.code.equals(cleaned, ignoreCase = true) }?.code
            ?: "en-IN"
    }

    fun languageLabel(code: String): String =
        SUPPORTED_LANGUAGES.firstOrNull { it.code.equals(code, ignoreCase = true) }?.label ?: code

    val DEFAULT_CLASSIFY_CATEGORIES: List<DocumentClassifyCategory> = listOf(
        DocumentClassifyCategory("Invoice", "Supplier or vendor bill with GST, items, and amount due"),
        DocumentClassifyCategory("Receipt", "Payment or retail purchase receipt"),
        DocumentClassifyCategory("ID Card", "Government or institutional identification document"),
        DocumentClassifyCategory("Bank Statement", "Bank account transactions and balance summary"),
        DocumentClassifyCategory("Resume", "Candidate CV with experience, skills, and education"),
        DocumentClassifyCategory("Contract", "Legal agreement, NDA, or service contract"),
        DocumentClassifyCategory("Medical Report", "Prescription, lab test, or clinical summary"),
        DocumentClassifyCategory("Form", "Application, KYC, or registration form"),
    )

    val SCHEMA_PRESETS: List<DocumentSchemaPreset> = listOf(
        DocumentSchemaPreset(
            id = "invoice",
            label = "Invoice",
            schemaJson = """{
  "type": "object",
  "properties": {
    "vendor_name": { "type": "string" },
    "invoice_number": { "type": "string" },
    "invoice_date": { "type": "string" },
    "gstin": { "type": "string" },
    "subtotal": { "type": "string" },
    "tax_amount": { "type": "string" },
    "total_amount": { "type": "string" },
    "line_items": {
      "type": "array",
      "items": {
        "type": "object",
        "properties": {
          "description": { "type": "string" },
          "quantity": { "type": "string" },
          "amount": { "type": "string" }
        }
      }
    }
  }
}""",
        ),
        DocumentSchemaPreset(
            id = "receipt",
            label = "Receipt",
            schemaJson = """{
  "type": "object",
  "properties": {
    "merchant": { "type": "string" },
    "date": { "type": "string" },
    "payment_method": { "type": "string" },
    "total_amount": { "type": "string" },
    "items": { "type": "array", "items": { "type": "string" } }
  }
}""",
        ),
        DocumentSchemaPreset(
            id = "id_card",
            label = "ID Card",
            schemaJson = """{
  "type": "object",
  "properties": {
    "full_name": { "type": "string" },
    "id_number": { "type": "string" },
    "date_of_birth": { "type": "string" },
    "gender": { "type": "string" },
    "address": { "type": "string" }
  }
}""",
        ),
        DocumentSchemaPreset(
            id = "bank_statement",
            label = "Bank",
            schemaJson = """{
  "type": "object",
  "properties": {
    "bank_name": { "type": "string" },
    "account_holder": { "type": "string" },
    "account_number": { "type": "string" },
    "statement_period": { "type": "string" },
    "opening_balance": { "type": "string" },
    "closing_balance": { "type": "string" }
  }
}""",
        ),
        DocumentSchemaPreset(
            id = "resume",
            label = "Resume",
            schemaJson = """{
  "type": "object",
  "properties": {
    "full_name": { "type": "string" },
    "email": { "type": "string" },
    "phone": { "type": "string" },
    "skills": { "type": "array", "items": { "type": "string" } },
    "education": { "type": "string" },
    "experience_summary": { "type": "string" }
  }
}""",
        ),
    )
}
