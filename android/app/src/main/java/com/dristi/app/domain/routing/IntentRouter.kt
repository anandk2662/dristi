package com.dristi.app.domain.routing

/**
 * High-level user intent categories picked by [IntentRouter] (Sarvam Prism).
 */
enum class RouteIntent {
    CHAT,
    DEVICE_ACTION,
    SCHEDULE,
    DOCUMENT,
    TRANSLATE,
    RESEARCH,
    CALL,
}

/**
 * Fine-grained domain hint used when [RouteIntent] is [RouteIntent.DEVICE_ACTION] so
 * narrow requests (e.g. "set an alarm") only attach the relevant tool schemas.
 */
enum class DeviceDomain {
    CLOCK,
    NOTES,
    CALENDAR,
    SYSTEM,
    NOTIFICATIONS,
    COMMS,
    ALL,
}

data class RouteDecision(
    val intent: RouteIntent,
    val probability: Double,
    val deviceDomain: DeviceDomain = DeviceDomain.ALL,
    val usedFallback: Boolean = false,
) {
    companion object {
        val FALLBACK = RouteDecision(
            intent = RouteIntent.CHAT,
            probability = 0.0,
            deviceDomain = DeviceDomain.ALL,
            usedFallback = true,
        )
    }
}

interface IntentRouter {
    suspend fun route(
        text: String,
        options: List<RouteIntent> = RouteIntent.entries,
    ): RouteDecision
}
