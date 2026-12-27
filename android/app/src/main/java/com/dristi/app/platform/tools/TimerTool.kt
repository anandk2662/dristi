package com.dristi.app.platform.tools

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.dristi.app.core.error.AppError
import com.dristi.app.domain.tools.SpecialAccess
import com.dristi.app.domain.tools.Tool
import com.dristi.app.domain.tools.ToolPermissions
import com.dristi.app.domain.tools.ToolResult
import com.dristi.app.domain.tools.schema.JsonSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

class TimerTool(
    private val context: Context,
) : Tool {
    override val name = "set_timer"
    override val permissionId = ToolPermissions.CLOCK_TIMERS
    override val description =
        "Starts a countdown timer directly in Android's default Clock app (offline system task; not stored inside Dristi)."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true

    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "seconds" to JsonSchema.intProp("Timer duration in seconds (1-86400).", minimum = 1, maximum = 86_400),
            "label" to JsonSchema.stringProp("Optional timer label."),
            "skip_ui" to JsonSchema.boolProp("True to start silently if the Clock app supports it (default true)."),
        ),
        required = listOf("seconds"),
    )

    override val paramDefaults: Map<String, String> = mapOf(
        "seconds" to "60",
        "label" to "Timer",
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val seconds = (args["seconds"] as? JsonPrimitive)?.intOrNull
            ?: return ToolResult.Failure(AppError.InvalidArguments(name, "Missing integer 'seconds'"))
        if (seconds !in 1..86_400) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'seconds' must be between 1 and 86400"))
        }
        val label = (args["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val skipUi = (args["skip_ui"] as? JsonPrimitive)?.booleanOrNull ?: true

        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotEmpty()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
        }

        val suffix = if (label.isNotEmpty()) " ($label)" else ""
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                fallbackAction = AlarmClock.ACTION_SHOW_TIMERS,
                notificationTitle = "Start ${seconds}s timer",
                notificationBody = "Tap to start timer in Clock$suffix.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Timer requested in system Clock for ${seconds}s$suffix.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to start ${seconds}s timer$suffix in system Clock.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available to handle timers"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not launch system Clock app"))
        }
    }
}

class ShowTimersTool(
    private val context: Context,
) : Tool {
    override val name = "show_timers"
    override val permissionId = ToolPermissions.CLOCK_TIMERS
    override val description = "Opens Android's default Clock app on the Timers tab so the user can view, pause, or delete timers."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = false
    override val params: JsonObject = JsonSchema.objectSchema(emptyMap())

    override suspend fun execute(args: JsonObject): ToolResult {
        val intent = Intent(AlarmClock.ACTION_SHOW_TIMERS)
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                notificationTitle = "Open system Timers",
                notificationBody = "Tap to view or manage timers in Clock.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Opened system Clock Timers.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to open system Clock Timers.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not open system Clock Timers"))
        }
    }
}

class DismissTimerTool(
    private val context: Context,
) : Tool {
    override val name = "dismiss_timer"
    override val permissionId = ToolPermissions.CLOCK_TIMERS
    override val description = "Dismisses the active/expired timer in Android's default Clock app."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true
    override val params: JsonObject = JsonSchema.objectSchema(emptyMap())

    override suspend fun execute(args: JsonObject): ToolResult {
        val intent = Intent(AlarmClock.ACTION_DISMISS_TIMER)
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                fallbackAction = AlarmClock.ACTION_SHOW_TIMERS,
                notificationTitle = "Dismiss timer",
                notificationBody = "Tap to dismiss the timer in Clock.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Requested system Clock to dismiss the timer.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to dismiss the timer in system Clock.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not launch system Clock app"))
        }
    }
}
