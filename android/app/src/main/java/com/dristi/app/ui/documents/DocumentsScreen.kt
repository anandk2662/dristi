package com.dristi.app.ui.documents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dristi.app.R
import com.dristi.app.data.documents.ClassifyResultSummary
import com.dristi.app.data.documents.DocumentAiCatalog
import com.dristi.app.data.documents.DocumentEntity
import com.dristi.app.data.documents.DocumentExtractFormat
import com.dristi.app.data.documents.DocumentParseFormat
import com.dristi.app.data.documents.DocumentStatus
import com.dristi.app.data.documents.ExtractedFieldSummary
import com.dristi.app.data.documents.SplitSegmentSummary
import com.dristi.app.ui.components.ConfirmDialog
import com.dristi.app.ui.components.ErrorBanner
import com.dristi.app.ui.components.MarkdownText
import com.dristi.app.ui.theme.DristiRadii
import java.util.Locale

private enum class DocDetailTab(val label: String) {
    PARSE("Parse"),
    EXTRACT("Extract"),
    CLASSIFY("Classify"),
    SPLIT("Split"),
}

@Composable
fun DocumentsScreen(
    uiState: DocumentsUiState,
    onSelectLanguage: (String) -> Unit = {},
    onSelectParseFormat: (DocumentParseFormat) -> Unit = {},
    onUploadDocument: (Uri) -> Unit,
    onScanBitmap: (Bitmap) -> Unit = {},
    onRetryDocument: (String) -> Unit,
    onDeleteDocument: (String) -> Unit,
    onExtractFields: (id: String, schemaJson: String, format: DocumentExtractFormat, onDone: () -> Unit) -> Unit,
    onClassifyDocument: (id: String, categoriesCsv: String) -> Unit = { _, _ -> },
    onSplitDocument: (id: String, categoriesCsv: String) -> Unit = { _, _ -> },
    parseExtractedFields: (String) -> List<ExtractedFieldSummary> = { emptyList() },
    parseClassifyResult: (String) -> ClassifyResultSummary? = { null },
    parseSplitResult: (String) -> List<SplitSegmentSummary> = { emptyList() },
    onAskAboutDocument: (String) -> Unit,
    onClearError: () -> Unit,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    var detailDocId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<DocumentEntity?>(null) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    val detailDoc = remember(detailDocId, uiState.documents) {
        uiState.documents.find { it.id == detailDocId }
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) onUploadDocument(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview(),
    ) { bitmap ->
        if (bitmap != null) onScanBitmap(bitmap)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBackClick, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.documents_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Sarvam Vision · Parse · Extract · Classify · Split",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (uiState.isUploading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 16.dp)
                            .size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
        },
        floatingActionButton = {
            Column(
                modifier = Modifier.navigationBarsPadding(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = { cameraLauncher.launch(null) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_videocam),
                        contentDescription = "Scan page with camera",
                        modifier = Modifier.size(20.dp),
                    )
                }
                FloatingActionButton(
                    onClick = {
                        pickerLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "image/*",
                                "image/tiff",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            ),
                        )
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.documents_upload),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Upload configuration bar: 23 Indian languages + Parse output format (md/html/json)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(DristiRadii.Card),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Upload defaults",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            shape = RoundedCornerShape(DristiRadii.Pill),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .clip(RoundedCornerShape(DristiRadii.Pill))
                                .clickable { showLanguageDialog = true },
                        ) {
                            Text(
                                text = "${DocumentAiCatalog.languageLabel(uiState.selectedLanguage)} ▾",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DocumentParseFormat.entries.forEach { format ->
                            FilterChip(
                                selected = uiState.selectedParseFormat == format,
                                onClick = { onSelectParseFormat(format) },
                                label = { Text(format.displayLabel) },
                            )
                        }
                    }
                }
            }

            uiState.error?.let { err ->
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    ErrorBanner(message = err, onClick = onClearError)
                }
            }

            if (uiState.documents.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_description),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp),
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.documents_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Upload a PDF, image, TIFF, or DOCX — or tap the camera button to scan a page. Supports 23 languages, Parse, Extract, Classify & Split.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 140.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(uiState.documents, key = { it.id }) { doc ->
                        DocumentCard(
                            doc = doc,
                            onClick = { detailDocId = doc.id },
                            onRetry = { onRetryDocument(doc.id) },
                            onDelete = { deleteTarget = doc },
                        )
                    }
                }
            }
        }
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text("Document language (23 supported)") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    DocumentAiCatalog.SUPPORTED_LANGUAGES.forEach { lang ->
                        val selected = lang.code == uiState.selectedLanguage
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSelectLanguage(lang.code)
                                    showLanguageDialog = false
                                }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    onSelectLanguage(lang.code)
                                    showLanguageDialog = false
                                },
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${lang.label} (${lang.code})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    detailDoc?.let { doc ->
        DocumentDetailDialog(
            doc = doc,
            isExtracting = uiState.isExtracting,
            isClassifying = uiState.isClassifying,
            isSplitting = uiState.isSplitting,
            parseExtractedFields = parseExtractedFields,
            parseClassifyResult = parseClassifyResult,
            parseSplitResult = parseSplitResult,
            onExtractFields = { schema, format ->
                onExtractFields(doc.id, schema, format) {}
            },
            onClassifyDocument = { categories ->
                onClassifyDocument(doc.id, categories)
            },
            onSplitDocument = { categories ->
                onSplitDocument(doc.id, categories)
            },
            onCopyText = { label, text ->
                copyToClipboard(context, label, text)
            },
            onShareText = { text ->
                shareText(context, doc.title, text)
            },
            onAskInChat = {
                detailDocId = null
                onAskAboutDocument(doc.id)
            },
            onRetry = { onRetryDocument(doc.id) },
            onDismiss = { detailDocId = null },
        )
    }

    deleteTarget?.let { doc ->
        ConfirmDialog(
            title = "Delete document?",
            message = "Remove \"${doc.title}\" and its local copy?",
            confirmLabel = stringResource(R.string.action_delete),
            dismissLabel = stringResource(R.string.action_cancel),
            destructive = true,
            onConfirm = {
                if (detailDocId == doc.id) detailDocId = null
                onDeleteDocument(doc.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

@Composable
private fun DocumentCard(
    doc: DocumentEntity,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val status = doc.statusEnum()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(DristiRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_description),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = doc.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusChip(status = status)
                    MetaBadge(doc.languageCode)
                    MetaBadge(doc.outputFormat.uppercase(Locale.ROOT))
                    doc.pageCount?.let { pages ->
                        MetaBadge(stringResource(R.string.documents_pages_count, pages))
                    }
                    if (!doc.extractedJson.isNullOrBlank()) MetaBadge("Extracted")
                    if (!doc.classificationJson.isNullOrBlank()) MetaBadge("Classified")
                    if (!doc.splitJson.isNullOrBlank()) MetaBadge("Split")
                }
                if (!doc.error.isNullOrBlank() && status == DocumentStatus.FAILED) {
                    Text(
                        text = doc.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (status == DocumentStatus.FAILED) {
                IconButton(onClick = onRetry) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.action_retry),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.action_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun StatusChip(status: DocumentStatus) {
    val label = stringResource(
        when (status) {
            DocumentStatus.PENDING -> R.string.documents_status_pending
            DocumentStatus.UPLOADING -> R.string.documents_status_uploading
            DocumentStatus.PROCESSING -> R.string.documents_status_processing
            DocumentStatus.DONE -> R.string.documents_status_done
            DocumentStatus.FAILED -> R.string.documents_status_failed
        },
    )
    val bg = when (status) {
        DocumentStatus.DONE -> MaterialTheme.colorScheme.primaryContainer
        DocumentStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when (status) {
        DocumentStatus.DONE -> MaterialTheme.colorScheme.onPrimaryContainer
        DocumentStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(DristiRadii.Pill),
        color = bg,
        contentColor = fg,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun DocumentDetailDialog(
    doc: DocumentEntity,
    isExtracting: Boolean,
    isClassifying: Boolean,
    isSplitting: Boolean,
    parseExtractedFields: (String) -> List<ExtractedFieldSummary>,
    parseClassifyResult: (String) -> ClassifyResultSummary?,
    parseSplitResult: (String) -> List<SplitSegmentSummary>,
    onExtractFields: (schemaJson: String, format: DocumentExtractFormat) -> Unit,
    onClassifyDocument: (categoriesCsv: String) -> Unit,
    onSplitDocument: (categoriesCsv: String) -> Unit,
    onCopyText: (label: String, text: String) -> Unit,
    onShareText: (String) -> Unit,
    onAskInChat: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val status = doc.statusEnum()
    var activeTab by remember(doc.id) { mutableStateOf(DocDetailTab.PARSE) }
    var selectedPresetId by remember(doc.id) { mutableStateOf(DocumentAiCatalog.SCHEMA_PRESETS.first().id) }
    var schemaText by remember(doc.id) { mutableStateOf(DocumentAiCatalog.SCHEMA_PRESETS.first().schemaJson) }
    var extractFormat by remember(doc.id) { mutableStateOf(DocumentExtractFormat.JSON) }
    var classifyCats by remember(doc.id) {
        mutableStateOf(DocumentAiCatalog.DEFAULT_CLASSIFY_CATEGORIES.joinToString(", ") { it.type })
    }
    var splitCats by remember(doc.id) {
        mutableStateOf("Invoice, Receipt, ID Card, Bank Statement")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = doc.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DocDetailTab.entries.forEach { tab ->
                        FilterChip(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (activeTab) {
                    DocDetailTab.PARSE -> {
                        if (!doc.markdown.isNullOrBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    StatusChip(status = status)
                                    MetaBadge(doc.outputFormat.uppercase(Locale.ROOT))
                                }
                                Row {
                                    IconButton(onClick = { onCopyText(doc.title, doc.markdown) }) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_copy),
                                            contentDescription = "Copy parsed text",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(onClick = { onShareText(doc.markdown) }) {
                                        Icon(
                                            imageVector = Icons.Outlined.Share,
                                            contentDescription = "Share parsed text",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            if (doc.outputFormat.equals("md", ignoreCase = true)) {
                                MarkdownText(
                                    markdown = doc.markdown,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    baseStyle = MaterialTheme.typography.bodyMedium,
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        text = doc.markdown,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        } else if (!doc.error.isNullOrBlank()) {
                            Text(
                                text = doc.error,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.action_retry))
                            }
                        } else {
                            Text(
                                text = "Document is still processing or empty.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    DocDetailTab.EXTRACT -> {
                        Text("Schema presets", style = MaterialTheme.typography.labelMedium)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DocumentAiCatalog.SCHEMA_PRESETS.forEach { preset ->
                                FilterChip(
                                    selected = selectedPresetId == preset.id,
                                    onClick = {
                                        selectedPresetId = preset.id
                                        schemaText = preset.schemaJson
                                    },
                                    label = { Text(preset.label) },
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DocumentExtractFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = extractFormat == fmt,
                                    onClick = { extractFormat = fmt },
                                    label = { Text(fmt.displayLabel) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = schemaText,
                            onValueChange = { schemaText = it },
                            label = { Text(stringResource(R.string.documents_extract_schema_label)) },
                            minLines = 4,
                            maxLines = 8,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !isExtracting && schemaText.isNotBlank(),
                            onClick = { onExtractFields(schemaText, extractFormat) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isExtracting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(if (isExtracting) "Extracting…" else "Run Extract")
                        }
                        doc.extractedJson?.takeIf { it.isNotBlank() }?.let { raw ->
                            HorizontalDivider()
                            val fields = remember(raw) { parseExtractedFields(raw) }
                            if (fields.isNotEmpty()) {
                                fields.forEach { field ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = field.key,
                                                    style = MaterialTheme.typography.labelMedium.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                    ),
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                val meta = buildString {
                                                    field.confidence?.let {
                                                        append("${(it * 100).toInt()}%")
                                                    }
                                                    field.pageNum?.let {
                                                        if (isNotEmpty()) append(" · ")
                                                        append("p.$it")
                                                    }
                                                }
                                                if (meta.isNotEmpty()) {
                                                    Text(
                                                        text = meta,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = field.value,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onCopyText("${doc.title} (Extract)", raw) },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Copy") }
                                OutlinedButton(
                                    onClick = { onShareText(raw) },
                                    modifier = Modifier.weight(1f),
                                ) { Text("Share") }
                            }
                        }
                    }

                    DocDetailTab.CLASSIFY -> {
                        OutlinedTextField(
                            value = classifyCats,
                            onValueChange = { classifyCats = it },
                            label = { Text("Categories (comma-separated)") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !isClassifying && classifyCats.isNotBlank(),
                            onClick = { onClassifyDocument(classifyCats) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isClassifying) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(if (isClassifying) "Classifying…" else "Classify Document")
                        }
                        doc.classificationJson?.takeIf { it.isNotBlank() }?.let { raw ->
                            val result = remember(raw) { parseClassifyResult(raw) }
                            if (result != null) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = result.type ?: result.suggestType ?: "Unmatched",
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            MetaBadge(result.status)
                                            result.confidence?.let { MetaBadge("${(it * 100).toInt()}% confidence") }
                                            if (result.reviewRequired) MetaBadge("Review suggested")
                                        }
                                        result.reasoning?.takeIf { it.isNotBlank() }?.let { reason ->
                                            Text(
                                                text = reason,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    DocDetailTab.SPLIT -> {
                        OutlinedTextField(
                            value = splitCats,
                            onValueChange = { splitCats = it },
                            label = { Text("Document types (optional, comma-separated)") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !isSplitting,
                            onClick = { onSplitDocument(splitCats) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (isSplitting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(if (isSplitting) "Splitting…" else "Split Bundle")
                        }
                        doc.splitJson?.takeIf { it.isNotBlank() }?.let { raw ->
                            val segments = remember(raw) { parseSplitResult(raw) }
                            if (segments.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        text = raw,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            } else {
                                segments.forEach { seg ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = "#${seg.index} · ${seg.type ?: "Document"}",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                MetaBadge("Pages: ${seg.pages}")
                                                if (seg.reviewRequired) MetaBadge("Review")
                                            }
                                            seg.documentRef?.let { ref ->
                                                Text(
                                                    text = "ref: $ref",
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                    ),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (status == DocumentStatus.DONE && !doc.markdown.isNullOrBlank()) {
                Button(onClick = onAskInChat) {
                    Text(stringResource(R.string.documents_ask_in_chat))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        },
        dismissButton = {
            if (status == DocumentStatus.DONE && !doc.markdown.isNullOrBlank()) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        },
    )
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

private fun shareText(context: Context, title: String, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "Share document output"))
}
