package com.dristi.app.platform.vision

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.dristi.app.core.log.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-scoped manager for an Android MediaProjection session used for on-demand screen snapshots.
 * Survives navigating back from Lively or backgrounding the app until explicitly stopped
 * (via the Lively Screen toggle, notification Stop action, or system revocation).
 */
class ScreenCaptureManager(
    private val context: Context,
) {
    private val frameLock = Any()
    private var latestFrame: Bitmap? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val _isActiveFlow = MutableStateFlow(false)
    val isActiveFlow: StateFlow<Boolean> = _isActiveFlow.asStateFlow()

    @Volatile
    var isActive: Boolean = false
        private set

    fun start(resultCode: Int, data: Intent): Boolean {
        // Release any previous projection without stopping VisionProjectionService,
        // which must remain in foreground state before getMediaProjection() is called.
        stop(stopService = false)
        val mgr = context.getSystemService(MediaProjectionManager::class.java) ?: return false
        val metrics = DisplayMetrics()
        val wm = context.getSystemService(WindowManager::class.java)
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(metrics)
        val rawW = metrics.widthPixels.coerceAtLeast(720)
        val rawH = metrics.heightPixels.coerceAtLeast(1280)
        val dpi = metrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)

        // Cap capture resolution near 1024px to stay light on memory and GPU.
        val scale = (1024f / maxOf(rawW, rawH).toFloat()).coerceAtMost(1f)
        val capW = ((rawW * scale).toInt() / 2 * 2).coerceAtLeast(320)
        val capH = ((rawH * scale).toInt() / 2 * 2).coerceAtLeast(320)

        return try {
            val mp = mgr.getMediaProjection(resultCode, data) ?: return false
            val thread = HandlerThread("DristiScreenCapture").apply { start() }
            val bgHandler = Handler(thread.looper)
            handlerThread = thread
            handler = bgHandler

            mp.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        Log.i(TAG, "MediaProjection stopped by system/user")
                        releaseResources()
                        VisionProjectionService.stop(context)
                    }
                },
                bgHandler,
            )

            val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener(
                { imgReader ->
                    if (!isActive) return@setOnImageAvailableListener
                    val img = runCatching { imgReader.acquireLatestImage() }.getOrNull()
                        ?: return@setOnImageAvailableListener
                    try {
                        val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                        val buffer = plane.buffer
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        if (pixelStride <= 0 || img.width <= 0 || img.height <= 0) {
                            return@setOnImageAvailableListener
                        }
                        val rowPadding = (rowStride - pixelStride * img.width).coerceAtLeast(0)
                        val paddedBitmap = Bitmap.createBitmap(
                            img.width + rowPadding / pixelStride,
                            img.height,
                            Bitmap.Config.ARGB_8888,
                        )
                        paddedBitmap.copyPixelsFromBuffer(buffer)
                        val cropped = if (rowPadding > 0) {
                            val clean = Bitmap.createBitmap(paddedBitmap, 0, 0, img.width, img.height)
                            paddedBitmap.recycle()
                            clean
                        } else {
                            paddedBitmap
                        }
                        val prev = synchronized(frameLock) {
                            val old = latestFrame
                            latestFrame = cropped
                            old
                        }
                        if (prev != null && !prev.isRecycled) {
                            prev.recycle()
                        }
                    } catch (e: Exception) {
                        if (isActive) {
                            Log.w(TAG, "Failed to read screen frame: ${e.message}")
                        }
                    } finally {
                        runCatching { img.close() }
                    }
                },
                bgHandler,
            )

            val display = mp.createVirtualDisplay(
                "DristiVision",
                capW,
                capH,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                bgHandler,
            )
            projection = mp
            imageReader = reader
            virtualDisplay = display
            isActive = true
            _isActiveFlow.value = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start MediaProjection: ${e.message}")
            releaseResources()
            VisionProjectionService.stop(context)
            false
        }
    }

    /**
     * Returns a copy of the latest screen frame so callers can encode/recycle independently
     * without racing against frame replacement on the capture thread.
     */
    fun captureSnapshot(): Bitmap? = synchronized(frameLock) {
        val current = latestFrame ?: return null
        if (current.isRecycled) return null
        runCatching {
            current.copy(Bitmap.Config.ARGB_8888, false)
        }.getOrNull()
    }

    fun stop(stopService: Boolean = true) {
        val mp = projection
        projection = null
        releaseResources()
        try {
            mp?.stop()
        } catch (_: Exception) {
        }
        if (stopService) {
            VisionProjectionService.stop(context)
        }
    }

    private fun releaseResources() {
        isActive = false
        _isActiveFlow.value = false
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
        try {
            handlerThread?.quitSafely()
        } catch (_: Exception) {
        }
        handlerThread = null
        handler = null
        val old = synchronized(frameLock) {
            val prev = latestFrame
            latestFrame = null
            prev
        }
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    companion object {
        private const val TAG = "ScreenCaptureManager"
    }
}
