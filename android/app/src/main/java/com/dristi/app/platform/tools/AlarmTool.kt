package com.dristi.app.platform.tools

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.AlarmClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dristi.app.R
import com.dristi.app.core.error.AppError
import com.dristi.app.core.log.Log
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
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared helper for launching Android system Clock intents (`AlarmClock.*`) directly against the
 * device's default Clock app. Falls back to a tap-to-open notification when invoked from the
 * background (where Android blocks background activity launches).
 */
internal object ClockIntentHelper {
    private const val TAG = "ClockIntentHelper"
    private const val CHANNEL_ID = "dristi_clock_actions"
    private val notifIds = AtomicInteger(5200)

    enum class LaunchOutcome {
        LAUNCHED,
        POSTED_NOTIFICATION,
        NO_CLOCK_APP,
        FAILED,
    }

    fun launch(
        context: Context,
        intent: Intent,
        fallbackAction: String? = null,
        notificationTitle: String,
        notificationBody: String,
    ): LaunchOutcome {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val target = when {
            intent.resolveActivity(context.packageManager) != null -> intent
            fallbackAction != null -> {
                val fb = Intent(fallbackAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (fb.resolveActivity(context.packageManager) != null) fb else null
            }
            else -> null
        } ?: return LaunchOutcome.NO_CLOCK_APP

        return try {
            context.startActivity(target)
            LaunchOutcome.LAUNCHED
        } catch (e: SecurityException) {
            Log.w(TAG, "Clock startActivity blocked (likely background): ${e.message}")
            if (postTapNotification(context, target, notificationTitle, notificationBody)) {
                LaunchOutcome.POSTED_NOTIFICATION
            } else {
                LaunchOutcome.FAILED
            }
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No activity for clock intent: ${e.message}")
            LaunchOutcome.NO_CLOCK_APP
        } catch (e: Exception) {
            Log.w(TAG, "Clock intent launch failed: ${e.message}")
            if (postTapNotification(context, target, notificationTitle, notificationBody)) {
                LaunchOutcome.POSTED_NOTIFICATION
            } else {
                LaunchOutcome.FAILED
            }
        }
    }

    private fun postTapNotification(
        context: Context,
        intent: Intent,
        title: String,
        body: String,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return false
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.clock_action_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.clock_action_channel_desc)
            }
            nm.createNotificationChannel(channel)
            val id = notifIds.getAndIncrement()
            val pi = PendingIntent.getActivity(
                context,
                id,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_schedule)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(id, notif)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to post clock notification fallback: ${e.message}")
            false
        }
    }
}

class AlarmTool(
    private val context: Context,
) : Tool {
    override val name = "set_alarm"
    override val permissionId = ToolPermissions.CLOCK_ALARMS
    override val description =
        "Adds an alarm directly in Android's default Clock app (offline system task; not stored inside Dristi)."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true

    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "hour" to JsonSchema.intProp("Hour of day in 24-hour format (0-23).", minimum = 0, maximum = 23),
            "minute" to JsonSchema.intProp("Minute of hour (0-59).", minimum = 0, maximum = 59),
            "label" to JsonSchema.stringProp("Optional alarm label."),
            "skip_ui" to JsonSchema.boolProp("True to set silently if the Clock app supports it (default true)."),
        ),
        required = listOf("hour", "minute"),
    )

    override val paramDefaults: Map<String, String> = mapOf(
        "hour" to "7",
        "minute" to "0",
        "label" to "Alarm",
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val hour = (args["hour"] as? JsonPrimitive)?.intOrNull
            ?: return ToolResult.Failure(AppError.InvalidArguments(name, "Missing integer 'hour'"))
        val minute = (args["minute"] as? JsonPrimitive)?.intOrNull
            ?: return ToolResult.Failure(AppError.InvalidArguments(name, "Missing integer 'minute'"))
        if (hour !in 0..23) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'hour' must be between 0 and 23"))
        }
        if (minute !in 0..59) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'minute' must be between 0 and 59"))
        }
        val label = (args["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val skipUi = (args["skip_ui"] as? JsonPrimitive)?.booleanOrNull ?: true

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotEmpty()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
        }

        val formattedTime = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
        val suffix = if (label.isNotEmpty()) " ($label)" else ""
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                fallbackAction = AlarmClock.ACTION_SHOW_ALARMS,
                notificationTitle = "Set alarm for $formattedTime",
                notificationBody = "Tap to confirm in Clock$suffix.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Alarm requested in system Clock for $formattedTime$suffix.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to add $formattedTime$suffix in system Clock.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available to handle alarms"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not launch system Clock app"))
        }
    }

    internal companion object {
        fun nextAlarmEpochMs(hour: Int, minute: Int, nowMs: Long = System.currentTimeMillis()): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= nowMs) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            return cal.timeInMillis
        }
    }
}

