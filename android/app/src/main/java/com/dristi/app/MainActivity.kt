package com.dristi.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.dristi.app.domain.scheduler.TaskType
import com.dristi.app.platform.notes.ReminderReceiver
import com.dristi.app.platform.scheduler.TaskExecutionWorker
import com.dristi.app.platform.voice.LivelyVoiceService
import com.dristi.app.ui.nav.DristiNavHost
import com.dristi.app.ui.theme.DristiTheme
import com.dristi.app.ui.theme.ThemeMode

class MainActivity : ComponentActivity() {
    private var deepLinkTask by mutableStateOf<Pair<String, TaskType>?>(null)
    private var deepLinkNoteId by mutableStateOf<String?>(null)
    private var deepLinkLively by mutableStateOf(false)
    private var deepLinkSharedMediaUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        deepLinkTask = parseTaskDeepLink(intent)
        deepLinkNoteId = parseNoteDeepLink(intent)
        deepLinkLively = parseLivelyDeepLink(intent)
        deepLinkSharedMediaUri = parseSharedMediaUri(intent)
        setContent {
            var themeMode by rememberSaveable { mutableStateOf(ThemeMode.DARK) }
            DristiTheme(themeMode = themeMode) {
                DristiNavHost(
                    themeMode = themeMode,
                    onCycleTheme = { themeMode = themeMode.next() },
                    deepLinkTaskId = deepLinkTask?.first,
                    deepLinkTaskType = deepLinkTask?.second,
                    onConsumeDeepLink = { deepLinkTask = null },
                    deepLinkNoteId = deepLinkNoteId,
                    onConsumeNoteDeepLink = { deepLinkNoteId = null },
                    deepLinkOpenLively = deepLinkLively,
                    onConsumeLivelyDeepLink = { deepLinkLively = false },
                    deepLinkSharedMediaUri = deepLinkSharedMediaUri,
                    onConsumeSharedMediaUri = { deepLinkSharedMediaUri = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseTaskDeepLink(intent)?.let { deepLinkTask = it }
        parseNoteDeepLink(intent)?.let { deepLinkNoteId = it }
        if (parseLivelyDeepLink(intent)) deepLinkLively = true
        parseSharedMediaUri(intent)?.let { deepLinkSharedMediaUri = it }
    }

    private fun parseTaskDeepLink(intent: Intent?): Pair<String, TaskType>? {
        val id = intent?.getStringExtra(TaskExecutionWorker.EXTRA_TASK_ID)?.takeIf { it.isNotBlank() }
            ?: return null
        val type = intent.getStringExtra(TaskExecutionWorker.EXTRA_TASK_TYPE)
            ?.let { raw -> runCatching { TaskType.valueOf(raw) }.getOrNull() }
            ?: TaskType.AI
        return id to type
    }

    private fun parseNoteDeepLink(intent: Intent?): String? =
        intent?.getStringExtra(ReminderReceiver.EXTRA_OPEN_NOTE_ID)?.takeIf { it.isNotBlank() }

    private fun parseLivelyDeepLink(intent: Intent?): Boolean =
        intent?.getBooleanExtra(LivelyVoiceService.EXTRA_OPEN_LIVELY, false) == true

    private fun parseSharedMediaUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val type = intent.type.orEmpty()
        if (!type.startsWith("audio/", ignoreCase = true) && !type.startsWith("video/", ignoreCase = true)) {
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }
}
