package com.dristi.app.platform.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dristi.app.DristiApp
import com.dristi.app.MainActivity
import com.dristi.app.R
import com.dristi.app.core.log.Log

/**
 * Microphone foreground service that keeps a live Lively voice session running while the screen
 * turns off or the user switches to another app.
 *
 * Responsibilities:
 * - Shows a persistent "Lively is listening" notification with a Stop action and tap-to-return deep link.
 * - Holds a partial [PowerManager.WakeLock] for the duration of the session.
 * - Manages session-level audio focus: pauses on transient loss, resumes on gain, stops on permanent loss.
 */
class LivelyVoiceService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var isPausedForFocus = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val manager = (applicationContext as? DristiApp)?.container?.voiceSessionManager ?: return@OnAudioFocusChangeListener
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                isPausedForFocus = true
                manager.pauseForAudioFocus()
                updateNotification(paused = true)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (isPausedForFocus) {
                    isPausedForFocus = false
                    manager.resumeFromAudioFocus()
                    updateNotification(paused = false)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.d(TAG, "Permanent audio focus loss — stopping Lively voice session")
                manager.stop()
                stopSelfCleanly()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.d(TAG, "Notification Stop action received")
            (applicationContext as? DristiApp)?.container?.voiceSessionManager?.stop()
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        isPausedForFocus = false
        val notification = buildNotification(paused = false)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enter microphone foreground state: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        requestAudioFocus()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        abandonAudioFocus()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopSelfCleanly() {
        abandonAudioFocus()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        runCatching {
            val lock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            lock.setReferenceCounted(false)
            lock.acquire(MAX_WAKE_LOCK_MS)
            wakeLock = lock
        }.onFailure { e ->
            Log.w(TAG, "Failed to acquire partial wake lock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        val _unused = runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun requestAudioFocus() {
        val manager = audioManager ?: return
        if (focusRequest != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        val result = manager.requestAudioFocus(req)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusRequest = req
        } else {
            Log.d(TAG, "Service audio focus request returned $result")
        }
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        val _unused = runCatching { audioManager?.abandonAudioFocusRequest(req) }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.lively_fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(paused: Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(paused))
    }

    private fun buildNotification(paused: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_LIVELY, true)
        }
        val openPending = PendingIntent.getActivity(
            this,
            REQ_OPEN_LIVELY,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, LivelyVoiceService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            REQ_STOP_LIVELY,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(
                getString(
                    if (paused) R.string.lively_fgs_notification_paused
                    else R.string.lively_fgs_notification_title,
                ),
            )
            .setContentText(getString(R.string.lively_fgs_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(
                0,
                getString(R.string.lively_fgs_action_stop),
                stopPending,
            )
            .build()
    }

    companion object {
        private const val TAG = "LivelyVoiceService"
        private const val CHANNEL_ID = "lively_voice_channel"
        private const val NOTIFICATION_ID = 4401
        private const val WAKE_LOCK_TAG = "dristi:lively_voice_wake"
        private const val MAX_WAKE_LOCK_MS = 60 * 60 * 1000L // 1 hour safeguard
        private const val REQ_OPEN_LIVELY = 4402
        private const val REQ_STOP_LIVELY = 4403

        const val ACTION_START = "com.dristi.app.action.LIVELY_START"
        const val ACTION_STOP = "com.dristi.app.action.LIVELY_STOP"
        const val EXTRA_OPEN_LIVELY = "extra_open_lively"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, LivelyVoiceService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure { e ->
                Log.w(TAG, "Unable to start LivelyVoiceService: ${e.message}")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, LivelyVoiceService::class.java)
            val _unused = runCatching {
                context.applicationContext.stopService(intent)
            }
        }
    }
}
