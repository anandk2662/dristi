package com.dristi.app

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.documents.DocumentApi
import com.dristi.app.di.AppContainer
import com.dristi.app.domain.scheduler.OfflineToolAllowlist
import com.dristi.app.platform.scheduler.TaskScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditFixesTest {

    @Test
    fun offlineToolAllowlist_includesAllSystemClockTools() {
        val clockTools = listOf(
            "set_alarm",
            "show_alarms",
            "dismiss_alarm",
            "snooze_alarm",
            "get_next_alarm",
            "set_timer",
            "show_timers",
            "dismiss_timer",
        )
        for (tool in clockTools) {
            assertTrue("Expected $tool in OfflineToolAllowlist", OfflineToolAllowlist.isAllowed(tool))
        }
    }

    @Test
    fun taskScheduler_manualWorkNamesAreDistinctFromScheduledWorkNames() {
        val id = "abc-123"
        assertNotEquals(TaskScheduler.aiWorkName(id), TaskScheduler.aiManualWorkName(id))
        assertNotEquals(TaskScheduler.offlineWorkName(id), TaskScheduler.offlineManualWorkName(id))
    }

    @Test
    fun documentApi_rejectsEmptyBytesAndBlankJobId() = runTest {
        val api = DocumentApi(pollDelayMs = 0L, maxPollAttempts = 1)
        val parseRes = api.submitParseBytes(
            apiKey = "test-key",
            fileName = "empty.pdf",
            bytes = ByteArray(0),
            mimeType = "application/pdf",
            language = "en-IN",
        )
        assertTrue(parseRes is AppResult.Failure)
        assertTrue((parseRes as AppResult.Failure).error is AppError.BadRequest)

        val statusRes = api.getJobStatus(apiKey = "test-key", jobId = "   ")
        assertTrue(statusRes is AppResult.Failure)
        assertTrue((statusRes as AppResult.Failure).error is AppError.BadRequest)

        val resultsRes = api.getJobResults(apiKey = "test-key", jobId = "")
        assertTrue(resultsRes is AppResult.Failure)
        assertTrue((resultsRes as AppResult.Failure).error is AppError.BadRequest)
    }

    @Test
    fun taskDistinctionPrompt_mentionsSystemClockAndOfflineVsOnline() {
        val prompt = AppContainer.TASK_DISTINCTION_SYSTEM_PROMPT
        assertTrue(prompt.contains("Android's default Clock app"))
        assertTrue(prompt.contains("create_offline_task"))
        assertTrue(prompt.contains("create_scheduled_task"))
        assertTrue(prompt.contains("show_alarms"))
        assertTrue(prompt.contains("dismiss_timer"))
        assertEquals(true, prompt.contains("Offline Android system tasks"))
    }
}
