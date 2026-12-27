package com.dristi.app.domain.agents

import com.dristi.app.core.error.AppResult

data class WorkAgentResult(
    val summary: String,
    val runId: String? = null,
)

/**
 * Provider seam for Sarvam Cowork / Managed Agents deep research & analysis tasks.
 */
interface WorkAgentClient {
    suspend fun run(
        apiKey: String,
        agentId: String,
        brief: String,
    ): AppResult<WorkAgentResult>
}
