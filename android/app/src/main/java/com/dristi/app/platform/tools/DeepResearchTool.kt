package com.dristi.app.platform.tools

import com.dristi.app.core.error.AppError
import com.dristi.app.core.error.AppResult
import com.dristi.app.data.notes.NoteRepository
import com.dristi.app.domain.agents.WorkAgentClient
import com.dristi.app.domain.tools.SpecialAccess
import com.dristi.app.domain.tools.Tool
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.tools.schema.JsonSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Online tool that delegates a deep research brief to a Sarvam Cowork / Managed Agent
 * and optionally saves the result into Notes.
 * Permission: [ToolPermissions.WORK_RESEARCH] (`SERVICES`, default OFF).
 * NOT added to `OfflineToolAllowlist`.
 */
class DeepResearchTool(
    private val workAgentClient: WorkAgentClient,
    private val noteRepository: NoteRepository,
    private val apiKeyProvider: suspend () -> String,
    private val agentIdProvider: suspend () -> String,
) : Tool {
    override val name: String = "deep_research"
    override val description: String =
        "Run a deep research or analysis brief through a configured Sarvam Cowork Managed Agent " +
            "and save the findings to Notes. Requires Managed Agent ID in Settings."
    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "topic" to JsonSchema.stringProp("The research topic or brief for the agent"),
            "save_to_notes" to JsonSchema.boolProp("Save the research summary as a note (default true)"),
        ),
        required = listOf("topic"),
    )
    override val permissionId: String = ToolPermissions.WORK_RESEARCH
    override val permission: String? = null
    override val specialAccess: SpecialAccess = SpecialAccess.NONE
    override val stateChanging: Boolean = true

    override suspend fun execute(args: JsonObject): ToolResult {
        val topic = args["topic"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (topic.isEmpty()) {
            return ToolResult.Failure(AppError.BadRequest("topic is required"))
        }
        val saveToNotes = args["save_to_notes"]?.jsonPrimitive?.booleanOrNull ?: true
        val apiKey = apiKeyProvider().trim()
        val agentId = agentIdProvider().trim()

        return when (val result = workAgentClient.run(apiKey, agentId, topic)) {
            is AppResult.Success -> {
                val summary = result.value.summary
                val savedNote = if (saveToNotes) {
                    runCatching {
                        noteRepository.createNote(
                            title = "Research: ${topic.take(60)}",
                            body = summary,
                        )
                    }.getOrNull()
                } else {
                    null
                }
                val noteSuffix = savedNote?.let { " (Saved to Notes: \"${it.title}\")" } ?: ""
                ToolResult.Success("$summary$noteSuffix")
            }
            is AppResult.Failure -> ToolResult.Failure(result.error)
        }
    }
}
