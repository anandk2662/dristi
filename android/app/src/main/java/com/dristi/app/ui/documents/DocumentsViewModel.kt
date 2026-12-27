package com.dristi.app.ui.documents

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.ClassifyResultSummary
import com.dristi.app.data.documents.DocumentAiCatalog
import com.dristi.app.data.documents.DocumentClassifyCategory
import com.dristi.app.data.documents.DocumentEntity
import com.dristi.app.data.documents.DocumentExtractFormat
import com.dristi.app.data.documents.DocumentParseFormat
import com.dristi.app.data.documents.DocumentRepository
import com.dristi.app.data.documents.DocumentSource
import com.dristi.app.data.documents.ExtractedFieldSummary
import com.dristi.app.data.documents.SplitSegmentSummary
import com.dristi.app.platform.documents.DocumentPreprocessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DocumentsUiState(
    val documents: List<DocumentEntity> = emptyList(),
    val selectedLanguage: String = "en-IN",
    val selectedParseFormat: DocumentParseFormat = DocumentParseFormat.MD,
    val isUploading: Boolean = false,
    val isExtracting: Boolean = false,
    val isClassifying: Boolean = false,
    val isSplitting: Boolean = false,
    val isTranslating: Boolean = false,
    val isDubbing: Boolean = false,
    val dubResultMessage: String? = null,
    val error: String? = null,
)

