package com.dristi.app.ui.notes

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dristi.app.R
import com.dristi.app.data.notes.NoteEntity
import com.dristi.app.data.notes.ReminderRepeat
import com.dristi.app.data.notes.ReminderState
import com.dristi.app.data.voice.SttSessionFactory
import com.dristi.app.domain.lively.SttEngine
import com.dristi.app.domain.voice.DictationEngine
import com.dristi.app.platform.audio.OneShotDictation
import com.dristi.app.ui.components.ConfirmDialog
import com.dristi.app.ui.theme.DristiRadii
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun NotesScreen(
    uiState: NotesUiState,
    initialOpenNoteId: String? = null,
    sttEngine: SttEngine = SttEngine.ANDROID_ON_DEVICE,
    languageCode: String = "en-IN",
    sttSessionFactory: SttSessionFactory? = null,
    dictateEngine: DictationEngine? = null,
    apiKeyProvider: (suspend () -> String)? = null,
    onTranslateText: (suspend (text: String, targetLanguageCode: String) -> String?)? = null,
    onSaveNote: (id: String?, title: String, body: String, remindAt: Long?, repeat: ReminderRepeat, onSaved: () -> Unit) -> Unit,
    onDeleteNote: (String) -> Unit,
    onClearFormError: () -> Unit,
    onBackClick: () -> Unit,
) {
    var editingNote by remember { mutableStateOf<NoteEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<NoteEntity?>(null) }
    var consumedDeepLinkId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialOpenNoteId, uiState.notes) {
        val targetId = initialOpenNoteId ?: return@LaunchedEffect
        if (consumedDeepLinkId == targetId) return@LaunchedEffect
        uiState.notes.firstOrNull { it.id == targetId }?.let { note ->
            editingNote = note
            showEditor = true
            consumedDeepLinkId = targetId
        }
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
                Text(
                    text = stringResource(R.string.notes_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    onClearFormError()
                    editingNote = null
                    showEditor = true
                },
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.notes_new_note),
                )
            }
        },
    ) { innerPadding ->
        if (uiState.notes.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_edit_note),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(48.dp),
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.notes_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.notes_empty_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(uiState.notes, key = { it.id }) { note ->
                    NoteRowCard(
                        note = note,
                        onClick = {
                            onClearFormError()
                            editingNote = note
                            showEditor = true
                        },
                        onDeleteClick = { deleteTarget = note },
                    )
                }
            }
        }
    }

    if (showEditor) {
        NoteEditorDialog(
            initial = editingNote,
            errorMessage = uiState.formError,
            sttEngine = sttEngine,
            languageCode = languageCode,
            sttSessionFactory = sttSessionFactory,
            dictateEngine = dictateEngine,
            apiKeyProvider = apiKeyProvider,
            onTranslateText = onTranslateText,
            onDismiss = {
                showEditor = false
                onClearFormError()
            },
            onDelete = editingNote?.let { note ->
                {
                    showEditor = false
                    deleteTarget = note
                }
            },
            onSave = { title, body, remindAt, repeat ->
                onSaveNote(editingNote?.id, title, body, remindAt, repeat) {
                    showEditor = false
                }
            },
        )
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.notes_delete_title),
            message = stringResource(R.string.notes_delete_message, target.title),
            confirmLabel = stringResource(R.string.action_delete),
            dismissLabel = stringResource(R.string.action_cancel),
            destructive = true,
            onConfirm = {
                onDeleteNote(target.id)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

@Composable
private fun NoteRowCard(
    note: NoteEntity,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val fmt = remember { DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.US) }
    val reminderLabel = note.nextTriggerAt()?.takeIf { it > 0L }?.let { ms ->
        val dt = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(fmt)
        val repeatSuffix = when (note.repeatEnum()) {
            ReminderRepeat.DAILY -> " · Daily"
            ReminderRepeat.WEEKLY -> " · Weekly"
            ReminderRepeat.NONE -> ""
        }
        val stateSuffix = when (note.reminderStateEnum()) {
            ReminderState.DONE -> " (Done)"
            ReminderState.SNOOZED -> " (Snoozed)"
            else -> ""
        }
        "$dt$repeatSuffix$stateSuffix"
    }

    Surface(
        shape = RoundedCornerShape(DristiRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DristiRadii.Card))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (note.body.isNotBlank()) {
                    Text(
                        text = note.body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (reminderLabel != null) {
                    val isDone = note.reminderStateEnum() == ReminderState.DONE
                    Surface(
                        shape = RoundedCornerShape(DristiRadii.Pill),
                        color = if (isDone) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_schedule),
                                contentDescription = null,
                                tint = if (isDone) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = reminderLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isDone) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onDeleteClick) {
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
private fun NoteEditorDialog(
    initial: NoteEntity?,
    errorMessage: String?,
    sttEngine: SttEngine,
    languageCode: String,
    sttSessionFactory: SttSessionFactory?,
    dictateEngine: DictationEngine?,
    apiKeyProvider: (suspend () -> String)?,
    onTranslateText: (suspend (text: String, targetLanguageCode: String) -> String?)?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (title: String, body: String, remindAt: Long?, repeat: ReminderRepeat) -> Unit,
) {
    val context = LocalContext.current
    val fmt = remember { DateTimeFormatter.ofPattern("EEE, MMM d · HH:mm", Locale.US) }

    var title by remember(initial?.id) { mutableStateOf(initial?.title.orEmpty()) }
    var body by remember(initial?.id) { mutableStateOf(initial?.body.orEmpty()) }
    var remindAt by remember(initial?.id) { mutableStateOf(initial?.remindAt?.takeIf { it > 0L }) }
    var repeat by remember(initial?.id) { mutableStateOf(initial?.repeatEnum() ?: ReminderRepeat.NONE) }
    var isDictating by remember { mutableStateOf(false) }
    var dictationError by remember { mutableStateOf<String?>(null) }
    var showTranslateMenu by remember { mutableStateOf(false) }
    var isTranslating by remember { mutableStateOf(false) }
    val noteScope = androidx.compose.runtime.rememberCoroutineScope()

    val dictation = remember(context, sttSessionFactory, dictateEngine, apiKeyProvider) {
        OneShotDictation(
            context = context,
            sttSessionFactory = sttSessionFactory,
            dictateEngine = dictateEngine,
            apiKeyProvider = apiKeyProvider,
        )
    }

    DisposableEffect(dictation) {
        onDispose { dictation.release() }
    }

    val startNoteDictation: () -> Unit = {
        dictationError = null
        isDictating = true
        dictation.start(
            engine = sttEngine,
            languageCode = languageCode,
            onResult = { text ->
                body = if (body.isBlank()) text else "$body $text"
            },
            onError = { err -> dictationError = err },
            onFinished = { isDictating = false },
        )
    }

    val micDeniedMessage = stringResource(R.string.voice_mic_permission_denied)
    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            startNoteDictation()
        } else {
            dictationError = micDeniedMessage
        }
    }

    fun pickDateTime() {
        val base = LocalDateTime.ofInstant(
            Instant.ofEpochMilli(remindAt ?: (System.currentTimeMillis() + 3_600_000L)),
            ZoneId.systemDefault(),
        )
        DatePickerDialog(
            context,
            { _, year, month, day ->
                TimePickerDialog(
                    context,
                    { _, hour, minute ->
                        val picked = LocalDateTime.of(year, month + 1, day, hour, minute)
                        remindAt = picked.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    },
                    base.hour,
                    base.minute,
                    false,
                ).show()
            },
            base.year,
            base.monthValue - 1,
            base.dayOfMonth,
        ).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(if (initial == null) R.string.notes_new_note else R.string.notes_edit_note),
                    modifier = Modifier.weight(1f),
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.notes_field_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text(stringResource(if (isDictating) R.string.notes_dictating else R.string.notes_field_body)) },
                    minLines = 3,
                    maxLines = 6,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (isDictating) {
                                    dictation.stop(submitPending = true)
                                    isDictating = false
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO,
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        startNoteDictation()
                                    } else {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_mic),
                                contentDescription = stringResource(R.string.notes_dictate_cd),
                                tint = if (isDictating) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (dictationError != null) {
                    Text(
                        text = dictationError!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                if (onTranslateText != null && body.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        androidx.compose.foundation.layout.Box {
                            TextButton(
                                enabled = !isTranslating,
                                onClick = { showTranslateMenu = true },
                            ) {
                                Text(
                                    if (isTranslating) "Translating…"
                                    else stringResource(R.string.notes_translate_action),
                                )
                            }
                            androidx.compose.material3.DropdownMenu(
                                expanded = showTranslateMenu,
                                onDismissRequest = { showTranslateMenu = false },
                            ) {
                                com.dristi.app.domain.translate.TranslateLanguageCatalog.ALL_LANGUAGES
                                    .take(11)
                                    .forEach { lang ->
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(lang.displayName) },
                                            onClick = {
                                                showTranslateMenu = false
                                                isTranslating = true
                                                noteScope.launch {
                                                    val translated = runCatching {
                                                        onTranslateText(body, lang.code)
                                                    }.getOrNull()
                                                    if (!translated.isNullOrBlank()) {
                                                        body = "$body\n\n[${lang.code}]\n$translated"
                                                    } else {
                                                        dictationError = "Translation failed — check API key or network."
                                                    }
                                                    isTranslating = false
                                                }
                                            },
                                        )
                                    }
                            }
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.notes_reminder_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { pickDateTime() },
                        modifier = Modifier.weight(1f),
                    ) {
                        val label = remindAt?.let {
                            LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()).format(fmt)
                        } ?: stringResource(R.string.notes_reminder_set)
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (remindAt != null) {
                        TextButton(
                            onClick = {
                                remindAt = null
                                repeat = ReminderRepeat.NONE
                            },
                        ) {
                            Text(stringResource(R.string.notes_reminder_clear))
                        }
                    }
                }

                if (remindAt != null) {
                    Text(
                        text = stringResource(R.string.notes_repeat_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            ReminderRepeat.NONE to R.string.notes_repeat_none,
                            ReminderRepeat.DAILY to R.string.notes_repeat_daily,
                            ReminderRepeat.WEEKLY to R.string.notes_repeat_weekly,
                        ).forEach { (option, labelRes) ->
                            FilterChip(
                                selected = repeat == option,
                                onClick = { repeat = option },
                                label = { Text(stringResource(labelRes)) },
                            )
                        }
                    }
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, body, remindAt, repeat) },
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