class ShowAlarmsTool(
    private val context: Context,
) : Tool {
    override val name = "show_alarms"
    override val permissionId = ToolPermissions.CLOCK_ALARMS
    override val description = "Opens Android's default Clock app on the Alarms tab so the user can view, toggle, edit, or delete alarms."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = false
    override val params: JsonObject = JsonSchema.objectSchema(emptyMap())

    override suspend fun execute(args: JsonObject): ToolResult {
        val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS)
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                notificationTitle = "Open system Alarms",
                notificationBody = "Tap to view or toggle alarms in Clock.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Opened system Clock Alarms.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to open system Clock Alarms.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not open system Clock Alarms"))
        }
    }
}

class DismissAlarmTool(
    private val context: Context,
) : Tool {
    override val name = "dismiss_alarm"
    override val permissionId = ToolPermissions.CLOCK_ALARMS
    override val description =
        "Dismisses or turns off an alarm in Android's default Clock app by label, time, next alarm, or opens the Clock app to pick one."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true
    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "search_mode" to JsonSchema.enumStringProp(
                "How to match the alarm.",
                listOf("next", "label", "time", "all"),
            ),
            "label" to JsonSchema.stringProp("Alarm label when search_mode='label'."),
            "hour" to JsonSchema.intProp("Hour (0-23) when search_mode='time'.", minimum = 0, maximum = 23),
            "minute" to JsonSchema.intProp("Minute (0-59) when search_mode='time'.", minimum = 0, maximum = 59),
            "skip_ui" to JsonSchema.boolProp("True to dismiss directly when supported."),
        ),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val mode = (args["search_mode"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        val label = (args["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val hour = (args["hour"] as? JsonPrimitive)?.intOrNull
        val minute = (args["minute"] as? JsonPrimitive)?.intOrNull
        val skipUi = (args["skip_ui"] as? JsonPrimitive)?.booleanOrNull ?: true

        if (hour != null && hour !in 0..23) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'hour' must be between 0 and 23"))
        }
        if (minute != null && minute !in 0..59) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'minute' must be between 0 and 59"))
        }

        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
            when {
                mode == "all" -> putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_ALL)
                mode == "time" || (mode == null && hour != null && minute != null) -> {
                    if (hour == null || minute == null) {
                        return ToolResult.Failure(
                            AppError.InvalidArguments(name, "Both 'hour' and 'minute' are required for search_mode='time'"),
                        )
                    }
                    putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                }
                mode == "label" || (mode == null && label.isNotEmpty()) -> {
                    if (label.isEmpty()) {
                        return ToolResult.Failure(
                            AppError.InvalidArguments(name, "'label' is required for search_mode='label'"),
                        )
                    }
                    putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                }
                else -> putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
        }

        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                fallbackAction = AlarmClock.ACTION_SHOW_ALARMS,
                notificationTitle = "Dismiss alarm",
                notificationBody = "Tap to dismiss or toggle the alarm in Clock.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success("Requested system Clock to dismiss the alarm.")
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to dismiss the alarm in system Clock.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not launch system Clock app"))
        }
    }
}

class SnoozeAlarmTool(
    private val context: Context,
) : Tool {
    override val name = "snooze_alarm"
    override val permissionId = ToolPermissions.CLOCK_ALARMS
    override val description = "Snoozes the currently ringing alarm in Android's default Clock app."
    override val permission: String? = null
    override val specialAccess = SpecialAccess.NONE
    override val stateChanging = true
    override val params: JsonObject = JsonSchema.objectSchema(
        properties = mapOf(
            "minutes" to JsonSchema.intProp("Snooze duration in minutes (1-60).", minimum = 1, maximum = 60),
        ),
    )

    override suspend fun execute(args: JsonObject): ToolResult {
        val minutes = (args["minutes"] as? JsonPrimitive)?.intOrNull
        if (minutes != null && minutes !in 1..60) {
            return ToolResult.Failure(AppError.InvalidArguments(name, "'minutes' must be between 1 and 60"))
        }
        val intent = Intent(AlarmClock.ACTION_SNOOZE_ALARM).apply {
            if (minutes != null) {
                putExtra(AlarmClock.EXTRA_ALARM_SNOOZE_DURATION, minutes)
            }
        }
        return when (
            ClockIntentHelper.launch(
                context = context,
                intent = intent,
                fallbackAction = AlarmClock.ACTION_SHOW_ALARMS,
                notificationTitle = "Snooze alarm",
                notificationBody = "Tap to snooze the ringing alarm in Clock.",
            )
        ) {
            ClockIntentHelper.LaunchOutcome.LAUNCHED ->
                ToolResult.Success(
                    if (minutes != null) "Requested system Clock to snooze alarm for $minutes min."
                    else "Requested system Clock to snooze the ringing alarm.",
                )
            ClockIntentHelper.LaunchOutcome.POSTED_NOTIFICATION ->
                ToolResult.Success("Posted notification to snooze the alarm in system Clock.")
            ClockIntentHelper.LaunchOutcome.NO_CLOCK_APP ->
                ToolResult.Failure(AppError.ToolFailed(name, "No system Clock app available"))
            ClockIntentHelper.LaunchOutcome.FAILED ->
                ToolResult.Failure(AppError.ToolFailed(name, "Could not launch system Clock app"))
        }
    }
}