class DocumentsViewModel(
    private val documentRepository: DocumentRepository,
    private val documentPreprocessor: DocumentPreprocessor,
    private val translationProvider: com.dristi.app.domain.translate.TranslationProvider? = null,
    private val dubbingClient: com.dristi.app.domain.content.DubbingClient? = null,
    private val dubOutputDir: java.io.File? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DocumentsUiState())
    val uiState: StateFlow<DocumentsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            documentRepository.observeAll().collectLatest { docs ->
                _uiState.update { it.copy(documents = docs) }
            }
        }
    }

    fun selectLanguage(code: String) {
        _uiState.update { it.copy(selectedLanguage = DocumentAiCatalog.normalizeDocLanguage(code)) }
    }

    fun selectParseFormat(format: DocumentParseFormat) {
        _uiState.update { it.copy(selectedParseFormat = format) }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun uploadDocument(uri: Uri) {
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isUploading = true, error = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val prepared = documentPreprocessor.prepareFromUri(uri)
                    documentRepository.ingestAndParse(
                        title = prepared.title,
                        file = prepared.file,
                        mimeType = prepared.mimeType,
                        source = DocumentSource.PICKER,
                        languageOverride = current.selectedLanguage,
                        outputFormat = current.selectedParseFormat.wireValue,
                    )
                }
            }
            result.onFailure { err ->
                _uiState.update { it.copy(error = err.message ?: "Failed to prepare document") }
            }
            _uiState.update { it.copy(isUploading = false) }
        }
    }

    fun scanDocumentBitmap(bitmap: Bitmap) {
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(isUploading = true, error = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val prepared = documentPreprocessor.prepareFromBitmap(
                        bitmap = bitmap,
                        title = "Scan_${System.currentTimeMillis() % 100_000}",
                    )
                    documentRepository.ingestAndParse(
                        title = prepared.title,
                        file = prepared.file,
                        mimeType = prepared.mimeType,
                        source = DocumentSource.CAMERA,
                        languageOverride = current.selectedLanguage,
                        outputFormat = current.selectedParseFormat.wireValue,
                    )
                }
            }
            result.onFailure { err ->
                _uiState.update { it.copy(error = err.message ?: "Failed to scan document") }
            }
            _uiState.update { it.copy(isUploading = false) }
        }
    }

    fun retryDocument(id: String) {
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            withContext(Dispatchers.IO) {
                documentRepository.retryParse(
                    id = id,
                    languageOverride = current.selectedLanguage,
                    outputFormat = current.selectedParseFormat.wireValue,
                )
            }
        }
    }

    fun deleteDocument(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                documentRepository.deleteDocument(id)
            }
        }
    }

    fun extractFields(
        id: String,
        schemaJson: String,
        outputFormat: DocumentExtractFormat = DocumentExtractFormat.JSON,
        onDone: () -> Unit = {},
    ) {
        if (schemaJson.isBlank()) {
            _uiState.update { it.copy(error = "Enter a valid JSON schema") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isExtracting = true, error = null) }
            val res = withContext(Dispatchers.IO) {
                documentRepository.extractFields(id, schemaJson.trim(), outputFormat.wireValue)
            }
            when (res) {
                is AppResult.Success -> onDone()
                is AppResult.Failure -> _uiState.update { it.copy(error = friendlyError(res.error)) }
            }
            _uiState.update { it.copy(isExtracting = false) }
        }
    }

    fun classifyDocument(
        id: String,
        categoriesCsv: String,
        maxPages: Int = 3,
    ) {
        val categories = categoriesCsv
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { label ->
                DocumentAiCatalog.DEFAULT_CLASSIFY_CATEGORIES.firstOrNull {
                    it.type.equals(label, ignoreCase = true)
                } ?: DocumentClassifyCategory(type = label)
            }
        if (categories.isEmpty()) {
            _uiState.update { it.copy(error = "Enter at least one category") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isClassifying = true, error = null) }
            val res = withContext(Dispatchers.IO) {
                documentRepository.classifyDocument(
                    id = id,
                    categories = categories,
                    unmatchedBehavior = "suggest_type",
                    maxPages = maxPages,
                )
            }
            if (res is AppResult.Failure) {
                _uiState.update { it.copy(error = friendlyError(res.error)) }
            }
            _uiState.update { it.copy(isClassifying = false) }
        }
    }

    fun splitDocument(
        id: String,
        categoriesCsv: String,
    ) {
        val categories = categoriesCsv
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        viewModelScope.launch {
            _uiState.update { it.copy(isSplitting = true, error = null) }
            val res = withContext(Dispatchers.IO) {
                documentRepository.splitDocument(id = id, categories = categories)
            }
            if (res is AppResult.Failure) {
                _uiState.update { it.copy(error = friendlyError(res.error)) }
            }
            _uiState.update { it.copy(isSplitting = false) }
        }
    }

    fun translateDocument(id: String, targetLanguageCode: String) {
        if (_uiState.value.isTranslating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true, error = null) }
            val result = withContext(Dispatchers.IO) {
                documentRepository.translateDocument(
                    id = id,
                    targetLanguageCode = targetLanguageCode,
                    fallbackProvider = translationProvider,
                )
            }
            when (result) {
                is AppResult.Success -> _uiState.update { it.copy(isTranslating = false) }
                is AppResult.Failure -> _uiState.update {
                    it.copy(isTranslating = false, error = friendlyError(result.error))
                }
            }
        }
    }

    fun ingestSharedMedia(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isUploading = true, error = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val prepared = documentPreprocessor.prepareFromUri(uri)
                    documentRepository.registerSharedMedia(
                        title = prepared.title,
                        file = prepared.file,
                        mimeType = prepared.mimeType,
                        languageOverride = _uiState.value.selectedLanguage,
                    )
                }
            }
            result.onFailure { err ->
                _uiState.update { it.copy(error = err.message ?: "Failed to import shared media") }
            }
            result.onSuccess { doc ->
                _uiState.update {
                    it.copy(dubResultMessage = "Imported \"${doc.title}\" — open it and tap Dub to…")
                }
            }
            _uiState.update { it.copy(isUploading = false) }
        }
    }

    fun dubDocument(id: String, targetLanguageCode: String) {
        val client = dubbingClient ?: run {
            _uiState.update { it.copy(error = "Content Studio dubbing client unavailable") }
            return
        }
        if (_uiState.value.isDubbing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDubbing = true, error = null, dubResultMessage = null) }
            val result = withContext(Dispatchers.IO) {
                documentRepository.dubDocument(
                    id = id,
                    targetLanguageCode = targetLanguageCode,
                    dubbingClient = client,
                    outputDir = dubOutputDir,
                )
            }
            when (result) {
                is AppResult.Success -> {
                    val info = result.value
                    val note = info.savedFilePath?.let { "Saved: $it" }
                        ?: "Download URL: ${info.downloadUrl}"
                    _uiState.update {
                        it.copy(
                            isDubbing = false,
                            dubResultMessage = "Dubbed (${info.targetLanguage}) · $note",
                        )
                    }
                }
                is AppResult.Failure -> _uiState.update {
                    it.copy(isDubbing = false, error = friendlyError(result.error))
                }
            }
        }
    }

    fun clearDubResultMessage() {
        _uiState.update { it.copy(dubResultMessage = null) }
    }

    fun parseExtractedFields(rawJson: String): List<ExtractedFieldSummary> =
        documentRepository.parseExtractedFields(rawJson)

    fun parseClassifyResult(rawJson: String): ClassifyResultSummary? =
        documentRepository.parseClassifyResult(rawJson)

    fun parseSplitResult(rawJson: String): List<SplitSegmentSummary> =
        documentRepository.parseSplitResult(rawJson)

    private fun friendlyError(error: AppError): String = when (error) {
        AppError.MissingKey -> "Missing Sarvam API key — add it in Settings."
        AppError.InvalidKey -> "Invalid API key (401/403)."
        AppError.InsufficientCredits -> "Out of Sarvam credits (402). Top up in Dashboard."
        is AppError.RateLimited -> "Rate limit hit (429). Please retry shortly."
        is AppError.BadRequest -> error.requestId?.takeIf { it.isNotBlank() }
            ?: "Request rejected — check schema/file."
        is AppError.NotFound -> "Not found (404): ${error.model ?: "resource"}"
        is AppError.ServerError -> "Server error (${error.status}): ${error.requestId ?: "try again"}"
        is AppError.NetworkUnavailable -> "Network error: ${error.cause ?: "offline"}"
        AppError.Timeout -> "Document job timed out."
        is AppError.MalformedResponse -> "Unexpected response: ${error.detail ?: "parse error"}"
        else -> "Operation failed."
    }

    class Factory(
        private val documentRepository: DocumentRepository,
        private val documentPreprocessor: DocumentPreprocessor,
        private val translationProvider: com.dristi.app.domain.translate.TranslationProvider? = null,
        private val dubbingClient: com.dristi.app.domain.content.DubbingClient? = null,
        private val dubOutputDir: java.io.File? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            DocumentsViewModel(
                documentRepository = documentRepository,
                documentPreprocessor = documentPreprocessor,
                translationProvider = translationProvider,
                dubbingClient = dubbingClient,
                dubOutputDir = dubOutputDir,
            ) as T
    }
}
