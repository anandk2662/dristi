package com.dristi.app.platform.vision

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.dristi.app.MainActivity
import com.dristi.app.R
import com.dristi.app.core.log.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Minimal foreground service required on Android 10–17 while a MediaProjection screen-share
 * session is active so Dristi can grab on-demand snapshots cleanly.
 */
class VisionProjectionService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val notification = buildNotification(this)
        val promoted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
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

        private val isForegroundReady = MutableStateFlow(false)

        fun start(context: Context) {
            val intent = Intent(context, VisionProjectionService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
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
                context.stopService(Intent(context, VisionProjectionService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop VisionProjectionService: ${e.message}")
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return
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
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_rosette_logo)
                .setContentTitle("Dristi Vision is sharing screen")
                .setContentText("Snapshots are captured only when you ask a question.")
                .setOngoing(true)
                .setContentIntent(openApp)
                .build()
        }
    }
}
