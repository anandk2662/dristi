package com.dristi.app.platform.vision

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dristi.app.DristiApp
import com.dristi.app.MainActivity
import com.dristi.app.R
import com.dristi.app.core.log.Log
import com.dristi.app.platform.voice.LivelyVoiceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal foreground service required on Android 10–17 while a MediaProjection screen-share
 * session is active so Dristi can grab on-demand snapshots cleanly across app/screen switches.
 */
class VisionProjectionService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "Screen share notification Stop action received")
            (applicationContext as? DristiApp)?.container?.screenCaptureManager?.stop(stopService = false)
            isForegroundReady.value = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel(this)
        val notification = buildNotification(this)
        val promoted = try {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enter mediaProjection foreground state: ${e.message}")
            stopSelf(startId)
            false
        }
        isForegroundReady.value = promoted
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isForegroundReady.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VisionProjectionService"
        private const val CHANNEL_ID = "dristi_vision_projection"
        private const val NOTIFICATION_ID = 4108
        private const val REQ_OPEN_LIVELY = 4109
        private const val REQ_STOP_SCREEN = 4110
        const val ACTION_START = "com.dristi.app.action.VISION_PROJECTION_START"
        const val ACTION_STOP = "com.dristi.app.action.VISION_PROJECTION_STOP"

        private val isForegroundReady = MutableStateFlow(false)

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, VisionProjectionService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start VisionProjectionService: ${e.message}")
                isForegroundReady.value = false
            }
        }

        suspend fun awaitReady(timeoutMs: Long = 3_000L): Boolean =
            withTimeoutOrNull(timeoutMs) {
                isForegroundReady.first { it }
            } == true

        fun stop(context: Context) {
            isForegroundReady.value = false
            try {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, VisionProjectionService::class.java),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop VisionProjectionService: ${e.message}")
            }
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen Share Vision",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Active while Dristi Vision reads snapshots of your screen."
            }
            nm.createNotificationChannel(channel)
        }

        private fun buildNotification(context: Context): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(LivelyVoiceService.EXTRA_OPEN_LIVELY, true)
            }
            val openPending = PendingIntent.getActivity(
                context,
                REQ_OPEN_LIVELY,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopIntent = Intent(context, VisionProjectionService::class.java).apply {
                action = ACTION_STOP
            }
            val stopPending = PendingIntent.getService(
                context,
                REQ_STOP_SCREEN,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_rosette_logo)
                .setContentTitle("Dristi Vision is sharing screen")
                .setContentText("Tap to return to Lively. Snapshots are sent only on turn.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(0, "Stop sharing", stopPending)
                .build()
        }
    }
}
